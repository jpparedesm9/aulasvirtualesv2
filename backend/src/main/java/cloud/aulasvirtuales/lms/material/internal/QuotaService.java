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
import java.util.Set;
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
 * File and video quotas (spec §7). Effective limit = {@code tenant_quota} > platform setting > built-in value.
 *
 * About:
 *
 *    - File usage: READY bytes of COURSE_MATERIAL, EVENT_COVER (event covers), QUIZ_IMAGE (question images) and
 *      SCORM_PACKAGE (the {@code .zip} of a SCORM package), plus the {@link ExtraFileUsage} (the unpacked contents of SCORM packages).
 *    - Video usage: S3 + Bunny ({@link Videos#videoBytesInUse()}): actual size of the READY ones plus the declared size of the pending
 *      ones, checked before calling Bunny and again under {@link #lockInstitution()} before registering.
 *    - Files: checked when the ticket is requested (usage + declared size of the PENDING ones from the last 24 h + requested size; it is
 *      an early check, not an atomic reservation) and again on completion (actual usage, with the file already READY). The hard
 *      guarantee is in that second check, which whoever completes must do after {@link #lockInstitution()}: this way two accepted uploads
 *      with the same usage cannot together exceed the limit.
 *    - Lock order (avoids deadlocks): always the course first ({@code MaterialService#lockCourse}) and then the institution
 *      ({@link #lockInstitution()}), or the institution alone; never the other way round.
 */
@Service
@Transactional(readOnly = true)
public class QuotaService implements VideoLimits {

    public static final long BUILTIN_FILE_BYTES_LIMIT = 5_368_709_120L;   // 5 GiB per institution
    public static final long BUILTIN_MAX_FILE_BYTES = 209_715_200L;       // 200 MiB per file
    public static final long BUILTIN_VIDEO_BYTES_LIMIT = 21_474_836_480L; // 20 GiB of video per institution (S3 + Bunny, ADR-0028)
    public static final long BUILTIN_MAX_VIDEO_BYTES = 1_073_741_824L;    // 1 GiB per video
    static final long VIDEO_SERVICE_MAX_VIDEO_BYTES = 5_000_000_000L;      // video service cutoff (5 decimal GB, spec §3.2)
    static final String DEFAULT_MEETINGS_PROVIDER = "REALTIMEKIT";        // meeting provider when neither the institution nor the platform chose one
    static final long BUILTIN_BUNNY_CUT_MAX_BYTES = 5_368_709_120L;       // base of Bunny's anti-cost cutoff with no value of its own (the one from before V13)

    /**
     * A PENDING ticket counts in the early check for this long. After that it is considered abandoned and stops counting
     * (so a legitimate user is not blocked for life). It is app.material.orphan-asset-age, the same period after which the cleanup deletes it.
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
     * Effective quota and usage of the current institution. {@code maxFileBytes} is the effective one: the institution's (or the
     * platform's) capped by the technical limit of the PUT.
     *
     * Without a superadmin override, the video limit is the plan's when quotas are enforced (ADR-0101); otherwise, the platform's. The
     * per-video maximum is further capped according to the destination: on S3 a video is a single PUT (technical limit), Bunny (TUS)
     * accepts what is configured and the video service cuts off at 5 GB.
     */
    public QuotaView current() {
        Defaults d = defaults();
        Optional<TenantQuota> o = override();
        long limit = o.map(TenantQuota::getFileBytesLimit).orElse(d.fileBytesLimit());
        long max = Math.min(o.map(TenantQuota::getMaxFileBytes).orElse(d.maxFileBytes()), assets.maxUploadBytes(AssetPurpose.COURSE_MATERIAL));
        // Without a superadmin override, the video limit is the plan's when quotas are enforced (ADR-0101); otherwise, the platform's.
        Entitlement ent = entitlements.current();
        long videoLimit = o.map(TenantQuota::getVideoBytesLimit)
                .orElseGet(() -> ent.quotasEnforced() && !ent.exempt() && ent.videoBytesLimit() != null ? ent.videoBytesLimit() : d.videoBytesLimit());
        long videoMax = o.map(TenantQuota::getMaxVideoBytes).orElse(d.maxVideoBytes());
        MediaProvider destination = destinationOf(o);
        // On S3 a video is a single PUT: never more than its technical limit. Bunny (TUS) accepts what is configured; the video service cuts off at 5 GB.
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
     * Base of Bunny's anti-cost cutoff (media uses it to detect uploads far larger than declared): the institution's maximum, or the
     * platform's if one was saved. With neither it does NOT drop to the new S3 built-in value (1 GiB) but keeps the previous one (5 GiB):
     * Bunny still accepts large videos and a video created under the old maximum that is still being encoded at deploy time must not be
     * deleted (ADR-0028).
     */
    @Override
    public long maxVideoBytes() {
        return override().map(TenantQuota::getMaxVideoBytes)
                .orElseGet(() -> positive(settings.snapshot().values().get(SettingKeys.MATERIAL_DEFAULT_MAX_VIDEO_BYTES), BUILTIN_BUNNY_CUT_MAX_BYTES));
    }

    /** Provider assigned to the current institution by the superadmin; empty = the platform default (spec §3.2). */
    public Optional<MediaProvider> videoProviderOverride() {
        return override().map(TenantQuota::getVideoProvider);
    }

    public boolean bunnyConfigured() { return videos.bunnyConfigured(); }

    public boolean videoServiceConfigured() { return videos.videoServiceConfigured(); }

    /**
     * Function: videoDestination
     *
     * Destination of new videos according to the table in spec §3.2: the provider assigned by the superadmin if it is configured;
     * otherwise the video service when it is configured, and S3 in every other case.
     */
    public MediaProvider videoDestination() {
        return destinationOf(override());
    }

    /** With the quota row already loaded (avoids rereading it in `current()`); each provider is queried only if needed. */
    private MediaProvider destinationOf(Optional<TenantQuota> quota) {
        MediaProvider assigned = quota.map(TenantQuota::getVideoProvider).orElse(null);
        if (assigned == null) return videos.videoServiceConfigured() ? MediaProvider.VIDEO_SERVICE : MediaProvider.S3;
        return switch (assigned) {
            case VIDEO_SERVICE -> videos.videoServiceConfigured() ? MediaProvider.VIDEO_SERVICE : MediaProvider.S3;
            case BUNNY -> videos.bunnyConfigured() ? MediaProvider.BUNNY : MediaProvider.S3;
            default -> MediaProvider.S3;
        };
    }

    /** Effective per-video maximum of the institution (tenant > setting > built-in) capped at the video service cutoff. */
    public long videoServiceMaxVideoBytes() {
        Defaults d = defaults();
        return Math.min(override().map(TenantQuota::getMaxVideoBytes).orElse(d.maxVideoBytes()), VIDEO_SERVICE_MAX_VIDEO_BYTES);
    }

    /** Technical limit of a video uploaded to S3 (a single PUT): the most the S3 destination accepts, whatever the configured maximum. */
    public long s3MaxVideoBytes() { return assets.maxUploadBytes(AssetPurpose.COURSE_VIDEO); }

    /** Platform API only. It does not touch the four limits. Null = platform default; YOUTUBE is not an institution destination. */
    @Transactional
    public TenantQuota setVideoProvider(MediaProvider provider) {
        if (provider == MediaProvider.YOUTUBE) throw new DomainException(ErrorCode.VALIDATION);
        UUID tenantId = TenantContext.require();
        TenantQuota q = quotas.findById(tenantId).orElseGet(() -> new TenantQuota(tenantId));
        q.setVideoProvider(provider);
        return quotas.save(q);
    }

    /** Are meetings enabled for the current institution? No quota row = no. */
    /**
     * Function: meetingsEnabled
     *
     * Tells whether meetings are enabled for the current institution: the superadmin's manual switch, or, when plan quotas are
     * enforced (ADR-0101), the plan itself (minutes > 0 or unlimited; an exempt institution always). Without enforced quotas only the
     * switch decides, as before v2. With no quota row, the switch is off.
     */
    public boolean meetingsEnabled() {
        if (override().map(TenantQuota::isMeetingsEnabled).orElse(false)) return true;
        Entitlement ent = entitlements.current();
        if (!ent.quotasEnforced()) return false;
        Integer minutes = ent.quotas().meetingMinutes().limit();
        return ent.exempt() || minutes == null || minutes > 0;
    }

    /** Platform API only. Creates the quota row with the defaults if the institution did not have one. */
    @Transactional
    public TenantQuota setMeetingsEnabled(boolean enabled) {
        UUID tenantId = TenantContext.require();
        TenantQuota q = quotas.findById(tenantId).orElseGet(() -> new TenantQuota(tenantId));
        q.setMeetingsEnabled(enabled);
        return quotas.save(q);
    }

    /** Meeting providers an institution or the platform can choose; also the values of the {@code tenant_quota.meetings_provider} CHECK. */
    public static final Set<String> MEETING_PROVIDERS = Set.of(DEFAULT_MEETINGS_PROVIDER, "NEXORA");

    /**
     * Function: meetingsProvider
     *
     * Provider of the current institution's new meetings: its own assignment, else the platform setting {@code meetings.provider}, else
     * {@code REALTIMEKIT}. A stored value that is not a known provider is ignored (the registry validates the setting on write).
     *
     * Returns:
     *
     *    {@code REALTIMEKIT} or {@code NEXORA}.
     */
    public String meetingsProvider() {
        String own = override().map(TenantQuota::getMeetingsProvider).orElse(null);
        if (own != null && MEETING_PROVIDERS.contains(own)) return own;
        return platformMeetingsProvider();
    }

    /** The platform's meeting provider ({@code meetings.provider}); {@code REALTIMEKIT} when unset or not a known provider. */
    public String platformMeetingsProvider() {
        String v = settings.snapshot().values().get(SettingKeys.MEETINGS_PROVIDER);
        return v != null && MEETING_PROVIDERS.contains(v) ? v : DEFAULT_MEETINGS_PROVIDER;
    }

    /**
     * Function: setMeetingsProvider
     *
     * Platform API only. Assigns (or clears with null) the current institution's meeting provider, creating the quota row if needed. It
     * does not check that Nexora is connected: the controller does (this module cannot see the calendar's configuration).
     *
     * Parameters:
     *
     *    provider - {@code REALTIMEKIT}, {@code NEXORA} or null for the platform's.
     *
     * Throws:
     *
     *    DomainException with {@code VALIDATION} (422) for any other value.
     */
    @Transactional
    public TenantQuota setMeetingsProvider(String provider) {
        if (provider != null && !MEETING_PROVIDERS.contains(provider)) throw new DomainException(ErrorCode.VALIDATION);
        UUID tenantId = TenantContext.require();
        TenantQuota q = quotas.findById(tenantId).orElseGet(() -> new TenantQuota(tenantId));
        q.setMeetingsProvider(provider);
        return quotas.save(q);
    }

    /**
     * Function: saveOverride
     *
     * Sets (or clears with nulls) the four quotas of the current institution. Used only by the platform API.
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
     * Advisory lock on the institution until the end of the transaction (requires one to be active): serialises the quota checks that
     * change usage.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockInstitution() {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", (ResultSetExtractor<Void>) rs -> null,
                "material-quota:" + TenantContext.require());
    }

    /**
     * Function: checkFileUpload
     *
     * Early check of the file quota: the size cannot exceed the per-file maximum and must fit in the limit counting what is already
     * uploaded and the recent PENDING tickets (within {@code app.material.orphan-asset-age}).
     *
     * Throws:
     *
     *    DomainException with {@code UPLOAD_TOO_LARGE} (with the {@code maxBytes} property) or {@code QUOTA_EXCEEDED}.
     */
    public void checkFileUpload(long sizeBytes) {
        QuotaView q = current();
        if (sizeBytes > q.maxFileBytes()) {
            throw new DomainException(ErrorCode.UPLOAD_TOO_LARGE, formatted(q.maxFileBytes())).withProperty("maxBytes", q.maxFileBytes());
        }
        // The comparable usage includes what was already requested and not yet completed (recent PENDING): requesting tickets in a loop hits the quota.
        Instant since = Instant.now().minus(pendingTtl);
        long pending = fileBytes(p -> assets.pendingBytes(p, since));
        long used = q.fileBytesUsed() > Long.MAX_VALUE - pending ? Long.MAX_VALUE : q.fileBytesUsed() + pending;
        // Without adding (usage + size could overflow long): usage ≥ 0 and limit ≥ 0, so the subtraction does not overflow.
        if (sizeBytes > q.fileBytesLimit() - used) throw exceeded(q, used);
    }

    /**
     * Before creating the video in Bunny, and again after {@link #lockInstitution()} (with the course already locked) before registering it.
     * Usage already includes what the pending videos declared, so the reservation is the registration itself.
     */
    public void checkVideoUpload(long sizeBytes) {
        QuotaView q = current();
        if (sizeBytes > q.maxVideoBytes()) {
            throw new DomainException(ErrorCode.UPLOAD_TOO_LARGE, formatted(q.maxVideoBytes())).withMessageKey("error.upload.video-too-large")
                    .withProperty("maxBytes", q.maxVideoBytes()).withProperty("quota", "video");
        }
        // Without adding (usage + size could overflow long): usage ≥ 0 and limit ≥ 0, so the subtraction does not overflow.
        if (sizeBytes > q.videoBytesLimit() - q.videoBytesUsed()) throw exceededVideo(q);
    }

    /**
     * On completing a video upload to S3, already READY with its actual size and after {@link #lockInstitution()}: if usage exceeds the
     * limit (e.g. the quota was lowered while it uploaded), QUOTA_EXCEEDED. {@code noRollbackFor}: whoever completes deletes the item and commits.
     */
    @Transactional(readOnly = true, noRollbackFor = DomainException.class)
    public void checkVideoAfterUpload() {
        QuotaView q = current();
        if (q.videoBytesUsed() > q.videoBytesLimit()) throw exceededVideo(q);
    }

    /**
     * After completing the upload (the file already counts as READY): {@code justCompleted} is its actual size, which is subtracted from
     * usage to report what was available before it. The «available» figure reflects READY usage at that instant, including competitors not yet
     * attached: it is advisable for the client to suggest retrying. {@code noRollbackFor}: whoever completes catches the rejection inside its
     * transaction and must be able to commit the file's deletion without this method leaving it marked rollback-only.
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

    /** Messages carry the figure already formatted (thousands separator according to the request's language). */
    private static String formatted(long bytes) {
        return NumberFormat.getIntegerInstance(LocaleContextHolder.getLocale()).format(bytes);
    }

    /**
     * Purposes that count toward the institution's file quota (a single quota for all of them). The usage of each {@link ExtraFileUsage}
     * (the unpacked contents of SCORM packages, whose {@code .zip} counts here as SCORM_PACKAGE) is added to the READY usage of these.
     */
    private static final List<AssetPurpose> FILE_QUOTA_PURPOSES = List.of(AssetPurpose.COURSE_MATERIAL, AssetPurpose.EVENT_COVER, AssetPurpose.QUIZ_IMAGE,
            AssetPurpose.SCORM_PACKAGE);

    /** Bytes of the file-quota purposes, summed with saturation. */
    private static long fileBytes(ToLongFunction<AssetPurpose> bytesOf) {
        long total = 0;
        for (AssetPurpose p : FILE_QUOTA_PURPOSES) total = sum(total, bytesOf.applyAsLong(p));
        return total;
    }

    /** Sum of bytes that saturates at {@code Long.MAX_VALUE} instead of overflowing. */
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
