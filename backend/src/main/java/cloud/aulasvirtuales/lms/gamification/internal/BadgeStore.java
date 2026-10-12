package cloud.aulasvirtuales.lms.gamification.internal;

import cloud.aulasvirtuales.lms.gamification.BadgeCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Insignias ({@code badge_award}) y marcas de actividad ({@code activity_mark}), ambas con RLS forzada (V20). Cada método corre en
 * la transacción en curso, que es obligatoria: la que lleva {@code app.tenant_id} a la conexión y la que retiene el bloqueo
 * asesor del usuario. {@code tenant_id} sale de {@link TenantContext}, como en el resto de stores; la política
 * {@code WITH CHECK} rechaza cualquier desajuste con la conexión.
 */
@Component
class BadgeStore {

    private final JdbcClient jdbc;

    BadgeStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /**
     * Serializa, hasta el final de la transacción, el otorgamiento de un mismo usuario: dos transacciones que registran a la vez
     * su 4.ª y 5.ª marca a tiempo no pueden contar 4 cada una (Review Focus 3).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void lockUser(UUID userId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('badge:' || :user, 0))").param("user", userId.toString()).query().singleRow();
    }

    /** Concede la insignia; {@code true} solo si la fila se insertó ahora (idempotente por {@code UNIQUE (user_id, badge_code)}). */
    @Transactional(propagation = Propagation.MANDATORY)
    boolean insertAward(UUID userId, BadgeCode code, UUID courseId, UUID spaceId) {
        return jdbc.sql("""
                INSERT INTO badge_award (tenant_id, user_id, badge_code, course_id, space_id)
                VALUES (:tenant, :user, :code, :course, :space)
                ON CONFLICT (user_id, badge_code) DO NOTHING""")
                .param("tenant", TenantContext.require()).param("user", userId).param("code", code.name())
                .param("course", courseId).param("space", spaceId).update() == 1;
    }

    /**
     * Registra la primera participación en la actividad; si ya había marca no cambia nada ({@code on_time} lo fija el primer
     * mensaje). {@code at} es el momento del otorgamiento (el evento no trae el {@code created_at} del mensaje): con la cola puede
     * ir unos instantes por detrás; es informativo y ninguna regla lo usa.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void insertMark(UUID userId, UUID spaceId, boolean onTime, Instant at) {
        jdbc.sql("""
                INSERT INTO activity_mark (tenant_id, user_id, space_id, on_time, first_post_at)
                VALUES (:tenant, :user, :space, :onTime, :at)
                ON CONFLICT (user_id, space_id) DO NOTHING""")
                .param("tenant", TenantContext.require()).param("user", userId).param("space", spaceId).param("onTime", onTime)
                .param("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC)).update();
    }

    /** Actividades en las que el primer mensaje del usuario fue a tiempo. */
    @Transactional(propagation = Propagation.MANDATORY)
    int countOnTimeMarks(UUID userId) {
        return jdbc.sql("SELECT count(*) FROM activity_mark WHERE user_id = :user AND on_time").param("user", userId)
                .query(Integer.class).single();
    }

    /** Insignias de una persona y sus marcas a tiempo, en UNA consulta; sin insignias devuelve igualmente el contador. */
    @Transactional(readOnly = true)
    Own own(UUID userId) {
        Map<BadgeCode, Instant> earned = new EnumMap<>(BadgeCode.class);
        int[] onTime = {0};
        jdbc.sql("""
                SELECT (SELECT count(*) FROM activity_mark WHERE user_id = :user AND on_time)::int AS on_time,
                       a.badge_code, a.awarded_at
                  FROM (SELECT 1) one
                  LEFT JOIN badge_award a ON a.user_id = :user""").param("user", userId)
                .query((rs, n) -> {
                    onTime[0] = rs.getInt("on_time");
                    String code = rs.getString("badge_code");
                    if (code != null) earned.put(BadgeCode.valueOf(code), rs.getObject("awarded_at", OffsetDateTime.class).toInstant());
                    return n;
                }).list();
        return new Own(earned, onTime[0]);
    }

    /** Lo que ve una persona de sí misma: cuándo ganó cada insignia y cuántas actividades llevó a tiempo. */
    record Own(Map<BadgeCode, Instant> earned, int onTimeMarks) { }

    /** Códigos de insignia por usuario, solo para {@code userIds}, en UNA consulta; quien no tiene ninguna no aparece. */
    @Transactional(readOnly = true)
    Map<UUID, List<BadgeCode>> codesOf(Collection<UUID> userIds) {
        Map<UUID, List<BadgeCode>> out = new HashMap<>();
        if (userIds.isEmpty()) return out;
        jdbc.sql("SELECT user_id, badge_code FROM badge_award WHERE user_id IN (:users)").param("users", userIds)
                .query((rs, n) -> {
                    out.computeIfAbsent(rs.getObject("user_id", UUID.class), k -> new ArrayList<>())
                            .add(BadgeCode.valueOf(rs.getString("badge_code")));
                    return n;
                }).list();
        return out;
    }
}
