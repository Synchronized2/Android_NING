package cloud.pcie.openaiq;

import com.fasterxml.jackson.core.*;
import java.io.*;

/** Decode the first image without materializing the Base64 token as a String. */
final class ImageResponse {
    static final int IMAGE_LIMIT = 50 * 1024 * 1024;
    static final int RESPONSE_LIMIT = 72 * 1024 * 1024;
    private static final JsonFactory JSON = JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder()
                    .maxNestingDepth(32).maxStringLength(16384).maxNameLength(256).build())
            .disable(JsonFactory.Feature.CANONICALIZE_FIELD_NAMES).build();

    static InputStream bounded(InputStream input, int limit) {
        return new FilterInputStream(input) {
            int left = limit;
            private int count(int n) throws IOException {
                if (n > 0 && (left -= n) < 0) throw new IOException("图片或响应超过大小限制");
                return n;
            }
            @Override public int read() throws IOException {
                int b = super.read();
                if (b >= 0) count(1);
                return b;
            }
            @Override public long skip(long n) throws IOException {
                return count((int) super.skip(Math.min(n, left + 1L)));
            }
            @Override public int read(byte[] b, int off, int n) throws IOException {
                return count(super.read(b, off, Math.min(n, left + 1)));
            }
        };
    }

    static String parse(InputStream input, OutputStream out, int maximum) throws IOException {
        String url = null;
        int bytes = 0;
        try (JsonParser p = JSON.createParser(bounded(input, RESPONSE_LIMIT))) {
            if (p.nextToken() != JsonToken.START_OBJECT) throw new IOException("生图响应格式错误");
            while (p.nextToken() == JsonToken.FIELD_NAME) {
                String field = p.currentName();
                JsonToken value = p.nextToken();
                if ("error".equals(field) && value != JsonToken.VALUE_NULL) throw new IOException("图片生成失败");
                if (!"data".equals(field) || value != JsonToken.START_ARRAY) {
                    p.skipChildren();
                    continue;
                }
                if (p.nextToken() != JsonToken.START_OBJECT) throw new IOException("节点未返回图片数据");
                while (p.nextToken() == JsonToken.FIELD_NAME) {
                    String name = p.currentName();
                    if (p.nextToken() == JsonToken.VALUE_STRING && "b64_json".equals(name) && bytes == 0) {
                        bytes = p.readBinaryValue(new OutputStream() {
                            int left = maximum;
                            @Override public void write(int b) throws IOException {
                                if (--left < 0) throw new IOException("生成图片超过大小限制");
                                out.write(b);
                            }
                            @Override public void write(byte[] b, int off, int n) throws IOException {
                                if ((left -= n) < 0) throw new IOException("生成图片超过大小限制");
                                out.write(b, off, n);
                            }
                        });
                    } else if ("url".equals(name) && p.currentToken() == JsonToken.VALUE_STRING) {
                        url = p.getText();
                    } else p.skipChildren();
                }
                while (p.nextToken() != JsonToken.END_ARRAY) p.skipChildren();
            }
            if (p.nextToken() != null) throw new IOException("生图响应包含额外数据");
        } catch (IllegalArgumentException malformed) {
            throw new IOException("节点返回了无效的 Base64 图片数据", malformed);
        }
        if (bytes > 0) return null;
        if (url == null || url.isEmpty()) throw new IOException("生图响应中没有 b64_json 或 url 字段");
        return url;
    }
}
