package cloud.aulasvirtuales.lms.material;

/**
 * Enum: ItemKind
 *
 * Tipo de ítem de sección. PAGE se crea a partir de la fase 3; VIDEO es YouTube en la fase 1 y también Bunny en la fase 2. FORUM,
 * ASSIGNMENT, QUIZ y SCORM son actividades de sus módulos.
 */
public enum ItemKind {
    PAGE, FILE, LINK, VIDEO, FORUM, ASSIGNMENT, QUIZ, SCORM;

    /**
     * Function: isActivity
     *
     * Actividad: sin página, archivo, enlace ni vídeo; su contenido vive en otro módulo.
     */
    public boolean isActivity() { return this == FORUM || this == ASSIGNMENT || this == QUIZ || this == SCORM; }

    /**
     * Function: isGradable
     *
     * Actividad con nota en el calificador (su módulo implementa {@code grading.ActivityGradeSource}).
     */
    public boolean isGradable() { return this == ASSIGNMENT || this == QUIZ || this == SCORM; }
}
