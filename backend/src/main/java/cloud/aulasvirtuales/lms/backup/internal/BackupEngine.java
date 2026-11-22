package cloud.aulasvirtuales.lms.backup.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.PasswordHasher;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Class: BackupEngine
 *
 * Motor de respaldo nativo de una institución (equivalente al plan de backup de Moodle, sin XML ni objetos serializados).
 *
 * *Paquete* (ZIP): {@code manifest.json}, {@code data/<tabla>.ndjson} (una fila JSON por línea, volcada con
 * {@code to_jsonb}) y, opcionalmente, {@code files/<assetId>} con el contenido de los archivos. El volcado se hace en una
 * transacción {@code REPEATABLE READ} de solo lectura (instantánea coherente) y la RLS limita todo al tenant actual.
 *
 * *Restauración*: en una única transacción se borran las tablas registradas de la institución y se insertan las del
 * paquete. Tolera esquemas posteriores al del respaldo (solo se insertan las columnas presentes; el resto toma su valor por
 * defecto) y rechaza los de una versión más nueva que la de la aplicación. Los ids de {@code scope_node} (identidad global)
 * se reasignan y sus paths se recalculan; el {@code tenant_id} de cada fila se fuerza al del tenant actual.
 */
@Component
class BackupEngine {

    private static final Logger log = LoggerFactory.getLogger(BackupEngine.class);
    static final String APP = "aulasvirtuales";
    static final int FORMAT_VERSION = 1;
    private static final int BATCH = 500;

    record TableEntry(String name, long rows, String sha256) { }
    record TenantSettings(String defaultLocale, List<String> supportedLocales, Map<String, Object> settings) { }
    record Manifest(String app, int formatVersion, String schemaVersion, UUID tenantId, String tenantSlug, Instant createdAt,
                    boolean includesFiles, long fileCount, TenantSettings tenant, List<TableEntry> tables) { }
    record Report(Map<String, Object> stats, List<String> warnings) { }

    private final List<BackupContributor> contributors;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final ObjectStorage storage;
    private final TenantLookup tenants;
    private final BackupProperties props;
    private final TransactionTemplate readTx;
    private final TransactionTemplate writeTx;
    private final Permissions permissions;

    BackupEngine(List<BackupContributor> contributors, JdbcTemplate jdbc, ObjectMapper mapper, ObjectStorage storage,
                 TenantLookup tenants, BackupProperties props, PlatformTransactionManager txManager, Permissions permissions) {
        this.contributors = contributors.stream().sorted(Comparator.comparingInt(BackupContributor::getOrder)).toList();
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.storage = storage;
        this.tenants = tenants;
        this.props = props;
        this.readTx = new TransactionTemplate(txManager);
        this.readTx.setReadOnly(true);
        this.readTx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.writeTx = new TransactionTemplate(txManager);
        this.permissions = permissions;
    }

    /**
     * Function: tables
     *
     * Tablas registradas por todos los {@code BackupContributor}, en el orden de los contribuidores (la restauración las borra en
     * orden inverso y las inserta en este orden).
     */
    List<BackupTable> tables() {
        return contributors.stream().flatMap(c -> c.tables().stream()).toList();
    }

    // ================================================================== respaldo

