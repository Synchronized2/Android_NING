package cloud.pcie.openaiq;

import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.Assert.*;

public class ImageResponseTest {
    private InputStream data(String body) {
        return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
    }

    @Test public void streamedLargeImage() throws Exception {
        // 48 MiB decoded from a generated stream, without allocating an input array.
        final int length = 64 * 1024 * 1024;
        InputStream base64 = new InputStream() {
            int left = length;
            public int read() { return left-- > 0 ? 'A' : -1; }
            public int read(byte[] b, int off, int n) {
                if (left <= 0) return -1;
                n = Math.min(left, n);
                Arrays.fill(b, off, off+n, (byte)'A');
                left -= n;
                return n;
            }
        };
        InputStream input = new SequenceInputStream(Collections.enumeration(Arrays.asList(
                data("{\"data\":[{\"b64_json\":\""),base64,data("\"}]}"))));
        long[] count = {0,0};
        Runtime runtime = Runtime.getRuntime();
        System.gc();
        long initial = runtime.totalMemory()-runtime.freeMemory();
        assertNull(ImageResponse.parse(input,new OutputStream() {
            public void write(int b) { count[0]++; }
            public void write(byte[] b, int off, int n) {
                count[0] += n;
                count[1] = Math.max(count[1], runtime.totalMemory()-runtime.freeMemory()-initial);
            }
        },ImageResponse.IMAGE_LIMIT));
        assertEquals(48L*1024*1024, count[0]);
        System.out.println("Sampled heap growth bytes: " + count[1]);
        assertTrue(count[1] < 16L*1024*1024);
    }

    @Test public void boundsUrlAndInvalidData() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertEquals("https://example.org/x", ImageResponse.parse(data(
                "{\"data\":[{\"url\":\"https://example.org/x\"}]}"), out, 5));
        assertThrows(IOException.class, () -> ImageResponse.bounded(data("123456"), 4).read(new byte[8]));
        for (String payload : new String[]{"{\"data\":[{\"b64_json\":\"AQID\"}]}",
                "{\"data\":[{\"b64_json\":\"!\"}]}","{\"error\":{}}","{\"data\":[{}","{}"})
            assertThrows(IOException.class, () -> ImageResponse.parse(data(payload),out,2));
    }
}
