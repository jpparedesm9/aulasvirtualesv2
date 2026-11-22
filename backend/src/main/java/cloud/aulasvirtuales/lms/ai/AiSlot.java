package cloud.aulasvirtuales.lms.ai;

/**
 * Enum: AiSlot
 *
 * Slot configured by the superadmin: Teachers (smart model), Students (lightweight model), Embeddings (RAG index).
 */
public enum AiSlot {
    TEACHER, STUDENT, EMBEDDING;

    public boolean isChat() { return this != EMBEDDING; }
}
