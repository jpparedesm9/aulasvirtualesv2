package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** S3 en memoria para tests que no necesitan un S3 externo (los respaldos solo usan subir/descargar/head/borrar). */
public class InMemoryObjectStorage implements ObjectStorage {
    private final Map<String, byte[]> objects = new ConcurrentHashMap<>();
    private final Map<String, String> types = new ConcurrentHashMap<>();
    /** Bucket principal; cualquier otro (la bandeja de RealtimeKit) vive en {@code others}. */
    public static final String MAIN_BUCKET = "main-bucket";
    private final Map<String, byte[]> others = new ConcurrentHashMap<>();
    private final Map<String, String> otherTypes = new ConcurrentHashMap<>();
    private final Set<String> unreachableBuckets = ConcurrentHashMap.newKeySet();
    private volatile boolean copyUnsupported;
    private volatile boolean copyFails;
    private volatile int streamPuts;
    private volatile int serverSideCopies;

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
    /** Simula un S3 caído para escribir: {@code putStream} lanza mientras esté activo (no queda objeto). */
    public void failPuts(boolean fail) { this.failPuts = fail; }
    private volatile boolean failPuts;
    /** Simula un {@link Error} al escribir (p. ej. falta de memoria): {@code putStream} lo lanza mientras no sea nulo. */
    public void failPutsWith(Error error) { this.putError = error; }
    private volatile Error putError;
    /** Se ejecuta una vez en la siguiente lectura ({@code read}), antes de devolver el flujo: simula algo que pasa mientras se descarga. */
    public void onNextRead(Runnable hook) { this.readHook = hook; }
    private volatile Runnable readHook;
    /** Se ejecuta una vez en el siguiente {@code head}, antes de responder: simula algo que pasa mientras se completa una subida. */
    public void onNextHead(Runnable hook) { this.headHook = hook; }
    private volatile Runnable headHook;

    /** Objeto en otro bucket (la bandeja). */
    public void putIn(String bucket, String key, String contentType, byte[] bytes) {
        if (MAIN_BUCKET.equals(bucket)) { put(key, contentType, bytes); return; }
        others.put(bucket + "/" + key, bytes);
        if (contentType == null) otherTypes.remove(bucket + "/" + key); else otherTypes.put(bucket + "/" + key, contentType);
    }
    public boolean existsIn(String bucket, String key) { return MAIN_BUCKET.equals(bucket) ? exists(key) : others.containsKey(bucket + "/" + key); }
    public String contentType(String key) { return types.get(key); }
    /** Simula un almacenamiento que no copia entre buckets (algunos S3 compatibles): {@code copyObject} lanza CopyUnsupportedException. */
    public void copyUnsupported(boolean unsupported) { this.copyUnsupported = unsupported; }
    /** Simula un fallo de copia que NO es «no soportado» (p. ej. permisos): {@code copyObject} lanza IllegalStateException. */
    public void copyFails(boolean fails) { this.copyFails = fails; }
    public void unreachable(String bucket) { unreachableBuckets.add(bucket); }
    public int streamPuts() { return streamPuts; }
    public int serverSideCopies() { return serverSideCopies; }

    @Override public String presignPut(String key, String contentType, long sizeBytes, Duration ttl) { return "memory://put/" + key; }
    @Override public Map<String, String> putHeaders(String contentType) { return Map.of("Content-Type", contentType); }
    @Override public String presignGet(String key, Duration ttl) { return "memory://get/" + key; }
    @Override public String presignGet(String key, Duration ttl, String contentDisposition) {
        return "memory://get/" + key + "?disposition=" + URLEncoder.encode(contentDisposition, StandardCharsets.UTF_8);
    }
    @Override public Optional<ObjectMeta> head(String key) {
        Runnable hook = headHook;
        headHook = null;
        if (hook != null) hook.run();
        byte[] b = objects.get(key);
        return b == null ? Optional.empty() : Optional.of(new ObjectMeta(b.length, types.get(key), "etag"));
    }
    @Override public void delete(String key) {
        if (failDeletes) throw new IllegalStateException("S3 no disponible (simulado)");
        objects.remove(key);
        types.remove(key);
    }
    @Override public java.util.List<String> listKeys(String prefix) {
        if (prefix == null || prefix.isBlank() || prefix.equals("/") || !prefix.endsWith("/")) {
            throw new IllegalArgumentException("prefix must be a non-empty folder ending in /");
        }
        return objects.keySet().stream().filter(k -> k.startsWith(prefix)).sorted().toList();
    }
    /** Como S3: una clave ausente no es error; con {@link #failDeletes} lanza. */
    @Override public void deleteAll(java.util.Collection<String> keys) {
        if (keys.isEmpty()) return;
        if (failDeletes) throw new IllegalStateException("S3 no disponible (simulado)");
        keys.forEach(this::delete);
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

    @Override public Optional<ObjectMeta> headObject(String bucket, String key) {
        if (MAIN_BUCKET.equals(bucket)) return head(key);
        byte[] b = others.get(bucket + "/" + key);
        return b == null ? Optional.empty() : Optional.of(new ObjectMeta(b.length, otherTypes.get(bucket + "/" + key), "etag"));
    }
    @Override public void copyObject(String srcBucket, String srcKey, String dstKey, String contentType) {
        if (copyFails) throw new IllegalStateException("copy failed (simulado)");
        if (copyUnsupported) throw new CopyUnsupportedException(new IllegalStateException("NotImplemented (simulado)"));
        byte[] b = MAIN_BUCKET.equals(srcBucket) ? objects.get(srcKey) : others.get(srcBucket + "/" + srcKey);
        if (b == null) throw new IllegalStateException("no such key " + srcKey);
        serverSideCopies++;
        put(dstKey, contentType, b.clone());
    }
    @Override public InputStream read(String key) {
        Runnable hook = readHook;
        readHook = null;
        if (hook != null) hook.run();
        if (!objects.containsKey(key)) throw new MissingObjectException(key, null);
        return getObject(MAIN_BUCKET, key);
    }
    @Override public InputStream getObject(String bucket, String key) {
        byte[] b = MAIN_BUCKET.equals(bucket) ? objects.get(key) : others.get(bucket + "/" + key);
        if (b == null) throw new IllegalStateException("no such key " + key);
        return new ByteArrayInputStream(b);
    }
    @Override public void putStream(String key, String contentType, InputStream in, long sizeBytes) {
        if (failPuts) throw new IllegalStateException("S3 no disponible (simulado)");
        if (putError != null) throw putError;
        try {
            byte[] b = in.readAllBytes();   // si el flujo falla a medias no queda nada (contrato de ObjectStorage)
            if (sizeBytes >= 0 && b.length != sizeBytes) throw new IllegalStateException("size mismatch " + b.length + " != " + sizeBytes);
            streamPuts++;
            put(key, contentType, b);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
    @Override public void deleteObject(String bucket, String key) {
        if (failDeletes) throw new IllegalStateException("S3 no disponible (simulado)");
        if (MAIN_BUCKET.equals(bucket)) { delete(key); return; }
        others.remove(bucket + "/" + key);
        otherTypes.remove(bucket + "/" + key);
    }
    @Override public boolean headBucket(String bucket) {
        if (unreachableBuckets.contains(bucket)) throw new IllegalStateException("bucket inaccesible (simulado)");
        return true;
    }
}
