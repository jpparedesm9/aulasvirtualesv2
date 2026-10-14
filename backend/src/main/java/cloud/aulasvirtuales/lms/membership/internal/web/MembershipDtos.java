package cloud.aulasvirtuales.lms.membership.internal.web;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Contrato HTTP de membresías (spec B §4). Las tareas siguientes añaden aquí sus records. */
public final class MembershipDtos {
    private MembershipDtos() { }

    public record OfferUpdate(@NotNull Boolean enabled, @NotNull @Min(0) @Max(100_000) Integer priceCents, @Size(max = 80) String title,
                              @Size(max = 600) String benefits) { }
}
