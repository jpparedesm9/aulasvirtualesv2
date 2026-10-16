# Calendario fase 3B — Asistencia («Asistiré» / «No asistiré») Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** que quien es de la audiencia de un evento responda «Asistiré» o «No asistiré» por ocurrencia (o para las siguientes de la serie), que todos vean los totales y que quien edita el evento vea la lista.

**Architecture:** tabla nueva `event_attendance` (V34, RLS forzada, PK `(event_id, user_id)`, cascada al borrar el evento o el usuario) en el módulo `calendar`. Un `AttendanceStore` (JdbcClient) con un agregado por lista (`summaries`, una consulta para N eventos) que `EventService.views` usa para añadir `attendance` a cada `EventView`. Un `AttendanceService` con responder, retirar y listar asistentes, expuesto por un `AttendanceController` nuevo. En el frontend, `AttendanceButtons` en la tarjeta y el detalle, y la lista de asistentes para editores en un chunk `React.lazy` que se monta al pulsar «Ver asistentes».

**Tech Stack:** Spring Boot 3.4 / Java 21 / Spring Modulith / JdbcClient / Flyway / PostgreSQL 17 (RLS forzada); Next.js 16 / React 19 / next-intl / TanStack Query / Vitest.

**Spec:** `docs/superpowers/specs/2026-10-16-calendario-fase-3-diseno.md` (§3B «Asistencia»; aprobada el 2026-10-16). Fases previas: ADR-0072, ADR-0074, ADR-0075.

## Global Constraints

- Respuestas: **`GOING`** o **`NOT_GOING`**; sin «Tal vez», sin cupo ni lista de espera. Se puede cambiar o retirar la respuesta.
- Responde quien **ve** el evento **y** es de su audiencia: de curso, matrícula vigente en el curso y curso no oculto para él; de institución, cualquier usuario de la institución.
- Solo mientras el evento **no haya terminado** (`now < endsAt`); después, responder o retirar da **422 `EVENT_ATTENDANCE_CLOSED`**.
- Todos ven los totales; solo quien puede editar el evento ve la **lista** (nombre y respuesta) y cuántos de la audiencia no han respondido.
- Respuesta **por ocurrencia**. `scope=ALL` escribe la misma respuesta en la ocurrencia y en todas las siguientes de la serie que aún no hayan terminado.
- Responder **no avisa** a nadie.
- Tabla `event_attendance` (`tenant_id`, `event_id` FK `event` ON DELETE CASCADE, `user_id` FK `app_user` ON DELETE CASCADE, `status`, `responded_at`; PK `(event_id, user_id)`), RLS forzada; entra en el respaldo tras `event`.
- API: `PUT /api/tenant/events/{id}/attendance?scope=THIS|ALL` con `{ "status": "GOING" | "NOT_GOING" }`; `DELETE` del mismo recurso; `EventView.attendance: { going, notGoing, mine, canRespond }`; `GET /api/tenant/events/{id}/attendees` (solo editores) → `{ going: [{id, name}], notGoing: [...], noResponse: n }`.
- Listas (`/calendar`, `upcoming`): totales y respuesta propia en **una consulta por lista** (`event_id IN (...)`), no una por evento.
- Frontend: botones de alternancia «Asistiré» / «No asistiré» (`aria-pressed`) con los totales en la tarjeta y en el detalle; en el detalle, para editores, la lista de asistentes.
- Presupuesto: `/tenant/courses/[id]` ≤ **315 KB** (hoy 313); `npm run build` con «✔ Presupuesto OK». La lista de asistentes va con `React.lazy` (se monta al pulsar un botón: fuera del presupuesto según la REGLA de `frontend/scripts/check-bundle.mjs`).
- Commits en español, con `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Nunca `git stash` a secas.

### Decisiones del controlador (rulings previos a la ejecución)

- **R1 — 404 frente a 403.** La spec pide «403 a quien no ve el evento». La plataforma da **404** cuando el evento no existe o el usuario no lo ve (`EventService.require`; GET, PATCH, `.ics`), para no revelar que existe. Se mantiene: **404** a quien no ve el evento, **403** a quien lo ve pero no es de la audiencia (p. ej. un administrador que edita el curso sin estar matriculado). Coste si es incorrecto: cambiar un código de estado en un sitio.
- **R2 — `canRespond` en `attendance`.** La spec define `attendance: { going, notGoing, mine }`. Sin saber si el usuario puede responder, el frontend mostraría botones que dan 403 (editor no matriculado) o 422 (evento terminado). Se añade **`canRespond`** (es de la audiencia y el evento no terminó). La audiencia se calcula una vez por curso y lista, sin consultas por evento. Coste si es incorrecto: un campo de más en la respuesta.
- **R3 — `scope` también en `DELETE`.** La spec dice «`DELETE` del mismo recurso». Se acepta `?scope=THIS|ALL` también al retirar (simétrico con `PUT`: quien marcó «Asistiré» para toda la serie puede retirarlo de una vez). Por defecto `THIS`.
- **R4 — Regenerar una serie pierde las respuestas de las ocurrencias regeneradas.** Editar «Todos» cambiando el día, la regla o la zona regenera: borra las ocurrencias futuras y crea otras nuevas (ids nuevos), así que sus respuestas desaparecen por la cascada; la ocurrencia editada conserva las suyas. Cambiar solo la hora o el contenido («desplazar») conserva los ids y las respuestas. Se acepta y se documenta en el ADR (una regeneración son clases nuevas en otros días). Coste si es incorrecto: los alumnos vuelven a responder tras un cambio de día de la serie.
- **R5 — Los totales cuentan todas las respuestas guardadas**, también las de quien después dejó el curso; `noResponse` cuenta solo a la audiencia actual que no respondió (nunca negativo).
- **R6 — Sin respuestas y sin poder responder, no se pinta nada** (ni «0 asistirán»): la tarjeta no se llena de ceros.

## Review Focus

1. **Editor que no es de la audiencia** (administrador que edita un curso sin matrícula): `canRespond` es `false`, `PUT` da 403 y la tarjeta no muestra los botones, pero sí los totales — Task 3 (prueba de flujo) y Task 4 (prueba de componente).
2. **Evento en curso y el instante exacto de fin**: con el evento empezado y sin terminar aún se responde; con `now == endsAt` es 422 `EVENT_ATTENDANCE_CLOSED` — Task 3.
3. **`scope=ALL` desde una ocurrencia intermedia**: escribe en ella y en las siguientes no terminadas (incluidas las desprendidas); las anteriores no cambian — Task 3.
4. **Respuestas de quien deja el curso**: siguen en los totales; `noResponse` no baja de 0 ni las cuenta — Task 3.
5. **Edición «Todos» de la serie**: desplazar la hora conserva las respuestas; cambiar el día (regenerar) solo las conserva en la editada (R4) — Task 3.

---

### Task 1: Migración V34, RLS y respaldo

**Files:**
- Create: `backend/src/main/resources/db/migration/V34__event_attendance.sql`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/V34MigrationTest.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java` (lista `EXPECTED`, línea ~31)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/CalendarBackupContributor.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/CalendarBackupTest.java`

**Interfaces:**
- Consumes: tablas `event` (V32/V33), `app_user`, `tenant`; `app_current_tenant()`.
- Produces: tabla `event_attendance(tenant_id, event_id, user_id, status, responded_at)`, PK `(event_id, user_id)`, CHECK `event_attendance_status_ck`; `CalendarBackupContributor.tables()` = `event_series`, `event`, `event_attendance`.

- [ ] **Step 1: Escribir la prueba de migración (falla: la tabla no existe)**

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

/** V34: event_attendance con RLS forzada, una respuesta por usuario y evento, estado acotado y cascada desde event, app_user y tenant. */
class V34MigrationTest extends AbstractIntegrationTest {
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

    private UUID event(JdbcTemplate j, UUID tenant) {
        return j.queryForObject("INSERT INTO event(tenant_id, title, starts_at, duration_minutes, timezone, location_kind, location_url, created_by) "
                + "VALUES (?, 'Clase', now(), 60, 'UTC', 'ONLINE', 'https://zoom.us/j/1', ?) RETURNING id", UUID.class, tenant, UUID.randomUUID());
    }

    private void answer(JdbcTemplate j, UUID tenant, UUID event, UUID user, String status) {
        j.update("INSERT INTO event_attendance(tenant_id, event_id, user_id, status) VALUES (?, ?, ?, ?)", tenant, event, user, status);
    }

    @Test
    void attendanceTableHasForcedRls() {
        assertThat(jdbc.queryForObject("SELECT relforcerowsecurity FROM pg_class WHERE relname = 'event_attendance'", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_policies WHERE tablename = 'event_attendance' AND policyname = 'tenant_isolation'", Integer.class)).isEqualTo(1);
    }

    @Test
    void everyForeignKeyCascades() {
        assertThat(jdbc.queryForList("SELECT confrelid::regclass::text || ':' || confdeltype::text FROM pg_constraint "
                + "WHERE conrelid = 'event_attendance'::regclass AND contype = 'f' ORDER BY 1", String.class))
                .containsExactly("app_user:c", "event:c", "tenant:c");
    }

    @Test
    void oneAnswerPerUserAndEventWithAKnownStatusAndCascadeFromTheEvent() {
        var t = fixtures.provision("v34a");
        owner(t.tenantId(), j -> {
            UUID e = event(j, t.tenantId());
            answer(j, t.tenantId(), e, t.adminUserId(), "GOING");
            assertThat(j.queryForObject("SELECT responded_at IS NOT NULL FROM event_attendance WHERE tenant_id = ? AND event_id = ?", Boolean.class, t.tenantId(), e)).isTrue();
            assertThatThrownBy(() -> answer(j, t.tenantId(), e, t.adminUserId(), "NOT_GOING")).isInstanceOf(DataIntegrityViolationException.class); // PK
            UUID other = event(j, t.tenantId());
            assertThatThrownBy(() -> answer(j, t.tenantId(), other, t.adminUserId(), "MAYBE")).isInstanceOf(DataIntegrityViolationException.class);  // CHECK
            j.update("DELETE FROM event WHERE id = ?", e);
            assertThat(j.queryForObject("SELECT count(*) FROM event_attendance WHERE tenant_id = ? AND event_id = ?", Integer.class, t.tenantId(), e)).isZero();
            return null;
        });
    }
}
```

