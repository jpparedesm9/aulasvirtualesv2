package cloud.aulasvirtuales.lms.material;

/**
 * Enum: ItemBlock
 *
 * Apartado fijo de una unidad (sección) en el que se muestra el ítem (CHECK course_item_block_ck). Lo elige quien crea o mueve el ítem;
 * si no lo indica, {@link #defaultFor(ItemKind)}.
 */
public enum ItemBlock {
    RESOURCES, ACTIVITIES, ASSESSMENT, PROJECT, LIVE;

    /**
     * Function: defaultFor
     *
     * Apartado por defecto de un tipo de ítem: el cuestionario va a ASSESSMENT; el paquete SCORM, aunque es una actividad, a RESOURCES
     * («Recursos de aprendizaje»); las demás actividades (FORUM, ASSIGNMENT), a ACTIVITIES; el resto, a RESOURCES.
     */
    public static ItemBlock defaultFor(ItemKind kind) {
        if (kind == ItemKind.QUIZ) return ASSESSMENT;
        if (kind == ItemKind.SCORM) return RESOURCES;
        return kind.isActivity() ? ACTIVITIES : RESOURCES;
    }
}
