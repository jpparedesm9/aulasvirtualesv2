package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** S3 en memoria para tests que no necesitan MinIO (los respaldos solo usan subir/descargar/head/borrar). */
public class InMemoryObjectStorage implements ObjectStorage {
    private final Map<String, byte[]> objects = new ConcurrentHashMap<>();
    private final Map<String, String> types = new ConcurrentHashMap<>();

    public void put(String key, String contentType, byte[] bytes) {
        objects.put(key, bytes);
        if (contentType == null) types.remove(key); else types.put(key, contentType);
    }
    public byte[] bytes(String key) { return objects.get(key); }
    public boolean exists(String key) { return objects.containsKey(key); }
    public int count() { return objects.size(); }
    /** Simula un S3 caído: {@code delete} lanza mientras esté activo (el objeto permanece). */
    public void failDeletes(boolean fail) { this.failDeletes = fail; }
    private volatile boolean failDeletes;

    @Override public String presignPut(String key, String contentType, long sizeBytes, Duration ttl) { return "memory://put/" + key; }
    @Override public Map<String, String> putHeaders(String contentType) { return Map.of("Content-Type", contentType); }
    @Override public String presignGet(String key, Duration ttl) { return "memory://get/" + key; }
    @Override public String presignGet(String key, Duration ttl, String contentDisposition) {
        return "memory://get/" + key + "?disposition=" + URLEncoder.encode(contentDisposition, StandardCharsets.UTF_8);
    }
    @Override public Optional<ObjectMeta> head(String key) {
        byte[] b = objects.get(key);
        return b == null ? Optional.empty() : Optional.of(new ObjectMeta(b.length, types.get(key), "etag"));
    }
    @Override public void delete(String key) {
        if (failDeletes) throw new IllegalStateException("S3 no disponible (simulado)");
        objects.remove(key);
        types.remove(key);
    }
    @Override public void upload(String key, String contentType, Path file) {
        try {
            put(key, contentType, Files.readAllBytes(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
    @Override public void download(String key, Path target) {
        byte[] b = objects.get(key);
        if (b == null) throw new IllegalStateException("no such key " + key);
        try {
            Files.write(target, b);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
    @Override public String publicUrl(String key) { return "memory://public/" + key; }
}
