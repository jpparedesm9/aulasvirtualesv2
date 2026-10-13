package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.forum.ActivityPostPublished;
import cloud.aulasvirtuales.lms.forum.internal.ForumViews.PostView;
import cloud.aulasvirtuales.lms.forum.internal.ForumViews.TopicPage;
import cloud.aulasvirtuales.lms.forum.internal.ForumViews.TopicView;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.ProgressRecorder;
import cloud.aulasvirtuales.lms.material.VideoItemView;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Temas de un espacio del foro: listar, crear, abrir (marca de lectura) y responder (spec §6). Cada operación corre en una sola
 * transacción que incluye la autorización ({@link ForumAccess}) y la publicación del aviso ({@link ForumNotifier}). Las variantes
 * con {@code courseId} trabajan en el muro del curso; las de {@link SpaceRef}, en el espacio pedido (validado por
 * {@link ForumAccess}). Todo se busca dentro de {@code ctx.space()}: un tema de otro espacio es 404.
 */
@Service
public class ForumTopicService {

    static final String ANNOUNCEMENTS = "ANNOUNCEMENTS";
    static final Set<String> CATEGORIES = Set.of(ANNOUNCEMENTS, "QUESTIONS", "INTRODUCTIONS", "GENERAL");

    private final ForumAccess access;
    private final TopicStore topics;
    private final PostStore posts;
    private final AttachmentStore attachments;
    private final ForumViews views;
    private final ForumNotifier notifier;
    private final ForumProperties props;
    private final UserAccounts accounts;
    private final SpacePolicies policies;
    private final RespondFirstFilter readFilter;
    private final ApplicationEventPublisher events;
    private final SpaceStore spaces;
    private final Materials materials;
    private final ProgressRecorder progressRecorder;

    ForumTopicService(ForumAccess access, TopicStore topics, PostStore posts, AttachmentStore attachments, ForumViews views,
                      ForumNotifier notifier, ForumProperties props, UserAccounts accounts,
                      SpacePolicies policies, RespondFirstFilter readFilter, ApplicationEventPublisher events, SpaceStore spaces,
                      Materials materials, ProgressRecorder progressRecorder) {
        this.progressRecorder = progressRecorder;
        this.access = access;
        this.topics = topics;
        this.posts = posts;
        this.attachments = attachments;
        this.views = views;
        this.notifier = notifier;
        this.props = props;
        this.accounts = accounts;
        this.policies = policies;
        this.readFilter = readFilter;
        this.events = events;
        this.spaces = spaces;
        this.materials = materials;
    }

    /**
     * El muro del curso, fijados primero y luego por última actividad (también las actividades). Un espacio {@code VIDEO} se
     * ordena por {@code video_second, created_at, id} con su propio cursor ({@link ForumCursor.VideoTopic}).
     *
     * @param category nula = todas; desconocida ⇒ 422
     * @param cursor   {@code nextCursor} de la página anterior, o nulo; manipulado ⇒ 422
     * @param limit    nulo = tamaño por defecto; se acota a {@code [1, max-page-size]}
     */
    @Transactional(readOnly = true)
    public TopicPage list(UUID courseId, String category, String cursor, Integer limit) {
        return list(SpaceRef.wall(courseId), category, cursor, limit);
    }

    /** Como {@link #list(UUID, String, String, Integer)}, en el espacio dado. */
    @Transactional(readOnly = true)
    public TopicPage list(SpaceRef space, String category, String cursor, Integer limit) {
        ForumAccess.Ctx ctx = access.requireView(space);
        String cat = category == null || category.isBlank() ? null : requireCategory(category);
        if (ctx.space().kind() == SpaceView.Kind.VIDEO) return listVideo(ctx, cat, cursor, limit);
        ForumCursor.Topic after = cursor == null ? null : ForumCursor.Topic.decode(cursor);
        int size = pageSize(limit);
        RespondFirstFilter.Scope scope = readFilter.visibleTo(ctx);
        List<TopicStore.Row> rows = topics.page(ctx.space().id(), scope, cat, after, size + 1);  // la fila extra indica que hay más
        List<TopicStore.Row> page = rows.subList(0, Math.min(size, rows.size()));
        String next = null;
        if (rows.size() > size) {
            TopicStore.Row last = page.getLast();
            next = new ForumCursor.Topic(last.pinnedAt(), last.lastActivityAt(), last.id()).encode();
        }
        return new TopicPage(views.summaries(ctx, page, scope), next);
    }

