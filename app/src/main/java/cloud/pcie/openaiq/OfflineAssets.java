package cloud.pcie.openaiq;

import android.content.res.AssetManager;
import java.io.*;
import java.util.*;
import java.nio.charset.StandardCharsets;

final class OfflineAssets {
    private static volatile Map<String,String> aliases;

    static InputStream open(AssetManager assets, String path) throws IOException {
        Map<String,String> index = aliases;
        if (index == null) index = load(assets);
        return assets.open(index.getOrDefault(path,path));
    }

    private static synchronized Map<String,String> load(AssetManager assets) throws IOException {
        if (aliases != null) return aliases;
        Map<String,String> index = new HashMap<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                assets.open("live2d/aliases.tsv"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                int i = line.indexOf('\t');
                if (i <= 0) throw new IOException("Invalid offline model index");
                index.put(line.substring(0,i),line.substring(i+1));
            }
        }
        aliases = index;
        return index;
    }
}
