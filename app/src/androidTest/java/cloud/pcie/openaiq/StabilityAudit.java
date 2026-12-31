package cloud.pcie.openaiq;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.SystemClock;
import android.widget.EditText;
import android.widget.ListView;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import okhttp3.*;
import org.json.JSONObject;

/** Only the isolated debug app is touched. All provider traffic terminates at an OkHttp fixture. */
final class StabilityAudit {
    private final Instrumentation test;
    private final Context app;
    private final AtomicInteger posts = new AtomicInteger();
    private final AtomicInteger chatCalls = new AtomicInteger();
    private final Set<String> keys = new HashSet<>();
    private final CountDownLatch entered = new CountDownLatch(1);
    private volatile String mode = "";
    private String png;
    private final AppSettings config = new AppSettings("https://fixture.invalid/v1","fixture","chat","image","");

    StabilityAudit(Instrumentation test) {
        this.test = test;
        app = test.getTargetContext();
    }

    private static void check(boolean ok, String step) {
        if (!ok) throw new AssertionError(step);
    }

    void run() throws Exception {
        check(app.getPackageName().endsWith(".debug"),"debug only");
        AppSettings prior = AppSettings.load(app);
        OkHttpClient chat = Network.CHAT, image = Network.IMAGE, read = Network.READ;
        Bitmap pixel = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        pixel.compress(Bitmap.CompressFormat.PNG,100,bytes);
        pixel.recycle();
        png = android.util.Base64.encodeToString(bytes.toByteArray(), android.util.Base64.NO_WRAP);
        try {
            config.save(app);
            Network.CHAT = Network.IMAGE = Network.READ = Network.defaults().addInterceptor(this::fixture).build();
            new UpgradeAudit().run(app,test.getContext());
            chat();
            Activity visible = open(MainActivity.class);
            try {
                SystemClock.sleep(600);
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    test.getUiAutomation().grantRuntimePermission(app.getPackageName(),android.Manifest.permission.RECORD_AUDIO);
                    if (android.os.Build.VERSION.SDK_INT >= 33)
                        test.getUiAutomation().grantRuntimePermission(app.getPackageName(),android.Manifest.permission.POST_NOTIFICATIONS);
                    microphone();
                }
                images();
            } finally { test.runOnMainSync(visible::finish); }
            test.waitForIdleSync();
            screens();
        } finally {
            Network.CHAT = chat;
            Network.IMAGE = image;
            Network.READ = read;
            prior.save(app);
        }
    }

    private Response fixture(Interceptor.Chain chain) throws IOException {
        Request request = chain.request();
        String path = request.url().encodedPath();
        if (request.body() != null) request.body().writeTo(new okio.Buffer());
        String type = "application/json";
        int status = 200;
        String body;
        if (path.endsWith("/models")) body = "{\"data\":[{\"id\":\"chat\"}]}";
        else if (path.endsWith("/search")) body = "{\"results\":[{\"name\":\"北京\",\"latitude\":40,\"longitude\":116}]}";
        else if (path.endsWith("/forecast")) body = "{\"current\":{\"temperature_2m\":22,\"weather_code\":0}}";
        else if (path.endsWith("/chat/completions")) {
            int index = chatCalls.incrementAndGet();
            type = "text/event-stream";
            body = "data: {\"choices\":[{\"delta\":{\"content\":\"reply"+index+"\"}}]}\n\ndata: [DONE]\n\n";
            if ("hold".equals(mode)) {
                entered.countDown();
                while (!chain.call().isCanceled()) SystemClock.sleep(10);
                throw new IOException("cancelled");
            }
        } else if (path.endsWith("/images/generations")) {
            int n = posts.incrementAndGet();
            keys.add(request.header("Idempotency-Key"));
            if ("lost".equals(mode)) throw new EOFException();
            if ("always".equals(mode) || ("once".equals(mode) && n == 1)) status = 503;
            body = status == 200 ? "{\"data\":[{\"b64_json\":\""+png+"\"}]}" : "{}";
        } else throw new IOException("unexpected endpoint");
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status)
                .message("fixture").header("Content-Type", type).body(ResponseBody.create(body,MediaType.get(type))).build();
    }

    private void chat() throws Exception {
        OpenAiClient client = new OpenAiClient(app);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        List<ChatMessage> messages = new ArrayList<>();
        try {
            for (int i=1; i<=3; i++) {
                messages.add(new ChatMessage("user","你好"));
                if (i==3) mode="hold";
                CountDownLatch done = new CountDownLatch(1);
                StringBuilder text = new StringBuilder();
                OpenAiClient.RequestHandle call = client.stream(executor,config,messages,new OpenAiClient.Listener(){
                    public void onDelta(String part) { text.append(part); }
                    public void onToolCall(OpenAiClient.ToolCall tool) { text.append("tool"); }
                    public void onComplete() { done.countDown(); }
                    public void onError(String error) { text.append(error); done.countDown(); }
                });
                if (i==3) {
                    check(entered.await(5,TimeUnit.SECONDS),"pending chat");
                    call.cancel();
                    executor.submit(() -> {}).get(5,TimeUnit.SECONDS);
                    check(text.length()==0 && done.getCount()==1,"late chat");
                } else {
                    check(done.await(5, TimeUnit.SECONDS) && text.toString().equals("reply"+i),"chat "+text);
                    messages.add(new ChatMessage("assistant",text.toString()));
                }
            }
            CountDownLatch listed = new CountDownLatch(1);
            client.listModels(executor,config.chatBaseUrl,config.chatApiKey,new OpenAiClient.ModelsListener(){
                public void onSuccess(List<String> models) { if (models.contains("chat")) listed.countDown(); }
                public void onError(String error) { }
            });
            check(listed.await(5,TimeUnit.SECONDS) && chatCalls.get()==3,"models or duplicate chat");
            check(new WeatherClient(app).query("北京",1).contains("22"),"weather");
        } finally { executor.shutdownNow(); }
    }

    // Run these phases in separate instrumentation processes. No provider is contacted.
    void restartPhase(boolean prepare) throws Exception {
        check(app.getPackageName().endsWith(".debug"), "debug only");
        ConversationStore store = new ConversationStore(app);
        if (prepare) {
            check(!ImageGenerationService.snapshot(app).running, "active job");
            String id = ConversationStore.newId();
            ChatMessage reply = new ChatMessage("assistant","waiting");
            reply.mode = "image";
            reply.imagePrompt = "fixture-recovery";
            store.save(id,Arrays.asList(new ChatMessage("user","fixture"),reply),true,null);
            JSONObject pending = new JSONObject().put("conversation_id",id).put("response_id",reply.id)
                    .put("prompt",reply.imagePrompt).put("state","RUNNING").put("submitted",true)
                    .put("request_id",UUID.randomUUID().toString()).put("attempt",2);
            check(app.getSharedPreferences("image_generation_job",0).edit()
                    .putBoolean("running",true).putString("job",pending.toString()).commit(),"save");
            File dir = new File(app.getFilesDir(),"generated_images");
            dir.mkdirs();
            new File(dir,"ning-restart.part").createNewFile();
        } else {
            ImageGenerationService.Snapshot pending = ImageGenerationService.snapshot(app);
            check(pending.running && pending.attempt == 2, "missing task");
            ImageGenerationService.recover(app);
            ImageGenerationService.recover(app);
            ImageGenerationService.Snapshot saved = ImageGenerationService.snapshot(app);
            check(saved.state == ImageGenerationService.State.UNKNOWN && saved.attempt==2
                    && saved.requestId.equals(pending.requestId), "unsafe restart");
            check(store.findMessage(saved.conversationId, saved.responseId).content.contains("未确认"), "missing warning");
            check(!new File(app.getFilesDir(),"generated_images/ning-restart.part").exists(), "temp file");
            store.deleteConversation(saved.conversationId);
        }
    }

    private void images() throws Exception {
        ConversationStore store = new ConversationStore(app);
        String old = store.activeConversationId();
        for (String scenario : new String[]{"ok","once","always","stop","lost","restart"}) {
            android.util.Log.i("NingAudit","image " + scenario);
            String id = ConversationStore.newId();
            ChatMessage answer = new ChatMessage("assistant","waiting");
            answer.mode = "image";
            answer.imagePrompt = "fixture";
            answer.imageSize = "auto";
            answer.imageQuality = "medium";
            store.save(id,Arrays.asList(new ChatMessage("user","fixture"),answer),true,null);
            posts.set(0);
            keys.clear();
            mode = scenario.equals("stop") ? "always" : scenario;
            if (scenario.equals("restart")) {
                JSONObject persisted = new JSONObject().put("conversation_id",id).put("response_id",answer.id)
                        .put("prompt","fixture").put("state","RUNNING").put("submitted",true)
                        .put("request_id",UUID.randomUUID().toString());
                app.getSharedPreferences("image_generation_job",0).edit().putString("job",persisted.toString())
                        .putBoolean("running",true).commit();
                ImageGenerationService.recover(app);
            } else ImageGenerationService.start(app,id,answer,null);
            if (scenario.equals("stop")) {
                try {
                    ImageGenerationService.start(app,id,answer,null);
                    throw new AssertionError("duplicate image");
                } catch (IllegalStateException expected) { }
                ImageGenerationService.cancel(app);
                ImageGenerationService.cancel(app);
            }
            long until = SystemClock.elapsedRealtime()+100000;
            while (ImageGenerationService.snapshot(app).running && SystemClock.elapsedRealtime()<until)
                SystemClock.sleep(100);
            ImageGenerationService.Snapshot result = ImageGenerationService.snapshot(app);
            String expected = scenario.equals("always") ? "FAILED" : scenario.equals("stop") ? "CANCELLED"
                    : scenario.equals("lost") || scenario.equals("restart") ? "UNKNOWN" : "SUCCEEDED";
            ChatMessage saved = store.findMessage(id,answer.id);
            check(expected.equals(result.state.name()),scenario+" "+result.state+" "+saved.content);
            int count = scenario.equals("always") ? 3 : scenario.equals("once") ? 2 : scenario.equals("restart") ? 0 : 1;
            check((scenario.equals("stop") ? posts.get()<=1 : posts.get()==count)
                    && keys.size()<=1 && !keys.contains(null), "number of submissions " +scenario);
            ImageGenerationService.recover(app);
            ImageGenerationService.recover(app);
            check(!ImageGenerationService.snapshot(app).running, "replayed "+scenario);
            android.service.notification.StatusBarNotification[] notes =
                    app.getSystemService(android.app.NotificationManager.class).getActiveNotifications();
            int results = 0, progress = 0;
            for (android.service.notification.StatusBarNotification note : notes) {
                if (note.getId()==3102) results++;
                if (note.getId()==3101) progress++;
            }
            check(results<=1 && progress<=1,"duplicate notifications");
            if (scenario.equals("once")) check(results==1,"missing result notification");
            store.deleteConversation(id);
            if (expected.equals("SUCCEEDED")) {
                check(saved.hasGeneratedImage() && !store.linkedImages().contains(saved.imageUri),"dangling image");
                check(new File(Uri.parse(saved.imageUri).getPath()).delete(), "delete fixture image");
            }
        }
        if (!old.isEmpty()) store.selectConversation(old);
    }

    private void microphone() throws Exception {
        AtomicReference<String> error = new AtomicReference<>();
        VoiceConversationController mic = new VoiceConversationController(app,new VoiceConversationController.Listener() {
            public void onStateChanged(VoiceConversationController.State state) { }
            public void onPartialResult(String text) { error.set("unexpected transcript"); }
            public void onResult(String text) { error.set("unexpected transcript"); }
            public void onError(String reason) { error.set(reason); }
        });
        try {
            test.runOnMainSync(mic::start);
            java.lang.reflect.Field current = VoiceConversationController.class.getDeclaredField("currentSession");
            current.setAccessible(true);
            Object session = current.get(mic);
            check(session != null, "no audio session");
            java.lang.reflect.Field field = session.getClass().getDeclaredField("recorder");
            field.setAccessible(true);
            long deadline=SystemClock.elapsedRealtime()+3000;
            boolean recording = false;
            while (error.get()==null && SystemClock.elapsedRealtime()<deadline) {
                android.media.AudioRecord recorder = (android.media.AudioRecord)field.get(session);
                if (recorder != null && recorder.getRecordingState() == android.media.AudioRecord.RECORDSTATE_RECORDING) {
                    recording = true;
                    break;
                }
                SystemClock.sleep(10);
            }
            test.runOnMainSync(mic::cancel);
            check(recording && error.get()==null,"mic "+error.get());
            SystemClock.sleep(300);
            check(!mic.isActive() && field.get(session)==null, "recorder not released");
        } finally { test.runOnMainSync(mic::release); }
    }

    private Activity open(Class<?> type) {
        return test.startActivitySync(new Intent(app,type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void screens() throws Exception {
        check(Live2DAvatarView.local(Uri.parse("https://ning.local/v1/live2d/a"),"/v1/live2d/"),"allowed");
        for (String url : new String[]{"file:///v1/live2d/x","https://ning.local.evil/v1/live2d/a",
                "https://ning.local/v1/live2d/%2e%2e/x","https://ning.local/v2/live2d/a"})
            check(!Live2DAvatarView.local(Uri.parse(url),"/v1/live2d/"),"denied");
        String session = ConversationStore.newId();
        ConversationStore historyStore = new ConversationStore(app);
        historyStore.save(session,Arrays.asList(new ChatMessage("user","test"),
                new ChatMessage("assistant","test reply")),true,null);
        Activity main = open(MainActivity.class);
        SystemClock.sleep(800);
        Activity history = open(HistoryActivity.class);
        SystemClock.sleep(300);
        test.runOnMainSync(history::finish);
        SystemClock.sleep(450);
        test.runOnMainSync(() -> {
            main.findViewById(R.id.conversationViewButton).performClick();
            ((EditText)main.findViewById(R.id.messageInput)).setText("draft");
        });
        Instrumentation.ActivityMonitor monitor = test.addMonitor(MainActivity.class.getName(),null,false);
        test.runOnMainSync(() -> main.setRequestedOrientation(
                main.getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
                ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT));
        Activity restored = monitor.waitForActivityWithTimeout(10000);
        test.removeMonitor(monitor);
        check(restored != null && restored != main,"activity recreation");
        SystemClock.sleep(700);
        test.runOnMainSync(() -> {
            check(((EditText)restored.findViewById(R.id.messageInput)).getText().toString().equals("draft"),"draft lost");
            restored.finish();
        });
        check(session.equals(historyStore.activeConversationId()) && historyStore.load().size()==2,"session lost");
        historyStore.save(session,Collections.emptyList(),false,null);
        check(historyStore.load(session).isEmpty(),"turn removal");
        Activity again = open(MainActivity.class);
        SystemClock.sleep(500);
        test.runOnMainSync(again::finish);
        Activity library = open(AvatarLibraryActivity.class);
        try {
            List<AvatarCatalog.Avatar> catalog = AvatarCatalog.load(app);
            java.lang.reflect.Field low = Live2DAvatarView.class.getDeclaredField("lowMemory");
            low.setAccessible(true);
            test.runOnMainSync(() -> {
                try { low.setBoolean(library.findViewById(R.id.avatarLibraryPreview),true); }
                catch (Exception failure) { throw new AssertionError(failure); }
            });
            for (int i=0; i<11; i++) {
                int index=i;
                test.runOnMainSync(() -> {
                    ListView list=library.findViewById(R.id.avatarList);
                    list.performItemClick(null,index,list.getItemIdAtPosition(index));
                });
                AtomicBoolean ready = new AtomicBoolean();
                long deadline=SystemClock.elapsedRealtime()+15000;
                do {
                    SystemClock.sleep(120);
                    test.runOnMainSync(() -> ready.set(((Live2DAvatarView)library.findViewById(
                            R.id.avatarLibraryPreview)).isReadyForModel(catalog.get(index).id)));
                } while (!ready.get() && SystemClock.elapsedRealtime()<deadline);
                check(ready.get(),"switch "+index);
                if (index==10) test.runOnMainSync(() -> {
                    Live2DAvatarView view = library.findViewById(R.id.avatarLibraryPreview);
                    check(view.getUrl().contains("lowRam=1"), "low memory mode");
                });
                test.runOnMainSync(() -> {
                    library.findViewById(R.id.libraryViewToggleButton).performClick();
                    library.findViewById(R.id.libraryPortraitButton).performClick();
                });
            }
        } finally { test.runOnMainSync(library::finish); }
    }
}