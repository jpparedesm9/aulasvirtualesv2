package cloud.aulasvirtuales.lms.forum.internal.web;

import cloud.aulasvirtuales.lms.forum.internal.VideoComments;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/** Cuerpos de las peticiones del foro. La validación (categoría, título, Markdown, adjuntos) vive en el servicio: 422. */
public final class ForumRequests {

    private ForumRequests() { }

    /**
     * {@code category}: ANNOUNCEMENTS, QUESTIONS, INTRODUCTIONS o GENERAL; {@code attachmentIds} opcional (hasta 5). En un espacio
     * {@code VIDEO} solo {@code body} y {@code videoSecond}. {@code videoSecond} llega sin tipar ({@code Object}) para que un texto,
     * decimal o booleano sea 422 del servicio y no una coerción de Jackson ni un 400 ({@link VideoComments#secondOf}).
     */
    public record CreateTopic(String category, String title, String body, List<UUID> attachmentIds, Object videoSecond) {

        /** El segundo como entero, nulo si no vino; cualquier otro tipo JSON ⇒ 422. */
        public Integer second() { return VideoComments.secondOf(videoSecond); }
    }

    /** {@code parentId}: el mensaje raíz del tema o una respuesta de nivel 1 del mismo tema. */
    public record Reply(UUID parentId, String body, List<UUID> attachmentIds) { }

    /** Nuevo cuerpo Markdown del mensaje. */
    public record EditPost(String body) { }

    /** {@code kind}: LIKE, HELPED o CELEBRATE. */
    public record SetReaction(String kind) { }

    /** El mensaje (respuesta del tema) que se acepta. */
    public record AcceptAnswer(UUID postId) { }

    /** Motivo del reporte: obligatorio, hasta 500 caracteres. */
    public record Report(String reason) { }

    /** {@code resolution}: DISMISSED (se conserva el mensaje) o HIDDEN (se oculta). */
    public record ResolveReport(String resolution) { }

    /** Ticket de subida de un adjunto; tipos y tope los valida el módulo de almacenamiento. */
    public record RequestAttachmentUpload(@NotBlank(message = "{validation.required}") @Size(max = 255) String filename,
                                          @NotBlank(message = "{validation.required}") @Size(max = 255) String contentType,
                                          @Min(1) long sizeBytes) { }
}