    /**
     * Function: create
     *
     * Escribe el paquete ZIP de la institución actual en {@code out}: una entrada por tabla y, al final, el manifiesto con el
     * recuento y el SHA-256 de cada tabla. Todo el volcado ocurre en una única transacción de solo lectura REPEATABLE READ.
     *
     * Parameters:
     *
     *    out          - Archivo de destino; su carpeta se usa como espacio de trabajo temporal para los archivos.
     *    includeFiles - Si es verdadero, añade el contenido de los archivos READY de la institución.
     *
     * Throws:
     *
     *    FilesTooLargeException si los archivos superan {@code app.backup.max-archive-bytes}.
     */
    Manifest create(Path out, boolean includeFiles) {
        TenantInfo tenant = tenants.require();
        Path workDir = out.getParent();
        return readTx.execute(status -> {
            try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(out), 1 << 16))) {
                List<TableEntry> entries = new ArrayList<>();
                for (BackupTable t : tables()) entries.add(dump(zip, t));
                long files = includeFiles ? dumpFiles(zip, workDir) : 0;
                Manifest m = new Manifest(APP, FORMAT_VERSION, schemaVersion(), tenant.id(), tenant.slug(), Instant.now(), includeFiles,
                        files, new TenantSettings(tenant.defaultLocale(), tenant.supportedLocales(), tenant.settings()), entries);
                zip.putNextEntry(new ZipEntry("manifest.json"));
                zip.write(mapper.writeValueAsBytes(m));
                zip.closeEntry();
                return m;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    private TableEntry dump(ZipOutputStream zip, BackupTable t) throws IOException {
        zip.putNextEntry(new ZipEntry("data/" + t.name() + ".ndjson"));
        MessageDigest sha = sha256();
        long[] rows = {0};
        String sql = "SELECT to_jsonb(t)::text FROM " + quote(t.name()) + " t"
                + (t.rowFilter() == null ? "" : " WHERE " + t.rowFilter()) + " ORDER BY " + t.orderBy();
        jdbc.query(con -> {
            PreparedStatement ps = con.prepareStatement(sql);
            ps.setFetchSize(1000);
            return ps;
        }, (RowCallbackHandler) rs -> {          // JdbcTemplate ya posiciona cada fila: aquí solo se escribe la actual
            try {
                byte[] line = (rs.getString(1) + "\n").getBytes(StandardCharsets.UTF_8);
                zip.write(line);
                sha.update(line);
                rows[0]++;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        zip.closeEntry();
        return new TableEntry(t.name(), rows[0], hex(sha.digest()));
    }

    /**
     * Class: FilesTooLargeException
     *
     * Los archivos a incluir superan {@code app.backup.max-archive-bytes}. Es un BACKUP_INVALID con el mismo mensaje de siempre (el
     * respaldo manual falla con él); el programado lo atrapa para guardar el respaldo solo con los datos ({@link BackupService}).
     */
    static final class FilesTooLargeException extends DomainException {
        private final long totalBytes;
        private final long limitBytes;

        FilesTooLargeException(long totalBytes, long limitBytes) {
            super(ErrorCode.BACKUP_INVALID, "the files to include exceed the maximum backup size of " + limitBytes
                    + " bytes; create the backup without files");
            this.totalBytes = totalBytes;
            this.limitBytes = limitBytes;
        }

        long totalBytes() { return totalBytes; }
        long limitBytes() { return limitBytes; }
    }

    /**
     * Function: dumpFiles
     *
     * Copia el contenido de los archivos READY del tenant (desde S3) dentro del paquete. Si el total supera
     * {@code app.backup.max-archive-bytes} (el tope con el que luego se importa o restaura un paquete) falla pronto con
     * {@link FilesTooLargeException}, antes de descargar nada, en vez de generar un paquete que no se podría usar o que agotaría el disco.
     */
    private long dumpFiles(ZipOutputStream zip, Path workDir) throws IOException {
        String assetFilter = tables().stream().filter(t -> t.name().equals("asset") && t.rowFilter() != null)
                .map(t -> " AND " + t.rowFilter()).findFirst().orElse("");     // mismas filas que el volcado de asset
        List<Map<String, Object>> assets = jdbc.queryForList(
                "SELECT t.id, t.storage_key, t.size_bytes FROM asset t WHERE t.status = 'READY'" + assetFilter + " ORDER BY t.created_at, t.id");
        long limit = props.maxArchiveBytes();
        long total = 0;
        for (Map<String, Object> a : assets) total += ((Number) a.get("size_bytes")).longValue();
        if (total > limit) throw new FilesTooLargeException(total, limit);
        long count = 0;
        for (Map<String, Object> a : assets) {
            Path tmp = workDir.resolve("asset-" + a.get("id"));
            try {
                storage.download((String) a.get("storage_key"), tmp);
            } catch (RuntimeException e) {
                log.warn("Archivo {} omitido del respaldo (no se pudo leer de S3): {}", a.get("id"), e.getClass().getSimpleName());
                continue;
            }
            zip.putNextEntry(new ZipEntry("files/" + a.get("id")));
            Files.copy(tmp, zip);
            zip.closeEntry();
            Files.delete(tmp);
            count++;
        }
        return count;
    }

    // ================================================================== lectura y validación

    /**
     * Function: readManifest
     *
     * Lee y valida el manifiesto de un paquete: debe ser un ZIP de esta aplicación, de un formato conocido, creado con un esquema
     * igual o anterior al actual y con tenant y tablas declarados. Cualquier fallo es BACKUP_INVALID.
     */
    Manifest readManifest(Path archive) {
        try (ZipFile zf = new ZipFile(archive.toFile())) {
            return readManifest(zf);
        } catch (IOException e) {
            throw invalid("not a valid zip archive");
        }
    }

    private Manifest readManifest(ZipFile zf) throws IOException {
        ZipEntry e = zf.getEntry("manifest.json");
        if (e == null || e.getSize() > 5_000_000) throw invalid("manifest.json missing");
        Manifest m;
        try (InputStream in = zf.getInputStream(e)) {
            m = mapper.readValue(in.readNBytes(5_000_000), Manifest.class);
        } catch (RuntimeException ex) {
            throw invalid("manifest.json unreadable");
        }
        if (!APP.equals(m.app())) throw invalid("not an Aulas Virtuales backup");
        if (m.formatVersion() < 1 || m.formatVersion() > FORMAT_VERSION) throw invalid("unsupported format version " + m.formatVersion());
        if (m.schemaVersion() == null || compareVersions(m.schemaVersion(), schemaVersion()) > 0) {
            throw invalid("created by a newer version of the platform (schema " + m.schemaVersion() + ")");
        }
        if (m.tenantId() == null || m.tables() == null) throw invalid("incomplete manifest");
        return m;
    }

    // ================================================================== restauración

    /**
     * Function: restore
     *
     * Restaura el paquete sobre la institución actual en una única transacción con las restricciones diferidas: borra las tablas
     * registradas (en orden inverso) y reinserta las del paquete. Fuerza el {@code tenant_id} al actual, reubica las claves de
     * almacenamiento al prefijo del tenant actual (rechazando las que salgan de la institución o contengan {@code ..}), rechaza los
     * hashes de credencial con coste desmedido, verifica el recuento y el SHA-256 de cada tabla y limita los bytes descomprimidos a
     * ocho veces {@code app.backup.max-archive-bytes} (anti zip-bomb).
     *
     * Si el paquete es de un esquema anterior, cada rol recupera los permisos por defecto de su arquetipo que le falten. Los archivos
     * del paquete se vuelven a subir al almacén y se avisa si quedan assets sin objeto.
     *
     * Returns:
     *
     *    Filas restauradas por tabla y las advertencias (tablas ausentes o desconocidas, permisos concedidos, archivos faltantes).
     *
     * Throws:
     *
     *    DomainException BACKUP_INVALID si el paquete no es legible o no supera las validaciones.
     */
    Report restore(Path archive) {
        UUID tenantId = TenantContext.require();
        List<String> warnings = new ArrayList<>();
        Map<String, Object> stats = new LinkedHashMap<>();
        try (ZipFile zf = new ZipFile(archive.toFile())) {
            Manifest m = readManifest(zf);
            Map<String, TableEntry> declared = new HashMap<>();
            for (TableEntry t : m.tables()) declared.put(t.name(), t);
            long[] budget = {props.maxArchiveBytes() * 8};          // tope de bytes descomprimidos (anti zip-bomb)
            String current = schemaVersion();

            writeTx.executeWithoutResult(status -> {
                jdbc.execute("SET CONSTRAINTS ALL DEFERRED");
                List<BackupTable> tables = tables();
                for (int i = tables.size() - 1; i >= 0; i--) jdbc.update("DELETE FROM " + quote(tables.get(i).name()));
                applyTenantSettings(m.tenant(), tenantId, warnings);
                Map<Long, Long> nodeMap = new HashMap<>();
                for (BackupTable t : tables) {
                    TableEntry decl = declared.get(t.name());
                    ZipEntry entry = zf.getEntry("data/" + t.name() + ".ndjson");
                    if (decl == null || entry == null) {
                        warnings.add("table " + t.name() + " not present in the backup (left empty)");
                        stats.put(t.name(), 0L);
                        continue;
                    }
                    long rows = t.scopeNode() ? restoreScopeNodes(zf, entry, decl, tenantId, nodeMap, budget)
                            : restoreTable(zf, entry, decl, t, m, tenantId, nodeMap, budget);
                    stats.put(t.name(), rows);
                }
                // Un paquete de un esquema anterior no trae los permisos que se crearon después (y el producto no tiene editor de roles):
                // cada rol recupera los de su arquetipo que le falten. Uno de la versión actual se restaura tal cual.
                if (compareVersions(m.schemaVersion(), current) < 0) {
                    List<String> granted = permissions.grantMissingArchetypeDefaults();
                    if (!granted.isEmpty()) {
                        warnings.add("default permissions granted by role archetype (the backup predates them): " + String.join(", ", granted));
                    }
                }
            });
            for (String name : declared.keySet()) {
                if (tables().stream().noneMatch(t -> t.name().equals(name))) warnings.add("table " + name + " ignored (unknown to this version)");
            }
            if (m.includesFiles()) stats.put("filesRestored", restoreFiles(zf, warnings));
            long missing = countMissingObjects();
            if (missing > 0) {                              // paquete sin archivos (o con objetos que no se pudieron subir): que no pase en silencio
                stats.put("filesMissing", missing);
                warnings.add(missing + " files (including videos) are not in storage: the backup was made without files or they could not be restored");
            }
        } catch (IOException e) {
            throw invalid("cannot read archive: " + e.getClass().getSimpleName());
        }
        return new Report(stats, warnings);
    }

    private long restoreTable(ZipFile zf, ZipEntry entry, TableEntry decl, BackupTable t, Manifest m, UUID tenantId,
                              Map<Long, Long> nodeMap, long[] budget) {
        Set<String> columns = columnsOf(t.name());
        String oldPrefix = "t/" + m.tenantId() + "/";
        String newPrefix = "t/" + tenantId + "/";
        long rows = 0;
        String batchSql = null;
        List<String> batch = new ArrayList<>();
        MessageDigest sha = sha256();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                limited(new DigestInputStream(zf.getInputStream(entry), sha), budget), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                JsonNode node = mapper.readTree(line);
                if (!(node instanceof ObjectNode row)) throw invalid("malformed row in " + t.name());
                row.put("tenant_id", tenantId.toString());
                for (String col : t.nodeColumns()) {
                    JsonNode v = row.get(col);
                    if (v == null || v.isNull()) continue;
                    Long mapped = nodeMap.get(v.asLong());
                    if (mapped == null) throw invalid("dangling context reference in " + t.name());
                    row.put(col, mapped);
                }
                for (String col : t.storageKeyColumns()) {
                    JsonNode v = row.get(col);
                    if (v == null || v.isNull()) continue;
                    String key = v.asString();
                    if (!key.startsWith(oldPrefix) || key.contains("..")) throw invalid("storage key outside the institution in " + t.name());
                    row.put(col, newPrefix + key.substring(oldPrefix.length()));
                }
                // El coste de la KDF va dentro del hash: uno desmedido tumbaría el login. Se rechaza (anularlo abriría el curso).
                for (String col : t.credentialHashColumns()) {
                    JsonNode v = row.get(col);
                    if (v == null || v.isNull()) continue;
                    if (!v.isString() || !PasswordHasher.costWithinLimits(v.asString())) throw invalid("unsupported credential hash in " + t.name());
                }
                if (t.rowValidator() != null && !t.rowValidator().accepts(col -> textOf(row, col))) throw invalid("invalid row in " + t.name());
                List<String> cols = new ArrayList<>();
                for (String name : row.propertyNames()) if (columns.contains(name)) cols.add(name);
                Collections.sort(cols);
                String sql = insertSql(t.name(), cols);
                if (batchSql != null && !batchSql.equals(sql)) { flush(batchSql, batch); }
                batchSql = sql;
                batch.add(mapper.writeValueAsString(row));
                rows++;
                if (batch.size() >= BATCH) flush(batchSql, batch);
            }
            if (!batch.isEmpty()) flush(batchSql, batch);
        } catch (IOException e) {
            throw invalid("cannot read " + t.name());
        }
        verify(t.name(), decl, rows, hex(sha.digest()));
        return rows;
    }

    private static String textOf(ObjectNode row, String column) {
        JsonNode v = row.get(column);
        return v != null && v.isString() ? v.asString() : null;
    }

    /**
     * Function: restoreScopeNodes
     *
     * Los ids de scope_node son identidad global: se insertan de nuevo y los paths se recomponen con los ids nuevos.
     */
    private long restoreScopeNodes(ZipFile zf, ZipEntry entry, TableEntry decl, UUID tenantId, Map<Long, Long> nodeMap, long[] budget) {
        Map<Long, String> newPaths = new HashMap<>();
        long rows = 0;
        MessageDigest sha = sha256();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                limited(new DigestInputStream(zf.getInputStream(entry), sha), budget), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                JsonNode row = mapper.readTree(line);
                long oldId = row.path("id").asLong(-1);
                String[] labels = row.path("path").asString("").split("\\.");
                short level = (short) row.path("level").asInt();
                if (oldId < 0 || labels.length == 0) throw invalid("malformed scope_node row");
                String parentPath = null;
                if (labels.length > 1) {
                    Long parentOld = parseLong(labels[labels.length - 2]);
                    parentPath = parentOld == null ? null : newPaths.get(parentOld);
                    if (parentPath == null) throw invalid("scope_node parent missing");
                }
                UUID refId = level == 10 ? tenantId : (row.path("ref_id").isNull() ? null : UUID.fromString(row.path("ref_id").asString()));
                Long newId = jdbc.queryForObject("INSERT INTO scope_node(tenant_id, level, ref_id, path, version) VALUES (?, ?, ?, '0'::ltree, ?) RETURNING id",
                        Long.class, tenantId, level, refId, row.path("version").asLong(0));
                String path = parentPath == null ? String.valueOf(newId) : parentPath + "." + newId;
                jdbc.update("UPDATE scope_node SET path = ?::ltree WHERE id = ?", path, newId);
                nodeMap.put(oldId, newId);
                newPaths.put(oldId, path);
                rows++;
            }
        } catch (IOException | IllegalArgumentException e) {
            throw invalid("cannot read scope_node");
        }
        verify("scope_node", decl, rows, hex(sha.digest()));
        return rows;
    }