    /** Página de un espacio {@code VIDEO}: rama aparte de {@link #list(SpaceRef, String, String, Integer)}. */
    private TopicPage listVideo(ForumAccess.Ctx ctx, String category, String cursor, Integer limit) {
        ForumCursor.VideoTopic after = cursor == null ? null : ForumCursor.VideoTopic.decode(cursor);
        int size = pageSize(limit);
        RespondFirstFilter.Scope scope = readFilter.visibleTo(ctx);
        List<TopicStore.Row> rows = topics.pageVideo(ctx.space().id(), scope, category, after, size + 1);
        List<TopicStore.Row> page = rows.subList(0, Math.min(size, rows.size()));
        String next = null;
        if (rows.size() > size) {
            TopicStore.Row last = page.getLast();
            next = new ForumCursor.VideoTopic(last.videoSecond(), last.createdAt(), last.id()).encode();
        }
        return new TopicPage(views.summaries(ctx, page, scope), next);
    }

    /** Tema nuevo con su mensaje raíz y adjuntos; un anuncio exige {@code forum:announce} (403) y avisa a los matriculados. */
    @Transactional
    public TopicView create(UUID courseId, String category, String title, String body, List<UUID> attachmentIds) {
        return create(SpaceRef.wall(courseId), category, title, body, attachmentIds);
    }

    @Transactional
    public TopicView create(SpaceRef space, String category, String title, String body, List<UUID> attachmentIds) {
        return create(space, category, title, body, attachmentIds, null);
    }

    /**
     * Como {@link #create(SpaceRef, String, String, String, List)} con el segundo de un comentario de vídeo. En un espacio
     * {@code VIDEO} solo se envían {@code body} y {@code videoSecond} (obligatorio, {@link VideoComments}, sin superar la duración
     * declarada del ítem); el servidor fija el título ({@link VideoComments#title}) y la categoría {@code GENERAL}; categoría,
     * título o adjuntos ⇒ 422. En cualquier otro espacio, {@code videoSecond} no nulo ⇒ 422.
     */
    @Transactional
    public TopicView create(SpaceRef space, String category, String title, String body, List<UUID> attachmentIds, Integer videoSecond) {
        ForumAccess.Ctx ctx = access.requireWrite(space);
        if (ctx.space().kind() == SpaceView.Kind.VIDEO) return createVideoComment(ctx, category, title, body, attachmentIds, videoSecond);
        if (videoSecond != null) throw new DomainException(ErrorCode.VALIDATION);
        String cat = requireCategory(category);
        if (ANNOUNCEMENTS.equals(cat) && !ctx.canAnnounce()) throw new DomainException(ErrorCode.FORBIDDEN);
        String cleanTitle = ForumMarkdownValidator.requireTitle(title);
        String cleanBody = ForumMarkdownValidator.requireBody(body);
        checkPolicy(ctx);

        UUID topicId = UUID.randomUUID();
        UUID rootId = UUID.randomUUID();
        topics.insert(topicId, ctx.space().id(), cat, cleanTitle, ctx.userId());
        posts.insert(rootId, topicId, null, 0, ctx.userId(), cleanBody);
        attachments.attach(rootId, attachmentIds, ctx.userId());
        publishParticipation(ctx, rootId);
        if (ANNOUNCEMENTS.equals(cat)) {
            notifier.announcement(ctx.course(), ctx.space(), ctx.userId(), actorName(ctx), topicId, cleanTitle);
        }
        RespondFirstFilter.Scope scope = readFilter.visibleTo(ctx);
        TopicStore.Row topic = topics.find(ctx.space().id(), topicId, scope).orElseThrow();
        return new TopicView(views.summary(ctx, topic, scope), views.posts(ctx, posts.page(topicId, scope, null, 1), scope), null);
    }

