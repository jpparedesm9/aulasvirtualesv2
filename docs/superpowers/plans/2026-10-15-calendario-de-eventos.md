# Calendario de eventos (fase 1) — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** eventos puntuales de curso e institución (reunión en línea o presencial) con pestaña Calendario en la ficha, página `/calendar`, widget en la columna derecha, recordatorio 24 h antes, archivo `.ics`/Google y todas las fechas en la zona horaria del usuario.

**Architecture:** nuevo módulo Spring Modulith `calendar` (tabla `event` con RLS, `EventStore` con `JdbcClient`, servicio con reglas, controlador REST, scheduler de recordatorios y SPI `DeadlineSource` que implementan `assignment` y `forum`). En el frontend, `lib/calendar/*` (tipos, API, hooks, helpers de zona), pestaña `CalendarTab` diferida dentro de `CourseView`, diálogos de evento, página `/calendar` y widget en `CourseRail`; la zona del usuario llega por `/api/auth/me` y la fija `next-intl` en servidor y cliente.

**Tech Stack:** Spring Boot 3.4 + Java 21 + Flyway + Postgres (RLS) + Spring Modulith; Next.js 16 + React 19 + TypeScript + next-intl + TanStack Query + Radix + Vitest; Node 24 (`~/.nvm/versions/node/v24.14.0/bin`).

**Spec:** `docs/superpowers/specs/2026-10-15-calendario-de-eventos-diseno.md`

## Global Constraints

- Tablas nuevas con `tenant_id`, `ENABLE/FORCE ROW LEVEL SECURITY` y política `tenant_isolation` (`USING (tenant_id = app_current_tenant()) WITH CHECK (…)`), sin `GRANT` (como V9+).
- Migración **V32** (`V32__calendar.sql`); `./mvnw verify` solo puede dejar los 2 fallos preexistentes de `V18MigrationTest`.
- `duration_minutes` entre **30 y 1440**; `title` 1–200; `description` ≤ 5 000; `location_url` ≤ 512 y `https`; `location_address` ≤ 300; `timezone` IANA válida ≤ 64; `starts_at` entre 1 año atrás y 2 años adelante.
- Capability nueva `event:manage` (`component = 'calendar'`, `risk = 2`) sembrada en el rol `MANAGER`; evento de curso ⇒ `Materials.canEdit(courseId)` (equivale a `course:update`).
- Avisos: tipos `event.created` (`IN_APP`, no obligatorio), `event.reminder` (`ALL`, no obligatorio), `event.cancelled` (`ALL`, no obligatorio); textos en `messages.properties` y `messages_en.properties`; enlace del aviso `/courses/{c}?tab=calendar&evento={id}` o `/calendar?evento={id}`.
- El servidor entrega instantes ISO en UTC; **solo el cliente** formatea con la zona del usuario; `.ics` con `DTSTART` UTC (`…Z`) y `X-WR-TIMEZONE` del evento.
- Frontend: TDD con Vitest, `pnpm lint`, `pnpm typecheck`, `pnpm build` (presupuesto: `/tenant/courses/[id]` tiene excepción de **310 KB** en `scripts/check-bundle.mjs`, hoy 309: la pestaña y los diálogos van en `next/dynamic`; si no cabe, subir la excepción con ADR); textos en `frontend/messages/es.json` y `en.json` editados por cadena, nunca volcando el JSON entero; sin colores literales (tokens del tema).
- Commits en español, con `Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>`; no hacer push sin pedirlo.

## Review Focus

1. **Zona horaria con cambio de horario de verano:** un evento creado en `Europe/Madrid` para el 25 de octubre de 2026 a las 02:30 (ya en CET) debe guardarse con el instante correcto y mostrarse a las 20:30 del 24 para `America/Guayaquil`. Test en la Tarea 9 (`zonedLocalToIso`) y en la Tarea 3 (el servidor guarda el instante que llega, sin convertir).
2. **Recordatorio con dos instancias de `app`:** las dos réplicas de producción ejecutan el scheduler; el aviso debe salir **una vez**. Test en la Tarea 2 (`markReminded` devuelve `false` la segunda vez) y en la Tarea 4 (dos `tick` ⇒ un `publish`).
3. **Enlace malicioso en el lugar:** `javascript:alert(1)`, `http://` o `HTTPS://x` con mayúsculas deben rechazarse con `EVENT_LOCATION_INVALID`, y el botón «Unirse» nunca debe pintar un `href` sin `https://`. Test en la Tarea 3 y en la Tarea 10.
4. **Evento de curso oculto:** un estudiante matriculado en un curso con `visible = false` no debe recibir el recordatorio ni ver el evento en `/calendar`; el docente sí. Test en la Tarea 4 y la Tarea 5.
5. **Rango abierto o absurdo en `GET /calendar`:** `to < from`, rango de 400 días o fechas no ISO deben responder 400, no 500 ni una consulta sin límite. Test en la Tarea 5.

---

### Task 1: Migración V32, capability y propósito de activo

**Files:**
- Create: `backend/src/main/resources/db/migration/V32__calendar.sql`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/access/Capabilities.java` (tras `WITHDRAWAL_MANAGE`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/AssetPurpose.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/AssetTypePolicy.java` (los `switch` de tipos y topes)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/identity/internal/IdentityTenantInitializer.java` (capabilities del rol MANAGER al crear una institución)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/V32MigrationTest.java`

**Interfaces:**
- Produces: tabla `event`, capability `event:manage`, `AssetPurpose.EVENT_COVER`, constante `Capabilities.EVENT_MANAGE = "event:manage"`.

- [ ] **Step 1: Escribir la prueba de migración**

```java
package cloud.aulasvirtuales.lms.calendar;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class V32MigrationTest extends AbstractIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired TestFixtures fixtures;

    @Test
    void eventTableHasForcedRlsAndManagerGetsEventManage() {
        var t = fixtures.provision("cal");
        Boolean forced = jdbc.queryForObject("SELECT relforcerowsecurity FROM pg_class WHERE relname = 'event'", Boolean.class);
        assertThat(forced).isTrue();
        Integer policies = jdbc.queryForObject("SELECT count(*) FROM pg_policies WHERE tablename = 'event' AND policyname = 'tenant_isolation'", Integer.class);
        assertThat(policies).isEqualTo(1);
        // La institución recién creada recibe event:manage en su MANAGER (IdentityTenantInitializer); las existentes, por la migración.
        Integer granted = jdbc.queryForObject("""
                SELECT count(*) FROM role_capability rc JOIN role r ON r.id = rc.role_id
                 WHERE rc.tenant_id = ? AND r.archetype = 'MANAGER' AND rc.capability_code = 'event:manage'""", Integer.class, t.tenantId());
        assertThat(granted).isEqualTo(1);
        Integer purposes = jdbc.queryForObject("SELECT count(*) FROM pg_constraint WHERE conname = 'asset_purpose_check' AND pg_get_constraintdef(oid) LIKE '%EVENT_COVER%'", Integer.class);
        assertThat(purposes).isEqualTo(1);
    }
}
```

- [ ] **Step 2: Ejecutar la prueba y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=V32MigrationTest`
Expected: FAIL (`relforcerowsecurity` nulo: la tabla `event` no existe).

- [ ] **Step 3: Escribir la migración**

```sql
-- Calendario de eventos, fase 1 (spec 2026-10-15-calendario-de-eventos).
CREATE TABLE event (
  id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id        uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id        uuid REFERENCES course(id) ON DELETE CASCADE,
  title            text NOT NULL CHECK (char_length(title) BETWEEN 1 AND 200),
  description      text NOT NULL DEFAULT '' CHECK (char_length(description) <= 5000),
  starts_at        timestamptz NOT NULL,
  duration_minutes integer NOT NULL CHECK (duration_minutes BETWEEN 30 AND 1440),
  timezone         text NOT NULL CHECK (char_length(timezone) BETWEEN 1 AND 64),
  location_kind    text NOT NULL CHECK (location_kind IN ('ONLINE', 'IN_PERSON')),
  location_url     text CHECK (location_url IS NULL OR char_length(location_url) <= 512),
  location_address text CHECK (location_address IS NULL OR char_length(location_address) <= 300),
  cover_asset_id   uuid REFERENCES asset(id) ON DELETE SET NULL,
  created_by       uuid NOT NULL,
  created_at       timestamptz NOT NULL DEFAULT now(),
  updated_at       timestamptz NOT NULL DEFAULT now(),
  sequence         integer NOT NULL DEFAULT 0,
  reminder_sent_at timestamptz,
  CONSTRAINT event_location_ck CHECK (
    (location_kind = 'ONLINE' AND location_url IS NOT NULL AND location_address IS NULL) OR
    (location_kind = 'IN_PERSON' AND location_address IS NOT NULL AND location_url IS NULL))
);
CREATE INDEX event_tenant_starts_idx ON event (tenant_id, starts_at);
CREATE INDEX event_course_starts_idx ON event (tenant_id, course_id, starts_at);
CREATE INDEX event_reminder_idx ON event (starts_at) WHERE reminder_sent_at IS NULL;

ALTER TABLE event ENABLE ROW LEVEL SECURITY;
ALTER TABLE event FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON event
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- Portada del evento: imagen pública bajo pub/, misma política que SITE_IMAGE.
ALTER TABLE asset DROP CONSTRAINT asset_purpose_check;
ALTER TABLE asset ADD CONSTRAINT asset_purpose_check
  CHECK (purpose IN ('BRANDING','COURSE_MATERIAL','COURSE_VIDEO','SITE_IMAGE','FORUM_ATTACHMENT','ASSIGNMENT_SUBMISSION','EVENT_COVER'));

-- Capability event:manage (eventos de toda la institución) para el rol MANAGER de cada institución existente.
INSERT INTO capability(code, component, risk) VALUES ('event:manage', 'calendar', 2);
DO $$
DECLARE t RECORD; r RECORD; sys bigint;
BEGIN
  FOR t IN SELECT id FROM tenant LOOP
    PERFORM set_config('app.tenant_id', t.id::text, true);
    SELECT id INTO sys FROM scope_node WHERE level = 10;
    IF sys IS NULL THEN CONTINUE; END IF;
    FOR r IN SELECT id FROM role WHERE tenant_id = t.id AND archetype = 'MANAGER' LOOP
      INSERT INTO role_capability(id, tenant_id, role_id, capability_code, scope_node_id, permission)
        VALUES (gen_random_uuid(), t.id, r.id, 'event:manage', sys, 1) ON CONFLICT DO NOTHING;
    END LOOP;
  END LOOP;
END $$;
```

Antes de dar por buena la columna `scope_node_id`/`permission`, abrir `V31__withdrawals.sql` líneas 62–85 y copiar literalmente el `INSERT INTO role_capability` que usa (mismas columnas, mismo `permission = 1`).

- [ ] **Step 4: Sembrar la capability en instituciones nuevas**

En `IdentityTenantInitializer` buscar la lista de capabilities que recibe el rol MANAGER (donde esté `Capabilities.WITHDRAWAL_MANAGE` o `'withdrawal:manage'`) y añadir `Capabilities.EVENT_MANAGE`. En `Capabilities.java`:

```java
    public static final String EVENT_MANAGE = "event:manage";
