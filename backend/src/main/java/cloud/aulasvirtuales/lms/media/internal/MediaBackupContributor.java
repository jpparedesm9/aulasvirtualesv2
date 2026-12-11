package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.internal.domain.MediaVideo;
import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/**
 * Class: MediaBackupContributor
 *
 * References to videos. The bytes of the video service are not backed up (ADR-0025): only the record. Its {@code external_id} ends up in
 * URLs and signatures against the platform's project, so a restore only accepts a {@code vid_…} one. The video travels with its
 * knowledge, its chunks and their vectors (the engine forces {@code tenant_id}).
 *
 * A package made by an earlier version may carry videos of a provider that no longer exists. Rejecting them would make the whole package
 * unrestorable, so each one is inserted as an unplayable placeholder (its items still need a video row to reference) that
 * {@code material} removes, items included, before the restore commits.
 */
@Component
class MediaBackupContributor implements BackupContributor {
    private static final Pattern VIDEO_SERVICE_ID = Pattern.compile("vid_[0-9A-HJKMNP-TV-Z]{26}");
    private static final String PLACEHOLDER_ID = "retired0000";     // any value with the shape of a YouTube id: it has no unique index
    private static final java.util.Set<String> PROVIDERS = Stream.of(MediaProvider.values()).map(Enum::name).collect(Collectors.toSet());

    @Override public int getOrder() { return 40; }

    @Override
    public List<BackupTable> tables() {
        return List.of(
                BackupTable.of("media_video", "t.created_at, t.id").withRowValidator(row -> {
                    if (!MediaProvider.VIDEO_SERVICE.name().equals(row.apply("provider"))) return true;
                    String externalId = row.apply("external_id");
                    return externalId != null && VIDEO_SERVICE_ID.matcher(externalId).matches();
                }).withRowRewriter(MediaBackupContributor::retireUnknownProvider),
                BackupTable.of("media_video_knowledge", "t.video_id"),
                BackupTable.of("media_video_chunk", "t.video_id, t.start_sec, t.id"),
                BackupTable.of("media_video_chunk_embedding", "t.video_id, t.chunk_id"));
    }

    /** Columns to overwrite in a video row whose provider this version does not know; empty for the rest. */
    private static Map<String, String> retireUnknownProvider(Function<String, String> row) {
        String provider = row.apply("provider");
        if (provider == null || PROVIDERS.contains(provider)) return Map.of();
        Map<String, String> placeholder = new HashMap<>();
        placeholder.put("provider", MediaProvider.YOUTUBE.name());
        placeholder.put("external_id", PLACEHOLDER_ID);
        placeholder.put("status", VideoStatus.FAILED.name());
        placeholder.put("error", MediaVideo.RETIRED_PROVIDER);
        placeholder.put("thumbnail_url", null);
        placeholder.put("asset_id", null);
        return placeholder;
    }
}
