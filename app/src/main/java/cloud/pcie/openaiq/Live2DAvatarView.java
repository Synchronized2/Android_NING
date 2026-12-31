package cloud.pcie.openaiq;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.util.AttributeSet;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.InputStream;

public final class Live2DAvatarView extends WebView {
    private static final String ASSET_ORIGIN = "https://ning.local/";
    interface Listener {
        void onReady(String modelName);
        void onError(String message);
    }

    private Listener listener;
    private boolean pageLoaded;
    private boolean modelReady;
    private boolean disposed;
    private int generation;
    private String versionPath;
    private String pageUrl;

    static boolean local(Uri uri, String prefix) {
        String path = uri.getPath();
        return "https".equals(uri.getScheme()) && "ning.local".equals(uri.getEncodedAuthority())
                && path != null && path.startsWith(prefix) && !path.contains("..")
                && path.indexOf(92) < 0 && path.indexOf(0) < 0;
    }
    private boolean visibleStage = true;
    private boolean paused;
    private boolean unloaded;
    private final Runnable unload = () -> {
        if (!paused || disposed || pageUrl == null) return;
        generation++;
        unloaded = true;
        pageLoaded = modelReady = false;
        pageUrl = null;
        stopLoading();
        loadUrl("about:blank");
    };

    void setRendering(boolean enabled) {
        if (visibleStage == enabled) return;
        visibleStage = enabled;
        applyRendering();
    }

    private void applyRendering() {
        evaluate("window.avatar&&window.avatar.setRendering(" + (visibleStage && !paused) + ");");
    }

    @Override public void onPause() {
        paused = true;
        applyRendering();
        super.onPause();
        removeCallbacks(unload);
        postDelayed(unload, 30000);
    }

    @Override public void onResume() {
        removeCallbacks(unload);
        super.onResume();
        if (unloaded && !disposed) {
            unloaded = false;
            setModel(modelId);
        }
        paused = false;
        applyRendering();
    }

    private String pendingState = "idle";
    private boolean pendingSpeaking;
    private String pendingViewMode = "portrait";
    private String modelId = "hiyori";

    public Live2DAvatarView(Context context) {
        this(context, null);
    }

    public Live2DAvatarView(Context context, AttributeSet attributes) {
        super(context, attributes);
        initialize();
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void initialize() {
        setBackgroundColor(Color.TRANSPARENT);
        setLayerType(LAYER_TYPE_HARDWARE, null);
        setVerticalScrollBarEnabled(false);
        setHorizontalScrollBarEnabled(false);
        WebSettings settings = getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setAllowFileAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        versionPath = "/v" + new java.io.File(getContext().getApplicationInfo().sourceDir).lastModified() + "/live2d/";
        settings.setAllowContentAccess(false);
        // The bundled Cubism 2 runtime uses sessionStorage for interaction state.
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(true);
        addJavascriptInterface(new AvatarBridge(), "AndroidAvatar");
        setWebChromeClient(new WebChromeClient());
        setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(
                    WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (!local(uri, versionPath) || !"GET".equals(request.getMethod()))
                    return new WebResourceResponse("text/plain", "UTF-8", null);
                String assetPath = "live2d/" + uri.getPath().substring(versionPath.length());
                try {
                    InputStream input = OfflineAssets.open(getContext().getAssets(), assetPath);
                    return new WebResourceResponse(mimeType(assetPath), "UTF-8", 200, "OK",
                            java.util.Collections.singletonMap("Cache-Control", "private, max-age=604800"), input);
                } catch (Exception ignored) {
                    return new WebResourceResponse("text/plain", "UTF-8", null);
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !request.getUrl().toString().equals(pageUrl);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (disposed || !url.equals(pageUrl)) return;
                pageLoaded = true;
                applyState();
            }
        });
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    void setModel(String modelId) {
        String next = modelId == null || modelId.trim().isEmpty() ? "hiyori" : modelId.trim();
        if (disposed || next.equals(this.modelId) && pageUrl != null) {
            return;
        }
        this.modelId = next;
        pageLoaded = modelReady = false;
        int token = ++generation;
        if (pageUrl == null) loadModelPage();
        else {
            pageUrl = null;
            evaluateJavascript("window.avatar&&window.avatar.dispose()", ignored -> {
                if (!disposed && generation == token) loadModelPage();
            });
        }
    }

    boolean isReadyForModel(String modelId) {
        return modelReady && this.modelId.equals(modelId);
    }

    private boolean lowMemory = getContext().getSystemService(android.app.ActivityManager.class).isLowRamDevice();

    private void loadModelPage() {
        pageUrl = ASSET_ORIGIN + versionPath.substring(1) + "index.html?model=" + Uri.encode(modelId)
                + "&generation=" + generation
                + (lowMemory ? "&lowRam=1" : "");
        loadUrl(pageUrl);
    }

    private static String mimeType(String path) {
        String lower = path.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".html")) return "text/html";
        if (lower.endsWith(".js")) return "application/javascript";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        return "application/octet-stream";
    }

    void setAvatarState(String state) {
        String next = state == null || state.isEmpty() ? "idle" : state;
        if (next.equals(pendingState)) return;
        pendingState = next;
        applyAnimationState();
    }

    void setSpeaking(boolean speaking) {
        if (pendingSpeaking == speaking) return;
        pendingSpeaking = speaking;
        applyAnimationState();
    }

    void setViewMode(boolean fullBody) {
        String next = fullBody ? "full" : "portrait";
        if (next.equals(pendingViewMode)) return;
        pendingViewMode = next;
        applyViewMode();
    }

    void triggerGesture() {
        evaluate("window.avatar&&typeof window.avatar.triggerGesture==='function'"
                + "&&window.avatar.triggerGesture();");
    }

    private void applyState() {
        applyRendering();
        applyAnimationState();
        applyViewMode();
    }

    private void applyAnimationState() {
        String escapedState = pendingState.replace("\\", "\\\\").replace("'", "\\'");
        evaluate("window.avatar&&typeof window.avatar.setState==='function'"
                + "&&window.avatar.setState('" + escapedState + "');"
                + "window.avatar&&typeof window.avatar.setSpeaking==='function'"
                + "&&window.avatar.setSpeaking(" + pendingSpeaking + ");");
    }

    private void applyViewMode() {
        evaluate("window.avatar&&typeof window.avatar.setViewMode==='function'"
                + "&&window.avatar.setViewMode('" + pendingViewMode + "');");
    }

    private void evaluate(String script) {
        if (pageLoaded) {
            evaluateJavascript(script, null);
        }
    }

    @Override public void destroy() {
        if (disposed) return;
        disposed = true;
        removeCallbacks(unload);
        listener = null;
        pageLoaded = false;
        stopLoading();
        removeJavascriptInterface("AndroidAvatar");
        if (getParent() instanceof android.view.ViewGroup)
            ((android.view.ViewGroup) getParent()).removeView(this);
        super.destroy();
    }

    private final class AvatarBridge {
        @JavascriptInterface
        public void onReady(String modelName, int token) {
            post(() -> {
                if (disposed || token != generation) return;
                modelReady = true;
                if (listener != null) {
                    listener.onReady(modelName);
                }
                applyState();
            });
        }

        @JavascriptInterface
        public void onError(String message, int token) {
            post(() -> {
                if (disposed || token != generation) return;
                if (listener != null) {
                    listener.onError(message);
                }
            });
        }
    }
}
