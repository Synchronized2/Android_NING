package cloud.pcie.openaiq;

import android.content.Context;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class WeatherUseCase {
    interface Query { String run(WeatherClient client) throws Exception; }
    interface Callback { void done(String answer, String error); }
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Context context;
    private volatile WeatherClient current;

    WeatherUseCase(Context context) { this.context = context.getApplicationContext(); }

    void execute(Query query, Callback callback) {
        cancel();
        WeatherClient client = current = new WeatherClient(context);
        executor.execute(() -> {
            if (client != current) return;
            try {
                String answer = query.run(client);
                if (client == current) callback.done(answer, null);
            } catch (Exception e) {
                if (client == current) callback.done(null, Network.explain(e, client.status, ""));
            }
        });
    }

    void cancel() {
        WeatherClient client = current;
        current = null;
        if (client != null) client.cancel();
    }

    void close() { cancel(); executor.shutdownNow(); }
}
