package cloud.aulasvirtuales.lms.forum;

import java.util.UUID;

/**
 * Se publica (en la misma transacción) cuando una respuesta pasa a ser la aceptada de su tema. No se publica si la respuesta ya
 * lo estaba ni si su autor ya no existe.
 */
public record AnswerAccepted(UUID authorId, UUID accepterId, UUID courseId, UUID spaceId, UUID postId) { }
