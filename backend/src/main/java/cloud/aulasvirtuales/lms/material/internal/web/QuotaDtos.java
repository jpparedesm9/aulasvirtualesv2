package cloud.aulasvirtuales.lms.material.internal.web;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;

/** DTO de la API de plataforma (archivos de la fase 1 + vídeo de la fase 2, al final de cada record). */
public final class QuotaDtos {
    private QuotaDtos() { }

    static final long MAX_BYTES = 1L << 50;

    /** En el PUT, los campos de vídeo ausentes no cambian (los clientes de la fase 1 solo envían los de archivos). */
    public record QuotaDefaultsDto(@NotNull @Positive @Max(MAX_BYTES) Long fileBytesLimit, @NotNull @Positive @Max(MAX_BYTES) Long maxFileBytes,
                                   @Positive @Max(MAX_BYTES) Long videoBytesLimit, @Positive @Max(MAX_BYTES) Long maxVideoBytes) { }

    /**
     * Reemplaza las cuatro cuotas de la institución: nulo, o ausente, = usar el valor por defecto de plataforma, es decir,
     * borra ese override. Un cliente que solo envíe los campos de archivos borra también el override de vídeo.
     */
    public record TenantQuotaUpdate(@Positive @Max(MAX_BYTES) Long fileBytesLimit, @Positive @Max(MAX_BYTES) Long maxFileBytes,
                                    @Positive @Max(MAX_BYTES) Long videoBytesLimit, @Positive @Max(MAX_BYTES) Long maxVideoBytes) { }

    public record TenantQuotaDto(UUID tenantId, Long fileBytesLimit, Long maxFileBytes, long effectiveFileBytesLimit,
                                 long effectiveMaxFileBytes, long fileBytesUsed,
                                 Long videoBytesLimit, Long maxVideoBytes, long effectiveVideoBytesLimit,
                                 long effectiveMaxVideoBytes, long videoBytesUsed) { }

    /** Permiso de Bunny de una institución (ADR-0028). Obligatorio: un PUT vacío no apaga nada por accidente. */
    public record VideoProviderUpdate(@NotNull Boolean bunnyEnabled) { }

    /** {@code videoProvider}: destino real de los vídeos nuevos (BUNNY solo con permiso y Bunny configurado). {@code s3MaxVideoBytes}: tope técnico de un vídeo en S3. */
    public record VideoProviderDto(UUID tenantId, boolean bunnyEnabled, boolean bunnyConfigured, MediaProvider videoProvider, long s3MaxVideoBytes) { }
}
