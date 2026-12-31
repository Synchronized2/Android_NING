package cloud.pcie.openaiq;

import android.content.Context;
import java.util.function.Consumer;

/** Submission runs after history persistence on the history queue, even during rotation. */
final class ImageGenerationRepository {
    private final Context context;
    private final ConversationStore store;
    boolean submitting;

    ImageGenerationRepository(Context context, ConversationStore store) {
        this.context = context.getApplicationContext();
        this.store = store;
        Context app = this.context;
        ConversationStore.IO.execute(() -> ImageGenerationService.recover(app));
    }

    ImageGenerationService.Snapshot snapshot() { return ImageGenerationService.snapshot(context); }
    boolean running() { return snapshot().running; }
    void cancel() { ImageGenerationService.cancel(context); }

    Consumer<String> submission(ChatMessage response, ChatMessage reference, Consumer<Boolean> completion) {
        ChatMessage copy = response.copy();
        ChatMessage input = reference == null ? null : reference.copy();
        return id -> {
            try {
                ImageGenerationService.start(context, id, copy, input);
                completion.accept(true);
            } catch (RuntimeException failure) {
                copy.content = "任务启动失败，请重试";
                copy.error = copy.retryable = true;
                store.updateMessage(id, copy);
                completion.accept(false);
            }
        };
    }
}
