import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.*;

/** JDK 17+. Only generated files are touched. The alias file uses UTF-8 paths. */
class PackNingAssets {
    static final int IDAT = 0x49444154;
    static final AtomicLong savings = new AtomicLong();

    public static void main(String[] args) throws Exception {
        Path src = Path.of(args[0]).toRealPath(), dest = Path.of(args[1]).toAbsolutePath().normalize();
        if (!dest.endsWith(Path.of("build","generated","ningAssets")) || dest.startsWith(src))
            throw new IllegalArgumentException("Unexpected assets output");
        Files.createDirectories(dest);
        var digests = new HashMap<String,String>();
        var outputs = new HashSet<Path>();
        List<String> aliases = new ArrayList<>();
        List<Future<?>> jobs = new ArrayList<>();
        ExecutorService workers = Executors.newFixedThreadPool(4);
        try (var paths = Files.walk(src)) {
            for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                String name = src.relativize(path).toString().replace('\\','/');
                Path out = dest.resolve(name);
                byte[] hash = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path));
                if (name.startsWith("live2d/") && !name.equals("live2d/catalog.json")) {
                    String ext = name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
                    String first = digests.putIfAbsent(ext + ":" + HexFormat.of().formatHex(hash), name);
                    if (first != null) {
                        aliases.add(name + "\t" + first);
                        continue;
                    }
                }
                outputs.add(out);
                jobs.add(workers.submit(() -> {
                    byte[] data = Files.readAllBytes(path);
                    if (name.endsWith(".png")) data = optimize(data);
                    Files.createDirectories(out.getParent());
                    Files.write(out,data);
                    return null;
                }));
            }
            for (var job : jobs) job.get();
        } finally { workers.shutdown(); }
        Path index = dest.resolve("live2d/aliases.tsv");
        Files.write(index, aliases);
        outputs.add(index);
        // Drop stale output from earlier runs (e.g. after changing an alias).
        try (var old = Files.walk(dest)) {
            for (Path f : old.filter(Files::isRegularFile).toList())
                if (!outputs.contains(f)) Files.delete(f);
        }
        System.out.println("Offline aliases: " + aliases.size() + ", PNG bytes saved: " + savings.get());
    }

    // Recompress filtered scanlines, leaving color profiles, alpha and all ancillary chunks intact.
    static byte[] optimize(byte[] png) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(png));
        if (png.length < 30 || in.readLong() != 0x89504e470d0a1a0aL) return png;
        var compressed = new ByteArrayOutputStream();
        int start = -1, end = 0;
        while (in.available() >= 12) {
            int offset = png.length - in.available();
            int len = in.readInt(), type = in.readInt();
            if (type == IDAT) {
                if (start < 0) start = offset;
                else if (offset != end) return png;
                compressed.write(png,offset+8,len);
                end = offset+12+len;
            }
            in.skipNBytes(4L+len);
        }
        if (start < 0) return png;
        var result = new ByteArrayOutputStream();
        Deflater deflater = new Deflater(7);
        try (var raw = new InflaterInputStream(new ByteArrayInputStream(compressed.toByteArray()));
             var out = new DeflaterOutputStream(result,deflater,65536)) {
            raw.transferTo(out);
        } finally { deflater.end(); }
        byte[] payload = result.toByteArray();
        if (payload.length + 12 >= end-start) return png;
        var buf = new ByteArrayOutputStream();
        var out = new DataOutputStream(buf);
        out.write(png,0,start);
        out.writeInt(payload.length);
        out.writeInt(IDAT);
        out.write(payload);
        CRC32 crc = new CRC32();
        crc.update(buf.toByteArray(),start+4,4+payload.length);
        out.writeInt((int)crc.getValue());
        out.write(png,end,png.length-end);
        savings.addAndGet(png.length-buf.size());
        return buf.toByteArray();
    }
}