- [ ] **Step 2: Ejecutarla y verla fallar**

Run: `cd backend && ./mvnw -q test -Dtest=V34MigrationTest`
Expected: FAIL (`relation "event_attendance" does not exist` o `null` en `relforcerowsecurity`).

- [ ] **Step 3: Escribir la migración**

```sql
-- Calendario fase 3B: asistencia («Asistiré» / «No asistiré») por ocurrencia (spec 2026-10-16-calendario-fase-3-diseno §3B).
-- Una fila por usuario y evento; borrar el evento (o la ocurrencia), el usuario o la institución borra sus respuestas.
CREATE TABLE event_attendance (
  tenant_id    uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  event_id     uuid NOT NULL REFERENCES event(id) ON DELETE CASCADE,
  user_id      uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  status       text NOT NULL,
  responded_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (event_id, user_id),
  CONSTRAINT event_attendance_status_ck CHECK (status IN ('GOING', 'NOT_GOING'))
);
CREATE INDEX event_attendance_tenant_idx ON event_attendance (tenant_id);
CREATE INDEX event_attendance_user_idx ON event_attendance (user_id);

ALTER TABLE event_attendance ENABLE ROW LEVEL SECURITY;
ALTER TABLE event_attendance FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON event_attendance
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
```

- [ ] **Step 4: Ejecutar la prueba y verla pasar**

Run: `cd backend && ./mvnw -q test -Dtest=V34MigrationTest`
Expected: PASS (3 pruebas).

- [ ] **Step 5: Añadir la tabla al invariante de RLS**

En `RlsInvariantTest.EXPECTED`, cambiar la última línea de la lista:

```java
            "event", "event_series", "event_attendance"));
```

Run: `cd backend && ./mvnw -q test -Dtest=RlsInvariantTest`
Expected: PASS.

- [ ] **Step 6: Prueba de respaldo (falla: la tabla no está en el contribuidor)**

En `CalendarBackupTest`, sustituir `seriesAreBackedUpBeforeTheirOccurrences` por:

```java
    @Test
    void seriesThenOccurrencesThenAttendanceAreBackedUp() {
        assertThat(new CalendarBackupContributor().tables()).extracting(t -> t.name()).containsExactly("event_series", "event", "event_attendance");
    }
```

y añadir al final de la clase:

```java
    @Test
    void restoreBringsBackTheAttendanceOfAnEvent() {
        UUID tenant = t.tenantId();
        Instant start = Instant.now().plus(30, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        UUID eventId = UUID.randomUUID();
        superuser(jdbc -> {
            jdbc.update("""
                    INSERT INTO event (id, tenant_id, title, starts_at, duration_minutes, timezone, location_kind, location_url, created_by)
                    VALUES (?, ?, 'Clase', ?, 60, 'UTC', 'ONLINE', 'https://zoom.us/j/1', ?)""", eventId, tenant, Timestamp.from(start), t.adminUserId());
            jdbc.update("INSERT INTO event_attendance (tenant_id, event_id, user_id, status) VALUES (?, ?, ?, 'GOING')", tenant, eventId, t.adminUserId());
        });

        var backup = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":false}");
        assertThat(backup).hasStatus(202);
        String backupId = TenantApi.json(backup, "$.id");
        assertThat(api.get(admin, "/api/tenant/backups/" + backupId)).hasStatusOk().bodyJson().extractingPath("$.stats.event_attendance").isEqualTo(1);

        superuser(jdbc -> jdbc.update("DELETE FROM event WHERE id = ?", eventId));   // la cascada se lleva la respuesta
        superuser(jdbc -> assertThat(jdbc.queryForObject("SELECT count(*) FROM event_attendance WHERE tenant_id = ?", Integer.class, tenant)).isZero());

        var restore = api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()));
        assertThat(restore).hasStatus(202);
        assertThat(api.get(admin, "/api/tenant/backups/" + TenantApi.json(restore, "$.id"))).hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");

        superuser(jdbc -> assertThat(jdbc.queryForObject("SELECT status FROM event_attendance WHERE event_id = ? AND tenant_id = ?", String.class, eventId, tenant))
                .isEqualTo("GOING"));
    }
```

Run: `cd backend && ./mvnw -q test -Dtest=CalendarBackupTest`
Expected: FAIL en las dos pruebas nuevas (`containsExactly` y `$.stats.event_attendance` ausente).

- [ ] **Step 7: Añadir la tabla al respaldo**

`CalendarBackupContributor`:

```java
/**
 * Las series, luego los eventos y después sus respuestas de asistencia entran en el respaldo tras los cursos y las cuentas (course_id,
 * event.series_id, event_attendance.event_id y event_attendance.user_id son FK).
 */
@Component
class CalendarBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 80; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("event_series", "t.created_at, t.id"), BackupTable.of("event", "t.starts_at, t.id"),
                BackupTable.of("event_attendance", "t.event_id, t.user_id"));
    }
}
```

Run: `cd backend && ./mvnw -q test -Dtest='CalendarBackupTest,BackupFlowTest,V34MigrationTest,V33MigrationTest,RlsInvariantTest'`
Expected: PASS.

- [ ] **Step 8: Commit**

```bash
git add backend/src/main/resources/db/migration/V34__event_attendance.sql backend/src/test/java/cloud/aulasvirtuales/lms/calendar/V34MigrationTest.java backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/CalendarBackupContributor.java backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/CalendarBackupTest.java
git commit -m "feat(calendar): V34 event_attendance con RLS forzada y en el respaldo

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 2: `AttendanceStore` y `attendance` en `EventView` (una consulta por lista)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/AttendanceStore.java`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/AttendanceStoreTest.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventViews.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventAccess.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventService.java` (constructor, `view`, `views`)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/web/CalendarQueryFlowTest.java`

**Interfaces:**
- Consumes: `event_attendance` (Task 1); `TenantContext.require()`; `EventStore.Row`.
- Produces:
  - `AttendanceStore.Summary(int going, int notGoing, String mine)` con `Summary.NONE`; `AttendanceStore.Response(UUID userId, String status, Instant respondedAt)`.
  - `void AttendanceStore.upsert(Collection<UUID> eventIds, UUID userId, String status, Instant at)`
  - `int AttendanceStore.delete(Collection<UUID> eventIds, UUID userId)`
  - `Map<UUID, Summary> AttendanceStore.summaries(Collection<UUID> eventIds, UUID me)` — una sola consulta; vacío sin consulta si no hay ids.
  - `List<Response> AttendanceStore.responses(UUID eventId)`
  - `EventViews.Attendance(int going, int notGoing, String mine, boolean canRespond)`; `EventViews.Attendee(UUID id, String name)`; `EventViews.Attendees(List<Attendee> going, List<Attendee> notGoing, int noResponse)`.
  - `EventView` gana el último campo `Attendance attendance`.
  - `boolean EventAccess.isAudience(EventStore.Row e)`.

- [ ] **Step 1: Prueba del almacén (falla: la clase no existe)**

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Respuestas por usuario y evento: crear, cambiar, borrar y el agregado de una lista. */
class AttendanceStoreTest extends AbstractIntegrationTest {
    @Autowired AttendanceStore store;
    @Autowired EventStore events;
    @Autowired TestFixtures fixtures;
    @Autowired MockMvcTester mvc;
    TestFixtures.ProvisionedTenant t; UUID ana, beto;

    @BeforeEach
    void seed() {
        t = fixtures.provision("attst");
        var api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        ana = UUID.fromString(api.createUser(admin, "ana"));
        beto = UUID.fromString(api.createUser(admin, "beto"));
    }

    /** Como EventStoreTest: cada llamada al almacén abre su transacción con el tenant fijado. */
    private <T> T inTenant(java.util.function.Supplier<T> body) {
        return TenantContext.runAs(t.tenantId(), body);
    }

    private UUID event() {
        return events.insert(new EventStore.Row(null, null, "Clase", "", Instant.parse("2026-11-03T15:00:00Z"), 60, "UTC", "ONLINE",
                "https://zoom.us/j/1", null, null, t.adminUserId(), null, null, 0, null, null, null, false));
    }

