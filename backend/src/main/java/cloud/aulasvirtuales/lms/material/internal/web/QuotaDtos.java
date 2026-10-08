package cloud.aulasvirtuales.lms.material.internal.web;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;

/** DTO de la API de plataforma. La fase 2 añade los campos de vídeo al final de cada record. */
public final class QuotaDtos {
    private QuotaDtos() { }

    static final long MAX_BYTES = 1L << 50;

    public record QuotaDefaultsDto(@NotNull @Positive @Max(MAX_BYTES) Long fileBytesLimit, @NotNull @Positive @Max(MAX_BYTES) Long maxFileBytes) { }

    /** Nulo = usar el valor por defecto de plataforma. */
    public record TenantQuotaUpdate(@Positive @Max(MAX_BYTES) Long fileBytesLimit, @Positive @Max(MAX_BYTES) Long maxFileBytes) { }

    public record TenantQuotaDto(UUID tenantId, Long fileBytesLimit, Long maxFileBytes, long effectiveFileBytesLimit,
                                 long effectiveMaxFileBytes, long fileBytesUsed) { }
}