```

- [ ] **Step 5: Propósito de activo**

`AssetPurpose`: `{ BRANDING, COURSE_MATERIAL, COURSE_VIDEO, SITE_IMAGE, FORUM_ATTACHMENT, ASSIGNMENT_SUBMISSION, EVENT_COVER }` y en el comentario: «EVENT_COVER: portada pública de un evento del calendario; tipos y tope de SITE_IMAGE; cuenta en la cuota». En `AssetTypePolicy`, en cada `switch` sobre el propósito: tipos `case EVENT_COVER -> SITE_IMAGE;`, tope `case EVENT_COVER -> SITE_IMAGE_MAX_BYTES;`, visibilidad **pública** (prefijo `pub/`, como `SITE_IMAGE`) y cuota: **sí cuenta** (como `COURSE_MATERIAL`).

- [ ] **Step 6: Ejecutar la prueba y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest=V32MigrationTest`
Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/resources/db/migration/V32__calendar.sql backend/src/main/java/cloud/aulasvirtuales/lms/access/Capabilities.java backend/src/main/java/cloud/aulasvirtuales/lms/storage backend/src/main/java/cloud/aulasvirtuales/lms/identity backend/src/test/java/cloud/aulasvirtuales/lms/calendar/V32MigrationTest.java
git commit -m "feat(calendar): migración V32, capability event:manage y propósito EVENT_COVER"
```

---

### Task 2: Módulo `calendar`: esqueleto, propiedades y `EventStore`

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/package-info.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/CalendarProperties.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/CalendarClock.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventStore.java`
- Modify: `backend/src/main/resources/application.yml` (sección `app.calendar`, junto a `app.assignment`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/EventStoreTest.java`

**Interfaces:**
- Produces: `EventStore.Row(UUID id, UUID courseId, String title, String description, Instant startsAt, int durationMinutes, String timezone, String locationKind, String locationUrl, String locationAddress, UUID coverAssetId, UUID createdBy, Instant createdAt, Instant updatedAt, int sequence, Instant reminderSentAt)` con `endsAt()`, `withTitle`, `withStartsAt`, `withSequence`; métodos `UUID insert(Row)`, `Optional<Row> find(UUID)`, `boolean update(Row)`, `boolean delete(UUID)`, `List<Row> between(Instant from, Instant to, Collection<UUID> courseIds, boolean includeInstitution)`, `List<Row> upcoming(UUID courseId, Instant from, int limit)`, `List<Row> reminderCandidates(Instant now, Duration lead)`, `boolean markReminded(UUID, Instant)`, `boolean clearReminder(UUID)`.

- [ ] **Step 1: `package-info.java`, propiedades y reloj**

```java
/** Calendario: eventos de curso e institución (reunión en línea o presencial), recordatorios y fechas de entrega de otras actividades. */
@org.springframework.modulith.ApplicationModule(displayName = "Calendario")
package cloud.aulasvirtuales.lms.calendar;
```

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** `app.calendar.*`: cadencia del recordatorio y su antelación (24 h, como Skool). */
@ConfigurationProperties("app.calendar")
public record CalendarProperties(@DefaultValue("PT15M") Duration tick,
                                 @DefaultValue("PT1M") Duration initialDelay,
                                 @DefaultValue("PT24H") Duration reminderLead) {
    public CalendarProperties {
        if (tick.isNegative() || tick.isZero()) throw new IllegalArgumentException("app.calendar.tick debe ser positivo");
        if (initialDelay.isNegative()) throw new IllegalArgumentException("app.calendar.initial-delay no puede ser negativo");
        if (reminderLead.isNegative() || reminderLead.isZero()) throw new IllegalArgumentException("app.calendar.reminder-lead debe ser positivo");
    }
}
```

Registrar la clase donde se registran las demás (`@EnableConfigurationProperties` o `@ConfigurationPropertiesScan`: buscar `AssignmentProperties` en `BackendApplication` o en una `@Configuration` y repetir). `CalendarClock`: copiar `ForumClock` (campo `Clock.systemUTC()`, método `Instant now()`), `@Component`, en `calendar.internal`.

`application.yml`, bajo `app:`:

```yaml
  calendar:
    tick: ${CALENDAR_TICK:PT15M}
    initial-delay: ${CALENDAR_INITIAL_DELAY:PT1M}
    reminder-lead: ${CALENDAR_REMINDER_LEAD:PT24H}
```

- [ ] **Step 2: Escribir la prueba del store**

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class EventStoreTest extends AbstractIntegrationTest {
    @Autowired EventStore store;
    @Autowired TestFixtures fixtures;

    private static EventStore.Row row(Instant startsAt, UUID by) {
        return new EventStore.Row(null, null, "Clase en vivo", "", startsAt, 60, "America/Guayaquil", "ONLINE",
                "https://zoom.us/j/1", null, null, by, null, null, 0, null);
    }

    @Test
    void insertFindUpdateDeleteWithinTenant() {
        var t = fixtures.provision("cal");
        Instant start = Instant.parse("2026-11-03T15:00:00Z");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID id = store.insert(row(start, t.adminUserId()));
            EventStore.Row saved = store.find(id).orElseThrow();
            assertThat(saved.title()).isEqualTo("Clase en vivo");
            assertThat(saved.sequence()).isZero();
            assertThat(saved.endsAt()).isEqualTo(start.plus(Duration.ofHours(1)));
            assertThat(store.update(saved.withTitle("Clase movida").withStartsAt(start.plus(Duration.ofHours(1))).withSequence(1))).isTrue();
            assertThat(store.find(id).orElseThrow().sequence()).isEqualTo(1);
            assertThat(store.delete(id)).isTrue();
            assertThat(store.find(id)).isEmpty();
        });
    }

    @Test
    void anotherTenantDoesNotSeeTheEvent() {
        var a = fixtures.provision("cala");
        var b = fixtures.provision("calb");
        UUID id = TenantContext.runAs(a.tenantId(), () -> store.insert(row(Instant.parse("2026-11-03T15:00:00Z"), a.adminUserId())));
        TenantContext.runAs(b.tenantId(), () -> assertThat(store.find(id)).isEmpty());
    }

    @Test
    void reminderCandidatesAreWithinLeadAndMarkedOnce() {
        var t = fixtures.provision("calr");
        Instant now = Instant.parse("2026-11-02T15:00:00Z");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID soon = store.insert(row(now.plus(Duration.ofHours(23)), t.adminUserId()));
            store.insert(row(now.plus(Duration.ofHours(30)), t.adminUserId()));
            store.insert(row(now.minus(Duration.ofHours(1)), t.adminUserId()));
            List<EventStore.Row> due = store.reminderCandidates(now, Duration.ofHours(24));
            assertThat(due).extracting(EventStore.Row::id).containsExactly(soon);
            assertThat(store.markReminded(soon, now)).isTrue();
            assertThat(store.markReminded(soon, now)).isFalse();
            assertThat(store.reminderCandidates(now, Duration.ofHours(24))).isEmpty();
            assertThat(store.clearReminder(soon)).isTrue();
            assertThat(store.reminderCandidates(now, Duration.ofHours(24))).hasSize(1);
        });
    }

    @Test
    void betweenReturnsInstitutionEventsOnlyWhenAsked() {
        var t = fixtures.provision("calb2");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID inst = store.insert(row(Instant.parse("2026-11-03T15:00:00Z"), t.adminUserId()));
            Instant from = Instant.parse("2026-11-01T00:00:00Z"), to = Instant.parse("2026-11-30T00:00:00Z");
            assertThat(store.between(from, to, List.of(UUID.randomUUID()), true)).extracting(EventStore.Row::id).containsExactly(inst);
            assertThat(store.between(from, to, List.of(), true)).extracting(EventStore.Row::id).containsExactly(inst);
            assertThat(store.between(from, to, List.of(), false)).isEmpty();
            // un evento que empieza antes del rango pero termina dentro también cuenta
            store.insert(new EventStore.Row(null, null, "Larga", "", Instant.parse("2026-10-31T23:30:00Z"), 60, "UTC", "IN_PERSON", null, "Aula 1", null, t.adminUserId(), null, null, 0, null));
            assertThat(store.between(from, to, List.of(), true)).hasSize(2);
        });
    }
}
```

- [ ] **Step 3: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=EventStoreTest`
Expected: error de compilación (`EventStore` no existe).

- [ ] **Step 4: Implementar `EventStore`**

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Filas de `event`. La RLS acota al tenant actual; `between` recibe los cursos visibles para el usuario (lo decide el servicio). */
@Component
public class EventStore {
    public record Row(UUID id, UUID courseId, String title, String description, Instant startsAt, int durationMinutes, String timezone,
                      String locationKind, String locationUrl, String locationAddress, UUID coverAssetId, UUID createdBy,
                      Instant createdAt, Instant updatedAt, int sequence, Instant reminderSentAt) {
        public Instant endsAt() { return startsAt.plus(Duration.ofMinutes(durationMinutes)); }
        public Row withTitle(String v) { return new Row(id, courseId, v, description, startsAt, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId, createdBy, createdAt, updatedAt, sequence, reminderSentAt); }
        public Row withStartsAt(Instant v) { return new Row(id, courseId, title, description, v, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId, createdBy, createdAt, updatedAt, sequence, reminderSentAt); }
        public Row withSequence(int v) { return new Row(id, courseId, title, description, startsAt, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId, createdBy, createdAt, updatedAt, v, reminderSentAt); }
    }

    private static final String SELECT = """
            SELECT id, course_id, title, description, starts_at, duration_minutes, timezone, location_kind, location_url,
                   location_address, cover_asset_id, created_by, created_at, updated_at, sequence, reminder_sent_at
              FROM event""";

    private final JdbcClient jdbc;
    public EventStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    @Transactional
    public UUID insert(Row r) {
        return jdbc.sql("""
                INSERT INTO event (tenant_id, course_id, title, description, starts_at, duration_minutes, timezone, location_kind,
                                   location_url, location_address, cover_asset_id, created_by)
                VALUES (:tenant, :course, :title, :description, :starts, :duration, :tz, :kind, :url, :address, :cover, :by)
                RETURNING id""")
                .param("tenant", TenantContext.require()).param("course", r.courseId()).param("title", r.title())
                .param("description", r.description()).param("starts", odt(r.startsAt())).param("duration", r.durationMinutes())
                .param("tz", r.timezone()).param("kind", r.locationKind()).param("url", r.locationUrl())
                .param("address", r.locationAddress()).param("cover", r.coverAssetId()).param("by", r.createdBy())
                .query(UUID.class).single();
    }

    @Transactional(readOnly = true)
    public Optional<Row> find(UUID id) {
        return jdbc.sql(SELECT + " WHERE id = :id").param("id", id).query(EventStore::map).optional();
    }

    @Transactional
    public boolean update(Row r) {
        return jdbc.sql("""
                UPDATE event SET title = :title, description = :description, starts_at = :starts, duration_minutes = :duration,
                       timezone = :tz, location_kind = :kind, location_url = :url, location_address = :address,
                       cover_asset_id = :cover, sequence = :sequence, updated_at = now()
                 WHERE id = :id""")
                .param("id", r.id()).param("title", r.title()).param("description", r.description()).param("starts", odt(r.startsAt()))
                .param("duration", r.durationMinutes()).param("tz", r.timezone()).param("kind", r.locationKind()).param("url", r.locationUrl())
                .param("address", r.locationAddress()).param("cover", r.coverAssetId()).param("sequence", r.sequence()).update() == 1;
    }

    @Transactional
    public boolean delete(UUID id) { return jdbc.sql("DELETE FROM event WHERE id = :id").param("id", id).update() == 1; }

    /** Eventos que solapan [from, to): los de los cursos dados y, si se pide, los de institución (course_id nulo). */
    @Transactional(readOnly = true)
    public List<Row> between(Instant from, Instant to, Collection<UUID> courseIds, boolean includeInstitution) {
        String courseClause = courseIds.isEmpty() ? "FALSE" : "course_id IN (:courses)";
        var q = jdbc.sql(SELECT + " WHERE starts_at < :to AND starts_at + make_interval(mins => duration_minutes) > :from"
                        + " AND ((:inst AND course_id IS NULL) OR (" + courseClause + ")) ORDER BY starts_at, id")
                .param("from", odt(from)).param("to", odt(to)).param("inst", includeInstitution);
        if (!courseIds.isEmpty()) q = q.param("courses", List.copyOf(courseIds));
        return q.query(EventStore::map).list();
    }

    @Transactional(readOnly = true)
    public List<Row> upcoming(UUID courseId, Instant from, int limit) {
        return jdbc.sql(SELECT + " WHERE (course_id = :course OR course_id IS NULL) AND starts_at + make_interval(mins => duration_minutes) > :from ORDER BY starts_at, id LIMIT :limit")
                .param("course", courseId).param("from", odt(from)).param("limit", limit).query(EventStore::map).list();
    }

    @Transactional(readOnly = true)
    public List<Row> reminderCandidates(Instant now, Duration lead) {
        return jdbc.sql(SELECT + " WHERE reminder_sent_at IS NULL AND starts_at >= :now AND starts_at <= :until ORDER BY starts_at")
                .param("now", odt(now)).param("until", odt(now.plus(lead))).query(EventStore::map).list();
    }

    /** Idempotente entre instancias: solo la primera que marque recibe 1 fila. */
    @Transactional
    public boolean markReminded(UUID id, Instant at) {
        return jdbc.sql("UPDATE event SET reminder_sent_at = :at WHERE id = :id AND reminder_sent_at IS NULL")
                .param("id", id).param("at", odt(at)).update() == 1;
    }

    @Transactional
    public boolean clearReminder(UUID id) {
        return jdbc.sql("UPDATE event SET reminder_sent_at = NULL WHERE id = :id AND reminder_sent_at IS NOT NULL").param("id", id).update() == 1;
    }

    private static OffsetDateTime odt(Instant i) { return i == null ? null : i.atOffset(ZoneOffset.UTC); }
    private static Instant instant(ResultSet rs, String col) throws SQLException { var v = rs.getObject(col, OffsetDateTime.class); return v == null ? null : v.toInstant(); }

    private static Row map(ResultSet rs, int i) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getObject("course_id", UUID.class), rs.getString("title"), rs.getString("description"),
                instant(rs, "starts_at"), rs.getInt("duration_minutes"), rs.getString("timezone"), rs.getString("location_kind"),
                rs.getString("location_url"), rs.getString("location_address"), rs.getObject("cover_asset_id", UUID.class),
                rs.getObject("created_by", UUID.class), instant(rs, "created_at"), instant(rs, "updated_at"), rs.getInt("sequence"),
                instant(rs, "reminder_sent_at"));
    }
}
```

- [ ] **Step 5: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest=EventStoreTest`
Expected: PASS (4 pruebas).

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/calendar backend/src/main/resources/application.yml backend/src/test/java/cloud/aulasvirtuales/lms/calendar
git commit -m "feat(calendar): módulo, propiedades y EventStore con RLS"
```

---

### Task 3: Reglas, servicio, vistas y API REST de eventos

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventAccess.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventRules.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventService.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventViews.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventNotifier.java` (versión mínima; se completa en la Task 4)
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/web/EventRequests.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/web/EventController.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java` (añadir `EVENT_INVALID_WINDOW`, `EVENT_LOCATION_INVALID`, `EVENT_LOCATION_REQUIRED`, `EVENT_TIMEZONE_INVALID`, todos 422; copiar cómo está definido `LINK_INVALID`)
- Modify (si hace falta): `backend/src/main/java/cloud/aulasvirtuales/lms/access/Permissions.java` (interfaz pública `boolean has(String capability)` para el usuario actual, implementada en `access.internal` sobre `PermissionService`) si ningún módulo expone ya esa consulta fuera de `@PreAuthorize`
- Modify: `frontend/src/lib/bff/upstream.ts` (si `ALLOWED` enumera recursos de `tenant/…`, añadir `tenant/events` y `tenant/calendar`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/web/EventFlowTest.java`

**Interfaces:**
- Consumes: `EventStore` (Task 2), `Courses.find/isHiddenFor`, `Materials.canEdit/canView`, `Enrollments.isEnrolled`, `UserAccounts.findById`, `Assets` (URL pública de un activo READY: el método que usa la portada del sitio), `Permissions.has`.
- Produces: `EventViews.EventView(UUID id, UUID courseId, String courseName, String title, String description, Instant startsAt, Instant endsAt, int durationMinutes, String timezone, String locationKind, String locationUrl, String locationAddress, String coverUrl, EventViews.Author createdBy, boolean canEdit, int sequence)`; `EventService.Spec(UUID courseId, String title, String description, Instant startsAt, Integer durationMinutes, String timezone, String locationKind, String locationUrl, String locationAddress, UUID coverAssetId)`; `EventService.create(Spec)`, `update(UUID, Spec)`, `delete(UUID)`, `get(UUID)`, `require(UUID)`, `view(Row)`; `EventAccess.canSee(Row, UUID userId)`, `canEdit(Row)`, `currentUser()`.

- [ ] **Step 1: Escribir la prueba de flujo**

