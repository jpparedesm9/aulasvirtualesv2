# Progreso del estudiante (subproyecto P) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Registrar automáticamente qué ha visto cada estudiante de un curso (vídeo al 90 %, archivo/enlace al abrir, foro al publicar), exponerlo por API y mostrar el % por estudiante en Participantes.

**Architecture:** Tabla `item_progress` con RLS por tenant en el módulo `material`; un `ProgressService` decide el completado en servidor a partir de latidos del navegador (delta acotada al tiempo real, tope por duración, umbral 90 %). El frontend mide la reproducción con un `ProgressTracker` puro enchufado a `<video>` nativo, y a YouTube/Bunny por `postMessage` (sin scripts externos).

**Tech Stack:** Spring Boot 3.4 / Java 21 / JdbcClient / Flyway / Postgres RLS; Next.js 15 / React 19 / TanStack Query / Vitest.

**Spec:** `docs/superpowers/specs/2026-10-13-progreso-del-estudiante-design.md`

## Global Constraints

- Migración **V23** (la última es `V22__forum_embedding.sql`); aditiva, con `ENABLE` + `FORCE ROW LEVEL SECURITY` y política `tenant_isolation` usando `app_current_tenant()`.
- Umbral de completado: **90 %** de la duración reproducida; latido máximo **30 s** por llamada y `tiempo real + 2 s`.
- Solo registra quien tiene matrícula vigente (`Enrollments.isEnrolled`) y **no** puede editar el curso (`MaterialAccess.canEdit`).
- Un ítem despublicado/oculto/borrado no cuenta en el %; la fila se conserva.
- El progreso nunca bloquea la reproducción: fallos de red se descartan en silencio.
- Sin dependencias nuevas, sin scripts externos (la CSP `frame-src` ya permite YouTube y Bunny).
- Texto de interfaz en español e inglés (`frontend/messages/{es,en}.json`).
- Cada commit termina con `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.

## Review Focus

- Estudiante envía `deltaSeconds: 30` repetido en < 1 s: no debe acumular más de ~2 s extra por llamada (Task 2 y 4).
- Ítem sin duración (YouTube) y latido sin `duration`: no completa nunca, pero guarda posición (Task 4).
- Docente que prueba («ver como estudiante») o persona sin matrícula: 403 en latido/complete y `tracked=false` en `GET progress` (Task 4).
- Ítem de otro curso o con sección no publicada: 404 sin revelar existencia (Task 4).
- Participantes pide `userIds` de personas no matriculadas: se omiten, no se filtra su progreso (Task 4).

---

## File Structure

| Archivo | Responsabilidad |
|---|---|
| `backend/src/main/resources/db/migration/V23__item_progress.sql` | tabla + RLS |
| `MAIN/material/internal/ProgressPolicy.java` | reglas puras (delta, umbral, posición) |
| `MAIN/material/internal/ItemProgressStore.java` | SQL de `item_progress` |
| `MAIN/material/internal/ProgressViews.java` | DTOs de salida |
| `MAIN/material/internal/ProgressService.java` | casos de uso + autorización + evento de foro |
| `MAIN/material/internal/web/ProgressController.java` | rutas HTTP |
| `MAIN/forum/ActivityPostPublished.java` + `forum/internal/ForumTopicService.java` | añade `itemId` al evento |
| `frontend/src/lib/progress/{types,api,tracker,hooks,iframe-protocols}.ts` | cliente, medición y adaptadores |
| `frontend/src/components/ui/{native-video,video-frame}.tsx` | enganches de eventos |
| `frontend/src/app/tenant/(app)/courses/[id]/content/{video-player,item-viewer}.tsx` | cableado |
| `frontend/src/app/tenant/(app)/courses/[id]/participants-panel.tsx` | columna de progreso |

`MAIN` = `backend/src/main/java/cloud/aulasvirtuales/lms/`; `TEST` = `backend/src/test/java/cloud/aulasvirtuales/lms/`.

---

### Task 1: Migración y esquema `item_progress`

**Files:**
- Create: `backend/src/main/resources/db/migration/V23__item_progress.sql`
- Test: `TEST/material/internal/ItemProgressSchemaTest.java`

**Interfaces:**
- Produces: tabla `item_progress(tenant_id, user_id, item_id, course_id, watched_seconds, last_position, duration_seconds, completed_at, completed_by, last_beat_at, updated_at)`.

- [ ] **Step 1: Write the failing test**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class ItemProgressSchemaTest extends MaterialFlowSupport {

    @Test
    void rowsAreIsolatedByTenantAndCascadeWithTheItem() {
        String s = section("S1");
        String item = link(s, "Enlace", "https://example.com");
        UUID itemId = UUID.fromString(item);
        UUID user = UUID.fromString(studentId);
        tenantSql(j -> j.update("""
                INSERT INTO item_progress (tenant_id, user_id, item_id, course_id)
                VALUES (?, ?, ?, ?)""", t.tenantId(), user, itemId, UUID.fromString(courseId)));
        tenantSql(j -> assertThat(j.queryForObject("SELECT count(*) FROM item_progress", Integer.class)).isEqualTo(1));

        // otra institución no ve la fila (RLS)
        var other = fixtures.provision("other");
        tenantSql(other.tenantId(), j -> assertThat(j.queryForObject("SELECT count(*) FROM item_progress", Integer.class)).isZero());

        // borrar el ítem borra su progreso
        assertThat(api.delete(teacher, "/api/tenant/items/" + item)).hasStatus(204);
        tenantSql(j -> assertThat(j.queryForObject("SELECT count(*) FROM item_progress", Integer.class)).isZero());
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd backend && ./mvnw -q test -Dtest=ItemProgressSchemaTest`
Expected: FAIL (`relation "item_progress" does not exist`).

- [ ] **Step 3: Write the migration**

```sql
-- Progreso del estudiante por ítem de material (spec 2026-10-13-progreso-del-estudiante).
CREATE TABLE item_progress (
  tenant_id        uuid        NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  user_id          uuid        NOT NULL,
  item_id          uuid        NOT NULL REFERENCES course_item(id) ON DELETE CASCADE,
  course_id        uuid        NOT NULL,
  watched_seconds  integer     NOT NULL DEFAULT 0 CHECK (watched_seconds >= 0),
  last_position    integer     NOT NULL DEFAULT 0 CHECK (last_position >= 0),
  duration_seconds integer     CHECK (duration_seconds IS NULL OR duration_seconds BETWEEN 1 AND 86400),
  completed_at     timestamptz,
  completed_by     text        CHECK (completed_by IS NULL OR completed_by IN ('AUTO', 'MANUAL')),
  last_beat_at     timestamptz,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, user_id, item_id)
);
CREATE INDEX item_progress_course_user_idx ON item_progress (tenant_id, course_id, user_id);

ALTER TABLE item_progress ENABLE ROW LEVEL SECURITY;
ALTER TABLE item_progress FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON item_progress
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
```

- [ ] **Step 4: Run test to verify it passes**

Run: `cd backend && ./mvnw -q test -Dtest=ItemProgressSchemaTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/resources/db/migration/V23__item_progress.sql backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/ItemProgressSchemaTest.java
git commit -m "feat(material): tabla item_progress con RLS (V23)"
```

---

### Task 2: Reglas puras `ProgressPolicy`

**Files:**
- Create: `MAIN/material/internal/ProgressPolicy.java`
- Test: `TEST/material/internal/ProgressPolicyTest.java`

**Interfaces:**
- Produces:
  - `static int ProgressPolicy.effectiveDelta(int requested, java.time.Instant lastBeat, java.time.Instant now)`
  - `static int ProgressPolicy.clampPosition(int position, Integer duration)`
  - `static boolean ProgressPolicy.reachesThreshold(int watchedSeconds, int durationSeconds)`
  - `static int ProgressPolicy.percent(int done, int total)`
  - constantes `MAX_BEAT_SECONDS = 30`, `SLACK_SECONDS = 2`, `THRESHOLD = 0.9`, `MAX_DURATION_SECONDS = 86_400`.

