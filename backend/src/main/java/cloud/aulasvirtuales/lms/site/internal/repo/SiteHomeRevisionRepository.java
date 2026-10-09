package cloud.aulasvirtuales.lms.site.internal.repo;

import cloud.aulasvirtuales.lms.site.internal.domain.SiteHomeRevision;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/**
 * Historial de la portada. Se ordena por fecha de creación (más reciente primero) y no por {@code version}: restaurar un respaldo
 * devuelve los números de versión atrás pero conserva el historial. Los listados no cargan {@code content}.
 */
public interface SiteHomeRevisionRepository extends JpaRepository<SiteHomeRevision, UUID> {

    /** Fila del listado, sin el contenido. */
    interface Summary {
        UUID getId();
        int getVersion();
        String getNote();
        Instant getCreatedAt();
        UUID getCreatedBy();
    }

    @Query("select r.id as id, r.version as version, r.note as note, r.createdAt as createdAt, r.createdBy as createdBy "
            + "from SiteHomeRevision r order by r.createdAt desc, r.id desc")
    List<Summary> summariesNewestFirst();

    @Query("select r.id from SiteHomeRevision r order by r.createdAt desc, r.id desc")
    List<UUID> idsNewestFirst();
}
