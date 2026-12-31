package cloud.pcie.openaiq;

import android.os.Handler;
import android.os.Looper;

/** Recording and playback have separate owners. Stopping the mic never cancels a chat call. */
final class VoiceConversationUseCase {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable resume;
    VoiceConversationController recorder;
    SpeechController player;
    boolean continuous;

    VoiceConversationUseCase(Runnable resume) { this.resume = resume; }

    void scheduleResume() {
        handler.removeCallbacks(resume);
        if (continuous) handler.postDelayed(resume, 360);
    }

    void stopListening() {
        continuous = false;
        handler.removeCallbacks(resume);
        if (recorder != null) recorder.cancel();
    }

    void close() {
        continuous = false;
        handler.removeCallbacksAndMessages(null);
        recorder.release();
        player.release();
    }
}
