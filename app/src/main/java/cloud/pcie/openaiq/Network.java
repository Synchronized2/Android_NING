package cloud.pcie.openaiq;

import java.io.*;
import java.net.*;
import java.util.concurrent.TimeUnit;
import okhttp3.*;

/** A single cancellation scope spans all attempts and nested downloads. */
final class Network {
    static OkHttpClient.Builder defaults() {
        return new OkHttpClient.Builder().retryOnConnectionFailure(false)
                .followRedirects(false).followSslRedirects(false)
                .connectTimeout(15, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS);
    }

    private static OkHttpClient timed(int read, int total) {
        return defaults().readTimeout(read, TimeUnit.SECONDS).callTimeout(total, TimeUnit.SECONDS).build();
    }
    static volatile OkHttpClient CHAT = timed(120, 300);
    static volatile OkHttpClient READ = timed(22, 40);
    static volatile OkHttpClient IMAGE = timed(600, 720);
    static final OkHttpClient DOWNLOAD = timed(90, 180).newBuilder().followRedirects(true).build();
    static final int TRIES = 3;

    static Request.Builder request(String url, String key) throws IOException {
        HttpUrl target = HttpUrl.parse(url);
        if (target == null || !target.isHttps() || !target.username().isEmpty() || !target.password().isEmpty())
            throw new IOException("请使用有效的 HTTPS 地址");
        Request.Builder builder = new Request.Builder().url(target);
        if (key != null && !key.isEmpty()) builder.header("Authorization", "Bearer " + key);
        return builder;
    }

    static class Scope {
        private volatile boolean cancelled;
        private Call active;

        synchronized void cancel() {
            cancelled = true;
            if (active != null) active.cancel();
            notifyAll();
        }
        boolean isCancelled() { return cancelled || Thread.currentThread().isInterrupted(); }

        synchronized void check() throws InterruptedIOException {
            if (isCancelled()) throw new InterruptedIOException("已取消");
        }

        synchronized void backoff(int attempt) throws InterruptedIOException {
            check();
            try { wait(300L << (attempt - 1)); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            check();
        }

        Response execute(OkHttpClient client, Request request) throws IOException {
            for (int attempt = 1; ; attempt++) {
                Call call = client.newCall(request);
                synchronized (this) { check(); active = call; }
                boolean retry = request.method().equals("GET") && attempt < TRIES;
                try {
                    Response response = call.execute();
                    if (isCancelled()) { response.close(); check(); }
                    if (!retry || !transientStatus(response.code())) return response;
                    response.close();
                } catch (IOException failure) {
                    if (!retry || !transientFailure(failure)) throw failure;
                }
                backoff(attempt);
            }
        }
    }

    static boolean transientFailure(IOException failure) {
        return failure instanceof SocketTimeoutException || failure instanceof UnknownHostException
                || failure instanceof SocketException || failure instanceof EOFException;
    }

    static boolean transientStatus(int code) {
        return code == 408 || code == 429 || code == 502 || code == 503 || code == 504;
    }

    enum Failure { CANCELLED, TIMEOUT, AUTHENTICATION, SERVER, OFFLINE, OTHER }

    static Failure classify(Exception error, int code, boolean cancelled) {
        if (cancelled) return Failure.CANCELLED;
        if (code == 401 || code == 403) return Failure.AUTHENTICATION;
        if (code == 408 || code == 504 || error instanceof InterruptedIOException) return Failure.TIMEOUT;
        if (code >= 500) return Failure.SERVER;
        if (error instanceof UnknownHostException || error instanceof SocketException) return Failure.OFFLINE;
        return Failure.OTHER;
    }

    static String explain(Exception error, int status, String key) {
        String detail = error.getMessage();
        if (detail == null) detail = "网络请求失败，请检查服务地址和网络连接。";
        switch (classify(error, status, false)) {
            case AUTHENTICATION: detail = "认证失败，请检查 API Key（HTTP " + status + "）"; break;
            case TIMEOUT: detail = "网络请求超时，请稍后重试。"; break;
            case SERVER: detail = "服务端错误：" + detail; break;
            case OFFLINE: detail = "网络不可用，请检查网络连接。"; break;
            default: break;
        }
        if (key != null && !key.isEmpty()) detail = detail.replace(key, "[REDACTED]");
        detail = detail.replaceAll("(?i)(Bearer\\s+|sk-)[^\\s\"',}]+", "[REDACTED]");
        return detail.substring(0, Math.min(320, detail.length()));
    }
}
