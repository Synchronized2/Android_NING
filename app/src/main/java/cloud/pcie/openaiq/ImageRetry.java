package cloud.pcie.openaiq;

final class ImageRetry {
    static boolean canRetry(int status, boolean submitted, Exception cause) {
        if (status > 0) return status == 429 || status == 503;
        return !submitted && (cause instanceof java.net.ConnectException
                || cause instanceof java.net.UnknownHostException
                || cause instanceof java.net.SocketTimeoutException
                || cause instanceof java.net.NoRouteToHostException);
    }
}
