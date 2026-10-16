package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Las series, luego los eventos y después sus respuestas de asistencia entran en el respaldo tras los cursos y las cuentas (course_id,
 * event.series_id, event_attendance.event_id y event_attendance.user_id son FK).
 */
@Component
class CalendarBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 80; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("event_series", "t.created_at, t.id"), BackupTable.of("event", "t.starts_at, t.id"),
                BackupTable.of("event_attendance", "t.event_id, t.user_id"));
    }
}