    private void verify(String table, TableEntry decl, long rows, String sha) {
        if (decl.rows() != rows || (decl.sha256() != null && !decl.sha256().equals(sha))) {
            throw invalid("integrity check failed for " + table);
        }
    }

    private void flush(String sql, List<String> batch) {
        if (batch.isEmpty()) return;
        jdbc.batchUpdate(sql, batch, batch.size(), (ps, json) -> ps.setString(1, json));
        batch.clear();
    }

    private static String insertSql(String table, List<String> cols) {
        String list = String.join(", ", cols.stream().map(BackupEngine::quote).toList());
        return "INSERT INTO " + quote(table) + " (" + list + ") SELECT " + list + " FROM jsonb_populate_record(NULL::" + quote(table) + ", ?::jsonb)";
    }

    private final Map<String, Set<String>> columnCache = new java.util.concurrent.ConcurrentHashMap<>();

    private Set<String> columnsOf(String table) {
        return columnCache.computeIfAbsent(table, t -> new HashSet<>(jdbc.queryForList(
                "SELECT column_name FROM information_schema.columns WHERE table_schema = current_schema() AND table_name = ?", String.class, t)));
    }

    private void applyTenantSettings(TenantSettings s, UUID tenantId, List<String> warnings) {
        if (s == null || s.defaultLocale() == null || s.supportedLocales() == null || s.supportedLocales().isEmpty()
                || !s.supportedLocales().contains(s.defaultLocale())
                || s.supportedLocales().stream().anyMatch(l -> l == null || !l.matches("^[a-z]{2}$"))) {
            warnings.add("tenant settings skipped (missing or invalid)");
            return;
        }
        Map<String, Object> settings = s.settings() == null ? Map.of() : s.settings();
        for (Object section : settings.values()) {
            if (!(section instanceof Map<?, ?> map) || map.values().stream().anyMatch(v -> !(v instanceof Number || v instanceof Boolean))) {
                warnings.add("tenant settings skipped (unexpected structure)");
                return;
            }
        }
        String json = mapper.writeValueAsString(settings);
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "UPDATE tenant SET default_locale = ?, supported_locales = ?, settings = ?::jsonb, updated_at = now() WHERE id = ?");
            ps.setString(1, s.defaultLocale());
            ps.setArray(2, con.createArrayOf("text", s.supportedLocales().toArray()));
            ps.setString(3, json);
            ps.setObject(4, tenantId);
            return ps;
        });
        tenants.evict(tenantId);
    }

    /** Assets listos cuyo objeto no está en el almacén (un paquete sin archivos restaura las filas pero no los bytes). 0 si no se puede comprobar. */
    private long countMissingObjects() {
        try {
            List<String> keys = readTx.execute(s -> jdbc.queryForList("SELECT storage_key FROM asset WHERE status = 'READY'", String.class));
            long missing = 0;
            if (keys != null) for (String key : keys) if (storage.head(key).isEmpty()) missing++;
            return missing;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** Vuelve a subir a S3 los archivos del paquete que ya no existen en el almacén (p. ej. otro bucket). */
    private long restoreFiles(ZipFile zf, List<String> warnings) throws IOException {
        List<Map<String, Object>> assets = readTx.execute(s -> jdbc.queryForList("SELECT id, storage_key, content_type FROM asset"));
        Path dir = Files.createTempDirectory(workRoot(), "restore-files-");
        long restored = 0;
        try {
            for (Map<String, Object> a : assets) {
                ZipEntry entry = zf.getEntry("files/" + a.get("id"));
                String key = (String) a.get("storage_key");
                if (entry == null || storage.head(key).isPresent()) continue;
                Path tmp = dir.resolve(String.valueOf(a.get("id")));
                try (InputStream in = limited(zf.getInputStream(entry), new long[]{props.maxArchiveBytes()})) {
                    Files.copy(in, tmp);
                    storage.upload(key, (String) a.get("content_type"), tmp);
                    restored++;
                } catch (RuntimeException | IOException e) {
                    warnings.add("file " + a.get("id") + " could not be restored to storage");
                } finally {
                    Files.deleteIfExists(tmp);
                }
            }
        } finally {
            Files.deleteIfExists(dir);
        }
        return restored;
    }

    /** Directorio base del espacio de trabajo efímero ({@code app.backup.temp-dir} o el temporal del sistema). */
    Path workRoot() throws IOException {
        return props.tempDir() == null || props.tempDir().isBlank() ? Path.of(System.getProperty("java.io.tmpdir"))
                : Files.createDirectories(Path.of(props.tempDir()));
    }

    // ================================================================== utilidades

    /**
     * Function: schemaVersion
     *
     * Versión del esquema (última migración Flyway aplicada).
     */
    String schemaVersion() {
        return jdbc.queryForObject("SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1", String.class);
    }

    static int compareVersions(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long p = i < x.length ? parse(x[i]) : 0, q = i < y.length ? parse(y[i]) : 0;
            if (p != q) return Long.compare(p, q);
        }
        return 0;
    }

    private static long parse(String s) {
        try { return Long.parseLong(s); } catch (NumberFormatException e) { return 0; }
    }

    private static Long parseLong(String s) {
        try { return Long.parseLong(s); } catch (NumberFormatException e) { return null; }
    }

    private static InputStream limited(InputStream in, long[] budget) {
        return new FilterInputStream(in) {
            @Override public int read() throws IOException {
                int b = super.read();
                if (b >= 0 && --budget[0] < 0) throw new IOException("archive too large");
                return b;
            }
            @Override public int read(byte[] buf, int off, int len) throws IOException {
                int n = super.read(buf, off, len);
                if (n > 0 && (budget[0] -= n) < 0) throw new IOException("archive too large");
                return n;
            }
        };
    }

    private static String quote(String identifier) { return "\"" + identifier.replace("\"", "\"\"") + "\""; }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String hex(byte[] bytes) { return HexFormat.of().formatHex(bytes); }

    static String sha256Of(Path file) throws IOException {
        MessageDigest sha = sha256();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) sha.update(buf, 0, n);
        }
        return hex(sha.digest());
    }

    private static DomainException invalid(String reason) { return new DomainException(ErrorCode.BACKUP_INVALID, reason); }
}
