package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.forum.internal.ForumViews.AuthorView;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Búsqueda de texto completo en el foro de un curso (spec §6, {@code GET /search}). Solo dentro del espacio del curso de la URL
 * (autorización primero: quien no ve el foro recibe 404) y nunca sobre mensajes ocultos o eliminados, ni siquiera para
 * moderadores. El título de un tema cuya raíz no puede ver quien busca (regla R8) ni se busca ni se entrega.
 */
@Service
public class ForumSearchService {

    static final int MIN_QUERY = 2;
    static final int MAX_QUERY = 100;

    /**
     * Un resultado. {@code postId} nulo: el acierto es el título de un tema con la raíz oculta o eliminada (solo lo reciben
     * quien modera y el autor de la raíz). {@code topicTitle} nulo: quien busca no puede ver la raíz del tema. {@code snippet}
     * es texto plano (nunca HTML) acotado a {@value ForumViews#EXCERPT_LENGTH} caracteres más la elipsis.
     */
    public record SearchHit(UUID topicId, UUID postId, String topicTitle, String snippet, AuthorView author, Instant createdAt,
                            String category) { }

    public record SearchPage(List<SearchHit> items, String nextCursor) { }

    private final ForumAccess access;
    private final SearchStore store;
    private final ForumViews views;
    private final ForumProperties props;
    private final RespondFirstFilter readFilter;

    ForumSearchService(ForumAccess access, SearchStore store, ForumViews views, ForumProperties props, RespondFirstFilter readFilter) {
        this.access = access;
        this.store = store;
        this.views = views;
        this.props = props;
        this.readFilter = readFilter;
    }

    /**
     * @param q      2..100 caracteres tras recortar, sin caracteres de control (si no ⇒ 422); los operadores de
     *               {@code websearch_to_tsquery} son válidos y cualquier otro símbolo se ignora
     * @param cursor {@code nextCursor} de la página anterior, o nulo; manipulado ⇒ 422
     * @param limit  nulo = tamaño por defecto; se acota a {@code [1, max-page-size]}
     */
    @Transactional(readOnly = true)
    public SearchPage search(UUID courseId, String q, String cursor, Integer limit) {
        return search(SpaceRef.wall(courseId), q, cursor, limit);
    }

    @Transactional(readOnly = true)
    public SearchPage search(SpaceRef space, String q, String cursor, Integer limit) {
        ForumAccess.Ctx ctx = access.requireView(space);
        String query = requireQuery(q);
        ForumCursor.Search after = cursor == null ? null : ForumCursor.Search.decode(cursor);
        int size = limit == null ? props.defaultPageSize() : Math.clamp(limit, 1, props.maxPageSize());

        List<SearchStore.Hit> rows = store.page(ctx.space().id(), query, readFilter.visibleTo(ctx), ctx.canModerate(), after, size + 1);
        List<SearchStore.Hit> page = rows.subList(0, Math.min(size, rows.size()));
        String next = rows.size() > size ? new ForumCursor.Search(page.getLast().rank(), page.getLast().id()).encode() : null;

        Map<UUID, AuthorView> authors = views.authors(page.stream().map(SearchStore.Hit::authorId).toList());
        List<SearchHit> items = page.stream().map(h -> new SearchHit(h.topicId(), h.postId(),
                ForumViews.canSeeContent(ctx, h.rootAuthorId(), h.rootHidden(), h.rootDeleted()) ? h.title() : null,
                ForumViews.excerpt(h.snippet()), authors.get(h.authorId()), h.createdAt(), h.category())).toList();
        return new SearchPage(items, next);
    }

    /** {@code q} recortado, 2..100 caracteres y sin caracteres de control; si no, 422. También la usa {@link SemanticSearchService}. */
    static String requireQuery(String raw) {
        String q = raw == null ? "" : raw.strip();
        if (q.length() < MIN_QUERY || q.length() > MAX_QUERY) throw new DomainException(ErrorCode.VALIDATION);
        for (int i = 0; i < q.length(); i++) {
            if (Character.isISOControl(q.charAt(i))) throw new DomainException(ErrorCode.VALIDATION);
        }
        return q;
    }
}
