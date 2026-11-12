package cloud.aulasvirtuales.lms.enrollment.internal;

import cloud.aulasvirtuales.lms.enrollment.CohortRef;
import cloud.aulasvirtuales.lms.enrollment.Cohorts;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Implementación JDBC de {@link Cohorts}: SQL directo sobre {@code cohort} y {@code cohort_member}; la RLS acota la institución. */
@Component
@Transactional(readOnly = true)
class CohortQueries implements Cohorts {
    private final JdbcClient jdbc;

    CohortQueries(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    @Override
    public Optional<CohortRef> find(UUID cohortId) {
        return jdbc.sql("SELECT id, name FROM cohort WHERE id = :id").param("id", cohortId)
                .query((rs, n) -> new CohortRef(rs.getObject("id", UUID.class), rs.getString("name"))).optional();
    }

    @Override
    public List<CohortRef> all() {
        return jdbc.sql("SELECT id, name FROM cohort ORDER BY lower(name), name, id")
                .query((rs, n) -> new CohortRef(rs.getObject("id", UUID.class), rs.getString("name"))).list();
    }

    @Override
    public List<CohortRef> withAnyMember(Collection<UUID> userIds) {
        if (userIds.isEmpty()) return List.of();
        return jdbc.sql("""
                SELECT c.id, c.name FROM cohort c
                WHERE EXISTS (SELECT 1 FROM cohort_member m WHERE m.cohort_id = c.id AND m.user_id IN (:users))
                ORDER BY lower(c.name), c.name, c.id""")
                .param("users", List.copyOf(userIds))
                .query((rs, n) -> new CohortRef(rs.getObject("id", UUID.class), rs.getString("name"))).list();
    }

    @Override
    public Set<UUID> cohortIdsOf(UUID userId) {
        return new LinkedHashSet<>(jdbc.sql("SELECT cohort_id FROM cohort_member WHERE user_id = :user")
                .param("user", userId).query(UUID.class).list());
    }

    @Override
    public Map<UUID, Set<UUID>> cohortIdsByUser(Collection<UUID> userIds) {
        if (userIds.isEmpty()) return Map.of();
        Map<UUID, Set<UUID>> out = new HashMap<>();
        jdbc.sql("SELECT user_id, cohort_id FROM cohort_member WHERE user_id IN (:users)").param("users", List.copyOf(userIds))
                .query(rs -> { out.computeIfAbsent(rs.getObject("user_id", UUID.class), k -> new LinkedHashSet<>()).add(rs.getObject("cohort_id", UUID.class)); });
        return out;
    }

    @Override
    public List<UUID> memberIds(UUID cohortId) {
        return jdbc.sql("SELECT user_id FROM cohort_member WHERE cohort_id = :cohort ORDER BY added_at, user_id")
                .param("cohort", cohortId).query(UUID.class).list();
    }

    @Override
    public Map<UUID, String> names(Collection<UUID> cohortIds) {
        if (cohortIds.isEmpty()) return Map.of();
        return jdbc.sql("SELECT id, name FROM cohort WHERE id IN (:ids)").param("ids", List.copyOf(cohortIds))
                .query((rs, n) -> new CohortRef(rs.getObject("id", UUID.class), rs.getString("name"))).list().stream()
                .collect(Collectors.toMap(CohortRef::id, CohortRef::name));
    }
}
