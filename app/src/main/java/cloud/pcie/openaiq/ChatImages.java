package cloud.pcie.openaiq;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.LruCache;
import android.widget.ImageView;
import java.io.InputStream;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

final class ChatImages {
    // GridView may temporarily detach its first child to measure the row.
    private static final android.os.Handler MAIN = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newFixedThreadPool(2);
    private static final LruCache<String,Bitmap> CACHE = new LruCache<String,Bitmap>((int)Math.min(16 * 1024 * 1024, Runtime.getRuntime().maxMemory()/16)) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getAllocationByteCount(); }
    };

    static void load(ImageView target, Uri uri, int width, int height, Consumer<Bitmap> bind) {
        String key = uri + ":" + width + ":" + height;
        target.setTag(key);
        Bitmap hit = CACHE.get(key);
        if (hit != null) { bind.accept(hit); return; }
        android.content.ContentResolver resolver = target.getContext().getApplicationContext().getContentResolver();
        IO.execute(() -> {
            try {
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                try (InputStream in = resolver.openInputStream(uri)) {
                    BitmapFactory.decodeStream(in, null, options);
                }
                ImageFileUtils.validateDimensions(options);
                options.inJustDecodeBounds = false;
                options.inSampleSize = 1;
                while (options.outWidth / options.inSampleSize > Math.max(1, width) * 2
                        || options.outHeight / options.inSampleSize > Math.max(1, height) * 2
                        || (long) options.outWidth * options.outHeight / options.inSampleSize / options.inSampleSize
                            > Math.min(6000000L, Runtime.getRuntime().maxMemory()/32)) options.inSampleSize *= 2;
                try (InputStream in = resolver.openInputStream(uri)) {
                    Bitmap bitmap = BitmapFactory.decodeStream(in, null, options);
                    if (bitmap == null) return;
                    CACHE.put(key, bitmap);
                    MAIN.post(() -> {
                        android.content.Context owner = target.getContext();
                        if (owner instanceof android.app.Activity && ((android.app.Activity)owner).isDestroyed()) return;
                        if (key.equals(target.getTag())) bind.accept(bitmap);
                    });
                }
            } catch (Exception ignored) { /* Attachment may have been removed. */ }
        });
    }

    static void trim() { CACHE.evictAll(); }
}
