package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.material.ExtraFileUsage;
import cloud.aulasvirtuales.lms.material.QuotaView;
import cloud.aulasvirtuales.lms.material.internal.domain.TenantQuota;
import cloud.aulasvirtuales.lms.material.internal.repo.TenantQuotaRepository;
import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoLimits;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.ToLongFunction;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: QuotaService
 *
 * Cuotas de archivos y de vídeo (spec §7). Límite efectivo = {@code tenant_quota} > ajuste de plataforma > valor de fábrica.
 *
 * About:
 *
 *    - Uso de archivos: bytes READY de COURSE_MATERIAL, EVENT_COVER (portadas de eventos), QUIZ_IMAGE (imágenes de las preguntas) y
 *      SCORM_PACKAGE (el {@code .zip} de un paquete SCORM), más los {@link ExtraFileUsage} (lo descomprimido de los paquetes SCORM).
 *    - Uso de vídeo: S3 + Bunny ({@link Videos#videoBytesInUse()}): tamaño real de los READY más lo declarado de los pendientes,
 *      comprobado antes de llamar a Bunny y otra vez bajo {@link #lockInstitution()} antes de registrar.
 *    - Archivos: se comprueba al pedir el ticket (uso + tamaño declarado de los PENDING de las últimas 24 h + tamaño pedido; es una
 *      comprobación temprana, no una reserva atómica) y otra vez al completar (uso real, con el archivo ya READY). La garantía dura está
 *      en esa segunda comprobación, que quien completa debe hacer tras {@link #lockInstitution()}: así dos subidas aceptadas con el mismo
 *      uso no pueden superar juntas el límite.
 *    - Orden de bloqueos (evita interbloqueos): siempre primero el curso ({@code MaterialService#lockCourse}) y después la institución
 *      ({@link #lockInstitution()}), o solo la institución; nunca al revés.
 */
@Service
@Transactional(readOnly = true)
public class QuotaService implements VideoLimits {

    public static final long BUILTIN_FILE_BYTES_LIMIT = 5_368_709_120L;   // 5 GiB por institución
    public static final long BUILTIN_MAX_FILE_BYTES = 209_715_200L;       // 200 MiB por archivo
    public static final long BUILTIN_VIDEO_BYTES_LIMIT = 21_474_836_480L; // 20 GiB de vídeo por institución (S3 + Bunny, ADR-0028)
    public static final long BUILTIN_MAX_VIDEO_BYTES = 1_073_741_824L;    // 1 GiB por vídeo
    static final long VIDEO_SERVICE_MAX_VIDEO_BYTES = 5_000_000_000L;      // corte del servicio de vídeo (5 GB decimales, spec §3.2)
    static final long BUILTIN_BUNNY_CUT_MAX_BYTES = 5_368_709_120L;       // base del corte anti-coste de Bunny sin valor propio (el de antes de V13)

    /**
     * Un ticket PENDING cuenta en la comprobación temprana durante este tiempo. Pasado, se considera abandonado y deja de contar
     * (para no bloquear de por vida al usuario legítimo). Es app.material.orphan-asset-age, el mismo plazo tras el que la limpieza lo borra.
     */
    private final Duration pendingTtl;

    public record Defaults(long fileBytesLimit, long maxFileBytes, long videoBytesLimit, long maxVideoBytes) { }

    private final TenantQuotaRepository quotas;
    private final Assets assets;
    private final Videos videos;
    private final PlatformSettings settings;
    private final JdbcTemplate jdbc;
    private final Entitlements entitlements;
    private final List<ExtraFileUsage> extraFileUsage;

    public QuotaService(TenantQuotaRepository quotas, Assets assets, Videos videos, PlatformSettings settings, JdbcTemplate jdbc,
                        @Value("${app.material.orphan-asset-age:PT24H}") Duration pendingTtl, Entitlements entitlements,
                        List<ExtraFileUsage> extraFileUsage) {
        this.pendingTtl = pendingTtl;
        this.extraFileUsage = List.copyOf(extraFileUsage);
        this.entitlements = entitlements;
        this.quotas = quotas;
        this.assets = assets;
        this.videos = videos;
        this.settings = settings;
        this.jdbc = jdbc;
    }

    public Defaults defaults() {
        Map<String, String> v = settings.snapshot().values();
        return new Defaults(positive(v.get(SettingKeys.MATERIAL_DEFAULT_FILE_BYTES_LIMIT), BUILTIN_FILE_BYTES_LIMIT),
                positive(v.get(SettingKeys.MATERIAL_DEFAULT_MAX_FILE_BYTES), BUILTIN_MAX_FILE_BYTES),
                positive(v.get(SettingKeys.MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT), BUILTIN_VIDEO_BYTES_LIMIT),
                positive(v.get(SettingKeys.MATERIAL_DEFAULT_MAX_VIDEO_BYTES), BUILTIN_MAX_VIDEO_BYTES));
    }

    public Optional<TenantQuota> override() {
        return quotas.findById(TenantContext.require());
    }

    /**
     * Function: current
     *
     * Cuota efectiva y uso de la institución actual. {@code maxFileBytes} es el efectivo: el de la institución (o el de plataforma)
     * acotado por el tope técnico del PUT.
     *
     * Sin anulación del superadmin, el límite de vídeo es el del plan cuando los cupos se imponen (ADR-0101); si no, el de plataforma. El
     * máximo por vídeo se acota además según el destino: en S3 un vídeo es un único PUT (tope técnico), Bunny (TUS) admite lo configurado
     * y el servicio de vídeo corta a 5 GB.
     */
    public QuotaView current() {
        Defaults d = defaults();
        Optional<TenantQuota> o = override();
        long limit = o.map(TenantQuota::getFileBytesLimit).orElse(d.fileBytesLimit());
        long max = Math.min(o.map(TenantQuota::getMaxFileBytes).orElse(d.maxFileBytes()), assets.maxUploadBytes(AssetPurpose.COURSE_MATERIAL));
        // Sin anulación del superadmin, el límite de vídeo es el del plan cuando los cupos se imponen (ADR-0101); si no, el de plataforma.
        Entitlement ent = entitlements.current();
        long videoLimit = o.map(TenantQuota::getVideoBytesLimit)
                .orElseGet(() -> ent.quotasEnforced() && !ent.exempt() && ent.videoBytesLimit() != null ? ent.videoBytesLimit() : d.videoBytesLimit());
        long videoMax = o.map(TenantQuota::getMaxVideoBytes).orElse(d.maxVideoBytes());
        MediaProvider destination = destinationOf(o);
        // En S3 un vídeo es un único PUT: nunca más que su tope técnico. Bunny (TUS) admite lo configurado; el servicio de vídeo corta a 5 GB.
        if (destination == MediaProvider.S3) videoMax = Math.min(videoMax, assets.maxUploadBytes(AssetPurpose.COURSE_VIDEO));
        else if (destination == MediaProvider.VIDEO_SERVICE) videoMax = Math.min(videoMax, VIDEO_SERVICE_MAX_VIDEO_BYTES);
        long fileUsed = fileBytes(assets::readyBytes);
        for (ExtraFileUsage extra : extraFileUsage) fileUsed = sum(fileUsed, Math.max(0, extra.bytesInUse()));
        return new QuotaView(fileUsed, limit, max,
                videos.videoBytesInUse(), videoLimit, videoMax, destination);
    }

    /**
     * Function: maxVideoBytes
     *
     * Base del corte anti-coste de Bunny (media lo usa para detectar subidas mucho mayores de lo declarado): máximo de la institución, o el
     * de plataforma si se guardó uno. Sin ninguno NO baja al nuevo valor de fábrica de S3 (1 GiB) sino que conserva el anterior (5 GiB):
     * Bunny sigue admitiendo vídeos grandes y un vídeo creado con el máximo antiguo que aún se codifica al desplegar no debe borrarse
     * (ADR-0028).
     */
    @Override
    public long maxVideoBytes() {
        return override().map(TenantQuota::getMaxVideoBytes)
                .orElseGet(() -> positive(settings.snapshot().values().get(SettingKeys.MATERIAL_DEFAULT_MAX_VIDEO_BYTES), BUILTIN_BUNNY_CUT_MAX_BYTES));
    }

    /** Proveedor asignado a la institución actual por el superadmin; vacío = el defecto de la plataforma (spec §3.2). */
    public Optional<MediaProvider> videoProviderOverride() {
        return override().map(TenantQuota::getVideoProvider);
    }

    public boolean bunnyConfigured() { return videos.bunnyConfigured(); }

    public boolean videoServiceConfigured() { return videos.videoServiceConfigured(); }

    /**
     * Function: videoDestination
     *
     * Destino de los vídeos nuevos según la tabla de la spec §3.2: el proveedor asignado por el superadmin si está configurado; si no, el
     * servicio de vídeo cuando está configurado, y S3 en cualquier otro caso.
     */
    public MediaProvider videoDestination() {
        return destinationOf(override());
    }

    /** Con la fila de cuota ya cargada (evita releerla en `current()`); cada proveedor se consulta solo si hace falta. */
    private MediaProvider destinationOf(Optional<TenantQuota> quota) {
        MediaProvider assigned = quota.map(TenantQuota::getVideoProvider).orElse(null);
        if (assigned == null) return videos.videoServiceConfigured() ? MediaProvider.VIDEO_SERVICE : MediaProvider.S3;
        return switch (assigned) {
            case VIDEO_SERVICE -> videos.videoServiceConfigured() ? MediaProvider.VIDEO_SERVICE : MediaProvider.S3;
            case BUNNY -> videos.bunnyConfigured() ? MediaProvider.BUNNY : MediaProvider.S3;
            default -> MediaProvider.S3;
        };
    }

    /** Máximo por vídeo efectivo de la institución (tenant > ajuste > de fábrica) acotado al corte del servicio de vídeo. */
    public long videoServiceMaxVideoBytes() {
        Defaults d = defaults();
        return Math.min(override().map(TenantQuota::getMaxVideoBytes).orElse(d.maxVideoBytes()), VIDEO_SERVICE_MAX_VIDEO_BYTES);
    }

    /** Tope técnico de un vídeo subido a S3 (un único PUT): lo máximo que admite el destino S3, sea cual sea el máximo configurado. */
    public long s3MaxVideoBytes() { return assets.maxUploadBytes(AssetPurpose.COURSE_VIDEO); }

    /** Solo la API de plataforma. No toca los cuatro límites. Nulo = defecto de la plataforma; YOUTUBE no es un destino de institución. */
    @Transactional
    public TenantQuota setVideoProvider(MediaProvider provider) {
        if (provider == MediaProvider.YOUTUBE) throw new DomainException(ErrorCode.VALIDATION);
        UUID tenantId = TenantContext.require();
        TenantQuota q = quotas.findById(tenantId).orElseGet(() -> new TenantQuota(tenantId));
        q.setVideoProvider(provider);
        return quotas.save(q);
    }

    /** ¿Reuniones activadas para la institución actual? Sin fila de cuota = no. */
    /**
     * Function: meetingsEnabled
     *
     * Indica si las reuniones están activadas para la institución actual: el interruptor manual del superadmin, o, cuando los cupos del
     * plan se imponen (ADR-0101), el propio plan (minutos > 0 o sin límite; una institución exenta siempre). Sin imponer cupos manda solo
     * el interruptor, como antes de v2. Sin fila de cuota, el interruptor vale no.
     */
    public boolean meetingsEnabled() {
        if (override().map(TenantQuota::isMeetingsEnabled).orElse(false)) return true;
        Entitlement ent = entitlements.current();
        if (!ent.quotasEnforced()) return false;
        Integer minutes = ent.quotas().meetingMinutes().limit();
        return ent.exempt() || minutes == null || minutes > 0;
    }

    /** Solo la API de plataforma. Crea la fila de cuota con los defectos si la institución no la tenía. */
    @Transactional
    public TenantQuota setMeetingsEnabled(boolean enabled) {
        UUID tenantId = TenantContext.require();
        TenantQuota q = quotas.findById(tenantId).orElseGet(() -> new TenantQuota(tenantId));
        q.setMeetingsEnabled(enabled);
        return quotas.save(q);
    }

    /**
     * Function: saveOverride
     *
     * Fija (o borra con nulos) las cuatro cuotas de la institución actual. Lo usa solo la API de plataforma.
     */
    @Transactional
    public TenantQuota saveOverride(Long fileBytesLimit, Long maxFileBytes, Long videoBytesLimit, Long maxVideoBytes) {
        UUID tenantId = TenantContext.require();
        TenantQuota q = quotas.findById(tenantId).orElseGet(() -> new TenantQuota(tenantId));
        q.setFileLimits(fileBytesLimit, maxFileBytes);
        q.setVideoLimits(videoBytesLimit, maxVideoBytes);
        return quotas.save(q);
    }

    /**
     * Function: lockInstitution
     *
     * Bloqueo asesor de la institución hasta el fin de la transacción (exige que haya una): serializa las comprobaciones de cuota que
     * cambian el uso.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockInstitution() {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", (ResultSetExtractor<Void>) rs -> null,
                "material-quota:" + TenantContext.require());
    }

    /**
     * Function: checkFileUpload
     *
     * Comprobación temprana de la cuota de archivos: el tamaño no puede superar el máximo por archivo y debe caber en el límite contando
     * lo ya subido y los tickets PENDING recientes (dentro de {@code app.material.orphan-asset-age}).
     *
     * Throws:
     *
     *    DomainException con {@code UPLOAD_TOO_LARGE} (con la propiedad {@code maxBytes}) o {@code QUOTA_EXCEEDED}.
     */
    public void checkFileUpload(long sizeBytes) {
        QuotaView q = current();
        if (sizeBytes > q.maxFileBytes()) {
            throw new DomainException(ErrorCode.UPLOAD_TOO_LARGE, formatted(q.maxFileBytes())).withProperty("maxBytes", q.maxFileBytes());
        }
        // El uso comparable incluye lo ya pedido y aún sin completar (PENDING recientes): pedir tickets en bucle topa con la cuota.
        Instant since = Instant.now().minus(pendingTtl);
        long pending = fileBytes(p -> assets.pendingBytes(p, since));
        long used = q.fileBytesUsed() > Long.MAX_VALUE - pending ? Long.MAX_VALUE : q.fileBytesUsed() + pending;
        // Sin sumar (uso + tamaño podría desbordar long): uso ≥ 0 y límite ≥ 0, así que la resta no desborda.
        if (sizeBytes > q.fileBytesLimit() - used) throw exceeded(q, used);
    }

    /**
     * Antes de crear el vídeo en Bunny, y otra vez tras {@link #lockInstitution()} (con el curso ya bloqueado) antes de registrarlo.
     * El uso ya incluye lo declarado por los vídeos pendientes, así que la reserva es el propio registro.
     */
    public void checkVideoUpload(long sizeBytes) {
        QuotaView q = current();
        if (sizeBytes > q.maxVideoBytes()) {
            throw new DomainException(ErrorCode.UPLOAD_TOO_LARGE, formatted(q.maxVideoBytes())).withMessageKey("error.upload.video-too-large")
                    .withProperty("maxBytes", q.maxVideoBytes()).withProperty("quota", "video");
        }
        // Sin sumar (uso + tamaño podría desbordar long): uso ≥ 0 y límite ≥ 0, así que la resta no desborda.
        if (sizeBytes > q.videoBytesLimit() - q.videoBytesUsed()) throw exceededVideo(q);
    }

    /**
     * Al completar una subida de vídeo a S3, ya READY con su tamaño real y tras {@link #lockInstitution()}: si el uso supera el límite
     * (p. ej. se bajó la cuota mientras subía), QUOTA_EXCEEDED. {@code noRollbackFor}: quien completa borra el ítem y confirma.
     */
    @Transactional(readOnly = true, noRollbackFor = DomainException.class)
    public void checkVideoAfterUpload() {
        QuotaView q = current();
        if (q.videoBytesUsed() > q.videoBytesLimit()) throw exceededVideo(q);
    }

    /**
     * Tras completar la subida (el archivo ya cuenta como READY): {@code justCompleted} es su tamaño real, que se descuenta del uso
     * para informar de lo que quedaba disponible antes de él. El «disponible» refleja el uso READY en ese instante, incluidos competidores aún no adjuntados:
     * conviene que el cliente sugiera reintentar. {@code noRollbackFor}: quien completa captura el rechazo dentro de su
     * transacción y debe poder confirmar el borrado del archivo sin que este método la deje marcada como solo-rollback.
     */
    @Transactional(readOnly = true, noRollbackFor = DomainException.class)
    public void checkAfterUpload(long justCompleted) {
        QuotaView q = current();
        if (q.fileBytesUsed() > q.fileBytesLimit()) throw exceeded(q, q.fileBytesUsed() - justCompleted);
    }

    private static DomainException exceeded(QuotaView q, long usedBefore) {
        long available = Math.max(0, q.fileBytesLimit() - usedBefore);
        return new DomainException(ErrorCode.QUOTA_EXCEEDED, formatted(available))
                .withProperty("availableBytes", available).withProperty("limitBytes", q.fileBytesLimit());
    }

    private static DomainException exceededVideo(QuotaView q) {
        long available = Math.max(0, q.videoBytesLimit() - q.videoBytesUsed());
        return new DomainException(ErrorCode.QUOTA_EXCEEDED, formatted(available)).withMessageKey("error.quota.video-exceeded")
                .withProperty("availableBytes", available).withProperty("limitBytes", q.videoBytesLimit()).withProperty("quota", "video");
    }

    /** Los mensajes llevan la cifra ya formateada (separador de miles según el idioma de la petición). */
    private static String formatted(long bytes) {
        return NumberFormat.getIntegerInstance(LocaleContextHolder.getLocale()).format(bytes);
    }

    /**
     * Propósitos que cuentan en la cuota de archivos de la institución (una sola cuota para todos). Al uso READY de estos se suma el de
     * cada {@link ExtraFileUsage} (lo descomprimido de los paquetes SCORM, cuyo {@code .zip} cuenta aquí como SCORM_PACKAGE).
     */
    private static final List<AssetPurpose> FILE_QUOTA_PURPOSES = List.of(AssetPurpose.COURSE_MATERIAL, AssetPurpose.EVENT_COVER, AssetPurpose.QUIZ_IMAGE,
            AssetPurpose.SCORM_PACKAGE);

    /** Bytes de los propósitos de la cuota de archivos, sumados con saturación. */
    private static long fileBytes(ToLongFunction<AssetPurpose> bytesOf) {
        long total = 0;
        for (AssetPurpose p : FILE_QUOTA_PURPOSES) total = sum(total, bytesOf.applyAsLong(p));
        return total;
    }

    /** Suma de bytes que satura en {@code Long.MAX_VALUE} en vez de desbordar. */
    private static long sum(long a, long b) { return a > Long.MAX_VALUE - b ? Long.MAX_VALUE : a + b; }

    private static long positive(String raw, long fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            long n = Long.parseLong(raw.trim());
            return n > 0 ? n : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
