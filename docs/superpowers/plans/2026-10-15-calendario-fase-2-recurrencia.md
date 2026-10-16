# Calendario fase 2 (eventos que se repiten) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Que docentes y administradores creen eventos que se repiten (diario, semanal con días, mensual) y editen o borren «solo este evento» o «todos los eventos de la serie».

**Architecture:** Tabla nueva `event_series` con la regla; cada ocurrencia es una fila normal de `event` con `series_id` y `series_date` (día local del hueco). Un generador puro (`OccurrenceGenerator`) calcula los días; `EventService` crea, desplaza o regenera filas según el alcance. Todo lo de la fase 1 (consulta por rango, recordatorio, `.ics`, enlaces, respaldo) sigue funcionando por ocurrencia. El frontend añade el bloque «Repetir», la elección de alcance y el resumen de la serie.

**Tech Stack:** Spring Boot 3.4 / Java 21 / Spring Modulith (módulo `calendar`), JdbcClient, Flyway, PostgreSQL 17 con RLS; Next.js 16 / React 19 / next-intl / TanStack Query / Vitest.

**Spec:** `docs/superpowers/specs/2026-10-15-calendario-fase-2-recurrencia-diseno.md` (aprobada el 2026-10-15). La spec de la fase 1 es `docs/superpowers/specs/2026-10-15-calendario-de-eventos-diseno.md`.

## Global Constraints