    /** Comentario de un espacio {@code VIDEO}: sin adjuntos ni anuncio; no publica hechos de participación (no es una actividad). */
    private TopicView createVideoComment(ForumAccess.Ctx ctx, String category, String title, String body, List<UUID> attachmentIds,
                                         Integer videoSecond) {
        if (category != null || title != null || (attachmentIds != null && !attachmentIds.isEmpty())) {
            throw new DomainException(ErrorCode.VALIDATION);
        }
        int second = VideoComments.requireSecond(videoSecond, declaredDuration(ctx));
        String cleanBody = ForumMarkdownValidator.requireBody(body);
        checkPolicy(ctx);   // sin forum_activity ⇒ abierta, como el muro

        UUID topicId = UUID.randomUUID();
        topics.insertVideo(topicId, ctx.space().id(), VideoComments.title(second), ctx.userId(), second);
        posts.insert(UUID.randomUUID(), topicId, null, 0, ctx.userId(), cleanBody);
        RespondFirstFilter.Scope scope = readFilter.visibleTo(ctx);
        TopicStore.Row topic = topics.find(ctx.space().id(), topicId, scope).orElseThrow();
        return new TopicView(views.summary(ctx, topic, scope), views.posts(ctx, posts.page(topicId, scope, null, 1), scope), null);
    }

    /**
     * Duración declarada del vídeo del espacio (nula si no se conoce). Un espacio sin ítem (borrado a la vez) es 404, como si el
     * espacio no existiera: {@link ForumAccess} ya comprobó su visibilidad con este mismo ítem.
     */
    private Integer declaredDuration(ForumAccess.Ctx ctx) {
        VideoItemView item = spaces.videoItemId(ctx.space().id())
                .flatMap(itemId -> materials.videoItem(ctx.course().id(), itemId))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return item.durationSeconds();   // puede ser nula (S3 sin metadatos): entonces solo rige el máximo
    }

    /**
     * Política de la actividad del espacio (el muro no tiene ⇒ sin restricción). Para quien no modera en una actividad toma el
     * bloqueo por {@code (espacio, autor)} ANTES de contar, así la cuenta y la inserción (misma transacción) son atómicas frente
     * a otra petición del mismo autor.
     */
    private void checkPolicy(ForumAccess.Ctx ctx) {
        var activity = policies.activityOf(ctx.space().id());
        long own = 0;
        if (activity.isPresent() && !ctx.canModerate()) {
            topics.lockAuthor(ctx.space().id(), ctx.userId());
            own = topics.countOwnNonSeed(ctx.space().id(), ctx.userId());
        }
        SpacePolicies.of(activity).checkCreateTopic(ctx, activity.orElse(null), own);
    }

    /**
     * Avisa (en la misma transacción) de la participación de quien no modera en el espacio de una actividad; {@code onTime} compara
     * el {@code created_at} con el que quedó guardado el mensaje contra {@code due_at} (el límite exacto cuenta; sin {@code due_at},
     * no). El muro y quien modera no publican nada.
     */
    private void publishParticipation(ForumAccess.Ctx ctx, UUID postId) {
        if (ctx.space().kind() != SpaceView.Kind.ACTIVITY || ctx.canModerate()) return;
        // se consulta DESPUÉS de insertar el mensaje: la fecha de entrega se lee en el mismo estado en que se lee su created_at
        Optional<ActivityStore.Row> activity = policies.activityOf(ctx.space().id());
        if (activity.isEmpty()) return;
        Instant due = activity.get().dueAt();
        boolean onTime = due != null && !ActivityDeadlines.isLate(posts.createdAt(postId), due);
        events.publishEvent(new ActivityPostPublished(ctx.userId(), ctx.course().id(), ctx.space().id(), postId, onTime));
        // participar en la actividad completa su ítem para quien publicó (progreso del estudiante)
        progressRecorder.activityParticipated(ctx.userId(), ctx.course().id(), activity.get().itemId());
    }

    /** Abre un tema: la raíz y una página de sus comentarios, del más nuevo al más viejo, con sus respuestas; marca el tema como leído por quien lo abre. */
    @Transactional
    public TopicView open(UUID courseId, UUID topicId, String cursor, Integer limit) {
        return open(SpaceRef.wall(courseId), topicId, cursor, limit);
    }

