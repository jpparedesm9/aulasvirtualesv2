package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Vistos buenos del instructor ({@code certificate_endorsement}, RLS forzada); corre en la transacción en curso. */
@Component
class EndorsementStore {

    /** Quién dio el visto bueno ({@code endorsedBy} nulo si esa cuenta ya no existe) y cuándo. */
    record Endorsement(UUID endorsedBy, Instant endorsedAt) { }

    private final JdbcClient jdbc;

    EndorsementStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** Quiénes tienen el visto bueno en el curso, en una sola consulta. */
    @Transactional(readOnly = true)
    Set<UUID> endorsedUserIds(UUID courseId) {
        return new HashSet<>(jdbc.sql("SELECT user_id FROM certificate_endorsement WHERE course_id = :course")
                .param("course", courseId).query(UUID.class).list());
    }

    /** Los vistos buenos del curso con quién y cuándo, por participante, en una sola consulta. */
    @Transactional(readOnly = true)
    Map<UUID, Endorsement> endorsements(UUID courseId) {
        Map<UUID, Endorsement> out = new HashMap<>();
        jdbc.sql("SELECT user_id, endorsed_by, endorsed_at FROM certificate_endorsement WHERE course_id = :course")
                .param("course", courseId)
                .query(rs -> {
                    out.put(rs.getObject("user_id", UUID.class),
                            new Endorsement(rs.getObject("endorsed_by", UUID.class), rs.getTimestamp("endorsed_at").toInstant()));
                });
        return out;
    }

    /** Da el visto bueno a quienes no lo tenían (los que ya lo tenían conservan quién y cuándo); devuelve cuántos lo recibieron. */
    @Transactional
    int endorse(UUID courseId, Collection<UUID> userIds, UUID by) {
        if (userIds.isEmpty()) return 0;
        return jdbc.sql("""
                INSERT INTO certificate_endorsement (tenant_id, course_id, user_id, endorsed_by, endorsed_at)
                SELECT :tenant, :course, u, :by, now() FROM unnest(CAST(:users AS uuid[])) AS u
                ON CONFLICT (course_id, user_id) DO NOTHING""")
                .param("tenant", TenantContext.require()).param("course", courseId).param("by", by)
                .param("users", userIds.toArray(UUID[]::new)).update();
    }

    /** Retira el visto bueno; devuelve a cuántos se lo quitó. */
    @Transactional
    int retract(UUID courseId, Collection<UUID> userIds) {
        if (userIds.isEmpty()) return 0;
        return jdbc.sql("DELETE FROM certificate_endorsement WHERE course_id = :course AND user_id = ANY(CAST(:users AS uuid[]))")
                .param("course", courseId).param("users", userIds.toArray(UUID[]::new)).update();
    }
}
