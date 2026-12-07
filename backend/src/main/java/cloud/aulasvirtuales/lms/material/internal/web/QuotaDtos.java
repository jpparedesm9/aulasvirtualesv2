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

    /**
     * {@code provider}: the institution's own meeting provider ({@code REALTIMEKIT} or {@code NEXORA}); null or absent = the platform's.
     * Like the quota PUT it replaces the whole state: a client that sends only {@code enabled} clears the assignment.
     */
    public record MeetingsUpdate(boolean enabled, String provider) { }

    /** {@code provider}: what was assigned (null = the platform's); {@code effectiveProvider}: the one new meetings really use. */
    public record MeetingsDto(UUID tenantId, boolean enabled, String provider, String effectiveProvider) { }

    /** Proveedor de vídeo asignado a la institución. Nulo = defecto de la plataforma; YOUTUBE se rechaza (422). Un cuerpo vacío {} equivale a nulo (defecto de la plataforma). */
    public record VideoProviderUpdate(MediaProvider videoProvider) { }

    /**
     * {@code videoProvider}: lo asignado (nulo = defecto). {@code effectiveProvider}: destino real de los vídeos nuevos (spec §3.2).
     * {@code s3MaxVideoBytes} / {@code videoServiceMaxVideoBytes}: tope por vídeo en cada destino.
     */
    public record VideoProviderDto(UUID tenantId, MediaProvider videoProvider, MediaProvider effectiveProvider, boolean bunnyConfigured,
                                   boolean videoServiceConfigured, long s3MaxVideoBytes, long videoServiceMaxVideoBytes) { }
}
