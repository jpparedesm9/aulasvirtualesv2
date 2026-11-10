package cloud.aulasvirtuales.lms.enrollment.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
class EnrollmentBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 60; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("cohort", "t.created_at, t.id"), BackupTable.of("cohort_member", "t.added_at, t.id"),
                BackupTable.of("course_group", "t.created_at, t.id"),
                BackupTable.of("enrol_method", "t.created_at, t.id").withCredentialHashColumns("key_hash"),
                BackupTable.of("enrollment", "t.created_at, t.id"),
                BackupTable.of("course_group_member", "t.added_at, t.id"));
    }
}