    @Transactional
    public TopicView open(SpaceRef space, UUID topicId, String cursor, Integer limit) {
        ForumAccess.Ctx ctx = access.requireView(space);
        ForumCursor.Post after = cursor == null ? null : ForumCursor.Post.decode(cursor);
        int size = pageSize(limit);
        RespondFirstFilter.Scope scope = readFilter.visibleTo(ctx);
        TopicStore.Row topic = topics.find(ctx.space().id(), topicId, scope)
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        // Comentarios (nivel 1) del más nuevo al más viejo; la raíz solo en la primera página y las respuestas anidadas junto a su comentario.
        List<PostStore.Row> rows = posts.pageNewestFirst(topicId, scope, after, size + 1);
        List<PostStore.Row> level1 = rows.subList(0, Math.min(size, rows.size()));
        String next = rows.size() > size ? new ForumCursor.Post(level1.getLast().createdAt(), level1.getLast().id()).encode() : null;
        List<PostStore.Row> page = new ArrayList<>();
        if (after == null) posts.root(topicId, scope).ifPresent(page::add);
        page.addAll(level1);
        page.addAll(posts.childrenOf(topicId, scope, level1.stream().map(PostStore.Row::id).toList()));
        topics.markRead(topicId, ctx.userId(), topic.lastActivityAt());   // la última actividad VISIBLE: lo oculto sigue sin leer
        return new TopicView(views.summary(ctx, topic, scope).asRead(), views.posts(ctx, page, scope), next);
    }

    /**
     * Responde al mensaje raíz (nivel 1) o a una respuesta de nivel 1 (nivel 2) del mismo tema; cualquier otro padre ⇒ 422. Tema
     * cerrado ⇒ 409. Suma la respuesta al tema y avisa al autor del mensaje respondido.
     */
    @Transactional
    public PostView reply(UUID courseId, UUID topicId, UUID parentId, String body, List<UUID> attachmentIds) {
        return reply(SpaceRef.wall(courseId), topicId, parentId, body, attachmentIds);
    }

    @Transactional
    public PostView reply(SpaceRef space, UUID topicId, UUID parentId, String body, List<UUID> attachmentIds) {
        ForumAccess.Ctx ctx = access.requireWrite(space);
        RespondFirstFilter.Scope scope = readFilter.visibleTo(ctx);
        TopicStore.Row topic = topics.findForUpdate(ctx.space().id(), topicId, scope)
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (topic.closedAt() != null) throw new DomainException(ErrorCode.CONFLICT);
        if (parentId == null) throw new DomainException(ErrorCode.VALIDATION);
        // Un padre que quien responde no ve (RESPOND_FIRST) es como uno inexistente: 422, sin revelar que existe.
        PostStore.Row parent = posts.find(topicId, parentId, scope).orElseThrow(() -> new DomainException(ErrorCode.VALIDATION));
        if (parent.depth() > 1) throw new DomainException(ErrorCode.VALIDATION);
        String cleanBody = ForumMarkdownValidator.requireBody(body);
        // un espacio de vídeo no admite adjuntos (su limpieza al borrar el ítem no borra assets)
        if (ctx.space().kind() == SpaceView.Kind.VIDEO && attachmentIds != null && !attachmentIds.isEmpty()) {
            throw new DomainException(ErrorCode.VALIDATION);
        }

        UUID postId = UUID.randomUUID();
        posts.insert(postId, topicId, parentId, parent.depth() + 1, ctx.userId(), cleanBody);
        attachments.attach(postId, attachmentIds, ctx.userId());
        publishParticipation(ctx, postId);
        topics.touchReply(topicId, ctx.userId());
        // R8: con la raíz oculta o eliminada el título ya no se muestra; no se reenvía en un aviso (ni por correo).
        if (!topic.rootHidden() && !topic.rootDeleted()) {
            notifier.reply(ctx.course(), ctx.space(), ctx.userId(), actorName(ctx), topicId, parent.authorId(), topic.title());
        }
        return views.post(ctx, posts.find(topicId, postId, scope).orElseThrow(), scope);
    }

    private int pageSize(Integer limit) {
        return limit == null ? props.defaultPageSize() : Math.clamp(limit, 1, props.maxPageSize());
    }

    private static String requireCategory(String category) {
        if (category == null || !CATEGORIES.contains(category)) throw new DomainException(ErrorCode.VALIDATION);
        return category;
    }

    private String actorName(ForumAccess.Ctx ctx) {
        return accounts.findById(ctx.userId()).map(UserAccount::displayName).orElse("");
    }
}
