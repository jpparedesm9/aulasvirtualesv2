package cloud.aulasvirtuales.lms.material;

/** Uso y límites efectivos de archivos de la institución (bytes). La fase 2 añade al final los campos de vídeo. */
public record QuotaView(long fileBytesUsed, long fileBytesLimit, long maxFileBytes) { }