    @Test
    void upsertChangesTheAnswerAndSummariesAggregateAListInOneGo() {
        inTenant(() -> {
            UUID e1 = event(), e2 = event(), e3 = event();
            store.upsert(List.of(e1, e2), ana, "GOING", Instant.parse("2026-10-20T10:00:00Z"));
            store.upsert(List.of(e1), beto, "NOT_GOING", Instant.parse("2026-10-20T10:00:00Z"));
            store.upsert(List.of(e2), ana, "NOT_GOING", Instant.parse("2026-10-21T10:00:00Z"));   // cambia la respuesta
            var s = store.summaries(List.of(e1, e2, e3), ana);
            assertThat(s.get(e1)).isEqualTo(new AttendanceStore.Summary(1, 1, "GOING"));
            assertThat(s.get(e2)).isEqualTo(new AttendanceStore.Summary(0, 1, "NOT_GOING"));
            assertThat(s).doesNotContainKey(e3);
            assertThat(store.summaries(List.of(e1), beto).get(e1).mine()).isEqualTo("NOT_GOING");
            assertThat(store.responses(e2)).extracting(AttendanceStore.Response::respondedAt).containsExactly(Instant.parse("2026-10-21T10:00:00Z"));
            assertThat(store.delete(List.of(e1, e2), ana)).isEqualTo(2);
            assertThat(store.summaries(List.of(e1, e2), ana).get(e1)).isEqualTo(new AttendanceStore.Summary(0, 1, null));
            assertThat(store.summaries(List.of(), ana)).isEmpty();
            return null;
        });
    }
}
```

Run: `cd backend && ./mvnw -q test -Dtest=AttendanceStoreTest`
Expected: FAIL de compilación (`AttendanceStore` no existe).

- [ ] **Step 2: Implementar `AttendanceStore`**

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Respuestas de asistencia ({@code GOING} / {@code NOT_GOING}) por usuario y ocurrencia. La RLS acota al tenant actual. */
@Component
public class AttendanceStore {
    /** Totales de un evento y la respuesta de quien consulta ({@code null} si no respondió). */
    public record Summary(int going, int notGoing, String mine) {
        public static final Summary NONE = new Summary(0, 0, null);
    }
    public record Response(UUID userId, String status, Instant respondedAt) { }
    private record Aggregate(UUID eventId, Summary summary) { }

    private final JdbcClient jdbc;
    public AttendanceStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** Crea o cambia la respuesta de {@code userId} en cada evento. */
    @Transactional
    public void upsert(Collection<UUID> eventIds, UUID userId, String status, Instant at) {
        for (UUID eventId : eventIds) {
            jdbc.sql("""
                    INSERT INTO event_attendance (tenant_id, event_id, user_id, status, responded_at)
                    VALUES (:tenant, :event, :user, :status, :at)
                    ON CONFLICT (event_id, user_id) DO UPDATE SET status = EXCLUDED.status, responded_at = EXCLUDED.responded_at""")
                    .param("tenant", TenantContext.require()).param("event", eventId).param("user", userId).param("status", status)
                    .param("at", at.atOffset(ZoneOffset.UTC)).update();
        }
    }

    /** Retira la respuesta de {@code userId} en esos eventos; devuelve cuántas había. */
    @Transactional
    public int delete(Collection<UUID> eventIds, UUID userId) {
        if (eventIds.isEmpty()) return 0;
        return jdbc.sql("DELETE FROM event_attendance WHERE user_id = :user AND event_id IN (:events)")
                .param("user", userId).param("events", List.copyOf(eventIds)).update();
    }

    /**
     * Totales y respuesta de {@code me} de cada evento en UNA consulta (las listas del calendario no hacen una por evento). Un evento
     * sin respuestas no aparece: usar {@link Summary#NONE}. Sin ids no se consulta.
     */
    @Transactional(readOnly = true)
    public Map<UUID, Summary> summaries(Collection<UUID> eventIds, UUID me) {
        if (eventIds.isEmpty()) return Map.of();
        return jdbc.sql("""
                SELECT event_id,
                       count(*) FILTER (WHERE status = 'GOING')     AS going,
                       count(*) FILTER (WHERE status = 'NOT_GOING') AS not_going,
                       max(status) FILTER (WHERE user_id = :me)     AS mine
                  FROM event_attendance
                 WHERE event_id IN (:events)
                 GROUP BY event_id""")
                .param("me", me).param("events", List.copyOf(eventIds))
                .query((rs, i) -> new Aggregate(rs.getObject("event_id", UUID.class),
                        new Summary(rs.getInt("going"), rs.getInt("not_going"), rs.getString("mine"))))
                .list().stream().collect(Collectors.toMap(Aggregate::eventId, Aggregate::summary));
    }

    /** Las respuestas de un evento, de la más antigua a la más reciente. */
    @Transactional(readOnly = true)
    public List<Response> responses(UUID eventId) {
        return jdbc.sql("SELECT user_id, status, responded_at FROM event_attendance WHERE event_id = :e ORDER BY responded_at, user_id")
                .param("e", eventId).query(AttendanceStore::response).list();
    }

    private static Response response(ResultSet rs, int i) throws SQLException {
        return new Response(rs.getObject("user_id", UUID.class), rs.getString("status"), rs.getObject("responded_at", OffsetDateTime.class).toInstant());
    }
}
```

Run: `cd backend && ./mvnw -q test -Dtest=AttendanceStoreTest`
Expected: PASS.

- [ ] **Step 3: Prueba de la vista y de la consulta única (falla: `attendance` no existe en la vista)**

En `CalendarQueryFlowTest`:
- añadir el campo `@MockitoSpyBean AttendanceStore attendance;` junto a `@MockitoSpyBean EventService events;` (import `cloud.aulasvirtuales.lms.calendar.internal.AttendanceStore`);
- añadir la prueba:

```java
    @Test
    void theRangeCarriesAttendanceWithOneAggregateQuery() {
        for (int d = 3; d <= 5; d++) api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT.replace("2026-11-03", "2026-11-0" + d));
        String first = TenantApi.<List<String>>json(api.get(student, "/api/tenant/calendar?" + NOVEMBER), "$.events[*].id").get(0);
        superuser(jdbc -> jdbc.update("INSERT INTO event_attendance (tenant_id, event_id, user_id, status) VALUES (?, ?, ?, 'GOING')",
                t.tenantId(), UUID.fromString(first), studentId));
        clearInvocations(attendance);
        var r = api.get(student, "/api/tenant/calendar?" + NOVEMBER);
        assertThat(r).hasStatusOk();
        verify(attendance, times(1)).summaries(argThat(ids -> ids.size() == 3), eq(studentId));
        verify(attendance, never()).responses(any());
        assertThat(TenantApi.<Integer>json(r, "$.events[0].attendance.going")).isEqualTo(1);
        assertThat(TenantApi.<String>json(r, "$.events[0].attendance.mine")).isEqualTo("GOING");
        assertThat(TenantApi.<Boolean>json(r, "$.events[0].attendance.canRespond")).isTrue();
        assertThat(TenantApi.<Integer>json(r, "$.events[1].attendance.going")).isZero();
        assertThat(TenantApi.<Object>json(r, "$.events[1].attendance.mine")).isNull();
        // el profesor matriculado también es de la audiencia; un administrador que no es del curso lo ve pero no responde (R2)
        assertThat(TenantApi.<Boolean>json(api.get(teacher, "/api/tenant/calendar?" + NOVEMBER), "$.events[0].attendance.canRespond")).isTrue();
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/tenant/calendar?" + NOVEMBER + "&courseId=" + courseId), "$.events[0].attendance.canRespond")).isFalse();
    }
```

Para `superuser(...)`, copiar en la clase el ayudante de `CalendarBackupTest` (conexión `SingleConnectionDataSource` con las credenciales de Flyway, `Consumer<JdbcTemplate>`); `eq`, `any` y `never` vienen de `org.mockito.ArgumentMatchers` / `org.mockito.Mockito`. Si el administrador de la prueba no ve el curso en `/api/tenant/calendar` (no es editor del curso), comprobar `canRespond` con `GET /api/tenant/events/{id}` en su lugar: lo que se prueba es que quien lo ve sin matrícula tiene `false`.

Run: `cd backend && ./mvnw -q test -Dtest=CalendarQueryFlowTest`
Expected: FAIL (`attendance` no está en el JSON).

- [ ] **Step 4: Vistas, audiencia y `views` con un agregado**

`EventViews.java` (completo):

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class EventViews {
    public record Author(UUID id, String name) { }
    public record EventView(UUID id, UUID courseId, String courseName, String title, String description, Instant startsAt, Instant endsAt,
                            int durationMinutes, String timezone, String locationKind, String locationUrl, String locationAddress,
                            String coverUrl, Author createdBy, boolean canEdit, int sequence,
                            SeriesView series, boolean detached, Attendance attendance) { }
    /** {@code startDate}: día local del ancla de la regla (el resumen y «tras N veces» cuentan desde él). */
    public record SeriesView(UUID id, String freq, int interval, List<String> weekdays, LocalDate until, Integer count, LocalDate startDate) { }
    /**
     * Totales de asistencia (todas las respuestas guardadas), la respuesta propia ({@code GOING}, {@code NOT_GOING} o nula) y si quien
     * consulta puede responder ahora: es de la audiencia y el evento no terminó.
     */
    public record Attendance(int going, int notGoing, String mine, boolean canRespond) { }
    public record Attendee(UUID id, String name) { }
    /** Lista para quien edita el evento: quién asistirá, quién no y cuántos de la audiencia actual no respondieron. */
    public record Attendees(List<Attendee> going, List<Attendee> notGoing, int noResponse) { }
    private EventViews() { }
}
```

`EventAccess`: añadir tras `canEdit`:

```java
    /**
     * ¿Es el usuario ACTUAL de la audiencia del evento (puede responder a la asistencia)? De institución: cualquiera de la institución.
     * De curso: matrícula vigente y curso no oculto para él (un editor sin matrícula lo ve pero no es de la audiencia).
     */
    boolean isAudience(EventStore.Row e) {
        if (e.courseId() == null) return true;
        UUID me = currentUser();
        return !courses.isHiddenFor(e.courseId(), me) && enrollments.isEnrolled(me, e.courseId());
    }
```

`EventService`:
- campo y constructor: añadir `AttendanceStore attendance` como último parámetro (`private final AttendanceStore attendance;`, asignado en el constructor);
- sustituir `view(EventStore.Row e)`, `views(...)` y el `view(e, seriesById)` privado por:

```java
    public EventView view(EventStore.Row e) { return views(List.of(e)).get(0); }

    /**
     * Vistas de una lista: cada serie se lee una sola vez, la asistencia de todos los eventos sale de UNA consulta y la audiencia se
     * calcula una vez por curso (la clave {@code null} es la institución).
     */
    public List<EventView> views(List<EventStore.Row> rows) {
        if (rows.isEmpty()) return List.of();
        Map<UUID, SeriesView> seriesById = new HashMap<>();
        Map<UUID, AttendanceStore.Summary> summaries = attendance.summaries(rows.stream().map(EventStore.Row::id).toList(), access.currentUser());
        Map<UUID, Boolean> audienceByCourse = new HashMap<>();
        Instant now = clock.now();
        return rows.stream().map(r -> {
            AttendanceStore.Summary s = summaries.getOrDefault(r.id(), AttendanceStore.Summary.NONE);
            boolean member = audienceByCourse.computeIfAbsent(r.courseId(), c -> access.isAudience(r));
            return view(r, seriesById, new EventViews.Attendance(s.going(), s.notGoing(), s.mine(), member && now.isBefore(r.endsAt())));
        }).toList();
    }

    private EventView view(EventStore.Row e, Map<UUID, SeriesView> seriesById, EventViews.Attendance attendance) {
        // … cuerpo actual sin cambios hasta el return …
        return new EventView(e.id(), e.courseId(), courseName, e.title(), e.description(), e.startsAt(), e.endsAt(), e.durationMinutes(), e.timezone(),
                e.locationKind(), e.locationUrl(), e.locationAddress(), cover, new Author(e.createdBy(), author), access.canEdit(e), e.sequence(),
                series, e.detached(), attendance);
    }
