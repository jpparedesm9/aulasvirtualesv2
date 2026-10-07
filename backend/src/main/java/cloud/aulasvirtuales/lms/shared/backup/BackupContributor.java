package cloud.aulasvirtuales.lms.shared.backup;

import java.util.List;
import org.springframework.core.Ordered;

/**
 * Cada módulo declara las tablas que forman parte del respaldo nativo de la institución. Es el equivalente al
 * {@code backup/moodle2} de cada plugin de Moodle: un módulo nuevo con datos propios debe registrar aquí sus tablas
 * (el test de cobertura de respaldos falla si una tabla con {@code tenant_id} no está registrada ni excluida).
 *
 * <p>{@link #getOrder()} fija el orden de inserción (padres primero); el borrado previo a restaurar usa el orden inverso.
 */
public interface BackupContributor extends Ordered {
    List<BackupTable> tables();
}
