package cloud.aulasvirtuales.lms.material;

/** Tipo de ítem de sección. PAGE se crea a partir de la fase 3; VIDEO es YouTube en la fase 1 y también Bunny en la fase 2. FORUM y ASSIGNMENT son actividades de sus módulos. */
public enum ItemKind {
    PAGE, FILE, LINK, VIDEO, FORUM, ASSIGNMENT;

    /** Actividad: sin página, archivo, enlace ni vídeo; su contenido vive en otro módulo. */
    public boolean isActivity() { return this == FORUM || this == ASSIGNMENT; }

    /** Actividad con nota en el calificador (su módulo implementa {@code grading.ActivityGradeSource}). */
    public boolean isGradable() { return this == ASSIGNMENT; }
}
