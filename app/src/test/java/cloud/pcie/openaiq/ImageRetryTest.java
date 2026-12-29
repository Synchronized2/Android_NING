package cloud.pcie.openaiq;

import org.junit.Test;
import static org.junit.Assert.*;
public class ImageRetryTest {
    @Test public void noReplayAfterReadTimeoutOrBadCredentials() {
        for (int status : new int[]{400,401,403,404,422,500,504,200,0})
            assertFalse(ImageRetry.canRetry(status, true, new java.net.SocketTimeoutException()));
    }
    @Test public void retryBeforeUploadOrExplicitBackpressure() {
        assertTrue(ImageRetry.canRetry(0, false, new java.net.ConnectException()));
        assertTrue(ImageRetry.canRetry(429, true, null));
        assertTrue(ImageRetry.canRetry(503, true, null));
    }
}
