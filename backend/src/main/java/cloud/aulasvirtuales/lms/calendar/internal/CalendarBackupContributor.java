package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/** Las series y luego los eventos entran en el respaldo tras los cursos (course_id es FK; event.series_id apunta a event_series). */
@Component
class CalendarBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 80; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("event_series", "t.created_at, t.id"), BackupTable.of("event", "t.starts_at, t.id"));
    }
}
