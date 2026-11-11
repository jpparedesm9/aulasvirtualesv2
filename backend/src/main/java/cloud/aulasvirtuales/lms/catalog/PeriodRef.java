package cloud.aulasvirtuales.lms.catalog;

import java.util.UUID;

/** Vista pública de un periodo académico: lo que otros módulos pueden saber de él. */
public record PeriodRef(UUID id, String name, String status) {
    public boolean closed() { return "CLOSED".equals(status); }
}