```java
package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class EventFlowTest extends AbstractIntegrationTest {
    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    TestFixtures.ProvisionedTenant t; TenantApi api; String admin, teacher, student, outsider, courseId;

    static final String EVENT = """
            {"title":"Clase en vivo","description":"Traer **dudas**","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123"}""";

    @BeforeEach
    void seed() {
        t = fixtures.provision("ev");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"EV1\",\"fullName\":\"Eventos 1\"}"), "$.id");
        // Usuarios y matrículas exactamente como ForumFlowSupport.seedCourse (abrirlo y copiar los pasos: createUser, login y la
        // matrícula manual con roleCode 'teacher' / 'student'); el outsider no se matricula.
        teacher = api.login(api.createUser(admin, "profe"), "ClaveUser123!");
        student = api.login(api.createUser(admin, "alumna"), "ClaveUser123!");
        outsider = api.login(api.createUser(admin, "ajeno"), "ClaveUser123!");
        enrol("profe", "teacher");
        enrol("alumna", "student");
    }

    @Test
    void teacherCreatesCourseEventAndStudentSeesItWithJoinLink() {
        var r = api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT);
        assertThat(r).hasStatus(201);
        String id = TenantApi.json(r, "$.id");
        assertThat(TenantApi.<String>json(r, "$.endsAt")).isEqualTo("2026-11-03T16:00:00Z");
        assertThat(TenantApi.<String>json(r, "$.startsAt")).isEqualTo("2026-11-03T15:00:00Z"); // el servidor no convierte
        assertThat(TenantApi.<Boolean>json(r, "$.canEdit")).isTrue();
        var seen = api.get(student, "/api/tenant/events/" + id);
        assertThat(seen).hasStatusOk();
        assertThat(TenantApi.<String>json(seen, "$.locationUrl")).isEqualTo("https://zoom.us/j/123");
        assertThat(TenantApi.<String>json(seen, "$.courseName")).isEqualTo("Eventos 1");
        assertThat(TenantApi.<Boolean>json(seen, "$.canEdit")).isFalse();
        assertThat(api.get(outsider, "/api/tenant/events/" + id)).hasStatus(404);
    }

    @Test
    void studentCannotCreateAndOutsiderCannotEdit() {
        assertThat(api.post(student, "/api/tenant/courses/" + courseId + "/events", EVENT)).hasStatus(403);
        String id = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT), "$.id");
        assertThat(api.patch(student, "/api/tenant/events/" + id, "{\"title\":\"x\"}")).hasStatus(403);
        assertThat(api.delete(outsider, "/api/tenant/events/" + id)).hasStatus(404);
        assertThat(api.delete(teacher, "/api/tenant/events/" + id)).hasStatus(204);
        assertThat(api.get(teacher, "/api/tenant/events/" + id)).hasStatus(404);
    }

    @Test
    void institutionEventNeedsEventManage() {
        assertThat(api.post(teacher, "/api/tenant/events", EVENT)).hasStatus(403);
        var r = api.post(admin, "/api/tenant/events", EVENT);
        assertThat(r).hasStatus(201);
        assertThat(TenantApi.<Object>json(r, "$.courseId")).isNull();
        assertThat(api.get(outsider, "/api/tenant/events/" + TenantApi.json(r, "$.id"))).hasStatusOk();
    }

    @Test
    void validation() {
        String base = "/api/tenant/courses/" + courseId + "/events";
        assertThat(api.post(teacher, base, EVENT.replace("\"durationMinutes\":60", "\"durationMinutes\":15"))).hasStatus(422);
        assertThat(api.post(teacher, base, EVENT.replace("https://zoom.us/j/123", "javascript:alert(1)"))).hasStatus(422);
        assertThat(api.post(teacher, base, EVENT.replace("https://zoom.us/j/123", "http://zoom.us/j/1"))).hasStatus(422);
        assertThat(api.post(teacher, base, EVENT.replace("https://zoom.us/j/123", "HTTPS://zoom.us/j/1"))).hasStatus(422);
        assertThat(api.post(teacher, base, EVENT.replace("America/Guayaquil", "Marte/Olympus"))).hasStatus(422);
        assertThat(api.post(teacher, base, EVENT.replace("2026-11-03", "2031-11-03"))).hasStatus(422);
        String presencial = EVENT.replace("\"locationKind\":\"ONLINE\",\"locationUrl\":\"https://zoom.us/j/123\"", "\"locationKind\":\"IN_PERSON\"");
        assertThat(api.post(teacher, base, presencial)).hasStatus(422); // falta la dirección
        assertThat(api.post(teacher, base, presencial.replace("\"locationKind\":\"IN_PERSON\"", "\"locationKind\":\"IN_PERSON\",\"locationAddress\":\"Aula 204\""))).hasStatus(201);
    }

    @Test
    void movingAnEventBumpsSequenceButRenamingDoesNot() {
        String id = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT), "$.id");
        var moved = api.patch(teacher, "/api/tenant/events/" + id, "{\"startsAt\":\"2026-11-10T15:00:00Z\"}");
        assertThat(moved).hasStatusOk();
        assertThat(TenantApi.<Integer>json(moved, "$.sequence")).isEqualTo(1);
        var renamed = api.patch(teacher, "/api/tenant/events/" + id, "{\"title\":\"Otro título\"}");
        assertThat(TenantApi.<Integer>json(renamed, "$.sequence")).isEqualTo(1);
        assertThat(TenantApi.<String>json(renamed, "$.title")).isEqualTo("Otro título");
    }

    private void enrol(String username, String roleCode) {
        // Copiar literalmente de ForumFlowSupport.seedCourse la llamada que matricula (ruta y JSON), con roleCode = 'teacher' o 'student'.
    }
}
```

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=EventFlowTest`
Expected: 404 en todas (no hay controlador).

- [ ] **Step 3: Reglas**

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.net.URI;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

/** Validación de dominio (espejo de la del frontend). Lo que no cumple ⇒ 422 con un código propio. */
final class EventRules {
    static final int MIN_MINUTES = 30, MAX_MINUTES = 1440, TITLE_MAX = 200, DESCRIPTION_MAX = 5000, URL_MAX = 512, ADDRESS_MAX = 300;
    static final Duration PAST_LIMIT = Duration.ofDays(365), FUTURE_LIMIT = Duration.ofDays(730);
    private EventRules() { }

    static void requireWindow(Instant startsAt, Instant now) {
        if (startsAt == null || startsAt.isBefore(now.minus(PAST_LIMIT)) || startsAt.isAfter(now.plus(FUTURE_LIMIT))) throw new DomainException(ErrorCode.EVENT_INVALID_WINDOW);
    }
    static void requireDuration(int minutes) {
        if (minutes < MIN_MINUTES || minutes > MAX_MINUTES) throw new DomainException(ErrorCode.EVENT_INVALID_WINDOW);
    }
    static String requireZone(String tz) {
        try {
            if (tz == null || tz.isBlank() || tz.length() > 64) throw new DateTimeException("tz");
            return ZoneId.of(tz).getId();
        } catch (DateTimeException e) { throw new DomainException(ErrorCode.EVENT_TIMEZONE_INVALID); }
    }
    /** ONLINE exige `https://` en minúsculas con host; IN_PERSON exige dirección. Devuelve {url, address} con el otro campo nulo. */
    static String[] requireLocation(String kind, String url, String address) {
        if ("ONLINE".equals(kind)) {
            if (url == null || url.isBlank()) throw new DomainException(ErrorCode.EVENT_LOCATION_REQUIRED);
            String raw = url.trim();
            if (raw.length() > URL_MAX || !raw.startsWith("https://")) throw new DomainException(ErrorCode.EVENT_LOCATION_INVALID);
            try {
                URI u = URI.create(raw);
                if (u.getHost() == null || u.getHost().isBlank()) throw new DomainException(ErrorCode.EVENT_LOCATION_INVALID);
            } catch (IllegalArgumentException e) { throw new DomainException(ErrorCode.EVENT_LOCATION_INVALID); }
            return new String[] { raw, null };
        }
        if ("IN_PERSON".equals(kind)) {
            if (address == null || address.isBlank() || address.trim().length() > ADDRESS_MAX) throw new DomainException(ErrorCode.EVENT_LOCATION_REQUIRED);
            return new String[] { null, address.trim() };
        }
        throw new DomainException(ErrorCode.EVENT_LOCATION_INVALID);
    }
    static String requireTitle(String t) {
        if (t == null || t.isBlank() || t.trim().length() > TITLE_MAX || t.contains("\n")) throw new DomainException(ErrorCode.VALIDATION);
        return t.trim();
    }
    static String description(String d) {
        String v = d == null ? "" : d.strip();
        if (v.length() > DESCRIPTION_MAX) throw new DomainException(ErrorCode.VALIDATION);
        return v;
    }
}
```

Si `ErrorCode.VALIDATION` no existe como 422, usar el código que use `AssignmentRules` para campos inválidos (abrirla y copiar).

- [ ] **Step 4: Acceso**

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Quién ve y quién edita. Evento de curso: miembros con matrícula y editores; de institución: cualquier usuario del tenant. */
@Component
class EventAccess {
    private final Courses courses; private final Materials materials; private final Enrollments enrollments; private final Permissions perms;
    EventAccess(Courses courses, Materials materials, Enrollments enrollments, Permissions perms) { this.courses = courses; this.materials = materials; this.enrollments = enrollments; this.perms = perms; }

    boolean canSee(EventStore.Row e, UUID userId) {
        if (e.courseId() == null) return true;
        if (courses.find(e.courseId()).isEmpty()) return false;
        if (materials.canEdit(e.courseId())) return true;
        if (courses.isHiddenFor(e.courseId(), userId)) return false;
        return enrollments.isEnrolled(userId, e.courseId());
    }
    boolean canEdit(EventStore.Row e) { return e.courseId() == null ? perms.has(Capabilities.EVENT_MANAGE) : materials.canEdit(e.courseId()); }
    void requireCreateInCourse(UUID courseId) {
        if (courses.find(courseId).isEmpty() || !materials.canView(courseId)) throw new DomainException(ErrorCode.NOT_FOUND);
        if (!materials.canEdit(courseId)) throw new DomainException(ErrorCode.FORBIDDEN);
    }
    void requireCreateInInstitution() { if (!perms.has(Capabilities.EVENT_MANAGE)) throw new DomainException(ErrorCode.FORBIDDEN); }
    UUID currentUser() { return AuthenticatedPrincipal.current().userId(); }
}
```

`Permissions`: antes de crearla, buscar cómo `withdrawal` o `billing` preguntan por una capability fuera de `@PreAuthorize` (`grep -rn "perm.has\|permissions.has" backend/src/main/java`); si ya hay una interfaz pública en `access`, usarla; si no, crear `access/Permissions.java` (`boolean has(String capability)`) implementada en `access/internal` delegando en `PermissionService.has(AuthenticatedPrincipal.current().userId(), capability)`.

- [ ] **Step 5: Vistas, notificador mínimo y servicio**

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import java.time.Instant;
import java.util.UUID;

public final class EventViews {
    public record Author(UUID id, String name) { }
    public record EventView(UUID id, UUID courseId, String courseName, String title, String description, Instant startsAt, Instant endsAt,
                            int durationMinutes, String timezone, String locationKind, String locationUrl, String locationAddress,
                            String coverUrl, Author createdBy, boolean canEdit, int sequence) { }
    private EventViews() { }
}
```

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import org.springframework.stereotype.Component;

/** Avisos del calendario; se completa en la tarea de avisos. */
@Component
class EventNotifier {
    void created(EventStore.Row e) { }
    void cancelled(EventStore.Row e) { }
}
```

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.internal.EventViews.Author;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.EventView;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EventService {
    public record Spec(UUID courseId, String title, String description, Instant startsAt, Integer durationMinutes, String timezone,
                       String locationKind, String locationUrl, String locationAddress, UUID coverAssetId) { }

    private final EventStore store; private final EventAccess access; private final Courses courses; private final UserAccounts users;
    private final Assets assets; private final CalendarClock clock; private final CalendarProperties props; private final EventNotifier notifier;

    public EventService(EventStore store, EventAccess access, Courses courses, UserAccounts users, Assets assets, CalendarClock clock,
                        CalendarProperties props, EventNotifier notifier) {
        this.store = store; this.access = access; this.courses = courses; this.users = users; this.assets = assets; this.clock = clock; this.props = props; this.notifier = notifier;
    }

    @Transactional
    public EventView create(Spec s) {
        if (s.courseId() == null) access.requireCreateInInstitution(); else access.requireCreateInCourse(s.courseId());
        Instant now = clock.now();
        EventRules.requireWindow(s.startsAt(), now);
        EventRules.requireDuration(s.durationMinutes() == null ? -1 : s.durationMinutes());
        String[] loc = EventRules.requireLocation(s.locationKind(), s.locationUrl(), s.locationAddress());
        var row = new EventStore.Row(null, s.courseId(), EventRules.requireTitle(s.title()), EventRules.description(s.description()), s.startsAt(),
                s.durationMinutes(), EventRules.requireZone(s.timezone()), s.locationKind(), loc[0], loc[1], s.coverAssetId(), access.currentUser(),
                null, null, 0, null);
        UUID id = store.insert(row);
        EventStore.Row saved = store.find(id).orElseThrow();
        notifier.created(saved);
        return view(saved);
    }

    @Transactional
    public EventView update(UUID id, Spec p) {
        EventStore.Row e = require(id);
        if (!access.canEdit(e)) throw new DomainException(ErrorCode.FORBIDDEN);
        Instant now = clock.now();
        Instant startsAt = p.startsAt() != null ? p.startsAt() : e.startsAt();
        int duration = p.durationMinutes() != null ? p.durationMinutes() : e.durationMinutes();
        String kind = p.locationKind() != null ? p.locationKind() : e.locationKind();
        boolean sameKind = kind.equals(e.locationKind());
        String url = p.locationUrl() != null ? p.locationUrl() : (sameKind ? e.locationUrl() : null);
        String address = p.locationAddress() != null ? p.locationAddress() : (sameKind ? e.locationAddress() : null);
        EventRules.requireWindow(startsAt, now);
        EventRules.requireDuration(duration);
        String[] loc = EventRules.requireLocation(kind, url, address);
        boolean moved = !startsAt.equals(e.startsAt()) || duration != e.durationMinutes() || !sameKind
                || !Objects.equals(loc[0], e.locationUrl()) || !Objects.equals(loc[1], e.locationAddress());
        var next = new EventStore.Row(e.id(), e.courseId(), p.title() != null ? EventRules.requireTitle(p.title()) : e.title(),
                p.description() != null ? EventRules.description(p.description()) : e.description(), startsAt, duration,
                p.timezone() != null ? EventRules.requireZone(p.timezone()) : e.timezone(), kind, loc[0], loc[1],
                p.coverAssetId() != null ? p.coverAssetId() : e.coverAssetId(), e.createdBy(), e.createdAt(), e.updatedAt(),
                moved ? e.sequence() + 1 : e.sequence(), e.reminderSentAt());
        store.update(next);
        // Se movió a más de 24 h: vuelve a avisar. Si el recordatorio ya salió y sigue dentro de las 24 h, no se repite.
        if (moved && e.reminderSentAt() != null && startsAt.isAfter(now.plus(props.reminderLead()))) store.clearReminder(id);
        return view(store.find(id).orElseThrow());
    }

    @Transactional
    public void delete(UUID id) {
        EventStore.Row e = require(id);
        if (!access.canEdit(e)) throw new DomainException(ErrorCode.FORBIDDEN);
        store.delete(id);
        notifier.cancelled(e);
    }

    @Transactional(readOnly = true)
    public EventView get(UUID id) { return view(require(id)); }

    /** 404 si no existe o el usuario actual no puede verlo (no se distingue, como el resto de la plataforma). */
    public EventStore.Row require(UUID id) {
        EventStore.Row e = store.find(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!access.canSee(e, access.currentUser())) throw new DomainException(ErrorCode.NOT_FOUND);
        return e;
    }

    public EventView view(EventStore.Row e) {
        String courseName = e.courseId() == null ? null : courses.find(e.courseId()).map(CourseView::fullName).orElse(null);
        String author = users.findById(e.createdBy()).map(UserAccount::displayName).orElse("");
        String cover = e.coverAssetId() == null ? null : assets.publicUrl(e.coverAssetId()).orElse(null);
        return new EventView(e.id(), e.courseId(), courseName, e.title(), e.description(), e.startsAt(), e.endsAt(), e.durationMinutes(), e.timezone(),
                e.locationKind(), e.locationUrl(), e.locationAddress(), cover, new Author(e.createdBy(), author), access.canEdit(e), e.sequence());
    }
}
```

`assets.publicUrl(id)`: usar el método real de `storage.Assets` que da la URL pública de un activo READY (el que usa la portada del sitio); si devuelve `AssetView` con `url()`, adaptar a `assets.find(id).map(AssetView::url)`.

- [ ] **Step 6: Requests y controlador**

```java
package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.EventService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

