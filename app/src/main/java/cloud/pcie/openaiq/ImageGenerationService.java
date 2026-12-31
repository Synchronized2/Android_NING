package cloud.pcie.openaiq;

import android.app.*;
import android.content.*;
import android.os.Build;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import androidx.work.*;
import org.json.JSONObject;
import java.io.File;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** One persistent image slot. Only its owner may publish a result or start uploading. */
public final class ImageGenerationService extends Worker {
    enum State {
        CREATED, RUNNING, RETRYING, SUCCEEDED, FAILED, CANCELLED, UNKNOWN;
        boolean pending() { return this == CREATED || this == RUNNING || this == RETRYING; }
    }
    private static final String UNIQUE = "ning.image.generate";
    private static final Object LOCK = new Object();
    private static final String REQUEST = "request_id";
    static final String ACTION_EVENT = "cloud.pcie.openaiq.IMAGE_JOB_EVENT";
    static final String EXTRA_STATE = "state";
    static final String EXTRA_RESPONSE_ID = "response_id";
    static final String EXTRA_CONVERSATION_ID = "conversation_id";
    static final String EXTRA_ATTEMPT = "attempt";
    private static final String PREFS = "image_generation_job";
    private static final String KEY_RUNNING = "running";
    private static final String KEY_JOB = "job";
    private static final String CHANNEL_PROGRESS = "ning_image_progress";
    private static final String CHANNEL_RESULTS = "ning_image_results";
    private static final int NOTIFICATION_PROGRESS = 3101;
    private static final int NOTIFICATION_RESULT = 3102;
    private static final int MAX_ATTEMPTS = 3;


    private final Context context;
    private final OpenAiClient.RequestHandle handle = new OpenAiClient.RequestHandle();

    public ImageGenerationService(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
        this.context = getApplicationContext();
    }

    static final class Snapshot {
        final boolean running;
        final String conversationId, responseId, requestId;
        final int attempt;
        final State state;

        Snapshot(Job job) {
            state = job == null ? null : job.state;
            running = state != null && state.pending();
            conversationId = job == null ? "" : job.conversationId;
            responseId = job == null ? "" : job.responseId;
            requestId = job == null ? "" : job.requestId;
            attempt = job == null ? 0 : job.attempt;
        }
    }

    private static Job read(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Job job = Job.fromJson(prefs.getString(KEY_JOB, ""));
        if (job != null && !prefs.getBoolean(KEY_RUNNING, false) && job.state.pending()) return null;
        return job;
    }

    static Snapshot snapshot(Context context) { return new Snapshot(read(context)); }

    static boolean isPendingResponse(Context context, String responseId) {
        Snapshot current = snapshot(context);
        return current.running && current.responseId.equals(responseId);
    }

