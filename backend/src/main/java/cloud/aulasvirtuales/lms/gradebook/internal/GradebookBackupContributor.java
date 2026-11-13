package cloud.aulasvirtuales.lms.gradebook.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Estructura del libro de notas, celdas, historial, fotos de cierre y plantilla de la institución (spec frente E §11), después de
 * los cursos, las cuentas y las actividades (orden 70 y 75) a las que referencian. Las categorías van por profundidad real (raíz; hijas
 * de la raíz, sean bloque o categoría; el resto) porque la clave propia de parent_id no es diferible (SET CONSTRAINTS ALL DEFERRED no la alcanza): cada padre debe existir antes que sus hijas, y antes que los ítems, las celdas y las fotos. Un paquete anterior a
 * V55 no las trae: se restauran vacías, con el aviso de tabla ausente.
 */
@Component
class GradebookBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 80; }

    @Override
    public List<BackupTable> tables() {
        return List.of(
                BackupTable.of("gradebook_category",
                        "CASE WHEN t.kind = 'ROOT' THEN 0 WHEN EXISTS (SELECT 1 FROM gradebook_category p WHERE p.id = t.parent_id "
                                + "AND p.kind = 'ROOT') THEN 1 ELSE 2 END, t.course_id, t.position, t.id"),
                BackupTable.of("gradebook_item", "t.course_id, t.category_id, t.position, t.id"),
                BackupTable.of("gradebook_cell", "t.course_id, t.user_id, t.id"),
                BackupTable.of("gradebook_cell_history", "t.at, t.id"),
                BackupTable.of("gradebook_snapshot", "t.taken_at, t.id"),
                BackupTable.of("gradebook_template", "t.tenant_id"));
    }
}
