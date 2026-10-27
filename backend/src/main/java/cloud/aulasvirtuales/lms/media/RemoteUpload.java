package cloud.aulasvirtuales.lms.media;

import java.time.Instant;

/**
 * Vídeo ya creado en el servicio de vídeo y aún sin registrar (o descartado): {@code externalId} es su id remoto ({@code vid_…}),
 * {@code grant} el permiso de subida y {@code reservationExpiresAt} el fin de la reserva (24 h, distinta de la caducidad de la URL).
 */
public record RemoteUpload(String externalId, UploadGrant grant, Instant reservationExpiresAt) { }
