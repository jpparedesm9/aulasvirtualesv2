package cloud.aulasvirtuales.lms.material;

import cloud.aulasvirtuales.lms.media.MediaProvider;

/**
 * Uso y límites efectivos de la institución (bytes): archivos (R2) y vídeo (una sola cuota para S3 y Bunny). {@code videoProvider} es
 * el destino de los vídeos nuevos; con S3, {@code maxVideoBytes} ya está acotado por el tope técnico de un PUT (1 GiB por defecto).
 */
public record QuotaView(long fileBytesUsed, long fileBytesLimit, long maxFileBytes,
                        long videoBytesUsed, long videoBytesLimit, long maxVideoBytes, MediaProvider videoProvider) { }
