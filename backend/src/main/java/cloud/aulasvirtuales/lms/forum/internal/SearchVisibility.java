package cloud.aulasvirtuales.lms.forum.internal;

/**
 * Predicado de visibilidad ÚNICO de las búsquedas del foro: la de palabras ({@link SearchStore}) y la de significado
 * ({@link EmbeddingStore#similar}) lo comparten como fragmento SQL, sin copiarlo, para que nunca difieran en lo que alguien puede
 * encontrar. Los fragmentos usan {@code :space} y, con restricción de «responde primero», {@code :rfViewer}
 * ({@link RespondFirstFilter.Scope#bind}).
 */
final class SearchVisibility {

    private SearchVisibility() { }

    /**
     * El mensaje {@code post} (del tema {@code topic}) se puede devolver como acierto: es del espacio {@code :space}, no está oculto
     * ni eliminado (para nadie: la búsqueda no es herramienta de moderación) y {@code scope} lo deja ver.
     */
    static String post(RespondFirstFilter.Scope scope, String post, String topic) {
        return "%2$s.space_id = :space AND %1$s.hidden_at IS NULL AND %1$s.deleted_at IS NULL%3$s"
                .formatted(post, topic, scope.andPostVisible(post));
    }

    /**
     * Acierto de «título oculto» (solo la búsqueda por palabras): el tema {@code topic} es del espacio {@code :space}, su raíz
     * {@code root} está oculta o eliminada y quien busca modera ({@code :moderator}) o es su autor ({@code :user}) (regla R8), y
     * {@code scope} deja ver esa raíz.
     */
    static String hiddenRootTitle(RespondFirstFilter.Scope scope, String root, String topic) {
        return "%2$s.space_id = :space AND (%1$s.hidden_at IS NOT NULL OR %1$s.deleted_at IS NOT NULL) AND (:moderator OR %1$s.author_id = :user)%3$s"
                .formatted(root, topic, scope.andPostVisible(root));
    }
}
