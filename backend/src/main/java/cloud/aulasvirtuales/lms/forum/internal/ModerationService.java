package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.forum.internal.ForumViews.AuthorView;
import cloud.aulasvirtuales.lms.forum.internal.ForumViews.PostView;
import cloud.aulasvirtuales.lms.forum.internal.ForumViews.TopicSummary;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moderación de la comunidad (spec §4, §6): reportar, ocultar, fijar, cerrar, la cola de reportes y la reactivación del
 * espacio. Cada operación corre en una sola transacción que incluye la autorización ({@link ForumAccess}) y el aviso
 * ({@link ForumNotifier}). Ocultar y resolver son mantenimiento y se permiten en un espacio de solo lectura (también con el periodo
 * del curso cerrado); fijar y cerrar no. Reabrir no se admite en un curso de solo lectura ({@link ForumAccess#requireReopen}).
 * Las variantes con {@code courseId} trabajan en el muro; las de {@link SpaceRef}, en el espacio pedido. Todo (temas, mensajes,
 * reportes) se busca dentro de {@code ctx.space()}: lo de otro espacio es 404.
 * Toda modificación bloquea antes el tema (como responder y borrar), así el orden de bloqueo es siempre tema → mensaje → reporte.
 */
@Service
public class ModerationService {

    /** El mensaje reportado; {@code body} nulo si se eliminó. */
    public record ReportedPost(UUID id, AuthorView author, String body, boolean hidden, boolean deleted, Instant createdAt) { }

    public record ReportedTopic(UUID id, String title) { }

    public record ReportView(UUID id, String reason, Instant createdAt, AuthorView reporter, ReportedPost post, ReportedTopic topic) { }

    public record ReportPage(List<ReportView> items, String nextCursor) { }

    static final int MAX_REASON = 500;
    static final String DISMISSED = "DISMISSED";
    static final String HIDDEN = "HIDDEN";
    private static final Set<String> RESOLUTIONS = Set.of(DISMISSED, HIDDEN);

    private final ForumAccess access;
    private final SpaceStore spaces;
    private final TopicStore topics;
    private final PostStore posts;
    private final ReportStore reports;
    private final ForumViews views;
    private final ForumNotifier notifier;
    private final ForumProperties props;
    private final RespondFirstFilter readFilter;

    ModerationService(ForumAccess access, SpaceStore spaces, TopicStore topics, PostStore posts, ReportStore reports, ForumViews views,
                      ForumNotifier notifier, ForumProperties props, RespondFirstFilter readFilter) {
        this.access = access;
        this.spaces = spaces;
        this.topics = topics;
        this.posts = posts;
        this.reports = reports;
        this.views = views;
        this.notifier = notifier;
        this.props = props;
        this.readFilter = readFilter;
    }

    /**
     * Reporta un mensaje visible para quien reporta (si no, 404). Es una escritura: exige {@code forum:post} y un espacio
     * escribible. Motivo obligatorio de hasta {@value #MAX_REASON} caracteres (422); reportar de nuevo no hace nada.
     */
    @Transactional
    public void report(UUID courseId, UUID postId, String reason) {
        report(SpaceRef.wall(courseId), postId, reason);
    }

    @Transactional
    public void report(SpaceRef space, UUID postId, String reason) {
        ForumAccess.Ctx ctx = access.requireWrite(space);
        // KEY SHARE como reaccionar: un borrado físico simultáneo espera o ya se ve (404), nunca una violación de FK (500).
        // Un mensaje que RESPOND_FIRST oculta a quien reporta tampoco existe para él (404).
        PostStore.Row post = posts.findInSpace(ctx.space().id(), postId, true, readFilter.visibleTo(ctx))
                .orElseThrow(ModerationService::notFound);
        if (post.deleted() || !ForumViews.canSeeContent(ctx, post.authorId(), post.hidden(), false)) throw notFound();
        String clean = reason == null ? "" : reason.strip();
        if (clean.isEmpty() || clean.codePointCount(0, clean.length()) > MAX_REASON) throw new DomainException(ErrorCode.VALIDATION);
        reports.insert(postId, ctx.userId(), clean);
    }

    /** Oculta un mensaje (idempotente); la primera vez avisa a su autor y cierra sus reportes pendientes. */
    @Transactional
    public PostView hide(UUID courseId, UUID postId) {
        return hide(SpaceRef.wall(courseId), postId);
    }

    @Transactional
    public PostView hide(SpaceRef space, UUID postId) {
        ForumAccess.Ctx ctx = access.requireModerate(space);
        PostStore.Row post = moderatable(ctx, postId);
        TopicStore.Row topic = lockTopic(ctx, post.topicId());
        hidePost(ctx, topic, post);
        return views.post(ctx, reload(ctx, postId), scope(ctx));
    }

    /** Vuelve a mostrar un mensaje oculto (idempotente, sin aviso). */
    @Transactional
    public PostView unhide(UUID courseId, UUID postId) {
        return unhide(SpaceRef.wall(courseId), postId);
    }

    @Transactional
    public PostView unhide(SpaceRef space, UUID postId) {
        ForumAccess.Ctx ctx = access.requireModerate(space);
        PostStore.Row post = moderatable(ctx, postId);
        lockTopic(ctx, post.topicId());
        posts.unhide(postId);
        return views.post(ctx, reload(ctx, postId), scope(ctx));
    }

    /** Fija o desfija un tema; exige espacio escribible. En un espacio {@code VIDEO} no aplica (orden por segundo): 409 {@code FORUM_POLICY}. */
    @Transactional
    public TopicSummary pin(UUID courseId, UUID topicId, boolean pinned) {
        return pin(SpaceRef.wall(courseId), topicId, pinned);
    }

    @Transactional
    public TopicSummary pin(SpaceRef space, UUID topicId, boolean pinned) {
        ForumAccess.Ctx ctx = requireModerateWritable(space);
        if (ctx.space().kind() == SpaceView.Kind.VIDEO) throw new DomainException(ErrorCode.FORUM_POLICY);
        lockTopic(ctx, topicId);
        topics.setPinned(topicId, pinned);
        return summary(ctx, topicId);
    }

    /** Cierra (avisa a su autor la primera vez) o reabre un tema a las respuestas; exige espacio escribible. */
    @Transactional
    public TopicSummary close(UUID courseId, UUID topicId, boolean closed) {
        return close(SpaceRef.wall(courseId), topicId, closed);
    }

    @Transactional
    public TopicSummary close(SpaceRef space, UUID topicId, boolean closed) {
        ForumAccess.Ctx ctx = requireModerateWritable(space);
        TopicStore.Row topic = lockTopic(ctx, topicId);
        if (!closed) {
            topics.open(topicId);
        } else if (topics.close(topicId, ctx.userId())) {
            // R8: con la raíz oculta o eliminada el aviso cita el extracto de la raíz (texto de quien lo recibe), no el título.
            String what = topic.rootHidden() || topic.rootDeleted() ? ForumViews.excerpt(topic.rootBodyHead()) : topic.title();
            notifier.moderated(ctx.course(), ctx.space(), ctx.userId(), topicId, topic.authorId(), what);
        }
        return summary(ctx, topicId);
    }

    /** Cola de reportes pendientes del espacio, los más antiguos primero; cursor manipulado ⇒ 422. */
    @Transactional(readOnly = true)
    public ReportPage reports(UUID courseId, String cursor, Integer limit) {
        return reports(SpaceRef.wall(courseId), cursor, limit);
    }

    @Transactional(readOnly = true)
    public ReportPage reports(SpaceRef space, String cursor, Integer limit) {
        ForumAccess.Ctx ctx = access.requireModerate(space);
        ForumCursor.Report after = cursor == null ? null : ForumCursor.Report.decode(cursor);
        int size = limit == null ? props.defaultPageSize() : Math.clamp(limit, 1, props.maxPageSize());
        List<ReportStore.Pending> rows = reports.pending(ctx.space().id(), after, size + 1);
        List<ReportStore.Pending> page = rows.subList(0, Math.min(size, rows.size()));
        String next = rows.size() > size ? new ForumCursor.Report(page.getLast().createdAt(), page.getLast().id()).encode() : null;
        Map<UUID, AuthorView> people = views.authors(page.stream()
                .flatMap(r -> Stream.of(r.reporterId(), r.postAuthorId())).toList());
        List<ReportView> items = page.stream().map(r -> new ReportView(r.id(), r.reason(), r.createdAt(), people.get(r.reporterId()),
                new ReportedPost(r.postId(), people.get(r.postAuthorId()), r.postDeleted() ? null : r.postBody(), r.postHidden(),
                        r.postDeleted(), r.postCreatedAt()),
                new ReportedTopic(r.topicId(), r.topicTitle()))).toList();
        return new ReportPage(items, next);
    }

    /**
     * Resuelve un reporte pendiente: {@code DISMISSED} conserva el mensaje; {@code HIDDEN} lo oculta (como {@link #hide}) y cierra
     * los demás reportes pendientes del mismo mensaje. Resolución desconocida ⇒ 422; ya resuelto ⇒ 409.
     */
    @Transactional
    public void resolve(UUID courseId, UUID reportId, String resolution) {
        resolve(SpaceRef.wall(courseId), reportId, resolution);
    }

    @Transactional
    public void resolve(SpaceRef space, UUID reportId, String resolution) {
        ForumAccess.Ctx ctx = access.requireModerate(space);
        if (resolution == null || !RESOLUTIONS.contains(resolution)) throw new DomainException(ErrorCode.VALIDATION);
        ReportStore.Target target = reports.find(ctx.space().id(), reportId).orElseThrow(ModerationService::notFound);
        if (target.resolved()) throw new DomainException(ErrorCode.CONFLICT);
        TopicStore.Row topic = lockTopic(ctx, target.topicId());
        if (!reports.resolve(reportId, ctx.userId(), resolution)) throw new DomainException(ErrorCode.CONFLICT);
        if (HIDDEN.equals(resolution)) {
            PostStore.Row post = posts.findInSpace(ctx.space().id(), target.postId(), false, scope(ctx)).orElseThrow(ModerationService::notFound);
            hidePost(ctx, topic, post);
        }
    }

    /** Reabre (o vuelve a cerrar) el muro de un curso terminado: {@code forum:reopen}, que no tiene el profesorado. */
    @Transactional
    public void setReopened(UUID courseId, boolean reopened) {
        setReopened(SpaceRef.wall(courseId), reopened);
    }

    /** Reabre (o vuelve a cerrar) el espacio pedido de un curso terminado: {@code forum:reopen}. */
    @Transactional
    public void setReopened(SpaceRef space, boolean reopened) {
        ForumAccess.Ctx ctx = access.requireReopen(space);
        spaces.setSpaceReopened(ctx.space().id(), reopened);
    }

    private void hidePost(ForumAccess.Ctx ctx, TopicStore.Row topic, PostStore.Row post) {
        if (posts.hide(post.id(), ctx.userId())) {
            // La raíz se cita por el título; una respuesta, por su propio texto: el título de una raíz oculta no viaja (R8).
            String what = post.depth() == 0 ? topic.title() : ForumViews.excerpt(post.body());
            notifier.moderated(ctx.course(), ctx.space(), ctx.userId(), topic.id(), post.authorId(), what);
        }
        reports.resolvePendingOfPost(post.id(), ctx.userId(), HIDDEN);
    }

    /** Moderar (403) en un espacio escribible: 409 {@code COURSE_READ_ONLY} con el periodo cerrado, si no {@code FORUM_READ_ONLY}. */
    private ForumAccess.Ctx requireModerateWritable(SpaceRef space) {
        ForumAccess.Ctx ctx = access.requireModerate(space);
        ForumAccess.requireWritable(ctx);
        return ctx;
    }

    /** Un mensaje del espacio que se puede moderar: existe y no está eliminado (si no, 404). */
    private PostStore.Row moderatable(ForumAccess.Ctx ctx, UUID postId) {
        PostStore.Row post = posts.findInSpace(ctx.space().id(), postId, false, scope(ctx)).orElseThrow(ModerationService::notFound);
        if (post.deleted()) throw notFound();
        return post;
    }

    private TopicStore.Row lockTopic(ForumAccess.Ctx ctx, UUID topicId) {
        return topics.findForUpdate(ctx.space().id(), topicId, scope(ctx)).orElseThrow(ModerationService::notFound);
    }

    private PostStore.Row reload(ForumAccess.Ctx ctx, UUID postId) {
        return posts.findInSpace(ctx.space().id(), postId, false, scope(ctx)).orElseThrow(ModerationService::notFound);
    }

    private TopicSummary summary(ForumAccess.Ctx ctx, UUID topicId) {
        RespondFirstFilter.Scope scope = scope(ctx);
        return views.summary(ctx, topics.find(ctx.space().id(), topicId, scope).orElseThrow(ModerationService::notFound), scope);
    }

    /** Criterio de lectura de quien modera: sin restricción (lo decide {@link RespondFirstFilter}, como en cualquier lectura). */
    private RespondFirstFilter.Scope scope(ForumAccess.Ctx ctx) { return readFilter.visibleTo(ctx); }

    private static DomainException notFound() { return new DomainException(ErrorCode.NOT_FOUND); }
}
