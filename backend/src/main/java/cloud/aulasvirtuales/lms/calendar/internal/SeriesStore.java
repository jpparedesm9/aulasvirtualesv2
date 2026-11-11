package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.internal.Recurrence.Freq;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Filas de `event_series` (la regla de una serie). La RLS acota al tenant actual. */
@Component
public class SeriesStore {
    /**
     * {@code startDate}: día local del ancla de la regla, desde el que cuentan sus huecos (y {@code count}). {@code cohortId}: la cohorte a la
     * que se limita (nula = todo el ámbito) y {@code groupId} el paralelo (a lo sumo uno de los dos); se copian a cada ocurrencia nueva.
     */
    public record SeriesRow(UUID id, UUID courseId, Recurrence rule, String timezone, LocalDate startDate, Set<LocalDate> excludedDates, UUID createdBy,
                            UUID cohortId, UUID groupId) { }

    private static final String SELECT = "SELECT id, course_id, freq, interval_n, weekdays, until_date, occurrence_count, timezone, start_date, excluded_dates, created_by, cohort_id, group_id FROM event_series";
    private final JdbcClient jdbc;
    public SeriesStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    @Transactional
    public UUID insert(UUID courseId, Recurrence rule, String timezone, LocalDate startDate, UUID createdBy, UUID cohortId,
                       UUID groupId) {
        return jdbc.sql("""
                INSERT INTO event_series (tenant_id, course_id, freq, interval_n, weekdays, until_date, occurrence_count, timezone, start_date, created_by,
                                          cohort_id, group_id)
                VALUES (:tenant, :course, :freq, :interval, :weekdays, :until, :count, :tz, :start, :by, :cohort, :group) RETURNING id""")
                .param("tenant", TenantContext.require()).param("course", courseId).param("freq", rule.freq().name())
                .param("interval", rule.interval()).param("weekdays", Recurrence.mask(rule.weekdays())).param("until", rule.until())
                .param("count", rule.count()).param("tz", timezone).param("start", startDate).param("by", createdBy).param("cohort", cohortId)
                .param("group", groupId)
                .query(UUID.class).single();
    }

    @Transactional(readOnly = true)
    public Optional<SeriesRow> find(UUID id) { return jdbc.sql(SELECT + " WHERE id = :id").param("id", id).query(SeriesStore::map).optional(); }

    /** Bloquea la serie hasta el fin de la transacción: dos ediciones de toda la serie no se pisan ni duplican ocurrencias. */
    @Transactional
    public Optional<SeriesRow> lockForUpdate(UUID id) { return jdbc.sql(SELECT + " WHERE id = :id FOR UPDATE").param("id", id).query(SeriesStore::map).optional(); }

    @Transactional
    public void updateRule(UUID id, Recurrence rule, String timezone, LocalDate startDate) {
        jdbc.sql("""
                UPDATE event_series SET freq = :freq, interval_n = :interval, weekdays = :weekdays, until_date = :until,
                       occurrence_count = :count, timezone = :tz, start_date = :start, updated_at = now() WHERE id = :id""")
                .param("id", id).param("freq", rule.freq().name()).param("interval", rule.interval()).param("weekdays", Recurrence.mask(rule.weekdays()))
                .param("until", rule.until()).param("count", rule.count()).param("tz", timezone).param("start", startDate).update();
    }

    @Transactional
    public void setAudience(UUID id, UUID cohortId, UUID groupId) {
        jdbc.sql("UPDATE event_series SET cohort_id = :c, group_id = :g, updated_at = now() WHERE id = :id")
                .param("id", id).param("c", cohortId).param("g", groupId).update();
    }

    @Transactional
    public void addExcluded(UUID id, LocalDate day) {
        jdbc.sql("UPDATE event_series SET excluded_dates = array_append(excluded_dates, :d), updated_at = now() WHERE id = :id AND NOT (:d = ANY(excluded_dates))")
                .param("id", id).param("d", day).update();
    }

    @Transactional
    public void endAt(UUID id, LocalDate until) {
        jdbc.sql("UPDATE event_series SET until_date = :u, occurrence_count = NULL, updated_at = now() WHERE id = :id").param("id", id).param("u", until).update();
    }

    @Transactional
    public boolean delete(UUID id) { return jdbc.sql("DELETE FROM event_series WHERE id = :id").param("id", id).update() == 1; }

    private static SeriesRow map(ResultSet rs, int i) throws SQLException {
        Integer weekdays = rs.getObject("weekdays") == null ? null : rs.getInt("weekdays");
        Integer count = rs.getObject("occurrence_count") == null ? null : rs.getInt("occurrence_count");
        var rule = new Recurrence(Freq.valueOf(rs.getString("freq")), rs.getInt("interval_n"), Recurrence.fromMask(weekdays),
                rs.getObject("until_date", LocalDate.class), count);
        Array arr = rs.getArray("excluded_dates");
        Set<LocalDate> excluded = new LinkedHashSet<>();
        if (arr != null) for (Object o : (Object[]) arr.getArray()) excluded.add(((java.sql.Date) o).toLocalDate());
        return new SeriesRow(rs.getObject("id", UUID.class), rs.getObject("course_id", UUID.class), rule, rs.getString("timezone"),
                rs.getObject("start_date", LocalDate.class), excluded, rs.getObject("created_by", UUID.class), rs.getObject("cohort_id", UUID.class),
                rs.getObject("group_id", UUID.class));
    }
}