public final class EventRequests {
    private EventRequests() { }
    public record Create(@NotBlank(message = "{validation.required}") @Size(max = 200) String title, @Size(max = 5000) String description,
                         @NotNull Instant startsAt, @NotNull Integer durationMinutes, @NotBlank @Size(max = 64) String timezone,
                         @NotBlank String locationKind, @Size(max = 512) String locationUrl, @Size(max = 300) String locationAddress, UUID coverAssetId) {
        public EventService.Spec toSpec(UUID courseId) { return new EventService.Spec(courseId, title, description, startsAt, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId); }
    }
    public record Update(@Size(max = 200) String title, @Size(max = 5000) String description, Instant startsAt, Integer durationMinutes,
                         @Size(max = 64) String timezone, String locationKind, @Size(max = 512) String locationUrl, @Size(max = 300) String locationAddress, UUID coverAssetId) {
        public EventService.Spec toSpec() { return new EventService.Spec(null, title, description, startsAt, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId); }
    }
}
```

```java
package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.EventService;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.EventView;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Eventos del calendario: de curso (quien edita el curso) y de institución (`event:manage`). Las reglas viven en el servicio. */
@RestController
@PreAuthorize("hasRole('USER')")
public class EventController {
    private final EventService events;
    public EventController(EventService events) { this.events = events; }

    @PostMapping("/api/tenant/courses/{courseId}/events")
    public ResponseEntity<EventView> createInCourse(@PathVariable UUID courseId, @Valid @RequestBody EventRequests.Create body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(events.create(body.toSpec(courseId)));
    }
    @PostMapping("/api/tenant/events")
    public ResponseEntity<EventView> createInInstitution(@Valid @RequestBody EventRequests.Create body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(events.create(body.toSpec(null)));
    }
    @GetMapping("/api/tenant/events/{id}")
    public ResponseEntity<EventView> get(@PathVariable UUID id) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(events.get(id)); }
    @PatchMapping("/api/tenant/events/{id}")
    public ResponseEntity<EventView> update(@PathVariable UUID id, @Valid @RequestBody EventRequests.Update body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(events.update(id, body.toSpec()));
    }
    @DeleteMapping("/api/tenant/events/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) { events.delete(id); return ResponseEntity.noContent().build(); }
}
```

- [ ] **Step 7: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest=EventFlowTest,EventStoreTest,ModularityTest`
Expected: PASS. Si `ModularityTest` falla por una dependencia de `calendar` a `access.internal`, resolverla con la interfaz pública `Permissions` del Step 4.

- [ ] **Step 8: Commit**

```bash
git add backend/src frontend/src/lib/bff
git commit -m "feat(calendar): reglas, servicio y API REST de eventos de curso e institución"
```

---

### Task 4: Audiencia, avisos (`event.created`, `event.reminder`, `event.cancelled`) y scheduler

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/CalendarNotificationTypes.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventAudience.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/EventNotifier.java` (completar)
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/CalendarJobs.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/CalendarScheduler.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/identity/UserAccounts.java`, `identity/internal/UserAccountService.java` y el repositorio JPA en `identity/internal/repo` (nuevo `List<UUID> activeUserIds()`)
- Modify: `backend/src/main/resources/messages.properties`, `messages_en.properties`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/CalendarJobsTest.java`

**Interfaces:**
- Consumes: `Notifications.publish(NotificationRequest)`, `Enrollments.enrolledUserIds(courseId)`, `Courses.isHiddenFor(courseId, userId)`, `UserAccounts.activeUserIds()`.
- Produces: `EventAudience.recipients(Row e, UUID exceptActor)`, `EventNotifier.created/reminder/cancelled(Row)`, `CalendarJobs.tick(Instant now)`.

- [ ] **Step 1: Escribir la prueba**

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

class CalendarJobsTest extends AbstractIntegrationTest {
    @Autowired CalendarJobs jobs; @Autowired EventStore store; @Autowired TestFixtures fixtures;
    @MockitoBean Notifications notifications; // si el proyecto usa @MockBean, copiar lo que haga AssignmentJobsTest o ActivityJobsTest

    @Test
    void remindsOnceWithinLeadAndLinksToTheInstitutionCalendar() {
        var t = fixtures.provision("cj");
        Instant now = Instant.parse("2026-11-02T15:00:00Z");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID soon = store.insert(new EventStore.Row(null, null, "Reunión general", "", now.plus(Duration.ofHours(23)), 60, "UTC", "ONLINE",
                    "https://meet.google.com/x", null, null, t.adminUserId(), null, null, 0, null));
            jobs.tick(now);
            jobs.tick(now);
            var captor = ArgumentCaptor.forClass(NotificationRequest.class);
            verify(notifications, times(1)).publish(captor.capture());
            assertThat(captor.getValue().type()).isEqualTo("event.reminder");
            assertThat(captor.getValue().recipients()).contains(t.adminUserId());
            assertThat(captor.getValue().link()).isEqualTo("/calendar?evento=" + soon);
            assertThat(captor.getValue().params().get(0)).isEqualTo("Reunión general");
            assertThat(store.find(soon).orElseThrow().reminderSentAt()).isEqualTo(now);
        });
    }

    @Test
    void courseEventReachesEnrolledOnlyAndNotWhenCourseHidden() {
        // Preparar como EventFlowTest (curso, profe y alumna matriculados, ajeno sin matrícula) por la API; insertar un evento de curso con
        // el store dentro de TenantContext.runAs; tick ⇒ destinatarios = {profe, alumna}, sin el ajeno. Ocultar el curso
        // (PATCH /api/tenant/courses/{id} {"visible":false}), insertar otro evento, tick ⇒ destinatarios = {profe} (la alumna no ve un curso oculto).
    }
}
```

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=CalendarJobsTest`
Expected: error de compilación (`CalendarJobs` no existe).

- [ ] **Step 3: Tipos de aviso y textos**

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
class CalendarNotificationTypes implements NotificationTypes {
    static final String CREATED = "event.created";
    static final String REMINDER = "event.reminder";
    static final String CANCELLED = "event.cancelled";
    @Override public List<NotificationType> types() {
        return List.of(new NotificationType(CREATED, NotificationMode.IN_APP, false),
                       new NotificationType(REMINDER, NotificationMode.ALL, false),
                       new NotificationType(CANCELLED, NotificationMode.ALL, false));
    }
}
```

`messages.properties` (traducir en `messages_en.properties`); parámetros `{0}` título, `{1}` fecha y hora en la zona del evento (texto ya formateado), `{2}` lugar:

```properties
notification.event.created.title=Nuevo evento en el calendario
notification.event.created.body=«{0}»: {1}, {2}.
notification.event.created.email.subject=Nuevo evento: {0}
notification.event.created.email.body=Se agendó «{0}» para el {1} ({2}).\n\nEntre en la plataforma para ver los detalles y añadirlo a su calendario.
notification.event.created.pref.label=Eventos nuevos
notification.event.created.pref.description=Aviso cuando se agenda un evento en un curso suyo o en la institución.
notification.event.reminder.title=Mañana: {0}
notification.event.reminder.body=«{0}» es el {1} ({2}).
notification.event.reminder.email.subject=Mañana: {0}
notification.event.reminder.email.body=Le recordamos que «{0}» es el {1} ({2}).\n\nEntre en la plataforma para unirse o ver los detalles.
notification.event.reminder.pref.label=Recordatorio de eventos (24 h antes)
notification.event.reminder.pref.description=Un aviso el día anterior a cada evento de sus cursos o de la institución.
notification.event.cancelled.title=Evento cancelado
notification.event.cancelled.body=«{0}» del {1} fue cancelado.
notification.event.cancelled.email.subject=Cancelado: {0}
notification.event.cancelled.email.body=El evento «{0}» previsto para el {1} fue cancelado.
notification.event.cancelled.pref.label=Eventos cancelados
notification.event.cancelled.pref.description=Aviso cuando se cancela un evento al que tenía acceso.
```

- [ ] **Step 4: Audiencia, `activeUserIds` y notificador**

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Evento de curso: matriculados que ven el curso (si está oculto, solo quienes lo editan, que no se calculan aquí: el scheduler no tiene principal,
 *  así que un curso oculto no avisa a nadie salvo a los matriculados con rol de edición que `isHiddenFor` deje pasar). Institución: todos los activos. */
@Component
class EventAudience {
    private final Enrollments enrollments; private final Courses courses; private final UserAccounts users;
    EventAudience(Enrollments enrollments, Courses courses, UserAccounts users) { this.enrollments = enrollments; this.courses = courses; this.users = users; }

    List<UUID> recipients(EventStore.Row e, UUID exceptActor) {
        List<UUID> base = e.courseId() == null ? users.activeUserIds()
                : enrollments.enrolledUserIds(e.courseId()).stream().filter(u -> !courses.isHiddenFor(e.courseId(), u)).toList();
        return base.stream().filter(u -> !u.equals(exceptActor)).distinct().toList();
    }
}
```

`UserAccounts.activeUserIds()`: en el repositorio JPA de `identity/internal/repo` añadir `@Query("select u.id from AppUser u where u.status = cloud.aulasvirtuales.lms.identity.internal.domain.UserStatus.ACTIVE") List<UUID> activeIds();` (ajustar el nombre del enum al real) y exponerlo en `UserAccountService` como `activeUserIds()`.

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
class EventNotifier {
    private final Notifications notifications; private final EventAudience audience;
    EventNotifier(Notifications notifications, EventAudience audience) { this.notifications = notifications; this.audience = audience; }

    void created(EventStore.Row e) { afterCommit(() -> publish(CalendarNotificationTypes.CREATED, e, audience.recipients(e, e.createdBy()))); }
    void reminder(EventStore.Row e) { publish(CalendarNotificationTypes.REMINDER, e, audience.recipients(e, null)); }
    void cancelled(EventStore.Row e) { List<UUID> to = audience.recipients(e, null); afterCommit(() -> publish(CalendarNotificationTypes.CANCELLED, e, to)); }

    private void publish(String type, EventStore.Row e, List<UUID> recipients) {
        if (recipients.isEmpty()) return;
        String when = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.forLanguageTag("es")).format(e.startsAt().atZone(ZoneId.of(e.timezone()))) + " (" + e.timezone() + ")";
        String where = "ONLINE".equals(e.locationKind()) ? "en línea" : e.locationAddress();
        String link = e.courseId() == null ? "/calendar?evento=" + e.id() : "/courses/" + e.courseId() + "?tab=calendar&evento=" + e.id();
        notifications.publish(new NotificationRequest(type, recipients, null, e.courseId(),
                List.of(NotificationRequest.clampParam(e.title()), NotificationRequest.clampParam(when), NotificationRequest.clampParam(where)), link));
    }
    /** Tras el commit (como ForumNotifier): un rollback no debe dejar avisos de un evento que no existe. Sin transacción, al instante. */
    private static void afterCommit(Runnable r) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) { r.run(); return; }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() { @Override public void afterCommit() { r.run(); } });
    }
}
```

Los destinatarios de `cancelled` se calculan **antes** de borrar (el método recibe la fila ya leída y la audiencia no depende de la fila en la tabla), por eso `delete` del servicio llama a `notifier.cancelled(e)` con la fila previa.

- [ ] **Step 5: Jobs y scheduler**

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class CalendarJobs {
    private static final Logger log = LoggerFactory.getLogger(CalendarJobs.class);
    private final EventStore store; private final EventNotifier notifier; private final CalendarProperties props; private final TransactionTemplate tx;
    CalendarJobs(EventStore store, EventNotifier notifier, CalendarProperties props, PlatformTransactionManager txm) { this.store = store; this.notifier = notifier; this.props = props; this.tx = new TransactionTemplate(txm); }

    void tick(Instant now) {
        List<EventStore.Row> due = tx.execute(st -> store.reminderCandidates(now, props.reminderLead()));
        for (EventStore.Row e : due) {
            try {
                tx.executeWithoutResult(st -> { if (store.markReminded(e.id(), now)) notifier.reminder(e); });
            } catch (RuntimeException ex) {
                log.warn("Recordatorio de evento fallido ({}): {}", e.id(), ex.getClass().getName());
            }
        }
    }
}
```

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class CalendarScheduler {
    private static final Logger log = LoggerFactory.getLogger(CalendarScheduler.class);
    private final TenantLookup tenants; private final CalendarJobs jobs; private final CalendarClock clock;
    CalendarScheduler(TenantLookup tenants, CalendarJobs jobs, CalendarClock clock) { this.tenants = tenants; this.jobs = jobs; this.clock = clock; }

    @Scheduled(fixedDelayString = "${app.calendar.tick:PT15M}", initialDelayString = "${app.calendar.initial-delay:PT1M}")
    void tick() {
        Instant now = clock.now();
        for (UUID tenantId : tenants.activeTenantIds()) {
            try { TenantContext.runAs(tenantId, () -> jobs.tick(now)); }
            catch (RuntimeException e) { log.warn("Recordatorios de eventos fallidos para el tenant {}: {}", tenantId, e.getClass().getName()); }
        }
    }
}
```

(`activeTenantIds()`: el mismo método de `TenantLookup` que usa `ActivityScheduler`; copiar su nombre exacto.)

- [ ] **Step 6: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest=CalendarJobsTest,EventFlowTest,ModularityTest`
Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add backend/src
git commit -m "feat(calendar): avisos event.created/reminder/cancelled, audiencia y recordatorio 24 h"
```

---

