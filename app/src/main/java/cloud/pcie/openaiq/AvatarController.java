package cloud.pcie.openaiq;

import android.widget.ImageView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class AvatarController {
    final Live2DAvatarView view;
    private final ExecutorService previews = Executors.newSingleThreadExecutor();
    private volatile boolean closed;

    AvatarController(Live2DAvatarView view) { this.view = view; }

    void bind(ImageView portrait, AvatarCatalog.Avatar avatar, boolean enabled) {
        portrait.setVisibility(enabled ? android.view.View.VISIBLE : android.view.View.GONE);
        if (avatar != null && enabled && !avatar.id.equals(portrait.getTag())) {
            portrait.setTag(avatar.id);
            portrait.setImageDrawable(null);
            previews.execute(() -> {
                try (java.io.InputStream source = OfflineAssets.open(view.getContext().getAssets(),"live2d/"+avatar.preview)) {
                    android.graphics.Bitmap bitmap = android.graphics.BitmapFactory.decodeStream(source);
                    if (bitmap == null) return;
                    int size = Math.min(bitmap.getWidth(),bitmap.getHeight());
                    if ("hiyori".equals(avatar.id)) size = Math.min(size,120);
                    android.graphics.Bitmap crop = android.graphics.Bitmap.createBitmap(bitmap,
                            (bitmap.getWidth()-size)/2,0,size,size);
                    if (!closed) new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                        if (!closed && avatar.id.equals(portrait.getTag())) portrait.setImageBitmap(crop);
                    });
                } catch (java.io.IOException ignored) { }
            });
        }
    }

    void close() {
        closed = true;
        previews.shutdownNow();
        view.setListener(null);
        view.destroy();
    }
}
