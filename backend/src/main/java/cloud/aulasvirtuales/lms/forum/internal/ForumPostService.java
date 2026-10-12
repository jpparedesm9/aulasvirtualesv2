package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.forum.internal.ForumViews.PostView;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Editar, borrar y reaccionar a mensajes (spec §6). Cada operación corre en una sola transacción que incluye la autorización
 * ({@link ForumAccess}); el mensaje se busca en el espacio del curso de la URL, así que uno de otro curso es 404. Un mensaje
 * que quien pregunta no puede ver (oculto o eliminado, y no es moderador ni autor) tampoco se revela: 404.
 */
@Service
public class ForumPostService {

    private final ForumAccess access;
    private final TopicStore topics;
    private final PostStore posts;
    private final AttachmentStore attachments;
    private final ReactionStore reactions;
    private final ForumViews views;
    private final Assets assets;

    ForumPostService(ForumAccess access, TopicStore topics, PostStore posts, AttachmentStore attachments, ReactionStore reactions,
                     ForumViews views, Assets assets) {
        this.access = access;
        this.topics = topics;
        this.posts = posts;
        this.attachments = attachments;
        this.reactions = reactions;
        this.views = views;
        this.assets = assets;
    }

    /** Edita el cuerpo (solo su autor); fuera de la ventana solo mientras no tenga respuestas. Vuelve a validar el Markdown. */
    @Transactional
    public PostView edit(UUID courseId, UUID postId, String body) {
        ForumAccess.Ctx ctx = access.requireWrite(courseId);
        PostStore.Row post = visible(ctx, postId, false);
        if (post.deleted()) throw notFound();
        if (!ForumViews.isAuthor(ctx, post)) throw new DomainException(ErrorCode.FORBIDDEN);
        String clean = ForumMarkdownValidator.requireBody(body);
        post = lockTopicAndReload(ctx, post);   // una respuesta simultánea o un borrado no se cuelan entre la regla y el cambio
        if (!views.canEdit(ctx, post, Instant.now())) throw new DomainException(ErrorCode.FORBIDDEN);
        posts.updateBody(postId, clean);
        return views.post(ctx, posts.find(post.topicId(), postId).orElseThrow());
    }

    /**
     * Borra el mensaje (su autor o un moderador). Con respuestas queda una lápida; sin ellas desaparece y baja el recuento del
     * tema; el mensaje raíz se lleva el tema entero. Los assets de los adjuntos retirados se borran en la misma transacción.
     */
    @Transactional
    public void delete(UUID courseId, UUID postId) {
        ForumAccess.Ctx ctx = access.requireView(courseId);
        PostStore.Row post = visible(ctx, postId, false);
        if (post.deleted()) throw notFound();
        if (!ctx.canModerate()) {   // el autor necesita poder escribir (y no borra lo oculto: es la evidencia); cualquier otro, nada
            if (!ForumViews.isAuthor(ctx, post) || !ctx.canPost() || post.hidden()) throw new DomainException(ErrorCode.FORBIDDEN);
            if (!ctx.space().writable()) throw new DomainException(ErrorCode.FORUM_READ_ONLY);
        }
        post = lockTopicAndReload(ctx, post);   // ocultar también bloquea el tema: no se cuela entre la regla y el borrado
        // canDelete: el autor tampoco borra la raíz de un tema con algún mensaje oculto (la cascada borraría la evidencia)
        if (!views.canDelete(ctx, post)) throw new DomainException(ErrorCode.FORBIDDEN);
        List<UUID> assetIds;
        if (post.depth() == 0) {
            assetIds = attachments.assetIdsOfTopic(post.topicId());
            topics.delete(post.topicId());
        } else if (post.hasReplies()) {
            assetIds = attachments.removeByPost(postId);
            posts.tombstone(postId);
        } else {
            assetIds = attachments.removeByPost(postId);
            posts.delete(postId);
            topics.decrementReplyCount(post.topicId());
        }
        assetIds.forEach(assets::delete);
    }

    /** Pone (o cambia) la reacción de quien pregunta; tipo desconocido ⇒ 422. Devuelve el mensaje con los recuentos nuevos. */
    @Transactional
    public PostView react(UUID courseId, UUID postId, String kind) {
        ForumAccess.Ctx ctx = access.requireWrite(courseId);
        PostStore.Row post = visible(ctx, postId, true);
        if (post.deleted()) throw notFound();
        if (kind == null || !ForumViews.REACTION_KINDS.contains(kind)) throw new DomainException(ErrorCode.VALIDATION);
        reactions.upsert(postId, ctx.userId(), kind);
        return views.post(ctx, post);
    }

    /** Quita la reacción de quien pregunta; idempotente. */
    @Transactional
    public void unreact(UUID courseId, UUID postId) {
        ForumAccess.Ctx ctx = access.requireWrite(courseId);
        PostStore.Row post = visible(ctx, postId, true);
        reactions.delete(post.id(), ctx.userId());
    }

    private PostStore.Row visible(ForumAccess.Ctx ctx, UUID postId, boolean keyShare) {
        PostStore.Row post = posts.findInSpace(ctx.space().id(), postId, keyShare).orElseThrow(ForumPostService::notFound);
        if (!ForumViews.canSeeContent(ctx, post.authorId(), post.hidden(), post.deleted())) throw notFound();
        return post;
    }

    /** Bloquea el tema (como responder y cerrar) y vuelve a leer el mensaje con el tema ya quieto; desaparecido ⇒ 404. */
    private PostStore.Row lockTopicAndReload(ForumAccess.Ctx ctx, PostStore.Row post) {
        topics.findForUpdate(ctx.space().id(), post.topicId(), ctx.userId()).orElseThrow(ForumPostService::notFound);
        PostStore.Row fresh = posts.findInSpace(ctx.space().id(), post.id(), false).orElseThrow(ForumPostService::notFound);
        if (fresh.deleted()) throw notFound();
        return fresh;
    }

    private static DomainException notFound() { return new DomainException(ErrorCode.NOT_FOUND); }
}
