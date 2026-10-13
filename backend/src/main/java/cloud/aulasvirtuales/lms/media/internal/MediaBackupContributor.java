package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Referencias a vídeos. Los bytes de Bunny no se respaldan (ADR-0025): solo el registro. El {@code external_id} de un vídeo
 * de Bunny acaba en URLs y firmas contra la biblioteca de la plataforma: al restaurar solo se admite un GUID canónico.
 */
@Component
class MediaBackupContributor implements BackupContributor {
    private static final Pattern BUNNY_GUID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    @Override public int getOrder() { return 40; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("media_video", "t.created_at, t.id").withRowValidator(row -> {
            if (!"BUNNY".equals(row.apply("provider"))) return true;
            String externalId = row.apply("external_id");
            return externalId != null && BUNNY_GUID.matcher(externalId).matches();
        }));
    }
}