- [ ] **Step 1: Write the failing test**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ProgressPolicyTest {

    private static final Instant NOW = Instant.parse("2026-10-13T10:00:00Z");

    @Test
    void firstBeatIsCappedAtThirtySeconds() {
        assertThat(ProgressPolicy.effectiveDelta(120, null, NOW)).isEqualTo(30);
        assertThat(ProgressPolicy.effectiveDelta(15, null, NOW)).isEqualTo(15);
    }

    @Test
    void deltaCannotExceedRealElapsedTimePlusSlack() {
        assertThat(ProgressPolicy.effectiveDelta(30, NOW.minusSeconds(1), NOW)).isEqualTo(3);
        assertThat(ProgressPolicy.effectiveDelta(30, NOW.minusSeconds(20), NOW)).isEqualTo(22);
        assertThat(ProgressPolicy.effectiveDelta(30, NOW.minusSeconds(3600), NOW)).isEqualTo(30);
    }

    @Test
    void negativeOrFutureValuesNeverSubtract() {
        assertThat(ProgressPolicy.effectiveDelta(-5, null, NOW)).isZero();
        assertThat(ProgressPolicy.effectiveDelta(10, NOW.plusSeconds(60), NOW)).isEqualTo(2);
    }

    @Test
    void thresholdIsNinetyPercentRoundedUp() {
        assertThat(ProgressPolicy.reachesThreshold(89, 100)).isFalse();
        assertThat(ProgressPolicy.reachesThreshold(90, 100)).isTrue();
        assertThat(ProgressPolicy.reachesThreshold(9, 10)).isTrue();
        assertThat(ProgressPolicy.reachesThreshold(8, 10)).isFalse();
        assertThat(ProgressPolicy.reachesThreshold(5, 0)).isFalse();
    }

    @Test
    void positionIsClampedToDuration() {
        assertThat(ProgressPolicy.clampPosition(500, 100)).isEqualTo(100);
        assertThat(ProgressPolicy.clampPosition(-3, 100)).isZero();
        assertThat(ProgressPolicy.clampPosition(500, null)).isEqualTo(500);
    }

    @Test
    void percentHandlesEmptyCourses() {
        assertThat(ProgressPolicy.percent(0, 0)).isZero();
        assertThat(ProgressPolicy.percent(1, 3)).isEqualTo(33);
        assertThat(ProgressPolicy.percent(3, 3)).isEqualTo(100);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd backend && ./mvnw -q test -Dtest=ProgressPolicyTest`
Expected: FAIL (compilation: `ProgressPolicy` not found).

- [ ] **Step 3: Write minimal implementation**

```java
package cloud.aulasvirtuales.lms.material.internal;

import java.time.Duration;
import java.time.Instant;

/** Reglas puras del progreso (spec 2026-10-13-progreso-del-estudiante, «Reglas del servidor»). */
final class ProgressPolicy {

    static final int MAX_BEAT_SECONDS = 30;
    static final int SLACK_SECONDS = 2;
    static final double THRESHOLD = 0.9;
    static final int MAX_DURATION_SECONDS = 86_400;

    private ProgressPolicy() { }

    /** Segundos que un latido puede sumar: nunca negativos, nunca más de 30 ni más que el tiempo real transcurrido + 2 s. */
    static int effectiveDelta(int requested, Instant lastBeat, Instant now) {
        int cap = MAX_BEAT_SECONDS;
        if (lastBeat != null) {
            long elapsed = Math.max(0, Duration.between(lastBeat, now).getSeconds());
            cap = (int) Math.min(MAX_BEAT_SECONDS, elapsed + SLACK_SECONDS);
        }
        return Math.max(0, Math.min(requested, cap));
    }

    static int clampPosition(int position, Integer duration) {
        int p = Math.max(0, position);
        return duration == null ? p : Math.min(p, duration);
    }

    static boolean reachesThreshold(int watchedSeconds, int durationSeconds) {
        return durationSeconds > 0 && watchedSeconds >= (int) Math.ceil(durationSeconds * THRESHOLD);
    }

    static int percent(int done, int total) {
        return total <= 0 ? 0 : (int) Math.round(100.0 * done / total);
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `cd backend && ./mvnw -q test -Dtest=ProgressPolicyTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/ProgressPolicy.java backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/ProgressPolicyTest.java
git commit -m "feat(material): reglas puras del progreso (delta, umbral, posición)"
```

---

### Task 3: Almacén, vistas y servicio de progreso

**Files:**
- Create: `MAIN/material/internal/ItemProgressStore.java`, `MAIN/material/internal/ProgressViews.java`, `MAIN/material/internal/ProgressService.java`
- Modify: `MAIN/forum/ActivityPostPublished.java`, `MAIN/forum/internal/ForumTopicService.java:213`, `TEST/gamification/internal/BadgeAwardingTest.java:51`
- Test: `TEST/material/internal/ProgressStoreTest.java`

**Interfaces:**
- Consumes: `ProgressPolicy` (Task 2); `CourseItemRepository.findByCourseIdOrderByPositionAsc`, `CourseSectionRepository.findByCourseIdOrderByPositionAsc`, `Videos.find(UUID) → Optional<VideoView>` (con `durationSeconds()`), `Enrollments.isEnrolled/enrolledUserIds`, `MaterialAccess.requireView/canEdit`, `Permissions.has(userId, Capabilities.ENROL_VIEW, nodeId)`.
- Produces:
  - `ProgressService.beat(UUID courseId, UUID itemId, int deltaSeconds, int position, Integer duration) → ProgressViews.ItemState`
  - `ProgressService.complete(UUID courseId, UUID itemId) → ItemState`, `uncomplete(...) → ItemState`
  - `ProgressService.mine(UUID courseId) → ProgressViews.CourseProgress`
  - `ProgressService.participants(UUID courseId, Collection<UUID> userIds) → List<ProgressViews.ParticipantProgress>`
  - `ActivityPostPublished(UUID userId, UUID courseId, UUID spaceId, UUID itemId, UUID postId, boolean onTime)` (campo nuevo `itemId` tras `spaceId`).

- [ ] **Step 1: Write the failing test**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class ProgressStoreTest extends MaterialFlowSupport {

    @Autowired ItemProgressStore store;

    @Test
    void ensureIsIdempotentAndSavePersistsAccumulatedState() {
        String s = section("S1");
        UUID item = UUID.fromString(link(s, "Lectura", "https://example.com"));
        UUID user = UUID.fromString(studentId);
        UUID course = UUID.fromString(courseId);
        Instant beat = Instant.parse("2026-10-13T10:00:00Z");
        TenantContext.runAs(t.tenantId(), () -> {
            store.ensure(user, item, course);
            store.ensure(user, item, course);                       // no duplica
            assertThat(store.lock(user, item).orElseThrow().watchedSeconds()).isZero();
            store.save(user, item, 20, 25, 100, null, null, beat);
            var row = store.find(user, item).orElseThrow();
            assertThat(row.watchedSeconds()).isEqualTo(20);
            assertThat(row.lastPosition()).isEqualTo(25);
            assertThat(row.durationSeconds()).isEqualTo(100);
            assertThat(row.completedAt()).isNull();
            assertThat(row.lastBeatAt()).isEqualTo(beat);
            store.markCompleted(user, item, beat, "MANUAL");
            assertThat(store.find(user, item).orElseThrow().completedBy()).isEqualTo("MANUAL");
            store.clearCompleted(user, item);
            assertThat(store.find(user, item).orElseThrow().completedAt()).isNull();
        });
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd backend && ./mvnw -q test -Dtest=ProgressStoreTest`
Expected: FAIL (compilation: `ItemProgressStore` not found).

- [ ] **Step 3: Implement store, views, service and the event field**

`ItemProgressStore.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** SQL de {@code item_progress}. La RLS aísla por institución; {@code tenant_id} sale de {@link TenantContext}. */
@Repository
class ItemProgressStore {

    record Row(int watchedSeconds, int lastPosition, Integer durationSeconds, Instant completedAt, String completedBy, Instant lastBeatAt) { }

    private final JdbcClient jdbc;

    ItemProgressStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    @Transactional
    void ensure(UUID userId, UUID itemId, UUID courseId) {
        jdbc.sql("""
                INSERT INTO item_progress (tenant_id, user_id, item_id, course_id) VALUES (:tenant, :user, :item, :course)
                ON CONFLICT (tenant_id, user_id, item_id) DO NOTHING""")
                .param("tenant", TenantContext.require()).param("user", userId).param("item", itemId).param("course", courseId).update();
    }

    /** Lee la fila bloqueándola hasta el fin de la transacción: dos latidos simultáneos no pisan el acumulado. */
    @Transactional
    Optional<Row> lock(UUID userId, UUID itemId) {
        return jdbc.sql("SELECT * FROM item_progress WHERE user_id = :user AND item_id = :item FOR UPDATE")
                .param("user", userId).param("item", itemId).query(ItemProgressStore::map).optional();
    }

    @Transactional(readOnly = true)
    Optional<Row> find(UUID userId, UUID itemId) {
        return jdbc.sql("SELECT * FROM item_progress WHERE user_id = :user AND item_id = :item")
                .param("user", userId).param("item", itemId).query(ItemProgressStore::map).optional();
    }

    @Transactional
    void save(UUID userId, UUID itemId, int watched, int position, Integer duration, Instant completedAt, String completedBy, Instant beatAt) {
        jdbc.sql("""
                UPDATE item_progress SET watched_seconds = :watched, last_position = :position,
                       duration_seconds = COALESCE(duration_seconds, :duration),
                       completed_at = COALESCE(completed_at, :completedAt), completed_by = COALESCE(completed_by, :completedBy),
                       last_beat_at = :beat, updated_at = now()
                 WHERE user_id = :user AND item_id = :item""")
                .param("watched", watched).param("position", position).param("duration", duration)
                .param("completedAt", completedAt == null ? null : Timestamp.from(completedAt)).param("completedBy", completedBy)
                .param("beat", beatAt == null ? null : Timestamp.from(beatAt)).param("user", userId).param("item", itemId).update();
    }

    @Transactional
    void markCompleted(UUID userId, UUID itemId, Instant at, String by) {
        jdbc.sql("""
                UPDATE item_progress SET completed_at = COALESCE(completed_at, :at), completed_by = COALESCE(completed_by, :by), updated_at = now()
                 WHERE user_id = :user AND item_id = :item""")
                .param("at", Timestamp.from(at)).param("by", by).param("user", userId).param("item", itemId).update();
    }

    @Transactional
    void clearCompleted(UUID userId, UUID itemId) {
        jdbc.sql("UPDATE item_progress SET completed_at = NULL, completed_by = NULL, updated_at = now() WHERE user_id = :user AND item_id = :item")
                .param("user", userId).param("item", itemId).update();
    }

    /** Ítems completados por usuario en el curso: {@code userId → ids de ítem}. */
    @Transactional(readOnly = true)
    Map<UUID, Set<UUID>> completedByUser(UUID courseId, Collection<UUID> userIds) {
        Map<UUID, Set<UUID>> out = new HashMap<>();
        if (userIds.isEmpty()) return out;
        jdbc.sql("SELECT user_id, item_id FROM item_progress WHERE course_id = :course AND completed_at IS NOT NULL AND user_id IN (:users)")
                .param("course", courseId).param("users", userIds)
                .query(rs -> { out.computeIfAbsent(rs.getObject("user_id", UUID.class), k -> new HashSet<>()).add(rs.getObject("item_id", UUID.class)); });
        return out;
    }

    /** Filas de un usuario en el curso: {@code itemId → fila}. */
    @Transactional(readOnly = true)
    Map<UUID, Row> byItem(UUID courseId, UUID userId) {
        Map<UUID, Row> out = new HashMap<>();
        jdbc.sql("SELECT * FROM item_progress WHERE course_id = :course AND user_id = :user")
                .param("course", courseId).param("user", userId)
                .query((rs, n) -> { out.put(rs.getObject("item_id", UUID.class), map(rs, n)); return null; }).list();
        return out;
    }

    private static Row map(ResultSet rs, int n) throws SQLException {
        Timestamp done = rs.getTimestamp("completed_at");
        Timestamp beat = rs.getTimestamp("last_beat_at");
        int duration = rs.getInt("duration_seconds");
        Integer durationOrNull = rs.wasNull() ? null : duration;
        return new Row(rs.getInt("watched_seconds"), rs.getInt("last_position"), durationOrNull,
                done == null ? null : done.toInstant(), rs.getString("completed_by"), beat == null ? null : beat.toInstant());
    }
}
```

`ProgressViews.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import java.util.List;
import java.util.UUID;

/** Vistas de salida del progreso (JSON). */
public final class ProgressViews {

    private ProgressViews() { }

    public record ItemState(UUID itemId, boolean completed, int position) { }
    public record Counts(int done, int total, int percent) { }
    public record SectionProgress(UUID sectionId, Counts counts) { }
    /** {@code tracked=false}: quien edita o no está matriculado no acumula progreso (respuesta 200 vacía). */
    public record CourseProgress(boolean tracked, Counts course, List<SectionProgress> sections, List<ItemState> items) { }
    public record ParticipantProgress(UUID userId, int done, int total, int percent) { }
}
```

`ProgressService.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.forum.ActivityPostPublished;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.internal.ProgressViews.Counts;
import cloud.aulasvirtuales.lms.material.internal.ProgressViews.CourseProgress;
import cloud.aulasvirtuales.lms.material.internal.ProgressViews.ItemState;
import cloud.aulasvirtuales.lms.material.internal.ProgressViews.ParticipantProgress;
import cloud.aulasvirtuales.lms.material.internal.ProgressViews.SectionProgress;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseItem;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseSection;
import cloud.aulasvirtuales.lms.material.internal.repo.CourseItemRepository;
import cloud.aulasvirtuales.lms.material.internal.repo.CourseSectionRepository;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Progreso del estudiante por ítem (spec 2026-10-13). Solo acumula quien está matriculado y no edita el curso. */
@Service
public class ProgressService {

    static final int MAX_PARTICIPANTS = 100;

    private final CourseItemRepository items;
    private final CourseSectionRepository sections;
    private final MaterialAccess access;
    private final Enrollments enrollments;
    private final Permissions permissions;
    private final Videos videos;
    private final ItemProgressStore store;

    public ProgressService(CourseItemRepository items, CourseSectionRepository sections, MaterialAccess access, Enrollments enrollments,
                           Permissions permissions, Videos videos, ItemProgressStore store) {
        this.items = items;
        this.sections = sections;
        this.access = access;
        this.enrollments = enrollments;
        this.permissions = permissions;
        this.videos = videos;
        this.store = store;
    }

    // ------------------------------------------------------------------ escritura

    @Transactional
    public ItemState beat(UUID courseId, UUID itemId, int deltaSeconds, int position, Integer duration) {
        UUID me = learner(courseId);
        CourseItem item = liveItem(courseId, itemId);
        Instant now = Instant.now();
        store.ensure(me, itemId, courseId);
        ItemProgressStore.Row row = store.lock(me, itemId).orElseThrow();
        Integer known = knownDuration(item, row, duration);
        int delta = ProgressPolicy.effectiveDelta(deltaSeconds, row.lastBeatAt(), now);
        int watched = known == null ? row.watchedSeconds() + delta : Math.min(row.watchedSeconds() + delta, known);
        boolean done = row.completedAt() == null && known != null && ProgressPolicy.reachesThreshold(watched, known);
        int pos = ProgressPolicy.clampPosition(position, known);
        store.save(me, itemId, watched, pos, known, done ? now : null, done ? "AUTO" : null, now);
        return new ItemState(itemId, row.completedAt() != null || done, pos);
    }

    @Transactional
    public ItemState complete(UUID courseId, UUID itemId) {
        UUID me = learner(courseId);
        liveItem(courseId, itemId);
        store.ensure(me, itemId, courseId);
        store.markCompleted(me, itemId, Instant.now(), "MANUAL");
        return new ItemState(itemId, true, store.find(me, itemId).orElseThrow().lastPosition());
    }

    @Transactional
    public ItemState uncomplete(UUID courseId, UUID itemId) {
        UUID me = learner(courseId);
        liveItem(courseId, itemId);
        store.ensure(me, itemId, courseId);
        store.clearCompleted(me, itemId);
        return new ItemState(itemId, false, store.find(me, itemId).orElseThrow().lastPosition());
    }

    /** Un mensaje en el espacio de una actividad (ítem FORUM) completa ese ítem para quien lo publicó. */
    @EventListener
    @Transactional
    public void onActivityPost(ActivityPostPublished e) {
        if (e.itemId() == null) return;
        store.ensure(e.userId(), e.itemId(), e.courseId());
        store.markCompleted(e.userId(), e.itemId(), Instant.now(), "AUTO");
    }

    // ------------------------------------------------------------------ lectura

    @Transactional(readOnly = true)
    public CourseProgress mine(UUID courseId) {
        CourseView c = access.requireView(courseId);
        UUID me = AuthenticatedPrincipal.current().userId();
        boolean tracked = !access.canEdit(c) && enrollments.isEnrolled(me, courseId);
        List<Live> live = liveItems(courseId);
        if (!tracked) return new CourseProgress(false, counts(0, live.size()), List.of(), List.of());
        Map<UUID, ItemProgressStore.Row> rows = store.byItem(courseId, me);
        List<ItemState> states = new ArrayList<>();
        Map<UUID, int[]> perSection = new LinkedHashMap<>();
        int done = 0;
        for (Live l : live) {
            ItemProgressStore.Row r = rows.get(l.item().getId());
            boolean completed = r != null && r.completedAt() != null;
            states.add(new ItemState(l.item().getId(), completed, r == null ? 0 : r.lastPosition()));
            int[] s = perSection.computeIfAbsent(l.section().getId(), k -> new int[2]);
            s[1]++;
            if (completed) { s[0]++; done++; }
        }
        List<SectionProgress> bySection = perSection.entrySet().stream()
                .map(en -> new SectionProgress(en.getKey(), counts(en.getValue()[0], en.getValue()[1]))).toList();
        return new CourseProgress(true, counts(done, live.size()), bySection, states);
    }

    /** % por estudiante para los {@code userIds} pedidos (máx. 100) que estén matriculados; el resto se omite sin revelar nada. */
    @Transactional(readOnly = true)
    public List<ParticipantProgress> participants(UUID courseId, Collection<UUID> userIds) {
        CourseView c = access.requireView(courseId);
        UUID me = AuthenticatedPrincipal.current().userId();
        if (!permissions.has(me, Capabilities.ENROL_VIEW, c.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        if (userIds.size() > MAX_PARTICIPANTS) throw new DomainException(ErrorCode.VALIDATION);
        Set<UUID> enrolled = new HashSet<>(enrollments.enrolledUserIds(courseId));
        List<UUID> wanted = userIds.stream().filter(enrolled::contains).distinct().toList();
        Set<UUID> liveIds = new HashSet<>();
        liveItems(courseId).forEach(l -> liveIds.add(l.item().getId()));
        Map<UUID, Set<UUID>> done = store.completedByUser(courseId, wanted);
        List<ParticipantProgress> out = new ArrayList<>();
        for (UUID u : wanted) {
            Set<UUID> mine = new HashSet<>(done.getOrDefault(u, Set.of()));
            mine.retainAll(liveIds);
            out.add(new ParticipantProgress(u, mine.size(), liveIds.size(), ProgressPolicy.percent(mine.size(), liveIds.size())));
        }
        return out;
    }

    // ------------------------------------------------------------------ apoyo

    private record Live(CourseSection section, CourseItem item) { }

    /** Ítems vivos (publicados y con su sección viva) en orden de curso; las páginas de la fase 3 no cuentan. */
    private List<Live> liveItems(UUID courseId) {
        Instant now = Instant.now();
        Map<UUID, CourseSection> liveSections = new LinkedHashMap<>();
        for (CourseSection s : sections.findByCourseIdOrderByPositionAsc(courseId)) if (s.liveAt(now)) liveSections.put(s.getId(), s);
        List<Live> out = new ArrayList<>();
        for (CourseItem i : items.findByCourseIdOrderByPositionAsc(courseId)) {
            CourseSection s = liveSections.get(i.getSectionId());
            if (s != null && i.liveAt(now) && i.getKind() != ItemKind.PAGE) out.add(new Live(s, i));
        }
        return out;
    }

    /** Persona matriculada que no edita el curso; si no, 403 (un curso oculto o ajeno ya responde 404/403 en {@code requireView}). */
    private UUID learner(UUID courseId) {
        CourseView c = access.requireView(courseId);
        UUID me = AuthenticatedPrincipal.current().userId();
        if (access.canEdit(c) || !enrollments.isEnrolled(me, courseId)) throw new DomainException(ErrorCode.FORBIDDEN);
        return me;
    }

    private CourseItem liveItem(UUID courseId, UUID itemId) {
        CourseItem i = items.findById(itemId).filter(x -> x.getCourseId().equals(courseId))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        Instant now = Instant.now();
        CourseSection s = sections.findById(i.getSectionId()).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!s.liveAt(now) || !i.liveAt(now)) throw new DomainException(ErrorCode.NOT_FOUND);
        return i;
    }

    /** Duración conocida: la del vídeo; si falta, la ya guardada; si falta, la que manda el reproductor (1..86 400). */
    private Integer knownDuration(CourseItem item, ItemProgressStore.Row row, Integer sent) {
        if (item.getVideoId() != null) {
            Integer fromVideo = videos.find(item.getVideoId()).map(v -> v.durationSeconds()).orElse(null);
            if (fromVideo != null && fromVideo > 0) return Math.min(fromVideo, ProgressPolicy.MAX_DURATION_SECONDS);
        }
        if (row.durationSeconds() != null) return row.durationSeconds();
        if (sent != null && sent >= 1 && sent <= ProgressPolicy.MAX_DURATION_SECONDS) return sent;
        return null;
    }

    private static Counts counts(int done, int total) { return new Counts(done, total, ProgressPolicy.percent(done, total)); }
}
```

Evento con `itemId` — `MAIN/forum/ActivityPostPublished.java`:

```java
public record ActivityPostPublished(UUID userId, UUID courseId, UUID spaceId, UUID itemId, UUID postId, boolean onTime) { }
```

`ForumTopicService.java` (línea ~213; ya dispone de `activity.get().itemId()`):

```java
events.publishEvent(new ActivityPostPublished(ctx.userId(), ctx.course().id(), ctx.space().id(), activity.get().itemId(), postId, onTime));
```

`BadgeAwardingTest.java:51`:

```java
return new ActivityPostPublished(user, course(), space, UUID.randomUUID(), UUID.randomUUID(), onTime);
```

- [ ] **Step 4: Run test to verify it passes**

Run: `cd backend && ./mvnw -q test -Dtest='ProgressStoreTest,ProgressPolicyTest,ItemProgressSchemaTest,BadgeAwardingTest,ForumGamificationEventsTest,ModularityTest'`
Expected: PASS. Si `ModularityTest` rechaza `material → enrollment` o `material → forum`, mover `onActivityPost` a un `ProgressEventListener` mínimo (solo depende del evento público) y revisar el `package-info` de `material` para declarar la dependencia permitida.

- [ ] **Step 5: Commit**

```bash
git add backend/src
git commit -m "feat(material): almacén y servicio de progreso con completado por foro"
```

---

### Task 4: Controlador HTTP y pruebas de flujo

**Files:**
- Create: `MAIN/material/internal/web/ProgressController.java`
- Test: `TEST/material/internal/ProgressFlowTest.java`

**Interfaces:**
- Consumes: `ProgressService` (Task 3).
- Produces (HTTP, prefijo `/api/tenant`):
  - `PUT /courses/{courseId}/items/{itemId}/progress` body `{deltaSeconds, position, duration?}` → `ItemState`
  - `POST|DELETE /courses/{courseId}/items/{itemId}/progress/complete` → `ItemState`
  - `GET /courses/{courseId}/progress` → `CourseProgress`
  - `GET /courses/{courseId}/progress/participants?userIds=a,b` → `ParticipantProgress[]`

- [ ] **Step 1: Write the failing test**

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class ProgressFlowTest extends MaterialFlowSupport {

    String sectionId;
    String video;
    String linkItem;

    @BeforeEach
    void content() {
        sectionId = section("Unidad 1");
        publishSection(sectionId);
        video = youtube(sectionId, "https://www.youtube.com/watch?v=dQw4w9WgXcQ");
        publishItem(video);
        linkItem = link(sectionId, "Lectura", "https://example.com");
        publishItem(linkItem);
    }

    String base() { return "/api/tenant/courses/" + courseId; }

    String beat(String token, String item, int delta, int position, Integer duration) {
        String body = "{\"deltaSeconds\":%d,\"position\":%d%s}".formatted(delta, position, duration == null ? "" : ",\"duration\":" + duration);
        var r = api.put(token, base() + "/items/" + item + "/progress", body);
        assertThat(r).hasStatusOk();
        return TenantApi.body(r);
    }

    @Test
    void beatsAccumulateButAreCappedByRealTime() {
        beat(student, video, 30, 30, 100);                 // primer latido: hasta 30 s
        String second = beat(student, video, 30, 60, 100); // inmediato: solo +2 s, nunca 30
        var mine = api.get(student, base() + "/progress");
        assertThat(TenantApi.<Integer>json(mine, "$.items[?(@.itemId=='" + video + "')].position[0]")).isEqualTo(60);
        assertThat(second).contains("\"completed\":false");
    }

    @Test
    void youtubeWithoutDurationNeverCompletesButKeepsPosition() {
        beat(student, video, 30, 42, null);
        var mine = api.get(student, base() + "/progress");
        assertThat(TenantApi.<Boolean>json(mine, "$.items[?(@.itemId=='" + video + "')].completed[0]")).isFalse();
        assertThat(TenantApi.<Integer>json(mine, "$.items[?(@.itemId=='" + video + "')].position[0]")).isEqualTo(42);
    }

    @Test
    void manualCompleteAndUncompleteAffectThePercent() {
        assertThat(api.post(student, base() + "/items/" + linkItem + "/progress/complete", "{}")).hasStatusOk();
        var mine = api.get(student, base() + "/progress");
        assertThat(TenantApi.<Integer>json(mine, "$.course.done")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(mine, "$.course.total")).isEqualTo(2);
        assertThat(TenantApi.<Integer>json(mine, "$.course.percent")).isEqualTo(50);
        assertThat(api.delete(student, base() + "/items/" + linkItem + "/progress/complete")).hasStatusOk();
        assertThat(TenantApi.<Integer>json(api.get(student, base() + "/progress"), "$.course.done")).isZero();
    }

    @Test
    void editorsAndOutsidersAreNotTracked() {
        assertThat(api.put(teacher, base() + "/items/" + video + "/progress", "{\"deltaSeconds\":5,\"position\":5}")).hasStatus(403);
        assertThat(TenantApi.<Boolean>json(api.get(teacher, base() + "/progress"), "$.tracked")).isFalse();
        assertThat(api.put(outsider, base() + "/items/" + video + "/progress", "{\"deltaSeconds\":5,\"position\":5}").getResponse().getStatus()).isIn(403, 404);
    }

    @Test
    void unpublishedItemIsNotFoundAndLeavesThePercent() {
        beat(student, video, 5, 5, 100);
        assertThat(api.put(teacher, "/api/tenant/items/" + video + "/publication", "{\"status\":\"DRAFT\"}")).hasStatusOk();
        assertThat(api.put(student, base() + "/items/" + video + "/progress", "{\"deltaSeconds\":5,\"position\":5}")).hasStatus(404);
        assertThat(TenantApi.<Integer>json(api.get(student, base() + "/progress"), "$.course.total")).isEqualTo(1);
    }

    @Test
    void itemOfAnotherCourseIs404() {
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MAT2\",\"fullName\":\"Material 2\"}"), "$.id");
        var r = api.put(student, "/api/tenant/courses/" + otherCourse + "/items/" + video + "/progress", "{\"deltaSeconds\":5,\"position\":5}");
        assertThat(r.getResponse().getStatus()).isIn(403, 404);
    }

    @Test
    void participantsNeedEnrolViewAndOmitStrangers() {
        assertThat(api.post(student, base() + "/items/" + linkItem + "/progress/complete", "{}")).hasStatusOk();
        String ids = studentId + "," + outsiderId;
        assertThat(api.get(student, base() + "/progress/participants?userIds=" + ids)).hasStatus(403);
        var r = api.get(teacher, base() + "/progress/participants?userIds=" + ids);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(r, "$[*].userId")).containsExactly(studentId);
        assertThat(TenantApi.<Integer>json(r, "$[0].percent")).isEqualTo(50);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd backend && ./mvnw -q test -Dtest=ProgressFlowTest`
Expected: FAIL (404 en todas las rutas).

- [ ] **Step 3: Write the controller**

```java
package cloud.aulasvirtuales.lms.material.internal.web;

import cloud.aulasvirtuales.lms.material.internal.ProgressService;
import cloud.aulasvirtuales.lms.material.internal.ProgressViews.CourseProgress;
import cloud.aulasvirtuales.lms.material.internal.ProgressViews.ItemState;
import cloud.aulasvirtuales.lms.material.internal.ProgressViews.ParticipantProgress;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Progreso del estudiante en el material del curso. La autorización la decide el servicio. */
@RestController
@RequestMapping("/api/tenant")
public class ProgressController {

    public record Beat(@Min(0) @Max(120) int deltaSeconds, @Min(0) @Max(86_400) int position, @Min(1) @Max(86_400) Integer duration) { }

    private final ProgressService progress;

    public ProgressController(ProgressService progress) { this.progress = progress; }

    @PutMapping("/courses/{courseId}/items/{itemId}/progress")
    public ResponseEntity<ItemState> beat(@PathVariable UUID courseId, @PathVariable UUID itemId, @Valid @RequestBody Beat b) {
        return noStore(progress.beat(courseId, itemId, b.deltaSeconds(), b.position(), b.duration()));
    }

    @PostMapping("/courses/{courseId}/items/{itemId}/progress/complete")
    public ResponseEntity<ItemState> complete(@PathVariable UUID courseId, @PathVariable UUID itemId) {
        return noStore(progress.complete(courseId, itemId));
    }

    @DeleteMapping("/courses/{courseId}/items/{itemId}/progress/complete")
    public ResponseEntity<ItemState> uncomplete(@PathVariable UUID courseId, @PathVariable UUID itemId) {
        return noStore(progress.uncomplete(courseId, itemId));
    }

    @GetMapping("/courses/{courseId}/progress")
    public ResponseEntity<CourseProgress> mine(@PathVariable UUID courseId) {
        return noStore(progress.mine(courseId));
    }

    /** {@code userIds}: ids separados por comas (máx. 100) de la página de Participantes que se está viendo. */
    @GetMapping("/courses/{courseId}/progress/participants")
    public ResponseEntity<List<ParticipantProgress>> participants(@PathVariable UUID courseId, @RequestParam String userIds) {
        List<UUID> ids;
        try {
            ids = Arrays.stream(userIds.split(",")).map(String::trim).filter(s -> !s.isEmpty()).map(UUID::fromString).toList();
        } catch (IllegalArgumentException e) {
            throw new DomainException(ErrorCode.VALIDATION);
        }
        return noStore(progress.participants(courseId, ids));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `cd backend && ./mvnw -q test -Dtest='ProgressFlowTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 5: Foro — test del completado por mensaje**

Añadir a `ProgressFlowTest` un caso que cree una actividad de foro (ítem FORUM) y publique un mensaje como estudiante, y compruebe `GET progress` → `$.items[?(@.itemId==<item>)].completed[0] == true`. Reutilizar el helper que ya emplean `ForumGamificationEventsTest` y `MaterialActivityItemTest` para crear la actividad y el tema; si no es reutilizable desde `MaterialFlowSupport`, copiar el mínimo necesario.

Run: `cd backend && ./mvnw -q test -Dtest='ProgressFlowTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src
git commit -m "feat(material): API de progreso (latido, completar, consulta y participantes)"
```

---

### Task 5: Cliente, tipos y medición en el frontend

**Files:**
- Create: `frontend/src/lib/progress/types.ts`, `api.ts`, `tracker.ts`, `hooks.ts`
- Test: `frontend/src/lib/progress/tracker.test.ts`

**Interfaces:**
- Produces:
  - `types.ts`: `Beat`, `ItemProgress`, `Counts`, `CourseProgress`, `ParticipantProgress`.
  - `api.ts`: `sendBeat(courseId, itemId, beat, opts?: { keepalive?: boolean }): Promise<ItemProgress>`, `markComplete(courseId, itemId)`, `unmarkComplete(courseId, itemId)`, `progressKey(courseId)`.
  - `tracker.ts`: `class ProgressTracker { constructor(send: (b: Beat) => void, flushAt = 15); tick(time: number, duration?: number): void; stop(time?: number): void }`
  - `hooks.ts`: `useCourseProgress(courseId, enabled?)`, `useProgressBeacon(courseId, itemId, enabled)` → `{ onTick(time, duration?), onStop(time?) }`, `useCompleteOnOpen(courseId, itemId, enabled)`.

- [ ] **Step 1: Write the failing test** (`tracker.test.ts`)

```ts
import { describe, expect, it, vi } from 'vitest';
import { ProgressTracker } from './tracker';

describe('ProgressTracker', () => {
  it('acumula solo avances reales de reproducción y envía al llegar al umbral', () => {
    const send = vi.fn();
    const t = new ProgressTracker(send, 15);
    for (let s = 0; s <= 16; s++) t.tick(s, 100);
    expect(send).toHaveBeenCalledTimes(1);
    expect(send).toHaveBeenCalledWith({ deltaSeconds: 15, position: 15, duration: 100 });
  });

  it('un salto (seek) no suma tiempo', () => {
    const send = vi.fn();
    const t = new ProgressTracker(send, 15);
    t.tick(1, 100);
    t.tick(60, 100);   // salto de 59 s
    t.stop(60);
    expect(send).toHaveBeenCalledWith({ deltaSeconds: 0, position: 60, duration: 100 });
  });

  it('pausa envía lo pendiente una sola vez', () => {
    const send = vi.fn();
    const t = new ProgressTracker(send, 15);
    t.tick(0); t.tick(1); t.tick(2);
    t.stop(2);
    t.stop(2);
    expect(send).toHaveBeenCalledTimes(1);
    expect(send).toHaveBeenCalledWith({ deltaSeconds: 2, position: 2, duration: undefined });
  });

  it('ignora duraciones no finitas', () => {
    const send = vi.fn();
    const t = new ProgressTracker(send, 15);
    t.tick(0, Number.NaN); t.tick(1, Number.POSITIVE_INFINITY);
    t.stop(1);
    expect(send).toHaveBeenCalledWith({ deltaSeconds: 1, position: 1, duration: undefined });
  });
});
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd frontend && export PATH=$HOME/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm exec vitest run src/lib/progress/tracker.test.ts`
Expected: FAIL (`Cannot find module './tracker'`).

- [ ] **Step 3: Write minimal implementation**

`types.ts`:

```ts
export interface Beat { deltaSeconds: number; position: number; duration?: number }
export interface ItemProgress { itemId: string; completed: boolean; position: number }
export interface Counts { done: number; total: number; percent: number }
export interface CourseProgress { tracked: boolean; course: Counts; sections: Array<{ sectionId: string; counts: Counts }>; items: ItemProgress[] }
export interface ParticipantProgress { userId: string; done: number; total: number; percent: number }
```

`tracker.ts`:

```ts
import type { Beat } from './types';

/** Un salto mayor que esto entre dos `timeupdate` es un seek, no reproducción: no suma. */
const MAX_STEP_SECONDS = 2.5;

/**
 * Mide segundos realmente reproducidos a partir de `timeupdate`. Envía al acumular `flushAt` s y al parar (pausa, fin,
 * salto o pestaña oculta). Nunca lanza: `send` es responsabilidad de quien lo pasa.
 */
export class ProgressTracker {
  private last: number | null = null;
  private pending = 0;
  private position = 0;
  private duration: number | undefined;
  private lastSentPosition = -1;

  constructor(private readonly send: (b: Beat) => void, private readonly flushAt = 15) {}

  tick(time: number, duration?: number): void {
    if (typeof duration === 'number' && Number.isFinite(duration) && duration > 0) this.duration = Math.round(duration);
    if (this.last !== null) {
      const dt = time - this.last;
      if (dt > 0 && dt <= MAX_STEP_SECONDS) this.pending += dt;
    }
    this.last = time;
    this.position = Math.max(0, Math.floor(time));
    if (this.pending >= this.flushAt) this.flush();
  }

  stop(time?: number): void {
    if (time !== undefined && Number.isFinite(time)) this.position = Math.max(0, Math.floor(time));
    this.last = null;
    this.flush();
  }

  private flush(): void {
    const delta = Math.min(120, Math.round(this.pending));
    if (delta <= 0 && this.position === this.lastSentPosition) return;
    this.send({ deltaSeconds: delta, position: this.position, duration: this.duration });
    this.pending = 0;
    this.lastSentPosition = this.position;
  }
}
```

`api.ts`:

```ts
import { apiFetch } from '@/lib/api/client';
import type { Beat, ItemProgress } from './types';

export const progressKey = (courseId: string) => ['course-progress', courseId] as const;
const base = (courseId: string, itemId: string) => `tenant/courses/${encodeURIComponent(courseId)}/items/${encodeURIComponent(itemId)}/progress`;

export function sendBeat(courseId: string, itemId: string, beat: Beat, opts: { keepalive?: boolean } = {}): Promise<ItemProgress> {
  return apiFetch<ItemProgress>(base(courseId, itemId), { method: 'PUT', body: beat, keepalive: opts.keepalive });
}
export const markComplete = (courseId: string, itemId: string) => apiFetch<ItemProgress>(`${base(courseId, itemId)}/complete`, { method: 'POST', body: {} });
export const unmarkComplete = (courseId: string, itemId: string) => apiFetch<ItemProgress>(`${base(courseId, itemId)}/complete`, { method: 'DELETE' });
```

`hooks.ts`:

```ts
'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useCallback, useEffect, useMemo, useRef } from 'react';
import { useApiQuery } from '@/lib/api/hooks';
import { markComplete, progressKey, sendBeat } from './api';
import { ProgressTracker } from './tracker';
import type { CourseProgress } from './types';

/** Mi progreso en el curso. `tracked=false` (quien edita o no está matriculado) significa que no se envían latidos. */
export function useCourseProgress(courseId: string | undefined, enabled = true) {
  return useApiQuery<CourseProgress>(progressKey(courseId ?? ''), `tenant/courses/${courseId ?? ''}/progress`, { enabled: enabled && !!courseId, staleTime: 30_000 });
}

/**
 * Manejadores para un reproductor. Con `enabled=false` no hacen nada. Un latido fallido se descarta (el progreso nunca rompe la
 * reproducción); al ocultar la pestaña se envía lo pendiente con `keepalive`.
 */
export function useProgressBeacon(courseId: string | undefined, itemId: string, enabled: boolean) {
  const qc = useQueryClient();
  const keep = useRef(false);
  const tracker = useMemo(() => {
    if (!enabled || !courseId) return null;
    return new ProgressTracker((beat) => {
      void sendBeat(courseId, itemId, beat, { keepalive: keep.current })
        .then((r) => { if (r.completed) void qc.invalidateQueries({ queryKey: progressKey(courseId) }); })
        .catch(() => { /* se reintenta con el siguiente latido */ });
    });
  }, [enabled, courseId, itemId, qc]);

  useEffect(() => {
    if (!tracker) return;
    const onHide = () => { if (document.visibilityState === 'hidden') { keep.current = true; tracker.stop(); keep.current = false; } };
    document.addEventListener('visibilitychange', onHide);
    return () => { document.removeEventListener('visibilitychange', onHide); tracker.stop(); };
  }, [tracker]);

  const onTick = useCallback((time: number, duration?: number) => tracker?.tick(time, duration), [tracker]);
  const onStop = useCallback((time?: number) => tracker?.stop(time), [tracker]);
  return { onTick, onStop };
}

/** Archivo o enlace: al abrir el ítem se marca completado (una sola vez por montaje). */
export function useCompleteOnOpen(courseId: string | undefined, itemId: string, enabled: boolean) {
  const qc = useQueryClient();
  useEffect(() => {
    if (!enabled || !courseId) return;
    void markComplete(courseId, itemId)
      .then(() => qc.invalidateQueries({ queryKey: progressKey(courseId) }))
      .catch(() => { /* sin efecto: es un registro, no una acción del estudiante */ });
  }, [enabled, courseId, itemId, qc]);
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `cd frontend && pnpm exec vitest run src/lib/progress && pnpm exec tsc --noEmit`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/lib/progress
git commit -m "feat(progreso): cliente, tracker y hooks del progreso del estudiante"
```

---

### Task 6: Cableado en reproductores y visor

**Files:**
- Modify: `frontend/src/components/ui/native-video.tsx` (prop `onPlayback`)
- Modify: `frontend/src/components/ui/video-frame.tsx` (props `iframeRef`, `onLoad`)
- Create: `frontend/src/lib/progress/iframe-protocols.ts`, `iframe-protocols.test.ts`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/video-player.tsx`, `item-viewer.tsx`
- Test: `frontend/src/components/ui/__tests__/native-video-progress.test.tsx`

**Interfaces:**
- Consumes: `useProgressBeacon`, `useCourseProgress`, `useCompleteOnOpen` (Task 5).
- Produces:
  - `NativeVideoProps.onPlayback?: (e: { type: 'tick' | 'stop'; time: number; duration: number }) => void`
  - `VideoFrameProps.iframeRef?: Ref<HTMLIFrameElement>`, `onLoad?: () => void`
  - `iframe-protocols.ts`: `youtubeEmbedUrl(src)`, `youtubeListenMessage()`, `parseYouTubeMessage(raw, origin)`, `bunnyListenMessages()`, `parseBunnyMessage(raw)`, `type PlayerSignal`.

- [ ] **Step 1: Write the failing tests**

`iframe-protocols.test.ts`:

```ts
import { describe, expect, it } from 'vitest';
import { bunnyListenMessages, parseBunnyMessage, parseYouTubeMessage, youtubeEmbedUrl, youtubeListenMessage } from './iframe-protocols';

describe('YouTube', () => {
  it('añade enablejsapi sin romper la URL', () => {
    expect(youtubeEmbedUrl('https://www.youtube-nocookie.com/embed/abc')).toBe('https://www.youtube-nocookie.com/embed/abc?enablejsapi=1');
    expect(youtubeEmbedUrl('https://www.youtube-nocookie.com/embed/abc?start=5')).toContain('enablejsapi=1');
  });
  it('pide eventos con el mensaje listening', () => {
    expect(JSON.parse(youtubeListenMessage())).toMatchObject({ event: 'listening' });
  });
  it('convierte infoDelivery y onStateChange', () => {
    const o = 'https://www.youtube-nocookie.com';
    expect(parseYouTubeMessage(JSON.stringify({ event: 'infoDelivery', info: { currentTime: 12.4, duration: 200, playerState: 1 } }), o))
      .toEqual({ type: 'tick', time: 12.4, duration: 200 });
    expect(parseYouTubeMessage(JSON.stringify({ event: 'onStateChange', info: 2 }), o)).toEqual({ type: 'stop' });
    expect(parseYouTubeMessage(JSON.stringify({ event: 'onStateChange', info: 0 }), o)).toEqual({ type: 'stop' });
  });
  it('descarta mensajes de otro origen o malformados', () => {
    expect(parseYouTubeMessage('{"event":"infoDelivery","info":{"currentTime":1}}', 'https://evil.example')).toBeNull();
    expect(parseYouTubeMessage('no es json', 'https://www.youtube-nocookie.com')).toBeNull();
  });
});

describe('Bunny (player.js)', () => {
  it('se suscribe a timeupdate, pause y ended', () => {
    const msgs = bunnyListenMessages().map((m) => JSON.parse(m));
    expect(msgs.map((m) => m.value)).toEqual(['timeupdate', 'pause', 'ended']);
    expect(msgs.every((m) => m.context === 'player.js' && m.method === 'addEventListener')).toBe(true);
  });
  it('convierte los eventos', () => {
    expect(parseBunnyMessage(JSON.stringify({ context: 'player.js', event: 'timeupdate', value: { seconds: 5, duration: 60 } }))).toEqual({ type: 'tick', time: 5, duration: 60 });
    expect(parseBunnyMessage(JSON.stringify({ context: 'player.js', event: 'pause' }))).toEqual({ type: 'stop' });
    expect(parseBunnyMessage(JSON.stringify({ context: 'otro', event: 'pause' }))).toBeNull();
  });
});
```

`native-video-progress.test.tsx`:

```tsx
import { fireEvent, render } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { NativeVideo } from '../native-video';

describe('NativeVideo onPlayback', () => {
  it('emite tick al avanzar y stop al pausar', () => {
    const onPlayback = vi.fn();
    const { container } = render(<NativeVideo src="https://example.com/v.mp4" title="v" unsupportedLabel="x" onExpired={() => {}} onPlayback={onPlayback} />);
    const v = container.querySelector('video')!;
    Object.defineProperty(v, 'duration', { value: 100, configurable: true });
    Object.defineProperty(v, 'currentTime', { value: 7, configurable: true, writable: true });
    Object.defineProperty(v, 'paused', { value: false, configurable: true });
    fireEvent.timeUpdate(v);
    expect(onPlayback).toHaveBeenCalledWith({ type: 'tick', time: 7, duration: 100 });
    Object.defineProperty(v, 'paused', { value: true, configurable: true });
    fireEvent.pause(v);
    expect(onPlayback).toHaveBeenCalledWith({ type: 'stop', time: 7, duration: 100 });
  });
});
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `cd frontend && pnpm exec vitest run src/lib/progress/iframe-protocols.test.ts src/components/ui/__tests__/native-video-progress.test.tsx`
Expected: FAIL.

- [ ] **Step 3: Implement**

`iframe-protocols.ts`:

```ts
/** Señal de reproducción normalizada que consume `ProgressTracker`. */
export type PlayerSignal = { type: 'tick'; time: number; duration?: number } | { type: 'stop'; time?: number };

const YOUTUBE_ORIGIN = 'https://www.youtube-nocookie.com';

/** YouTube solo emite eventos por `postMessage` si el embed se carga con `enablejsapi=1`. */
export function youtubeEmbedUrl(src: string): string {
  try {
    const u = new URL(src);
    u.searchParams.set('enablejsapi', '1');
    return u.toString();
  } catch { return src; }
}

export const youtubeListenMessage = () => JSON.stringify({ event: 'listening', id: 1, channel: 'widget' });

function json(raw: unknown): Record<string, unknown> | null {
  try {
    const v = typeof raw === 'string' ? JSON.parse(raw) : raw;
    return v && typeof v === 'object' ? (v as Record<string, unknown>) : null;
  } catch { return null; }
}

const num = (v: unknown): number | undefined => (typeof v === 'number' && Number.isFinite(v) ? v : undefined);

export function parseYouTubeMessage(raw: unknown, origin: string): PlayerSignal | null {
  if (origin !== YOUTUBE_ORIGIN) return null;
  const m = json(raw);
  if (!m) return null;
  if (m.event === 'infoDelivery' && m.info && typeof m.info === 'object') {
    const info = m.info as Record<string, unknown>;
    const time = num(info.currentTime);
    if (time === undefined || info.playerState !== 1) return null;       // solo mientras reproduce
    return { type: 'tick', time, duration: num(info.duration) };
  }
  if (m.event === 'onStateChange' && (m.info === 0 || m.info === 2)) return { type: 'stop' };
  return null;
}

export const bunnyListenMessages = () => ['timeupdate', 'pause', 'ended']
  .map((value) => JSON.stringify({ context: 'player.js', version: '0.0.11', method: 'addEventListener', value }));

export function parseBunnyMessage(raw: unknown): PlayerSignal | null {
  const m = json(raw);
  if (!m || m.context !== 'player.js') return null;
  if (m.event === 'timeupdate' && m.value && typeof m.value === 'object') {
    const v = m.value as Record<string, unknown>;
    const time = num(v.seconds);
    return time === undefined ? null : { type: 'tick', time, duration: num(v.duration) };
  }
  if (m.event === 'pause' || m.event === 'ended') return { type: 'stop' };
  return null;
}
```

`native-video.tsx` — añadir a `NativeVideoProps` y al `<video>`:

```tsx
/** Medición de reproducción para el progreso: avance (`tick`, solo si reproduce) y parada (pausa, fin o salto). */
onPlayback?: (e: { type: 'tick' | 'stop'; time: number; duration: number }) => void;
```

```tsx
// dentro del componente, junto a onLoadedMetadata (y desestructurar `onPlayback` en los parámetros):
const emit = (type: 'tick' | 'stop') => {
  const el = ref.current;
  if (!el || !onPlayback) return;
  onPlayback({ type, time: el.currentTime, duration: el.duration });
};
```

y en el `<video …>`: `onTimeUpdate={() => { if (!ref.current?.paused) emit('tick'); }} onPause={() => emit('stop')} onEnded={() => emit('stop')} onSeeking={() => emit('stop')}`.

`video-frame.tsx` — añadir props `iframeRef?: Ref<HTMLIFrameElement>; onLoad?: () => void` y pasarlas al `<iframe ref={iframeRef} onLoad={onLoad} …>` (`import type { Ref } from 'react'`).

`video-player.tsx` — dentro de `VideoPlayer`, tras `usePlayback`:

```tsx
const progress = useCourseProgress(courseId, !!courseId);
const tracked = progress.data?.tracked === true;
const beacon = useProgressBeacon(courseId, itemId, tracked);
const resumeAt = progress.data?.items.find((i) => i.itemId === itemId)?.position;
const start = initialTime ?? (resumeAt && resumeAt > 5 ? resumeAt : undefined);
```

- `NativeVideo`: `initialTime={start}` y `onPlayback={(e) => (e.type === 'tick' ? beacon.onTick(e.time, e.duration) : beacon.onStop(e.time))}`.
- Bunny (`VideoFrame`): `const frame = useRef<HTMLIFrameElement>(null)`; un `useEffect` que, cuando `tracked`, escucha `message` filtrando `e.source === frame.current?.contentWindow` y llama `parseBunnyMessage(e.data)`; en `onLoad` envía cada `bunnyListenMessages()` con `frame.current?.contentWindow?.postMessage(msg, '*')`. La señal alimenta `beacon.onTick/onStop`.

`item-viewer.tsx` — en `ItemBody`:
- `const tracked = useCourseProgress(courseId).data?.tracked === true;`
- YouTube: `src={tracked ? youtubeEmbedUrl(item.video.embedUrl!) : item.video.embedUrl!}`; mismo `useEffect` con `parseYouTubeMessage(e.data, e.origin)`; en `onLoad` enviar `youtubeListenMessage()` a `'https://www.youtube-nocookie.com'`.
- Archivo/enlace: `useCompleteOnOpen(courseId, item.id, tracked && (item.kind === 'FILE' || item.kind === 'LINK'))`.

> Verificación manual obligatoria (no automatizable): abrir un vídeo de YouTube y uno de Bunny como estudiante, ver el latido en la pestaña Red (`PUT …/progress`) y confirmar el completado al llegar al 90 %. Si un proveedor no emite eventos, dejar su adaptador desactivado y anotarlo en `memory/knowledge/aprendizajes.md`; el resto de P no depende de él.

- [ ] **Step 4: Run tests to verify they pass**

Run: `cd frontend && pnpm exec vitest run src/lib/progress src/components/ui "src/app/tenant/(app)/courses/[id]/content" && pnpm exec tsc --noEmit && pnpm exec eslint src/lib/progress src/components/ui "src/app/tenant/(app)/courses/[id]/content"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src
git commit -m "feat(progreso): medición en reproductores nativo, YouTube y Bunny, y completado al abrir"
```

---

### Task 7: Porcentaje en Participantes, memoria y despliegue

**Files:**
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/participants-panel.tsx:69-100`, `frontend/messages/{es,en}.json` (clave `enrol.progress`)
- Test: `frontend/src/app/tenant/(app)/courses/[id]/participants-panel.test.tsx`
- Modify: `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`; Create: `memory/decisions/0050-progreso-del-estudiante-latido-y-servidor.md`

**Interfaces:**
- Consumes: `GET tenant/courses/{id}/progress/participants?userIds=…` (Task 4).

- [ ] **Step 1: Write the failing test**

Añadir a `participants-panel.test.tsx` un caso que mockee `progress/participants` con `[{ userId: 'u1', done: 1, total: 2, percent: 50 }]` para un participante estudiante `u1` y verifique que aparece la columna «Progreso» con `50 %`. Reutilizar el helper de mock de `fetch` del archivo.

- [ ] **Step 2: Run test to verify it fails**

Run: `cd frontend && pnpm exec vitest run "src/app/tenant/(app)/courses/[id]/participants-panel.test.tsx"`
Expected: FAIL (no existe la columna).

- [ ] **Step 3: Implement**

En `participants-panel.tsx`, tras la consulta de participantes:

```tsx
const ids = (data?.content ?? []).map((p) => p.user.id);
const { data: progress } = useApiQuery<Array<{ userId: string; percent: number }>>(
  ['progress-participants', courseId, ids.join(',')],
  `tenant/courses/${courseId}/progress/participants?userIds=${ids.join(',')}`,
  { enabled: ids.length > 0 && ids.length <= 100, staleTime: 30_000 });
const percentOf = (userId: string) => progress?.find((r) => r.userId === userId)?.percent;
```

Cabecera: `<TableHead>{t('progress')}</TableHead>` tras `period`; celda: `<TableCell className="text-xs text-fg-muted">{percentOf(p.user.id) !== undefined ? \`${percentOf(p.user.id)} %\` : '—'}</TableCell>`.

Textos: `es.json` → `"enrol": { …, "progress": "Progreso" }`; `en.json` → `"progress": "Progress"`. (El servidor omite a quien no está matriculado; el panel muestra «—» para el resto.)

- [ ] **Step 4: Verificación completa**

```bash
cd backend && ./mvnw -q test 2>&1 | tail -15
cd ../frontend && export PATH=$HOME/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm exec vitest run && pnpm exec tsc --noEmit && pnpm build 2>&1 | tail -4
```

Expected: backend sin fallos; frontend en verde; presupuesto de bundle OK (límite 300 KB).

- [ ] **Step 5: Memoria y commit**

Actualizar `memory/context/estado-actual.md` (campo `actualizado` y qué cambió), crear el ADR `memory/decisions/0050-progreso-del-estudiante-latido-y-servidor.md` con properties `tipo`, `estado`, `fecha`, `tags` y wikilinks (decisión: latido + decisión del servidor, 90 %, solo aprendices), y registrar en `memory/knowledge/aprendizajes.md` lo verificado de YouTube/Bunny.

```bash
git add frontend backend memory docs
git commit -m "feat(progreso): porcentaje por estudiante en Participantes"
```

- [ ] **Step 6: Despliegue (con confirmación del usuario)**

1. Respaldo previo de la base: `pre-v23-<fecha>.dump` en `/root/backups/` del CT 103.
2. Backend: `tar` de `backend/` e `infra/` al CT 103 y `docker compose -f infra/docker-compose.api.yml --env-file infra/.env up -d --build` (Flyway aplica V23; con dos instancias arranca una y espera el readiness).
3. Frontend: `pnpm build && pnpm cf:build` con `CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83`, luego `pnpm cf:deploy:admin` y `pnpm cf:deploy:public`.
4. Humo: como estudiante, reproducir un vídeo >15 s y comprobar `GET …/progress` y la columna en Participantes.

---

## Self-Review

**Spec coverage**

| Requisito del spec | Tarea |
|---|---|
| Tabla `item_progress` + RLS | 1 |
| Delta acotada, tope, 90 %, monotonicidad, posición | 2, 3 |
| `PUT progress`, `POST/DELETE complete`, `GET progress`, `GET participants` | 4 |
| Solo aprendiz matriculado que no edita | 3 (`learner`), 4 |
| Ítems despublicados fuera del % | 3 (`liveItems`), 4 |
| Foro completa al publicar | 3 (`onActivityPost`), 4 step 5 |
| Archivo/enlace al abrir | 5 (`useCompleteOnOpen`), 6 |
| Latido, keepalive, fallo silencioso | 5 |
| Reproductores S3/YouTube/Bunny + reanudar | 6 |
| % por estudiante en Participantes | 7 |

**Desviaciones deliberadas del spec** (actualizar el spec al aprobar el plan):
- `GET /progress` devuelve **200 con `tracked=false`** a quien edita o no está matriculado, en vez de 403 (evita 403 en la consola del docente y deja decidir al cliente si envía latidos).
- `GET /progress/participants` recibe `userIds` (máx. 100, los de la página visible) en vez de paginar por cursor: el panel ya pagina de 50 en 50.
- Se usa `fetch` con `keepalive` en lugar de `sendBeacon` (permite las cabeceras de sesión y CSRF del BFF).
- No se cargan los scripts de la IFrame API de YouTube ni de player.js: se habla el protocolo `postMessage` directamente (sin cambios de CSP).

**Riesgos que quedan:** protocolos `postMessage` de YouTube y Bunny sin verificar en vivo (Task 6, verificación manual); `ModularityTest` podría objetar `material → enrollment`/`forum` (Task 3 step 4 indica el repliegue); la duración nula de YouTube se cubre con la que manda el latido.