### Task 5: `DeadlineSource` (tareas y actividades) y consultas del calendario

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/DeadlineSource.java`, `calendar/Deadline.java` (públicos)
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/assignment/internal/AssignmentDeadlineSource.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/forum/internal/ForumDeadlineSource.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/CalendarQueryService.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/web/CalendarController.java`
- Modify: `assignment/internal/AssignmentStore.java` (nuevo `List<Config> dueBetween(UUID courseId, Instant from, Instant to)`), `forum/internal/ActivityStore.java` (nuevo `List<Row> dueBetween(UUID courseId, Instant from, Instant to)`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/web/CalendarQueryFlowTest.java`

**Interfaces:**
- Produces: `public record Deadline(String kind, UUID courseId, UUID itemId, String title, Instant at, String href)` (`kind` = `ASSIGNMENT` | `ACTIVITY`); `public interface DeadlineSource { List<Deadline> upcoming(UUID courseId, Instant from, Instant to); }`; `GET /api/tenant/calendar?from&to&courseId` → `{ events: EventView[], deadlines: Deadline[] }`; `GET /api/tenant/courses/{c}/calendar/upcoming?limit` → mismo cuerpo recortado.

- [ ] **Step 1: Escribir la prueba**

```java
class CalendarQueryFlowTest extends AbstractIntegrationTest {
    // misma preparación que EventFlowTest (admin, teacher, student, outsider, courseId) y la constante EVENT

    @Test
    void rangeListsCourseAndInstitutionEventsPlusDeadlines() {
        api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT);
        api.post(admin, "/api/tenant/events", EVENT.replace("Clase en vivo", "Acto general"));
        // Una tarea publicada con dueAt el 6 de noviembre: crear sección y tarea como en AssignmentFlowTest (POST …/assignments/sections/{s}
        // con dueAt "2026-11-06T04:59:00Z") y publicar el ítem por la ruta del material que use esa prueba.
        var r = api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-11-30T00:00:00Z");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(r, "$.events[*].title")).containsExactly("Clase en vivo", "Acto general");
        assertThat(TenantApi.<List<String>>json(r, "$.deadlines[*].kind")).containsExactly("ASSIGNMENT");
        assertThat(TenantApi.<String>json(r, "$.deadlines[0].href")).startsWith("/courses/" + courseId + "/learn?item=");
        var outsiderSees = api.get(outsider, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-11-30T00:00:00Z");
        assertThat(TenantApi.<List<String>>json(outsiderSees, "$.events[*].title")).containsExactly("Acto general");
        assertThat(TenantApi.<List<Object>>json(outsiderSees, "$.deadlines")).isEmpty();
    }

    @Test
    void hiddenCourseEventsAreOnlyForEditors() {
        api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT);
        api.patch(admin, "/api/tenant/courses/" + courseId, "{\"visible\":false}");
        assertThat(TenantApi.<List<Object>>json(api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-11-30T00:00:00Z"), "$.events")).isEmpty();
        assertThat(TenantApi.<List<Object>>json(api.get(teacher, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-11-30T00:00:00Z"), "$.events")).hasSize(1);
    }

    @Test
    void invalidRangesAre400() {
        assertThat(api.get(student, "/api/tenant/calendar?from=2026-11-30T00:00:00Z&to=2026-11-01T00:00:00Z")).hasStatus(400);
        assertThat(api.get(student, "/api/tenant/calendar?from=2026-01-01T00:00:00Z&to=2027-06-01T00:00:00Z")).hasStatus(400);
        assertThat(api.get(student, "/api/tenant/calendar?from=ayer&to=2026-11-01T00:00:00Z")).hasStatus(400);
    }

    @Test
    void upcomingForCourseIsCappedAndOrdered() {
        for (int d = 3; d <= 6; d++) api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT.replace("2026-11-03", "2026-11-0" + d));
        var r = api.get(student, "/api/tenant/courses/" + courseId + "/calendar/upcoming?limit=3");
        assertThat(TenantApi.<List<String>>json(r, "$.events[*].startsAt")).containsExactly("2026-11-03T15:00:00Z", "2026-11-04T15:00:00Z", "2026-11-05T15:00:00Z");
        assertThat(api.get(student, "/api/tenant/courses/" + courseId + "/calendar/upcoming?limit=50")).hasStatus(400);
    }
}
```

`upcoming` necesita que «ahora» sea anterior a noviembre de 2026: sustituir `CalendarClock` en la prueba con `@MockitoBean` devolviendo `Instant.parse("2026-11-01T12:00:00Z")` (mismo mecanismo con el que las pruebas del foro fijan `ForumClock`; si no lo hay, crear los eventos relativos a `Instant.now()` con `plus(Duration.ofDays(n))` y comparar ordenados).

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=CalendarQueryFlowTest`
Expected: 404.

- [ ] **Step 3: SPI y las dos implementaciones**

```java
package cloud.aulasvirtuales.lms.calendar;

import java.time.Instant;
import java.util.UUID;

/** Fecha límite de otra actividad del curso que el calendario muestra como entrada de solo lectura. */
public record Deadline(String kind, UUID courseId, UUID itemId, String title, Instant at, String href) { }
```

```java
package cloud.aulasvirtuales.lms.calendar;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Lo implementan los módulos con fechas límite (tareas, actividades del foro) aplicando su visibilidad al usuario actual. */
public interface DeadlineSource {
    List<Deadline> upcoming(UUID courseId, Instant from, Instant to);
}
```

`AssignmentDeadlineSource` (`assignment.internal`, `@Component`):

```java
@Override public List<Deadline> upcoming(UUID courseId, Instant from, Instant to) {
    return assignments.dueBetween(courseId, from, to).stream()
            .flatMap(c -> materials.activityItem(courseId, c.itemId(), ItemKind.ASSIGNMENT).filter(ActivityItemView::visibleToCurrentUser)
                    .map(item -> new Deadline("ASSIGNMENT", courseId, c.itemId(), item.title(), c.dueAt(), "/courses/" + courseId + "/learn?item=" + c.itemId())).stream())
            .toList();
}
```

`AssignmentStore.dueBetween`: `SELECT + " WHERE i.course_id = :course AND a.due_at >= :from AND a.due_at < :to ORDER BY a.due_at"`. `ForumDeadlineSource` (`forum.internal`): igual sobre `ActivityStore.dueBetween` (filas con `due_at` en rango, o `close_at` si `due_at` es nulo), `ItemKind.FORUM`, `kind = "ACTIVITY"`, `href = "/courses/" + courseId + "/community/activities/" + itemId`.

- [ ] **Step 4: Consulta y controlador**

```java
package cloud.aulasvirtuales.lms.calendar.internal;

@Service
public class CalendarQueryService {
    public record Page(List<EventView> events, List<Deadline> deadlines) { }
    static final Duration MAX_RANGE = Duration.ofDays(92);
    private final EventStore store; private final EventService events; private final EventAccess access; private final Enrollments enrollments;
    private final Courses courses; private final Materials materials; private final List<DeadlineSource> sources; private final CalendarClock clock;
    // constructor con todos los campos (Spring inyecta en `sources` todas las implementaciones de DeadlineSource)

    @Transactional(readOnly = true)
    public Page range(Instant from, Instant to, UUID courseId) {
        if (from == null || to == null || !to.isAfter(from) || Duration.between(from, to).compareTo(MAX_RANGE) > 0) throw new DomainException(ErrorCode.VALIDATION);
        UUID me = access.currentUser();
        List<UUID> candidates = courseId != null ? List.of(courseId) : enrollments.courseIdsOf(me);
        List<UUID> visible = candidates.stream().filter(c -> courses.find(c).isPresent() && (materials.canEdit(c) || (!courses.isHiddenFor(c, me) && materials.canView(c)))).toList();
        List<EventView> ev = store.between(from, to, visible, courseId == null).stream().filter(e -> access.canSee(e, me)).map(events::view).toList();
        List<Deadline> dl = visible.stream().flatMap(c -> sources.stream().flatMap(s -> s.upcoming(c, from, to).stream())).sorted(Comparator.comparing(Deadline::at)).toList();
        return new Page(ev, dl);
    }

    @Transactional(readOnly = true)
    public Page upcoming(UUID courseId, int limit) {
        Instant now = clock.now();
        Page p = range(now, now.plus(MAX_RANGE), courseId);
        return new Page(p.events().stream().limit(limit).toList(), p.deadlines().stream().limit(limit).toList());
    }
}
```

`ErrorCode.VALIDATION` debe mapear a **400** en `ProblemAdvice` para los rangos (si en el proyecto `VALIDATION` es 422, usar el código que el `ProblemAdvice` devuelva como 400 para parámetros, p. ej. el de `MethodArgumentTypeMismatch`; comprobar con la prueba).

`CalendarController` (`@RestController`, `@PreAuthorize("hasRole('USER')")`):

```java
@GetMapping("/api/tenant/calendar")
public ResponseEntity<CalendarQueryService.Page> range(@RequestParam Instant from, @RequestParam Instant to, @RequestParam(required = false) UUID courseId) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(queries.range(from, to, courseId));
}
@GetMapping("/api/tenant/courses/{courseId}/calendar/upcoming")
public ResponseEntity<CalendarQueryService.Page> upcoming(@PathVariable UUID courseId, @RequestParam(defaultValue = "3") int limit) {
    if (limit < 1 || limit > 10) throw new DomainException(ErrorCode.VALIDATION);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(queries.upcoming(courseId, limit));
}
```

Un `from` no ISO lo rechaza Spring con 400 antes de llegar al servicio. Si `courseId` no es visible para el usuario, `range` devuelve listas vacías (no 404): el widget no debe romper la ficha.

- [ ] **Step 5: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest=CalendarQueryFlowTest,ModularityTest`
Expected: PASS. `assignment` y `forum` pueden depender de `calendar` (API pública); `calendar` no importa nada `internal` de ellos.

- [ ] **Step 6: Commit**

```bash
git add backend/src
git commit -m "feat(calendar): SPI DeadlineSource (tareas y actividades) y consultas por rango y próximos"
```

---

### Task 6: Archivo `.ics`

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/IcsWriter.java`
- Modify: `EventController` (nuevo `GET /api/tenant/events/{id}.ics`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/IcsWriterTest.java` y un caso nuevo en `EventFlowTest`

**Interfaces:**
- Produces: `static String IcsWriter.write(EventStore.Row e, String uidDomain, String publicUrl)`.

- [ ] **Step 1: Prueba unitaria**

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IcsWriterTest {
    private static EventStore.Row row(String title, String description, String kind, String url, String address) {
        return new EventStore.Row(UUID.fromString("00000000-0000-0000-0000-000000000001"), null, title, description, Instant.parse("2026-11-03T15:00:00Z"),
                90, "America/Guayaquil", kind, url, address, null, UUID.randomUUID(), Instant.parse("2026-10-15T00:00:00Z"), Instant.parse("2026-10-16T00:00:00Z"), 2, null);
    }

    @Test
    void writesRfc5545WithUtcStartDurationAndEscapedText() {
        String ics = IcsWriter.write(row("Clase; en vivo", "Línea 1\nLínea 2, con coma", "ONLINE", "https://zoom.us/j/1", null), "demo.aulasvirtuales.cloud",
                "https://demo.aulasvirtuales.cloud/calendar?evento=00000000-0000-0000-0000-000000000001");
        assertThat(ics).startsWith("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Aulas Virtuales//Calendario//ES\r\n");
        assertThat(ics).contains("X-WR-TIMEZONE:America/Guayaquil\r\n").contains("BEGIN:VEVENT\r\n")
                .contains("UID:00000000-0000-0000-0000-000000000001@demo.aulasvirtuales.cloud\r\n")
                .contains("DTSTAMP:20261016T000000Z\r\n").contains("DTSTART:20261103T150000Z\r\n").contains("DURATION:PT90M\r\n").contains("SEQUENCE:2\r\n")
                .contains("SUMMARY:Clase\\; en vivo\r\n").contains("DESCRIPTION:Línea 1\\nLínea 2\\, con coma\r\n")
                .contains("URL:https://zoom.us/j/1\r\n").contains("LOCATION:https://zoom.us/j/1\r\n")
                .endsWith("END:VEVENT\r\nEND:VCALENDAR\r\n");
    }

    @Test
    void inPersonUsesAddressAsLocationAndNoUrlLine() {
        String ics = IcsWriter.write(row("Taller", "", "IN_PERSON", null, "Aula 204, campus norte"), "d", null);
        assertThat(ics).contains("LOCATION:Aula 204\\, campus norte\r\n").doesNotContain("URL:").doesNotContain("DESCRIPTION:");
    }

    @Test
    void foldsLinesLongerThan75Octets() {
        String ics = IcsWriter.write(row("T".repeat(200), "", "IN_PERSON", null, "Aula"), "d", null);
        assertThat(ics).contains("SUMMARY:" + "T".repeat(67) + "\r\n " + "T".repeat(74) + "\r\n ");
    }
}
```

- [ ] **Step 2: Ejecutar y ver que falla** — `cd backend && ./mvnw -q test -Dtest=IcsWriterTest` → no compila.

- [ ] **Step 3: Implementar**

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** RFC 5545 mínimo: un VEVENT con inicio en UTC, duración, SEQUENCE para que los calendarios actualicen el evento al reimportar, y plegado a 75 octetos. */
final class IcsWriter {
    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private IcsWriter() { }

    static String write(EventStore.Row e, String uidDomain, String publicUrl) {
        StringBuilder sb = new StringBuilder();
        line(sb, "BEGIN:VCALENDAR"); line(sb, "VERSION:2.0"); line(sb, "PRODID:-//Aulas Virtuales//Calendario//ES"); line(sb, "CALSCALE:GREGORIAN");
        line(sb, "METHOD:PUBLISH"); line(sb, "X-WR-TIMEZONE:" + e.timezone());
        line(sb, "BEGIN:VEVENT");
        line(sb, "UID:" + e.id() + "@" + uidDomain);
        line(sb, "DTSTAMP:" + UTC.format(e.updatedAt() != null ? e.updatedAt() : e.startsAt()));
        line(sb, "DTSTART:" + UTC.format(e.startsAt()));
        line(sb, "DURATION:PT" + e.durationMinutes() + "M");
        line(sb, "SEQUENCE:" + e.sequence());
        line(sb, "SUMMARY:" + escape(e.title()));
        if (e.description() != null && !e.description().isBlank()) line(sb, "DESCRIPTION:" + escape(e.description()));
        if ("ONLINE".equals(e.locationKind())) { line(sb, "URL:" + e.locationUrl()); line(sb, "LOCATION:" + escape(e.locationUrl())); }
        else line(sb, "LOCATION:" + escape(e.locationAddress()));
        if (publicUrl != null) line(sb, "X-ALT-DESC;FMTTYPE=text/plain:" + escape(publicUrl));
        line(sb, "END:VEVENT"); line(sb, "END:VCALENDAR");
        return sb.toString();
    }

    static String escape(String s) {
        return s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\r\n", "\n").replace("\n", "\\n");
    }

    /** Plegado (RFC 5545 §3.1): líneas de 75 octetos como máximo; la continuación empieza con un espacio (que cuenta en los 75). */
    static void line(StringBuilder sb, String content) {
        int start = 0; boolean first = true;
        while (true) {
            int budget = first ? 75 : 74; int end = start; int octets = 0;
            while (end < content.length()) {
                int cp = content.codePointAt(end); int n = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
                if (octets + n > budget) break;
                octets += n; end += Character.charCount(cp);
            }
            sb.append(first ? "" : " ").append(content, start, end).append("\r\n");
            if (end >= content.length()) return;
            start = end; first = false;
        }
    }
}
```

Controlador: `@GetMapping(value = "/api/tenant/events/{id}.ics", produces = "text/calendar")` → `events.require(id)` → `IcsWriter.write(row, tenants.require().primaryHostname(), "https://" + host + link)` donde `link` es el mismo que el del aviso; cabeceras `Content-Type: text/calendar; charset=utf-8`, `Content-Disposition: attachment; filename="evento-<id>.ics"`, `Cache-Control: no-store`. Si Spring trata `.ics` como negociación de contenido y responde 406, usar `@GetMapping(path = "/api/tenant/events/{id:[0-9a-fA-F-]{36}}.ics")` y `produces` explícito. En `EventFlowTest` añadir: la alumna recibe 200 con `Content-Type` que empieza por `text/calendar` y cuerpo con `DTSTART:20261103T150000Z`; el ajeno, 404.

- [ ] **Step 4: Ejecutar y ver que pasa** — `./mvnw -q test -Dtest=IcsWriterTest,EventFlowTest`.

- [ ] **Step 5: Commit** — `git add backend/src && git commit -m "feat(calendar): descarga .ics del evento"`.

---

### Task 7: Respaldo, zona horaria en `/api/auth/me` y verificación completa del backend

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/CalendarBackupContributor.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/web/AuthDtos.java` (`MeResponse` gana `String timezone` tras `locale`) y `AuthController` líneas 92 y 95 (`"UTC"` para plataforma; `u.timezone()` para usuarios, con `"UTC"` si es nulo); actualizar todas las llamadas a `new AuthDtos.MeResponse(` (pruebas incluidas)
- Modify: `docs/deploy.md` (nueva sección «26. Calendario de eventos (módulo `calendar`, V32)»)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/calendar/internal/CalendarBackupTest.java`; la prueba existente de `/api/auth/me` (buscar `AuthController` en `src/test` y añadir la aserción de `timezone`)

- [ ] **Step 1: Pruebas**

```java
@Test
void backupIncludesEventAndRestoreBringsItBack() {
    // Como la prueba de respaldo de tareas (AssignmentBackup*Test) o del foro: crear un evento por la API, generar el respaldo de la
    // institución, borrar el evento, restaurar y comprobar GET /api/tenant/events/{id} 200 con el mismo título y sequence.
}

@Test
void meExposesTimezoneAndDefaultsToUtc() {
    assertThat(TenantApi.<String>json(api.get(admin, "/api/auth/me"), "$.timezone")).isEqualTo("UTC");
    api.patch(admin, "/api/tenant/users/" + t.adminUserId(), "{\"timezone\":\"America/Guayaquil\"}");
    assertThat(TenantApi.<String>json(api.get(admin, "/api/auth/me"), "$.timezone")).isEqualTo("America/Guayaquil");
}
```

- [ ] **Step 2: Ver que fallan** — `./mvnw -q test -Dtest=CalendarBackupTest,<prueba de /me>`.

- [ ] **Step 3: Implementar**

```java
package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/** Los eventos entran en el respaldo de la institución tras los cursos (course_id es FK). */
@Component
class CalendarBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 80; }
    @Override public List<BackupTable> tables() { return List.of(BackupTable.of("event", "t.starts_at, t.id")); }
}
```

`AuthDtos.MeResponse(String id, String kind, String email, String displayName, String locale, String timezone, List<String> roles, List<String> capabilities, Entitlement entitlement)`.

`docs/deploy.md` §26: qué hace; migración aditiva (tabla `event`, capability `event:manage` al MANAGER, propósito `EVENT_COVER`); variables `CALENDAR_TICK`, `CALENDAR_INITIAL_DELAY`, `CALENDAR_REMINDER_LEAD` (tabla como en §25.3); respaldo previo `pre-v32-<fecha>.dump` y ensayo sobre copia (`SELECT relname, relforcerowsecurity FROM pg_class WHERE relname = 'event'`; recuento de `role_capability` con `event:manage` = número de instituciones); orden backend → Workers; humo: crear un evento en `testing`, `GET …/events/{id}.ics` 200, aviso en la campana; **todas las fechas pasan a mostrarse en la zona del usuario** (avisar a las instituciones; quien tenga `UTC` ve el aviso para fijarla).

- [ ] **Step 4: Verificación completa del backend**

Run: `cd backend && ./mvnw -q verify 2>&1 | tail -30`
Expected: todo verde salvo los 2 fallos preexistentes de `V18MigrationTest`.

- [ ] **Step 5: Commit** — `git add backend docs/deploy.md && git commit -m "feat(calendar): respaldo de eventos, zona horaria en /me y guía de despliegue §26"`.

---

### Task 8: Zona horaria del usuario en todo el frontend

**Files:**
- Modify: `frontend/src/lib/tenant/types.ts` (`MeResponse.timezone: string`)
- Create: `frontend/src/lib/i18n/timezone.ts` (`isValidZone`)
- Modify: `frontend/src/i18n/request.ts`, `frontend/src/app/layout.tsx`, `frontend/src/components/app/providers.tsx`
- Modify: `frontend/src/app/tenant/(app)/profile/profile-form.tsx` (usar `isValidZone` compartida)
- Test: `frontend/src/i18n/request.test.ts` (ampliar), `frontend/src/components/app/__tests__/providers-timezone.test.tsx` (nuevo), `frontend/src/lib/i18n/timezone.test.ts`

**Interfaces:**
- Produces: `useFormatter().dateTime(...)` y `getFormatter` formatean con la zona del usuario en servidor y cliente; `me.timezone` disponible en `MeResponse`; `isValidZone(z: string): boolean`.

- [ ] **Step 1: Pruebas RED**

`timezone.test.ts`: `isValidZone('America/Guayaquil')` true, `isValidZone('Marte/Olympus')` false, `isValidZone('')` false.

`request.test.ts`: junto a la prueba que espera `UTC`, añadir tres casos simulando `@/lib/auth/server` (`getMe`) como ya se simula `getTenant`: con `kind === 'tenant'` y `getMe` → `{ timezone: 'America/Guayaquil' }` ⇒ `config.timeZone === 'America/Guayaquil'`; `getMe` → `null` ⇒ `UTC`; `getMe` lanza ⇒ `UTC`; `getMe` → `{ timezone: 'Marte/Olympus' }` ⇒ `UTC`.

`providers-timezone.test.tsx`:

```tsx
import { render, screen } from '@testing-library/react';
import { useFormatter } from 'next-intl';
import es from '../../../../messages/es.json';
import { Providers } from '../providers';

function Clock() { const f = useFormatter(); return <time>{f.dateTime(new Date('2026-11-03T15:00:00Z'), { dateStyle: 'medium', timeStyle: 'short' })}</time>; }

it('formats dates in the time zone given to the providers', () => {
  render(<Providers locale="es" messages={es} timeZone="America/Guayaquil"><Clock /></Providers>);
  expect(screen.getByRole('time')).toHaveTextContent('3 nov 2026, 10:00');
});
it('falls back to UTC', () => {
  render(<Providers locale="es" messages={es}><Clock /></Providers>);
  expect(screen.getByRole('time')).toHaveTextContent('3 nov 2026, 15:00');
});
```

- [ ] **Step 2: Ver que fallan** — `cd frontend && npx vitest run src/i18n src/lib/i18n src/components/app/__tests__/providers-timezone.test.tsx`.

- [ ] **Step 3: Implementar**

```ts
// lib/i18n/timezone.ts
/** ¿Zona IANA que entiende Intl? Vale en servidor y en cliente. */
export function isValidZone(zone: string): boolean {
  if (!zone) return false;
  try { new Intl.DateTimeFormat('en', { timeZone: zone }); return true; } catch { return false; }
}
```

`request.ts`, tras resolver `locale`:

```ts
  // Zona del usuario (perfil) con sesión de institución; si no, UTC. La misma llega al cliente por <Providers timeZone>:
  // servidor y navegador formatean igual (sin desajuste de hidratación en las fechas).
  let timeZone = 'UTC';
  if (kind === 'tenant') {
    const me = await getMe().catch(() => null);
    if (me?.timezone && isValidZone(me.timezone)) timeZone = me.timezone;
  }
  return { locale, timeZone, messages: (await import(`../../messages/${locale}.json`)).default };
```

`layout.tsx`: `import { getLocale, getMessages, getTimeZone } from 'next-intl/server'` → `const timeZone = await getTimeZone();` → `<Providers locale={locale} messages={messages} timeZone={timeZone}>`. `providers.tsx`: prop `timeZone = 'UTC'` y `<NextIntlClientProvider … timeZone={timeZone}>`. `test/render.tsx` no cambia (sigue en `UTC`). `profile-form.tsx`: sustituir su `validZone` local por `isValidZone`.

- [ ] **Step 4: Verificar** — `npx vitest run src/i18n src/lib/i18n src/components/app 'src/app/tenant/(app)/profile' && npx tsc --noEmit`.

- [ ] **Step 5: Commit** — `git add frontend/src && git commit -m "feat(frontend): fechas en la zona horaria del usuario (next-intl desde /me)"`.

---

### Task 9: `lib/calendar`: tipos, API, hooks y helpers de zona y de calendarios externos

**Files:**
- Create: `frontend/src/lib/calendar/types.ts`, `keys.ts`, `api.ts`, `hooks.ts`, `zoned.ts`, `links.ts`
- Test: `frontend/src/lib/calendar/zoned.test.ts`, `links.test.ts`, `api.test.ts`

**Interfaces:**
- Produces:
  - `types.ts`: `LocationKind = 'ONLINE' | 'IN_PERSON'`; `EventView { id; courseId: string | null; courseName: string | null; title; description; startsAt; endsAt; durationMinutes; timezone; locationKind; locationUrl: string | null; locationAddress: string | null; coverUrl: string | null; createdBy: { id; name }; canEdit; sequence }`; `Deadline { kind: 'ASSIGNMENT' | 'ACTIVITY'; courseId; itemId; title; at; href }`; `CalendarPage { events: EventView[]; deadlines: Deadline[] }`; `EventInput { title; description; startsAt; durationMinutes; timezone; locationKind; locationUrl?: string; locationAddress?: string; coverAssetId?: string }`.
  - `keys.ts`: `calendarKey = (...rest: unknown[]) => ['calendar', ...rest] as const`.
  - `api.ts`: `calendarApi.range(from: string, to: string, courseId?: string)`, `upcoming(courseId, limit)`, `get(id)`, `createInCourse(courseId, input)`, `createInInstitution(input)`, `update(id, partial: Partial<EventInput>)`, `remove(id)`, `icsHref(id)` = `` `/bff/tenant/events/${encodeURIComponent(id)}.ics` ``.
  - `hooks.ts`: `useCalendarRange(from, to, courseId?)`, `useUpcoming(courseId, limit = 3, enabled = true)`, `useEvent(id | null)`, `useCreateEvent(courseId: string | null)`, `useUpdateEvent(id)`, `useDeleteEvent()`; las mutaciones invalidan `['calendar']`.
  - `zoned.ts`: `zonedLocalToIso(local, zone): string | null`, `isoToZonedLocal(iso, zone): string`, `zoneOffsetLabel(zone, at, locale): string`.
  - `links.ts`: `googleCalendarHref(e: EventView): string`.

- [ ] **Step 1: Pruebas RED**

```ts
// zoned.test.ts
import { isoToZonedLocal, zoneOffsetLabel, zonedLocalToIso } from './zoned';

describe('zonedLocalToIso', () => {
  it('converts a wall-clock time in a zone to the UTC instant', () => {
    expect(zonedLocalToIso('2026-11-03T10:00', 'America/Guayaquil')).toBe('2026-11-03T15:00:00.000Z');
  });
  it('handles zones around a DST change', () => {
    expect(zonedLocalToIso('2026-11-01T10:00', 'America/Mexico_City')).toBe('2026-11-01T16:00:00.000Z');
    expect(zonedLocalToIso('2026-10-25T02:30', 'Europe/Madrid')).toBe('2026-10-25T01:30:00.000Z');
    expect(zonedLocalToIso('2026-07-01T10:00', 'Europe/Madrid')).toBe('2026-07-01T08:00:00.000Z');
  });
  it('returns null for an invalid input', () => {
    expect(zonedLocalToIso('', 'UTC')).toBeNull();
    expect(zonedLocalToIso('2026-13-40T10:00', 'UTC')).toBeNull();
  });
  it('round-trips with isoToZonedLocal', () => {
    expect(isoToZonedLocal('2026-11-03T15:00:00Z', 'America/Guayaquil')).toBe('2026-11-03T10:00');
    expect(zonedLocalToIso(isoToZonedLocal('2026-07-01T08:00:00Z', 'Europe/Madrid'), 'Europe/Madrid')).toBe('2026-07-01T08:00:00.000Z');
  });
  it('labels the offset', () => { expect(zoneOffsetLabel('America/Guayaquil', new Date('2026-11-03T15:00:00Z'), 'es')).toMatch(/GMT-5|UTC-5|GMT−5/); });
});
```

```ts
// links.test.ts
import { googleCalendarHref } from './links';
const base = { id: 'e1', courseId: null, courseName: null, description: 'Traer dudas', durationMinutes: 60, timezone: 'UTC', locationKind: 'ONLINE' as const, locationAddress: null, coverUrl: null, createdBy: { id: 'u', name: 'Luis' }, canEdit: false, sequence: 0 };
it('builds a Google Calendar link with UTC dates and the join url', () => {
  const u = new URL(googleCalendarHref({ ...base, title: 'Clase & más', startsAt: '2026-11-03T15:00:00Z', endsAt: '2026-11-03T16:00:00Z', locationUrl: 'https://zoom.us/j/1' }));
  expect(u.origin + u.pathname).toBe('https://calendar.google.com/calendar/render');
  expect(u.searchParams.get('action')).toBe('TEMPLATE');
  expect(u.searchParams.get('text')).toBe('Clase & más');
  expect(u.searchParams.get('dates')).toBe('20261103T150000Z/20261103T160000Z');
  expect(u.searchParams.get('location')).toBe('https://zoom.us/j/1');
  expect(u.searchParams.get('details')).toBe('Traer dudas');
});
```

`api.test.ts` (mismo estilo que `lib/assignment/api.test.ts`): `range('2026-11-01T00:00:00Z', '2026-11-30T00:00:00Z', 'c1')` pide `/bff/tenant/calendar?from=…&to=…&courseId=c1` por GET; `upcoming('c1', 3)` pide `/bff/tenant/courses/c1/calendar/upcoming?limit=3`; `createInCourse('c1', input)` hace POST a `/bff/tenant/courses/c1/events` con el JSON; `remove('e1')` hace DELETE a `/bff/tenant/events/e1`; `icsHref('e 1')` = `/bff/tenant/events/e%201.ics`.

- [ ] **Step 2: Ver que fallan** — `npx vitest run src/lib/calendar`.

- [ ] **Step 3: Implementar**

```ts
// zoned.ts
/** Instante UTC de una hora de pared («2026-11-03T10:00») en una zona IANA, sin librerías: se parte de la hora como si fuera UTC, se mide el
 *  desfase real de la zona en ese instante y se corrige; dos pasadas cubren los cambios de horario (en la hora ambigua se elige el primer desfase). */
export function zonedLocalToIso(local: string, zone: string): string | null {
  const m = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})$/.exec(local);
  if (!m) return null;
  const [y, mo, d, h, mi] = m.slice(1).map(Number) as [number, number, number, number, number];
  const asUtc = Date.UTC(y, mo - 1, d, h, mi);
  if (Number.isNaN(asUtc) || new Date(asUtc).getUTCMonth() !== mo - 1 || new Date(asUtc).getUTCDate() !== d) return null;
  let guess = asUtc;
  for (let i = 0; i < 2; i++) guess = asUtc - offsetMs(zone, guess);
  return new Date(guess).toISOString();
}

/** Desfase (ms) de la zona respecto a UTC en el instante dado, leyendo las componentes de la hora local con Intl. */
function offsetMs(zone: string, at: number): number {
  const parts = new Intl.DateTimeFormat('en-US', { timeZone: zone, hourCycle: 'h23', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit' }).formatToParts(new Date(at));
  const get = (t: string) => Number(parts.find((p) => p.type === t)?.value);
  const wall = Date.UTC(get('year'), get('month') - 1, get('day'), get('hour') === 24 ? 0 : get('hour'), get('minute'), get('second'));
  return wall - Math.floor(at / 1000) * 1000;
}

export function isoToZonedLocal(iso: string, zone: string): string {
  const at = new Date(iso).getTime();
  const wall = new Date(at + offsetMs(zone, at));
  const p = (n: number) => String(n).padStart(2, '0');
  return `${wall.getUTCFullYear()}-${p(wall.getUTCMonth() + 1)}-${p(wall.getUTCDate())}T${p(wall.getUTCHours())}:${p(wall.getUTCMinutes())}`;
}

export function zoneOffsetLabel(zone: string, at: Date, locale: string): string {
  return new Intl.DateTimeFormat(locale, { timeZone: zone, timeZoneName: 'shortOffset' }).formatToParts(at).find((p) => p.type === 'timeZoneName')?.value ?? zone;
}
```

```ts
// links.ts
import type { EventView } from './types';
const stamp = (iso: string) => new Date(iso).toISOString().replace(/[-:]/g, '').replace(/\.\d{3}/, '');
export function googleCalendarHref(e: EventView): string {
  const q = new URLSearchParams({ action: 'TEMPLATE', text: e.title, dates: `${stamp(e.startsAt)}/${stamp(e.endsAt)}` });
  if (e.description) q.set('details', e.description);
  const location = e.locationKind === 'ONLINE' ? e.locationUrl : e.locationAddress;
  if (location) q.set('location', location);
  return `https://calendar.google.com/calendar/render?${q.toString()}`;
}
```

`api.ts`/`hooks.ts`: mismo estilo que `lib/assignment/api.ts` y `lib/community/hooks.ts` (`api.get<T>`, `api.post`, `api.patch`, `api.delete`; `useQuery`/`useMutation` con `onSuccess: () => qc.invalidateQueries({ queryKey: ['calendar'] })`).

- [ ] **Step 4: Ver que pasan** — `npx vitest run src/lib/calendar && npx tsc --noEmit`.

- [ ] **Step 5: Commit** — `git add frontend/src/lib/calendar && git commit -m "feat(calendar): cliente de la API, hooks y helpers de zona y de Google Calendar"`.

---

### Task 10: Pestaña Calendario en la ficha (lista, tarjetas, detalle `?evento=`)

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/calendar/calendar-tab.tsx`, `event-card.tsx`, `deadline-card.tsx`, `event-detail-dialog.tsx`, `use-open-event.ts`, `lazy.tsx`, `fixtures.ts`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/course-view.tsx` (pestaña `calendar` entre Aula y Participantes, visible con `showContent`)
- Modify: `frontend/src/lib/community/constants.ts` (`EVENT_PARAM = 'evento'` junto a `TOPIC_PARAM`)
- Modify: `frontend/messages/es.json`, `en.json` (bloque `calendar.*` y `courses.tabCalendar`)
- Test: `calendar-tab.test.tsx`, `event-card.test.tsx`, y `course-view.test.tsx` (pestaña presente, `?tab=calendar`, orden de pestañas)

**Interfaces:**
- Consumes: `useCalendarRange`, `useEvent`, `useDeleteEvent`, `icsHref`, `googleCalendarHref`, `zoneOffsetLabel`; `useMe()` (el hook de `/auth/me` que usa el `Composer`) para `timezone`.
- Produces: `CalendarTab({ courseId?: string; canEdit: boolean; timezone: string; showCourseName?: boolean })` (sin `courseId` = toda la institución, lo usa la Task 12), `EventCard({ event, now, timezone, showCourseName, onOpen })`, `DeadlineCard({ deadline })`, `useOpenEvent()` (copia de `useOpenTopic` con `EVENT_PARAM`), `LazyCalendarTab`, `LazyEventDialog` (la Task 11 la rellena).

- [ ] **Step 1: Pruebas RED (todas; abreviadas aquí solo en las que repiten preparación)**

```tsx
// fixtures.ts: event(over) y deadline(over) con valores por defecto (clase 2026-11-03T15:00Z ONLINE https://zoom.us/j/1, 60 min, timezone America/Guayaquil)
// calendar-tab.test.tsx — fetch simulado: /calendar?… → { events: [event(), event({ id:'e2', title:'Taller', startsAt:'2026-10-24T15:00:00Z', endsAt:'2026-10-24T17:00:00Z', locationKind:'IN_PERSON', locationUrl:null, locationAddress:'Aula 204' })],
//   deadlines: [deadline({ title:'Práctica 3', at:'2026-11-06T04:59:00Z', href:'/courses/c1/learn?item=i9' })] }
it('groups entries by day in the user zone and shows the zone label', async () => {
  vi.setSystemTime(new Date('2026-10-20T12:00:00Z'));
  render(<CalendarTab courseId="c1" canEdit={false} timezone="America/Guayaquil" />);
  expect(await screen.findByRole('heading', { level: 3, name: 'martes, 3 de noviembre' })).toBeInTheDocument();
  expect(screen.getByText(/Hora de America\/Guayaquil/)).toBeInTheDocument();
  expect(screen.getByText('10:00')).toBeInTheDocument();                                                 // 15:00Z
  expect(screen.getByRole('heading', { level: 3, name: 'jueves, 5 de noviembre' })).toBeInTheDocument();  // 04:59Z del 6 = 23:59 del 5
});
it('the Entregas chip keeps only deadlines', async () => { /* click en «Entregas» ⇒ queda «Práctica 3» y desaparece «Clase en vivo» */ });
it('Unirse is a link only from 15 minutes before the start until the end', async () => {
  vi.setSystemTime(new Date('2026-11-03T14:50:00Z'));
  render(<CalendarTab courseId="c1" canEdit={false} timezone="UTC" />);
  expect(await screen.findByRole('link', { name: 'Unirse' })).toHaveAttribute('href', 'https://zoom.us/j/1');
});
it('shows the hour instead of Unirse before the window', async () => { vi.setSystemTime(new Date('2026-10-20T12:00:00Z')); /* sin link «Unirse» */ });
it('never renders a join href that is not https', async () => { /* event({ locationUrl: 'javascript:x' }) en ventana ⇒ sin link «Unirse» */ });
it('Añadir offers the .ics download and Google Calendar', async () => {
  /* abrir el menú «Añadir» del evento e1 ⇒ menuitem link href '/bff/tenant/events/e1.ics' con atributo download, y menuitem link a calendar.google.com */
});
it('opens the event detail with ?evento= and closes with back', async () => { /* click en el título ⇒ dialog con name 'Clase en vivo', window.location.search === '?evento=e1'; botón cerrar ⇒ sin dialog */ });
it('shows the UTC hint with a link to the profile when the user has no zone', async () => { /* timezone 'UTC' ⇒ texto «Fija tu zona horaria…» y link href '/profile' */ });
it('offers Nuevo evento only to editors', async () => { /* canEdit true ⇒ botón; false ⇒ sin botón */ });
it('deletes an event after confirming', async () => { /* event({ canEdit: true }) ⇒ botón «Borrar» ⇒ diálogo de confirmación ⇒ DELETE /bff/tenant/events/e1 */ });
it('has no axe violations', async () => { /* expectNoA11yViolations(container) con la lista cargada */ });
// course-view.test.tsx (ampliar la suite existente)
it('shows the Calendario tab to course members, between Aula and Participantes, and opens it from ?tab=calendar', () => {
  q.search = 'tab=calendar';
  show(caps({ canUpdate: true, canViewEnrolments: true }), []);
  expect(screen.getAllByRole('tab').map((t) => t.textContent)).toEqual(['Comunidad', 'Aula', 'Calendario', 'Participantes', 'Acerca de']);
  expect(screen.getByRole('tab', { name: 'Calendario' })).toHaveAttribute('aria-selected', 'true');
});
```

En `course-view.test.tsx` simular `./calendar/lazy` como se simula `./community/lazy` (`LazyCalendarTab: ({ courseId }) => <p>calendario:{courseId}</p>`).

- [ ] **Step 2: Ver que fallan** — `npx vitest run 'src/app/tenant/(app)/courses/[id]'`.

- [ ] **Step 3: Implementar**

`use-open-event.ts`: copiar `use-open-topic.ts` sustituyendo `TOPIC_PARAM` por `EVENT_PARAM` (`'evento'`, exportado desde `lib/community/constants.ts` junto a `TOPIC_PARAM`).

`CalendarTab`:
- estado `filter: 'UPCOMING' | 'DEADLINES'` y `past: boolean`; rango: `from` = hoy a las 00:00 en la zona del usuario (`zonedLocalToIso(`${hoyLocal}T00:00`, timezone)`), menos 30 días si `past`; `to` = `from + 60 días`; `useCalendarRange(from, to, courseId)`.
- entradas: `[...events.map(e => ({ kind: 'EVENT', at: e.startsAt, e })), ...deadlines.map(d => ({ kind: 'DEADLINE', at: d.at, d }))]` filtradas por el chip y ordenadas por `at`; agrupadas por día con `new Intl.DateTimeFormat(locale, { timeZone: timezone, weekday: 'long', day: 'numeric', month: 'long' })` (clave `YYYY-MM-DD` en la zona por `isoToZonedLocal(at, timezone).slice(0, 10)`).
- cabecera: chips (`role="group"`, botones con `aria-pressed`, como los del muro), `zoneLabel` con `zoneOffsetLabel`, botón «Nuevo evento» si `canEdit` (abre `LazyEventDialog`), enlace-botón «Ver anteriores»; aviso `zoneHint` si `timezone === 'UTC'` con `Link` a `/profile`.
- estados: `Skeleton` ×3 mientras `isPending`, `Alert` con reintentar si `isError` sin datos, `EmptyState` si no hay entradas.
- `now` con un `useState(() => Date.now())` refrescado cada 60 s (`setInterval`) para la ventana de «Unirse».

`EventCard`: `article` con caja de hora (`useFormatter().dateTime(startsAt, { timeStyle: 'short' })` y «N min»), título como `button` que llama `onOpen(id)`, línea de lugar (`Video` o `MapPin` de lucide, `event.locationUrl` o `locationAddress`), autor (`createdBy.name`), `courseName` si `showCourseName`, portada (`<img>` con `coverUrl`, `alt=""`), y acciones: «Unirse» = `<Link variant="button" href={locationUrl} target="_blank" rel="noopener">` solo si `locationKind === 'ONLINE' && locationUrl?.startsWith('https://') && now >= startsAt − 15 min && now <= endsAt`; menú «Añadir» (`DropdownMenu`): `<a download href={icsHref(id)}>` y `<a href={googleCalendarHref(e)} target="_blank" rel="noopener">`; «Editar» (abre `LazyEventDialog` con `event`) y «Borrar» (diálogo de confirmación con `useDeleteEvent`) si `event.canEdit`.

`DeadlineCard`: caja con la hora y el chip «Entrega», título, texto «Tarea del aula» o «Actividad del foro» según `kind`, enlace «Ir a la tarea» / «Ir a la actividad» (`href`).

`EventDetailDialog`: `Dialog` con `title={event.title}`, fecha completa en la zona del usuario y, si difiere, «hora del evento: … (zona del evento)», descripción con el mismo renderizador de Markdown restringido del hilo del foro (buscar el componente que pinta `post.body`), lugar, «Unirse» y «Añadir» como en la tarjeta; `useEvent(openId)` con `Skeleton` y `Alert` de error («Este evento ya no existe o no tienes acceso»).

`CourseView`: `tabs = [space && 'community', showContent && 'content', showContent && 'calendar', showPeople && 'participants', 'overview']`, tipo `Tab` ampliado con `'calendar'`, `<TabsTrigger value="calendar">{t('tabCalendar')}</TabsTrigger>` y `<TabsContent value="calendar"><LazyCalendarTab courseId={course.id} canEdit={caps.canUpdate} timezone={me?.timezone ?? 'UTC'} /></TabsContent>` con `const me = useMe().data`.

Textos `calendar.*` (es/en): `title` «Calendario», `upcoming` «Próximos», `deadlines` «Entregas», `zoneLabel` «Hora de {zone} ({offset})», `join` «Unirse», `add` «Añadir», `addIcs` «Descargar .ics», `addGoogle` «Google Calendar», `newEvent` «Nuevo evento», `edit` «Editar», `delete` «Borrar», `deleteConfirm` «¿Borrar «{title}»? Quienes lo tenían agendado recibirán un aviso.», `deadlineChip` «Entrega», `deadlineAssignment` «Tarea del aula», `deadlineActivity` «Actividad del foro», `goToAssignment` «Ir a la tarea», `goToActivity` «Ir a la actividad», `pastLink` «Ver anteriores», `empty` «No hay eventos próximos», `emptyBody` «Cuando se agende una clase o una entrega aparecerá aquí.», `loadError` «No se pudo cargar el calendario.», `retry` «Reintentar», `zoneHint` «Fija tu zona horaria para ver las horas correctas.», `zoneHintLink` «Ir al perfil», `online` «En línea», `inPerson` «Presencial», `by` «por {name}», `institution` «Institución», `minutes` «{count} min», `eventTime` «Hora del evento: {time} ({zone})», `detailMissing` «Este evento ya no existe o no tienes acceso.»; `courses.tabCalendar` «Calendario» / «Calendar».

- [ ] **Step 4: Ver que pasan** — `npx vitest run 'src/app/tenant/(app)/courses/[id]' && npx tsc --noEmit`.

- [ ] **Step 5: Commit** — `git add frontend && git commit -m "feat(calendar): pestaña Calendario en la ficha con eventos, entregas, Unirse, Añadir y detalle"`.

---

### Task 11: Diálogo «Nuevo evento» / «Editar evento»

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/calendar/event-dialog.tsx`, `timezone-select.tsx`, `cover-picker.tsx`
- Create: `frontend/src/lib/calendar/cover.ts` (`uploadEventCover(file): Promise<{ assetId: string }>`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/calendar/internal/web/EventController.java` y nuevo `calendar/internal/EventUploadService.java` (`POST /api/tenant/events/cover` → `UploadTicket`; `POST /api/tenant/events/cover/{assetId}/complete`), copiando `AssignmentUploadService` con `AssetPurpose.EVENT_COVER` y permiso: `event:manage` **o** editar al menos un curso (`materials.canEdit` sobre el `courseId` opcional que llega en el cuerpo `{ courseId?, filename, contentType, sizeBytes }`)
- Modify: `calendar-tab.tsx`, `event-card.tsx`, `lazy.tsx` (abrir el diálogo), `messages` (`calendar.form.*`, `calendar.errors.*`)
- Test: `event-dialog.test.tsx`; en backend, un caso en `EventFlowTest` para el ticket de portada (403 para la alumna, 201 para el docente)

**Interfaces:**
- Consumes: `useCreateEvent`, `useUpdateEvent`, `zonedLocalToIso`, `isoToZonedLocal`, `isValidZone`, `Composer`, `Field`, `Input`, `Select`, `Dialog`, `DialogContent`.
- Produces: `EventDialog({ courseId: string | null; event?: EventView; defaultTimezone: string; onClose(): void; onSaved(e: EventView): void })`.

- [ ] **Step 1: Pruebas RED**

```tsx
it('creates an online event converting the wall-clock time in the chosen zone', async () => {
  render(<EventDialog courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
  await userEvent.type(screen.getByLabelText(/^Título/), 'Clase en vivo');
  await userEvent.type(screen.getByLabelText(/Fecha y hora/), '2026-11-03T10:00');
  await userEvent.selectOptions(screen.getByLabelText(/Duración/), '60');
  await userEvent.type(screen.getByLabelText(/Enlace de la reunión/), 'https://zoom.us/j/1');
  await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
  await waitFor(() => expect(posted[0]).toMatchObject({ title: 'Clase en vivo', startsAt: '2026-11-03T15:00:00.000Z', durationMinutes: 60, timezone: 'America/Guayaquil', locationKind: 'ONLINE', locationUrl: 'https://zoom.us/j/1' }));
  expect(postedUrls[0]).toBe('/bff/tenant/courses/c1/events');
  expect(onSaved).toHaveBeenCalled();
});
it('posts institution events to /events when courseId is null', …);
it('switching to in-person asks for an address and drops the url', …);
it('rejects a non-https url before sending', …);  // mensaje «Debe empezar por https://» y sin POST
it('requires a date and a title', …);
it('edits an existing event prefilled in its zone and sends only the changed fields', async () => {
  render(<EventDialog courseId="c1" event={event({ timezone: 'America/Guayaquil' })} defaultTimezone="UTC" onClose={() => {}} onSaved={onSaved} />);
  expect(screen.getByLabelText(/Fecha y hora/)).toHaveValue('2026-11-03T10:00');
  await userEvent.clear(screen.getByLabelText(/^Título/)); await userEvent.type(screen.getByLabelText(/^Título/), 'Otro');
  await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
  await waitFor(() => expect(patched[0]).toEqual({ title: 'Otro' }));
});
it('shows the translated server error and keeps the draft', …); // 422 EVENT_INVALID_WINDOW ⇒ «La fecha debe estar entre…»
it('uploads a cover and sends its assetId', …); // simular /events/cover (ticket) y PUT al uploadUrl, luego complete ⇒ coverAssetId en el POST
it('has no axe violations', …);
```

- [ ] **Step 2: Ver que fallan.**

- [ ] **Step 3: Implementar**

Formulario con `zod` (espejo del servidor): `title` 1–200 sin `\n`; `local` obligatorio con formato `YYYY-MM-DDTHH:mm`; `durationMinutes` ∈ {30, 45, 60, 90, 120, 180, 240, 480, 1440} (`Select`); `timezone` (`TimezoneSelect`: `Intl.supportedValuesOf?.('timeZone') ?? ZONAS_FIJAS` con la del usuario primero; `ZONAS_FIJAS` = lista de las zonas de América y Europa más `UTC`); `locationKind` (`Select` «En línea» / «Presencial»); `locationUrl` obligatorio y `^https://[^\s/]+` si `ONLINE`; `locationAddress` 1–300 si `IN_PERSON`; `description` (`Composer` sin `attach`, `minRows={3}`, `maxLength={5000}`). Al guardar: `startsAt = zonedLocalToIso(local, timezone)` (si `null`, error en el campo); crear ⇒ `useCreateEvent(courseId).mutateAsync(input)`; editar ⇒ `useUpdateEvent(event.id).mutateAsync(diff)` donde `diff` solo lleva los campos distintos de `event` (comparando `startsAt` por instante). `CoverPicker`: `input type="file" accept="image/jpeg,image/png,image/webp,image/avif"`, tope 5 MB, vista previa con `URL.createObjectURL`, `uploadEventCover` (ticket → `PUT uploadUrl` con las cabeceras del ticket → `complete`), `assetId` al formulario; «Quitar». Errores de la API: `calendar.errors.EVENT_INVALID_WINDOW` («La fecha debe estar entre hace un año y dentro de dos»), `EVENT_LOCATION_INVALID` («El enlace debe empezar por https:// y tener un dominio»), `EVENT_LOCATION_REQUIRED` («Indica el enlace o la dirección»), `EVENT_TIMEZONE_INVALID` («Zona horaria no válida»); el resto por `communityErrorMessage`-like genérico. Bloqueo doble envío como `NewTopic` (`locked` + `busy`). `onSaved(view)` cierra el diálogo y el `CalendarTab` abre el detalle del evento recién creado (`useOpenEvent().open(id)`), como hace el muro con un tema nuevo.

- [ ] **Step 4: Ver que pasan** — `npx vitest run 'src/app/tenant/(app)/courses/[id]/calendar' && cd ../backend && ./mvnw -q test -Dtest=EventFlowTest`.

- [ ] **Step 5: Commit** — `git add frontend backend && git commit -m "feat(calendar): diálogo de crear y editar evento con zona horaria, lugar y portada"`.

---

### Task 12: Página `/calendar`, entrada del menú y widget «Próximos eventos» en `CourseRail`

**Files:**
- Create: `frontend/src/app/tenant/(app)/calendar/page.tsx`, `calendar-view.tsx`, `lazy.tsx`
- Modify: `frontend/src/components/app/tenant-shell.tsx` (ítem `Calendario` tras `Cursos`, icono `CalendarDays`, para todos los usuarios), `messages` (`nav.calendar`)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/course-rail.tsx` (widget con `useUpcoming(course.id, 3, member)`)
- Test: `calendar/page.test.tsx`, `calendar-view.test.tsx`, `course-rail.test.tsx` (ampliar), `components/app/__tests__/tenant-shell.test.tsx` (ítem presente)

**Interfaces:**
- Consumes: `CalendarTab` sin `courseId` y con `showCourseName`; `hasCapability(me, 'event:manage')` en el servidor.

- [ ] **Step 1: Pruebas RED**

```tsx
// calendar-view.test.tsx
it('lists events of all my courses and of the institution with the course name on each card', async () => { /* /calendar?from…&to… (sin courseId) ⇒ tarjetas con «Eventos 1» e «Institución» */ });
it('offers Nuevo evento only with canManage', …);
// page.test.tsx (@vitest-environment node, como community/page.test.tsx): requireSession('/calendar') y props { canManage, timezone } desde me
// course-rail.test.tsx
it('shows the next three events and deadlines of the course and a link to the Calendario tab', async () => {
  mockApi(); // añadir: url.includes('/calendar/upcoming') → { events: [event(), event({ id: 'e2', title: 'Taller', startsAt: '2026-11-07T15:00:00Z', endsAt: '2026-11-07T16:00:00Z' })], deadlines: [deadline({ title: 'Práctica 3', at: '2026-11-06T04:59:00Z' })] }
  render(<CourseRail course={course} categoryName={null} myRoles={['student']} canUpdate={false} />);
  expect(await screen.findByRole('heading', { level: 2, name: 'Próximos eventos' })).toBeInTheDocument();
  expect(screen.getAllByRole('listitem').map((li) => li.textContent)).toEqual([expect.stringContaining('Clase en vivo'), expect.stringContaining('Práctica 3'), expect.stringContaining('Taller')]);
  expect(screen.getByRole('link', { name: 'Ver calendario' })).toHaveAttribute('href', '/courses/c1?tab=calendar');
});
it('hides the widget for an outsider (no request)', …); // ya existe la prueba de «sin peticiones» para el ajeno: ampliar la aserción
it('hides the widget when there is nothing upcoming', …);
// tenant-shell.test.tsx
it('shows Calendario in the workspace menu linking to /calendar', …);
```

- [ ] **Step 2: Ver que fallan.**

- [ ] **Step 3: Implementar**

`page.tsx` (servidor): `const { me } = await requireSession('/calendar');` → `<PageHeader title={t('title')} description={t('description')} />` + `<LazyCalendarView canManage={hasCapability(me, 'event:manage')} timezone={me.timezone} />`. `CalendarView`: `<CalendarTab canEdit={canManage} timezone={timezone} showCourseName />` (sin `courseId`; «Nuevo evento» abre `EventDialog courseId={null}`). Menú: en `tenant-shell.tsx`, `workspace.push({ href: '/calendar', label: t('calendar'), icon: CalendarDays })` justo después de `Cursos`; `nav.calendar` «Calendario»/«Calendar». Widget en `CourseRail`: tras el rol y antes del progreso, `const upcoming = useUpcoming(course.id, 3, member)`; si hay entradas, `<section aria-labelledby="rail-upcoming"><h2 id="rail-upcoming">…</h2><ul>` con hasta 3 `li` (eventos y entregas mezclados por fecha): caja con mes abreviado y día (`useFormatter().dateTime(at, { month: 'short' })` y `{ day: 'numeric' }`), título, hora (`timeStyle: 'short'`) o «entrega»; `<Link href={`/courses/${id}?tab=calendar`}>Ver calendario</Link>`. Textos: `calendar.rail.title` «Próximos eventos», `calendar.rail.viewAll` «Ver calendario», `calendar.rail.deadline` «entrega»; `calendar.pageDescription` «Clases en vivo, talleres y entregas de tus cursos y de la institución.».

- [ ] **Step 4: Ver que pasan** — `npx vitest run src/app/tenant src/components/app && npx tsc --noEmit`.

- [ ] **Step 5: Commit** — `git add frontend && git commit -m "feat(calendar): página /calendar, entrada del menú y widget de próximos eventos en la ficha"`.

---

### Task 13: Verificación completa, presupuesto, memoria y ADR

**Files:**
- Modify (solo si hace falta): `frontend/scripts/check-bundle.mjs`
- Create: `memory/decisions/0072-calendario-de-eventos-fase-1.md`
- Modify: `memory/decisions/README.md`, `memory/00-index.md`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/tasks/backlog.md`

- [ ] **Step 1: Frontend completo**

Run: `cd frontend && export PATH="$HOME/.nvm/versions/node/v24.14.0/bin:$PATH" && npx vitest run && npx eslint . && npx tsc --noEmit && pnpm build`
Expected: todo verde y `✔ Presupuesto OK`. Si `/tenant/courses/[id]` supera 310 KB: comprobar que `LazyCalendarTab` y `LazyEventDialog` van en `next/dynamic`, que `lib/calendar` solo lo importan ellos y `CourseRail` (el widget usa `useUpcoming`: si pesa, mover el `fetch` del widget a un hook ligero sin el resto de `lib/calendar`); si aun así no cabe, subir la excepción a 315 KB con el motivo en el comentario y en el ADR.

- [ ] **Step 2: Backend completo** — `cd backend && ./mvnw -q verify` (solo los 2 fallos de `V18MigrationTest`).

- [ ] **Step 3: Revisión visual contra un backend simulado** (recomendada): como en ADR-0070, un `server.mjs` que responda `/api/public/tenant`, `/theme`, `/site/maintenance`, `/auth/login`, `/auth/me` (con `timezone`), `/api/tenant/calendar`, `/courses/c1/calendar/upcoming`, `/events/{id}` y lo que la ficha ya pedía; `next dev` con `API_BASE_URL` apuntando a él; comprobar pestaña, widget, diálogo y `/calendar` a 800 y 1440 px, con `timezone` `America/Guayaquil` y `UTC` (aviso).

- [ ] **Step 4: ADR-0072 y memoria**

ADR con properties Obsidian (`tipo: adr`, `estado: aceptada`, `fecha`, `tags: [decision, calendario, eventos, frontend, backend, zona-horaria]`): contexto (Skool; análisis del 2026-10-15), decisiones de la spec mantenidas y **desviaciones** al implementar (tabla), consecuencias (V32, `event:manage`, zona horaria global, presupuesto de bundle, dependencia `assignment`/`forum` → `calendar`). `decisions/README.md`: una línea. `00-index.md`: sustituir «pendiente de revisión y plan» por «implementado (ADR [[0072-…]]), pendiente de despliegue `docs/deploy.md` §26». `estado-actual.md`: viñeta nueva con cifras (Vitest, `verify`, bundle). `aprendizajes.md`: sección «2026-10-xx — Calendario de eventos» (conversión de zona con `Intl` sin librerías, `JdbcClient` con listas en `IN`, plegado `.ics`, `getTimeZone` de next-intl). `backlog.md`: marcar lo hecho y añadir fase 2 (recurrencia) y fase 3 (vista de mes, RSVP, feed de suscripción, audiencia por cohorte, portada con recorte).

- [ ] **Step 5: Commit** — `git add memory && git commit -m "docs(memoria): ADR-0072 calendario de eventos, fase 1"`.

No hacer push ni desplegar sin que el usuario lo pida.
