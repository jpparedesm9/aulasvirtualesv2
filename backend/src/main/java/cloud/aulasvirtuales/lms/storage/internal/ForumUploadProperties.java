package cloud.aulasvirtuales.lms.storage.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Tope de un adjunto de la comunidad del curso (10 MiB por defecto); el efectivo nunca supera el tope técnico de un PUT. */
@ConfigurationProperties("app.storage.forum")
public record ForumUploadProperties(@DefaultValue("10485760") long maxAttachmentBytes) { }
