package cloud.pcie.openaiq;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

final class ImageFileUtils {
    static final int INPUT_LIMIT = 10 * 1024 * 1024;

    static void validateDimensions(android.graphics.BitmapFactory.Options o) throws java.io.IOException {
        if (o.outWidth < 1 || o.outHeight < 1 || o.outWidth > 16384 || o.outHeight > 16384
                || (long) o.outWidth * o.outHeight > 64000000L)
            throw new java.io.IOException("图片无效或像素尺寸过大");
    }

    static android.graphics.BitmapFactory.Options validate(Context context, Uri uri) throws Exception {
        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream raw = open(context, uri.toString())) {
            if (raw == null) throw new java.io.IOException("无法读取所选图片");
            InputStream input = ImageResponse.bounded(raw, INPUT_LIMIT);
            android.graphics.BitmapFactory.decodeStream(input, null, o);
            validateDimensions(o);
            byte[] buffer = new byte[16384];
            while (input.read(buffer) != -1) { /* Providers may not expose a length. */ }
        }
        return o;
    }

    static String vision(Context context, Uri uri) throws Exception {
        android.graphics.BitmapFactory.Options o = validate(context, uri);
        o.inJustDecodeBounds = false;
        o.inSampleSize = 1;
        while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > 1600) o.inSampleSize *= 2;
        try (InputStream raw = open(context, uri.toString())) {
            android.graphics.Bitmap image = android.graphics.BitmapFactory.decodeStream(
                    ImageResponse.bounded(raw, INPUT_LIMIT), null, o);
            if (image == null) throw new java.io.IOException("无法读取所选图片");
            try {
                java.io.ByteArrayOutputStream encoded = new java.io.ByteArrayOutputStream();
                try (OutputStream output = new android.util.Base64OutputStream(encoded, android.util.Base64.NO_WRAP)) {
                    if (!image.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, output))
                        throw new java.io.IOException("图片压缩失败");
                }
                return "data:image/jpeg;base64," + encoded.toString("US-ASCII");
            } finally { image.recycle(); }
        }
    }

    private ImageFileUtils() {
    }

    static Intent createSaveIntent(String name, String mime) {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(mime == null || mime.isEmpty() ? "image/png" : mime);
        intent.putExtra(Intent.EXTRA_TITLE, safeName(name));
        return intent;
    }

    static void copy(Context context, String sourceUri, Uri destination) throws Exception {
        try (InputStream input = open(context, sourceUri);
             OutputStream output = context.getContentResolver().openOutputStream(destination, "w")) {
            if (input == null || output == null) {
                throw new IllegalStateException("无法打开图片文件");
            }
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                output.write(buffer, 0, read);
            }
            output.flush();
        }
    }

    private static InputStream open(Context context, String sourceUri) throws Exception {
        Uri uri = Uri.parse(sourceUri);
        if ("file".equalsIgnoreCase(uri.getScheme())) {
            return new FileInputStream(new File(uri.getPath()));
        }
        return context.getContentResolver().openInputStream(uri);
    }

    private static String safeName(String name) {
        String cleaned = name == null ? "ning-image.png" : name.trim();
        cleaned = cleaned.replaceAll("[\\\\/:*?\"<>|]", "-");
        return cleaned.isEmpty() ? "ning-image.png" : cleaned;
    }
}