    private static void persist(Context context, Job job) {
        if (!context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_RUNNING, job.state.pending())
                .putString(KEY_JOB, job.toJson().toString()).commit())
            throw new IllegalStateException("任务状态无法保存");
    }

    static void start(
            Context context,
            String conversationId,
            ChatMessage response,
            ChatMessage reference) {
        Job job = new Job();
        job.conversationId = conversationId;
        job.responseId = response.id;
        job.prompt = response.imagePrompt;
        job.size = response.imageSize;
        job.quality = response.imageQuality;
        job.startedAt = SystemClock.elapsedRealtime();
        if (reference != null) {
            try {
                job.referenceJson = reference.toJson().toString();
            } catch (Exception ignored) {
                throw new IllegalArgumentException("无法保存参考图", ignored);
            }
        }
        synchronized (LOCK) {
            if (!job.valid()) throw new IllegalArgumentException("生图任务无效");
            if (snapshot(context).running) throw new IllegalStateException("生图任务已存在");
            enqueue(context, job);
        }
    }

    private static void enqueue(Context context, Job job) {
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(ImageGenerationService.class)
                .setInputData(new Data.Builder().putString(REQUEST, job.requestId).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
                .build();
        job.workId = request.getId().toString();
        persist(context, job);
        try {
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE, ExistingWorkPolicy.REPLACE, request)
                    .getResult().get();
        } catch (Exception failure) {
            job.state = State.FAILED;
            persist(context, job);
            throw new IllegalStateException("无法启动生图任务", failure);
        }
    }

    // Covers an interrupted enqueue, application upgrades and jobs interrupted by the OS.
    static void recover(Context context) {
        synchronized (LOCK) {
            Job job = read(context);
            if (job == null || !job.state.pending()) { cleanup(context); return; }
            if (!job.workId.isEmpty()) {
                try {
                    WorkInfo work = WorkManager.getInstance(context)
                            .getWorkInfoById(UUID.fromString(job.workId)).get();
                    if (work != null && !work.getState().isFinished()) return;
                } catch (Exception failure) { return; }
            }
            cleanup(context);
            if (job.submitted) reconcile(context, job);
            else enqueue(context, job);
        }
    }

    // The process may have died after atomic rename but before Room was updated.
    private static void reconcile(Context context, Job job) {
        if (job.requestId.matches("[0-9a-fA-F-]{36}")) {
            for (String ext : new String[]{"png","jpg","webp"}) {
                String name = "ning-" + job.requestId + "." + ext;
                File file = new File(context.getFilesDir(), "generated_images/" + name);
                if (file.isFile() && file.length() > 0) {
                    finish(context, job, State.SUCCEEDED, new OpenAiClient.ImageResult(
                            android.net.Uri.fromFile(file).toString(), "jpg".equals(ext) ? "image/jpeg" : "image/" + ext, name), "");
                    return;
                }
            }
        }
        finish(context, job, State.UNKNOWN, null, "");
    }

    static void cancel(Context context) {
        Context app = context.getApplicationContext();
        String id = snapshot(app).requestId;
        ConversationStore.IO.execute(() -> cancel(app, id));
    }

    private static void cancel(Context context, String id) {
        synchronized (LOCK) {
            Job job = read(context);
            if (job == null || !job.state.pending() || !job.requestId.equals(id)) return;
            finish(context, job, State.CANCELLED, null, "");
            if (!job.workId.isEmpty()) WorkManager.getInstance(context).cancelWorkById(UUID.fromString(job.workId));
        }
    }

    public static final class StopReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            PendingResult result = goAsync();
            ConversationStore.IO.execute(() -> {
                try { cancel(context.getApplicationContext(), intent.getStringExtra(REQUEST)); }
                finally { result.finish(); }
            });
        }
    }

    private boolean owns(Job job) {
        return !isStopped() && job != null && job.state.pending()
                && getId().toString().equals(job.workId)
                && job.requestId.equals(getInputData().getString(REQUEST));
    }

    @NonNull @Override public Result doWork() {
        Job job;
        synchronized (LOCK) {
            job = read(context);
            if (!owns(job)) return Result.success();
            cleanup(context);
            if (job.submitted) {
                reconcile(context, job);
                return job.state == State.SUCCEEDED ? Result.success() : Result.failure();
            }
        }
        AppSettings settings = AppSettings.load(context);
        OpenAiClient.ImageResult image = null;
        Exception failure = null;
        try {
            if (!settings.isImageConfigured()) throw new IllegalStateException("生图服务配置不完整");
            Notices notices = new Notices(context);
            Notification progress = notices.progressNotification(job);
            ForegroundInfo info = Build.VERSION.SDK_INT >= 29
                    ? new ForegroundInfo(NOTIFICATION_PROGRESS, progress,
                            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                    : new ForegroundInfo(NOTIFICATION_PROGRESS, progress);
            try {
                setForegroundAsync(info).get();
            } catch (java.util.concurrent.ExecutionException denied) {
                // Android 12+ may reject promotion when a retry starts in the background.
                // WorkManager still owns the scheduled work and its execution window.
                if (Build.VERSION.SDK_INT < 31 || !(denied.getCause() instanceof IllegalStateException)) throw denied;
            }
            synchronized (LOCK) {
                if (!owns(read(context))) return Result.success();
                job.state = State.RUNNING;
                persist(context, job);
                updateProgressMessage(job, job.attempt);
                broadcast(context, job);
            }
            handle.requestId = job.requestId;
            handle.beforeUpload = () -> {
                synchronized (LOCK) {
                    if (!owns(read(context))) throw new IllegalStateException("已停止生成图片");
                    // Durable boundary immediately before the first byte of the POST body.
                    job.submitted = true;
                    persist(context, job);
                }
            };
            image = new OpenAiClient(context).generateImage(handle, settings, job.prompt, job.reference(),
                    new ImageGenerationOptions(job.size, job.quality));
        } catch (Exception error) { failure = error; }
        synchronized (LOCK) {
            if (!owns(read(context))) {
                if (image != null) new File(context.getFilesDir(), "generated_images/" + image.name).delete();
                return Result.success();
            }
            if (image != null) {
                finish(context, job, State.SUCCEEDED, image, "");
                return Result.success();
            }
            boolean retry = ImageRetry.canRetry(handle.status, job.submitted, failure);
            if (retry && job.attempt < MAX_ATTEMPTS) {
                job.state = State.RETRYING;
                job.submitted = false;
                job.attempt++;
                persist(context, job);
                updateProgressMessage(job, job.attempt);
                broadcast(context, job);
                return Result.retry();
            }
            State state = job.submitted && handle.status < 400 ? State.UNKNOWN : State.FAILED;
            finish(context, job, state, null, Network.explain(failure, handle.status, settings.imageApiKey));
            return Result.failure();
        }
    }

    @Override public void onStopped() { handle.cancel(); }

    private static void cleanup(Context context) {
        File[] files = new File(context.getFilesDir(), "generated_images").listFiles(
                (dir, name) -> name.startsWith("ning-") && name.endsWith(".part"));
        if (files != null) for (File file : files) file.delete();
    }

    private void updateProgressMessage(Job job, int attempt) {
        ConversationStore store = new ConversationStore(context);
        ChatMessage message = store.findMessage(job.conversationId, job.responseId);
        if (message == null) return;
        message.content = attempt == 1
                ? "正在后台生成图片…"
                : "生图失败，正在自动重试（" + attempt + "/" + MAX_ATTEMPTS + "）…";
        message.error = false;
        message.retryable = false;
        message.meta = "第 " + attempt + "/" + MAX_ATTEMPTS + " 次尝试";
        store.updateMessage(job.conversationId, message);
    }

    private static void finish(Context context, Job job, State state, OpenAiClient.ImageResult image, String error) {
        ConversationStore store = new ConversationStore(context);
        ChatMessage message = store.findMessage(job.conversationId, job.responseId);
        if (message != null && message.hasGeneratedImage()) state = State.SUCCEEDED;
        if (message != null && !message.hasGeneratedImage()) {
            message.error = message.retryable = state != State.SUCCEEDED;
            message.meta = duration(job.startedAt);
            if (image != null) {
                message.content = "图片已生成";
                message.imageUri = image.uri;
                message.imageMime = image.mime;
                message.imageName = image.name;
                message.generatedImage = true;
                message.meta += " · " + job.attempt + " 次尝试";
            } else if (state == State.CANCELLED) {
                message.content = "已停止生成图片。";
            } else if (state == State.UNKNOWN) {
                message.content = "请求已发送，结果未确认，请先检查服务端记录。" + error;
            } else {
                message.content = "生图失败（已尝试 " + job.attempt + " 次）：" + error;
            }
            store.updateMessage(job.conversationId, message);
        }
        job.state = state;
        persist(context, job);
        broadcast(context, job);
        if (state != State.CANCELLED) {
            Notices notices = new Notices(context);
            boolean success = state == State.SUCCEEDED;
            String title = context.getString(success ? R.string.image_job_complete : R.string.image_job_failed);
            if (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED)
                notices.notifications.notify(NOTIFICATION_RESULT, notices.resultNotification(job, title, success));
            else {
                android.os.Vibrator vibrator = context.getSystemService(android.os.Vibrator.class);
                if (vibrator != null && vibrator.hasVibrator()) vibrator.vibrate(success ? 180L : 350L);
            }
        }
    }

    private static void broadcast(Context context, Job job) {
        context.sendBroadcast(new Intent(ACTION_EVENT).setPackage(context.getPackageName())
                .putExtra(EXTRA_STATE, job.state.name())
                .putExtra(EXTRA_CONVERSATION_ID, job.conversationId)
                .putExtra(EXTRA_RESPONSE_ID, job.responseId)
                .putExtra(EXTRA_ATTEMPT, job.attempt));
    }

    private static final class Notices extends ContextWrapper {
        final NotificationManager notifications;

        Notices(Context base) {
            super(base);
            notifications = getSystemService(NotificationManager.class);
            createNotificationChannels();
        }

        Notification progressNotification(Job job) {
            int attempt = job.attempt;
            boolean retrying = job.state == State.RETRYING;
            Intent cancel = new Intent(this, StopReceiver.class).putExtra(REQUEST, job.requestId)
                    .setData(android.net.Uri.parse("ning:stop/" + job.requestId));
            PendingIntent cancelIntent = PendingIntent.getBroadcast(this, 1, cancel, PendingIntent.FLAG_IMMUTABLE);
            String text = getString(
                    retrying ? R.string.image_job_retrying : R.string.image_job_running,
                    attempt);
            return builder(CHANNEL_PROGRESS, job)
                    .setContentTitle("NING · 生图任务")
                    .setContentText(text)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setProgress(0, 0, true)
                    .addAction(android.R.drawable.ic_media_pause, getString(R.string.stop), cancelIntent)
                    .build();
        }

        private Notification resultNotification(Job job, String title, boolean success) {
            return builder(CHANNEL_RESULTS, job)
                    .setContentTitle(title)
                    .setContentText(success ? "点击进入 NING 查看图片" : "请进入 NING 查看错误并重试")
                    .setOnlyAlertOnce(true)
                    .setAutoCancel(true)
                    .setCategory(Notification.CATEGORY_STATUS)
                    .setContentIntent(openAppIntent(job))
                    .build();
        }

        private Notification.Builder builder(String channel, Job job) {
            Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(this, channel)
                    : new Notification.Builder(this);
            return builder
                    .setSmallIcon(android.R.drawable.ic_menu_gallery)
                    .setColor(getColor(R.color.accent))
                    .setContentIntent(openAppIntent(job))
                    .setCategory(Notification.CATEGORY_PROGRESS)
                    .setVisibility(Notification.VISIBILITY_PRIVATE);
        }

        private PendingIntent openAppIntent(Job job) {
            Intent open = new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra("open_image_workspace", true);
            if (job != null) {
                open.putExtra(EXTRA_CONVERSATION_ID, job.conversationId);
            }
            return PendingIntent.getActivity(
                    this,
                    2,
                    open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        }

        private void createNotificationChannels() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || notifications == null) return;
            NotificationChannel progress = new NotificationChannel(
                    CHANNEL_PROGRESS,
                    getString(R.string.image_job_channel),
                    NotificationManager.IMPORTANCE_LOW);
            progress.setDescription("显示正在后台执行的生图任务");
            progress.setSound(null, null);
            notifications.createNotificationChannel(progress);

            NotificationChannel results = new NotificationChannel(
                    CHANNEL_RESULTS,
                    "生图完成提醒",
                    NotificationManager.IMPORTANCE_DEFAULT);
            results.enableVibration(true);
            notifications.createNotificationChannel(results);
        }

    }

    private static String duration(long startedAt) {
        long seconds = Math.max(0L, (SystemClock.elapsedRealtime() - startedAt) / 1000L);
        return seconds + " 秒";
    }

    private static final class Job {
        String conversationId;
        String responseId;
        String prompt;
        String size;
        String quality;
        String referenceJson;
        String requestId = java.util.UUID.randomUUID().toString();
        State state = State.CREATED;
        String workId = "";
        boolean submitted;
        int attempt = 1;
        long startedAt;

        static Job fromJson(String value) {
            if (value == null || value.isEmpty()) return null;
            try {
                JSONObject json = new JSONObject(value);
                Job job = new Job();
                job.conversationId = json.optString("conversation_id");
                job.responseId = json.optString("response_id");
                job.prompt = json.optString("prompt");
                job.size = json.optString("size");
                job.quality = json.optString("quality");
                job.referenceJson = json.optString("reference");
                job.submitted = json.optBoolean("submitted", json.optBoolean("sent", true));
                job.state = State.valueOf(json.optString("state", "CREATED"));
                job.workId = json.optString("work_id");
                job.requestId = json.optString("request_id", job.requestId);
                job.attempt = Math.max(1, json.optInt("attempt", 1));
                job.startedAt = json.optLong("started_at", 0L);
                return job.valid() ? job : null;
            } catch (Exception ignored) {
                return null;
            }
        }

        JSONObject toJson() {
            try {
                return new JSONObject()
                        .put("conversation_id", conversationId)
                        .put("response_id", responseId)
                        .put("prompt", prompt)
                        .put("size", size)
                        .put("quality", quality)
                        .put("reference", referenceJson == null ? "" : referenceJson)
                        .put("state", state.name())
                        .put("work_id", workId)
                        .put("submitted", submitted)
                        .put("request_id", requestId)
                        .put("attempt", attempt)
                        .put("started_at", startedAt);
            } catch (Exception ignored) {
                return new JSONObject();
            }
        }

        ChatMessage reference() {
            if (referenceJson == null || referenceJson.isEmpty()) return null;
            try {
                return ChatMessage.fromJson(new JSONObject(referenceJson));
            } catch (Exception ignored) {
                return null;
            }
        }

        boolean valid() {
            return conversationId != null && !conversationId.isEmpty()
                    && responseId != null && !responseId.isEmpty()
                    && prompt != null && !prompt.trim().isEmpty();
        }
    }
}
