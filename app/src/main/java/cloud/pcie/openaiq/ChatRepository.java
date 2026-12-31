package cloud.pcie.openaiq;

import android.content.Context;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** UI-thread request state, with isolated network execution and generation invalidation. */
final class ChatRepository {
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final OpenAiClient client;
    final ArrayList<OpenAiClient.ToolCall> pendingToolCalls = new ArrayList<>();
    final StringBuilder responseBuffer = new StringBuilder();
    OpenAiClient.RequestHandle activeHandle;
    ChatMessage activeMessage;
    boolean busy;
    int requestGeneration;
    long requestStartedAtMs;
    String activeMode = ChatMessage.MODE_CHAT;

    ChatRepository(Context context) { client = new OpenAiClient(context); }

    void stream(AppSettings settings, List<ChatMessage> messages, OpenAiClient.Listener listener) {
        cancel();
        activeHandle = client.stream(executor, settings, messages, listener);
    }

    void cancel() {
        if (activeHandle != null) activeHandle.cancel();
        activeHandle = null;
    }

    void close() {
        cancel();
        executor.shutdownNow();
        pendingToolCalls.clear();
    }
}
