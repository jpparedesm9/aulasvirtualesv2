package cloud.aulasvirtuales.lms.shared.backup;

import java.util.List;
import org.springframework.core.Ordered;

/**
 * Interface: BackupContributor
 *
 * Each module declares the tables that are part of the institution's native backup. It is the equivalent of the {@code backup/moodle2}
 * folder of each Moodle plugin: a new module with its own data must register its tables here (the backup coverage test fails if a table
 * with {@code tenant_id} is neither registered nor excluded).
 *
 * {@link #getOrder()} sets the insertion order (parents first); the deletion that precedes a restore uses the reverse order.
 */
public interface BackupContributor extends Ordered {
    List<BackupTable> tables();

    /**
     * Function: afterRestore
     *
     * Fix-up that needs every table already restored. It runs inside the restore transaction, in contributor order.
     *
     * Returns:
     *
     *    Warnings to include in the restore report.
     */
    default List<String> afterRestore() { return List.of(); }
}
