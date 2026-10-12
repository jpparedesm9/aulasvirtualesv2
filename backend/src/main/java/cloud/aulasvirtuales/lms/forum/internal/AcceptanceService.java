package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.forum.AnswerAccepted;
import cloud.aulasvirtuales.lms.forum.internal.ForumViews.PostView;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Respuesta aceptada de un tema de una actividad (spec §5–§6, D5): la marca el autor del tema o quien modera, una por tema (marcar
 * otra reemplaza). Marcar y quitar son escrituras (espacio escribible, 409 {@code FORUM_READ_ONLY}) y exigen
 * {@code accept_answers} en la actividad (409 {@code FORUM_POLICY}; el muro no tiene actividad, así que tampoco). Todo corre en una
 * sola transacción con el bloqueo de la fila del tema, de modo que dos aceptaciones simultáneas dejan exactamente una. El mensaje
 * debe ser una respuesta de ese tema que quien llama ve (RESPOND_FIRST, oculto o eliminado ⇒ 404, como uno inexistente).
 */
@Service
public class AcceptanceService {

    private final ForumAccess access;
    private final TopicStore topics;
    private final PostStore posts;
    private final ForumViews views;
    private final SpacePolicies policies;
    private final RespondFirstFilter readFilter;
    private final ForumNotifier notifier;
    private final ApplicationEventPublisher events;

    AcceptanceService(ForumAccess access, TopicStore topics, PostStore posts, ForumViews views, SpacePolicies policies,
                      RespondFirstFilter readFilter, ForumNotifier notifier, ApplicationEventPublisher events) {
        this.access = access;
        this.topics = topics;
        this.posts = posts;
        this.views = views;
        this.policies = policies;
        this.readFilter = readFilter;
        this.notifier = notifier;
        this.events = events;
    }

    /** Marca {@code postId} como la respuesta aceptada del tema, reemplazando la anterior; devuelve el mensaje aceptado. */
    @Transactional
    public PostView accept(SpaceRef space, UUID topicId, UUID postId) {
        if (postId == null) throw new DomainException(ErrorCode.VALIDATION);
        ForumAccess.Ctx ctx = access.requireWrite(space);
        RespondFirstFilter.Scope scope = readFilter.visibleTo(ctx);
        TopicStore.Row topic = lockAuthorized(ctx, scope, topicId);
        PostStore.Row post = posts.find(topicId, postId, scope).orElseThrow(AcceptanceService::notFound);
        if (post.hidden() || post.deleted()) throw notFound();
        if (post.depth() == 0) throw new DomainException(ErrorCode.VALIDATION);   // la raíz es la pregunta, no una respuesta
        if (!post.accepted()) {
            posts.clearAccepted(topicId);
            posts.markAccepted(postId, ctx.userId());
            // en la misma transacción; no se avisa a quien se acepta a sí mismo (autor borrado ⇒ sin destinatario)
            notifier.answerAccepted(ctx.course(), ctx.space(), ctx.userId(), topicId, post.authorId(), topic.title());
            // sin autor (cuenta borrada) no hay a quién acreditar; quien modera nunca recibe el evento (como al publicar)
            if (post.authorId() != null && !access.canModerate(post.authorId(), ctx.course())) {
                events.publishEvent(new AnswerAccepted(post.authorId(), ctx.userId(), ctx.course().id(), ctx.space().id(), postId));
            }
        }
        return views.post(ctx, posts.find(topicId, postId, scope).orElseThrow(), scope);
    }

    /** Quita la respuesta aceptada del tema; idempotente. */
    @Transactional
    public void remove(SpaceRef space, UUID topicId) {
        ForumAccess.Ctx ctx = access.requireWrite(space);
        lockAuthorized(ctx, readFilter.visibleTo(ctx), topicId);
        posts.clearAccepted(topicId);
    }

    /**
     * Bloquea la fila del tema (404 si no es de este espacio o {@code scope} no lo ve), exige que quien llama sea su autor o
     * modere (403) y que la actividad admita respuestas aceptadas (409 {@code FORUM_POLICY}); devuelve el tema.
     */
    private TopicStore.Row lockAuthorized(ForumAccess.Ctx ctx, RespondFirstFilter.Scope scope, UUID topicId) {
        TopicStore.Row topic = topics.findForUpdate(ctx.space().id(), topicId, scope).orElseThrow(AcceptanceService::notFound);
        if (!ctx.canModerate() && !ctx.userId().equals(topic.authorId())) throw new DomainException(ErrorCode.FORBIDDEN);
        boolean enabled = policies.activityOf(ctx.space().id()).map(ActivityStore.Row::acceptAnswers).orElse(false);
        if (!enabled) throw new DomainException(ErrorCode.FORUM_POLICY);
        return topic;
    }

    private static DomainException notFound() { return new DomainException(ErrorCode.NOT_FOUND); }
}
