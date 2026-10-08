package cloud.aulasvirtuales.lms.material.internal.web;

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
}
