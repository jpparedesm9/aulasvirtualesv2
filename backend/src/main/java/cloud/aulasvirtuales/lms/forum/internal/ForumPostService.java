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
 * ({@link ForumAccess}); el mensaje se busca en el espacio resuelto (el muro con {@code courseId}, o el {@link SpaceRef} pedido),
 * así que uno de otro curso o de otro espacio es 404. Un mensaje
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
    private final RespondFirstFilter readFilter;

    ForumPostService(ForumAccess access, TopicStore topics, PostStore posts, AttachmentStore attachments, ReactionStore reactions,
                     ForumViews views, Assets assets, RespondFirstFilter readFilter) {
        this.access = access;
        this.topics = topics;
        this.posts = posts;
        this.attachments = attachments;
        this.reactions = reactions;
        this.views = views;
        this.assets = assets;
        this.readFilter = readFilter;
    }

    /** Edita el cuerpo (solo su autor); fuera de la ventana solo mientras no tenga respuestas. Vuelve a validar el Markdown. */
    @Transactional
    public PostView edit(UUID courseId, UUID postId, String body) {
        return edit(SpaceRef.wall(courseId), postId, body);
    }

    @Transactional
    public PostView edit(SpaceRef space, UUID postId, String body) {
        ForumAccess.Ctx ctx = access.requireWrite(space);
        RespondFirstFilter.Scope scope = readFilter.visibleTo(ctx);
        PostStore.Row post = visible(ctx, scope, postId, false);
        if (post.deleted()) throw notFound();
        if (!ForumViews.isAuthor(ctx, post)) throw new DomainException(ErrorCode.FORBIDDEN);
        String clean = ForumMarkdownValidator.requireBody(body);
        post = lockTopicAndReload(ctx, scope, post);   // una respuesta simultánea o un borrado no se cuelan entre la regla y el cambio
        if (!views.canEdit(ctx, post, Instant.now())) throw new DomainException(ErrorCode.FORBIDDEN);
        posts.updateBody(postId, clean);
        return views.post(ctx, posts.find(post.topicId(), postId, scope).orElseThrow(), scope);
    }

    /**
     * Borra el mensaje (su autor o un moderador). Con respuestas queda una lápida; sin ellas desaparece y baja el recuento del
     * tema; el mensaje raíz se lleva el tema entero. Los assets de los adjuntos retirados se borran en la misma transacción.
     * La consigna de una actividad (raíz del tema semilla) no se borra: 409 {@code FORUM_POLICY} (se quita borrando el ítem).
     */
    @Transactional
    public void delete(UUID courseId, UUID postId) {
        delete(SpaceRef.wall(courseId), postId);
    }

    @Transactional
    public void delete(SpaceRef space, UUID postId) {
        ForumAccess.Ctx ctx = access.requireView(space);
        RespondFirstFilter.Scope scope = readFilter.visibleTo(ctx);
        PostStore.Row post = visible(ctx, scope, postId, false);
        if (post.deleted()) throw notFound();
        if (!ctx.canModerate()) {   // el autor necesita poder escribir (y no borra lo oculto: es la evidencia); cualquier otro, nada
            if (!ForumViews.isAuthor(ctx, post) || !ctx.canPost() || post.hidden()) throw new DomainException(ErrorCode.FORBIDDEN);
            ForumAccess.requireWritable(ctx);   // quien modera retira también en un espacio (o un curso) de solo lectura
        }
        post = lockTopicAndReload(ctx, scope, post);   // ocultar también bloquea el tema: no se cuela entre la regla y el borrado
        if (post.seedRoot()) throw new DomainException(ErrorCode.FORUM_POLICY);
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
        return react(SpaceRef.wall(courseId), postId, kind);
    }

    @Transactional
    public PostView react(SpaceRef space, UUID postId, String kind) {
        ForumAccess.Ctx ctx = access.requireWrite(space);
        RespondFirstFilter.Scope scope = readFilter.visibleTo(ctx);
        PostStore.Row post = visible(ctx, scope, postId, true);
        if (post.deleted()) throw notFound();
        if (kind == null || !ForumViews.REACTION_KINDS.contains(kind)) throw new DomainException(ErrorCode.VALIDATION);
        reactions.upsert(postId, ctx.userId(), kind);
        return views.post(ctx, post, scope);
    }

    /** Quita la reacción de quien pregunta; idempotente. */
    @Transactional
    public void unreact(UUID courseId, UUID postId) {
        unreact(SpaceRef.wall(courseId), postId);
    }

    @Transactional
    public void unreact(SpaceRef space, UUID postId) {
        ForumAccess.Ctx ctx = access.requireWrite(space);
        PostStore.Row post = visible(ctx, readFilter.visibleTo(ctx), postId, true);
        reactions.delete(post.id(), ctx.userId());
    }

    /** El mensaje del espacio si {@code scope} lo ve y su contenido no está vetado a quien pregunta; si no, 404 (como uno inexistente). */
    private PostStore.Row visible(ForumAccess.Ctx ctx, RespondFirstFilter.Scope scope, UUID postId, boolean keyShare) {
        PostStore.Row post = posts.findInSpace(ctx.space().id(), postId, keyShare, scope).orElseThrow(ForumPostService::notFound);
        if (!ForumViews.canSeeContent(ctx, post.authorId(), post.hidden(), post.deleted())) throw notFound();
        return post;
    }

    /** Bloquea el tema (como responder y cerrar) y vuelve a leer el mensaje con el tema ya quieto; desaparecido ⇒ 404. */
    private PostStore.Row lockTopicAndReload(ForumAccess.Ctx ctx, RespondFirstFilter.Scope scope, PostStore.Row post) {
        topics.findForUpdate(ctx.space().id(), post.topicId(), scope).orElseThrow(ForumPostService::notFound);
        PostStore.Row fresh = posts.findInSpace(ctx.space().id(), post.id(), false, scope).orElseThrow(ForumPostService::notFound);
        if (fresh.deleted()) throw notFound();
        return fresh;
    }

    private static DomainException notFound() { return new DomainException(ErrorCode.NOT_FOUND); }
}
