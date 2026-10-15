package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.identity.UserAccount;
import com.fasterxml.jackson.annotation.JsonInclude;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Vistas de salida del foro y su construcción por lotes (autores, reacciones y adjuntos de una página en pocas consultas).
 * Regla de lo oculto (spec §6): un mensaje oculto o eliminado se entrega sin cuerpo, adjuntos ni reacciones a quien no es
 * moderador ni su autor; el extracto y las reacciones del muro siguen la misma regla con el mensaje raíz del tema.
 */
@Component
public class ForumViews {

    /** Autor visible; nulo en las vistas si la cuenta se borró. */
    public record AuthorView(UUID id, String name) { }

    /** Reacciones del mensaje raíz de un tema en el muro; {@code mine} es la del usuario o nulo. */
    public record TopicReactions(int LIKE, int HELPED, int CELEBRATE, String mine) { }

    /**
     * {@code hidden}: el mensaje raíz está oculto; entonces, a quien no modera ni es su autor, {@code title} y {@code excerpt}
     * llegan nulos (regla R8: el título forma parte del contenido oculto). {@code resolved}: tiene una respuesta aceptada visible
     * para quien pregunta (bajo {@code RESPOND_FIRST} se calcula solo con los mensajes que ve). {@code videoSecond}: segundo del
     * vídeo de un comentario de un espacio {@code VIDEO}; nulo (y ausente del JSON, así el muro y las actividades no cambian) en
     * cualquier otro espacio. {@code participants}: hasta {@value #PARTICIPANTS} de los últimos en comentar (el más reciente
     * primero, sin repetir; las cuentas borradas no aparecen). {@code thumbnail}: GET prefirmado en línea de la primera imagen
     * adjunta al mensaje raíz, nulo sin imagen o si la raíz no es visible para quien pregunta (misma regla que el extracto).
     */
    public record TopicSummary(UUID id, String category, String title, AuthorView author, boolean pinned, boolean closed, boolean unread,
                               int replyCount, Instant lastActivityAt, Instant createdAt, String excerpt, TopicReactions reactions,
                               boolean hidden, boolean resolved, @JsonInclude(JsonInclude.Include.NON_NULL) Integer videoSecond,
                               List<AuthorView> participants, String thumbnail) {

        /** El mismo resumen ya leído por quien pregunta. */
        public TopicSummary asRead() {
            return new TopicSummary(id, category, title, author, pinned, closed, false, replyCount, lastActivityAt, createdAt, excerpt,
                    reactions, hidden, resolved, videoSecond, participants, thumbnail);
        }
    }

    public record TopicPage(List<TopicSummary> items, String nextCursor) { }

    /** {@code url}: GET prefirmado (10 min), en línea solo para imágenes. */
    public record AttachmentView(UUID assetId, String filename, String contentType, long sizeBytes, String url) { }

    /** {@code counts}: tipo → número (vacío si el mensaje no es visible para quien pregunta). */
    public record PostReactions(Map<String, Integer> counts, String mine) { }

    /**
     * {@code late}: solo en espacios de actividad, el mensaje se creó después de {@code due_at} ({@link ActivityDeadlines#isLate});
     * falso en el muro y si la actividad no tiene {@code due_at}. {@code accepted}: es la respuesta aceptada del tema; falso si el
     * mensaje está oculto o eliminado (no se revela a nadie que lo estuvo).
     */
    public record PostView(UUID id, UUID parentId, int depth, AuthorView author, String body, boolean hidden, boolean deleted,
                           Instant editedAt, Instant createdAt, List<AttachmentView> attachments, PostReactions reactions,
                           boolean canEdit, boolean canDelete, boolean late, boolean accepted) { }

    /** Un tema abierto: su resumen, una página de mensajes y el cursor de la siguiente (nulo en la última). */
    public record TopicView(TopicSummary topic, List<PostView> posts, String nextCursor) { }

    static final List<String> REACTION_KINDS = List.of("LIKE", "HELPED", "CELEBRATE");
    static final int EXCERPT_LENGTH = 200;
    /** Participantes que lleva un resumen de tema (los avatares de la tarjeta del muro). */
    static final int PARTICIPANTS = 3;

    private final UserAccounts accounts;
    private final Assets assets;
    private final PostStore posts;
    private final AttachmentStore attachments;
    private final ForumProperties props;
    private final ActivityStore activities;

    ForumViews(UserAccounts accounts, Assets assets, PostStore posts, AttachmentStore attachments, ForumProperties props,
               ActivityStore activities) {
        this.accounts = accounts;
        this.assets = assets;
        this.posts = posts;
        this.attachments = attachments;
        this.props = props;
        this.activities = activities;
    }

