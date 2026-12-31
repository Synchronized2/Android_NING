package cloud.pcie.openaiq;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.drawable.Drawable;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ImageButton;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.LinearLayoutManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final String STATE_MESSAGES = "messages";
    private static final String STATE_DRAFT = "draft";
    private static final String STATE_IMAGE_URI = "image_uri";
    private static final String STATE_IMAGE_MIME = "image_mime";
    private static final String STATE_IMAGE_NAME = "image_name";
    private static final String STATE_DOWNLOAD_URI = "download_uri";
    private static final String STATE_DOWNLOAD_MIME = "download_mime";
    private static final String STATE_DOWNLOAD_NAME = "download_name";
    private static final int REQUEST_PICK_IMAGE = 41;
    private static final int REQUEST_SAVE_IMAGE = 42;
    private static final int REQUEST_HISTORY = 43;
    private static final int REQUEST_RECORD_AUDIO = 44;
    private static final int REQUEST_LOCATION = 45;
    private static final int REQUEST_NOTIFICATIONS = 46;
    private static final long MAX_IMAGE_BYTES = 10L * 1024L * 1024L;
    private static final long LOCATION_CACHE_MAX_AGE_MS = 30L * 60L * 1000L;
    private static final long LOCATION_TIMEOUT_MS = 12_000L;
    private static final String MODE_WEATHER = "weather";

    private final ArrayList<ChatMessage> messages = new ArrayList<>();
    private AvatarController avatars;
    private final android.os.Handler streamUiHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean streamRefreshPending;
    private final Runnable streamRefresh = () -> {
        streamRefreshPending = false;
        flushBuffer();
        int index = messages.indexOf(this.chat.activeMessage);
        if (index >= 0) {
            this.adapter.notifyItemChanged(index, "content");
            scrollIfFollowing();
        }
        updateAvatarDialog();
    };
    private final ExecutorService fileExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ChatRepository chat;
    private WeatherUseCase weather;
    private int locationTicket;
    private DeviceActionUseCase devices;
    private ConversationStore conversationStore;
    private final VoiceConversationUseCase voice = new VoiceConversationUseCase(this::resumeListening);

    private MessageAdapter adapter;
    private RecyclerView messageList;
    private String chatId = "";
    private boolean loadingHistory = true;
    private int loadToken;
    private ImageGenerationRepository imageJobs;
    private boolean follow = true;
    private EditText messageInput;
    private ImageButton attachmentButton;
    private Button chatButton;
    private Button imageButton;
    private ImageButton sendButton;
    private TextView statusText;
    private TextView activeModelText;
    private View voiceControls;
    private View composerRow;
    private View voiceModeButton;
    private ImageButton keyboardButton;
    private ImageButton audioActionButton;
    private ImageButton viewToggleButton;
    private View avatarDialog;
    private TextView avatarDialogRole;
    private TextView avatarDialogText;
    private View avatarStage;
    private TextView avatarStatusText;
    private TextView voiceStatusText;
    private ImageButton voiceButton;
    private int lakeFill;
    private View attachmentBar;
    private ImageView attachmentPreview;
    private TextView attachmentText;
    private String pendingImageUri = "";
    private String pendingImageMime = "";
    private String pendingImageName = "";
    private String selectedMode = ChatMessage.MODE_CHAT;
    private boolean interactiveTextInput;
    private View chatViewSwitcher;
    private Button characterViewButton;
    private TextView conversationViewButton;
    private ImageWorkbenchView imageWorkbench;
    private boolean avatarFullBody;
    private boolean activeAvatarSupportsViewModes = true;
    private String pendingDownloadUri = "";
    private String pendingDownloadMime = "image/png";
    private String pendingDownloadName = "ning-image.png";
    private boolean forceSpeakNextReply;
    private boolean foreground;

    private void resumeListening() {
        if (!voice.continuous || !foreground || chat.busy || !avatarEnabled || interactiveTextInput
                || !ChatMessage.MODE_CHAT.equals(selectedMode) || voice.player.isActive()
                || voice.recorder.isActive()) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            endVoiceLoop();
            return;
        }
        voice.recorder.start();
    }

    private void endVoiceLoop() {
        voice.stopListening();
        if (voiceStatusText != null) voiceStatusText.setText(R.string.tap_to_talk);
    }
    private boolean avatarReady;
    private boolean avatarEnabled;
    private String avatarDisplayName = "Hiyori";
    private String activeAvatarId = "";
    private SpeechController.State speechState = SpeechController.State.IDLE;
    private ChatMessage speechDisplayMessage;
    private String speechDisplayText = "";
    private boolean showAvatarWelcomeOnLaunch;
    private LocationManager locationManager;
    private LocationListener activeLocationListener;
    private Runnable locationTimeout;
    private Location fallbackLocation;
    private int pendingLocationWeatherDays = 3;
    private int pendingLocationWeatherGeneration = -1;
    private boolean imageJobReceiverRegistered;
    private final BroadcastReceiver imageJobReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            handleImageJobEvent(intent);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        chat = new ChatRepository(this);
        weather = new WeatherUseCase(this);
        showAvatarWelcomeOnLaunch = savedInstanceState == null;
        devices = new DeviceActionUseCase(this);
        conversationStore = new ConversationStore(this);
        imageJobs = new ImageGenerationRepository(this, conversationStore);
        avatars = new AvatarController(findViewById(R.id.live2dAvatar));
        avatarStage = findViewById(R.id.avatarStage);
        avatarStatusText = findViewById(R.id.avatarStatusText);
        voiceStatusText = findViewById(R.id.voiceStatusText);
        voiceButton = findViewById(R.id.voiceButton);
        avatars.view.setListener(new Live2DAvatarView.Listener() {
            @Override
            public void onReady(String modelName) {
                avatarReady = true;
                updateAvatarState();
            }

            @Override
            public void onError(String message) {
                avatarReady = false;
                avatarStatusText.setText("加载失败");
                Toast.makeText(MainActivity.this,
                        getString(R.string.avatar_failed) + "：" + message,
                        Toast.LENGTH_LONG).show();
            }
        });
        voice.player = new SpeechController(this, new SpeechController.Listener() {
            @Override
            public void onStateChanged(ChatMessage message, SpeechController.State state, int attempt) {
                speechState = state;
                if (state == SpeechController.State.IDLE) {
                    if (voice.continuous && voice.recorder != null) {
                        if (voice.recorder.monitoring()) voice.recorder.cancel();
                        voice.scheduleResume();
                    }
                    speechDisplayMessage = null;
                    speechDisplayText = "";
                }
                refreshMessages(false);
                updateModeViews();
                if (state == SpeechController.State.PREPARING) {
                    avatars.view.setSpeaking(false);
                    updateAvatarState();
                    statusText.setText(attempt == 1
                            ? getString(R.string.speech_preparing)
                            : getString(R.string.speech_retrying, attempt));
                } else if (state == SpeechController.State.PLAYING) {
                    if (voice.continuous && foreground && !voice.recorder.isActive()) {
                        voiceStatusText.setText("连续对话中 · 点麦克风打断");
                        voice.recorder.start(true);
                    }
                    avatars.view.setSpeaking(true);
                    setAvatarState("answering", R.string.avatar_speaking);
                    statusText.setText(getString(R.string.tts_preview_playing));
                } else {
                    avatars.view.setSpeaking(false);
                    updateAvatarState();
                    updateNodeStatus();
                }
            }

            @Override
            public void onPlaybackText(ChatMessage message, String text) {
                speechDisplayMessage = text == null || text.isEmpty() ? null : message;
                speechDisplayText = text == null ? "" : text;
                updateAvatarDialog();
            }

            @Override
            public void onFailure(ChatMessage message, String error) {
                endVoiceLoop();
                speechState = SpeechController.State.IDLE;
                refreshMessages(false);
                updateModeViews();
                avatars.view.setSpeaking(false);
                updateAvatarState();
                updateNodeStatus();
                Toast.makeText(
                        MainActivity.this,
                        getString(R.string.speech_failed, error),
                        Toast.LENGTH_LONG).show();
            }
        });

        messageList = findViewById(R.id.messageList);
        messageInput = findViewById(R.id.messageInput);
        attachmentButton = findViewById(R.id.attachmentButton);
        chatButton = findViewById(R.id.chatButton);
        imageButton = findViewById(R.id.imageButton);
        sendButton = findViewById(R.id.sendButton);
        statusText = findViewById(R.id.statusText);
        activeModelText = findViewById(R.id.activeModelText);
        voiceControls = findViewById(R.id.voiceControls);
        composerRow = findViewById(R.id.composerRow);
        voiceModeButton = findViewById(R.id.voiceModeButton);
        keyboardButton = findViewById(R.id.keyboardButton);
        audioActionButton = findViewById(R.id.audioActionButton);
        viewToggleButton = findViewById(R.id.viewToggleButton);
        avatarDialog = findViewById(R.id.avatarDialog);
        avatarDialogRole = findViewById(R.id.avatarDialogRole);
        avatarDialogText = findViewById(R.id.avatarDialogText);
        attachmentBar = findViewById(R.id.attachmentBar);
        attachmentPreview = findViewById(R.id.attachmentPreview);
        attachmentText = findViewById(R.id.attachmentText);
        createWorkspaceViews();
        setupLake();
        voice.recorder = new VoiceConversationController(this,
                new VoiceConversationController.Listener() {
                    @Override
                    public void onStateChanged(VoiceConversationController.State state) {
                        updateVoiceState(state);
                    }

                    @Override
                    public void onSpeechDetected() {
                        if (!voice.continuous || !foreground) { endVoiceLoop(); return; }
                        if (chat.busy) stopGeneration();
                        voice.player.stop();
                    }

                    @Override
                    public void onPartialResult(String text) {
                        // Partial transcripts can be revised or cancelled. Keep the draft intact.
                        voiceStatusText.setText(text.length() <= 24 ? text : "…" + text.substring(text.length() - 24));
                    }

                    @Override
                    public void onResult(String text) {
                        messageInput.setText(text);
                        messageInput.setSelection(messageInput.length());
                        submitVoiceMessage();
                    }

                    @Override
                    public void onError(String message) {
                        endVoiceLoop();
                        updateVoiceState(VoiceConversationController.State.IDLE);
                        Toast.makeText(MainActivity.this,
                                getString(R.string.voice_failed, message),
                                Toast.LENGTH_LONG).show();
                    }
                });
        adapter = new MessageAdapter(this, messages, new MessageAdapter.Actions() {
            @Override
            public void onRetry(int position) {
                retryMessage(position);
            }

            @Override
            public void onOpenImage(ChatMessage message) {
                openImage(message);
            }

            @Override
            public void onDownloadImage(ChatMessage message) {
                requestImageDownload(message);
            }

            @Override
            public void onDrawFrom(ChatMessage message) {
                if (imageJobs.running()) {
                    Toast.makeText(MainActivity.this,"已有图片正在生成",Toast.LENGTH_SHORT).show();
                    return;
                }
                Runnable apply = () -> {
                    imageWorkbench.setDraft(message.content);
                    setSelectedMode(ChatMessage.MODE_IMAGE);
                };
                if (imageWorkbench.description().isEmpty()) apply.run();
                else new android.app.AlertDialog.Builder(MainActivity.this)
                        .setMessage("使用这段回复替换当前图片描述？")
                        .setNegativeButton("取消",null)
                        .setPositiveButton("替换",(d,w) -> apply.run()).show();
            }

            @Override
            public void onDelete(ChatMessage message) {
                confirmDeleteMessage(message);
            }

            @Override
            public void onSpeak(ChatMessage message) {
                voice.player.toggle(message, AppSettings.load(MainActivity.this));
            }

            @Override
            public boolean isSpeaking(ChatMessage message) {
                return voice.player.isActive(message);
            }
        });
        messageList.setLayoutManager(new LinearLayoutManager(this));
        messageList.setItemAnimator(null);
        messageList.setAdapter(adapter);
        messageList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(RecyclerView list, int dx, int dy) {
                if (dy < 0) follow = false;
                else if (!list.canScrollVertically(1)) follow = true;
            }
        });

        restoreState(savedInstanceState);
        reloadHistory(savedInstanceState == null ? getIntent().getStringExtra(ImageGenerationService.EXTRA_CONVERSATION_ID)
                : savedInstanceState.getString("conversation_id"));
        imageWorkbench.restoreState(savedInstanceState);
        interactiveTextInput = savedInstanceState != null && savedInstanceState.getBoolean("chat_list_view");

        chatButton.setOnClickListener(view -> setChatView(true));
        imageButton.setOnClickListener(view -> setSelectedMode(ChatMessage.MODE_IMAGE));
        sendButton.setOnClickListener(view -> {
            if (chat.busy) {
                stopGeneration();
            } else if (ChatMessage.MODE_IMAGE.equals(selectedMode)) {
                sendImageMessage();
            } else {
                sendChatMessage();
            }
        });
        attachmentButton.setOnClickListener(view -> pickImage());
        voiceButton.setOnLongClickListener(view -> {
            endVoiceLoop();
            if (chat.busy) stopGeneration();
            voice.player.stop();
            return true;
        });
        voiceButton.setOnClickListener(view -> toggleVoiceConversation());
        keyboardButton.setOnClickListener(view -> showInteractiveKeyboard());
        voiceModeButton.setOnClickListener(view -> returnToVoiceMode());
        audioActionButton.setOnClickListener(view -> onInteractiveAudioAction());
        viewToggleButton.setOnClickListener(view -> toggleAvatarViewMode());
        findViewById(R.id.removeAttachmentButton).setOnClickListener(view -> clearPendingImage());
        messageInput.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                if (ChatMessage.MODE_IMAGE.equals(selectedMode)) {
                    sendImageMessage();
                } else {
                    sendChatMessage();
                }
                return true;
            }
            return false;
        });
        findViewById(R.id.historyButton).setOnClickListener(view -> {
            endVoiceLoop();
            if (chat.busy) stopGeneration();
            startActivityForResult(new Intent(this, HistoryActivity.class), REQUEST_HISTORY);
        });
        findViewById(R.id.newConversationButton).setOnClickListener(view -> startNewConversation());
        findViewById(R.id.titleSettingsButton).setOnClickListener(view -> {
            endVoiceLoop();
            startActivity(new Intent(this, SettingsActivity.class));
        });

        AppSettings settings = AppSettings.load(this);
        boolean openImageWorkspace = getIntent().getBooleanExtra("open_image_workspace", false);
        setSelectedMode(openImageWorkspace ? ChatMessage.MODE_IMAGE
                : savedInstanceState == null ? ChatMessage.MODE_CHAT
                : savedInstanceState.getString("selected_workspace", ChatMessage.MODE_CHAT));
        if (!settings.isChatConfigured() && !settings.isImageConfigured() && savedInstanceState == null) {
            startActivity(new Intent(this, SettingsActivity.class));
        }
    }

    @Override
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(ImageGenerationService.ACTION_EVENT);
        androidx.core.content.ContextCompat.registerReceiver(this, imageJobReceiver, filter,
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
        imageJobReceiverRegistered = true;
        syncImageJobState();
    }

    @Override
    protected void onResume() {
        super.onResume();
        foreground = true;
        avatars.view.onResume();
        applyAvatarSettings();
        updateNodeStatus();
    }

    @Override
    protected void onPause() {
        foreground = false;
        endVoiceLoop();
        avatars.view.onPause();
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (!loadingHistory) outState.putString("conversation_id", chatId);
        outState.putString(STATE_DRAFT, messageInput.getText().toString());
        outState.putBoolean("chat_list_view", interactiveTextInput);
        outState.putString("selected_workspace", selectedMode);
        imageWorkbench.saveState(outState);
        outState.putString(STATE_IMAGE_URI, pendingImageUri);
        outState.putString(STATE_IMAGE_MIME, pendingImageMime);
        outState.putString(STATE_IMAGE_NAME, pendingImageName);
        outState.putString(STATE_DOWNLOAD_URI, pendingDownloadUri);
        outState.putString(STATE_DOWNLOAD_MIME, pendingDownloadMime);
        outState.putString(STATE_DOWNLOAD_NAME, pendingDownloadName);
    }

    @Override
    protected void onStop() {
        if (imageJobReceiverRegistered) {
            unregisterReceiver(imageJobReceiver);
            imageJobReceiverRegistered = false;
        }
        endVoiceLoop();
        voice.player.stop();
        if (chat.busy) { flushBuffer(); saveConversation(); }
        super.onStop();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent.getBooleanExtra("open_image_workspace", false)) {
            reloadHistory(intent.getStringExtra(ImageGenerationService.EXTRA_CONVERSATION_ID));
            setSelectedMode(ChatMessage.MODE_IMAGE);

        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW) ChatImages.trim();
    }

    @Override
    protected void onDestroy() {
        chat.requestGeneration++;
        streamUiHandler.removeCallbacksAndMessages(null);
        cancelLocationLookup();
        chat.cancel();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        weather.close();
        devices.close();
        chat.close();
        mainHandler.removeCallbacksAndMessages(null);

        fileExecutor.shutdownNow();
        voice.close();
        avatars.close();
        imageWorkbench.release();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode,
            String[] permissions,
            int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_LOCATION) {
            int generation = pendingLocationWeatherGeneration;
            int days = pendingLocationWeatherDays;
            pendingLocationWeatherGeneration = -1;
            if (grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED
                    && chat.busy
                    && generation == chat.requestGeneration) {
                startLocationLookup(days, generation);
            } else if (chat.busy && generation == chat.requestGeneration) {
                failWeatherRequest(
                        "未获得定位权限。请允许近似位置权限，或直接告诉我要查询的城市。");
            }
            return;
        }
        if (requestCode == REQUEST_NOTIFICATIONS) {
            if (grantResults.length == 0
                    || grantResults[0] != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(
                        this,
                        R.string.notification_permission_denied,
                        Toast.LENGTH_LONG).show();
            }
            return;
        }
        if (requestCode != REQUEST_RECORD_AUDIO) {
            return;
        }
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startVoiceConversation();
        } else {
            Toast.makeText(this, R.string.voice_permission_denied, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_HISTORY) {
            if (resultCode == RESULT_OK) {
                reloadHistory(null);
            }
            return;
        }
        if (requestCode == REQUEST_SAVE_IMAGE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                saveImageTo(data.getData());
            }
            return;
        }
        if (requestCode != REQUEST_PICK_IMAGE || resultCode != RESULT_OK || data == null) {
            return;
        }
        Uri uri = data.getData();
        if (uri == null) {
            return;
        }
        try {
            if ((data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0) {
                getContentResolver().takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
        } catch (SecurityException ignored) {
            // The provider may grant access for the current app lifetime only.
        }

        ImageInfo info = readImageInfo(uri);
        if (!isSupportedReferenceImage(info.mime)) {
            Toast.makeText(this, "仅支持 JPEG、PNG 或 WebP 图片", Toast.LENGTH_LONG).show();
            return;
        }
        if (info.size > MAX_IMAGE_BYTES) {
            Toast.makeText(this, "图片不能超过 10 MB", Toast.LENGTH_LONG).show();
            return;
        }
        pendingImageUri = uri.toString();
        pendingImageMime = info.mime;
        pendingImageName = info.name;
        showPendingImage();
    }

    private void toggleVoiceConversation() {
        if (loadingHistory) return;
        if (voice.recorder.monitoring()) voice.recorder.cancel();
        if (chat.busy) stopGeneration();
        if (voice.recorder.isActive()) {
            voice.recorder.finish();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{Manifest.permission.RECORD_AUDIO},
                    REQUEST_RECORD_AUDIO);
            return;
        }
        startVoiceConversation();
    }

    private void startVoiceConversation() {
        if (chat.busy) {
            return;
        }
        voice.player.stop();
        messageInput.setText("");
        hideKeyboard();
        voice.continuous = getSharedPreferences("voice_options", MODE_PRIVATE).getBoolean("continuous", false);
        voice.recorder.start();
    }

    private void showInteractiveKeyboard() {
        setChatView(true);
        messageInput.requestFocus();
        InputMethodManager manager = getSystemService(InputMethodManager.class);
        if (manager != null) {
            manager.showSoftInput(messageInput, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void returnToVoiceMode() {
        setChatView(false);
    }

    private void setChatView(boolean conversation) {
        if (conversation) endVoiceLoop();
        interactiveTextInput = conversation;
        setSelectedMode(ChatMessage.MODE_CHAT);
    }

    private void onInteractiveAudioAction() {
        if (voice.continuous) { endVoiceLoop(); voice.player.stop(); if (chat.busy) stopGeneration(); return; }
        if (chat.busy) {
            stopGeneration();
            return;
        }
        if (voice.player.isActive()) {
            voice.player.stop();
            return;
        }
        for (int index = messages.size() - 1; index >= 0; index--) {
            ChatMessage message = messages.get(index);
            if (ChatMessage.ROLE_ASSISTANT.equals(message.role) && message.isSpeakable()) {
                voice.player.speak(message, AppSettings.load(this));
                return;
            }
        }
    }

    private void toggleAvatarViewMode() {
        if (!activeAvatarSupportsViewModes) return;
        avatarFullBody = !avatarFullBody;
        AppSettings.saveAvatarFullBody(this, avatarFullBody);
        avatars.view.setViewMode(avatarFullBody);
        updateAvatarViewIcon();
    }

    private void updateAvatarViewIcon() {
        viewToggleButton.setVisibility(activeAvatarSupportsViewModes
                ? View.VISIBLE : View.GONE);
        if (!activeAvatarSupportsViewModes) return;
        viewToggleButton.setImageResource(avatarFullBody
                ? R.drawable.lake_shrink
                : R.drawable.lake_expand);
        viewToggleButton.setContentDescription(getString(avatarFullBody
                ? R.string.switch_to_portrait
                : R.string.switch_to_full_body));
    }

    private void submitVoiceMessage() {
        String text = messageInput.getText().toString().trim();
        if (text.isEmpty()) {
            return;
        }
        if (!AppSettings.load(this).isChatConfigured()) {
            Toast.makeText(this, "请先填写节点配置和对话模型", Toast.LENGTH_SHORT).show();
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        forceSpeakNextReply = true;
        avatars.view.triggerGesture();
        sendChatMessage();
    }

    private void updateVoiceState(VoiceConversationController.State state) {
        boolean active = state != VoiceConversationController.State.IDLE;
        Lake.mic(voiceButton, state == VoiceConversationController.State.LISTENING,
                state == VoiceConversationController.State.PROCESSING);
        voiceButton.setContentDescription(active
                ? getString(R.string.stop_voice_chat)
                : getString(R.string.start_voice_chat));
        voiceButton.setImageTintList(android.content.res.ColorStateList.valueOf(
                android.graphics.Color.WHITE));
        if (state == VoiceConversationController.State.LISTENING) {
            if (voice.continuous) voiceStatusText.setText("连续聆听中 · 长按麦克风结束");
            else voiceStatusText.setText(R.string.voice_listening);
            setAvatarState("listening", R.string.avatar_listening);
        } else if (state == VoiceConversationController.State.PROCESSING) {
            voiceStatusText.setText(R.string.voice_processing);
            setAvatarState("thinking", R.string.avatar_thinking);
        } else {
            voiceStatusText.setText(R.string.tap_to_talk);
            updateAvatarState();
        }
    }

    private void setAvatarState(String state, int statusTextResource) {
        avatars.view.setAvatarState(state);
        if (avatarReady) {
            avatarStatusText.setText("●  " + avatarStateLabel(statusTextResource));
        }
    }

    private String avatarStateLabel(int statusTextResource) {
        if (statusTextResource == R.string.avatar_listening) return "正在聆听";
        if (statusTextResource == R.string.avatar_thinking) return "正在思考";
        if (statusTextResource == R.string.avatar_answering) return "正在回答";
        if (statusTextResource == R.string.avatar_speaking) return "正在朗读";
        if (statusTextResource == R.string.avatar_failed) return "加载失败";
        if (statusTextResource == R.string.avatar_loading) return "正在加载";
        return "在线";
    }

    private void applyAvatarSettings() {
        AppSettings settings = AppSettings.load(this);
        avatarFullBody = AppSettings.loadAvatarFullBody(this);
        imageWorkbench.setModelLabel(settings.imageModel);
        avatarEnabled = settings.avatarEnabled;
        updateModeViews();
        AvatarCatalog.Avatar avatar = AvatarCatalog.find(this, settings.avatarId);
        activeAvatarSupportsViewModes = avatar == null || avatar.supportsViewModes;
        avatarDisplayName = avatar == null ? settings.avatarId : avatar.name;
        String[] parts = avatarDisplayName.split(" · ", 2);
        TextView name = findViewById(R.id.lakeName);
        name.setText(parts[0]);
        name.setTextSize(parts[0].length() > 12 ? 18 : parts[0].length() > 6 ? 21 : 26);
        findViewById(R.id.lakeSubtitle).setVisibility(parts.length > 1 ? View.VISIBLE : View.GONE);
        ((TextView)findViewById(R.id.lakeSubtitle)).setText(parts.length > 1
                ? parts[1].toUpperCase(java.util.Locale.ROOT) : "");
        ((TextView)findViewById(R.id.lakeChatName)).setText(avatarEnabled
                ? "和" + parts[0] + "聊天" : "对话");
        avatars.bind(findViewById(R.id.lakeAvatar), avatar, avatarEnabled);
        updateAvatarDialog();
        if (!avatarEnabled) {
            endVoiceLoop();
            avatars.view.setSpeaking(false);
            return;
        }
        if (!settings.avatarId.equals(activeAvatarId)) {
            activeAvatarId = settings.avatarId;
            avatarReady = false;
            avatarStatusText.setText("正在加载");
            avatars.view.setModel(settings.avatarId);
        } else {
            updateAvatarState();
        }
        avatars.view.setViewMode(activeAvatarSupportsViewModes ? avatarFullBody : true);
        updateAvatarViewIcon();
    }

    private void updateAvatarState() {
        if (voice.recorder != null && voice.recorder.isActive()) {
            return;
        }
        if (speechState == SpeechController.State.PLAYING) {
            avatars.view.setSpeaking(true);
            setAvatarState("answering", R.string.avatar_speaking);
        } else if (speechState == SpeechController.State.PREPARING) {
            avatars.view.setSpeaking(false);
            boolean waitingForReply = chat.busy && chat.activeMessage != null && chat.activeMessage.content.trim().isEmpty();
            setAvatarState(waitingForReply ? "thinking" : "answering",
                    waitingForReply ? R.string.avatar_thinking : R.string.avatar_answering);
        } else if (chat.busy) {
            boolean answering = chat.activeMessage != null && !chat.activeMessage.content.trim().isEmpty();
            setAvatarState(answering ? "answering" : "thinking",
                    answering ? R.string.avatar_answering : R.string.avatar_thinking);
        } else {
            avatars.view.setSpeaking(false);
            setAvatarState("idle", R.string.avatar_ready);
        }
    }

    private void sendChatMessage() {
        if (loadingHistory || chat.busy) return;
        follow = true;
        String text = messageInput.getText().toString().trim();
        if (text.isEmpty() && pendingImageUri.isEmpty()) {
            return;
        }

        AppSettings settings = AppSettings.load(this);
        DeviceActionExecutor.Result result = pendingImageUri.isEmpty()
                ? devices.local(text)
                : null;
        if (result != null) {
            showAvatarWelcomeOnLaunch = false;
            long localStartedAt = SystemClock.elapsedRealtime();
            ChatMessage userMessage = new ChatMessage(ChatMessage.ROLE_USER, text);
            userMessage.mode = ChatMessage.MODE_CHAT;
            messages.add(userMessage);
            messageInput.setText("");
            hideKeyboard();

            ChatMessage reply = new ChatMessage(ChatMessage.ROLE_ASSISTANT, result.message);
            reply.mode = ChatMessage.MODE_CHAT;
            reply.error = !result.success;
            reply.meta = formatLocalDuration(SystemClock.elapsedRealtime() - localStartedAt);
            messages.add(reply);
            saveConversation();
            refreshMessages();
            updateNodeStatus();
            boolean shouldSpeak = forceSpeakNextReply || settings.autoSpeak;
            forceSpeakNextReply = false;
            if (shouldSpeak && reply.isSpeakable()) {
                voice.player.speak(reply, settings);
            }
            return;
        }

        if (!settings.isChatConfigured()) {
            forceSpeakNextReply = false;
            Toast.makeText(this, "请先填写节点配置和对话模型", Toast.LENGTH_SHORT).show();
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }

        ChatMessage userMessage = new ChatMessage(ChatMessage.ROLE_USER, text);
        showAvatarWelcomeOnLaunch = false;
        userMessage.mode = ChatMessage.MODE_CHAT;
        userMessage.imageUri = pendingImageUri;
        userMessage.imageMime = pendingImageMime;
        userMessage.imageName = pendingImageName;
        messages.add(userMessage);
        List<ChatMessage> requestMessages = RequestContext.snapshot(messages);
        ChatMessage responseMessage = new ChatMessage(ChatMessage.ROLE_ASSISTANT, "");
        responseMessage.mode = ChatMessage.MODE_CHAT;
        messages.add(responseMessage);
        saveConversation();
        messageInput.setText("");
        clearPendingImage();
        hideKeyboard();
        beginChatRequest(settings, requestMessages, responseMessage, text);
    }

    private void sendImageMessage() {
        if (loadingHistory || imageJobs.submitting) return;
        if (imageJobs.running()) {
            Toast.makeText(this, "已有生图任务正在后台运行", Toast.LENGTH_SHORT).show();
            return;
        }
        String description = imageWorkbench.description();
        if (description.isEmpty()) {
            Toast.makeText(this, "请输入生图描述", Toast.LENGTH_SHORT).show();
            return;
        }

        AppSettings settings = AppSettings.load(this);
        if (!settings.isImageConfigured()) {
            Toast.makeText(this, "请先填写节点配置和生图模型", Toast.LENGTH_SHORT).show();
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }

        String prompt = imageWorkbench.generationPrompt();
        ImageGenerationOptions options = imageWorkbench.options();
        ChatMessage userMessage = new ChatMessage(ChatMessage.ROLE_USER, description);
        userMessage.mode = ChatMessage.MODE_IMAGE;
        userMessage.imageUri = pendingImageUri;
        userMessage.imageMime = pendingImageMime;
        userMessage.imageName = pendingImageName;
        messages.add(userMessage);
        ChatMessage responseMessage = new ChatMessage(ChatMessage.ROLE_ASSISTANT, "");
        responseMessage.mode = ChatMessage.MODE_IMAGE;
        responseMessage.imagePrompt = prompt;
        responseMessage.imageSize = options.size;
        responseMessage.imageQuality = options.quality;
        messages.add(responseMessage);
        clearPendingImage();
        hideKeyboard();
        beginImageRequest(settings, prompt, responseMessage, userMessage);
    }

    private void beginChatRequest(
            AppSettings settings,
            List<ChatMessage> requestMessages,
            ChatMessage responseMessage,
            String userText) {
        showAvatarWelcomeOnLaunch = false;
        voice.player.stop();
        chat.activeMessage = responseMessage;
        chat.activeMode = ChatMessage.MODE_CHAT;
        chat.responseBuffer.setLength(0);
        chat.activeMessage.content = "";
        chat.activeMessage.error = false;
        chat.activeMessage.retryable = false;
        chat.activeMessage.meta = "";
        chat.pendingToolCalls.clear();
        setBusy(true);
        refreshMessages();

        boolean streamSpeech = forceSpeakNextReply || settings.autoSpeak;
        forceSpeakNextReply = false;
        if (streamSpeech) {
            voice.player.startStreaming(responseMessage, settings);
        }

        int generation = ++chat.requestGeneration;
        chat.requestStartedAtMs = SystemClock.elapsedRealtime();
        chat.stream(settings, requestMessages, new OpenAiClient.Listener() {
            @Override
            public void onDelta(String delta) {
                onUi(() -> {
                    if (!chat.busy || generation != chat.requestGeneration || chat.activeMessage == null) {
                        return;
                    }
                    boolean firstDelta = chat.responseBuffer.length() == 0;
                    chat.responseBuffer.append(delta);
                    if (firstDelta) flushBuffer();
                    voice.player.appendStreamingText(chat.activeMessage, delta);
                    if (firstDelta) {
                        updateAvatarState();
                    }
                    scheduleStreamRefresh();
                });
            }

            @Override
            public void onToolCall(OpenAiClient.ToolCall call) {
                onUi(() -> {
                    if (chat.busy && generation == chat.requestGeneration && chat.pendingToolCalls.size() < 3) {
                        chat.pendingToolCalls.add(call);
                    }
                });
            }

            @Override
            public void onComplete() {
                onUi(() -> {
                    if (!chat.busy || generation != chat.requestGeneration) {
                        return;
                    }
                    flushBuffer();
                    OpenAiClient.ToolCall imageCall = findImageToolCall();
                    if (chat.activeMessage != null && imageCall != null) {
                        String imagePrompt = readImagePrompt(imageCall);
                        if (imagePrompt.isEmpty()) {
                            chat.activeMessage.content = "生图工具没有提供有效的图片描述。";
                            chat.activeMessage.error = true;
                            chat.activeMessage.retryable = true;
                            chat.pendingToolCalls.clear();
                            chat.activeMessage.meta = formatModelDuration(elapsedRequestMs());
                            finishRequest();
                            return;
                        } else if (!settings.isImageConfigured()) {
                            chat.activeMessage.content = "请先在设置中选择生图模型。";
                            chat.activeMessage.error = true;
                            chat.activeMessage.retryable = true;
                            chat.pendingToolCalls.clear();
                            chat.activeMessage.meta = formatModelDuration(elapsedRequestMs());
                            finishRequest();
                            return;
                        } else {
                            chat.pendingToolCalls.clear();
                            chat.activeMessage.mode = ChatMessage.MODE_IMAGE;
                            chat.activeMessage.imagePrompt = imagePrompt;
                            beginImageRequest(
                                    settings,
                                    imagePrompt,
                                    chat.activeMessage,
                                    latestReferenceImage(requestMessages));
                            return;
                        }
                    }
                    OpenAiClient.ToolCall weatherCall = findWeatherToolCall();
                    if (chat.activeMessage != null && weatherCall != null) {
                        chat.pendingToolCalls.clear();
                        beginWeatherRequest(weatherCall, generation);
                        return;
                    }
                    if (chat.activeMessage != null && !chat.pendingToolCalls.isEmpty()) {
                        devices.appendToolResults(chat.pendingToolCalls, chat.activeMessage, userText);
                    } else if (chat.activeMessage != null && chat.activeMessage.content.trim().isEmpty()) {
                        chat.activeMessage.content = "模型未返回文本或工具调用。";
                        chat.activeMessage.error = true;
                        chat.activeMessage.retryable = true;
                    }
                    if (chat.activeMessage != null) {
                        chat.activeMessage.meta = formatModelDuration(elapsedRequestMs());
                    }
                    finishRequest();
                });
            }

            @Override
            public void onError(String error) {
                onUi(() -> {
                    if (!chat.busy || generation != chat.requestGeneration) {
                        return;
                    }
                    if (chat.activeMessage != null) {
                        chat.activeMessage.content = (chat.responseBuffer.length() == 0 ? "" : chat.responseBuffer + "\n\n")
                                + "请求失败：" + error;
                        chat.activeMessage.error = true;
                        chat.activeMessage.retryable = true;
                        chat.activeMessage.meta = formatModelDuration(elapsedRequestMs());
                    }
                    finishRequest();
                });
            }
        });
    }

    private void beginImageRequest(
            AppSettings settings,
            String prompt,
            ChatMessage responseMessage,
            ChatMessage referenceImage) {
        boolean fromChat = chat.activeMessage == responseMessage;
        boolean announce = avatarEnabled && fromChat;
        if (fromChat) {
            voice.player.stop();
            chat.activeMessage = null;
            chat.activeHandle = null;
            chat.pendingToolCalls.clear();
            ++chat.requestGeneration;
            setBusy(false);
        }
        responseMessage.mode = ChatMessage.MODE_IMAGE;
        responseMessage.imagePrompt = prompt;
        responseMessage.error = responseMessage.retryable = false;
        responseMessage.meta = "";
        if (imageJobs.submitting || imageJobs.running()) {
            responseMessage.content = "已有生图任务，请在完成后重试";
            responseMessage.error = responseMessage.retryable = true;
            persistMessages(responseMessage.id, null);
            refreshMessages();
            return;
        }
        imageJobs.submitting = true;
        responseMessage.content = announce ? getString(R.string.avatar_image_generation_started) : "正在后台生成图片…";
        if (announce) voice.player.speak(responseMessage, settings);
        requestNotificationPermission();
        persistMessages(responseMessage.id, imageJobs.submission(responseMessage, referenceImage, ok -> onUi(() -> {
            imageJobs.submitting = false;
            if (!ok && messages.contains(responseMessage)) {
                responseMessage.content = "任务启动失败，请重试";
                responseMessage.error = responseMessage.retryable = true;
                refreshMessages();
            }
            syncImageJobState();
        })));
        refreshMessages();
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQUEST_NOTIFICATIONS);
        }
    }

    private void handleImageJobEvent(Intent intent) {
        if (intent == null) return;
        syncImageJobState();
    }

    private void syncImageJobState() {
        String current = chatId;
        ImageGenerationService.Snapshot job = imageJobs.snapshot();
        ConversationStore.IO.execute(() -> {
            ChatMessage updated;
            ArrayList<ChatMessage> gallery;
            try {
                updated = current.equals(job.conversationId)
                    ? conversationStore.findMessage(current, job.responseId) : null;
                gallery = conversationStore.generatedImages();
            } catch (RuntimeException e) {
                android.util.Log.w("NingHistory", "Gallery unavailable", e);
                return;
            }
            onUi(() -> {
                if (isDestroyed()) return;
                if (updated != null && current.equals(chatId)) {
                    int index = messages.indexOf(findMessage(updated.id));
                    if (index >= 0) {
                        messages.set(index, updated);
                        adapter.notifyItemChanged(index);
                    }
                }
                imageWorkbench.updateGallery(gallery);
                updateWorkbenchStatus();
                updateAvatarDialog();
            });
        });
    }

    private ChatMessage findMessage(String messageId) {
        if (messageId == null) return null;
        for (ChatMessage message : messages) {
            if (messageId.equals(message.id)) return message;
        }
        return null;
    }

    private OpenAiClient.ToolCall findImageToolCall() {
        for (OpenAiClient.ToolCall call : chat.pendingToolCalls) {
            if ("generate_image".equals(call.name)) {
                return call;
            }
        }
        return null;
    }

    private OpenAiClient.ToolCall findWeatherToolCall() {
        for (OpenAiClient.ToolCall call : chat.pendingToolCalls) {
            if ("get_weather".equals(call.name)) {
                return call;
            }
        }
        return null;
    }

    private void beginWeatherRequest(OpenAiClient.ToolCall call, int generation) {
        String location;
        int forecastDays;
        boolean useCurrentLocation;
        try {
            JSONObject arguments = new JSONObject(call.arguments);
            location = arguments.optString("location").trim();
            forecastDays = Math.max(1, Math.min(7, arguments.optInt("forecast_days", 3)));
            useCurrentLocation = arguments.optBoolean("use_current_location", false);
        } catch (Exception exception) {
            location = "";
            forecastDays = 3;
            useCurrentLocation = true;
        }
        chat.activeHandle = null;
        chat.activeMode = MODE_WEATHER;
        if (useCurrentLocation || location.isEmpty() || isCurrentLocationName(location)) {
            beginCurrentLocationWeather(forecastDays, generation);
            return;
        }
        String queryLocation = location;
        int queryDays = forecastDays;
        chat.activeMessage.content = "正在查询" + queryLocation + "的天气…";
        refreshMessages();
        executeWeatherRequest(generation, client -> client.query(queryLocation, queryDays));
    }

    private boolean isCurrentLocationName(String location) {
        String normalized = location.replace(" ", "");
        return "当前位置".equals(normalized)
                || "当前城市".equals(normalized)
                || "这里".equals(normalized)
                || "本地".equals(normalized)
                || "我这里".equals(normalized);
    }

    private void beginCurrentLocationWeather(int days, int generation) {
        chat.activeMessage.content = "正在获取当前位置…";
        refreshMessages();
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            pendingLocationWeatherDays = days;
            pendingLocationWeatherGeneration = generation;
            requestPermissions(
                    new String[]{Manifest.permission.ACCESS_COARSE_LOCATION},
                    REQUEST_LOCATION);
            return;
        }
        startLocationLookup(days, generation);
    }

    @SuppressLint("MissingPermission")
    private void startLocationLookup(int days, int generation) {
        cancelLocationLookup();
        locationManager = (LocationManager) getSystemService(LOCATION_SERVICE);
        if (locationManager == null) {
            failWeatherRequest("设备没有可用的定位服务，请直接告诉我要查询的城市。");
            return;
        }
        List<String> providers = locationManager.getProviders(true);
        Location best = null;
        for (String provider : providers) {
            try {
                Location candidate = locationManager.getLastKnownLocation(provider);
                if (candidate != null && (best == null || candidate.getTime() > best.getTime())) {
                    best = candidate;
                }
            } catch (SecurityException ignored) {
                // Some providers require precise location; city weather only requests coarse access.
            }
        }
        if (best != null
                && Math.abs(System.currentTimeMillis() - best.getTime()) <= LOCATION_CACHE_MAX_AGE_MS) {
            queryWeatherAtLocation(best, days, generation);
            return;
        }
        fallbackLocation = best;
        chat.activeMessage.content = "正在定位并查询天气…";
        refreshMessages();
        int ticket = locationTicket;
        activeLocationListener = location -> {
            if (ticket != locationTicket || generation != chat.requestGeneration || isDestroyed()) return;
            cancelLocationLookup();
            queryWeatherAtLocation(location, days, generation);
        };
        boolean requested = false;
        for (String provider : providers) {
            if (LocationManager.GPS_PROVIDER.equals(provider)
                    && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED) {
                continue;
            }
            try {
                locationManager.requestLocationUpdates(
                        provider,
                        0L,
                        0f,
                        activeLocationListener,
                        Looper.getMainLooper());
                requested = true;
            } catch (Exception ignored) {
                // Try the next enabled provider.
            }
        }
        if (!requested) {
            if (fallbackLocation != null) {
                Location fallback = fallbackLocation;
                cancelLocationLookup();
                queryWeatherAtLocation(fallback, days, generation);
            } else {
                failWeatherRequest("定位服务不可用，请开启系统定位，或直接告诉我要查询的城市。");
            }
            return;
        }
        locationTimeout = () -> {
            if (ticket != locationTicket || generation != chat.requestGeneration) return;
            Location fallback = fallbackLocation;
            cancelLocationLookup();
            if (!chat.busy || generation != chat.requestGeneration) {
                return;
            }
            if (fallback != null) {
                queryWeatherAtLocation(fallback, days, generation);
            } else {
                failWeatherRequest("暂时无法获取当前位置，请稍后重试或直接告诉我要查询的城市。");
            }
        };
        mainHandler.postDelayed(locationTimeout, LOCATION_TIMEOUT_MS);
    }

    private void queryWeatherAtLocation(Location location, int days, int generation) {
        if (!chat.busy || generation != chat.requestGeneration || chat.activeMessage == null) {
            return;
        }
        double latitude = location.getLatitude();
        double longitude = location.getLongitude();
        chat.activeMessage.content = "已获取当前位置，正在查询天气…";
        refreshMessages();
        executeWeatherRequest(
                generation,
                client -> client.query(latitude, longitude, days));
    }

    private void executeWeatherRequest(int generation, WeatherUseCase.Query query) {
        weather.execute(query, (answer, error) -> onUi(() -> {
            if (!chat.busy || generation != chat.requestGeneration || chat.activeMessage == null) return;
            if (error != null) { failWeatherRequest(error); return; }
            chat.activeMessage.content = answer;
            chat.activeMessage.error = false;
            chat.activeMessage.retryable = false;
            chat.activeMessage.meta = formatModelDuration(elapsedRequestMs());
            finishRequest();
        }));
    }

    private void failWeatherRequest(String message) {
        cancelLocationLookup();
        if (chat.activeMessage == null) {
            return;
        }
        chat.activeMessage.content = "天气查询失败：" + message;
        chat.activeMessage.error = true;
        chat.activeMessage.retryable = true;
        chat.activeMessage.meta = formatModelDuration(elapsedRequestMs());
        finishRequest();
    }

    private void cancelLocationLookup() {
        locationTicket++;
        weather.cancel();
        if (locationTimeout != null) {
            mainHandler.removeCallbacks(locationTimeout);
            locationTimeout = null;
        }
        if (locationManager != null && activeLocationListener != null) {
            try {
                locationManager.removeUpdates(activeLocationListener);
            } catch (SecurityException ignored) {
                // Permission may have been revoked while the request was active.
            }
        }
        activeLocationListener = null;
        fallbackLocation = null;
    }


    private String readImagePrompt(OpenAiClient.ToolCall call) {
        try {
            String prompt = new JSONObject(call.arguments).optString("prompt").trim();
            return prompt.length() <= 20_000 ? prompt : prompt.substring(0, 20_000);
        } catch (Exception ignored) {
            return "";
        }
    }

    private void retryMessage(int position) {
        if (loadingHistory || chat.busy || position <= 0 || position >= messages.size()) {
            return;
        }
        ChatMessage response = messages.get(position);
        if (!response.error || !response.retryable
                || !ChatMessage.ROLE_ASSISTANT.equals(response.role)) {
            return;
        }
        int userPosition = position - 1;
        while (userPosition >= 0
                && !ChatMessage.ROLE_USER.equals(messages.get(userPosition).role)) {
            userPosition--;
        }
        if (userPosition < 0) {
            return;
        }
        ChatMessage userMessage = messages.get(userPosition);
        AppSettings settings = AppSettings.load(this);
        if (ChatMessage.MODE_IMAGE.equals(response.mode)) {
            if (!settings.isImageConfigured()) {
                Toast.makeText(this, "请先配置生图模型", Toast.LENGTH_SHORT).show();
                return;
            }
            String prompt = response.imagePrompt.isEmpty()
                    ? userMessage.content
                    : response.imagePrompt;
            beginImageRequest(
                    settings,
                    prompt,
                    response,
                    userMessage.hasImage() ? userMessage : null);
        } else {
            if (!settings.isChatConfigured()) {
                Toast.makeText(this, "请先配置对话模型", Toast.LENGTH_SHORT).show();
                return;
            }
            List<ChatMessage> requestMessages = RequestContext.snapshot(messages.subList(0, position));
            beginChatRequest(settings, requestMessages, response, userMessage.content);
        }
    }

    private void stopGeneration() {
        if (!chat.busy) {
            return;
        }
        if (ChatMessage.MODE_IMAGE.equals(chat.activeMode)) {
            imageJobs.cancel();
            return;
        }
        flushBuffer();
        chat.requestGeneration++;
        cancelLocationLookup();
        pendingLocationWeatherGeneration = -1;
        chat.cancel();
        if (chat.activeMessage != null && chat.activeMessage.content.trim().isEmpty()) {
            chat.activeMessage.content = "已停止生成。";
        }
        if (chat.activeMessage != null && ChatMessage.MODE_IMAGE.equals(chat.activeMode)) {
            chat.activeMessage.content = "已停止生成图片。";
            voice.player.stop();
        } else if (chat.activeMessage != null && MODE_WEATHER.equals(chat.activeMode)) {
            chat.activeMessage.content = "已停止天气查询。";
        }
        if (chat.activeMessage != null) {
            chat.activeMessage.error = true;
            chat.activeMessage.retryable = true;
            chat.activeMessage.meta = "已停止 · " + formatDuration(elapsedRequestMs());
        }
        chat.pendingToolCalls.clear();
        finishRequest();
    }

    private void finishRequest() {
        cancelLocationLookup();
        ChatMessage completedMessage = chat.activeMessage;
        if (completedMessage != null && completedMessage.error && !voice.recorder.isActive()) endVoiceLoop();
        boolean streamingSpeech = voice.player.isStreaming(completedMessage);
        if (streamingSpeech) {
            if (completedMessage.isSpeakable()) {
                voice.player.finishStreaming(completedMessage, completedMessage.content);
            } else {
                voice.player.stop();
            }
        }
        forceSpeakNextReply = false;
        chat.activeHandle = null;
        chat.activeMessage = null;
        chat.activeMode = ChatMessage.MODE_CHAT;
        chat.pendingToolCalls.clear();
        setBusy(false);
        if (voice.continuous && !voice.player.isActive()) voice.scheduleResume();
        saveConversation();
        refreshMessages();
        updateNodeStatus();
    }

    private void clearConversation() {
        if (messages.isEmpty()) {
            return;
        }
        if (imageJobs.running()) {
            Toast.makeText(this, R.string.stop_before_delete, Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.clear_chat)
                .setMessage(R.string.confirm_clear_chat)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.clear_chat, (dialog, which) -> {
                    stopGeneration();
                    voice.player.stop();
                    messages.clear();
                    showAvatarWelcomeOnLaunch = true;
                    saveConversation();
                    adapter.notifyDataSetChanged();
                    statusText.setText(R.string.welcome);
                })
                .show();
    }

    private void startNewConversation() {
        endVoiceLoop();
        if (loadingHistory) return;
        if (chat.busy && !ChatMessage.MODE_IMAGE.equals(chat.activeMode)) stopGeneration();
        voice.player.stop();
        showAvatarWelcomeOnLaunch = true;
        imageWorkbench.clearDraft();
        if (messages.isEmpty()) {
            messageInput.setText("");
            clearPendingImage();
            updateNodeStatus();
            return;
        }
        ConversationStore.IO.execute(conversationStore::createConversation);
        chatId = "";
        messages.clear();
        messageInput.setText("");
        clearPendingImage();
        adapter.notifyDataSetChanged();
        updateModeViews();
        updateNodeStatus();
    }

    private void reloadHistory(String target) {
        if (chat.busy) stopGeneration();
        voice.player.stop();
        endVoiceLoop();
        int token = ++loadToken;
        loadingHistory = true;
        setBusy(false);
        ConversationStore.IO.execute(() -> {
            try {
                if (target != null && !target.isEmpty()) conversationStore.selectConversation(target);
                String id = conversationStore.activeConversationId();
                ArrayList<ChatMessage> loaded = conversationStore.load(id);
                onUi(() -> {
                    if (isDestroyed() || token != loadToken) return;
                    if (!chatId.equals(id) && !chatId.isEmpty()) {
                        messageInput.setText("");
                        clearPendingImage();
                    }
                    chatId = id;
                    messages.clear();
                    messages.addAll(loaded);
                    loadingHistory = false;
                    if (markInterruptedMessages()) saveConversation();
                    if (token > 1) showAvatarWelcomeOnLaunch = false;
                    follow = true;
                    setBusy(false);
                    refreshMessages();
                    syncImageJobState();
                });
            } catch (RuntimeException error) {
                onUi(() -> Toast.makeText(this, "无法载入历史，原记录已保留", Toast.LENGTH_LONG).show());
            }
        });
    }

    private void setBusy(boolean value) {
        chat.busy = value;
        if (value) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        messageInput.setEnabled(!value && !loadingHistory);
        attachmentButton.setEnabled(!value && !loadingHistory);
        chatButton.setEnabled(true);
        imageButton.setEnabled(true);
        sendButton.setContentDescription(getString(value ? R.string.stop : R.string.send));
        sendButton.setImageResource(value ? R.drawable.ic_stop : R.drawable.lake_send);
        sendButton.setImageTintList(android.content.res.ColorStateList.valueOf(
                android.graphics.Color.WHITE));
        if (value) {
            statusText.setText(ChatMessage.MODE_IMAGE.equals(chat.activeMode)
                    ? "正在生成图片..."
                    : "模型正在识别并生成...");
        } else {
            statusText.setText("");
        }
        updateModeViews();
        updateAvatarState();
    }

    private void setSelectedMode(String mode) {
        hideKeyboard();
        selectedMode = ChatMessage.MODE_IMAGE.equals(mode)
                ? ChatMessage.MODE_IMAGE
                : ChatMessage.MODE_CHAT;
        if (ChatMessage.MODE_IMAGE.equals(selectedMode)) {
            endVoiceLoop();
        }
        updateModeViews();
        updateNodeStatus();
    }

    private void createWorkspaceViews() {
        LinearLayout root = (LinearLayout) avatarStage.getParent();
        chatViewSwitcher = findViewById(R.id.chatViewSwitcher);
        characterViewButton = findViewById(R.id.characterViewButton);
        conversationViewButton = findViewById(R.id.conversationViewButton);
        characterViewButton.setOnClickListener(v -> setChatView(false));
        conversationViewButton.setOnClickListener(v -> setChatView(true));
        imageWorkbench = new ImageWorkbenchView(this, new ImageWorkbenchView.Actions() {
            public void generate() {
                if (imageJobs.running())
                    imageJobs.cancel();
                else sendImageMessage();
            }
            public void pickReference() { pickImage(); }
            public void clearReference() { clearPendingImage(); }
            public void retry() {
                for (int i = messages.size() - 1; i >= 0; i--) {
                    ChatMessage message = messages.get(i);
                    if (ChatMessage.ROLE_ASSISTANT.equals(message.role) && ChatMessage.MODE_IMAGE.equals(message.mode)) {
                        retryMessage(i);
                        return;
                    }
                }
            }
            public void openImage(ChatMessage image, List<ChatMessage> gallery) { MainActivity.this.openImage(image, gallery); }
        });
        imageWorkbench.setVisibility(View.GONE);
        root.addView(imageWorkbench, root.indexOfChild(messageList), new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private void updateWorkbenchStatus() {
        if (imageWorkbench.getVisibility() != View.VISIBLE) return;
        ChatMessage latest = null;
        for (int i = messages.size() - 1; i >= 0; i--) {
            ChatMessage candidate = messages.get(i);
            if (ChatMessage.ROLE_ASSISTANT.equals(candidate.role) && ChatMessage.MODE_IMAGE.equals(candidate.mode)) {
                latest = candidate;
                break;
            }
        }
        boolean running = imageJobs.running();
        imageWorkbench.updateJob(running || imageJobs.submitting || loadingHistory, running, latest);
    }

    private void setupLake() {
        avatarStage.setBackgroundColor(Lake.PAPER);
        if (Build.VERSION.SDK_INT >= 26) getWindow().setNavigationBarColor(0xfffffefa);
        if (Build.VERSION.SDK_INT >= 29) getWindow().setNavigationBarContrastEnforced(false);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | (Build.VERSION.SDK_INT >= 26 ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0));
        findViewById(R.id.lakeSettings).setOnClickListener(v -> findViewById(R.id.titleSettingsButton).performClick());
        avatarDialog.setBackground(Lake.shape(this,0xffffffff,21,0));
        avatarStatusText.setBackground(Lake.shape(this,0xc4e1efe9,8,0));
        avatarDialogText.setMovementMethod(android.text.method.ScrollingMovementMethod.getInstance());
        voiceControls.setBackgroundColor(Lake.PAPER);
        viewToggleButton.setBackground(Lake.shape(this,0xaaffffff,28,0));
        Lake.mic(voiceButton,false,false);
        keyboardButton.setBackground(Lake.shape(this,Lake.SOFT,28,0));
        audioActionButton.setBackground(Lake.shape(this,Lake.SOFT,28,0));
        audioActionButton.setColorFilter(Lake.GREEN);
        composerRow.setBackground(Lake.shape(this,0xffffffff,25,Lake.EDGE));
        sendButton.setBackground(Lake.shape(this,Lake.GREEN,26,0));
        View face = findViewById(R.id.lakeAvatar);
        face.setBackground(Lake.shape(this,Lake.SOFT,24,0));
        face.setClipToOutline(true);
    }

    private void updateModeViews() {
        boolean imageMode = ChatMessage.MODE_IMAGE.equals(selectedMode);
        boolean showAvatarStage = avatarEnabled && !imageMode && !interactiveTextInput;
        boolean immersiveVoice = showAvatarStage;
        int background = showAvatarStage ? Lake.SKY : Lake.PAPER;
        if (lakeFill != background) {
            lakeFill = background;
            findViewById(R.id.lakeRoot).setBackgroundColor(background);
        }
        Lake.tab(characterViewButton,R.drawable.lake_voice,showAvatarStage);
        Lake.tab(chatButton,R.drawable.lake_chat,!imageMode && !showAvatarStage);
        Lake.tab(imageButton,R.drawable.lake_paint,imageMode);
        avatarStage.setVisibility(showAvatarStage ? View.VISIBLE : View.GONE);
        avatars.view.setRendering(showAvatarStage);
        characterViewButton.setVisibility(avatarEnabled ? View.VISIBLE : View.GONE);
        chatViewSwitcher.setVisibility(!imageMode && !showAvatarStage ? View.VISIBLE : View.GONE);
        imageWorkbench.setVisibility(imageMode ? View.VISIBLE : View.GONE);
        messageList.setVisibility(!imageMode && !showAvatarStage ? View.VISIBLE : View.GONE);
        boolean showStatus = !imageMode && !immersiveVoice
                && (chat.busy || speechState != SpeechController.State.IDLE);
        statusText.setVisibility(showStatus ? View.VISIBLE : View.GONE);
        composerRow.setVisibility(imageMode || immersiveVoice ? View.GONE : View.VISIBLE);
        attachmentBar.setVisibility(!imageMode && !immersiveVoice && !pendingImageUri.isEmpty()
                ? View.VISIBLE : View.GONE);
        voiceControls.setVisibility(immersiveVoice ? View.VISIBLE : View.GONE);
        voiceModeButton.setVisibility(avatarEnabled && !showAvatarStage && !imageMode ? View.VISIBLE : View.GONE);
        attachmentButton.setVisibility(View.VISIBLE);
        audioActionButton.setImageResource(chat.busy || voice.player.isActive()
                ? R.drawable.ic_stop
                : R.drawable.lake_speaker);
        AppSettings settings = AppSettings.load(this);
        messageInput.setHint("说点什么…");
        activeModelText.setText(settings.activeChatModel());
        updateAvatarDialog();
        updateWorkbenchStatus();
    }

    private void updateAvatarDialog() {
        if (!avatarEnabled || ChatMessage.MODE_IMAGE.equals(selectedMode)) {
            avatarDialog.setVisibility(View.GONE);
            return;
        }
        ChatMessage latest = null;
        for (int index = messages.size() - 1; index >= 0; index--) {
            ChatMessage candidate = messages.get(index);
            if (!candidate.content.trim().isEmpty()) {
                latest = candidate;
                break;
            }
        }
        avatarDialog.setVisibility(View.VISIBLE);
        if (speechDisplayMessage != null && !speechDisplayText.isEmpty()) {
            setAvatarDialogText(avatarDisplayName, speechDisplayText);
        } else if (voice.player.isStreaming(chat.activeMessage)
                || (latest != null && voice.player.isStreaming(latest))) {
            setAvatarDialogText(avatarDisplayName, "正在思考…");
        } else if (showAvatarWelcomeOnLaunch || latest == null) {
            setAvatarDialogText(avatarDisplayName, getString(R.string.avatar_welcome_message));
        } else {
            setAvatarDialogText(ChatMessage.ROLE_USER.equals(latest.role)
                    ? "你" : avatarDisplayName, latest.content);
        }
    }

    private void setAvatarDialogText(String role, String text) {
        if (!android.text.TextUtils.equals(avatarDialogRole.getText(), role)) avatarDialogRole.setText(role);
        if (!android.text.TextUtils.equals(avatarDialogText.getText(), text)) {
            avatarDialogText.setText(text);
            avatarDialogText.post(() -> {
                if (isDestroyed()) return;
                android.text.Layout layout = avatarDialogText.getLayout();
                if (layout != null) avatarDialogText.scrollTo(0,
                        Math.max(0,layout.getHeight()-avatarDialogText.getHeight()));
            });
        }
    }

    private long elapsedRequestMs() {
        return chat.requestStartedAtMs <= 0L
                ? 0L
                : Math.max(0L, SystemClock.elapsedRealtime() - chat.requestStartedAtMs);
    }

    private String formatModelDuration(long milliseconds) {
        return "耗时 " + formatDuration(milliseconds);
    }

    private String formatLocalDuration(long milliseconds) {
        return "本地执行 · " + (milliseconds < 1000L
                ? milliseconds + " 毫秒"
                : formatDuration(milliseconds));
    }

    private String formatDuration(long milliseconds) {
        if (milliseconds < 1000L) {
            return milliseconds + " 毫秒";
        }
        return String.format(java.util.Locale.CHINA, "%.1f 秒", milliseconds / 1000f);
    }

    private void refreshMessages() {
        refreshMessages(true);
    }

    private void scheduleStreamRefresh() {
        if (streamRefreshPending) return;
        streamRefreshPending = true;
        streamUiHandler.postDelayed(streamRefresh, 80L);
    }

    private void refreshMessages(boolean scrollToBottom) {
        // Completion, cancellation and retries refresh immediately and cancel stale work.
        streamUiHandler.removeCallbacks(streamRefresh);
        streamRefreshPending = false;
        adapter.notifyDataSetChanged();
        updateAvatarDialog();
        updateWorkbenchStatus();
        if (scrollToBottom) scrollIfFollowing();
    }

    private void flushBuffer() {
        if (chat.activeMessage != null && !chat.activeMessage.error && ChatMessage.MODE_CHAT.equals(chat.activeMode)
                && chat.responseBuffer.length() > 0) chat.activeMessage.content = chat.responseBuffer.toString();
    }

    private void scrollIfFollowing() {
        if (follow && messageList.isShown()) messageList.post(() -> {
            if (!isDestroyed() && follow && !messages.isEmpty()) messageList.scrollToPosition(messages.size() - 1);
        });
    }

    private void updateNodeStatus() {
        if (chat.busy) {
            return;
        }
        AppSettings settings = AppSettings.load(this);
        activeModelText.setText(settings.activeChatModel());
        if (!settings.hasChatCredentials() && !settings.hasImageCredentials()) {
            statusText.setText("尚未配置模型节点");
            return;
        }
        String chatHost = displayHost(settings.activeChatUrl());
        if (settings.useSameService && !settings.usesQwenChat()) {
            statusText.setText(getString(
                    R.string.node_status_models,
                    chatHost,
                    settings.activeChatModel(),
                    settings.imageModel));
            return;
        }
        statusText.setText(getString(
                R.string.node_status_separate,
                chatHost,
                settings.activeChatModel(),
                displayHost(settings.imageBaseUrl),
                settings.imageModel));
    }

    private String displayHost(String baseUrl) {
        String host = baseUrl;
        try {
            String parsedHost = URI.create(baseUrl).getHost();
            if (parsedHost != null) {
                host = parsedHost;
            }
        } catch (Exception ignored) {
            // The settings screen validates the URL before saving.
        }
        return host;
    }

    private void restoreState(Bundle savedInstanceState) {
        if (savedInstanceState != null) {
            messageInput.setText(savedInstanceState.getString(STATE_DRAFT, ""));
            pendingImageUri = savedInstanceState.getString(STATE_IMAGE_URI, "");
            pendingImageMime = savedInstanceState.getString(STATE_IMAGE_MIME, "");
            pendingImageName = savedInstanceState.getString(STATE_IMAGE_NAME, "");
            pendingDownloadUri = savedInstanceState.getString(STATE_DOWNLOAD_URI, "");
            pendingDownloadMime = savedInstanceState.getString(STATE_DOWNLOAD_MIME, "image/png");
            pendingDownloadName = savedInstanceState.getString(
                    STATE_DOWNLOAD_NAME,
                    "ning-image.png");
        }
        showPendingImage();
    }

    private boolean markInterruptedMessages() {
        boolean changed = false;
        for (ChatMessage message : messages) {
            if (ChatMessage.ROLE_ASSISTANT.equals(message.role)
                    && message.content.trim().isEmpty()
                    && !message.hasGeneratedImage()
                    && !ImageGenerationService.isPendingResponse(this, message.id)) {
                message.content = getString(R.string.previous_request_interrupted);
                message.error = true;
                message.retryable = true;
                changed = true;
            }
        }
        return changed;
    }

    private void confirmDeleteMessage(ChatMessage message) {
        if (chat.busy || imageJobs.submitting || ImageGenerationService.isPendingResponse(this, message.id)) {
            Toast.makeText(this, R.string.stop_before_delete, Toast.LENGTH_SHORT).show();
            return;
        }
        ArrayList<ChatMessage> turn = conversationTurnFor(message);
        for (ChatMessage item : turn) if (ImageGenerationService.isPendingResponse(this, item.id)) return;
        if (turn.isEmpty()) {
            return;
        }
        boolean includesGeneratedImage = false;
        for (ChatMessage item : turn) {
            includesGeneratedImage |= item.hasGeneratedImage();
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.delete_message)
                .setMessage(includesGeneratedImage
                        ? R.string.confirm_delete_generated_message
                        : R.string.confirm_delete_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete_message, (dialog, which) -> {
                    for (ChatMessage item : turn) {
                        if (voice.player.isActive(item)) {
                            voice.player.stop();
                            break;
                        }
                    }
                    if (messages.removeAll(turn)) {
                        saveConversation();
                        syncImageJobState();
                        refreshMessages();
                    }
                })
                .show();
    }

    private ArrayList<ChatMessage> conversationTurnFor(ChatMessage selected) {
        ArrayList<ChatMessage> turn = new ArrayList<>();
        int selectedIndex = messages.indexOf(selected);
        if (selectedIndex < 0) {
            return turn;
        }

        int start = selectedIndex;
        while (start > 0 && !ChatMessage.ROLE_USER.equals(messages.get(start).role)) {
            start--;
        }
        if (!ChatMessage.ROLE_USER.equals(messages.get(start).role)) {
            start = selectedIndex;
        }

        int end = start + 1;
        while (end < messages.size()
                && !ChatMessage.ROLE_USER.equals(messages.get(end).role)) {
            end++;
        }
        turn.addAll(messages.subList(start, end));
        return turn;
    }

    private void saveConversation() {
        persistMessages(null, null);
    }

    private void persistMessages(String editingImage, java.util.function.Consumer<String> after) {
        if (loadingHistory || (messages.isEmpty() && chatId.isEmpty())) return;
        boolean creating = chatId.isEmpty();
        if (creating) chatId = ConversationStore.newId();
        String id = chatId;
        ArrayList<ChatMessage> snapshot = new ArrayList<>();
        for (ChatMessage message : messages) snapshot.add(message.copy());
        if (snapshot.isEmpty()) chatId = "";
        ConversationStore.IO.execute(() -> {
            try {
                conversationStore.save(id, snapshot, creating, editingImage);
                if (after != null) after.accept(id);
            } catch (RuntimeException e) {
                onUi(() -> {
                    if (after != null) imageJobs.submitting = false;
                    Toast.makeText(this, "保存失败，请检查可用存储空间", Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void onUi(Runnable callback) {
        runOnUiThread(() -> {
            if (!isDestroyed() && !isFinishing()) callback.run();
        });
    }

    private void hideKeyboard() {
        InputMethodManager manager = getSystemService(InputMethodManager.class);
        if (manager != null) {
            manager.hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(), 0);
        }
    }

    private void pickImage() {
        if (chat.busy) {
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_PICK_IMAGE);
    }

    private ImageInfo readImageInfo(Uri uri) {
        String name = "image";
        long size = -1;
        String mime = getContentResolver().getType(uri);
        try (Cursor cursor = getContentResolver().query(
                uri,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                null,
                null,
                null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (nameColumn >= 0 && !cursor.isNull(nameColumn)) {
                    name = cursor.getString(nameColumn);
                }
                if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) {
                    size = cursor.getLong(sizeColumn);
                }
            }
        } catch (Exception ignored) {
            // The request path enforces the same size limit while reading.
        }
        mime = mime == null ? "" : mime.toLowerCase(java.util.Locale.ROOT);
        return new ImageInfo(name, mime, size);
    }

    private boolean isSupportedReferenceImage(String mime) {
        return "image/jpeg".equals(mime)
                || "image/png".equals(mime)
                || "image/webp".equals(mime);
    }

    private void showPendingImage() {
        imageWorkbench.setReference(pendingImageUri, pendingImageName);
        if (pendingImageUri.isEmpty()) {
            attachmentBar.setVisibility(View.GONE);
            attachmentPreview.setImageDrawable(null);
            attachmentText.setText("");
            return;
        }
        attachmentBar.setVisibility(!ChatMessage.MODE_IMAGE.equals(selectedMode)
                && (!avatarEnabled || interactiveTextInput) ? View.VISIBLE : View.GONE);
        attachmentPreview.setImageURI(Uri.parse(pendingImageUri));
        attachmentText.setText(getString(R.string.image_attached, pendingImageName));
    }

    private void clearPendingImage() {
        pendingImageUri = "";
        pendingImageMime = "";
        pendingImageName = "";
        showPendingImage();
    }

    private ChatMessage latestReferenceImage(List<ChatMessage> requestMessages) {
        for (int index = requestMessages.size() - 1; index >= 0; index--) {
            ChatMessage message = requestMessages.get(index);
            if (ChatMessage.ROLE_USER.equals(message.role)) {
                return message.hasImage() ? message : null;
            }
        }
        return null;
    }

    private void openImage(ChatMessage message) {
        openImage(message, messages);
    }

    private void openImage(ChatMessage message, List<ChatMessage> images) {
        if (!message.hasGeneratedImage()) {
            return;
        }
        Intent intent = new Intent(this, ImagePreviewActivity.class);
        intent.putExtra(ImagePreviewActivity.EXTRA_URI, message.imageUri);
        intent.putExtra(ImagePreviewActivity.EXTRA_MIME, message.imageMime);
        intent.putExtra(ImagePreviewActivity.EXTRA_NAME, message.imageName);
        JSONArray gallery = new JSONArray();
        int selectedIndex = 0;
        for (ChatMessage candidate : images) {
            if (!candidate.hasGeneratedImage()) {
                continue;
            }
            if (candidate.imageUri.equals(message.imageUri)) {
                selectedIndex = gallery.length();
            }
            try {
                gallery.put(new JSONObject()
                        .put("uri", candidate.imageUri)
                        .put("mime", candidate.imageMime)
                        .put("name", candidate.imageName));
            } catch (Exception ignored) {
                // Skip malformed gallery entries without blocking the selected image.
            }
        }
        intent.putExtra(ImagePreviewActivity.EXTRA_GALLERY, gallery.toString());
        intent.putExtra(ImagePreviewActivity.EXTRA_INDEX, selectedIndex);
        startActivity(intent);
    }

    private void requestImageDownload(ChatMessage message) {
        if (!message.hasGeneratedImage()) {
            return;
        }
        pendingDownloadUri = message.imageUri;
        pendingDownloadMime = message.imageMime;
        pendingDownloadName = message.imageName;
        startActivityForResult(
                ImageFileUtils.createSaveIntent(pendingDownloadName, pendingDownloadMime),
                REQUEST_SAVE_IMAGE);
    }

    private void saveImageTo(Uri destination) {
        String source = pendingDownloadUri;
        if (source.isEmpty()) {
            return;
        }
        fileExecutor.execute(() -> {
            try {
                ImageFileUtils.copy(this, source, destination);
                onUi(() -> {
                    pendingDownloadUri = "";
                    Toast.makeText(this, R.string.image_saved, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception exception) {
                onUi(() -> Toast.makeText(
                        this,
                        getString(R.string.image_save_failed, exception.getMessage()),
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    private static final class ImageInfo {
        final String name;
        final String mime;
        final long size;

        ImageInfo(String name, String mime, long size) {
            this.name = name;
            this.mime = mime;
            this.size = size;
        }
    }
}