```

(import `java.time.Instant` ya está; añadir el de `EventViews.Attendance` si se usa sin calificar.)

Run: `cd backend && ./mvnw -q test -Dtest='CalendarQueryFlowTest,AttendanceStoreTest,EventFlowTest,EventSeriesFlowTest'`
Expected: PASS (las existentes siguen verdes: `views` sigue siendo el único punto de construcción).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/AttendanceStore.java backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/AttendanceStoreTest.java backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventViews.java backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventAccess.java backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventService.java backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/web/CalendarQueryFlowTest.java
git commit -m "feat(calendar): totales y respuesta propia de asistencia en EventView, una consulta por lista

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 3: Responder, retirar y lista de asistentes (servicio, API y errores)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/AttendanceService.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/web/AttendanceController.java`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/web/AttendanceFlowTest.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventStore.java` (método `seriesFrom`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java` (tras `EVENT_SCOPE_INVALID`)
- Modify: `backend/src/main/resources/messages.properties`, `backend/src/main/resources/messages_en.properties` (tras `error.event.scope-invalid`)

**Interfaces:**
- Consumes: `AttendanceStore` (Task 2), `EventAccess.isAudience`/`canEdit`, `EventService.require`/`view`/`Scope`, `EventAudience.recipients(Row, UUID)`, `UserAccounts.findAllById`, `CalendarClock`.
- Produces:
  - `AttendanceService.Status { GOING, NOT_GOING }` con `Status.parse(String)` (desconocido ⇒ 422 `VALIDATION`).
  - `EventView AttendanceService.respond(UUID eventId, Status status, EventService.Scope scope)`
  - `void AttendanceService.withdraw(UUID eventId, EventService.Scope scope)`
  - `EventViews.Attendees AttendanceService.attendees(UUID eventId)`
  - `List<EventStore.Row> EventStore.seriesFrom(UUID seriesId, Instant from)` (`starts_at >= from`, orden por inicio)
  - `ErrorCode.EVENT_ATTENDANCE_CLOSED` (422, `error.event.attendance-closed`)
  - HTTP: `PUT /api/tenant/events/{id}/attendance?scope=` → 200 `EventView`; `DELETE /api/tenant/events/{id}/attendance?scope=` → 204; `GET /api/tenant/events/{id}/attendees` → 200 `Attendees`.

- [ ] **Step 1: Pruebas de flujo (fallan: 404/405 en las rutas nuevas)**

```java
package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.CalendarClock;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Asistencia: responder, cambiar, retirar, quién puede, cuándo se cierra, «también las siguientes» y la lista para editores. */
class AttendanceFlowTest extends AbstractIntegrationTest {
    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    @MockitoBean CalendarClock clock;
    TestFixtures.ProvisionedTenant t; TenantApi api; String admin, teacher, student, student2, outsider, courseId; UUID studentId, student2Id;

    static final String EVENT = """
            {"title":"Clase en vivo","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123"}""";
    static final String WEEKLY = """
            {"title":"Clase semanal","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,"timezone":"America/Guayaquil",
             "locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123",
             "recurrence":{"freq":"WEEKLY","interval":1,"weekdays":["TU"],"count":4}}""";
    static final String GOING = "{\"status\":\"GOING\"}", NOT_GOING = "{\"status\":\"NOT_GOING\"}";

    @BeforeEach
    void seed() {
        when(clock.now()).thenReturn(Instant.parse("2026-10-15T12:00:00Z"));
        t = fixtures.provision("att");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"AT1\",\"fullName\":\"Asistencia 1\"}"), "$.id");
        UUID teacherId = UUID.fromString(api.createUser(admin, "profe"));
        studentId = UUID.fromString(api.createUser(admin, "alumna"));
        student2Id = UUID.fromString(api.createUser(admin, "alumno"));
        api.createUser(admin, "ajeno");
        enrol(teacherId, "teacher");
        enrol(studentId, "student");
        enrol(student2Id, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        student2 = api.login("alumno", "ClaveUser123");
        outsider = api.login("ajeno", "ClaveUser123");
    }

    /** Como CalendarQueryFlowTest: no dejar instituciones sueltas para las pruebas de migración que cuentan filas. */
    @AfterEach
    void cleanUp() {
        if (t != null) superuser(j -> j.update("DELETE FROM tenant WHERE id = ?", t.tenantId()));
    }

    private void superuser(Consumer<JdbcTemplate> work) {
        var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"), true);
        try { work.accept(new JdbcTemplate(ds)); } finally { ds.destroy(); }
    }

    private void enrol(UUID userId, String roleCode) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, roleCode))).hasStatus(201);
    }

    private String create(String body) { return TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", body), "$.id"); }
    private String attendance(String id, String scope) { return "/api/tenant/events/" + id + "/attendance?scope=" + scope; }

    @Test
    void respondChangeAndWithdraw() {
        String id = create(EVENT);
        var r = api.put(student, attendance(id, "THIS"), GOING);
        assertThat(r).hasStatusOk();
        assertThat(r).headers().hasValue("Cache-Control", "no-store");
        assertThat(TenantApi.<Integer>json(r, "$.attendance.going")).isEqualTo(1);
        assertThat(TenantApi.<String>json(r, "$.attendance.mine")).isEqualTo("GOING");
        assertThat(TenantApi.<String>json(api.put(student, attendance(id, "THIS"), NOT_GOING), "$.attendance.mine")).isEqualTo("NOT_GOING");
        api.put(student2, attendance(id, "THIS"), GOING);
        var seen = api.get(student2, "/api/tenant/events/" + id);
        assertThat(TenantApi.<Integer>json(seen, "$.attendance.going")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(seen, "$.attendance.notGoing")).isEqualTo(1);
        assertThat(api.delete(student, attendance(id, "THIS"))).hasStatus(204);
        assertThat(TenantApi.<Object>json(api.get(student, "/api/tenant/events/" + id), "$.attendance.mine")).isNull();
        assertThat(api.put(student, attendance(id, "THIS"), "{\"status\":\"MAYBE\"}")).hasStatus(422);
        assertThat(api.put(student, attendance(id, "SOME"), GOING)).hasStatus(422);
    }

    @Test
    void whoCanAnswer() {
        String id = create(EVENT);
        assertThat(api.put(outsider, attendance(id, "THIS"), GOING)).hasStatus(404);       // no lo ve (R1)
        assertThat(api.put(admin, attendance(id, "THIS"), GOING)).hasStatus(403);          // lo ve sin matrícula (R1, Review Focus 1)
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/tenant/events/" + id), "$.attendance.canRespond")).isFalse();
        assertThat(api.put(teacher, attendance(id, "THIS"), GOING)).hasStatusOk();          // el profesor matriculado es de la audiencia
        String inst = TenantApi.json(api.post(admin, "/api/tenant/events", EVENT), "$.id");
        assertThat(api.put(outsider, attendance(inst, "THIS"), GOING)).hasStatusOk();       // de institución: cualquiera
    }

    @Test
    void answersCloseWhenTheEventEnds() {
        String id = create(EVENT);
        when(clock.now()).thenReturn(Instant.parse("2026-11-03T15:30:00Z"));               // en curso: aún se responde
        assertThat(api.put(student, attendance(id, "THIS"), GOING)).hasStatusOk();
        when(clock.now()).thenReturn(Instant.parse("2026-11-03T16:00:00Z"));               // fin exacto: cerrado (Review Focus 2)
        assertThat(api.put(student, attendance(id, "THIS"), NOT_GOING)).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("EVENT_ATTENDANCE_CLOSED");
        assertThat(api.delete(student, attendance(id, "THIS"))).hasStatus(422);
        var seen = api.get(student, "/api/tenant/events/" + id);
        assertThat(TenantApi.<String>json(seen, "$.attendance.mine")).isEqualTo("GOING");   // congelada
        assertThat(TenantApi.<Boolean>json(seen, "$.attendance.canRespond")).isFalse();
    }

    @Test
    void allAnswersThisAndTheNextOccurrencesThatHaveNotEnded() {
        create(WEEKLY);
        List<String> ids = TenantApi.json(api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z"), "$.events[*].id");
        assertThat(ids).hasSize(4);
        // la tercera se edita aparte (desprendida): «también las siguientes» la incluye igual
        assertThat(api.patch(teacher, "/api/tenant/events/" + ids.get(2) + "?scope=THIS", "{\"title\":\"Repaso\"}")).hasStatusOk();
        when(clock.now()).thenReturn(Instant.parse("2026-11-09T12:00:00Z"));                // la primera ya terminó
        assertThat(api.put(student, attendance(ids.get(1), "ALL"), GOING)).hasStatusOk();
        List<Object> mine = TenantApi.json(api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z"), "$.events[*].attendance.mine");
        assertThat(mine).containsExactly(null, "GOING", "GOING", "GOING");                  // la anterior no cambia (Review Focus 3)
        assertThat(api.delete(student, attendance(ids.get(2), "ALL"))).hasStatus(204);     // R3: retirar también admite ALL
        mine = TenantApi.json(api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z"), "$.events[*].attendance.mine");
        assertThat(mine).containsExactly(null, "GOING", null, null);
    }

    @Test
    void attendeesListIsForEditorsOnlyAndCountsTheCurrentAudience() {
        String id = create(EVENT);
        api.put(student, attendance(id, "THIS"), GOING);
        api.put(teacher, attendance(id, "THIS"), NOT_GOING);
        assertThat(api.get(student, "/api/tenant/events/" + id + "/attendees")).hasStatus(403);
        assertThat(api.get(outsider, "/api/tenant/events/" + id + "/attendees")).hasStatus(404);
        var r = api.get(teacher, "/api/tenant/events/" + id + "/attendees");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(r, "$.going[*].name")).hasSize(1);
        assertThat(TenantApi.<List<String>>json(r, "$.going[*].id")).containsExactly(studentId.toString());
        assertThat(TenantApi.<List<String>>json(r, "$.notGoing[*].id")).hasSize(1);
        assertThat(TenantApi.<Integer>json(r, "$.noResponse")).isEqualTo(1);               // alumno2
        // quien respondió y deja el curso sigue en los totales; noResponse solo cuenta a la audiencia actual (R5, Review Focus 4)
        superuser(j -> j.update("DELETE FROM enrollment WHERE user_id = ?", studentId));
        r = api.get(teacher, "/api/tenant/events/" + id + "/attendees");
        assertThat(TenantApi.<List<String>>json(r, "$.going[*].id")).containsExactly(studentId.toString());
        assertThat(TenantApi.<Integer>json(r, "$.noResponse")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(api.get(teacher, "/api/tenant/events/" + id), "$.attendance.going")).isEqualTo(1);
    }

    @Test
    void deletingAnOccurrenceDeletesItsAnswersAndSeriesEditsFollowR4() {
        create(WEEKLY);
        List<String> ids = TenantApi.json(api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z"), "$.events[*].id");
        assertThat(api.put(student, attendance(ids.get(0), "ALL"), GOING)).hasStatusOk();
        assertThat(api.delete(teacher, "/api/tenant/events/" + ids.get(3) + "?scope=THIS")).hasStatus(204);
        superuser(j -> assertThat(j.queryForObject("SELECT count(*) FROM event_attendance WHERE event_id = ?", Integer.class, UUID.fromString(ids.get(3)))).isZero());
        // desplazar la hora de toda la serie conserva ids y respuestas
        assertThat(api.patch(teacher, "/api/tenant/events/" + ids.get(0) + "?scope=ALL", "{\"startsAt\":\"2026-11-03T16:00:00Z\"}")).hasStatusOk();
        List<Object> mine = TenantApi.json(api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z"), "$.events[*].attendance.mine");
        assertThat(mine).containsExactly("GOING", "GOING", "GOING");
        // cambiar el día regenera: solo la editada conserva su respuesta (R4, Review Focus 5)
        assertThat(api.patch(teacher, "/api/tenant/events/" + ids.get(0) + "?scope=ALL", "{\"startsAt\":\"2026-11-04T16:00:00Z\"}")).hasStatusOk();
        var after = api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z");
        List<String> afterIds = TenantApi.json(after, "$.events[*].id");
        List<Object> afterMine = TenantApi.json(after, "$.events[*].attendance.mine");
        assertThat(afterMine.get(afterIds.indexOf(ids.get(0)))).isEqualTo("GOING");
        assertThat(afterMine.stream().filter("GOING"::equals).count()).isEqualTo(1);
    }
}
```