    /** ¿Puede {@code ctx} ver el contenido de un mensaje? Sí si es visible, o si modera, o si es su autor. */
    static boolean canSeeContent(ForumAccess.Ctx ctx, UUID authorId, boolean hidden, boolean deleted) {
        return (!hidden && !deleted) || ctx.canModerate() || (authorId != null && authorId.equals(ctx.userId()));
    }

    /** El autor (con permiso de publicar en un espacio escribible) edita su mensaje no eliminado ni oculto, en la ventana o sin respuestas. */
    boolean canEdit(ForumAccess.Ctx ctx, PostStore.Row r, Instant now) {
        return authorCanWrite(ctx, r) && !r.hidden() && (now.isBefore(r.createdAt().plus(props.editWindow())) || !r.hasReplies());
    }

    /**
     * Borra un moderador, o el autor si puede escribir, mientras el mensaje no esté ya eliminado. El autor no borra lo que se
     * llevaría en cascada la evidencia de una moderación: ni su mensaje oculto ni la raíz de un tema con algún mensaje oculto.
     * Nadie borra la consigna de una actividad ({@link PostStore.Row#seedRoot}): se quita borrando el ítem del curso.
     */
    boolean canDelete(ForumAccess.Ctx ctx, PostStore.Row r) {
        if (r.deleted() || r.seedRoot()) return false;
        if (ctx.canModerate()) return true;
        return authorCanWrite(ctx, r) && !r.hidden() && (r.depth() != 0 || !posts.anyHiddenInTopic(r.topicId()));
    }

    static boolean isAuthor(ForumAccess.Ctx ctx, PostStore.Row r) { return r.authorId() != null && r.authorId().equals(ctx.userId()); }

    private static boolean authorCanWrite(ForumAccess.Ctx ctx, PostStore.Row r) {
        return isAuthor(ctx, r) && !r.deleted() && ctx.canPost() && ctx.space().writable();
    }

    /**
     * Resúmenes de temas ya leídos con {@code scope} ({@link RespondFirstFilter}): las reacciones de la raíz se cuentan con el
     * mismo criterio.
     */
    List<TopicSummary> summaries(ForumAccess.Ctx ctx, List<TopicStore.Row> rows, RespondFirstFilter.Scope scope) {
        Map<UUID, AuthorView> authors = authors(rows.stream().map(TopicStore.Row::authorId).toList());
        Set<UUID> visibleRoots = rows.stream()
                .filter(r -> canSeeContent(ctx, r.rootAuthorId(), r.rootHidden(), r.rootDeleted())).map(TopicStore.Row::rootId)
                .collect(Collectors.toSet());
        Map<UUID, Map<String, Integer>> counts = posts.reactionCounts(visibleRoots, scope);
        Map<UUID, String> mine = posts.myReactions(visibleRoots, ctx.userId());
        Map<UUID, List<UUID>> participants = posts.lastParticipants(rows.stream().map(TopicStore.Row::id).toList(), scope, PARTICIPANTS);
        Map<UUID, AuthorView> participantAuthors = authors(participants.values().stream().flatMap(List::stream).toList());
        Map<UUID, String> thumbnails = thumbnails(visibleRoots);
        boolean video = ctx.space().kind() == SpaceView.Kind.VIDEO;
        return rows.stream().map(r -> {
            boolean visible = visibleRoots.contains(r.rootId());
            Map<String, Integer> c = counts.getOrDefault(r.rootId(), Map.of());
            TopicReactions reactions = new TopicReactions(c.getOrDefault("LIKE", 0), c.getOrDefault("HELPED", 0),
                    c.getOrDefault("CELEBRATE", 0), mine.get(r.rootId()));
            List<AuthorView> who = participants.getOrDefault(r.id(), List.of()).stream().map(participantAuthors::get)
                    .filter(Objects::nonNull).toList();
            return new TopicSummary(r.id(), r.category(), visible ? r.title() : null, authors.get(r.authorId()), r.pinnedAt() != null,
                    r.closedAt() != null, r.unread(), r.replyCount(), r.lastActivityAt(), r.createdAt(),
                    visible ? excerpt(r.rootBodyHead()) : null, reactions, r.rootHidden(), r.resolved(), video ? r.videoSecond() : null,
                    who, visible ? thumbnails.get(r.rootId()) : null);
        }).toList();
    }

    TopicSummary summary(ForumAccess.Ctx ctx, TopicStore.Row row, RespondFirstFilter.Scope scope) {
        return summaries(ctx, List.of(row), scope).getFirst();
    }

