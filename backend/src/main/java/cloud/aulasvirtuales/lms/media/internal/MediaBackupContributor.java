package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/** Referencias a vídeos. Los bytes de Bunny no se respaldan (ADR-0025): solo el registro. */
@Component
class MediaBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 40; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("media_video", "t.created_at, t.id"));
    }
}
