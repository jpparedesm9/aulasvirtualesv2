package cloud.aulasvirtuales.lms.forum;

import java.util.UUID;

/**
 * Class: AnswerAccepted
 *
 * Evento que se publica (en la misma transacción) cuando una respuesta pasa a ser la aceptada de su tema. No se publica si la respuesta ya
 * lo estaba, si su autor ya no existe ni si su autor puede moderar el foro del curso (quien modera no recibe estos eventos).
 */
public record AnswerAccepted(UUID authorId, UUID accepterId, UUID courseId, UUID spaceId, UUID postId) { }