- Migración nueva: **`V33__event_series.sql`** (la última es V32). Tablas con `tenant_id`, RLS forzada, política `tenant_isolation` con `app_current_tenant()`, sin `GRANT` (default privileges, como V9+).
- Reglas: `DAILY`, `WEEKLY`, `MONTHLY`; intervalo **1–4**; semanal con días (al menos uno; el del inicio siempre cuenta); mensual el mismo día del mes, saltando los meses sin ese día.
- Fin obligatorio: `until` (día local inclusivo en la zona del evento) **o** `count`; tope **100 ocurrencias** y fin como mucho **366 días** después del inicio.
- Hora de cada ocurrencia: la misma **hora de pared** en la zona del evento (`ZonedDateTime.of(date, time, zone)`; una hora inexistente se corre hacia delante).
- Alcances: `scope=THIS` (por defecto) y `scope=ALL`. Sin `FOLLOWING`.
- «Futura» = `starts_at >= ahora` (`CalendarClock.now()`); la que ya empezó cuenta como pasada.
- Errores nuevos 422: `EVENT_RECURRENCE_INVALID` (`error.event.recurrence-invalid`) y `EVENT_SCOPE_INVALID` (`error.event.scope-invalid`), con mensaje en `messages.properties` y `messages_en.properties`.
- Avisos: crear una serie avisa **una vez**; borrar toda la serie avisa **una vez**; editar no avisa; el recordatorio sigue por ocurrencia.
- Commits en español, terminados en la línea `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Backend: `cd backend && ./mvnw -q test -Dtest=<Clase>` (Testcontainers; con `-q`, sin salida = verde; mirar `target/surefire-reports/*.txt`). La conexión de Flyway en pruebas es **superusuario y se salta la RLS**: todo `count(*)` con ella filtra por `tenant_id`.
- Frontend: `cd frontend && export PATH="$HOME/.nvm/versions/node/v24.14.0/bin:$PATH"`; pruebas `npx vitest run <ruta>`, `npx tsc --noEmit -p .`, `npm run lint`, `npm run build` (debe acabar en `✔ Presupuesto OK`; `/tenant/courses/[id]` tiene excepción de 325 KB).
- Nunca `git stash` a secas; no tocar otros worktrees.
- Pruebas intermitentes conocidas, ajenas a esta rama: `LedgerServiceTest`, `MemberLifecycleTest.aRefund…`, `MailDispatcherTest.closeWaits…`, `BillingReconcilerTest`.

## Review Focus

1. **Serie que cruza un cambio de horario de verano** (semanal a las 18:00 en `America/New_York` del 2027-03-07 al 2027-03-21): todas a las 18:00 de pared; el instante UTC cambia una hora. → prueba en Task 2.
2. **Mensual desde el día 31** (2027-01-31, `count` 4): ocurre 31-ene, 31-mar, 31-may, 31-jul; febrero, abril y junio se saltan. → prueba en Task 2.
3. **Borrar «solo este» y luego cambiar la regla de toda la serie** no resucita el día borrado. → prueba en Task 6 (necesita el borrado con alcance).
4. **Editar «todos» no toca ocurrencias pasadas ni desprendidas** (ni sus títulos ni sus horas). → prueba en Task 5.
5. **Diaria con `until` a 200 días** supera las 100 ocurrencias ⇒ 422 sin crear ninguna fila; **semanal cuyo día de inicio no está en `weekdays`** lo incluye igualmente. → pruebas en Task 2 y Task 4.

---

### Task 1: Migración V33

**Files:**
- Create: `backend/src/main/resources/db/migration/V33__event_series.sql`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/V33MigrationTest.java`

**Interfaces:**
- Produces: tabla `event_series` y columnas `event.series_id`, `event.series_date`, `event.detached`, usadas por Task 3.

- [ ] **Step 1: Write the failing test**

```java
package cloud.aulasvirtuales.lms.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** V33: event_series con RLS forzada, CHECK de la regla y del fin, y huecos únicos por serie y día. */
class V33MigrationTest extends AbstractIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;

    /** Conexión del dueño (superusuario en pruebas: se salta la RLS) con app.tenant_id fijado: todo filtra por tenant_id. */
    private <T> T owner(UUID tenant, Function<JdbcTemplate, T> body) {
        try (var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true)) {
            var j = new JdbcTemplate(ds);
            j.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
            return body.apply(j);
        }
    }

    private UUID series(JdbcTemplate j, UUID tenant, String freq, Integer weekdays, String until, Integer count) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO event_series(id, tenant_id, freq, interval_n, weekdays, until_date, occurrence_count, timezone, created_by) "
                + "VALUES (?, ?, ?, 1, ?, ?::date, ?, 'America/Guayaquil', ?)", id, tenant, freq, weekdays, until, count, UUID.randomUUID());
        return id;
    }

    private void event(JdbcTemplate j, UUID tenant, UUID series, String day) {
        j.update("INSERT INTO event(tenant_id, title, starts_at, duration_minutes, timezone, location_kind, location_url, created_by, series_id, series_date) "
                + "VALUES (?, 'Clase', now(), 60, 'America/Guayaquil', 'ONLINE', 'https://zoom.us/j/1', ?, ?, ?::date)", tenant, UUID.randomUUID(), series, day);
    }

    @Test
    void seriesTableHasForcedRls() {
        assertThat(jdbc.queryForObject("SELECT relforcerowsecurity FROM pg_class WHERE relname = 'event_series'", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_policies WHERE tablename = 'event_series' AND policyname = 'tenant_isolation'", Integer.class)).isEqualTo(1);
    }

    @Test
    void ruleAndEndChecks() {
        var t = fixtures.provision("v33a");
        owner(t.tenantId(), j -> {
            series(j, t.tenantId(), "WEEKLY", 0b0000101, null, 10);
            series(j, t.tenantId(), "DAILY", null, "2027-01-31", null);
            assertThatThrownBy(() -> series(j, t.tenantId(), "WEEKLY", null, null, 10)).isInstanceOf(DataIntegrityViolationException.class);       // semanal sin días
            assertThatThrownBy(() -> series(j, t.tenantId(), "DAILY", 3, null, 10)).isInstanceOf(DataIntegrityViolationException.class);           // días fuera de semanal
            assertThatThrownBy(() -> series(j, t.tenantId(), "DAILY", null, "2027-01-31", 5)).isInstanceOf(DataIntegrityViolationException.class); // ambos fines
            assertThatThrownBy(() -> series(j, t.tenantId(), "DAILY", null, null, null)).isInstanceOf(DataIntegrityViolationException.class);     // ningún fin
            assertThatThrownBy(() -> series(j, t.tenantId(), "DAILY", null, null, 101)).isInstanceOf(DataIntegrityViolationException.class);      // más de 100
            assertThatThrownBy(() -> series(j, t.tenantId(), "YEARLY", null, null, 2)).isInstanceOf(DataIntegrityViolationException.class);
            return null;
        });
    }

    @Test
    void oneOccurrencePerSeriesAndDayAndCascade() {
        var t = fixtures.provision("v33b");
        owner(t.tenantId(), j -> {
            UUID s = series(j, t.tenantId(), "DAILY", null, null, 5);
            event(j, t.tenantId(), s, "2027-01-04");
            assertThat(j.queryForObject("SELECT detached FROM event WHERE tenant_id = ? AND series_id = ?", Boolean.class, t.tenantId(), s)).isFalse();
            assertThatThrownBy(() -> event(j, t.tenantId(), s, "2027-01-04")).isInstanceOf(DataIntegrityViolationException.class);
            // series_id y series_date van juntos
            assertThatThrownBy(() -> j.update("INSERT INTO event(tenant_id, title, starts_at, duration_minutes, timezone, location_kind, location_url, created_by, series_id) "
                    + "VALUES (?, 'X', now(), 60, 'UTC', 'ONLINE', 'https://a.b', ?, ?)", t.tenantId(), UUID.randomUUID(), s)).isInstanceOf(DataIntegrityViolationException.class);
            j.update("DELETE FROM event_series WHERE id = ?", s);
            assertThat(j.queryForObject("SELECT count(*) FROM event WHERE tenant_id = ? AND series_id = ?", Integer.class, t.tenantId(), s)).isZero();
            return null;
        });
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd backend && ./mvnw -q test -Dtest=V33MigrationTest`
Expected: FAIL (`relation "event_series" does not exist`).

- [ ] **Step 3: Write the migration**

```sql
-- Calendario fase 2: eventos que se repiten (spec 2026-10-15-calendario-fase-2-recurrencia).
-- La regla vive en event_series; cada ocurrencia es una fila de event con series_id y series_date (día local del hueco en la zona de la serie).
CREATE TABLE event_series (
  id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id        uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id        uuid REFERENCES course(id) ON DELETE CASCADE,          -- NULL: serie de toda la institución
  freq             text NOT NULL CHECK (freq IN ('DAILY', 'WEEKLY', 'MONTHLY')),
  interval_n       smallint NOT NULL CHECK (interval_n BETWEEN 1 AND 4),
  weekdays         smallint CHECK (weekdays BETWEEN 1 AND 127),           -- máscara lunes=1 … domingo=64
  until_date       date,
  occurrence_count smallint CHECK (occurrence_count BETWEEN 1 AND 100),
  timezone         text NOT NULL CHECK (char_length(timezone) BETWEEN 1 AND 64),
  excluded_dates   date[] NOT NULL DEFAULT '{}',                          -- días locales borrados con «solo este»
  created_by       uuid NOT NULL,
  created_at       timestamptz NOT NULL DEFAULT now(),
  updated_at       timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT event_series_weekdays_ck CHECK ((freq = 'WEEKLY') = (weekdays IS NOT NULL)),
  CONSTRAINT event_series_end_ck CHECK ((until_date IS NULL) <> (occurrence_count IS NULL))
);
CREATE INDEX event_series_tenant_idx ON event_series (tenant_id);

ALTER TABLE event_series ENABLE ROW LEVEL SECURITY;
ALTER TABLE event_series FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON event_series
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

ALTER TABLE event ADD COLUMN series_id uuid REFERENCES event_series(id) ON DELETE CASCADE;
ALTER TABLE event ADD COLUMN series_date date;
ALTER TABLE event ADD COLUMN detached boolean NOT NULL DEFAULT false;
ALTER TABLE event ADD CONSTRAINT event_series_pair_ck CHECK ((series_id IS NULL) = (series_date IS NULL));
ALTER TABLE event ADD CONSTRAINT event_series_date_uq UNIQUE (series_id, series_date);
CREATE INDEX event_series_starts_idx ON event (series_id, starts_at) WHERE series_id IS NOT NULL;
```

- [ ] **Step 4: Run test to verify it passes**

Run: `cd backend && ./mvnw -q test -Dtest='V33MigrationTest,V32MigrationTest'`
Expected: PASS (los dos informes de surefire con `Failures: 0`).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/resources/db/migration/V33__event_series.sql backend/src/test/java/cloud/aulasvirtuales/lms/calendar/V33MigrationTest.java
git commit -m "feat(calendar): V33, tabla event_series y ocurrencias con series_id, series_date y detached

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 2: Regla de recurrencia y generador de ocurrencias (dominio puro)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/Recurrence.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/OccurrenceGenerator.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java` (junto a `EVENT_COVER_INVALID`)
- Modify: `backend/src/main/resources/messages.properties`, `backend/src/main/resources/messages_en.properties` (junto a `error.event.cover-invalid`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/OccurrenceGeneratorTest.java`

**Interfaces:**
- Produces:
  - `public record Recurrence(Freq freq, int interval, Set<DayOfWeek> weekdays, LocalDate until, Integer count)` con `public enum Freq { DAILY, WEEKLY, MONTHLY }`, `static Integer mask(Set<DayOfWeek>)`, `static Set<DayOfWeek> fromMask(Integer)`, `static Set<DayOfWeek> parseDays(List<String>)` (`"MO".."SU"`; desconocido ⇒ 422 `EVENT_RECURRENCE_INVALID`), `List<String> dayCodes()`.
  - `final class OccurrenceGenerator` con `static final int MAX_OCCURRENCES = 100; static final int MAX_DAYS = 366;`, `static List<LocalDate> dates(Recurrence r, LocalDate start, Set<LocalDate> excluded)` (valida y devuelve los días con ocurrencia, en orden, sin los excluidos) y `static Instant at(LocalDate date, LocalTime time, ZoneId zone)`.
  - `ErrorCode.EVENT_RECURRENCE_INVALID`, `ErrorCode.EVENT_SCOPE_INVALID`.

- [ ] **Step 1: Write the failing test**

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.calendar.internal.Recurrence.Freq;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class OccurrenceGeneratorTest {
    private static LocalDate d(String s) { return LocalDate.parse(s); }
    private static List<LocalDate> gen(Recurrence r, String start) { return OccurrenceGenerator.dates(r, d(start), Set.of()); }
    private static void invalid(Recurrence r, String start) {
        assertThatThrownBy(() -> gen(r, start)).isInstanceOf(DomainException.class).extracting("code").isEqualTo(ErrorCode.EVENT_RECURRENCE_INVALID);
    }

    @Test void dailyWithCount() {
        assertThat(gen(new Recurrence(Freq.DAILY, 1, Set.of(), null, 3), "2027-01-04")).containsExactly(d("2027-01-04"), d("2027-01-05"), d("2027-01-06"));
    }

    @Test void everyTwoDaysUntilInclusive() {
        assertThat(gen(new Recurrence(Freq.DAILY, 2, Set.of(), d("2027-01-08"), null), "2027-01-04"))
                .containsExactly(d("2027-01-04"), d("2027-01-06"), d("2027-01-08"));
    }

    @Test void weeklyOnTuesdayAndThursdayStartingTuesday() {
        var r = new Recurrence(Freq.WEEKLY, 1, EnumSet.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY), null, 4);
        assertThat(gen(r, "2027-01-05")).containsExactly(d("2027-01-05"), d("2027-01-07"), d("2027-01-12"), d("2027-01-14"));
    }

    @Test void weeklyAlwaysIncludesTheStartDay() {
        var r = new Recurrence(Freq.WEEKLY, 1, EnumSet.of(DayOfWeek.THURSDAY), null, 3);
        assertThat(gen(r, "2027-01-05")).containsExactly(d("2027-01-05"), d("2027-01-07"), d("2027-01-12"));   // martes de inicio + jueves
    }

    @Test void everyTwoWeeks() {
        var r = new Recurrence(Freq.WEEKLY, 2, EnumSet.of(DayOfWeek.MONDAY), null, 3);
        assertThat(gen(r, "2027-01-04")).containsExactly(d("2027-01-04"), d("2027-01-18"), d("2027-02-01"));
    }

    @Test void monthlyOnThe31stSkipsShortMonths() {
        assertThat(gen(new Recurrence(Freq.MONTHLY, 1, Set.of(), null, 4), "2027-01-31"))
                .containsExactly(d("2027-01-31"), d("2027-03-31"), d("2027-05-31"), d("2027-07-31"));
    }

    @Test void excludedDatesStillCountTowardsCount() {
        var r = new Recurrence(Freq.DAILY, 1, Set.of(), null, 3);
        assertThat(OccurrenceGenerator.dates(r, d("2027-01-04"), Set.of(d("2027-01-05")))).containsExactly(d("2027-01-04"), d("2027-01-06"));
    }

    @Test void wallTimeSurvivesDaylightSaving() {
        ZoneId ny = ZoneId.of("America/New_York");
        var r = new Recurrence(Freq.WEEKLY, 1, EnumSet.of(DayOfWeek.SUNDAY), null, 3);
        List<Instant> at = gen(r, "2027-03-07").stream().map(x -> OccurrenceGenerator.at(x, LocalTime.of(18, 0), ny)).toList();
        assertThat(at).containsExactly(Instant.parse("2027-03-07T23:00:00Z"), Instant.parse("2027-03-14T22:00:00Z"), Instant.parse("2027-03-21T22:00:00Z"));
    }

    @Test void nonexistentLocalTimeMovesForward() {
        // 2027-03-28 02:30 no existe en Madrid (salta de 02:00 a 03:00)
        assertThat(OccurrenceGenerator.at(d("2027-03-28"), LocalTime.of(2, 30), ZoneId.of("Europe/Madrid"))).isEqualTo(Instant.parse("2027-03-28T01:30:00Z"));
    }

    @Test void limits() {
        invalid(new Recurrence(Freq.DAILY, 1, Set.of(), d("2027-07-23"), null), "2027-01-04");                      // ~200 días ⇒ más de 100 ocurrencias
        invalid(new Recurrence(Freq.WEEKLY, 1, EnumSet.of(DayOfWeek.MONDAY), d("2028-01-06"), null), "2027-01-04");  // más de 366 días
        invalid(new Recurrence(Freq.DAILY, 0, Set.of(), null, 3), "2027-01-04");
        invalid(new Recurrence(Freq.DAILY, 5, Set.of(), null, 3), "2027-01-04");
        invalid(new Recurrence(Freq.WEEKLY, 1, Set.of(), null, 3), "2027-01-04");                                    // semanal sin días
        invalid(new Recurrence(Freq.DAILY, 1, EnumSet.of(DayOfWeek.MONDAY), null, 3), "2027-01-04");                 // días fuera de semanal
        invalid(new Recurrence(Freq.DAILY, 1, Set.of(), d("2027-01-03"), null), "2027-01-04");                       // fin antes del inicio
        invalid(new Recurrence(Freq.DAILY, 1, Set.of(), d("2027-01-10"), 3), "2027-01-04");                          // ambos fines
        invalid(new Recurrence(Freq.DAILY, 1, Set.of(), null, null), "2027-01-04");                                  // ningún fin
        invalid(new Recurrence(Freq.DAILY, 1, Set.of(), null, 101), "2027-01-04");
        invalid(new Recurrence(Freq.DAILY, 1, Set.of(), null, 0), "2027-01-04");
        assertThat(gen(new Recurrence(Freq.DAILY, 1, Set.of(), null, 100), "2027-01-04")).hasSize(100);
    }

    @Test void dayCodesRoundTrip() {
        assertThat(Recurrence.parseDays(List.of("MO", "TH"))).containsExactlyInAnyOrder(DayOfWeek.MONDAY, DayOfWeek.THURSDAY);
        assertThat(Recurrence.mask(EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.SUNDAY))).isEqualTo(65);
        assertThat(Recurrence.fromMask(65)).containsExactlyInAnyOrder(DayOfWeek.MONDAY, DayOfWeek.SUNDAY);
        assertThat(new Recurrence(Freq.WEEKLY, 1, EnumSet.of(DayOfWeek.THURSDAY, DayOfWeek.MONDAY), null, 2).dayCodes()).containsExactly("MO", "TH");
        assertThatThrownBy(() -> Recurrence.parseDays(List.of("XX"))).isInstanceOf(DomainException.class);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd backend && ./mvnw -q test -Dtest=OccurrenceGeneratorTest`
Expected: FAIL de compilación (`Recurrence` no existe).

- [ ] **Step 3: Write the implementation**

`ErrorCode.java`, después de `EVENT_COVER_INVALID(...)`:

```java
    EVENT_RECURRENCE_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.event.recurrence-invalid"),
    EVENT_SCOPE_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.event.scope-invalid"),
```

`messages.properties`, tras `error.event.cover-invalid=…`:

```properties
error.event.recurrence-invalid=La repetición no es válida: cada 1 a 4 días, semanas o meses, con fin en una fecha o tras un número de veces (como mucho 100 veces y un año).
error.event.scope-invalid=La repetición solo se cambia para todos los eventos de la serie.
```

`messages_en.properties`:

```properties
error.event.recurrence-invalid=The repetition is not valid: every 1 to 4 days, weeks or months, ending on a date or after a number of times (at most 100 times and one year).
error.event.scope-invalid=The repetition can only be changed for all the events in the series.
```

`Recurrence.java`:

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Regla de una serie: frecuencia, intervalo 1–4, días (solo semanal) y fin por fecha local inclusiva o por número de veces. */
public record Recurrence(Freq freq, int interval, Set<DayOfWeek> weekdays, LocalDate until, Integer count) {
    public enum Freq { DAILY, WEEKLY, MONTHLY }

    private static final List<String> CODES = List.of("MO", "TU", "WE", "TH", "FR", "SA", "SU");
    private static final Map<String, DayOfWeek> BY_CODE = Map.of("MO", DayOfWeek.MONDAY, "TU", DayOfWeek.TUESDAY, "WE", DayOfWeek.WEDNESDAY,
            "TH", DayOfWeek.THURSDAY, "FR", DayOfWeek.FRIDAY, "SA", DayOfWeek.SATURDAY, "SU", DayOfWeek.SUNDAY);

    public Recurrence {
        weekdays = weekdays == null || weekdays.isEmpty() ? Set.of() : Set.copyOf(weekdays);
    }

    /** Lunes=1 … domingo=64 (columna {@code event_series.weekdays}); vacío ⇒ null. */
    public static Integer mask(Set<DayOfWeek> days) {
        if (days == null || days.isEmpty()) return null;
        int m = 0;
        for (DayOfWeek d : days) m |= 1 << (d.getValue() - 1);
        return m;
    }

    public static Set<DayOfWeek> fromMask(Integer mask) {
        if (mask == null) return Set.of();
        EnumSet<DayOfWeek> out = EnumSet.noneOf(DayOfWeek.class);
        for (DayOfWeek d : DayOfWeek.values()) if ((mask & (1 << (d.getValue() - 1))) != 0) out.add(d);
        return out;
    }

    /** "MO".."SU" ⇒ días; nulo o vacío ⇒ vacío; código desconocido ⇒ 422. */
    public static Set<DayOfWeek> parseDays(List<String> codes) {
        if (codes == null || codes.isEmpty()) return Set.of();
        EnumSet<DayOfWeek> out = EnumSet.noneOf(DayOfWeek.class);
        for (String c : codes) {
            DayOfWeek d = c == null ? null : BY_CODE.get(c);
            if (d == null) throw new DomainException(ErrorCode.EVENT_RECURRENCE_INVALID);
            out.add(d);
        }
        return out;
    }

    /** Días en orden de lunes a domingo, como códigos ("MO", "TH"). */
    public List<String> dayCodes() {
        return weekdays.stream().sorted().map(d -> CODES.get(d.getValue() - 1)).toList();
    }
}
```

`OccurrenceGenerator.java`:

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.internal.Recurrence.Freq;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Días con ocurrencia de una regla, desde el día local de inicio (que siempre es la primera). Cada regla da como mucho un hueco por día.
 * {@code count} cuenta también los días excluidos (una clase suspendida no alarga la serie). Topes: 100 ocurrencias y 366 días.
 */
final class OccurrenceGenerator {
    static final int MAX_OCCURRENCES = 100;
    static final int MAX_DAYS = 366;
    private OccurrenceGenerator() { }

    static List<LocalDate> dates(Recurrence r, LocalDate start, Set<LocalDate> excluded) {
        validate(r, start);
        LocalDate last = r.until() != null ? r.until() : start.plusDays(MAX_DAYS);
        int target = r.count() != null ? r.count() : Integer.MAX_VALUE;
        List<LocalDate> out = new ArrayList<>();
        int produced = 0;
        for (LocalDate day : candidates(r, start, last)) {
            if (produced >= target) break;
            produced++;
            if (produced > MAX_OCCURRENCES) throw new DomainException(ErrorCode.EVENT_RECURRENCE_INVALID);
            if (!excluded.contains(day)) out.add(day);
        }
        return out;
    }

    /** La hora de pared {@code time} del día {@code date} en {@code zone}; una hora inexistente (salto de verano) se corre hacia delante. */
    static Instant at(LocalDate date, LocalTime time, ZoneId zone) {
        return ZonedDateTime.of(date, time, zone).toInstant();
    }

    private static void validate(Recurrence r, LocalDate start) {
        boolean bad = r == null || r.freq() == null || r.interval() < 1 || r.interval() > 4
                || (r.freq() == Freq.WEEKLY) == r.weekdays().isEmpty()
                || (r.until() == null) == (r.count() == null)
                || (r.count() != null && (r.count() < 1 || r.count() > MAX_OCCURRENCES))
                || (r.until() != null && (r.until().isBefore(start) || r.until().isAfter(start.plusDays(MAX_DAYS))));
        if (bad) throw new DomainException(ErrorCode.EVENT_RECURRENCE_INVALID);
    }

    /** Días candidatos en orden, sin pasar de {@code last}. */
    private static List<LocalDate> candidates(Recurrence r, LocalDate start, LocalDate last) {
        List<LocalDate> out = new ArrayList<>();
        switch (r.freq()) {
            case DAILY -> { for (LocalDate d = start; !d.isAfter(last); d = d.plusDays(r.interval())) out.add(d); }
            case WEEKLY -> {
                EnumSet<DayOfWeek> days = EnumSet.copyOf(r.weekdays());
                days.add(start.getDayOfWeek());
                for (LocalDate week = start.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)); !week.isAfter(last); week = week.plusWeeks(r.interval())) {
                    for (DayOfWeek dow : days) {
                        LocalDate d = week.with(TemporalAdjusters.nextOrSame(dow));
                        if (!d.isBefore(start) && !d.isAfter(last)) out.add(d);
                    }
                }
            }
            case MONTHLY -> {
                int dom = start.getDayOfMonth();
                for (YearMonth m = YearMonth.from(start); !m.atDay(1).isAfter(last); m = m.plusMonths(r.interval())) {
                    if (dom <= m.lengthOfMonth()) {
                        LocalDate d = m.atDay(dom);
                        if (!d.isAfter(last)) out.add(d);
                    }
                }
            }
        }
        return out;
    }
}
```

(`EnumSet` itera de lunes a domingo, así que los días de cada semana salen ordenados.)

- [ ] **Step 4: Run test to verify it passes**

Run: `cd backend && ./mvnw -q test -Dtest=OccurrenceGeneratorTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/Recurrence.java backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/OccurrenceGenerator.java backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java backend/src/main/resources/messages.properties backend/src/main/resources/messages_en.properties backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/OccurrenceGeneratorTest.java
git commit -m "feat(calendar): regla de recurrencia y generador de días con topes y hora de pared

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 3: Persistencia de series y ocurrencias

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/SeriesStore.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventStore.java` (record `Row`, `SELECT`, `insert`, `update`, `map`, métodos nuevos)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventService.java` (las dos construcciones de `new EventStore.Row(...)` ganan los tres campos nuevos: `null, null, false` al crear; `e.seriesId(), e.seriesDate(), e.detached()` al editar)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/CalendarBackupContributor.java`
- Modify: cualquier prueba que construya `new EventStore.Row(` (buscar con `grep -rn "new EventStore.Row(" backend/src/test`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/SeriesStoreTest.java`; ampliar `CalendarBackupTest.java`

**Interfaces:**
- Consumes: Task 1 (columnas), Task 2 (`Recurrence`).
- Produces:
  - `EventStore.Row` con tres componentes nuevos **al final**: `UUID seriesId, LocalDate seriesDate, boolean detached`, y el método `Row withSchedule(Instant startsAt, int sequence)`.
  - `EventStore`: `insert(Row)` guarda también `series_id`, `series_date`, `detached`; `update(Row)` guarda también `detached` y `series_date`; nuevos `List<Row> futureOfSeries(UUID seriesId, Instant now)` (orden `starts_at, id`), `int deleteFutureOfSeries(UUID seriesId, Instant now, boolean onlyAttached, UUID keepId)` (`keepId` nulo = no conservar ninguna), `Optional<Row> lastOfSeries(UUID seriesId)`, `int countOfSeries(UUID seriesId)`, `List<Row> allOfSeries(UUID seriesId)`.
  - `SeriesStore` con `record SeriesRow(UUID id, UUID courseId, Recurrence rule, String timezone, Set<LocalDate> excludedDates, UUID createdBy)` y métodos `UUID insert(UUID courseId, Recurrence rule, String timezone, UUID createdBy)`, `Optional<SeriesRow> find(UUID id)`, `Optional<SeriesRow> lockForUpdate(UUID id)` (`SELECT … FOR UPDATE`), `void updateRule(UUID id, Recurrence rule, String timezone)`, `void addExcluded(UUID id, LocalDate day)`, `void endAt(UUID id, LocalDate until)` (pone `until_date` y `occurrence_count = NULL`), `boolean delete(UUID id)`.

- [ ] **Step 1: Write the failing test**

`SeriesStoreTest.java` (integración). Abrir primero `EventStoreTest.java` del mismo paquete y copiar su clase base, sus `@Autowired` y su `@BeforeEach` (provisiona la institución y fija `TenantContext`); después:

```java
    @Autowired SeriesStore series;
    @Autowired EventStore events;
    @Autowired TransactionTemplate tx;

    private EventStore.Row occurrence(UUID seriesId, String startsAt, String day, boolean detached) {
        return new EventStore.Row(null, null, "Clase", "", Instant.parse(startsAt), 60, "America/Guayaquil", "ONLINE", "https://zoom.us/j/1", null,
                null, UUID.randomUUID(), null, null, 0, null, seriesId, LocalDate.parse(day), detached);
    }

    @Test
    void storesRuleAndOccurrences() {
        tx.executeWithoutResult(s -> {
            var rule = new Recurrence(Recurrence.Freq.WEEKLY, 2, EnumSet.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY), null, 6);
            UUID id = series.insert(null, rule, "America/Guayaquil", UUID.randomUUID());
            var saved = series.find(id).orElseThrow();
            assertThat(saved.rule()).isEqualTo(rule);
            assertThat(saved.excludedDates()).isEmpty();

            events.insert(occurrence(id, "2026-11-03T15:00:00Z", "2026-11-03", false));
            UUID keep = events.insert(occurrence(id, "2026-11-05T15:00:00Z", "2026-11-05", true));
            events.insert(occurrence(id, "2026-11-17T15:00:00Z", "2026-11-17", false));
            events.insert(occurrence(id, "2026-11-19T15:00:00Z", "2026-11-19", false));
            Instant now = Instant.parse("2026-11-04T00:00:00Z");
            assertThat(events.futureOfSeries(id, now)).extracting(EventStore.Row::seriesDate)
                    .containsExactly(LocalDate.parse("2026-11-05"), LocalDate.parse("2026-11-17"), LocalDate.parse("2026-11-19"));
            assertThat(events.allOfSeries(id)).hasSize(4);
            UUID seventeenth = events.futureOfSeries(id, now).get(1).id();
            assertThat(events.deleteFutureOfSeries(id, now, true, seventeenth)).isEqualTo(1);   // borra el 19: la desprendida y la conservada se quedan
            assertThat(events.countOfSeries(id)).isEqualTo(3);
            assertThat(events.deleteFutureOfSeries(id, now, false, null)).isEqualTo(2);        // ahora sí las futuras (incluida la desprendida)
            assertThat(events.lastOfSeries(id).orElseThrow().seriesDate()).isEqualTo(LocalDate.parse("2026-11-03"));
            assertThat(keep).isNotNull();

            series.addExcluded(id, LocalDate.parse("2026-11-10"));
            series.addExcluded(id, LocalDate.parse("2026-11-10"));                              // idempotente
            assertThat(series.lockForUpdate(id).orElseThrow().excludedDates()).containsExactly(LocalDate.parse("2026-11-10"));

            series.endAt(id, LocalDate.parse("2026-11-03"));
            assertThat(series.find(id).orElseThrow().rule().until()).isEqualTo(LocalDate.parse("2026-11-03"));
            assertThat(series.find(id).orElseThrow().rule().count()).isNull();

            assertThat(series.delete(id)).isTrue();
            assertThat(events.countOfSeries(id)).isZero();                                      // cascada
        });
    }
```

En `CalendarBackupTest.java`, añadir:

```java
    @Test
    void seriesAreBackedUpBeforeTheirOccurrences() {
        assertThat(new CalendarBackupContributor().tables()).extracting(t -> t.name()).containsExactly("event_series", "event");
    }
```

(Si `BackupTable` no expone `name()`, mirar `backend/src/main/java/cloud/aulasvirtuales/lms/shared/backup/BackupTable.java` y usar el accesor que tenga. Si `CalendarBackupTest` ya hace un respaldo y restauración de punta a punta, añadir además una serie con dos ocurrencias a ese flujo y comprobar que se restauran las dos tablas.)

- [ ] **Step 2: Run test to verify it fails**

Run: `cd backend && ./mvnw -q test -Dtest='SeriesStoreTest,CalendarBackupTest'`
Expected: FAIL de compilación (`SeriesStore` no existe, `Row` sin los campos).

- [ ] **Step 3: Write the implementation**

`EventStore.Row` (añadir al final de los componentes y el método nuevo; actualizar `withTitle`, `withStartsAt`, `withSequence` para pasar los tres campos):

```java
    public record Row(UUID id, UUID courseId, String title, String description, Instant startsAt, int durationMinutes, String timezone,
                      String locationKind, String locationUrl, String locationAddress, UUID coverAssetId, UUID createdBy,
                      Instant createdAt, Instant updatedAt, int sequence, Instant reminderSentAt,
                      UUID seriesId, LocalDate seriesDate, boolean detached) {
        public Instant endsAt() { return startsAt.plus(Duration.ofMinutes(durationMinutes)); }
        public Row withSchedule(Instant v, int seq) { return new Row(id, courseId, title, description, v, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId, createdBy, createdAt, updatedAt, seq, reminderSentAt, seriesId, seriesDate, detached); }
        // withTitle / withStartsAt / withSequence: igual que antes, añadiendo ", seriesId, seriesDate, detached" al final
    }
```

`SELECT` añade `, series_id, series_date, detached`; `insert` añade las tres columnas y parámetros (`LocalDate` va directo como parámetro de JdbcClient); `update` añade `detached = :detached, series_date = :sdate`; `map` lee `rs.getObject("series_id", UUID.class)`, `rs.getObject("series_date", LocalDate.class)`, `rs.getBoolean("detached")`. Métodos nuevos:

```java
    @Transactional(readOnly = true)
    public List<Row> futureOfSeries(UUID seriesId, Instant now) {
        return jdbc.sql(SELECT + " WHERE series_id = :s AND starts_at >= :now ORDER BY starts_at, id")
                .param("s", seriesId).param("now", odt(now)).query(EventStore::map).list();
    }

    @Transactional(readOnly = true)
    public List<Row> allOfSeries(UUID seriesId) {
        return jdbc.sql(SELECT + " WHERE series_id = :s ORDER BY starts_at, id").param("s", seriesId).query(EventStore::map).list();
    }

    /** Borra las futuras de la serie (solo las no desprendidas si {@code onlyAttached}; nunca {@code keepId}); devuelve cuántas. */
    @Transactional
    public int deleteFutureOfSeries(UUID seriesId, Instant now, boolean onlyAttached, UUID keepId) {
        String sql = "DELETE FROM event WHERE series_id = :s AND starts_at >= :now" + (onlyAttached ? " AND NOT detached" : "")
                + (keepId != null ? " AND id <> :keep" : "");
        var q = jdbc.sql(sql).param("s", seriesId).param("now", odt(now));
        if (keepId != null) q = q.param("keep", keepId);
        return q.update();
    }

    @Transactional(readOnly = true)
    public Optional<Row> lastOfSeries(UUID seriesId) {
        return jdbc.sql(SELECT + " WHERE series_id = :s ORDER BY starts_at DESC, id DESC LIMIT 1").param("s", seriesId).query(EventStore::map).optional();
    }

    @Transactional(readOnly = true)
    public int countOfSeries(UUID seriesId) {
        return jdbc.sql("SELECT count(*) FROM event WHERE series_id = :s").param("s", seriesId).query(Integer.class).single();
    }
```

`SeriesStore.java`:

```java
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
    public record SeriesRow(UUID id, UUID courseId, Recurrence rule, String timezone, Set<LocalDate> excludedDates, UUID createdBy) { }

    private static final String SELECT = "SELECT id, course_id, freq, interval_n, weekdays, until_date, occurrence_count, timezone, excluded_dates, created_by FROM event_series";
    private final JdbcClient jdbc;
    public SeriesStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    @Transactional
    public UUID insert(UUID courseId, Recurrence rule, String timezone, UUID createdBy) {
        return jdbc.sql("""
                INSERT INTO event_series (tenant_id, course_id, freq, interval_n, weekdays, until_date, occurrence_count, timezone, created_by)
                VALUES (:tenant, :course, :freq, :interval, :weekdays, :until, :count, :tz, :by) RETURNING id""")
                .param("tenant", TenantContext.require()).param("course", courseId).param("freq", rule.freq().name())
                .param("interval", rule.interval()).param("weekdays", Recurrence.mask(rule.weekdays())).param("until", rule.until())
                .param("count", rule.count()).param("tz", timezone).param("by", createdBy).query(UUID.class).single();
    }

    @Transactional(readOnly = true)
    public Optional<SeriesRow> find(UUID id) { return jdbc.sql(SELECT + " WHERE id = :id").param("id", id).query(SeriesStore::map).optional(); }

    /** Bloquea la serie hasta el fin de la transacción: dos ediciones de toda la serie no se pisan ni duplican ocurrencias. */
    @Transactional
    public Optional<SeriesRow> lockForUpdate(UUID id) { return jdbc.sql(SELECT + " WHERE id = :id FOR UPDATE").param("id", id).query(SeriesStore::map).optional(); }

    @Transactional
    public void updateRule(UUID id, Recurrence rule, String timezone) {
        jdbc.sql("""
                UPDATE event_series SET freq = :freq, interval_n = :interval, weekdays = :weekdays, until_date = :until,
                       occurrence_count = :count, timezone = :tz, updated_at = now() WHERE id = :id""")
                .param("id", id).param("freq", rule.freq().name()).param("interval", rule.interval()).param("weekdays", Recurrence.mask(rule.weekdays()))
                .param("until", rule.until()).param("count", rule.count()).param("tz", timezone).update();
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
                excluded, rs.getObject("created_by", UUID.class));
    }
}
```

`CalendarBackupContributor.tables()`:

```java
        return List.of(BackupTable.of("event_series", "t.created_at, t.id"), BackupTable.of("event", "t.starts_at, t.id"));
```

y su Javadoc: «Las series y luego los eventos entran en el respaldo tras los cursos (course_id es FK; event.series_id apunta a event_series)».

- [ ] **Step 4: Run tests to verify they pass**

Run: `cd backend && ./mvnw -q test -Dtest='SeriesStoreTest,CalendarBackupTest,EventStoreTest,CalendarJobsTest,IcsWriterTest,EventFlowTest,CalendarQueryFlowTest'`
Expected: PASS (las pruebas de la fase 1 siguen verdes con el `Row` ampliado).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/calendar backend/src/test/java/cloud/aulasvirtuales/lms/calendar
git commit -m "feat(calendar): SeriesStore, ocurrencias con serie en EventStore y event_series en el respaldo

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 4: Crear una serie (API, vista y aviso único)

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventService.java` (`Spec` gana `Recurrence recurrence`; `create`; `view`; constructor con `SeriesStore`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventViews.java` (`SeriesView` y dos campos en `EventView`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventNotifier.java` (`created(Row, String repeats)`)
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/RecurrenceText.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/web/EventRequests.java` (`RecurrenceBody` y campo `recurrence` en `Create` y `Update`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/web/EventSeriesFlowTest.java` (nuevo; copiar de `EventFlowTest.java` el `@Import`, la configuración `MemoryStorage`, los `@Autowired`, el `@MockitoBean CalendarClock clock` con `2026-10-15T12:00:00Z`, el `@BeforeEach seed()` y el ayudante `enrol(...)`)

**Interfaces:**
- Consumes: Task 2 (`Recurrence`, `OccurrenceGenerator`), Task 3 (`SeriesStore`, `Row` ampliado).
- Produces:
  - `EventService.Spec(UUID courseId, String title, String description, Instant startsAt, Integer durationMinutes, String timezone, String locationKind, String locationUrl, String locationAddress, UUID coverAssetId, Recurrence recurrence)` (último componente nuevo; `null` = sin repetición).
  - `EventViews.SeriesView(UUID id, String freq, int interval, List<String> weekdays, LocalDate until, Integer count)`; `EventView` gana al final `SeriesView series, boolean detached`.
  - `EventRequests.RecurrenceBody(String freq, Integer interval, List<String> weekdays, LocalDate until, Integer count)` con `Recurrence toRecurrence()` (freq desconocida o intervalo nulo ⇒ 422 `EVENT_RECURRENCE_INVALID`).
  - `RecurrenceText.es(Recurrence)`: «cada semana (lu, ju)», «cada 2 días», «cada mes».
  - `EventNotifier.created(EventStore.Row e, String repeats)`; con `repeats` no nulo, el parámetro {1} queda `"<fecha> (<zona>) · se repite <repeats>"`.

- [ ] **Step 1: Write the failing test**

```java
    static final String WEEKLY = """
            {"title":"Clase semanal","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,"timezone":"America/Guayaquil",
             "locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123",
             "recurrence":{"freq":"WEEKLY","interval":1,"weekdays":["TU","TH"],"count":6}}""";
    static final String SINGLE = """
            {"title":"Clase suelta","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,"timezone":"America/Guayaquil",
             "locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123"}""";

    @Test
    void teacherCreatesWeeklySeriesAndStudentSeesEveryOccurrence() {
        var r = api.post(teacher, "/api/tenant/courses/" + courseId + "/events", WEEKLY);
        assertThat(r).hasStatus(201);
        assertThat(TenantApi.<String>json(r, "$.startsAt")).isEqualTo("2026-11-03T15:00:00Z");
        assertThat(TenantApi.<String>json(r, "$.series.freq")).isEqualTo("WEEKLY");
        assertThat(TenantApi.<List<String>>json(r, "$.series.weekdays")).containsExactly("TU", "TH");
        assertThat(TenantApi.<Integer>json(r, "$.series.count")).isEqualTo(6);
        assertThat(TenantApi.<Boolean>json(r, "$.detached")).isFalse();
        var cal = api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z&courseId=" + courseId);
        assertThat(TenantApi.<List<String>>json(cal, "$.events[*].startsAt")).containsExactly(
                "2026-11-03T15:00:00Z", "2026-11-05T15:00:00Z", "2026-11-10T15:00:00Z", "2026-11-12T15:00:00Z", "2026-11-17T15:00:00Z", "2026-11-19T15:00:00Z");
        assertThat(TenantApi.<List<String>>json(cal, "$.events[*].series.id")).hasSize(6).containsOnly(TenantApi.<String>json(r, "$.series.id"));
    }

    @Test
    void aWeeklyRuleWithoutTheStartDayStillIncludesIt() {
        String body = WEEKLY.replace("\"weekdays\":[\"TU\",\"TH\"],\"count\":6", "\"weekdays\":[\"TH\"],\"count\":3");
        assertThat(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", body)).hasStatus(201);
        var cal = api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z&courseId=" + courseId);
        assertThat(TenantApi.<List<String>>json(cal, "$.events[*].startsAt")).containsExactly(
                "2026-11-03T15:00:00Z", "2026-11-05T15:00:00Z", "2026-11-10T15:00:00Z");
    }

    @Test
    void creatingASeriesNotifiesOnce() {
        api.post(teacher, "/api/tenant/courses/" + courseId + "/events", WEEKLY);
        // Abrir EventFlowTest.creatingAndCancellingNotifyTheCourseAfterCommit y usar exactamente su forma de leer la campana del alumno
        // y de filtrar por tipo; aquí se espera UNA notificación de tipo event.created.
    }

    @Test
    void invalidRecurrenceIsRejectedAndCreatesNothing() {
        String daily200 = WEEKLY.replace("\"recurrence\":{\"freq\":\"WEEKLY\",\"interval\":1,\"weekdays\":[\"TU\",\"TH\"],\"count\":6}",
                "\"recurrence\":{\"freq\":\"DAILY\",\"interval\":1,\"until\":\"2027-05-20\"}");
        assertThat(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", daily200)).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("EVENT_RECURRENCE_INVALID");
        assertThat(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", WEEKLY.replace("\"freq\":\"WEEKLY\"", "\"freq\":\"YEARLY\""))).hasStatus(422);
        assertThat(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", WEEKLY.replace("\"TH\"", "\"XX\""))).hasStatus(422);
        var cal = api.get(teacher, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2027-01-31T00:00:00Z&courseId=" + courseId);
        assertThat(TenantApi.<List<Object>>json(cal, "$.events")).isEmpty();
    }

    @Test
    void studentCannotCreateASeries() {
        assertThat(api.post(student, "/api/tenant/courses/" + courseId + "/events", WEEKLY)).hasStatus(403);
    }

    @Test
    void monthlyInstitutionSeriesOnThe31st() {
        String body = """
                {"title":"Consejo","startsAt":"2027-01-31T14:00:00Z","durationMinutes":60,"timezone":"America/Guayaquil",
                 "locationKind":"IN_PERSON","locationAddress":"Aula magna","recurrence":{"freq":"MONTHLY","interval":1,"count":3}}""";
        assertThat(api.post(admin, "/api/tenant/events", body)).hasStatus(201);
        var cal = api.get(admin, "/api/tenant/calendar?from=2027-01-01T00:00:00Z&to=2027-04-01T00:00:00Z");
        assertThat(TenantApi.<List<String>>json(cal, "$.events[*].startsAt")).containsExactly("2027-01-31T14:00:00Z", "2027-03-31T14:00:00Z");
    }
```

(El tercer mes del caso mensual es mayo, fuera del rango consultado. Si `TenantApi` no tiene `get`, `patch` o `delete`, añadirlos en `backend/src/test/java/cloud/aulasvirtuales/lms/support/TenantApi.java` siguiendo el patrón de `post`.)

- [ ] **Step 2: Run test to verify it fails**

Run: `cd backend && ./mvnw -q test -Dtest=EventSeriesFlowTest`
Expected: FAIL (`$.series` no existe; solo se crea una fila).

- [ ] **Step 3: Write the implementation**

`EventRequests`:

```java
    public record RecurrenceBody(String freq, Integer interval, List<String> weekdays, LocalDate until, Integer count) {
        public Recurrence toRecurrence() {
            Recurrence.Freq f;
            try { f = Recurrence.Freq.valueOf(freq); } catch (RuntimeException e) { throw new DomainException(ErrorCode.EVENT_RECURRENCE_INVALID); }
            if (interval == null) throw new DomainException(ErrorCode.EVENT_RECURRENCE_INVALID);
            return new Recurrence(f, interval, Recurrence.parseDays(weekdays), until, count);
        }
    }
```

`Create` y `Update` ganan `RecurrenceBody recurrence` como último componente; `toSpec` pasa `recurrence == null ? null : recurrence.toRecurrence()`.

`EventViews`:

```java
    public record SeriesView(UUID id, String freq, int interval, List<String> weekdays, LocalDate until, Integer count) { }
    // EventView: añadir al final ", SeriesView series, boolean detached"
```

`RecurrenceText`:

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import java.util.List;
import java.util.Map;

/** Resumen en español de una regla para el texto de los avisos («cada semana (lu, ju)»). */
final class RecurrenceText {
    private static final Map<String, String> DAYS = Map.of("MO", "lu", "TU", "ma", "WE", "mi", "TH", "ju", "FR", "vi", "SA", "sá", "SU", "do");
    private RecurrenceText() { }

    static String es(Recurrence r) {
        String unit = switch (r.freq()) {
            case DAILY -> r.interval() == 1 ? "cada día" : "cada " + r.interval() + " días";
            case WEEKLY -> r.interval() == 1 ? "cada semana" : "cada " + r.interval() + " semanas";
            case MONTHLY -> r.interval() == 1 ? "cada mes" : "cada " + r.interval() + " meses";
        };
        if (r.freq() != Recurrence.Freq.WEEKLY) return unit;
        List<String> days = r.dayCodes().stream().map(DAYS::get).toList();
        return unit + " (" + String.join(", ", days) + ")";
    }
}
```

`EventService.create` — tras validar el evento ancla como hoy (ventana, duración, lugar, portada, título, zona):

```java
        if (s.recurrence() == null) {
            UUID id = store.insert(row);                         // row con seriesId=null, seriesDate=null, detached=false
            EventStore.Row saved = store.find(id).orElseThrow();
            notifier.created(saved, null);
            return view(saved);
        }
        ZoneId zone = ZoneId.of(row.timezone());
        LocalDateTime local = LocalDateTime.ofInstant(row.startsAt(), zone);
        List<LocalDate> days = OccurrenceGenerator.dates(s.recurrence(), local.toLocalDate(), Set.of());   // 422 antes de escribir nada
        for (LocalDate d : days) EventRules.requireWindow(OccurrenceGenerator.at(d, local.toLocalTime(), zone), now);
        UUID seriesId = seriesStore.insert(s.courseId(), s.recurrence(), row.timezone(), row.createdBy());
        UUID firstId = null;
        for (LocalDate d : days) {
            UUID id = store.insert(new EventStore.Row(null, row.courseId(), row.title(), row.description(), OccurrenceGenerator.at(d, local.toLocalTime(), zone),
                    row.durationMinutes(), row.timezone(), row.locationKind(), row.locationUrl(), row.locationAddress(), row.coverAssetId(), row.createdBy(),
                    null, null, 0, null, seriesId, d, false));
            if (firstId == null) firstId = id;
        }
        EventStore.Row first = store.find(firstId).orElseThrow();
        notifier.created(first, repeatsText(s.recurrence(), local.toLocalDate()));
        return view(first);
```

con

```java
    private static String repeatsText(Recurrence r, LocalDate start) {
        String t = RecurrenceText.es(r);
        return r.freq() == Recurrence.Freq.MONTHLY ? t + " (día " + start.getDayOfMonth() + ")" : t;
    }
```

`EventService.view` — al final:

```java
        SeriesView series = e.seriesId() == null ? null : seriesStore.find(e.seriesId())
                .map(sr -> new SeriesView(sr.id(), sr.rule().freq().name(), sr.rule().interval(), sr.rule().dayCodes(), sr.rule().until(), sr.rule().count()))
                .orElse(null);
        return new EventView(/* … como hoy … */, e.sequence(), series, e.detached());
```

`EventNotifier`:

```java
    void created(EventStore.Row e, String repeats) {
        afterCommit(e, () -> publish(CalendarNotificationTypes.CREATED, e, audience.recipients(e, e.createdBy()), repeats));
    }
    // reminder(...) y cancelled(...) llaman a publish(..., null). En publish(String type, Row e, List<UUID> recipients, String repeats):
    //   String when = WHEN.format(e.startsAt().atZone(ZoneId.of(e.timezone()))) + " (" + e.timezone() + ")" + (repeats == null ? "" : " · se repite " + repeats);
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `cd backend && ./mvnw -q test -Dtest='EventSeriesFlowTest,EventFlowTest,CalendarQueryFlowTest,CalendarJobsTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src
git commit -m "feat(calendar): crear eventos que se repiten, serie en la vista y un solo aviso al crear

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 5: Editar con alcance «solo este» o «toda la serie»

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventService.java` (`update(UUID id, Spec p, Scope scope)`, `public enum Scope`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/web/EventController.java` (`@RequestParam(defaultValue = "THIS") String scope` en `PATCH`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/web/EventSeriesFlowTest.java` (ampliar)

**Interfaces:**
- Consumes: Tasks 2–4.
- Produces: `public enum Scope { THIS, ALL; public static Scope parse(String v) }` dentro de `EventService` (desconocido ⇒ 422 `EVENT_SCOPE_INVALID`); `public EventView update(UUID id, Spec p, Scope scope)`. El `update(UUID, Spec)` de la fase 1 se elimina y sus llamadores pasan `Scope.THIS`.

Reglas exactas (de la spec):

1. **THIS**: lo de la fase 1 sobre esa fila. Si `p.recurrence() != null` ⇒ 422 `EVENT_SCOPE_INVALID`. Si la fila tiene serie, se guarda con `detached = true` (aunque los cambios no sean visibles). `series_date` no cambia.
2. **ALL sin serie y sin `recurrence`**: igual que THIS.
3. **ALL sin serie y con `recurrence`**: aplicar los cambios a la fila (como THIS, sin desprender), crear la serie con la regla y ancla = el evento editado (día local de su `startsAt` en su zona), guardar la fila con `series_id` y `series_date = día ancla`, y generar e insertar las ocurrencias de los días siguientes al ancla que sean futuras.
4. **ALL con serie**: `seriesStore.lockForUpdate(seriesId)` primero. Calcular `next` = la fila editada con los cambios (sin desprender). Hay **regeneración** si `p.recurrence() != null` y difiere de la regla guardada, o el día local de `next.startsAt` (en su zona) difiere del de la fila original, o cambió la zona horaria.
   - **Sin regenerar**: la nueva hora de pared es `LocalTime` de `next.startsAt` en su zona. Para la fila editada y para cada ocurrencia de `futureOfSeries(seriesId, now)` no desprendida: título, descripción, duración, lugar y portada nuevos (los campos que vinieron en `p`), y `startsAt = OccurrenceGenerator.at(seriesDate, nuevaHora, zona)`. `sequence + 1` en las que cambian de forma visible (misma condición `moved` de la fase 1: hora, duración o lugar). Si una ocurrencia ya recordada se movió y sigue en el futuro, `clearReminder`. Las pasadas no desprendidas distintas de la editada y todas las desprendidas distintas de la editada no se tocan.
   - **Regenerando**: regla nueva = `p.recurrence() ?? reglaGuardada`; día ancla = día local de `next.startsAt` en la zona nueva; **primero** `OccurrenceGenerator.dates(reglaNueva, díaAncla, excludedDates)` (422 antes de borrar nada) y `requireWindow` de cada hueco; después `updateRule(seriesId, reglaNueva, zonaNueva)`; guardar la fila editada con sus cambios y `series_date = díaAncla`; `deleteFutureOfSeries(seriesId, now, true, idEditada)`; con `allOfSeries(seriesId)` sacar los días que ya ocupan las filas que quedan (desprendidas, pasadas y la editada) y, para cada día generado posterior al ancla que no esté ocupado y cuyo instante sea futuro, insertar una ocurrencia nueva con el contenido de `next`.
5. Editar no avisa.

- [ ] **Step 1: Write the failing tests**

```java
    private String createWeekly() { return TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", WEEKLY), "$.id"); }
    private List<Map<String, Object>> occurrences() {
        return TenantApi.json(api.get(teacher, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-15T00:00:00Z&courseId=" + courseId), "$.events");
    }
    private String idAt(String startsAt) {
        return occurrences().stream().filter(e -> startsAt.equals(e.get("startsAt"))).map(e -> (String) e.get("id")).findFirst().orElseThrow();
    }

    @Test
    void editingOnlyThisOccurrenceDetachesItAndLeavesTheRest() {
        createWeekly();
        String second = idAt("2026-11-05T15:00:00Z");
        assertThat(api.patch(teacher, "/api/tenant/events/" + second, "{\"title\":\"Clase especial\",\"startsAt\":\"2026-11-06T15:00:00Z\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.detached").isEqualTo(true);
        assertThat(occurrences()).extracting(e -> e.get("title")).containsOnly("Clase semanal", "Clase especial");
        assertThat(occurrences()).filteredOn(e -> "Clase especial".equals(e.get("title"))).extracting(e -> e.get("startsAt")).containsExactly("2026-11-06T15:00:00Z");
    }

    @Test
    void recurrenceCannotChangeForOnlyThisOccurrence() {
        String first = createWeekly();
        assertThat(api.patch(teacher, "/api/tenant/events/" + first, "{\"recurrence\":{\"freq\":\"DAILY\",\"interval\":1,\"count\":3}}")).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("EVENT_SCOPE_INVALID");
        assertThat(api.patch(teacher, "/api/tenant/events/" + first + "?scope=SOME", "{\"title\":\"x\"}")).hasStatus(422);
    }

    @Test
    void editingAllMovesFutureAttachedOccurrencesAndKeepsIds() {
        createWeekly();
        when(clock.now()).thenReturn(Instant.parse("2026-11-08T12:00:00Z"));          // ya pasaron el 3 y el 5
        String twelfth = idAt("2026-11-12T15:00:00Z");
        api.patch(teacher, "/api/tenant/events/" + twelfth, "{\"title\":\"Suelta\"}");   // desprendida
        String tenth = idAt("2026-11-10T15:00:00Z");
        List<Object> idsBefore = occurrences().stream().map(e -> e.get("id")).toList();
        assertThat(api.patch(teacher, "/api/tenant/events/" + tenth + "?scope=ALL",
                "{\"title\":\"Clase movida\",\"startsAt\":\"2026-11-10T17:00:00Z\"}")).hasStatusOk();   // mismo día local, 2 h más tarde
        var after = occurrences();
        assertThat(after.stream().map(e -> e.get("id")).toList()).containsExactlyInAnyOrderElementsOf(idsBefore);
        assertThat(after).extracting(e -> e.get("startsAt") + " " + e.get("title")).containsExactly(
                "2026-11-03T15:00:00Z Clase semanal",
                "2026-11-05T15:00:00Z Clase semanal",
                "2026-11-10T17:00:00Z Clase movida",
                "2026-11-12T15:00:00Z Suelta",
                "2026-11-17T17:00:00Z Clase movida",
                "2026-11-19T17:00:00Z Clase movida");
    }

    @Test
    void anInvalidNewRuleDeletesNothing() {
        String first = createWeekly();
        assertThat(api.patch(teacher, "/api/tenant/events/" + first + "?scope=ALL",
                "{\"recurrence\":{\"freq\":\"DAILY\",\"interval\":1,\"until\":\"2027-09-01\"}}")).hasStatus(422);
        assertThat(occurrences()).hasSize(6);
    }

    @Test
    void aSingleEventBecomesASeries() {
        String id = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", SINGLE), "$.id");
        assertThat(api.patch(teacher, "/api/tenant/events/" + id + "?scope=ALL", "{\"recurrence\":{\"freq\":\"DAILY\",\"interval\":1,\"count\":3}}")).hasStatusOk()
                .bodyJson().extractingPath("$.series.freq").isEqualTo("DAILY");
        assertThat(occurrences()).extracting(e -> e.get("startsAt")).containsExactly("2026-11-03T15:00:00Z", "2026-11-04T15:00:00Z", "2026-11-05T15:00:00Z");
        assertThat(occurrences().get(0).get("id")).isEqualTo(id);
    }

    @Test
    void concurrentRuleChangesDoNotDuplicateOccurrences() throws Exception {
        String first = createWeekly();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        String body = "{\"recurrence\":{\"freq\":\"DAILY\",\"interval\":1,\"count\":10}}";
        var a = pool.submit(() -> { start.await(); return api.patch(teacher, "/api/tenant/events/" + first + "?scope=ALL", body); });
        var b = pool.submit(() -> { start.await(); return api.patch(teacher, "/api/tenant/events/" + first + "?scope=ALL", body); });
        start.countDown();
        a.get(); b.get(); pool.shutdown();
        assertThat(occurrences()).hasSize(10);
    }
```

(Si `MockMvcTester` no admite llamadas concurrentes desde dos hilos, sustituir la última prueba por dos hilos que llamen a `EventService.update(...)` dentro de un `TransactionTemplate`, con `TenantContext` y el principal del docente fijados, siguiendo el patrón de `CountDownLatch` de `backend/src/test/java/cloud/aulasvirtuales/lms/identity/internal/UserAccountServiceTest.java`.)

- [ ] **Step 2: Run tests to verify they fail**

Run: `cd backend && ./mvnw -q test -Dtest=EventSeriesFlowTest`
Expected: FAIL en las pruebas nuevas.

- [ ] **Step 3: Implement** las reglas 1–5 en `EventService` y el parámetro en `EventController.update` (`events.update(id, body.toSpec(), EventService.Scope.parse(scope))`). Extraer del `update` actual un método privado `EventStore.Row applyChanges(EventStore.Row e, Spec p, Instant now)` que valide y devuelva la fila nueva sin escribir, y `private static boolean visibleChange(EventStore.Row before, EventStore.Row after)` con la condición `moved` de la fase 1, para reutilizarlos en THIS y ALL.

- [ ] **Step 4: Run tests to verify they pass**

Run: `cd backend && ./mvnw -q test -Dtest='EventSeriesFlowTest,EventFlowTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src
git commit -m "feat(calendar): editar solo esta ocurrencia o toda la serie (desplazar o regenerar)

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 6: Borrar con alcance y `.ics` de la serie

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventService.java` (`delete(UUID id, Scope scope)`, `seriesForIcs(UUID id)`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/IcsWriter.java` (`writeAll`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/web/EventController.java` (`scope` en `DELETE` y en `.ics`)
- Test: `EventSeriesFlowTest.java` (ampliar), `IcsWriterTest.java` (ampliar)

**Interfaces:**
- Consumes: Tasks 3–5.
- Produces: `public void delete(UUID id, Scope scope)` (el `delete(UUID)` de la fase 1 se elimina; sus llamadores pasan `Scope.THIS`); `public static String writeAll(List<EventStore.Row> rows, String uidDomain, Function<EventStore.Row, String> publicUrl)`; `public List<EventStore.Row> seriesForIcs(UUID id)` (las futuras de la serie del evento visible; sin serie o sin futuras, `List.of(fila)`).

Reglas:
- **THIS**: borrar la fila; si tiene serie, `addExcluded(seriesId, seriesDate)`; si la fila era futura, `notifier.cancelled(fila)` (como la fase 1); si la serie se queda sin filas, `seriesStore.delete(seriesId)`.
- **ALL** (sin serie = THIS): `lockForUpdate`; `futuras = futureOfSeries(seriesId, now)`; `deleteFutureOfSeries(seriesId, now, false, null)`; si `countOfSeries == 0` ⇒ `seriesStore.delete(seriesId)`; si no ⇒ `endAt(seriesId, lastOfSeries(seriesId).seriesDate())`. Si había futuras, **un** `notifier.cancelled(futuras.get(0))`.
- `.ics?scope=ALL`: `IcsWriter.writeAll(seriesForIcs(id), host, row -> "https://" + host + enlace(row))`; nombre de archivo `serie-<seriesId>.ics` (o `evento-<id>.ics` si no tiene serie).

- [ ] **Step 1: Write the failing tests**

```java
    @Test
    void deletingOnlyThisRemovesOneOccurrence() {
        createWeekly();
        assertThat(api.delete(teacher, "/api/tenant/events/" + idAt("2026-11-05T15:00:00Z"))).hasStatus(204);
        assertThat(occurrences()).hasSize(5);
        // y el alumno recibe un event.cancelled: leer la campana como en EventFlowTest.creatingAndCancellingNotifyTheCourseAfterCommit
    }

    @Test
    void deletingAllKeepsPastOccurrencesAndEndsTheSeriesThere() {
        createWeekly();
        when(clock.now()).thenReturn(Instant.parse("2026-11-08T12:00:00Z"));
        String tenth = idAt("2026-11-10T15:00:00Z");
        assertThat(api.delete(teacher, "/api/tenant/events/" + tenth + "?scope=ALL")).hasStatus(204);
        assertThat(occurrences()).extracting(e -> e.get("startsAt")).containsExactly("2026-11-03T15:00:00Z", "2026-11-05T15:00:00Z");
        assertThat(api.get(teacher, "/api/tenant/events/" + idAt("2026-11-03T15:00:00Z"))).bodyJson().extractingPath("$.series.until").isEqualTo("2026-11-05");
        // un solo event.cancelled en la campana del alumno (misma lectura que EventFlowTest)
    }

    @Test
    void deletingAllOfAFutureSeriesRemovesTheSeries() {
        String first = createWeekly();
        assertThat(api.delete(teacher, "/api/tenant/events/" + first + "?scope=ALL")).hasStatus(204);
        assertThat(occurrences()).isEmpty();
        assertThat(api.get(teacher, "/api/tenant/events/" + first)).hasStatus(404);
    }

    @Test
    void changingTheRuleRegeneratesWithoutResurrectingDeletedDays() {
        createWeekly();
        assertThat(api.delete(teacher, "/api/tenant/events/" + idAt("2026-11-10T15:00:00Z"))).hasStatus(204);   // THIS por defecto
        String first = idAt("2026-11-03T15:00:00Z");
        assertThat(api.patch(teacher, "/api/tenant/events/" + first + "?scope=ALL",
                "{\"recurrence\":{\"freq\":\"WEEKLY\",\"interval\":1,\"weekdays\":[\"TU\"],\"until\":\"2026-11-24\"}}")).hasStatusOk();
        assertThat(occurrences()).extracting(e -> e.get("startsAt")).containsExactly(
                "2026-11-03T15:00:00Z", "2026-11-17T15:00:00Z", "2026-11-24T15:00:00Z");
        assertThat(api.get(teacher, "/api/tenant/events/" + first)).bodyJson().extractingPath("$.series.until").isEqualTo("2026-11-24");
    }

    @Test
    void seriesIcsHasEveryFutureOccurrence() throws Exception {
        String first = createWeekly();
        var r = api.get(student, "/api/tenant/events/" + first + ".ics?scope=ALL");
        assertThat(r).hasStatusOk();
        String body = r.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body.split("BEGIN:VEVENT", -1)).hasSize(7);   // 6 VEVENT
        assertThat(api.get(outsider, "/api/tenant/events/" + first + ".ics?scope=ALL")).hasStatus(404);
    }
```

En `IcsWriterTest`:

```java
    @Test
    void writeAllPutsOneVeventPerRowInOneCalendar() {
        // construir dos EventStore.Row (19 componentes) a las 2026-11-03T15:00:00Z y 2026-11-10T15:00:00Z, o reutilizar el ayudante de filas del archivo
        String ics = IcsWriter.writeAll(List.of(a, b), "x.test", r -> "https://x.test/calendar?evento=" + r.id());
        assertThat(ics).startsWith("BEGIN:VCALENDAR\r\n").endsWith("END:VCALENDAR\r\n");
        assertThat(ics.split("BEGIN:VEVENT", -1)).hasSize(3);
        assertThat(ics.split("BEGIN:VCALENDAR", -1)).hasSize(2);
        assertThat(ics).contains("DTSTART:20261103T150000Z").contains("DTSTART:20261110T150000Z");
    }
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `cd backend && ./mvnw -q test -Dtest='EventSeriesFlowTest,IcsWriterTest'`
Expected: FAIL en las nuevas.

- [ ] **Step 3: Implement.** `IcsWriter`: extraer el bloque `BEGIN:VEVENT … END:VEVENT` de `write` a `private static void vevent(StringBuilder sb, EventStore.Row e, String uidDomain, String publicUrl)`; `write` = cabecera + `vevent` + pie (salida idéntica a la actual: las pruebas de la fase 1 lo garantizan); `writeAll` = cabecera (con `X-WR-TIMEZONE` de la primera fila) + un `vevent` por fila + pie. Controlador: `@RequestParam(defaultValue = "THIS") String scope` en `delete` y en `ics`; `EventService.Scope.parse(scope)`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `cd backend && ./mvnw -q test -Dtest='EventSeriesFlowTest,EventFlowTest,IcsWriterTest,CalendarBackupTest,CalendarJobsTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src
git commit -m "feat(calendar): borrar solo esta ocurrencia o toda la serie y .ics con todas las futuras

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 7: Frontend, tipos, API y lógica de la repetición

**Files:**
- Modify: `frontend/src/lib/calendar/types.ts`, `frontend/src/lib/calendar/api.ts`, `frontend/src/lib/calendar/hooks.ts`
- Create: `frontend/src/lib/calendar/recurrence.ts`
- Test: `frontend/src/lib/calendar/recurrence.test.ts`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/calendar/fixtures.ts` y todo `EventView` literal de pruebas (`grep -rln "canEdit:" frontend/src`) con `series: null, detached: false`; añadir a `fixtures.ts` una ocurrencia `weeklyOccurrence` con `series: { id: 's1', freq: 'WEEKLY', interval: 1, weekdays: ['TU', 'TH'], until: null, count: 6 }`, `detached: false`, `startsAt: '2026-11-03T15:00:00Z'`, `timezone: 'America/Guayaquil'`.
- Modify: los llamadores de `useUpdateEvent(...).mutateAsync(diff)` (`event-dialog.tsx`) y `useDeleteEvent().mutateAsync(id)` (`event-actions.tsx`) pasan `{ partial: diff, scope: 'THIS' }` y `{ id, scope: 'THIS' }` (el comportamiento nuevo llega en las Tasks 8 y 9).

**Interfaces:**
- Produces (TypeScript):

```ts
// types.ts
export type Freq = 'DAILY' | 'WEEKLY' | 'MONTHLY';
export type Weekday = 'MO' | 'TU' | 'WE' | 'TH' | 'FR' | 'SA' | 'SU';
export interface RecurrenceInput { freq: Freq; interval: number; weekdays?: Weekday[]; until?: string; count?: number }   // until 'yyyy-mm-dd'
export interface EventSeries { id: string; freq: Freq; interval: number; weekdays: Weekday[]; until: string | null; count: number | null }
export type EditScope = 'THIS' | 'ALL';
// EventView gana: series: EventSeries | null; detached: boolean
// EventInput gana: recurrence?: RecurrenceInput

// api.ts
update: (id: string, partial: Partial<EventInput>, scope: EditScope = 'THIS') => api.patch<EventView>(`tenant/events/${enc(id)}?scope=${scope}`, partial),
remove: (id: string, scope: EditScope = 'THIS') => api.delete<void>(`tenant/events/${enc(id)}?scope=${scope}`),
icsHref: (id: string, scope: EditScope = 'THIS') => `/bff/tenant/events/${enc(id)}.ics${scope === 'ALL' ? '?scope=ALL' : ''}`,

// hooks.ts
export function useUpdateEvent(id: string): UseMutationResult<EventView, Error, { partial: Partial<EventInput>; scope: EditScope }>;
export function useDeleteEvent(): UseMutationResult<void, Error, { id: string; scope: EditScope }>;

// recurrence.ts
export type RepeatKind = 'NONE' | Freq;
export interface RecurrenceDraft { kind: RepeatKind; interval: number; weekdays: Weekday[]; endKind: 'COUNT' | 'UNTIL'; count: number; until: string }
export const WEEKDAYS: readonly Weekday[];                      // ['MO','TU','WE','TH','FR','SA','SU']
export function weekdayOf(localDate: string): Weekday;          // 'yyyy-mm-dd' → día (fecha de pared: aritmética en UTC, sin zona)
export function recurrenceDraftFrom(series: EventSeries | null, startLocalDate: string): RecurrenceDraft;
export function countOccurrences(value: RecurrenceInput, startLocalDate: string): number;   // espejo de OccurrenceGenerator (sin excluidos)
export function validateRecurrence(d: RecurrenceDraft, startLocalDate: string): { error: string | null; value: RecurrenceInput | null };
export function sameRecurrence(a: RecurrenceInput | null, b: EventSeries | null): boolean;
export function recurrenceSummary(r: RecurrenceInput | EventSeries, startLocalDate: string, t: (key: string, values?: Record<string, string | number>) => string, locale: string): string;
```

Reglas de `recurrence.ts`:
- `recurrenceDraftFrom(null, start)` = `{ kind: 'NONE', interval: 1, weekdays: [weekdayOf(start)], endKind: 'COUNT', count: 10, until: start + 3 meses }`. Con serie: `kind = series.freq`, `endKind = series.until ? 'UNTIL' : 'COUNT'`, `count = series.count ?? 10`, `until = series.until ?? start + 3 meses`, `weekdays = series.weekdays` (o `[weekdayOf(start)]` si viene vacío).
- `validateRecurrence`: `NONE` ⇒ `{ error: null, value: null }`. Errores (claves de `calendar`): `recurrence.invalidCount` (count no entero o fuera de 1–100), `recurrence.invalidUntil` (until vacío, inválido o antes del inicio), `recurrence.untilTooFar` (más de 366 días), `recurrence.tooMany` (`countOccurrences > 100`). En semanal, `weekdays` = días elegidos ∪ día de inicio, en orden de `WEEKDAYS`. `value` sin claves de más: semanal con `weekdays`; diaria y mensual sin `weekdays`; con `count` o con `until`, nunca ambos.
- `sameRecurrence`: misma `freq`, `interval`, conjunto de días, `until` y `count` (los ausentes valen como `null`).
- `recurrenceSummary`: claves `calendar.recurrence.summaryDaily|summaryWeekly|summaryMonthly` con valores `{ n, days, day, end }`; `days` con `Intl.DateTimeFormat(locale, { weekday: 'long', timeZone: 'UTC' })` sobre una semana fija conocida (2024-01-01 fue lunes) unidos con `Intl.ListFormat(locale, { type: 'conjunction' })`; `day` = día del mes del inicio; `end` = `t('recurrence.endCount', { n })` o `t('recurrence.endUntil', { date })` con la fecha formateada `{ day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' }`.

- [ ] **Step 1: Write the failing tests** (`recurrence.test.ts`)

```ts
import { countOccurrences, recurrenceDraftFrom, recurrenceSummary, sameRecurrence, validateRecurrence, weekdayOf } from './recurrence';

const t = (key: string, v?: Record<string, string | number>) => `${key}${v ? JSON.stringify(v) : ''}`;

describe('recurrence', () => {
  it('knows the weekday of a wall date regardless of the browser zone', () => {
    expect(weekdayOf('2026-11-03')).toBe('TU');
    expect(weekdayOf('2027-01-31')).toBe('SU');
  });

  it('starts as "does not repeat" with the start day, 10 times, ending in three months', () => {
    expect(recurrenceDraftFrom(null, '2026-11-03')).toEqual({ kind: 'NONE', interval: 1, weekdays: ['TU'], endKind: 'COUNT', count: 10, until: '2027-02-03' });
  });

  it('loads an existing series', () => {
    const d = recurrenceDraftFrom({ id: 's', freq: 'WEEKLY', interval: 2, weekdays: ['TU', 'TH'], until: '2027-03-31', count: null }, '2026-11-03');
    expect(d).toMatchObject({ kind: 'WEEKLY', interval: 2, weekdays: ['TU', 'TH'], endKind: 'UNTIL', until: '2027-03-31' });
  });

  it('counts occurrences like the backend generator', () => {
    expect(countOccurrences({ freq: 'WEEKLY', interval: 1, weekdays: ['TU', 'TH'], until: '2026-11-19' }, '2026-11-03')).toBe(6);
    expect(countOccurrences({ freq: 'MONTHLY', interval: 1, until: '2027-07-31' }, '2027-01-31')).toBe(4);
    expect(countOccurrences({ freq: 'DAILY', interval: 2, until: '2027-01-08' }, '2027-01-04')).toBe(3);
  });

  it('validates like the backend', () => {
    const base = recurrenceDraftFrom(null, '2026-11-03');
    expect(validateRecurrence(base, '2026-11-03')).toEqual({ error: null, value: null });
    expect(validateRecurrence({ ...base, kind: 'WEEKLY' }, '2026-11-03').value).toEqual({ freq: 'WEEKLY', interval: 1, weekdays: ['TU'], count: 10 });
    expect(validateRecurrence({ ...base, kind: 'DAILY', count: 0 }, '2026-11-03').error).toBe('recurrence.invalidCount');
    expect(validateRecurrence({ ...base, kind: 'DAILY', count: 101 }, '2026-11-03').error).toBe('recurrence.invalidCount');
    expect(validateRecurrence({ ...base, kind: 'DAILY', endKind: 'UNTIL', until: '2026-11-02' }, '2026-11-03').error).toBe('recurrence.invalidUntil');
    expect(validateRecurrence({ ...base, kind: 'WEEKLY', endKind: 'UNTIL', until: '2027-11-05' }, '2026-11-03').error).toBe('recurrence.untilTooFar');
    expect(validateRecurrence({ ...base, kind: 'DAILY', endKind: 'UNTIL', until: '2027-05-20' }, '2026-11-03').error).toBe('recurrence.tooMany');
    expect(validateRecurrence({ ...base, kind: 'WEEKLY', weekdays: [] }, '2026-11-03').value?.weekdays).toEqual(['TU']);
    expect(validateRecurrence({ ...base, kind: 'WEEKLY', weekdays: ['TH'] }, '2026-11-03').value?.weekdays).toEqual(['TU', 'TH']);
    expect(validateRecurrence({ ...base, kind: 'MONTHLY' }, '2026-11-03').value).toEqual({ freq: 'MONTHLY', interval: 1, count: 10 });
  });

  it('compares a draft with the stored series', () => {
    const s = { id: 's', freq: 'WEEKLY' as const, interval: 1, weekdays: ['TU' as const, 'TH' as const], until: null, count: 6 };
    expect(sameRecurrence({ freq: 'WEEKLY', interval: 1, weekdays: ['TH', 'TU'], count: 6 }, s)).toBe(true);
    expect(sameRecurrence({ freq: 'WEEKLY', interval: 1, weekdays: ['TU'], count: 6 }, s)).toBe(false);
    expect(sameRecurrence(null, s)).toBe(false);
  });

  it('summarises the rule', () => {
    expect(recurrenceSummary({ freq: 'WEEKLY', interval: 1, weekdays: ['TU', 'TH'], count: 12 }, '2026-11-03', t, 'es')).toContain('recurrence.summaryWeekly');
    expect(recurrenceSummary({ freq: 'WEEKLY', interval: 1, weekdays: ['TU', 'TH'], count: 12 }, '2026-11-03', t, 'es')).toContain('martes y jueves');
    expect(recurrenceSummary({ freq: 'MONTHLY', interval: 1, count: 3 }, '2027-01-31', t, 'es')).toContain('"day":31');
  });
});
```

- [ ] **Step 2: Run** `cd frontend && npx vitest run src/lib/calendar/recurrence.test.ts` → FAIL (módulo inexistente).
- [ ] **Step 3: Implement** `types.ts`, `api.ts`, `hooks.ts`, `recurrence.ts`, `fixtures.ts` y los llamadores, con las firmas y reglas de arriba.
- [ ] **Step 4: Run** `npx vitest run src/lib/calendar "src/app/tenant/(app)/courses/[id]" "src/app/tenant/(app)/calendar"` y `npx tsc --noEmit -p .` → PASS y sin errores.
- [ ] **Step 5: Commit**

```bash
git add frontend/src
git commit -m "feat(calendar): tipos, API con alcance y lógica de la repetición en el frontend

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 8: Frontend, bloque «Repetir» y alcance al editar

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/calendar/recurrence-fields.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/calendar/event-dialog.tsx`
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (bloque `calendar.recurrence` y `calendar.errors.EVENT_RECURRENCE_INVALID` / `EVENT_SCOPE_INVALID`)
- Test: `frontend/src/app/tenant/(app)/courses/[id]/calendar/event-dialog.test.tsx` (ampliar)

**Interfaces:**
- Consumes: Task 7.
- Produces: `export function RecurrenceFields({ draft, onChange, startLocalDate, disabled, error, fromHere }: { draft: RecurrenceDraft; onChange: (d: RecurrenceDraft) => void; startLocalDate: string; disabled?: boolean; error?: string; fromHere?: boolean })`.

Comportamiento:
- Debajo de la duración: `Select` «Repetir» (No se repite / Cada día / Cada semana / Cada mes). Si no es «No se repite»: «Cada [1–4]» (`Select`); en semanal, chips L M X J V S D (`role="group"` con `aria-label`, botones `aria-pressed` con nombre accesible del día completo, el del inicio activo y deshabilitado); «Termina» con dos radios «El [input date]» / «Tras [input number] veces» (con `fromHere`, la etiqueta es «Tras [N] veces a partir de este evento»); el error de `validateRecurrence` bajo el bloque (`role="alert"`); una línea `recurrenceSummary(...)` con `aria-live="polite"`.
- `startLocalDate` = los 10 primeros caracteres de `draft.local` del diálogo (si está vacío, el bloque se muestra deshabilitado con «Elige primero la fecha»).
- **Crear**: si la repetición no es `NONE`, `input.recurrence = value`; un error de `validateRecurrence` bloquea el envío.
- **Editar un evento con `event.series`**: grupo de radio «Aplicar a: Solo este evento (por defecto) / Todos los eventos de la serie» encima de los botones. El bloque «Repetir» se muestra con la regla de la serie (`recurrenceDraftFrom(event.series, …)`) y deshabilitado salvo con «Todos»; con «Todos», `fromHere = true` y `diff.recurrence = value` solo si `!sameRecurrence(value, event.series)`. `mutateAsync({ partial: diff, scope })`. Con «Solo este» nunca se envía `recurrence`.
- **Editar un evento sin serie**: el bloque «Repetir» está activo; si se elige una repetición, `diff.recurrence = value` y `scope: 'ALL'` (convertir en serie).
- `KNOWN_ERRORS` del diálogo gana `EVENT_RECURRENCE_INVALID` y `EVENT_SCOPE_INVALID`.
- Textos (`es.json` / `en.json`, bajo `calendar.recurrence`): `repeat` «Repetir», `none` «No se repite», `daily` «Cada día», `weekly` «Cada semana», `monthly` «Cada mes», `every` «Cada», `weekdays` «Días», `ends` «Termina», `endsOn` «El», `endsAfter` «Tras {n} veces», `endsAfterFromHere` «Tras {n} veces a partir de este evento», `times` «veces», `pickDateFirst` «Elige primero la fecha», `summaryDaily` «Se repite cada {n, plural, one {día} other {# días}}, {end}», `summaryWeekly` «Se repite cada {n, plural, one {semana} other {# semanas}} los {days}, {end}», `summaryMonthly` «Se repite cada {n, plural, one {mes} other {# meses}} el día {day}, {end}», `endCount` «{n} veces», `endUntil` «hasta el {date}», `invalidCount` «El número de veces debe estar entre 1 y 100.», `invalidUntil` «La fecha de fin debe ser igual o posterior al inicio.», `untilTooFar` «La serie puede durar como mucho un año.», `tooMany` «La serie supera las 100 ocurrencias: acórtala.», `scope` «Aplicar a», `scopeThis` «Solo este evento», `scopeAll` «Todos los eventos de la serie», `deleteScopeAll` «Todos los eventos futuros de la serie», `pastKept` «Las ocurrencias pasadas se conservan.», `addSeriesIcs` «Añadir la serie (.ics)», `edited` «Modificado»; y las mismas claves en inglés.

- [ ] **Step 1: Write the failing tests** — abrir primero `event-dialog.test.tsx` y reutilizar sus ayudantes de render, de `fetch` y de rellenado (los nombres de abajo son orientativos):

```tsx
  it('creates a weekly series with the start day and a count', async () => {
    const spy = mockCreate();
    renderDialog();
    await fillBasics({ local: '2026-11-03T10:00' });
    await userEvent.click(screen.getByRole('combobox', { name: /Repetir/ }));
    await userEvent.click(await screen.findByRole('option', { name: 'Cada semana' }));
    await userEvent.click(screen.getByRole('button', { name: /jueves/i }));
    expect(screen.getByText(/martes y jueves/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(spy).toHaveBeenCalled());
    expect(JSON.parse(String(spy.mock.calls[0]![1]?.body)).recurrence).toEqual({ freq: 'WEEKLY', interval: 1, weekdays: ['TU', 'TH'], count: 10 });
  });

  it('editing an occurrence asks for the scope and sends THIS by default without recurrence', async () => {
    const spy = mockUpdate();
    renderDialog({ event: weeklyOccurrence });
    expect(screen.getByRole('radio', { name: 'Solo este evento' })).toBeChecked();
    expect(screen.getByRole('combobox', { name: /Repetir/ })).toBeDisabled();
    await userEvent.clear(screen.getByLabelText(/Título/));
    await userEvent.type(screen.getByLabelText(/Título/), 'Clase especial');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(spy).toHaveBeenCalled());
    expect(String(spy.mock.calls[0]![0])).toContain('scope=THIS');
    expect(JSON.parse(String(spy.mock.calls[0]![1]?.body))).not.toHaveProperty('recurrence');
  });

  it('with "all events" a changed rule is sent with scope ALL', async () => {
    const spy = mockUpdate();
    renderDialog({ event: weeklyOccurrence });
    await userEvent.click(screen.getByRole('radio', { name: 'Todos los eventos de la serie' }));
    expect(screen.getByText(/a partir de este evento/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: /lunes/i }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(spy).toHaveBeenCalled());
    expect(String(spy.mock.calls[0]![0])).toContain('scope=ALL');
    expect(JSON.parse(String(spy.mock.calls[0]![1]?.body)).recurrence.weekdays).toEqual(['MO', 'TU', 'TH']);
  });

  it('shows the count error and does not submit', async () => {
    const spy = mockCreate();
    renderDialog();
    await fillBasics({ local: '2026-11-03T10:00' });
    await userEvent.click(screen.getByRole('combobox', { name: /Repetir/ }));
    await userEvent.click(await screen.findByRole('option', { name: 'Cada día' }));
    await userEvent.clear(screen.getByLabelText(/veces/));
    await userEvent.type(screen.getByLabelText(/veces/), '150');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText(/entre 1 y 100/)).toBeInTheDocument();
    expect(spy).not.toHaveBeenCalled();
  });
```

- [ ] **Step 2: Run** `npx vitest run "src/app/tenant/(app)/courses/[id]/calendar/event-dialog.test.tsx"` → FAIL.
- [ ] **Step 3: Implement** `recurrence-fields.tsx`, los cambios del diálogo y los textos.
- [ ] **Step 4: Run** `npx vitest run "src/app/tenant/(app)/courses/[id]/calendar"`, `npx tsc --noEmit -p .` y `npm run lint` → PASS y limpios.
- [ ] **Step 5: Commit**

```bash
git add frontend
git commit -m "feat(calendar): bloque Repetir en el diálogo y elección de alcance al editar una serie

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 9: Frontend, borrar con alcance, resumen en tarjeta y detalle, `.ics` de la serie

**Files:**
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/calendar/event-actions.tsx` (`OwnerActions` y `AddMenu`)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/calendar/event-card.tsx`, `event-detail-dialog.tsx`
- Test: `frontend/src/app/tenant/(app)/courses/[id]/calendar/event-card.test.tsx` (ampliar); `event-actions.test.tsx` (crear si no existe)

**Interfaces:**
- Consumes: Tasks 7–8 (`recurrenceSummary`, `useDeleteEvent` con `{ id, scope }`, `calendarApi.icsHref(id, scope)`, textos de `calendar.recurrence`).

Comportamiento:
- **Borrar** un evento con serie: la confirmación (`AlertDialogContent`, prop `description`) lleva un grupo de radio «Solo este evento» (por defecto) / «Todos los eventos futuros de la serie» y la frase «Las ocurrencias pasadas se conservan.». Al confirmar, `remove.mutateAsync({ id: event.id, scope })`. Sin serie, la confirmación de la fase 1 sin cambios y `scope: 'THIS'`.
- **Tarjeta y detalle**: si `event.series`, icono `Repeat` (lucide, `aria-hidden`) con `recurrenceSummary(event.series, día local de event.startsAt en event.timezone, t, locale)`; con `event.detached`, una etiqueta discreta «Modificado».
- **Menú Añadir**: con serie, un elemento más «Añadir la serie (.ics)» con `calendarApi.icsHref(event.id, 'ALL')`.

- [ ] **Step 1: Write the failing tests**

```tsx
  // event-card.test.tsx (con los props y el render que ya usa ese archivo)
  it('shows the repeat summary of a series occurrence', () => {
    render(<EventCard event={weeklyOccurrence} now={NOW} timezone="America/Guayaquil" onOpen={vi.fn()} />);
    expect(screen.getByText(/Se repite cada semana/)).toBeInTheDocument();
  });

  // event-actions.test.tsx
  it('deleting a series occurrence asks for the scope and sends it', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 204 }));
    render(<OwnerActions event={{ ...weeklyOccurrence, canEdit: true }} timezone="America/Guayaquil" />);
    await userEvent.click(screen.getByRole('button', { name: 'Borrar' }));
    const dialog = await screen.findByRole('alertdialog');
    await userEvent.click(within(dialog).getByRole('radio', { name: 'Todos los eventos futuros de la serie' }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Borrar' }));
    await waitFor(() => expect(spy).toHaveBeenCalled());
    expect(String(spy.mock.calls[0]![0])).toBe(`/bff/tenant/events/${weeklyOccurrence.id}?scope=ALL`);
  });

  it('offers the series .ics', async () => {
    render(<AddMenu event={weeklyOccurrence} />);
    await userEvent.click(screen.getByRole('button', { name: 'Añadir' }));
    expect(await screen.findByRole('menuitem', { name: 'Añadir la serie (.ics)' })).toHaveAttribute('href', `/bff/tenant/events/${weeklyOccurrence.id}.ics?scope=ALL`);
  });
```

(Usar `renderWithProviders` de `@/test/render`; ajustar los nombres «Borrar» y «Añadir» a los textos reales de `es.json` si difieren.)

- [ ] **Step 2: Run** las dos pruebas → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `npx vitest run "src/app/tenant/(app)/courses/[id]" "src/app/tenant/(app)/calendar" src/lib/calendar`, `npx tsc --noEmit -p .`, `npm run lint` y `npm run build` (debe terminar en `✔ Presupuesto OK`; `/tenant/courses/[id]` ≤ 325 KB).
- [ ] **Step 5: Commit**

```bash
git add frontend
git commit -m "feat(calendar): borrar con alcance, resumen de la serie en tarjeta y detalle y .ics de la serie

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 10: Documentación de despliegue y memoria

**Files:**
- Modify: `docs/deploy.md` (sección nueva **§27 Calendario fase 2 (V33)** tras §26)
- Create: `memory/decisions/0074-calendario-fase-2-eventos-que-se-repiten.md`
- Modify: `memory/decisions/README.md`, `memory/00-index.md`, `memory/context/estado-actual.md`, `memory/tasks/backlog.md`, `memory/knowledge/aprendizajes.md`

- [ ] **Step 1: `docs/deploy.md` §27**, mismo esquema que §26:
  - **27.1 Respaldo y ensayo:** `pg_dump -Fc` a `/root/backups/pre-v33-<fecha>.dump`, copia `aulas_v33test`, aplicar `V33__event_series.sql` con `ON_ERROR_STOP=1` y comprobar `relforcerowsecurity` de `event_series`, la política `tenant_isolation`, `event_series_end_ck`, `event_series_date_uq` y que `event` conserva su recuento; borrar la copia.
  - **27.2 Despliegue:** sin variables nuevas; backend primero (Flyway 32 → 33), Workers después (el frontend nuevo manda `recurrence` y `scope`, que el backend anterior ignoraría o rechazaría).
  - **27.3 Humo:** crear una serie semanal de 3 en `testing`, verla como alumno, borrar una ocurrencia, cambiar la hora de toda la serie, descargar el `.ics?scope=ALL`.
  - **27.4 Reversión** solo si `event_series` está vacía: `ALTER TABLE event DROP COLUMN detached, DROP COLUMN series_date, DROP COLUMN series_id; DROP TABLE event_series; DELETE FROM flyway_schema_history WHERE version = '33';` y backend anterior.
- [ ] **Step 2: ADR-0074** (frontmatter `tipo: adr`, `estado: aceptada`, `fecha: 2026-10-15`, `tags: [decision, calendario, recurrencia, backend, frontend]`), con contexto, decisión (las de la spec, incluidas las dos precisiones de esta fase: hueco por **día local** `series_date` / `excluded_dates`, y «tras N veces» contado desde el ancla al regenerar) y consecuencias; wikilinks a [[0072-calendario-de-eventos-fase-1]], [[backlog]], [[estado-actual]], [[aprendizajes]].
- [ ] **Step 3: Memoria:** entrada en `decisions/README.md` e `00-index.md`; viñeta nueva al principio de `estado-actual.md` (`actualizado: 2026-10-15`) con lo implementado y la verificación; en `backlog.md`, marcar la fase 2 como implementada y añadir los diferidos que hayan salido en las revisiones; un aprendizaje si lo hubo.
- [ ] **Step 4: Commit**

```bash
git add docs/deploy.md memory
git commit -m "docs(calendar): despliegue de V33 (§27), ADR-0074 y memoria de la fase 2

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```
