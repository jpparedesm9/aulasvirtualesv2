package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;

/**
 * Política de participación de una actividad (spec §6) en lo que toca a abrir temas. {@code ownTopics} son los temas vivos no
 * semilla de quien intenta crear uno en el espacio (solo se calcula para quien no modera). {@code RESPOND_FIRST} solo restringe
 * aquí la creación de temas; su filtro de lectura es {@link RespondFirstFilter}.
 */
interface SpacePolicy {

    /** Lanza si {@code ctx.userId()} no puede abrir un tema nuevo en la actividad. */
    void checkCreateTopic(ForumAccess.Ctx ctx, ActivityStore.Row activity, long ownTopics);

    /** Sin restricción (también el muro, que no tiene actividad). */
    record Open() implements SpacePolicy {
        @Override public void checkCreateTopic(ForumAccess.Ctx ctx, ActivityStore.Row activity, long ownTopics) { }
    }

    /** Solo moderadores abren temas: los estudiantes responden al tema semilla (403). */
    record SingleDebate() implements SpacePolicy {
        @Override public void checkCreateTopic(ForumAccess.Ctx ctx, ActivityStore.Row activity, long ownTopics) {
            if (!ctx.canModerate()) throw new DomainException(ErrorCode.FORBIDDEN);
        }
    }

    /** Un tema vivo por estudiante; el segundo es 409 {@code FORUM_POLICY}. Quien modera no tiene tope. */
    record OnePerStudent() implements SpacePolicy {
        @Override public void checkCreateTopic(ForumAccess.Ctx ctx, ActivityStore.Row activity, long ownTopics) {
            if (!ctx.canModerate() && ownTopics >= 1) throw new DomainException(ErrorCode.FORUM_POLICY);
        }
    }

    /** Como {@link SingleDebate} para crear temas (el estudiante responde a la consigna). */
    record RespondFirst() implements SpacePolicy {
        @Override public void checkCreateTopic(ForumAccess.Ctx ctx, ActivityStore.Row activity, long ownTopics) {
            if (!ctx.canModerate()) throw new DomainException(ErrorCode.FORBIDDEN);
        }
    }
}
