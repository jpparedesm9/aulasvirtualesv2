package cloud.aulasvirtuales.lms.certificate.internal;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Vistos buenos del instructor ({@code certificate_endorsement}, RLS forzada); corre en la transacción en curso. */
@Component
class EndorsementStore {

    private final JdbcClient jdbc;

    EndorsementStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** Quiénes tienen el visto bueno en el curso, en una sola consulta. */
    @Transactional(readOnly = true)
    Set<UUID> endorsedUserIds(UUID courseId) {
        return new HashSet<>(jdbc.sql("SELECT user_id FROM certificate_endorsement WHERE course_id = :course")
                .param("course", courseId).query(UUID.class).list());
    }
}