> Si `DELETE FROM enrollment WHERE user_id = ?` no es la forma de anular una matrícula en esta base (p. ej. hay estado o fin de ventana), usar el endpoint de baja de matrícula que use `EnrollmentFlowTest`; lo que importa es que `isEnrolled` pase a falso. La regeneración del último caso sigue la semántica de `EventService.regenerate` (fase 2): si la serie resultante tiene otro número de ocurrencias, solo se comprueba lo escrito arriba.

Run: `cd backend && ./mvnw -q test -Dtest=AttendanceFlowTest`
Expected: FAIL (404/405 en `/attendance` y `/attendees`).

- [ ] **Step 2: Código de error y mensajes**

`ErrorCode`, tras `EVENT_SCOPE_INVALID(...)`:

```java
    EVENT_ATTENDANCE_CLOSED(HttpStatus.UNPROCESSABLE_CONTENT, "error.event.attendance-closed"),
```

`messages.properties`, tras `error.event.scope-invalid`:

```properties
error.event.attendance-closed=El evento ya terminó: la asistencia no se puede cambiar.
```

`messages_en.properties`, tras `error.event.scope-invalid`:

```properties
error.event.attendance-closed=The event is over: attendance can no longer be changed.
```

- [ ] **Step 3: `EventStore.seriesFrom`**

Tras `futureOfSeries`:

```java
    /** Ocurrencias de la serie que empiezan en {@code from} o después (también las desprendidas), por inicio. */
    @Transactional(readOnly = true)
    public List<Row> seriesFrom(UUID seriesId, Instant from) {
        return jdbc.sql(SELECT + " WHERE series_id = :s AND starts_at >= :from ORDER BY starts_at, id")
                .param("s", seriesId).param("from", odt(from)).query(EventStore::map).list();
    }
```

