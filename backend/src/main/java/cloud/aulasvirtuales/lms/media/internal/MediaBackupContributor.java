package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Referencias a vídeos. Los bytes de Bunny y del servicio de vídeo no se respaldan (ADR-0025): solo el registro. El {@code external_id}
 * acaba en URLs y firmas contra la biblioteca/proyecto de la plataforma: al restaurar solo se admite un GUID canónico (Bunny) o un
 * {@code vid_…} (VIDEO_SERVICE). Con el vídeo van su conocimiento, sus fragmentos y sus vectores (el {@code tenant_id} lo fuerza el motor).
 */
@Component
class MediaBackupContributor implements BackupContributor {
    private static final Pattern VIDEO_SERVICE_ID = Pattern.compile("vid_[0-9A-HJKMNP-TV-Z]{26}");
    private static final Pattern BUNNY_GUID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    @Override public int getOrder() { return 40; }

    @Override
    public List<BackupTable> tables() {
        return List.of(
                BackupTable.of("media_video", "t.created_at, t.id").withRowValidator(row -> {
                    String provider = row.apply("provider");
                    Pattern pattern = "BUNNY".equals(provider) ? BUNNY_GUID : "VIDEO_SERVICE".equals(provider) ? VIDEO_SERVICE_ID : null;
                    if (pattern == null) return true;
                    String externalId = row.apply("external_id");
                    return externalId != null && pattern.matcher(externalId).matches();
                }),
                BackupTable.of("media_video_knowledge", "t.video_id"),
                BackupTable.of("media_video_chunk", "t.video_id, t.start_sec, t.id"),
                BackupTable.of("media_video_chunk_embedding", "t.video_id, t.chunk_id"));
    }
}
