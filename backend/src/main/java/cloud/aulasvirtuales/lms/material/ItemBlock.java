package cloud.aulasvirtuales.lms.material;

/**
 * Apartado fijo de una unidad (sección) en el que se muestra el ítem (CHECK course_item_block_ck). Lo elige quien crea o mueve el
 * ítem; si no lo indica, {@link #defaultFor(ItemKind)}.
 */
public enum ItemBlock {
    RESOURCES, ACTIVITIES, ASSESSMENT, PROJECT, LIVE;

    /** Apartado por defecto: las actividades (FORUM, ASSIGNMENT) van a ACTIVITIES; el resto, a RESOURCES. */
    public static ItemBlock defaultFor(ItemKind kind) { return kind.isActivity() ? ACTIVITIES : RESOURCES; }
}
