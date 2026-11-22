package cloud.aulasvirtuales.lms.ai;

/**
 * Enum: AiSlot
 *
 * Sección configurada por el superadmin: Profesores (modelo inteligente), Estudiantes (modelo liviano), Embeddings (índice RAG).
 */
public enum AiSlot {
    TEACHER, STUDENT, EMBEDDING;

    public boolean isChat() { return this != EMBEDDING; }
}
