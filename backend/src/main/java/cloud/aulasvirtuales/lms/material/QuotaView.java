package cloud.aulasvirtuales.lms.material;

/** Uso y límites efectivos de la institución (bytes): archivos (R2) y vídeo (Bunny). */
public record QuotaView(long fileBytesUsed, long fileBytesLimit, long maxFileBytes,
                        long videoBytesUsed, long videoBytesLimit, long maxVideoBytes) { }