- [ ] **Step 4: `AttendanceService`**

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.internal.EventViews.Attendee;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.Attendees;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.EventView;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Asistencia a un evento («Asistiré» / «No asistiré»), por ocurrencia. Responde quien ve el evento (si no, 404) y es de su audiencia
 * (si no, 403; ver {@link EventAccess#isAudience}) mientras no haya terminado (si no, 422 {@code EVENT_ATTENDANCE_CLOSED}). {@code ALL} en
 * una serie: esta ocurrencia y las siguientes que aún no terminaron. Responder no avisa a nadie.
 */
@Service
public class AttendanceService {
    public enum Status {
        GOING, NOT_GOING;
        /** Desconocido ⇒ 422 {@code VALIDATION}. */
        public static Status parse(String v) {
            for (Status s : values()) if (s.name().equals(v)) return s;
            throw new DomainException(ErrorCode.VALIDATION);
        }
    }

    private static final Comparator<Attendee> BY_NAME = Comparator.comparing(Attendee::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Attendee::id);

    private final EventService events; private final EventStore store; private final AttendanceStore attendance; private final EventAccess access;
    private final EventAudience audience; private final UserAccounts users; private final CalendarClock clock;

    public AttendanceService(EventService events, EventStore store, AttendanceStore attendance, EventAccess access, EventAudience audience,
                             UserAccounts users, CalendarClock clock) {
        this.events = events; this.store = store; this.attendance = attendance; this.access = access; this.audience = audience;
        this.users = users; this.clock = clock;
    }

    @Transactional
    public EventView respond(UUID eventId, Status status, EventService.Scope scope) {
        EventStore.Row e = requireOpen(eventId);
        attendance.upsert(targets(e, scope), access.currentUser(), status.name(), clock.now());
        return events.view(e);
    }

    @Transactional
    public void withdraw(UUID eventId, EventService.Scope scope) {
        EventStore.Row e = requireOpen(eventId);
        attendance.delete(targets(e, scope), access.currentUser());
    }

    /** Lista para quien edita el evento (si no, 403): nombres por orden alfabético y cuántos de la audiencia actual no respondieron. */
    @Transactional(readOnly = true)
    public Attendees attendees(UUID eventId) {
        EventStore.Row e = events.require(eventId);
        if (!access.canEdit(e)) throw new DomainException(ErrorCode.FORBIDDEN);
        List<AttendanceStore.Response> responses = attendance.responses(e.id());
        Map<UUID, String> names = users.findAllById(responses.stream().map(AttendanceStore.Response::userId).toList()).stream()
                .collect(Collectors.toMap(UserAccount::id, UserAccount::displayName));
        List<Attendee> going = attendeesWith(responses, names, Status.GOING), notGoing = attendeesWith(responses, names, Status.NOT_GOING);
        Set<UUID> answered = responses.stream().map(AttendanceStore.Response::userId).collect(Collectors.toSet());
        int noResponse = (int) audience.recipients(e, null).stream().filter(u -> !answered.contains(u)).count();
        return new Attendees(going, notGoing, noResponse);
    }

    private static List<Attendee> attendeesWith(List<AttendanceStore.Response> responses, Map<UUID, String> names, Status status) {
        return responses.stream().filter(r -> status.name().equals(r.status()))
                .map(r -> new Attendee(r.userId(), names.getOrDefault(r.userId(), ""))).sorted(BY_NAME).toList();
    }

    /** 404 si no lo ve, 403 si no es de la audiencia, 422 si ya terminó. */
    private EventStore.Row requireOpen(UUID eventId) {
        EventStore.Row e = events.require(eventId);
        if (!access.isAudience(e)) throw new DomainException(ErrorCode.FORBIDDEN);
        if (!clock.now().isBefore(e.endsAt())) throw new DomainException(ErrorCode.EVENT_ATTENDANCE_CLOSED);
        return e;
    }

    /** {@code THIS} o evento suelto: solo él. {@code ALL} en una serie: él y las siguientes ocurrencias que aún no terminaron. */
    private List<UUID> targets(EventStore.Row e, EventService.Scope scope) {
        if (scope == EventService.Scope.THIS || e.seriesId() == null) return List.of(e.id());
        Instant now = clock.now();
        return store.seriesFrom(e.seriesId(), e.startsAt()).stream().filter(o -> o.endsAt().isAfter(now)).map(EventStore.Row::id).toList();
    }
}
```

- [ ] **Step 5: `AttendanceController`**

```java
package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.AttendanceService;
import cloud.aulasvirtuales.lms.calendar.internal.EventService;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.Attendees;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.EventView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Asistencia a un evento: responder o retirar la respuesta (esta ocurrencia o también las siguientes) y la lista para quien lo edita. */
@RestController
@PreAuthorize("hasRole('USER')")
public class AttendanceController {
    public record AttendanceBody(@NotBlank(message = "{validation.required}") String status) { }

    private final AttendanceService attendance;
    public AttendanceController(AttendanceService attendance) { this.attendance = attendance; }

    @PutMapping("/api/tenant/events/{id}/attendance")
    public ResponseEntity<EventView> respond(@PathVariable UUID id, @RequestParam(defaultValue = "THIS") String scope,
                                             @Valid @RequestBody AttendanceBody body) {
        EventService.Scope s = EventService.Scope.parse(scope);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(attendance.respond(id, AttendanceService.Status.parse(body.status()), s));
    }

    @DeleteMapping("/api/tenant/events/{id}/attendance")
    public ResponseEntity<Void> withdraw(@PathVariable UUID id, @RequestParam(defaultValue = "THIS") String scope) {
        attendance.withdraw(id, EventService.Scope.parse(scope));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/tenant/events/{id}/attendees")
    public ResponseEntity<Attendees> attendees(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(attendance.attendees(id));
    }
}
```

- [ ] **Step 6: Ejecutar las pruebas del calendario y la arquitectura de módulos**

Run: `cd backend && ./mvnw -q test -Dtest='AttendanceFlowTest,EventFlowTest,EventSeriesFlowTest,CalendarQueryFlowTest,CalendarJobsTest,*Modul*'`
Expected: PASS. (Si una prueba compara las claves de los mensajes en ambos idiomas, debe seguir verde con las dos líneas añadidas.)

Después la suite completa del backend:

Run: `cd backend && ./mvnw -q test`
Expected: PASS salvo los intermitentes conocidos (LedgerServiceTest, MemberLifecycleTest.aRefund…, MailDispatcherTest.closeWaits…, BillingReconcilerTest); si alguno falla, reejecutarlo solo y anotarlo en el informe.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/AttendanceService.java backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/web/AttendanceController.java backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/web/AttendanceFlowTest.java backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventStore.java backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java backend/src/main/resources/messages.properties backend/src/main/resources/messages_en.properties
git commit -m "feat(calendar): responder, retirar y lista de asistentes por ocurrencia (scope THIS|ALL)

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 4: Frontend — tipos, cliente, hooks y botones de asistencia

**Files:**
- Modify: `frontend/src/lib/calendar/types.ts`
- Modify: `frontend/src/lib/calendar/api.ts`, `frontend/src/lib/calendar/api.test.ts`
- Modify: `frontend/src/lib/calendar/hooks.ts`
- Create: `frontend/src/app/tenant/(app)/courses/[id]/calendar/attendance.tsx`
- Create: `frontend/src/app/tenant/(app)/courses/[id]/calendar/attendance.test.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/calendar/fixtures.ts`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/calendar/event-card.tsx`, `event-card.test.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/calendar/event-detail-dialog.tsx`
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (`calendar.attendance`)

**Interfaces:**
- Consumes: HTTP de Task 3 a través del BFF (`/bff/tenant/events/{id}/attendance?scope=`, `/bff/tenant/events/{id}/attendees`).
- Produces:
  - `type AttendanceStatus = 'GOING' | 'NOT_GOING'`; `interface AttendanceSummary { going: number; notGoing: number; mine: AttendanceStatus | null; canRespond: boolean }`; `EventView.attendance: AttendanceSummary`; `interface Attendee { id: string; name: string }`; `interface Attendees { going: Attendee[]; notGoing: Attendee[]; noResponse: number }`.
  - `calendarApi.respond(id, status, scope)`, `calendarApi.withdraw(id, scope)`, `calendarApi.attendees(id)`.
  - `useRespond()` (mutación `{ id, status: AttendanceStatus | null, scope }`; `null` retira) y `useAttendees(id)`.
  - `AttendanceButtons({ event })` en `attendance.tsx`.

- [ ] **Step 1: Tipos y fixture**

`types.ts`, antes de `EventView`:

```ts
export type AttendanceStatus = 'GOING' | 'NOT_GOING';

/** Totales de asistencia, la respuesta propia y si quien mira puede responder ahora (es de la audiencia y el evento no terminó). */
export interface AttendanceSummary {
  going: number;
  notGoing: number;
  mine: AttendanceStatus | null;
  canRespond: boolean;
}

export interface Attendee {
  id: string;
  name: string;
}

/** Lista para quien edita el evento: quién asistirá, quién no y cuántos de la audiencia no respondieron. */
export interface Attendees {
  going: Attendee[];
  notGoing: Attendee[];
  noResponse: number;
}
```

y en `EventView`, tras `detached`:

```ts
  attendance: AttendanceSummary;
```

`fixtures.ts`: en `event(...)`, antes de `...over`, añadir `attendance: { going: 0, notGoing: 0, mine: null, canRespond: false },`.

- [ ] **Step 2: Prueba del cliente (falla: métodos inexistentes)**

Añadir a `api.test.ts` (siguiendo el estilo del fichero: espía de `fetch` y URL de cada llamada):

```ts
describe('attendance', () => {
  it('answers with PUT and the scope, withdraws with DELETE and lists attendees', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({}));
    await calendarApi.respond('e1', 'GOING', 'ALL');
    expect(String(spy.mock.calls[0]![0])).toBe('/bff/tenant/events/e1/attendance?scope=ALL');
    expect(spy.mock.calls[0]![1]).toMatchObject({ method: 'PUT' });
    expect(JSON.parse(String(spy.mock.calls[0]![1]!.body))).toEqual({ status: 'GOING' });
    spy.mockImplementation(async () => new Response(null, { status: 204 }));
    await calendarApi.withdraw('e1', 'THIS');
    expect(String(spy.mock.calls[1]![0])).toBe('/bff/tenant/events/e1/attendance?scope=THIS');
    expect(spy.mock.calls[1]![1]).toMatchObject({ method: 'DELETE' });
    spy.mockImplementation(async () => Response.json({ going: [], notGoing: [], noResponse: 0 }));
    await calendarApi.attendees('e1');
    expect(String(spy.mock.calls[2]![0])).toBe('/bff/tenant/events/e1/attendees');
  });
});
```

Run: `cd frontend && pnpm exec vitest run src/lib/calendar/api.test.ts`
Expected: FAIL (`calendarApi.respond is not a function`).

- [ ] **Step 3: Cliente y hooks**

`api.ts`: importar `AttendanceStatus, Attendees` de `./types` y añadir dentro de `calendarApi`, tras `remove`:

```ts
  respond: (id: string, status: AttendanceStatus, scope: EditScope = 'THIS') =>
    api.put<EventView>(`tenant/events/${enc(id)}/attendance?scope=${scope}`, { status }),
  withdraw: (id: string, scope: EditScope = 'THIS') => api.delete<void>(`tenant/events/${enc(id)}/attendance?scope=${scope}`),
  attendees: (id: string) => api.get<Attendees>(`tenant/events/${enc(id)}/attendees`),
```

`hooks.ts`: importar `AttendanceStatus, Attendees` y añadir al final:

```ts
/** «Asistiré» / «No asistiré» (`status`) o retirar la respuesta (`status: null`); `ALL` también para las siguientes de la serie. */
export function useRespond() {
  const qc = useQueryClient();
  return useMutation<unknown, Error, { id: string; status: AttendanceStatus | null; scope: EditScope }>({
    mutationFn: ({ id, status, scope }) => (status === null ? calendarApi.withdraw(id, scope) : calendarApi.respond(id, status, scope)),
    // también tras un error (p. ej. el evento terminó entretanto): la lista vuelve a mostrar lo que hay en el servidor
    onSettled: () => qc.invalidateQueries({ queryKey: ['calendar'] }),
  });
}

/** Lista de asistentes de un evento (solo para quien puede editarlo). */
export function useAttendees(id: string) {
  return useQuery<Attendees>({ queryKey: calendarKey('attendees', id), queryFn: () => calendarApi.attendees(id) });
}
```

Run: `cd frontend && pnpm exec vitest run src/lib/calendar/api.test.ts`
Expected: PASS.

- [ ] **Step 4: Textos**

`messages/es.json`, dentro de `calendar`, una clave nueva `attendance`:

```json
"attendance": {
  "label": "Asistencia",
  "going": "Asistiré",
  "notGoing": "No asistiré",
  "totals": "{going, plural, one {# asistirá} other {# asistirán}} · {notGoing, plural, one {# no} other {# no}}",
  "alsoNext": "También para las siguientes de la serie",
  "closed": "El evento ya terminó: la asistencia no se puede cambiar.",
  "show": "Ver asistentes",
  "hide": "Ocultar asistentes",
  "listGoing": "Asistirán ({count})",
  "listNotGoing": "No asistirán ({count})",
  "nobody": "Nadie todavía",
  "noResponse": "{count, plural, =0 {Todos respondieron} one {# persona sin responder} other {# personas sin responder}}",
  "loadError": "No se pudo cargar la lista de asistentes."
}
```

`messages/en.json`, misma estructura:

```json
"attendance": {
  "label": "Attendance",
  "going": "I'm going",
  "notGoing": "Not going",
  "totals": "{going} going · {notGoing} not going",
  "alsoNext": "Also for the next ones in the series",
  "closed": "The event is over: attendance can no longer be changed.",
  "show": "Show attendees",
  "hide": "Hide attendees",
  "listGoing": "Going ({count})",
  "listNotGoing": "Not going ({count})",
  "nobody": "Nobody yet",
  "noResponse": "{count, plural, =0 {Everyone answered} one {# person has not answered} other {# people have not answered}}",
  "loadError": "The attendee list could not be loaded."
}
```

(`show`, `hide`, `listGoing`, `listNotGoing`, `nobody`, `noResponse` y `loadError` los usa la Task 5; se añaden aquí para tocar los JSON una sola vez.)

- [ ] **Step 5: Prueba del componente (falla: el fichero no existe)**

```tsx
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { AttendanceButtons } from './attendance';
import { event, weeklyOccurrence } from './fixtures';

const calls: { url: string; method: string; body: unknown }[] = [];
let failWith: { status: number; code: string } | null = null;

beforeEach(() => {
  calls.length = 0; failWith = null;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    calls.push({ url: String(input), method: String(init?.method ?? 'GET'), body: init?.body ? JSON.parse(String(init.body)) : null });
    if (failWith) return Response.json({ status: failWith.status, code: failWith.code, title: 'x' }, { status: failWith.status });
    return init?.method === 'DELETE' ? new Response(null, { status: 204 }) : Response.json(event());
  });
});
afterEach(() => vi.restoreAllMocks());

const open = (over = {}) => ({ going: 0, notGoing: 0, mine: null, canRespond: true, ...over });

describe('AttendanceButtons', () => {
  it('answers «Asistiré» for this occurrence', async () => {
    render(<AttendanceButtons event={event({ attendance: open() })} />);
    const going = screen.getByRole('button', { name: 'Asistiré' });
    expect(going).toHaveAttribute('aria-pressed', 'false');
    await userEvent.click(going);
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toEqual({ url: '/bff/tenant/events/e1/attendance?scope=THIS', method: 'PUT', body: { status: 'GOING' } });
  });

  it('pressing the chosen answer withdraws it', async () => {
    render(<AttendanceButtons event={event({ attendance: open({ going: 3, notGoing: 1, mine: 'GOING' }) })} />);
    expect(screen.getByText('3 asistirán · 1 no')).toBeInTheDocument();
    const going = screen.getByRole('button', { name: 'Asistiré' });
    expect(going).toHaveAttribute('aria-pressed', 'true');
    await userEvent.click(going);
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toMatchObject({ url: '/bff/tenant/events/e1/attendance?scope=THIS', method: 'DELETE' });
  });

  it('a series occurrence offers «también las siguientes» and sends ALL', async () => {
    render(<AttendanceButtons event={weeklyOccurrence({ attendance: open() })} />);
    await userEvent.click(screen.getByRole('checkbox', { name: 'También para las siguientes de la serie' }));
    await userEvent.click(screen.getByRole('button', { name: 'No asistiré' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toEqual({ url: '/bff/tenant/events/e1/attendance?scope=ALL', method: 'PUT', body: { status: 'NOT_GOING' } });
  });

  it('a one-off event has no series checkbox', () => {
    render(<AttendanceButtons event={event({ attendance: open() })} />);
    expect(screen.queryByRole('checkbox')).toBeNull();
  });

  it('without canRespond (editor outside the audience, or the event ended) only the totals show', () => {
    render(<AttendanceButtons event={event({ attendance: { going: 2, notGoing: 0, mine: null, canRespond: false } })} />);
    expect(screen.getByText('2 asistirán · 0 no')).toBeInTheDocument();
    expect(screen.queryByRole('button')).toBeNull();
  });

  it('with no answers and no way to answer it renders nothing', () => {
    const { container } = render(<AttendanceButtons event={event()} />);
    expect(container).toBeEmptyDOMElement();
  });

  it('tells that the event is over when the server closed attendance', async () => {
    failWith = { status: 422, code: 'EVENT_ATTENDANCE_CLOSED' };
    render(<AttendanceButtons event={event({ attendance: open() })} />);
    await userEvent.click(screen.getByRole('button', { name: 'Asistiré' }));
    expect(await screen.findByText('El evento ya terminó: la asistencia no se puede cambiar.')).toBeInTheDocument();
  });
});
```

Run: `cd frontend && pnpm exec vitest run "src/app/tenant/(app)/courses/[id]/calendar/attendance.test.tsx"`
Expected: FAIL (no existe `./attendance`).

- [ ] **Step 6: `AttendanceButtons`**

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { Button, Checkbox, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { useRespond } from '@/lib/calendar/hooks';
import type { AttendanceStatus, EventView } from '@/lib/calendar/types';

/**
 * «Asistiré» / «No asistiré» con los totales. Son botones de alternancia (`aria-pressed`): pulsar la respuesta marcada la retira. Sin
 * `canRespond` (quien mira no es de la audiencia o el evento terminó) solo se ven los totales, y nada si además no hay respuestas. En
 * una ocurrencia de una serie, «También para las siguientes» manda `scope=ALL`.
 */
export function AttendanceButtons({ event }: { event: EventView }) {
  const t = useTranslations('calendar.attendance');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const respond = useRespond();
  const [alsoNext, setAlsoNext] = useState(false);
  const checkboxId = useId();
  const { going, notGoing, mine, canRespond } = event.attendance;
  const totals = going + notGoing > 0 ? <p className="text-sm text-fg-muted">{t('totals', { going, notGoing })}</p> : null;
  if (!canRespond) return totals;
  const choose = (status: AttendanceStatus) =>
    respond.mutate(
      { id: event.id, status: mine === status ? null : status, scope: event.series && alsoNext ? 'ALL' : 'THIS' },
      { onError: (err) => toast({ title: isApiError(err) && err.code === 'EVENT_ATTENDANCE_CLOSED' ? t('closed') : te('generic'), tone: 'danger' }) },
    );
  const option = (status: AttendanceStatus, label: string) => (
    <Button size="sm" variant={mine === status ? 'primary' : 'secondary'} aria-pressed={mine === status} disabled={respond.isPending} onClick={() => choose(status)}>
      {label}
    </Button>
  );
  return (
    <div className="grid gap-3">
      <div role="group" aria-label={t('label')} className="flex flex-wrap items-center gap-3">
        {option('GOING', t('going'))}
        {option('NOT_GOING', t('notGoing'))}
        {totals}
      </div>
      {event.series ? <Checkbox id={checkboxId} checked={alsoNext} onCheckedChange={setAlsoNext} label={t('alsoNext')} /> : null}
    </div>
  );
}
```

Run: `cd frontend && pnpm exec vitest run "src/app/tenant/(app)/courses/[id]/calendar/attendance.test.tsx"`
Expected: PASS (7 pruebas).

- [ ] **Step 7: Montarlo en la tarjeta y en el detalle**

`event-card.tsx`: importar `import { AttendanceButtons } from './attendance';` y, tras `<p className="text-xs text-fg-muted">{t('by', …)}</p>`, añadir `<AttendanceButtons event={event} />`.

`event-detail-dialog.tsx`: importar igual y, justo antes del `<div className="flex flex-wrap items-center gap-3">` que contiene `JoinLink`, añadir `<AttendanceButtons event={event} />`.

Añadir a `event-card.test.tsx`:

```tsx
  it('shows the attendance buttons when the viewer can answer', () => {
    render(<EventCard event={event({ attendance: { going: 1, notGoing: 0, mine: null, canRespond: true } })} now={Date.parse('2026-10-20T00:00:00Z')}
      timezone="America/Guayaquil" showCourseName={false} onOpen={() => {}} />);
    expect(screen.getByRole('group', { name: 'Asistencia' })).toBeInTheDocument();
    expect(screen.getByText('1 asistirá · 0 no')).toBeInTheDocument();
  });
```

(ajustar el `render` a como monta `EventCard` el resto de ese fichero si usa un ayudante propio).

- [ ] **Step 8: Suite, tipos, lint y presupuesto**

Run: `cd frontend && pnpm exec vitest run && pnpm exec tsc --noEmit && pnpm lint && pnpm build`
Expected: todas las pruebas verdes; `tsc` y lint limpios; `pnpm build` termina con «✔ Presupuesto OK» y `/tenant/courses/[id]` ≤ 315 KB. **Si pasa de 315 KB, no subir la excepción**: informar `DONE_WITH_CONCERNS` con la cifra y lo que más pesa (el controlador decide).

- [ ] **Step 9: Commit**

```bash
git add frontend/src/lib/calendar frontend/messages/es.json frontend/messages/en.json "frontend/src/app/tenant/(app)/courses/[id]/calendar"
git commit -m "feat(calendar): botones «Asistiré» / «No asistiré» con totales en la tarjeta y el detalle

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 5: Frontend — lista de asistentes para editores (diferida)

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/calendar/attendees-panel.tsx`
- Create: `frontend/src/app/tenant/(app)/courses/[id]/calendar/attendees-panel.test.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/calendar/lazy.tsx` (`LazyAttendeesPanel`)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/calendar/event-detail-dialog.tsx`

**Interfaces:**
- Consumes: `useAttendees(id)`, `Attendees` (Task 4); claves `calendar.attendance.show|hide|listGoing|listNotGoing|nobody|noResponse|loadError` (Task 4).
- Produces: `AttendeesPanel({ eventId })`; `LazyAttendeesPanel` (React.lazy + Suspense).

- [ ] **Step 1: Prueba del panel (falla: el fichero no existe)**

```tsx
import { renderWithProviders as render, screen } from '@/test/render';
import { AttendeesPanel } from './attendees-panel';

afterEach(() => vi.restoreAllMocks());

const reply = (body: unknown, status = 200) => vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(body, { status }));

describe('AttendeesPanel', () => {
  it('lists who is going, who is not and how many have not answered', async () => {
    const spy = reply({ going: [{ id: 'u1', name: 'Ana Pérez' }, { id: 'u2', name: 'Beto Ruiz' }], notGoing: [], noResponse: 3 });
    render(<AttendeesPanel eventId="e1" />);
    expect(await screen.findByRole('heading', { name: 'Asistirán (2)' })).toBeInTheDocument();
    expect(screen.getByText('Ana Pérez')).toBeInTheDocument();
    expect(screen.getByText('Beto Ruiz')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'No asistirán (0)' })).toBeInTheDocument();
    expect(screen.getByText('Nadie todavía')).toBeInTheDocument();
    expect(screen.getByText('3 personas sin responder')).toBeInTheDocument();
    expect(String(spy.mock.calls[0]![0])).toBe('/bff/tenant/events/e1/attendees');
  });

  it('shows an error when the list cannot be loaded', async () => {
    reply({ status: 403, code: 'FORBIDDEN', title: 'x' }, 403);
    render(<AttendeesPanel eventId="e1" />);
    expect(await screen.findByText('No se pudo cargar la lista de asistentes.')).toBeInTheDocument();
  });
});
```

Run: `cd frontend && pnpm exec vitest run "src/app/tenant/(app)/courses/[id]/calendar/attendees-panel.test.tsx"`
Expected: FAIL.

- [ ] **Step 2: `AttendeesPanel`**

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { Alert, Skeleton } from '@/components/ui';
import { useAttendees } from '@/lib/calendar/hooks';
import type { Attendee } from '@/lib/calendar/types';

/** Quién asistirá, quién no y cuántos de la audiencia no respondieron (solo para quien edita el evento). */
export function AttendeesPanel({ eventId }: { eventId: string }) {
  const t = useTranslations('calendar.attendance');
  const { data, isPending, isError } = useAttendees(eventId);
  if (isPending) return <Skeleton className="h-16" />;
  if (isError || !data) return <Alert tone="danger">{t('loadError')}</Alert>;
  return (
    <div className="grid gap-4 sm:grid-cols-2">
      <AttendeeList title={t('listGoing', { count: data.going.length })} people={data.going} empty={t('nobody')} />
      <AttendeeList title={t('listNotGoing', { count: data.notGoing.length })} people={data.notGoing} empty={t('nobody')} />
      <p className="text-sm text-fg-muted sm:col-span-2">{t('noResponse', { count: data.noResponse })}</p>
    </div>
  );
}

function AttendeeList({ title, people, empty }: { title: string; people: Attendee[]; empty: string }) {
  return (
    <section className="grid content-start gap-2">
      <h3 className="text-sm font-semibold text-fg-primary">{title}</h3>
      {people.length === 0 ? (
        <p className="text-sm text-fg-muted">{empty}</p>
      ) : (
        <ul className="grid gap-1 text-sm text-fg-default">{people.map((p) => <li key={p.id} className="break-words">{p.name}</li>)}</ul>
      )}
    </section>
  );
}
```

Run: `cd frontend && pnpm exec vitest run "src/app/tenant/(app)/courses/[id]/calendar/attendees-panel.test.tsx"`
Expected: PASS.

- [ ] **Step 3: Carga diferida y botón en el detalle**

`lazy.tsx`, al final:

```tsx
/**
 * La lista de asistentes se descarga al pulsar «Ver asistentes» en el detalle (solo editores). Va con `React.lazy`: no se monta al cargar
 * la ficha ni con el enlace `?evento=`, así que queda fuera del presupuesto de la ruta según la REGLA de `scripts/check-bundle.mjs`.
 */
const AttendeesPanel = lazy(() => import('./attendees-panel').then((m) => ({ default: m.AttendeesPanel })));
export function LazyAttendeesPanel(props: ComponentProps<typeof AttendeesPanel>) {
  return <Suspense fallback={<Skeleton className="h-16" />}><AttendeesPanel {...props} /></Suspense>;
}
```

`event-detail-dialog.tsx`: importar `useState` de `react`, `Button` de `@/components/ui` y `LazyAttendeesPanel` de `./lazy`. En el componente, `const [showAttendees, setShowAttendees] = useState(false);` (antes de cualquier `return`). Tras `<AttendanceButtons event={event} />` (Task 4), añadir:

```tsx
            {event.canEdit ? (
              <div className="grid gap-3">
                <Button variant="ghost" size="sm" className="justify-self-start" aria-expanded={showAttendees} onClick={() => setShowAttendees((v) => !v)}>
                  {showAttendees ? t('attendance.hide') : t('attendance.show')}
                </Button>
                {showAttendees ? <LazyAttendeesPanel eventId={event.id} /> : null}
              </div>
            ) : null}
```

Añadir una prueba en el fichero de pruebas que ya cubra `EventDetailDialog` (buscar con `grep -rl EventDetailDialog frontend/src`; si no hay uno propio, en `calendar-tab.test.tsx`, que lo abre con `?evento=`): con un evento `canEdit: true`, el botón «Ver asistentes» aparece con `aria-expanded="false"`, al pulsarlo se pide `/bff/tenant/events/e1/attendees` y sale «Asistirán (…)»; con `canEdit: false` no aparece.

- [ ] **Step 4: Suite, tipos, lint y presupuesto**

Run: `cd frontend && pnpm exec vitest run && pnpm exec tsc --noEmit && pnpm lint && pnpm build`
Expected: verde; «✔ Presupuesto OK» con `/tenant/courses/[id]` en la misma cifra que tras la Task 4 (el panel no cuenta). Si no, `DONE_WITH_CONCERNS` con la cifra.

- [ ] **Step 5: Commit**

```bash
git add "frontend/src/app/tenant/(app)/courses/[id]/calendar"
git commit -m "feat(calendar): lista de asistentes para editores, diferida tras «Ver asistentes»

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 6: Documentación — ADR-0076, despliegue §29 y memoria

**Files:**
- Create: `memory/decisions/0076-calendario-fase-3b-asistencia.md`
- Modify: `memory/decisions/README.md`, `memory/00-index.md`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/tasks/backlog.md`
- Modify: `docs/deploy.md` (sección nueva §29 al final)

**Interfaces:**
- Consumes: todo lo anterior (commits de las Tasks 1–5, cifras de bundle y pruebas de sus informes).
- Produces: documentación; sin código.

- [ ] **Step 1: ADR-0076**

Con las properties `tipo: adr`, `estado: aceptada`, `fecha: 2026-10-16`, `tags: [decision, calendario, asistencia, backend, frontend]` y las secciones de ADR-0075 (Contexto, Decisión, Desviaciones frente a la spec, Consecuencias). Debe recoger, con wikilinks a [[0072-calendario-de-eventos-fase-1]], [[0074-calendario-fase-2-eventos-que-se-repiten]] y [[0075-calendario-fase-3a-vista-de-mes-y-recorte]]:
- V34 y la cascada (evento, usuario, institución); `event_attendance` en el respaldo tras `event`.
- El agregado único por lista (`AttendanceStore.summaries`) y la audiencia memorizada por curso.
- Desviaciones R1 (404 a quien no ve el evento), R2 (`canRespond`), R3 (`scope` en `DELETE`), R4 (regenerar pierde respuestas de las regeneradas), R5 (totales con todas las respuestas guardadas) y R6 (nada sin respuestas ni opción de responder).
- Presupuesto: cifra final de `/tenant/courses/[id]` y que la lista de asistentes va con `React.lazy`.

Y una línea en `memory/decisions/README.md` con el resumen, como las demás.

- [ ] **Step 2: `docs/deploy.md` §29**

Sección «## 29. Calendario fase 3B: asistencia (V34)» con la estructura de §27:
- Cabecera: spec, ADR, «implementada en la rama `feat/calendario-fase-3b`, **sin fusionar ni desplegar**; esta cabecera se actualizará al fusionar y desplegar»; requiere V33 (Flyway 33 → 34).
- **Qué hace** (un párrafo) y **Migración aditiva** (tabla, PK, CHECK `event_attendance_status_ck`, índices `event_attendance_tenant_idx` y `event_attendance_user_idx`, RLS `ENABLE` + `FORCE` con `tenant_isolation`; no toca filas existentes).
- **29.1 Respaldo previo y prueba de V34 sobre una copia**: como 27.1 (`/root/backups/pre-v34-<fecha>.dump`, `max(version)` = 33, copia `aulas_v34test`, `psql -v ON_ERROR_STOP=1`), comprobando con el rol dueño:

  ```sql
  SELECT relname, relforcerowsecurity FROM pg_class WHERE relname = 'event_attendance';
  SELECT policyname FROM pg_policies WHERE tablename = 'event_attendance';
  SELECT conname FROM pg_constraint WHERE conrelid = 'event_attendance'::regclass ORDER BY 1;
  SELECT confrelid::regclass, confdeltype FROM pg_constraint WHERE conrelid = 'event_attendance'::regclass AND contype = 'f' ORDER BY 1;
  SELECT count(*) FROM event;   -- igual al anotado antes
  ```

  Esperado: RLS forzada; la política; la PK, el CHECK y las tres FK con `confdeltype = c`; el recuento de `event` sin cambios; `aulas_app` sin superusuario ni `bypassrls`.
- **29.2 Despliegue**: sin variables nuevas; backend primero (Flyway 33 → 34, esperar readiness), Workers después con los comandos de §28.1 (`pnpm cf:build`, `CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83 pnpm cf:deploy:public` y `… pnpm cf:deploy:admin`), presupuesto con la cifra final.
- **29.3 Humo** (institución `testing`, docente y alumno): responder «Asistiré» como alumno y ver «1 asistirá»; cambiar a «No asistiré»; retirar; en una serie, «También para las siguientes»; como docente, «Ver asistentes» con el nombre del alumno y los «sin responder»; un evento ya terminado muestra solo los totales.
- **29.4 Reversión**: revertir solo el código es seguro (el código anterior no lee la tabla). Reversión de esquema solo si `event_attendance` está vacía: `BEGIN; DO $$ BEGIN IF EXISTS (SELECT 1 FROM event_attendance) THEN RAISE EXCEPTION 'hay respuestas: no revertir'; END IF; END $$; DROP TABLE event_attendance; DELETE FROM flyway_schema_history WHERE version = '34'; COMMIT;`.

- [ ] **Step 3: Memoria**

- `context/estado-actual.md`: campo `actualizado` y una viñeta al principio «Calendario fase 3B, asistencia, IMPLEMENTADA (rama `feat/calendario-fase-3b`, NO fusionada ni desplegada; [[0076-calendario-fase-3b-asistencia]], `docs/deploy.md` §29)» con lo que hace, la verificación (pruebas backend y frontend de los informes, cifra de bundle) y lo que falta.
- `00-index.md`: línea de la fase 3B junto a la de 3A (spec, plan, ADR, §29, estado).
- `knowledge/aprendizajes.md`: lo aprendido (p. ej. el agregado `FILTER` por lista frente a N+1; la regeneración de series y la cascada de datos hijos de las ocurrencias).
- `tasks/backlog.md`: en la línea de la fase 3, marcar `[x] RSVP/asistencia (3B, V34, …)`; una sección «Calendario fase 3B» con los minors que dejen las revisiones (la llena el controlador al cerrar).

- [ ] **Step 4: Commit**

```bash
git add memory docs/deploy.md
git commit -m "docs(calendar): fase 3B (asistencia), ADR-0076 y despliegue §29

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```