    /** Vistas de mensajes ya leídos con {@code scope}; sus reacciones se cuentan con el mismo criterio. */
    List<PostView> posts(ForumAccess.Ctx ctx, List<PostStore.Row> rows, RespondFirstFilter.Scope scope) {
        Map<UUID, AuthorView> authors = authors(rows.stream().map(PostStore.Row::authorId).toList());
        Set<UUID> visible = rows.stream().filter(r -> canSeeContent(ctx, r.authorId(), r.hidden(), r.deleted()))
                .map(PostStore.Row::id).collect(Collectors.toSet());
        Map<UUID, List<AttachmentView>> files = attachmentViews(visible);
        Map<UUID, Map<String, Integer>> counts = posts.reactionCounts(visible, scope);
        Map<UUID, String> mine = posts.myReactions(visible, ctx.userId());
        Instant now = Instant.now();
        Instant dueAt = ctx.space().kind() == SpaceView.Kind.ACTIVITY
                ? activities.findBySpace(ctx.space().id()).map(ActivityStore.Row::dueAt).orElse(null) : null;
        return rows.stream().map(r -> {
            boolean show = visible.contains(r.id());
            PostReactions reactions = show ? new PostReactions(fullCounts(counts.get(r.id())), mine.get(r.id()))
                    : new PostReactions(Map.of(), null);
            return new PostView(r.id(), r.parentId(), r.depth(), authors.get(r.authorId()), show && !r.deleted() ? r.body() : null, r.hidden(),
                    r.deleted(), r.editedAt(), r.createdAt(), show ? files.getOrDefault(r.id(), List.of()) : List.of(), reactions,
                    canEdit(ctx, r, now), canDelete(ctx, r), ActivityDeadlines.isLate(r.createdAt(), dueAt), r.accepted());
        }).toList();
    }

    PostView post(ForumAccess.Ctx ctx, PostStore.Row row, RespondFirstFilter.Scope scope) { return posts(ctx, List.of(row), scope).getFirst(); }

    /** Nombres de los autores en una consulta; las cuentas borradas (o ids nulos) no tienen entrada. */
    Map<UUID, AuthorView> authors(Collection<UUID> ids) {
        List<UUID> distinct = ids.stream().filter(Objects::nonNull).distinct().toList();
        Map<UUID, AuthorView> out = new HashMap<>();
        if (distinct.isEmpty()) return out;
        for (UserAccount a : accounts.findAllById(distinct)) out.put(a.id(), new AuthorView(a.id(), a.displayName()));
        return out;
    }

    private Map<UUID, List<AttachmentView>> attachmentViews(Collection<UUID> postIds) {
        Map<UUID, List<UUID>> byPost = attachments.byPosts(postIds);
        Map<UUID, AssetView> found = assets.findAll(byPost.values().stream().flatMap(List::stream).toList());
        Map<UUID, List<AttachmentView>> out = new HashMap<>();
        byPost.forEach((postId, assetIds) -> out.put(postId, assetIds.stream().map(found::get)
                .filter(a -> a != null && "READY".equals(a.status()))
                .map(a -> new AttachmentView(a.id(), a.originalFilename(), a.contentType(), a.sizeBytes(),
                        assets.downloadUrl(a.id(), a.contentType() != null && a.contentType().startsWith("image/"))))
                .toList()));
        return out;
    }

    /** GET prefirmado en línea de la primera imagen READY adjunta a cada mensaje raíz (sin entrada si no tiene imagen). */
    private Map<UUID, String> thumbnails(Collection<UUID> rootIds) {
        Map<UUID, List<UUID>> byPost = attachments.byPosts(rootIds);
        Map<UUID, AssetView> found = assets.findAll(byPost.values().stream().flatMap(List::stream).toList());
        Map<UUID, String> out = new HashMap<>();
        byPost.forEach((postId, assetIds) -> assetIds.stream().map(found::get)
                .filter(a -> a != null && "READY".equals(a.status()) && a.contentType() != null && a.contentType().startsWith("image/"))
                .findFirst().ifPresent(a -> out.put(postId, assets.downloadUrl(a.id(), true))));
        return out;
    }

    private static Map<String, Integer> fullCounts(Map<String, Integer> counts) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String kind : REACTION_KINDS) out.put(kind, counts == null ? 0 : counts.getOrDefault(kind, 0));
        return out;
    }

    /** Primeros {@value #EXCERPT_LENGTH} caracteres del cuerpo con los espacios colapsados (sin partir un par sustituto). */
    static String excerpt(String body) {
        if (body == null) return null;
        String flat = body.replaceAll("\\s+", " ").strip();
        if (flat.length() <= EXCERPT_LENGTH) return flat;
        int end = Character.isHighSurrogate(flat.charAt(EXCERPT_LENGTH - 1)) ? EXCERPT_LENGTH - 1 : EXCERPT_LENGTH;
        return flat.substring(0, end).stripTrailing() + "…";
    }
}
