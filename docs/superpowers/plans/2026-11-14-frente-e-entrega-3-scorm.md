# Frente E, entrega 3: SCORM 1.2 y 2004 — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Actividad `SCORM` en el curso, con:
- paquetes 1.2 y 2004 de uno o varios módulos (SCO), subidos como `.zip`, validados y descomprimidos en R2;
- un reproductor en el aula, con índice y reanudación, que corre el paquete en un dominio aparte servido por un Worker;
- seguimiento guardado en el servidor con autoguardado por secuencia;
- nota calculada al pedirla, que llega al calificador, a «Mis notas», al avance y a los certificados por el puerto `grading`;
- informe del docente con CSV y borrado de intentos.

**Architecture:**
- **`grading`** gana `AttemptGrades`, la función pura «entre intentos» que hoy vive dentro de `quiz` (Spring Modulith no deja usarla desde otro módulo). `quiz` pasa a usarla, sin cambiar su comportamiento.
- **`scorm`** («Contenido SCORM») sigue el patrón de `quiz`:
  - el ítem `SCORM` del material, más tablas propias (actividad, paquete, módulos, intentos y seguimiento);
  - la lectura del paquete y la nota son funciones puras sin Spring (`internal/pkg`, `internal/track`);
  - un trabajo en segundo plano descomprime el `.zip` en R2 y lee el manifiesto.
- **Worker nuevo `aulasvirtuales-scorm`** (carpeta `scorm-worker/`, espejo de `media-worker/`):
  - sirve los archivos del paquete y una página contenedora con `scorm-again` en `aulas-contenido.kiwikoders.com`;
  - el aula habla con la contenedora por `postMessage` y guarda por el BFF;
  - en `dev` y en las pruebas, el backend sirve lo mismo en `/api/dev/scorm/...`.

**Tech Stack:**
- Backend: Spring Boot 4 / Java 21 / Spring Modulith, PostgreSQL 17 con RLS forzada, Flyway, StAX del JDK, `commons-compress`.
- Worker: Cloudflare Workers + R2 por *binding*, TypeScript, Vitest (jsdom para la contenedora), esbuild, `scorm-again` (MIT).
- Frontend: Next.js 16, TanStack Query, next-intl, Vitest + vitest-axe, Playwright (Node ≥ 20; con Node 18 falla).

**Spec:** `docs/superpowers/specs/2026-11-14-frente-e-entrega-3-scorm-diseno.md` (aprobada; ADR-0117, `memory/decisions/0117-scorm-contenido-en-dominio-aparte-y-nota-calculada.md`). Léela entera.
- Formato y lecciones: el plan de E2 (`2026-11-13-frente-e-entrega-2-cuestionarios.md`) y su registro de decisiones (`…-decisiones.md`).
- Patrón del borde: `media-worker/README.md`.

## Global Constraints

### Módulo, dependencias y migración
- **`scorm`** (`backend/src/main/java/cloud/aulasvirtuales/lms/scorm/`, `@ApplicationModule(displayName = "Contenido SCORM")`):
  - API pública en la raíz: solo los eventos.
  - Implementación en `internal/`, web en `internal/web/`.
  - Lectura del paquete, pura, en `internal/pkg/`; normalización y nota, puras, en `internal/track/`.
- **Dependencias:**
  - `scorm` puede usar `grading`, `material`, `storage`, `catalog`, `enrollment`, `access`, `calendar` (`DeadlineSource`) y `shared`.
  - No importa `gradebook`, `certificate` ni `quiz`.
  - `certificate` escucha los eventos de `scorm`.
- **Migración** `V57__scorm.sql`, con la cabecera `-- compat: additive`.
  - Cada tabla lleva `tenant_id … ON DELETE CASCADE`, `ENABLE` + `FORCE ROW LEVEL SECURITY` y la política `tenant_isolation`, como V55/V56; sin `GRANT`.
  - Hay que sincronizar `RlsInvariantTest.EXPECTED`, `BackupFlowTest`, `MigrationHeaderTest`, `MessageBundlesTest` y `ModularityTest`.
- **Ruta de un paquete en R2:** `t/<tenant>/scorm/<packageId>/<ruta>`. El `.zip` es un asset `SCORM_PACKAGE` con su clave canónica.

### Paquete
| Regla | Valor |
|---|---|
| Archivo | solo `.zip` (`application/zip`, `application/x-zip-compressed`) |
| Tamaño del `.zip` | «máximo por archivo» de la institución (por defecto 200 MiB), acotado por `S3_MATERIAL_MAX_UPLOAD_BYTES` (1 GiB) |
| Entradas | ≤ 20 000 |
| Descomprimido | ≤ 2 GiB (2 147 483 648 bytes) |
| Compresión por entrada | ≤ 200:1 |
| Manifiesto | `imsmanifest.xml` en la raíz o en **una sola** carpeta raíz |
| Prohibido | rutas absolutas, `..`, enlaces simbólicos, caracteres de control |
| Recursos | al menos uno de inicio |
| Versión | por `schemaversion` y espacios de nombres; si no se reconoce, 1.2 |
| XML | StAX sin DTD ni entidades externas |

- **Motivos de fallo**, en este orden de códigos: `not-zip`, `too-large`, `too-many-files`, `unsafe-path`, `no-manifest`, `bad-manifest`, `no-launch`, `unsupported` (AICC), `quota`, `storage`.
- **Cuota:**
  - cuentan el `.zip` y el tamaño descomprimido;
  - antes de descomprimir, si el descomprimido declarado supera lo que queda de cuota → `quota`.
- **Proceso:**
  - en segundo plano, un trabajo a la vez por réplica;
  - `.zip` a un archivo temporal en disco, que siempre se borra;
  - escritura en flujo, sin cargar el `.zip` en memoria.
- **Barrido:** borra de R2 los paquetes que ya no son vigentes ni tienen intentos. `ObjectStorage` lista por prefijo (`ListObjectsV2`) y borra en lotes de 1000 (`DeleteObjects`).
- **Estados del paquete:** `PROCESSING`, `READY`, `FAILED` (con motivo) y `UNAVAILABLE` (restaurado sin archivos: «Paquete no disponible: vuelve a subirlo»).

### Seguimiento y reproductor
- **`cmi`:** `jsonb` plano `elemento → valor`, de hasta 256 KiB (262 144 bytes); `suspend_data` de hasta 64 KiB (65 536 bytes UTF-8). Si se pasa → 422 `VALIDATION`, con `field=cmi` o `field=suspend_data` y `reason=tooLarge`.
- **Guardado:** un `PUT` por `commit`, nunca por `SetValue`. La contenedora manda `commit` en cada `Commit`/`LMSCommit`, en `Terminate`/`LMSFinish` y cada 30 s si hubo cambios.
- **Secuencia:** `seq` por intento y módulo. Un `seq` menor o igual al guardado → 409 `SCORM_STALE_COMMIT`, con `{seq, cmi}` actuales.
- **Al cerrar la pestaña:** `fetch(..., {keepalive: true})` **solo si el cuerpo no pasa de 60 KiB** (61 440 bytes); si no, protege la copia de `localStorage`, que se reenvía en la siguiente visita.
- **`iframe`:** `sandbox="allow-scripts allow-same-origin allow-forms allow-popups allow-modals"`, más botón de pantalla completa.
- **Pantalla pequeña:** con un ancho menor que 768 px se avisa «Este contenido es de un tercero; si algo no se ve bien, prueba en pantalla completa o en una computadora».
- **Ruta del aula:** `/courses/{id}/scorm/{itemId}`, cargada aparte, con «Volver al aula» e índice plegable (a 320 px queda arriba, plegado). Con un solo módulo, el índice no se muestra.

### Nota y completado (spec §5)
- **Puntaje de un módulo** (0 a 1):
  - `score.scaled` si existe (2004);
  - si no, `(raw − min) / (max − min)`, con `min` = 0 y `max` = 100 por defecto (un `raw` sin rango en 1.2 se toma sobre 100);
  - acotado a [0, 1].
- **Método por intento** (`AVERAGE` por defecto):

  | Método | Nota |
  |---|---|
  | `AVERAGE` | media de los módulos que informaron puntaje |
  | `HIGHEST` | el mayor de esos puntajes |
  | `SUM` | Σ puntajes / módulos con seguimiento |
  | `COMPLETED_SCOS` | módulos completados / módulos con seguimiento |

  Un intento sin ningún puntaje:
  - con `COMPLETED_SCOS`, tiene nota;
  - con los demás, vale el máximo si todos los módulos están completados o aprobados;
  - si no, no tiene nota.
- **Entre intentos:** `HIGHEST` (por defecto), `AVERAGE`, `FIRST` o `LAST`, sobre los intentos con nota, con `grading.AttemptGrades`.
- **Nota máxima:** de 0 a 1000, por defecto `10.00`, reescalada como en los cuestionarios. **Se calcula al pedirla.**
- **Intento terminado:** todos los módulos con seguimiento están completados o aprobados.
- **Criterio de completado del ítem:** `ALL_SCOS` (por defecto: primer intento terminado) o `FIRST_LAUNCH` («al primer módulo empezado»), con `ProgressRecorder.activityParticipated`.
- **Celda** (tipo `SCORM`):
  - `GRADED`: algún intento tiene nota.
  - `PENDING`: sin nota y abierta para la persona.
  - `MISSED`: cerrada sin intentos con nota; vale 0. Sin fecha de cierre nunca es `MISSED`.
  - No existe `SUBMITTED`. `marksVisible` = `true`. `openUntil` = cierre futuro, o `null`.
- **Eventos públicos:**
  - `ScormGradeChanged(UUID courseId, UUID itemId, UUID userId, Instant at)`: un guardado o un borrado cambió la nota; se compara antes y después en la misma transacción.
  - `ScormAttemptFinished(UUID courseId, UUID itemId, UUID userId, UUID attemptId, Instant at)`.

### Configuración de la actividad
| Campo | Valores | Por defecto |
|---|---|---|
| `openAt`, `closeAt` | opcionales; `openAt < closeAt` | — |
| `maxAttempts` | `null` = ilimitados, o de 1 a 10 | 1 |
| `scoreMethod` | `AVERAGE`, `HIGHEST`, `SUM`, `COMPLETED_SCOS` | `AVERAGE` |
| `attemptMethod` | `HIGHEST`, `AVERAGE`, `FIRST`, `LAST` | `HIGHEST` |
| `maxPoints` | `> 0` y `≤ 1000`, con 2 decimales (★ decisión 11) | `10.00` |
| `completion` | `ALL_SCOS`, `FIRST_LAUNCH` | `ALL_SCOS` |
| Apartado | — | `RESOURCES` («Recursos de aprendizaje») |

### Dominio de contenido, token y Worker
- **Variables del backend:**
  - `SCORM_CONTENT_BASE_URL` → `app.scorm.content-base-url`; en producción, `https://aulas-contenido.kiwikoders.com`.
  - `SCORM_SIGNING_KEY` → `app.scorm.signing-key`; el mismo valor que el secreto del Worker.
  - Sin las dos, «Agregar → Paquete SCORM» no aparece y las actividades muestran «El contenido SCORM no está disponible».
- **Token:** vale 6 h (`app.scorm.token-ttl`, `PT6H`) y va **en la ruta**.

  ```
  token = "v1." + tenantId + "." + packageId + "." + userId + "." + base64url(origen, sin relleno) + "." + exp + "." + hex(sig)
  sig   = HMAC-SHA256(clave, "v1\n" + tenantId + "/" + packageId + "\n" + userId + "\n" + origen + "\n" + exp)
  ```

  - `exp` en segundos epoch. ★ decisión 1: el campo del paquete lleva la institución.
  - El origen del aula sale del host real de la petición: `https://<host>`, o `http://` para `localhost`, `127.0.0.1` y `*.localhost`.
- **Worker `aulasvirtuales-scorm`:**
  - **Rutas:** `GET|HEAD /p/<token>/<ruta>` (archivo del paquete) y `GET /player/<token>` (contenedora).
  - **Comprueba:** la firma, la caducidad y que la ruta quede dentro de `t/<tenant>/scorm/<packageId>/`.
  - **Bloquea:** listar carpetas y `..`.
  - **Cabeceras:**
    - tipo MIME por extensión y `X-Content-Type-Options: nosniff`;
    - `Referrer-Policy: no-referrer`;
    - nunca `Set-Cookie`;
    - sin CSP restrictiva;
    - `Content-Security-Policy: frame-ancestors 'self' <origen>` en `/p/`, y `frame-ancestors <origen>` en `/player/`.
  - **Caché del borde:**
    - clave `/_s/<tenant>/<packageId>/<ruta>`, sin token;
    - `frame-ancestors` se añade después de leer la caché.
- **CSP de la aplicación:** `frame-src` añade el origen de contenido (`SCORM_CONTENT_ORIGIN` del frontend).

### Errores
Códigos nuevos en `ErrorCode`, con claves `error.scorm.*` en es y en:

| Código | Estado | Cuándo |
|---|---|---|
| `SCORM_UNAVAILABLE` | 409 | falta `SCORM_CONTENT_BASE_URL` o la clave |
| `SCORM_NOT_READY` | 409 | el paquete del intento o el vigente no está `READY` |
| `SCORM_NOT_OPEN` | 409 | antes de la apertura, o guardar después del cierre |
| `SCORM_NO_ATTEMPTS_LEFT` | 409 | «Nuevo intento» sin intentos disponibles |
| `SCORM_STALE_COMMIT` | 409 | secuencia vieja; trae `{seq, cmi}` |
| `SCORM_ATTEMPT_FINISHED` | 409 | guardar en un intento terminado abierto en revisión |

Validación: `VALIDATION` (422) con `errors:[{field, reason}]`.

### Permisos
- Sin capacidades nuevas.
- **Configurar, paquete y borrar intentos:** `course:update`.
- **Informe y CSV:** `assignment:grade`, más `CourseGroups.visibleStudents`. Una persona no visible responde 404.
- **Jugar:** estudiante matriculado activo, sin `course:update` ni `assignment:grade`.
- **Personal:** juega en **vista previa**, sin guardar nada.
- **Escrituras:** toda escritura llama a `CourseView.requireWritable()` (409 `COURSE_READ_ONLY`).

### Integración
- **Calificador:** el tipo de columna es `SCORM`.
- **Calendario:** vencimiento de tipo `"SCORM"` en el cierre.
- **Respaldo:**
  - las tablas viajan;
  - el `.zip` viaja en un respaldo con archivos;
  - al restaurar, cada paquete con `.zip` vuelve a `PROCESSING`.
- **CSV:** UTF-8 con BOM, `;`, coma decimal y protección contra fórmulas (`shared/csv/CsvWriter`), como el calificador.

### Frontend
- Textos es/en con paridad; axe en cada pantalla propia (no en el contenido del paquete); 320 px en `mobile-reflow.spec.ts`.
- **Presupuesto de bundle:**
  - la ruta nueva, ≤ 300 KB;
  - `/tenant/courses/[id]` está en 321/322 KB y `/tenant/courses/[id]/learn` en 286/300 KB: **todo** lo de SCORM en esas páginas va con `React.lazy`/`dynamic`;
  - si aun así no cabe, se sube 1 KB en una línea comentada de `scripts/check-bundle.mjs` y se dice en el informe.
- **Lecciones de E2** (`…-decisiones.md`):
  - la pantalla del reproductor pide el lanzamiento **en cada montaje** (como `refetchOnMount: 'always'`), porque el token y el estado cambian;
  - las copias de `localStorage` (`scorm:*`) se borran al cerrar sesión, al confirmarse, al abrir un intento terminado o en revisión, y a las 24 h;
  - los paneles del personal se cargan aparte.

## Review Focus

1. **Un `.zip` que envuelve todo en una carpeta** (`MiCurso/imsmanifest.xml`, lo que hace «Comprimir» en Windows y macOS), a veces con `xml:base` en los recursos.
   - **Comportamiento esperado:** se acepta; los archivos quedan sin esa carpeta y las rutas de inicio funcionan.
   - **Pruebas:** Tarea 3 (`manifestAtRootOrInASingleRootFolder`, `edition4MinProgressMeasureAndXmlBase`) y Tarea 4 (`rootFolderIsStrippedOnExtraction`).
2. **Un paquete 1.2 que informa `lesson_status=completed` y `score.raw=85` sin `min` ni `max`**, con y sin `masteryscore`.
   - **Comportamiento esperado:**
     - sin `masteryscore`: completado, 0,85, intento terminado, 8,50 sobre 10;
     - con `masteryscore` 90: reprobado y el intento sigue abierto.
   - **Pruebas:** Tarea 6 (`rawWithoutRangeIsOverHundredIn12`, `masteryScoreTurnsCompletedIntoPassedOrFailed`), Tarea 7 (`completedWithRawWithoutRangeFinishesTheAttempt`) y Tarea 14 (e2e `una-12`).
3. **Cerrar la pestaña a mitad de un `commit` con un `suspend_data` grande** (cuerpo de más de 60 KiB).
   - **Comportamiento esperado:** no se usa `keepalive`; la copia de `localStorage` queda. En la siguiente visita se envía **antes** del `init`, y el módulo retoma con ella.
   - **Pruebas:** Tarea 7 (`suspendDataOf64KiBIsAcceptedAndOneByteMoreIs422`) y Tarea 12 (`largeBodySkipsKeepaliveAndKeepsTheLocalCopy`, `pendingCopyIsSentBeforeInitOnTheNextVisit`).
4. **Dos pestañas o dos dispositivos en el mismo intento.**
   - **Comportamiento esperado:** gana el `seq` mayor. La vieja recibe 409, recarga el módulo con el estado del servidor y avisa «Este contenido avanzó en otra ventana; se cargó el avance más reciente.»; nunca pisa en silencio.
   - **Pruebas:** Tarea 7 (`staleSeqIs409WithTheServerState`, `concurrentCommitsWithTheSameSeqOneWins`) y Tarea 12 (`staleCommitReloadsTheModuleWithServerStateAndWarns`).
5. **Un paquete malicioso o un origen ajeno:**
   - mensajes `postMessage` falsos desde otra ventana u otro origen;
   - escribir elementos que gestiona la plataforma (`cmi.core.total_time`, `cmi.learner_id`…);
   - un `scoId` de otro paquete;
   - otro sitio que incrusta `/player/<token>`.
   - **Comportamiento esperado:** se ignoran o se rechazan sin guardar nada, y el navegador no deja incrustar el contenido fuera del aula.
   - **Pruebas:** Tarea 7 (`lmsManagedElementsInACommitAreIgnored`, `scoOfAnotherPackageIs404`), Tarea 10 (`frameAncestorsComesFromTheSignedOrigin`, `ignoresMessagesFromAnotherOrigin`) y Tarea 12 (`ignoresMessagesNotFromThePlayerWindowOrOrigin`).

---

### Task 1: La nota entre intentos pasa a `grading`

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/grading/AttemptGrades.java`.
- Modify:
  - `quiz/internal/QuizGrades.java`: queda solo `rawPoints(...)`;
  - `quiz/internal/{AttemptService,AttemptViews,QuizGradeUpdates,QuizGradeQueries,QuizReportService,ManualGradingService,RegradeService}.java`: tipos e importaciones;
  - `grading/package-info.java`: el Javadoc menciona la función pura.
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/grading/AttemptGradesTest.java`, que **sustituye** a `quiz/internal/QuizGradesTest.java` (se borra).

**Interfaces:**
- Produces `public final class AttemptGrades`:
  - `public static final int SCALE = 7`;
  - `public enum Method { HIGHEST, AVERAGE, FIRST, LAST }`;
  - `public record Attempt(int number, BigDecimal rawPoints, BigDecimal rawMax)`;
  - `public static BigDecimal attemptGrade(BigDecimal rawPoints, BigDecimal rawMax, BigDecimal maxPoints)`;
  - `public static Optional<BigDecimal> grade(Method m, List<Attempt> graded, BigDecimal maxPoints)`.
  - Mismo cuerpo que hoy en `QuizGrades`; la columna `quiz_activity.grade_method` se lee con `AttemptGrades.Method.valueOf`.
- Consumes: nada.

- [ ] **Step 1: Write the failing test.** `AttemptGradesTest` con los cuatro casos de `QuizGradesTest`, con las mismas aserciones y los tipos nuevos:
  - `anAttemptIsItsPointsOverItsMaxScaledToTheQuiz`;
  - `eachMethod`;
  - `changingMaxPointsRescalesEveryMethod`;
  - `withoutGradedAttemptsThereIsNoGrade`.
- [ ] **Step 2: Run** `cd backend && ./mvnw -B -q test -Dtest=AttemptGradesTest` — Expected: FAIL (no compila: `AttemptGrades` no existe).
- [ ] **Step 3: Implement.** Mover el código y adaptar los siete archivos de `quiz`.
- [ ] **Step 4: Run** `./mvnw -B -q test -Dtest='AttemptGradesTest,Quiz*,*Quiz*,Attempt*,Regrade*,ModularityTest'` — Expected: PASS, **sin cambiar ninguna aserción de E2**.
- [ ] **Step 5: Commit** `refactor(notas): el método entre intentos pasa a grading como función pura compartida`

### Task 2: Esquema V57, módulo `scorm` y el ítem `SCORM`

**Files:**
- Create:
  - `backend/src/main/resources/db/migration/V57__scorm.sql`;
  - `backend/.../scorm/{package-info,ScormGradeChanged,ScormAttemptFinished}.java`;
  - `.../scorm/internal/{ScormBackupContributor,ScoreMethod,CompletionRule}.java`.
- Modify:
  - `material/ItemKind.java`: `SCORM`; `isActivity()` e `isGradable()` lo incluyen;
  - `material/ItemBlock.java`: `defaultFor(SCORM)` = `RESOURCES` (hoy las actividades caen en `ACTIVITIES`);
  - `material/internal/web/MaterialController.java:92`: rechaza `SCORM`;
  - `material/internal/MaterialViews.java:188` y el comentario de `material/internal/domain/CourseItem.java:76`;
  - `storage/AssetPurpose.java` (`SCORM_PACKAGE`, con su Javadoc);
  - `storage/internal/AssetTypePolicy.java`: `SCORM_PACKAGE` = `application/zip` y `application/x-zip-compressed`; nunca en línea;
  - `shared/error/ErrorCode.java`: los `SCORM_*` de Global Constraints;
  - `backend/src/main/resources/messages*.properties`.
- Test:
  - `.../scorm/internal/ScormSchemaTest.java`;
  - `RlsInvariantTest`, `BackupFlowTest`, `MigrationHeaderTest`, `MessageBundlesTest`, `ModularityTest`;
  - `material/.../MaterialControllerTest.java`, `storage/internal/AssetTypePolicyTest.java`.

**Interfaces:**
- Produces las tablas:
  - **`scorm_activity`:**
    - clave: `item_id` (PK, FK a `course_item` con cascade), `tenant_id`;
    - configuración: `open_at`, `close_at`, `max_attempts int` (NULL o 1–10, por defecto 1), `score_method`, `attempt_method`, `max_points numeric(6,2)` (`> 0 AND <= 1000`, por defecto 10.00), `completion`;
    - auditoría: `created_at`, `updated_at`;
    - CHECK `open_at < close_at`.
  - **`scorm_package`:**
    - identidad: `id`, `tenant_id`, `item_id` (FK a `scorm_activity`, cascade), `asset_id` (FK a `asset`, `ON DELETE SET NULL`);
    - lectura: `version` (`'1.2'|'2004'`, NULL mientras procesa), `status`, `failure_reason` (CHECK con la lista de motivos);
    - vigencia: `is_current bool`; índice único parcial `(item_id) WHERE is_current`;
    - tamaño: `title`, `unzipped_bytes bigint`, `file_count int`;
    - proceso: `claimed_at`, `created_by` (FK a `app_user`, `SET NULL`), `created_at`, `ready_at`, `superseded_at`;
    - CHECK `(status = 'FAILED') = (failure_reason IS NOT NULL)`.
  - **`scorm_sco`:**
    - identidad: `id`, `tenant_id`, `package_id` (cascade), `identifier`; único `(package_id, identifier)`;
    - árbol: `parent_id` (FK a `scorm_sco`, cascade) y `position`, en **preorden** (los padres antes que los hijos, para el orden del respaldo);
    - contenido: `title`, `kind` (`'SCO'|'ASSET'|'FOLDER'`), `href` y `parameters` (NULL ⇔ `FOLDER`);
    - umbrales: `mastery_score numeric(5,2)`, `completion_threshold numeric(5,4)`, `scaled_passing_score numeric(5,4)`, `launch_data text`.
  - **`scorm_attempt`:**
    - identidad: `id`, `tenant_id`, `item_id` (FK a `scorm_activity`, cascade), `user_id` (FK a `app_user`, cascade), `number`, `package_id` (FK sin cascade);
    - tiempos: `started_at`, `last_activity_at`, `finished_at`, `last_launch_at`;
    - único `(item_id, user_id, number)`; índice único parcial `(item_id, user_id) WHERE finished_at IS NULL`.
  - **`scorm_track`:**
    - identidad: `id`, `tenant_id`, `attempt_id` (cascade), `sco_id` (FK sin cascade); único `(attempt_id, sco_id)`;
    - estado: `completion` (`'COMPLETED'|'INCOMPLETE'|'NOT_ATTEMPTED'|'UNKNOWN'`), `success` (`'PASSED'|'FAILED'|'UNKNOWN'`);
    - puntaje: `score_raw`, `score_min`, `score_max` (`numeric(12,4)`), `score_scaled numeric(8,7)` (el informado), `score numeric(8,7)` (0–1 normalizado o NULL);
    - tiempo: `total_seconds bigint`, `session_seconds bigint`;
    - datos: `cmi jsonb` (CHECK `octet_length(cmi::text) <= 262144`), `seq int`, `started_at`, `updated_at`.
- Restricciones de `course_item` (`course_item_kind_check`, `course_item_kind_ck`) y `asset_purpose_check`: se reconstruyen con `SCORM` y `SCORM_PACKAGE`, como en V56.
- Produces `ScormBackupContributor.getOrder()` = 77, después de `quiz` (76) y antes de `gradebook` (80). Tablas: `scorm_activity` (`t.item_id`), `scorm_package` (`t.created_at, t.id`), `scorm_sco` (`t.package_id, t.position`), `scorm_attempt` (`t.id`) y `scorm_track` (`t.id`).
- Produces los enums `ScoreMethod { AVERAGE, HIGHEST, SUM, COMPLETED_SCOS }` y `CompletionRule { ALL_SCOS, FIRST_LAUNCH }`, y los dos records de eventos de Global Constraints.

- [ ] **Step 1: Write the failing tests.**
  - `ScormSchemaTest`:
    - `theNewTablesHaveForcedRls`;
    - `onlyOneCurrentPackagePerActivity`;
    - `onlyOneUnfinishedAttemptPerPerson`;
    - `failedNeedsAReasonAndOnlyFailedHasOne`;
    - `courseItemAcceptsScormAndAssetAcceptsScormPackage`;
    - `scormIsAGradableActivityThatDefaultsToResources`.
  - `RlsInvariantTest.EXPECTED` con las 5 tablas.
  - `BackupFlowTest.scormTravelsWithTheBackup`: ida y vuelta de una actividad con paquete, árbol de dos niveles, intento y seguimiento.
  - `MaterialControllerTest`: crear un `SCORM` por la ruta genérica → 422.
  - `AssetTypePolicyTest`: `SCORM_PACKAGE` solo admite zip y nunca es `inline`.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='ScormSchemaTest,RlsInvariantTest,BackupFlowTest,MigrationHeaderTest,MessageBundlesTest,ModularityTest,MaterialControllerTest,AssetTypePolicyTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(scorm): esquema V57, módulo scorm, ítem SCORM y propósito SCORM_PACKAGE`

### Task 3: Leer el paquete: `.zip` y manifiesto (funciones puras)

**Files:**
- Create: `backend/.../scorm/internal/pkg/{ScormVersion,ScoKind,ManifestNode,Manifest,ManifestParser,ZipLimits,ZipItem,ZipReport,ZipInspector,PackageFailure,LaunchPaths}.java`.
- Modify: `backend/pom.xml`: `org.apache.commons:commons-compress` 1.28.0 (★ decisión 7).
- Test:
  - `.../scorm/internal/pkg/{ManifestParserTest,ZipInspectorTest,LaunchPathsTest}.java`;
  - `backend/src/test/java/cloud/aulasvirtuales/lms/scorm/ScormTestZips.java`;
  - paquetes de prueba en `backend/src/test/resources/scorm/`.

**Paquetes de prueba** (propios, mínimos; cada `.html` es una página con un `<title>`):

| Carpeta | Contenido |
|---|---|
| `una-12/` | `schemaversion` `1.2`. Ítem `I1` → recurso `R1` `adlcp:scormtype="sco"` `href="index.html"`; `adlcp:masteryscore` 80; `adlcp:datafromlms` `modo=a`. |
| `una-12-sin-maestria/` | Igual que `una-12`, sin `masteryscore`. |
| `varios-12-anidado/` | 1.2, sin `masteryscore`. Ítem «Unidad 1» sin `identifierref` (carpeta), con `I1` (sco `u1/a.html?x=1`) e `I2` (sco `u1/b.html`, `parameters="?p=2"`); `I3` es `asset` `glosario.html`. |
| `dos-2004-3a/` | `2004 3rd Edition`, espacio de nombres `adlcp_v1p3`. `I1` sco `m1/index.html` con `<adlcp:completionThreshold>0.8</adlcp:completionThreshold>`; `I2` sco `m2/index.html` con `imsss:primaryObjective satisfiedByMeasure="true"` e `imsss:minNormalizedMeasure` 0.7. |
| `dos-2004-4a/` | `2004 4th Edition`, `<adlcp:completionThreshold completedByMeasure="true" minProgressMeasure="0.6"/>`; `xml:base="contenido/"` en `<resources>` y `xml:base="m1/"` en el recurso de `I1`. |
| `carpeta-raiz-2004/` | `dos-2004-3a` entero dentro de `MiCurso/`. |
| `sin-version/` | Sin `schemaversion` ni espacios de nombres ADL; un recurso sco. |
| `aicc/` | `curso.crs`, `curso.au` y `curso.des`, sin manifiesto. |
| `dos-organizaciones-12/` | Dos `<organization>`; `organizations@default` apunta a la segunda. |

- `ScormTestZips`:
  - `Path zip(String folder)` comprime una carpeta;
  - `Path crafted(List<Crafted> entries)`, con `Crafted(String name, byte[] content, boolean symlink)`, usa `ZipArchiveOutputStream` y `setUnixMode(0120777)` para los enlaces.

**Interfaces:**
- Tipos de la lectura:
  - `enum ScormVersion { V12("1.2"), V2004("2004"); String code(); }`;
  - `enum ScoKind { SCO, ASSET, FOLDER }`;
  - `record ManifestNode(String identifier, String parentIdentifier, int position, String title, ScoKind kind, String href, String parameters, BigDecimal masteryScore, BigDecimal completionThreshold, BigDecimal scaledPassingScore, String launchData)`:
    - `href` ya resuelto con `xml:base` y relativo a la raíz del paquete (sin la carpeta raíz);
    - `position` en preorden;
  - `record Manifest(ScormVersion version, String title, List<ManifestNode> nodes)`.
- Errores: `final class PackageFailure extends Exception` con `Reason reason()`. `enum Reason { NOT_ZIP, TOO_LARGE, TOO_MANY_FILES, UNSAFE_PATH, NO_MANIFEST, BAD_MANIFEST, NO_LAUNCH, UNSUPPORTED, QUOTA, STORAGE; String code(); }`, donde `code()` es el de Global Constraints (`not-zip`…).
- Inspección del `.zip`:
  - `record ZipLimits(int maxEntries, long maxUnzippedBytes, int maxRatio, long ratioFloorBytes)`, con `DEFAULT = (20_000, 2_147_483_648L, 200, 1_048_576L)`;
  - `record ZipItem(String zipName, String path, long size, long compressedSize)`: `path` va normalizado (`\` → `/`) y sin la carpeta raíz;
  - `record ZipReport(String rootPrefix, List<ZipItem> files, long declaredUnzippedBytes)`;
  - `static ZipReport ZipInspector.inspect(Path zip, ZipLimits limits) throws PackageFailure`. Lee **el directorio central** con `org.apache.commons.compress.archivers.zip.ZipFile`: entradas, `isUnixSymlink()` y ZIP64. Las carpetas se omiten.
    - **Orden de comprobación:** `not-zip` → `too-many-files` → `unsafe-path` (absolutas, `C:`, `..`, `.`, enlaces, controles, duplicados tras normalizar) → `too-large` (Σ declarado; relación > 200:1 en una entrada de más de `ratioFloorBytes`; ★ decisión 8) → manifiesto (`imsmanifest.xml` en la raíz, o en la única carpeta raíz; si no lo hay, `unsupported` si hay `.crs`/`.au`; si no, `no-manifest`).
- Manifiesto: `static Manifest ManifestParser.parse(InputStream xml, Set<String> files) throws PackageFailure`:
  - StAX con `SUPPORT_DTD=false`, `IS_SUPPORTING_EXTERNAL_ENTITIES=false` y `ACCESS_EXTERNAL_DTD=""`, como `MoodleXmlParser`; un `DOCTYPE` → `bad-manifest`;
  - toma la organización por defecto (o la primera);
  - el tipo es `adlcp:scormtype` (1.2) o `adlcp:scormType` (2004); sin recurso → `FOLDER`;
  - un `href` absoluto (`http:`…) o que no está en `files` deja el nodo como `ASSET` sin inicio; sin ningún `SCO`/`ASSET` con inicio → `no-launch`;
  - la versión sale de `schemaversion` (`1.2` → 1.2; `CAM 1.3`, `2004 …` → 2004) o de los espacios de nombres `adlcp_rootv1p2` / `adlcp_v1p3`; si no, 1.2.
- Rutas de inicio:
  - `static String LaunchPaths.join(String href, String parameters)`, según IMS: quita `?`/`&` iniciales de `parameters`; con `#` va tal cual; usa `&` si `href` ya trae `?`;
  - `static Optional<String> LaunchPaths.resolve(String... parts)`: une `xml:base` y `href` y resuelve `./`; vacío si sale de la raíz.

- [ ] **Step 1: Write the failing tests.**
  - `ManifestParserTest`:
    - `oneSco12WithMasteryAndLaunchData` (80, `modo=a`);
    - `nestedOrganization12KeepsPreorderAndFolders`: posiciones 0–3; el padre de `I1` es la carpeta; inicios `u1/a.html?x=1` y `u1/b.html?p=2`; `I3` es `ASSET`;
    - `edition3CompletionThresholdAndMinNormalizedMeasure` (0.8 y 0.7);
    - `edition4MinProgressMeasureAndXmlBase` (0.6; `href` `contenido/m1/index.html`; Review Focus 1);
    - `unknownVersionFallsBackTo12`;
    - `defaultOrganizationWins`;
    - `doctypeAndExternalEntitiesAreRefused` (`bad-manifest`, sin red);
    - `brokenXmlIsBadManifest`;
    - `noLaunchableResourceIsNoLaunch`.
  - `ZipInspectorTest`:
    - `parentSegmentsAreUnsafe`, `absolutePathsAreUnsafe` (`/etc/x`, `C:/x`), `symlinksAreUnsafe`, `controlCharactersAreUnsafe`, `duplicateNamesAreUnsafe`;
    - `backslashesAreSeparators` (`m1\index.html` → `m1/index.html`);
    - `compressionBombIsTooLarge` (10 MiB de ceros);
    - `smallHighlyCompressibleFileIsAccepted` (512 KiB de ceros);
    - `moreThan20000EntriesIsTooManyFiles` y `exactly20000IsAccepted`;
    - `overTheUnzippedLimitIsTooLarge` (con `ZipLimits(20_000, 1024, 200, 1_048_576)` y un archivo de 2 KiB);
    - `notAZipIsNotZip`;
    - `manifestAtRootOrInASingleRootFolder` (`rootPrefix` = `MiCurso/`; Review Focus 1);
    - `manifestDeeperThanOneFolderIsNoManifest`;
    - `aiccWithoutManifestIsUnsupported`.
  - `LaunchPathsTest`:
    - `joinsParametersPerIms` (`a.html`+`?p=1` → `a.html?p=1`; `a.html?x=1`+`?p=2` → `a.html?x=1&p=2`; `a.html`+`#f` → `a.html#f`; `a.html`+`p=1` → `a.html?p=1`);
    - `resolvesXmlBaseAndDotSegments`;
    - `rejectsEscapingTheRoot`.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='ManifestParserTest,ZipInspectorTest,LaunchPathsTest'` — Expected: FAIL.
- [ ] **Step 3: Implement** sin Spring y sin base de datos.
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(scorm): leer el paquete: validación del zip y manifiesto 1.2/2004`

### Task 4: Procesar, reemplazar, barrer y restaurar paquetes

**Files:**
- Create:
  - `backend/.../scorm/internal/{ScormProperties,PackageStore,PackageProcessor,ScormJobs,ScormScheduler,ScormFileUsage,ScormRestoreListener,ScormItemCleanup,ScormMime}.java`;
  - `backend/.../material/ExtraFileUsage.java`;
  - `backend/.../shared/backup/TenantRestored.java`.
- Modify:
  - `storage/ObjectStorage.java` y `storage/internal/S3ObjectStorage.java` (listar por prefijo y borrar en lote), más `src/test/.../support/InMemoryObjectStorage.java`;
  - `material/internal/QuotaService.java`: `SCORM_PACKAGE` en `FILE_QUOTA_PURPOSES` y se suma `ExtraFileUsage`;
  - `backup/internal/BackupService.java`: `doRestore` publica `TenantRestored` tras `engine.restore`;
  - `application.yml`, `application-dev.yml` y `src/test/resources/application-test.yml` (`app.scorm.*`).
- Test:
  - `.../scorm/internal/{PackageProcessorTest,ScormSweepTest,ScormRestoreTest,ScormQuotaTest,ScormMimeTest}.java`;
  - `storage/internal/S3ObjectStorageTest.java` (casos nuevos).

**Interfaces:**
- Produces en `ObjectStorage`:
  - `List<String> listKeys(String prefix)`: todas las claves, siguiendo `ContinuationToken`;
  - `void deleteAll(Collection<String> keys)`: `DeleteObjects` de a 1000; un error se propaga.
- Produces `public interface ExtraFileUsage { long bytesInUse(); }` en `material`, sumado al uso de archivos de `QuotaView`.
- Produces `public record TenantRestored(UUID tenantId, Instant at)` en `shared.backup`.
- Produces `@ConfigurationProperties("app.scorm") record ScormProperties(String contentBaseUrl, String signingKey, Duration tokenTtl, Duration processDelay, Duration sweepDelay, Duration sweepMinAge, Path workDir)`:
  - valores por defecto: `""`, `""`, `PT6H`, `PT5S`, `PT6H`, `PT24H` y `java.io.tmpdir`;
  - `boolean available()`: base y clave no vacías;
  - `String contentOrigin()`;
  - la base admite una ruta (en `dev` es `http://localhost:8080/api/dev/scorm`);
  - `toString` oculta la clave.
  - En YAML: `SCORM_CONTENT_BASE_URL`, `SCORM_SIGNING_KEY`, `SCORM_TOKEN_TTL`. En `application-dev.yml` y en el de pruebas, la base de `dev` y una clave fija de desarrollo.
- Produces `PackageStore`:
  - `record PackageRow(UUID id, UUID itemId, UUID assetId, ScormVersion version, String status, String failureReason, boolean current, String title, long unzippedBytes, int fileCount, Instant createdAt, Instant readyAt, Instant supersededAt)`;
  - `record ScoRow(UUID id, UUID packageId, String identifier, UUID parentId, int position, String title, ScoKind kind, String href, String parameters, BigDecimal masteryScore, BigDecimal completionThreshold, BigDecimal scaledPassingScore, String launchData)`;
  - `UUID insertProcessing(UUID itemId, UUID assetId, boolean current, UUID createdBy)`;
  - `Optional<UUID> claimNext(Instant now, Duration lease)`: `FOR UPDATE SKIP LOCKED`; la concesión dura 30 min;
  - `void markExtracting(UUID id, long declaredBytes)`;
  - `void markReady(UUID id, Manifest m, long unzippedBytes, int fileCount, Instant now)`: escribe los módulos; si era un reemplazo, lo hace vigente y pone `superseded_at` al anterior, en una transacción;
  - `void markFailed(UUID id, PackageFailure.Reason r)` y `void markUnavailable(UUID id)`;
  - `Optional<PackageRow> current(UUID itemId)`, `Optional<PackageRow> pendingReplacement(UUID itemId)` y `Optional<PackageRow> find(UUID id)`;
  - `List<ScoRow> scos(UUID packageId)` (en preorden);
  - `List<PackageRow> sweepable(Instant olderThan)`: no vigentes, sin intentos y con `superseded_at` (o `created_at` si falló) anterior a `olderThan`;
  - `void delete(UUID id)`;
  - `int requeueAll()`: los `READY`, `PROCESSING` y `UNAVAILABLE` con `asset_id` → `PROCESSING`, sin concesión;
  - `long unzippedBytesInUse()`: Σ `unzipped_bytes` de `READY` y `PROCESSING`.
- Produces `PackageProcessor.process(UUID packageId)`, en este orden:
  1. Copia el `.zip` a un temporal en `workDir` con `Assets.open(assetId)`. Si el objeto falta (`MissingObjectException`) → `markUnavailable`.
  2. `ZipInspector.inspect`.
  3. `ManifestParser.parse` con la entrada del manifiesto y el conjunto de rutas.
  4. Cuota: si `declarado > fileBytesLimit − fileBytesUsed` (`Materials.quota()`) → `QUOTA`.
  5. `markExtracting`.
  6. Escribe cada archivo con `putStream(t/<tenant>/scorm/<id>/<path>, ScormMime.typeOf(path), …, size)`. Cuenta los bytes reales: si una entrada pasa de su tamaño declarado → `TOO_LARGE`.
  7. `markReady`.
  - Un `PackageFailure`, o un fallo del almacén (`STORAGE`), borra lo escrito (`deleteAll(listKeys(prefijo))`) y marca `FAILED`.
  - El temporal se borra siempre. El `.zip` se conserva.
- Produces `ScormJobs`:
  - `int processPending(Instant now)`: reclama y procesa de uno en uno hasta que no queda ninguno;
  - `int sweep(Instant now)`: R2 del prefijo, `Assets.delete` del `.zip` y la fila.
- Produces `ScormScheduler`, por institución como `QuizScheduler`; respeta `app.scheduling.enabled`.
  - `app.scorm.process-delay` (`PT5S`) e `initial-delay` (`PT30S`).
  - `app.scorm.sweep-delay` (`PT6H`) y `sweep-initial-delay` (`PT15M`).
- Produces los oyentes:
  - `ScormFileUsage implements ExtraFileUsage` → `unzippedBytesInUse()`;
  - `ScormRestoreListener` (`@EventListener TenantRestored`) → `requeueAll()`;
  - `ScormItemCleanup` (`ItemDeleting`, `kind == SCORM`): `Assets.delete` de cada `.zip`; los prefijos de R2 se borran **tras el commit**; la cascada quita las filas.
- Produces `static String ScormMime.typeOf(String path)` por extensión, en minúsculas; desconocida → `application/octet-stream`.
  - `html`/`htm` → `text/html; charset=utf-8`; `js`/`mjs` → `text/javascript`; `css` → `text/css`; `json`; `xml`/`xsd` → `application/xml`; `svg` → `image/svg+xml`.
  - `png`, `jpg`/`jpeg`, `gif`, `webp`, `ico`; `mp4`, `webm`; `mp3` → `audio/mpeg`, `m4a` → `audio/mp4`, `wav`, `ogg`.
  - `woff`, `woff2`, `ttf`, `otf`; `pdf`; `txt`; `vtt` → `text/vtt`; `swf` → `application/x-shockwave-flash`; `wasm` → `application/wasm`.
  - El mismo vector vive en la prueba del Worker (Tarea 10).

- [ ] **Step 1: Write the failing tests.** Las filas de actividad, paquete y asset `READY` se insertan con JDBC; los bytes van a `InMemoryObjectStorage`.
  - `PackageProcessorTest`:
    - `extractsEveryFileUnderThePackagePrefixAndMarksReady` (`una-12`: claves, versión 1.2, un módulo, `file_count`, bytes; el asset `.zip` sigue `READY`);
    - `rootFolderIsStrippedOnExtraction` (`carpeta-raiz-2004` → `…/scorm/<id>/m1/index.html`; Review Focus 1);
    - `failureDeletesPartialFilesAndKeepsTheReason` (`unsafe-path`; 0 objetos bajo el prefijo);
    - `quotaIsCheckedBeforeExtracting` (`quota`; nada escrito);
    - `storageFailureIsStorage`;
    - `missingZipLeavesThePackageUnavailable`;
    - `tempFileIsAlwaysDeleted` (`workDir` vacío tras el éxito y tras el fallo);
    - `replacementBecomesCurrentOnlyWhenReady`;
    - `twoClaimsNeverTakeTheSamePackage`.
  - `ScormSweepTest`:
    - `sweepsSupersededPackagesWithoutAttempts` (R2, asset y filas);
    - `neverSweepsAPackageWithAttempts`;
    - `neverSweepsTheCurrentOne`;
    - `waitsTheMinimumAge`;
    - `deletingTheItemRemovesPackagesFilesAndZipAfterCommit`.
  - `ScormRestoreTest`:
    - `restoreWithFilesReprocessesIntoTheNewPrefix` (respaldo con archivos, restaurar en otra institución, `processPending` → `READY` bajo `t/<nueva>/scorm/`);
    - `restoreWithoutFilesLeavesThePackageUnavailable`.
  - `ScormQuotaTest`: `zipAndUnzippedBytesBothCount` (`Materials.quota().fileBytesUsed()`).
  - `ScormMimeTest`: `vectorSharedWithTheWorker`.
  - `S3ObjectStorageTest`: `listKeysFollowsContinuationTokens` y `deleteAllSendsBatchesOf1000` (2500 claves → 3 llamadas).
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='PackageProcessorTest,ScormSweepTest,ScormRestoreTest,ScormQuotaTest,ScormMimeTest,S3ObjectStorageTest,BackupFlowTest,ModularityTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(scorm): procesar el paquete en segundo plano, reemplazo, barrido, cuota y restauración`

### Task 5: Crear y configurar la actividad, y subir o reemplazar el paquete

**Files:**
- Create:
  - `backend/.../scorm/internal/{ScormAccess,ScormRules,ScormActivityStore,ScormService,ScormUploadService,ScormViews}.java`;
  - `.../scorm/internal/web/{ScormController,ScormAvailabilityController}.java`.
- Test:
  - `.../scorm/internal/web/ScormControllerTest.java`;
  - `.../scorm/internal/ScormRulesTest.java`;
  - `backend/src/test/java/cloud/aulasvirtuales/lms/scorm/ScormFixtures.java` (crea una actividad con un paquete `READY` procesando una carpeta de prueba; la usan las Tareas 7 a 9).

**Interfaces:**
- Produces `ScormAccess`, única fuente de las reglas de permisos del módulo, como `QuizAccess`:
  - `Ctx requireEdit(UUID courseId)`, `Staff requireStaff(UUID courseId)`, `Ctx requireGrade(UUID courseId)` y `Ctx requireLearner(UUID courseId)`;
  - `boolean canSeeStudent(UUID viewer, UUID courseId, UUID studentId)`;
  - `Set<UUID> visibleStudents(UUID viewer, UUID courseId, Collection<UUID> userIds)`;
  - `Set<UUID> inGroup(UUID courseId, Set<UUID> visible, UUID group)`.
- Produces `ScormRules`, puro:
  - `enum Window { NOT_OPEN, OPEN, CLOSED }`;
  - `Window window(Instant openAt, Instant closeAt, Instant now)`;
  - `boolean canStartAnother(Integer maxAttempts, int used)`.
- Produces `ScormActivityStore.Config(UUID itemId, UUID courseId, Instant openAt, Instant closeAt, Integer maxAttempts, ScoreMethod scoreMethod, AttemptGrades.Method attemptMethod, BigDecimal maxPoints, CompletionRule completion)`, con `find(UUID itemId)`, `insert(...)` y `update(...)`.
- Produces los endpoints:
  - **`GET /api/tenant/scorm/availability`** → `{available}`, para cualquier usuario de la institución.
  - En `/api/tenant/courses/{courseId}/scorm`:
    - **`POST /sections/{sectionId}`** `{title, block?}` (`course:update`, escritura):
      - si no está disponible → 409 `SCORM_UNAVAILABLE`;
      - crea el ítem en borrador con `Materials.createActivityItem(..., ItemKind.SCORM, block)`, con `RESOURCES` por defecto, y la fila `scorm_activity` en la misma transacción → 201 `{itemId}`.
    - **`GET /{itemId}`** (personal) → `{itemId, title, available, settings:{openAt, closeAt, maxAttempts, scoreMethod, attemptMethod, maxPoints, completion}, current: PackageView?, replacement: PackageView?, attemptsCount}`:
      - `PackageView` = `{id, status, failureReason, version, title, unzippedBytes, fileCount, createdAt, readyAt, toc:[TocNode]}`;
      - `TocNode` = `{id, parentId, title, kind, position}`.
    - **`PATCH /{itemId}`**: «ausente = sin cambio, `null` = borrar», como en E2 (decisión 15). Valida según Global Constraints y renombra con `Materials.renameActivityItem(..., ItemKind.SCORM)`.
    - **`POST /{itemId}/package/upload`** `{filename, contentType, sizeBytes}`:
      - exige `.zip` y `Materials.checkFileUpload(sizeBytes)`;
      - pide el ticket `SCORM_PACKAGE` `PRIVATE` → `UploadTicket`.
    - **`POST /{itemId}/package/{assetId}/complete`**: solo el dueño de un asset `SCORM_PACKAGE`; si no, 404 (como `AssignmentUploadService.complete`). Llama a `Assets.complete` y crea el paquete `PROCESSING`:
      - es vigente si la actividad no tiene un `READY` vigente (un vigente `FAILED` sin intentos se borra);
      - si ya hay uno vigente, es un reemplazo;
      - con un reemplazo `PROCESSING` → 409 `CONFLICT` `reason=processing`;
      - un reemplazo `FAILED` anterior se descarta (fila y `.zip`);
      - devuelve el `PackageView`.

- [ ] **Step 1: Write the failing tests.**
  - `ScormRulesTest`: la ventana con y sin fechas; `null` = ilimitados; 1 de 1 usado → no.
  - `ScormControllerTest`:
    - `createLeavesADraftInResourcesByDefault`;
    - `defaultsAre` (1, `AVERAGE`, `HIGHEST`, 10.00, `ALL_SCOS`);
    - `createIsRefusedWhenContentIsNotConfigured` (con `@TestPropertySource` sin base: 409 `SCORM_UNAVAILABLE` y `availability` = `false`);
    - `patchValidates` (`maxAttempts` 0 y 11, `maxPoints` 0 y 1000.01, apertura ≥ cierre → 422 con su `field`);
    - `absentKeepsNullClears`;
    - `uploadOnlyAcceptsZip` (`.pdf` → 422 `ASSET_INVALID`);
    - `uploadRespectsTheInstitutionMaxPerFile` (`UPLOAD_TOO_LARGE`);
    - `completeCreatesAProcessingCurrentPackage`;
    - `secondUploadIsAReplacementUntilReady`;
    - `uploadWhileAReplacementIsProcessingIs409`;
    - `failedReplacementIsDiscardedByTheNextUpload`;
    - `otherPersonsAssetIs404`;
    - `studentGets404OnStaffView`;
    - `readOnlyCourseIs409`.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='ScormRulesTest,ScormControllerTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(scorm): crear y configurar la actividad, subir y reemplazar el paquete`

### Task 6: Normalización CMI y nota (funciones puras)

**Files:**
- Create: `backend/.../scorm/internal/track/{ScoCompletion,ScoSuccess,Thresholds,Normalized,LaunchMode,LaunchContext,CmiNormalizer,CmiTime,LmsElements,ScoResult,AttemptTracks,ScormScoring}.java`.
- Test: `.../scorm/internal/track/{CmiNormalizerTest,CmiTimeTest,LmsElementsTest,ScormScoringTest}.java`.

**Interfaces:**
- Tipos:
  - `enum ScoCompletion { COMPLETED, INCOMPLETE, NOT_ATTEMPTED, UNKNOWN }` y `enum ScoSuccess { PASSED, FAILED, UNKNOWN }`;
  - `record Thresholds(BigDecimal masteryScore, BigDecimal completionThreshold, BigDecimal scaledPassingScore)`;
  - `record Normalized(ScoCompletion completion, ScoSuccess success, BigDecimal raw, BigDecimal min, BigDecimal max, BigDecimal scaled, BigDecimal score, long sessionSeconds, String exit)`, con `boolean done()` = `COMPLETED` o `PASSED`;
  - `enum LaunchMode { NORMAL, REVIEW, PREVIEW }`;
  - `record LaunchContext(String learnerId, String learnerName, LaunchMode mode, long totalSeconds, String launchData)`.
- Produces `static Normalized CmiNormalizer.normalize(ScormVersion v, Map<String,String> cmi, Thresholds t)`. Algoritmo:

  ```
  1.2:  s = cmi.core.lesson_status; raw/min/max = cmi.core.score.{raw,min,max}
        si masteryScore ≠ null y raw ≠ null y s ∉ {passed, failed}: s = raw ≥ masteryScore ? "passed" : "failed"
        completion = s ∈ {completed, passed} → COMPLETED; s ∈ {incomplete, browsed} → INCOMPLETE;
                     s ∈ {"", "not attempted"} → NOT_ATTEMPTED; failed → UNKNOWN
        success    = passed → PASSED; failed → FAILED; resto → UNKNOWN
        sesión = cmi.core.session_time; exit = cmi.core.exit
  2004: completion = cmi.completion_status (completed/incomplete/not attempted/unknown)
        si completionThreshold ≠ null y cmi.progress_measure ≠ null: completion = pm ≥ umbral ? COMPLETED : INCOMPLETE
        success = cmi.success_status (passed/failed/unknown)
        si scaledPassingScore ≠ null y cmi.score.scaled ≠ null: success = scaled ≥ umbral ? PASSED : FAILED
        sesión = cmi.session_time; exit = cmi.exit
  score = scaled (solo 2004) si existe; si no, raw ≠ null ? (raw − (min ?? 0)) / ((max ?? 100) − (min ?? 0)) : null
          (con max ≤ min → null); se acota a [0, 1] con 7 decimales HALF_UP
  números ilegibles = ausentes
  ```

- Produces `static Map<String,String> CmiNormalizer.launchCmi(ScormVersion v, Map<String,String> stored, Thresholds t, LaunchContext ctx)`: lo guardado, más lo que gestiona la plataforma.
  - **1.2:** `cmi.core.student_id`, `cmi.core.student_name`, `cmi.core.lesson_mode` (`normal`/`review`/`browse`), `cmi.core.credit` (`credit`, o `no-credit` en revisión y vista previa), `cmi.core.entry`, `cmi.core.total_time`, `cmi.student_data.mastery_score` y `cmi.launch_data`.
  - **2004:** `cmi.learner_id`, `cmi.learner_name`, `cmi.mode`, `cmi.credit`, `cmi.entry`, `cmi.total_time`, `cmi.completion_threshold`, `cmi.scaled_passing_score` y `cmi.launch_data`.
  - **`entry`:**
    - `ab-initio` si no hay nada guardado;
    - `resume` si el último `exit` fue `suspend`, o si fue vacío y hay `suspend_data` o ubicación;
    - si no, vacío.
- Produces `CmiTime`:
  - `static long parse(ScormVersion v, String value)`: 1.2 `HHHH:MM:SS(.SS)`, 2004 ISO 8601 `P[nD]T[nH][nM][n(.n)S]`; segundos truncados; −1 si es ilegible;
  - `static String format(ScormVersion v, long seconds)`.
- Produces `static Map<String,String> LmsElements.accepted(ScormVersion v, Map<String,String> changes)`. Descarta:
  - los nombres que no cumplen `^cmi\.[A-Za-z0-9_.]{1,250}$`;
  - los gestionados por la plataforma (los de `launchCmi`, más `cmi.core.total_time` y `cmi.total_time`).
- Produces `ScormScoring`:
  - `record ScoResult(boolean done, BigDecimal score)`: uno por cada `SCO` del paquete del intento; sin registro = `(false, null)`;
  - `record AttemptTracks(int number, List<ScoResult> scos)`;
  - `static boolean finished(List<ScoResult> scos)`: todos `done`; una lista vacía (paquete sin SCO) es `true` (★ decisión 4);
  - `static Optional<BigDecimal> grade(ScoreMethod sm, AttemptGrades.Method am, BigDecimal maxPoints, List<AttemptTracks> attempts)`: aplica `attemptFraction` a cada intento y, sobre los que tienen nota, `AttemptGrades.grade(am, [Attempt(number, fraction, 1)], maxPoints)`;
  - `static Optional<BigDecimal> attemptFraction(ScoreMethod m, List<ScoResult> scos)`:

  ```
  conPuntaje = scos con score ≠ null;  n = scos.size()
  COMPLETED_SCOS: n == 0 ? 1 : (#done / n)
  si conPuntaje vacío: finished(scos) ? 1 : vacío
  AVERAGE: Σ conPuntaje / |conPuntaje|
  HIGHEST: max(conPuntaje)
  SUM:     Σ conPuntaje / n
  (escala 7, HALF_UP)
  ```

- [ ] **Step 1: Write the failing tests.**
  - `CmiNormalizerTest`:
    - `lessonStatus12MapsToCompletionAndSuccess` (cada valor);
    - `rawWithoutRangeIsOverHundredIn12` (85 → 0.85, `COMPLETED`; Review Focus 2);
    - `masteryScoreTurnsCompletedIntoPassedOrFailed` (80: 85 → `PASSED` y hecho; 90 → `FAILED`, no hecho; Review Focus 2);
    - `scaledWinsIn2004AndIsClamped` (1.4 → 1; −0.2 → 0);
    - `rawWithRangeIsRescaled` (15 entre 10 y 20 → 0.5);
    - `emptyRangeHasNoScore`;
    - `progressMeasureDecidesCompletionWithThreshold` (umbral 0.8, `completed` con 0.79 → `INCOMPLETE`);
    - `scaledPassingScoreDecidesSuccess`;
    - `launchCmiResumesWhenSuspendedOrWithData`;
    - `launchCmiIsBrowseAndNoCreditInPreview` y `reviewIsReviewAndNoCredit`;
    - `lmsManagedElementsCarryTotalTimeAndThresholds` (1.2 `0001:30:05`, 2004 `PT1H30M5S`, `80`, `0.8`).
  - `CmiTimeTest`: `0001:30:05.5` → 5405; `PT1H30M5.5S` → 5405; `P1DT1H` → 90000; basura → −1; ida y vuelta de `format`.
  - `LmsElementsTest`:
    - `lmsManagedElementsAreIgnored` (`cmi.core.total_time`, `cmi.core.student_id`, `cmi.learner_id`, `cmi.mode`, `cmi.credit`, `cmi.entry`, `cmi.launch_data`, `cmi.completion_threshold`; Review Focus 5);
    - `invalidNamesAreIgnored`.
  - `ScormScoringTest`:
    - `averageOfScosThatReportedAScore` (0.5, 0.9 y uno sin puntaje → 0.7);
    - `highestOfReportedScores`;
    - `sumOverTrackedScos` (0.5 + 0.9 sobre 3 → 0.4666667);
    - `completedScosOverTracked` (2 de 3 → 0.6666667);
    - `noScoreButAllDoneIsTheMaximum` (`AVERAGE`, `HIGHEST`, `SUM` → 1);
    - `noScoreAndNotAllDoneHasNoGrade`;
    - `completedScosAlwaysHasAGrade` (0 hechos → 0);
    - `failedIsNotDone`;
    - `betweenAttemptsUsesAttemptGrades` (los cuatro métodos; un intento sin nota no cuenta; `maxPoints` 20 reescala);
    - `assetOnlyPackageIsFinishedAndWorthTheMaximum`.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='CmiNormalizerTest,CmiTimeTest,LmsElementsTest,ScormScoringTest'` — Expected: FAIL.
- [ ] **Step 3: Implement** sin Spring y con `BigDecimal`.
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(scorm): normalización 1.2/2004 y nota por intento y entre intentos`

### Task 7: Contenido firmado, lanzamiento y seguimiento

**Files:**
- Create:
  - `backend/.../scorm/internal/{ContentTokens,AulaOrigin,ScormAttemptStore,TrackStore,LaunchService,TrackService,ScormGradeUpdates}.java`;
  - `.../scorm/internal/web/{LaunchController,TrackController}.java`.
- Test:
  - `.../scorm/internal/{ContentTokensTest,AulaOriginTest,TrackConcurrencyTest,ScormReplacementTest}.java`;
  - `.../scorm/internal/web/{LaunchControllerTest,TrackControllerTest}.java`.

**Interfaces:**
- Produces `ContentTokens`, con el formato de Global Constraints:
  - `static String sign(String secret, UUID tenantId, UUID packageId, UUID userId, String origin, long exp)`;
  - `static Optional<Claims> verify(String secret, String token, long nowSeconds)`: comparación en tiempo constante; vacío si caducó o no cuadra;
  - `record Claims(UUID tenantId, UUID packageId, UUID userId, String origin, long exp)`.
- Produces `static String AulaOrigin.of(String host)`: `host` de `TrustedProxyResolver.host(req)`, que solo admite `[A-Za-z0-9.-]+(:\d{1,5})?`. Otro valor → 422.
- Produces los endpoints, en `/api/tenant/courses/{courseId}/scorm/{itemId}`:
  - **`GET /me`** (estudiante) → `{available, window, opensAt, closesAt, attemptsAllowed, attemptsUsed, canStartNew, inProgress, grade?, maxPoints, packageStatus, attempts:[{number, startedAt, lastActivityAt, finished, grade?}]}`. La nota sale de `ScormScoring.grade`; `available` = `ScormProperties.available()`.
  - **`POST /launch`** `{newAttempt?: boolean}` → `LaunchView`:
    - `{mode: 'NORMAL'|'REVIEW'|'PREVIEW', attemptId?, attemptNumber?, version: '1.2'|'2004', playerUrl, contentOrigin, expiresAt, startScoId, toc:[{id, parentId, title, kind, position, launchPath?}], scos:{scoId → {seq, cmi, status}}}`;
    - `playerUrl` = `contentBaseUrl + "/player/" + token`, con el `packageId` del intento;
    - `cmi` = `CmiNormalizer.launchCmi`;
    - `status` ∈ `NOT_STARTED`, `IN_PROGRESS`, `COMPLETED`, `PASSED`, `FAILED`;
    - `startScoId`: el módulo con el último cambio de un intento sin terminar o, si no, el primero con inicio.
  - **`PUT /attempts/{attemptId}/scos/{scoId}`** `{seq, changes:{elemento: valor}, terminate}`:
    - → 200 `{seq, attemptFinished, grade?}`;
    - o 409 `SCORM_STALE_COMMIT` con `{seq, cmi}`.
- **Orden del lanzamiento** (`LaunchService.launch`):
  1. **Personal** (`requireStaff`) → `PREVIEW` del vigente `READY` (si no, 409 `SCORM_NOT_READY`): sin filas ni guardado.
  2. **Estudiante** (`requireLearner`; ítem vivo con `Materials.liveActivityItem(..., ItemKind.SCORM)`; si no, 404):
     - no disponible → 409 `SCORM_UNAVAILABLE`;
     - `NOT_OPEN` → 409 `SCORM_NOT_OPEN`.
  3. **Intento sin terminar** → se retoma. Es `NORMAL`, salvo que la actividad esté cerrada o el curso sea de solo lectura: entonces `REVIEW` (★ decisión 3).
     - Si su paquete está `UNAVAILABLE` y el vigente está `READY`, el intento pasa al vigente y sus registros se trasladan por `identifier`; los que no casan se descartan (★ decisión 9).
  4. **Último intento terminado:**
     - con `newAttempt`, `canStartAnother`, la actividad abierta y escribible → intento N+1 con el vigente;
     - con `newAttempt` y sin intentos → 409 `SCORM_NO_ATTEMPTS_LEFT`;
     - sin `newAttempt` → `REVIEW` del último (★ decisión 2).
  5. **Sin intentos:**
     - abierta y escribible → intento 1 con el vigente `READY` (si no, 409 `SCORM_NOT_READY`);
     - cerrada → 409 `SCORM_NOT_OPEN`;
     - de solo lectura → 409 `COURSE_READ_ONLY`.
  - Cada lanzamiento `NORMAL` o `REVIEW`:
    - pone `last_launch_at = now`;
    - suma al total el `session_seconds` pendiente de cada registro (sesión sin `Terminate`).
  - Al crear un intento:
    - con `FIRST_LAUNCH`, el primero llama a `ProgressRecorder.activityParticipated`;
    - un paquete sin `SCO` deja el intento terminado al crearlo y publica `ScormAttemptFinished`.
  - Dos lanzamientos a la vez: la violación del índice parcial se resuelve releyendo y retomando.
- **Guardado** (`TrackService.commit`), en una transacción:
  1. Bloquea el intento (`FOR UPDATE`); si es de otra persona o de otro ítem → 404.
  2. Terminado y `finished_at < last_launch_at` (se abrió después en revisión) → 409 `SCORM_ATTEMPT_FINISHED`.
  3. Ventana `CLOSED` → 409 `SCORM_NOT_OPEN`; `requireWritable()`.
  4. Un `scoId` que no es un `SCO` del paquete del intento → 404.
  5. `seq` menor o igual al guardado → 409.
  6. `LmsElements.accepted`, fusión en `cmi` y topes de tamaño (422).
  7. `normalize`: `session_seconds` = sesión si es legible; con `terminate`, `total += session` y `session = 0`.
  8. `ScormGradeUpdates.publishIfChanged(...)` compara la nota antes y después.
  9. Si `finished` pasa a verdadero, pone `finished_at`, publica `ScormAttemptFinished` y, con `ALL_SCOS`, llama a `activityParticipated`.
  - `last_activity_at = now`.
- Produces `ScormGradeUpdates`:
  - `Optional<BigDecimal> current(Config c, UUID userId)`;
  - `void publishIfChanged(Config c, UUID userId, Optional<BigDecimal> before, Instant now)`: publica `ScormGradeChanged` solo si cambió.
- Produces `ScormAttemptStore.attemptsWithTracks(UUID itemId, UUID userId) → List<AttemptTracks>`, la única lectura que alimenta la nota aquí, en la Tarea 8 y en la Tarea 9.

- [ ] **Step 1: Write the failing tests.**
  - `ContentTokensTest`:
    - `sharedVectorWithTheWorker`: clave `test-scorm-key`, institución `00000000-0000-0000-0000-000000000001`, paquete `…0002`, persona `…0003`, origen `https://acme.aulasvirtuales.cloud`, `exp` 1760000000; la cadena exacta se calcula una vez y se copia a la prueba del Worker;
    - `expiredOrTamperedIsRejected`;
    - `originSegmentIsBase64Url`.
  - `AulaOriginTest`: `https` por defecto; `http` para `localhost:3000` y `acme.localhost:3000`; un host con `/` o `"` → 422.
  - `LaunchControllerTest`:
    - `firstLaunchCreatesAttemptOneWithTheCurrentPackage` (el token se verifica con la clave; `playerUrl` y `contentOrigin`);
    - `relaunchResumesTheSameAttemptWithSavedCmi` (`entry=resume`, ubicación);
    - `newAttemptOnlyAfterFinishingAndWithAttemptsLeft`;
    - `unlimitedAttempts`;
    - `notOpenYetIs409`;
    - `afterCloseIsReviewOnly` y `afterCloseWithoutAttemptsIs409`;
    - `readOnlyCourseLaunchesInReview`;
    - `packageNotReadyIs409`;
    - `unavailableWhenContentIsNotConfigured`;
    - `staffPreviewCreatesNothing` (`PREVIEW`, `browse`/`no-credit`, 0 filas);
    - `nonEnrolledIs403` y `hiddenItemIs404`;
    - `originIsTheTenantHostSigned` (subdominio y dominio propio);
    - `twoConcurrentLaunchesCreateOneAttempt`;
    - `firstLaunchRuleMarksTheItemOnTheFirstAttempt`;
    - `assetOnlyPackageFinishesAtLaunch`.
  - `TrackControllerTest`:
    - `commitMergesNormalizesAndBumpsSeq`;
    - `staleSeqIs409WithTheServerState` (Review Focus 4);
    - `cmiOver256KiBIs422`;
    - `suspendDataOf64KiBIsAcceptedAndOneByteMoreIs422` (Review Focus 3);
    - `otherPersonsAttemptIs404`;
    - `scoOfAnotherPackageIs404` y `assetOrFolderIs404` (Review Focus 5);
    - `lmsManagedElementsInACommitAreIgnored` (Review Focus 5);
    - `readOnlyCourseIs409` y `closedActivityIs409`;
    - `terminateAddsTheSessionToTheTotal`;
    - `unterminatedSessionIsFoldedAtTheNextLaunch`;
    - `completedWithRawWithoutRangeFinishesTheAttempt` (`una-12-sin-maestria`: 8.5 sobre 10; publica `ScormAttemptFinished` y `ScormGradeChanged`; el ítem queda completado; Review Focus 2);
    - `gradeChangedIsPublishedOnlyWhenTheGradeChanges`;
    - `commitAfterFinishingInTheSameLaunchIsKept`;
    - `reviewLaunchRejectsCommits` (409 `SCORM_ATTEMPT_FINISHED`);
    - `previewCannotCommit` (el personal con un `attemptId` inventado → 404).
  - `TrackConcurrencyTest`: `concurrentCommitsWithTheSameSeqOneWins` (dos hilos; uno recibe 409; Review Focus 4).
  - `ScormReplacementTest`:
    - `inProgressAttemptKeepsItsPackage`;
    - `newAttemptUsesTheCurrentPackage`;
    - `unavailablePackageAttemptMovesToTheReuploadedOne`.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='ContentTokensTest,AulaOriginTest,LaunchControllerTest,TrackControllerTest,TrackConcurrencyTest,ScormReplacementTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(scorm): lanzamiento firmado, seguimiento por secuencia, intentos y revisión`

### Task 8: Calificador, certificados y calendario

**Files:**
- Create: `backend/.../scorm/internal/{ScormGradeQueries,ScormDeadlineSource}.java`.
- Modify: `certificate/internal/CertificateTriggers.java`: `onScormGraded(ScormGradeChanged)` y `onScormFinished(ScormAttemptFinished)`, con `inAct` como los del cuestionario; también el Javadoc.
- Test:
  - `.../scorm/internal/{ScormGradeSourceTest,ScormDeadlineSourceTest}.java`;
  - `.../gradebook/internal/ScormGradebookTest.java`;
  - `.../certificate/internal/ScormCertificateFlowTest.java`.

**Interfaces:**
- Produces `ScormGradeQueries implements ActivityGradeSource` (`kind()` = `SCORM`). Cada lote es **una** consulta (actividad × personas × intentos × registros); la nota sale de `ScormScoring.grade`, igual que en `/me` y en el informe.
  - **Columnas:**
    - `dueAt` y `cutoffAt` = `close_at`;
    - `marksVisible` = `true`;
    - `openUntil` = `close_at` si es futuro; si no, `null`;
    - `live`, con la regla `LIVE` de `QuizGradeQueries`;
    - `maxPoints` = `max_points`.
  - **Celdas:**
    - `GRADED`, con los puntos y `gradedAt` = el mayor `last_activity_at` de los intentos con nota;
    - `PENDING` / `MISSED` según Global Constraints.
  - **`closedBetween`:** los `close_at` de `(after, upTo]`, con `everyone=true`.
- Produces `ScormDeadlineSource implements DeadlineSource`: `Deadline("SCORM", courseId, itemId, title, close_at, "/courses/" + courseId + "/learn?item=" + itemId)`, solo para ítems visibles a quien consulta.

- [ ] **Step 1: Write the failing tests.**
  - `ScormGradeSourceTest`:
    - `eachState`;
    - `noCloseNeverMissed`;
    - `gradeFollowsMaxPointsAndMethods`;
    - `openUntilIsTheFutureClose`;
    - `closedBetweenIsEveryone`;
    - `aBatchIsOneQuery` (como `QuizGradeSourceTest`).
  - `ScormGradebookTest`:
    - `scormColumnBesideAssignmentAndQuiz`;
    - `openScormBlocksClosingTheBlock` (409 `GRADEBOOK_OPEN_ACTIVITIES`);
    - `missedCountsZero`.
  - `ScormCertificateFlowTest`:
    - `approvalWithAScormPackage` (terminar con nota encola y emite);
    - `gradeChangeRequeues`.
  - `ScormDeadlineSourceTest`: `closeIsAScormDeadlineForVisibleItems`.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='ScormGradeSourceTest,ScormDeadlineSourceTest,ScormGradebookTest,ScormCertificateFlowTest,ModularityTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(scorm): nota en el calificador y en los certificados, y cierre en el calendario`

### Task 9: Informe, CSV y borrar los intentos de una persona

**Files:**
- Create:
  - `backend/.../scorm/internal/{ScormReportService,ScormResultsCsv}.java`;
  - `.../scorm/internal/web/ScormResultsController.java`.
- Test: `.../scorm/internal/web/ScormResultsControllerTest.java`.

**Interfaces:**
- Produces los endpoints, en `/api/tenant/courses/{courseId}/scorm/{itemId}/results`:
  - `assignment:grade`, por paralelo:
    - `GET /people?group=&state=&cursor=` (de 50 en 50; `state` ∈ `NOT_STARTED`, `IN_PROGRESS`, `FINISHED`) → `[{userId, name, email, groups, state, attempts, grade, totalSeconds, lastActivityAt}]`;
    - `GET /people/{userId}` → `{attempts:[{number, packageVersion, startedAt, lastActivityAt, finished, grade, scos:[{title, status, score, totalSeconds}]}]}`;
    - `GET /export.csv?group=`, con columnas `Nombre;Correo;Paralelo;Estado;Intentos;Nota;Tiempo total (min);Última actividad`, fechas `yyyy-MM-dd HH:mm` en la zona de la plataforma y nombre `scorm-<título>-<yyyyMMdd>.csv`.
  - `course:update`, más una persona visible (404 si no):
    - `DELETE /people/{userId}/attempts` → `{deleted}`;
    - borra intentos y registros;
    - publica `ScormGradeChanged` si la nota cambió;
    - deja una línea `INFO` con quién, curso, ítem, persona y cuántos (solo ids; ★ decisión 6).
- Estado de una persona: `FINISHED` si algún intento terminó; `IN_PROGRESS` si tiene alguno sin terminar; si no, `NOT_STARTED`.

- [ ] **Step 1: Write the failing tests.**
  - `restrictedTeacherSeesOnlyTheirGroups` (404 al pedir a otra persona);
  - `statesNotStartedInProgressFinished`;
  - `reportGradeEqualsGradebookCell` (la misma nota que `ActivityGrades.cells`);
  - `personDetailPerAttemptAndSco`;
  - `csvHasBomSemicolonDecimalCommaAndFormulaGuard`;
  - `deleteAttemptsNeedsCourseUpdate` (quien solo califica → 403);
  - `deleteAttemptsPublishesGradeChangedAndKeepsItemCompletion`;
  - `deletingFreesANewAttempt`;
  - `studentGets403`;
  - `readOnlyCourseCannotDelete`.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=ScormResultsControllerTest` — Expected: FAIL.
- [ ] **Step 3: Implement** el CSV con `shared/csv/CsvWriter`.
- [ ] **Step 4: Run** `./mvnw -B -q test -Dtest='Scorm*,*Scorm*,ManifestParserTest,ZipInspectorTest,LaunchPathsTest,Cmi*,LmsElementsTest,PackageProcessorTest,ContentTokensTest,AulaOriginTest,TrackConcurrencyTest,AttemptGradesTest,ModularityTest'` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(scorm): informe por persona y módulo, CSV y borrar intentos`

### Task 10: El Worker `aulasvirtuales-scorm`, la contenedora y su espejo de desarrollo

**Files:**
- Create, en `scorm-worker/`:
  - `{package.json,pnpm-lock.yaml,tsconfig.json,vitest.config.ts,wrangler.jsonc,README.md,worker-configuration.d.ts}`;
  - `src/{index.ts,handler.ts,token.ts,paths.ts,mime.ts,types.ts}`;
  - `player/{main.ts,bridge.ts,protocol.ts}`;
  - `scripts/build-player.mjs`;
  - `generated/player.html` (generado y versionado);
  - `test/{fakes.ts,token.test.ts,handler.test.ts,paths.test.ts,mime.test.ts}` y `player/test/bridge.test.ts` (entorno `jsdom`).
- Create, en el backend:
  - `scorm/internal/web/DevContentController.java` (`@Profile({"dev","test"})`);
  - `backend/src/main/resources/scorm/player.html`: copia que escribe `build-player.mjs`.
- Modify:
  - `auth/internal/SecurityConfig.java`: `GET /api/dev/scorm/**` sin sesión; la ruta solo existe con el perfil `dev`/`test`;
  - `Makefile`: `WORKERS` admite `scorm` y `media scorm` (`$(filter …)`); `SCORM_DEPLOY` como `MEDIA_DEPLOY`.
- Test: `backend/.../scorm/internal/web/DevContentControllerTest.java`.

**Interfaces:**
- **`wrangler.jsonc`:**
  - `name: "aulasvirtuales-scorm"`, `workers_dev: false`, `preview_urls: false`;
  - `r2_buckets: [{binding: "BUCKET", bucket_name: "aulasvirtualescloud"}]`;
  - `rules: [{type: "Text", globs: ["generated/*.html"]}]`;
  - `routes`: `{pattern: "aulas-contenido.kiwikoders.com", custom_domain: true}` y `{pattern: "aulas-contenido.kiwikoders.com/*", zone_name: "kiwikoders.com"}`;
  - secreto `SCORM_SIGNING_KEY` (nunca en `vars`).
- **Dependencias:** `scorm-again` 2.x (versión exacta fijada en el lockfile), `esbuild`, `jsdom` (prueba), y TypeScript, Vitest y Wrangler como en `media-worker`.
- **`handle(request, env: HandlerEnv)`**, con `HandlerEnv { signingKey; bucket: BucketLike; cache: CacheLike; playerHtml: string; waitUntil; now() }`:
  - `BucketLike` = `head(key)`, `get(key, range?)`;
  - sin el secreto → 503 `no-store`;
  - otro método → 405;
  - otra ruta → 404;
  - token mal formado → 400;
  - firma mala o caducada → 403.
  - **`/player/<token>`:** devuelve `playerHtml` con `content-type: text/html; charset=utf-8`, `cache-control: no-store` y `frame-ancestors <origen>`.
  - **`/p/<token>/<ruta>`:**
    - `objectKey(claims, ruta)` → `t/<tenant>/scorm/<packageId>/<ruta>`, o `null` (404) si un segmento es `..`, `.` o vacío, si hay `\`, controles o `%` mal formado, o si termina en `/`;
    - sin `Range`: la caché del borde con la clave `/_s/<tenant>/<packageId>/<ruta>` y `public, max-age=2592000, immutable`; al guardar, en segundo plano;
    - con `Range`: lectura del bucket sin caché, 206 con `content-range` (★ decisión 14);
    - siempre: `content-type` por `mime.ts`, `nosniff`, `referrer-policy: no-referrer`, `cache-control: private, max-age=3600` al navegador y `frame-ancestors 'self' <origen>`, añadido **después** de leer la caché.
- **Protocolo** (`player/protocol.ts`, el mismo tipo lo copia el frontend en la Tarea 12):
  - del aula a la contenedora: `{type: 'init' | 'navigate', version: '1.2' | '2004', mode: 'NORMAL' | 'REVIEW' | 'PREVIEW', sco: {id, launchPath}, cmi: Record<string,string>, seq: number}`;
  - de la contenedora al aula:
    - `{type: 'ready'}`;
    - `{type: 'commit' | 'terminate', scoId, seq, changes: Record<string,string>}`;
    - `{type: 'error', code: 'load' | 'api'}`.
- **Contenedora** (`bridge.ts`):
  - toma el origen del aula del segmento del token en `location.pathname`;
  - solo acepta mensajes con `event.origin === origen && event.source === window.parent`;
  - con `init`/`navigate`:
    - crea `Scorm12API` o `Scorm2004API` de `scorm-again`, sin URL de commit (no habla con ningún servidor);
    - carga el `cmi` con `loadFromFlattenedJSON` y lo expone como `window.API` o `window.API_1484_11`;
    - abre el módulo en un `iframe` hijo con `src` = la ruta de la contenedora con `/player/` → `/p/`, más `/` + `launchPath`;
  - acumula los `SetValue` y manda `commit` (`seq` + 1) en cada `Commit`/`LMSCommit`, `terminate` en `Terminate`/`LMSFinish` y, cada 30 s, `commit` si hubo cambios;
  - con `navigate`, primero manda lo pendiente;
  - en `REVIEW`/`PREVIEW`, no manda `commit`;
  - siempre `postMessage(…, origen)`.
- **`build-player.mjs`:** esbuild empaqueta `player/main.ts` en un HTML estático con el JS en línea y lo escribe en `generated/player.html` y en `backend/src/main/resources/scorm/player.html`.
- **`DevContentController`:** `GET /api/dev/scorm/p/{token}/**` y `GET /api/dev/scorm/player/{token}`, con las mismas comprobaciones, las mismas cabeceras y `ContentTokens.verify`; lee con `ObjectStorage.read` y el tipo de `ScormMime`.

- [ ] **Step 1: Write the failing tests.**
  - `token.test.ts`: `sharedVectorWithTheBackend` (la cadena de `ContentTokensTest`), `rejectsExpiredOrTampered`.
  - `paths.test.ts`: `outsideThePackageIsNull` (`..`, `%2e%2e`, `a//b`, `a\b`, `x/`, control).
  - `mime.test.ts`: `vectorSharedWithTheBackend`.
  - `handler.test.ts`:
    - `servesAFileOfThePackageWithMimeAndNosniff`;
    - `badSignatureExpiredOtherPackageOrOtherPersonIs403`;
    - `pathOutsideThePackageIs404`;
    - `cacheKeyHasNoToken`: dos tokens de dos personas, mismo archivo; el segundo sale de la caché;
    - `frameAncestorsComesFromTheSignedOrigin`: en `/p/` y en `/player/`; la respuesta de caché lleva el origen de la segunda persona; Review Focus 5;
    - `rangeIsServedFromTheBucket`;
    - `neverSetsCookies`;
    - `503WithoutSecret` y `405OnPost`.
  - `bridge.test.ts`, con `scorm-again` real y un SCO de prueba que llama a la API desde el `iframe` hijo:
    - `scorm12SendsCommitAndFinishByPostMessage`;
    - `scorm2004SendsCommitAndTerminate`;
    - `ignoresMessagesFromAnotherOrigin` (Review Focus 5);
    - `commitsEvery30SecondsOnlyWithChanges` (temporizadores falsos);
    - `navigateFlushesAndLoadsTheOtherSco`;
    - `reviewDoesNotCommit`;
    - `generatedPlayerMatchesTheBackendCopy`.
  - `DevContentControllerTest`:
    - `servesPackageFilesWithTheSameChecks` (403, 404 con `..`, `frame-ancestors`, tipo);
    - `servesThePlayer`;
    - `devRouteOnlyExistsInDevAndTestProfiles` (la anotación `@Profile`).
- [ ] **Step 2: Run** `cd scorm-worker && pnpm install && pnpm test` y `cd backend && ./mvnw -B -q test -Dtest=DevContentControllerTest` — Expected: FAIL.
- [ ] **Step 3: Implement**; después, `pnpm build:player`.
- [ ] **Step 4: Run** `pnpm test && pnpm typecheck && pnpm dry-run`, más la prueba del backend — Expected: PASS, y `dry-run` sin errores.
- [ ] **Step 5: Commit** `feat(scorm): Worker de contenido con contenedora scorm-again y espejo en dev`

### Task 11: Frontend: cliente, «Agregar → Paquete SCORM» y panel del personal

**Files:**
- Create:
  - `frontend/src/lib/scorm/{api,hooks,types,errors,upload,routes}.ts`;
  - en `frontend/src/app/tenant/(app)/courses/[id]/content/`: `add-scorm-dialog.tsx`, `scorm-panel.tsx` (estudiante y entrada del personal), `scorm-staff-panel.tsx` (exporta `StaffScormPanel` y `ScormEditorDialog`), `scorm-settings-form.tsx`, `scorm-package-tab.tsx` y `scorm-results.tsx`.
- Modify:
  - `frontend/src/lib/api/types.ts:118` (`ItemKind` con `'SCORM'`);
  - `content/add-menu.tsx`: «Paquete SCORM» solo con `available`; `DialogKind` `'scorm'`;
  - `content/lazy.tsx` (`LazyAddScormDialog`, `LazyScormEditorDialog`);
  - `content/item-content.tsx:20-53` (`SCORM` → `LazyScormPanel` con `dynamic`);
  - `content/item-row.tsx:138` («Configurar» para `SCORM`);
  - `content/item-meta.tsx:15` (icono `Package`);
  - `frontend/messages/{es,en}.json` (`scorm.*`, `material.kindSCORM`, `material.addScorm`, `material.configureScormOf`).
- Test: los `*.test.tsx` de cada archivo nuevo, `content/add-menu.test.tsx` (nuevo) y `lib/scorm/upload.test.ts`.

**Interfaces:**
- Consumes los endpoints de las Tareas 5, 7 (`GET /me`) y 9.
- Produces en `lib/scorm/hooks.ts`:
  - `useScormAvailability()` (`staleTime: Infinity`);
  - `useScormStaff(courseId, itemId)`: se refresca cada 3 s mientras un paquete está `PROCESSING`;
  - `useSaveScorm`, `useScormMe(courseId, itemId)` (`refetchOnMount: 'always'`), `useScormResults(courseId, itemId, filter)`, `useScormPerson`, `useDeleteScormAttempts`.
- Produces `uploadScormPackage(courseId, itemId, file, {onProgress, signal, put = putWithProgress}) → Promise<ScormPackage>`: ticket, `PUT` y `complete`, como `lib/assignment/upload.ts`.
- Produces `scormErrorMessage(e, t)`, con códigos `SCORM_*`, `COURSE_READ_ONLY`, `ASSET_INVALID`, `UPLOAD_TOO_LARGE`, `QUOTA_EXCEEDED` y `CONFLICT` `processing`. Un código desconocido cae en el genérico.
- Produces `failureReasonText(code, t)`. Textos en es (en con paridad):

  | Código | Texto |
  |---|---|
  | `not-zip` | «El archivo no es un .zip válido.» |
  | `too-large` | «El paquete descomprimido es demasiado grande (máximo 2 GiB) o está comprimido de forma sospechosa.» |
  | `too-many-files` | «El paquete tiene más de 20 000 archivos.» |
  | `unsafe-path` | «El paquete tiene rutas no permitidas (.., rutas absolutas o enlaces).» |
  | `no-manifest` | «No se encontró imsmanifest.xml en la raíz del paquete.» |
  | `bad-manifest` | «El imsmanifest.xml no se pudo leer.» |
  | `no-launch` | «El paquete no tiene ningún módulo que se pueda abrir.» |
  | `unsupported` | «Es un paquete AICC; solo se admite SCORM 1.2 y 2004.» |
  | `quota` | «No queda espacio en la cuota de archivos de la institución.» |
  | `storage` | «No se pudo guardar el paquete; vuelve a intentarlo.» |

- Produces `scormPlayerHref(courseId, itemId, {newAttempt?: boolean, preview?: boolean})` → `/courses/{id}/scorm/{itemId}?…`.
- **Pantallas:**
  - **Diálogo «Paquete SCORM»:** título y archivo `.zip`. Antes de subir comprueba el tipo y el tamaño contra `quota.maxFileBytes`. Crea el ítem y sube con progreso; al terminar, dice «Procesando el paquete…» y se cierra.
  - **Panel del estudiante:**
    - fechas, intentos, nota y estado;
    - botones «Comenzar», «Continuar», «Nuevo intento» o «Revisar»;
    - si el paquete no está listo, «El contenido SCORM no está disponible»;
    - si está `UNAVAILABLE`, ve el mismo texto que el personal.
  - **Panel del personal**, cargado aparte: «Vista previa» y tres pestañas.
    - **«Configuración»:** intentos con «1», «de 2 a 10» o «Ilimitados».
    - **«Paquete»:** versión, estado con el motivo, árbol de módulos y «Reemplazar paquete». Si está `UNAVAILABLE`, «Paquete no disponible: vuelve a subirlo».
    - **«Resultados»:** tabla, filtros por paralelo y estado, detalle, «Exportar CSV» y «Borrar intentos» (confirmación con el nombre y «Esto no se puede deshacer»).

- [ ] **Step 1: Write the failing tests.**
  - `upload.test.ts`: `uploadsThroughTheTicketAndCompletes` y `rejectsNonZip`.
  - `add-menu.test.tsx`: `scormItemOnlyWhenAvailable`.
  - `add-scorm-dialog.test.tsx`:
    - `createsInResourcesAndUploadsWithProgress`;
    - `rejectsAFileOverTheInstitutionMax` (con la cifra formateada);
    - `onlyZip`.
  - `scorm-panel.test.tsx`: los estados del estudiante (sin abrir, sin intentos, en curso, terminado con intentos y sin intentos, cerrado, paquete no listo y `available=false` → «El contenido SCORM no está disponible»), y la entrada del personal.
  - `scorm-settings-form.test.tsx`: intentos, nota máxima, fechas invertidas y «ausente frente a `null`».
  - `scorm-package-tab.test.tsx`:
    - `pollsWhileProcessing`;
    - `eachFailureReasonHasItsText`;
    - `treeIsShown`;
    - `replaceUploadsAReplacement`;
    - `unavailableAsksToUploadAgain`.
  - `scorm-results.test.tsx`: filtros, paginación, detalle, enlace CSV y borrar con confirmación.
  - axe en todos.
- [ ] **Step 2: Run** `cd frontend && pnpm vitest run src/lib/scorm src/app/tenant/\(app\)/courses/\[id\]/content` — Expected: FAIL.
- [ ] **Step 3: Implement.** Todo lo nuevo de estas páginas va con `React.lazy`/`dynamic`.
- [ ] **Step 4: Run** lo mismo, más `pnpm typecheck && pnpm lint && pnpm build` — Expected: PASS, con `/tenant/courses/[id]` ≤ 322 KB (o +1 KB comentado, según Global Constraints) y `/learn` ≤ 300 KB.
- [ ] **Step 5: Commit** `feat(scorm): agregar paquete, configuración, estado del paquete y resultados en el frontend`

### Task 12: Frontend: el reproductor en el aula

**Files:**
- Create:
  - `frontend/src/app/tenant/(app)/courses/[id]/scorm/[itemId]/{page.tsx,player-view.tsx,toc.tsx,small-screen-notice.tsx}`;
  - `frontend/src/lib/scorm/{protocol,relay,autosave,browser-storage}.ts`.
- Modify:
  - `frontend/src/proxy.ts`: `frame-src` añade los orígenes de `SCORM_CONTENT_ORIGIN` en las páginas de institución (★ decisión 15);
  - `frontend/.env.example`, `frontend/wrangler.jsonc` (`SCORM_CONTENT_ORIGIN: "https://aulas-contenido.kiwikoders.com"`) y la configuración de la e2e (`http://localhost:8080`);
  - `frontend/src/components/app/tenant-shell.tsx:91`: llama a `clearAllScormStorage` junto a `clearAllQuizStorage`;
  - mensajes es/en.
- Test: `*.test.tsx` junto a cada componente, `lib/scorm/{relay,autosave,browser-storage}.test.ts` y `src/proxy.test.ts`.

**Interfaces:**
- Consumes `POST /launch` y `PUT …/scos/{scoId}` (Tarea 7), y el protocolo de la Tarea 10 (`lib/scorm/protocol.ts` es copia de `scorm-worker/player/protocol.ts`).
- Produces `createRelay({win, frame: () => Window | null, contentOrigin, onMessage}) → {send(msg: AulaToPlayer): void, dispose(): void}`:
  - acepta solo `event.origin === contentOrigin && event.source === frame()`, con la forma del protocolo;
  - envía con `targetOrigin = contentOrigin`.
- Produces `createScormAutosave({attemptId, send, storage, keepalive, now})` → `{commit(scoId, seq, changes, terminate): void; flushPending(): Promise<void>; pagehide(): void; on(listener): () => void}`.
  - Guarda en `localStorage` (clave `scorm:<attemptId>:<scoId>`, valor `{seq, changes, terminate, at}`, con los cambios fusionados) **antes** de enviar, y lo borra al confirmarse.
  - Reintenta con espera creciente al volver la red.
  - Ante 409 `SCORM_STALE_COMMIT` → evento `stale(scoId, {seq, cmi})` y borra la copia.
  - Ante 409 `SCORM_NOT_OPEN`, `COURSE_READ_ONLY` o `SCORM_ATTEMPT_FINISHED` → `closed(code)` y vacía la cola.
  - `pagehide()`: por cada copia pendiente, si `new Blob([cuerpo]).size <= 61440` → `fetch(url, {method: 'PUT', keepalive: true, credentials: 'same-origin', …})`; si no, nada (la copia queda).
- Produces `browser-storage.ts`: `pruneScormStorage(storage, now)` (24 h), `clearAttemptScormStorage(storage, attemptId)` y `clearAllScormStorage(storage)`.
- **Pantalla:**
  1. En cada montaje, `POST /launch` con `newAttempt` o `preview` de la URL.
  2. `flushPending()` de las copias de ese intento; un 409 descarta la copia.
  3. Al recibir `ready`, `init` con `startScoId`, su `cmi` y su `seq`. Si una copia quedó por un 409 de otra causa, sus cambios se fusionan sobre el `cmi`.
  4. `commit`/`terminate` → `autosave.commit`.
  5. `stale` → `navigate` al mismo módulo con el `cmi` del servidor y el aviso «Este contenido avanzó en otra ventana; se cargó el avance más reciente.».
  6. `closed` → aviso y modo solo lectura.
  - Intento terminado, `REVIEW` o `PREVIEW` → borra las copias del intento y avisa «Modo revisión: no se guarda el avance» o «Vista previa: no se guarda nada».
  - **Encabezado:** «Volver al aula» (`learnHref(courseId, {item})`) y el título.
  - **Índice:** estado de cada módulo con texto, no solo con color; elegir un módulo manda `navigate` tras el `terminate` pendiente.
  - **`iframe`:** `title` = el del paquete y `sandbox` exacto de Global Constraints; botón de pantalla completa (`requestFullscreen` del contenedor).
  - **Aviso de pantalla pequeña:** con `matchMedia('(max-width: 767.98px)')`, el texto exacto de Global Constraints.

- [ ] **Step 1: Write the failing tests.**
  - `relay.test.ts`:
    - `ignoresMessagesNotFromThePlayerWindowOrOrigin` (Review Focus 5);
    - `postsToTheContentOriginOnly`;
    - `dropsMalformedMessages`.
  - `autosave.test.ts`:
    - `queuesInLocalStorageBeforeSending`;
    - `clearsOnSuccess`;
    - `retriesWhenOffline`;
    - `mergesChangesOfConsecutiveCommitsWhileOffline`;
    - `staleCommitEmitsStaleWithServerState` (Review Focus 4);
    - `closedCodesClearTheQueue`;
    - `largeBodySkipsKeepaliveAndKeepsTheLocalCopy`: 61 441 bytes → sin `keepalive`; 61 440 → con él; Review Focus 3.
  - `browser-storage.test.ts`: la limpieza a las 24 h y `clearAll`.
  - `player-view.test.tsx`:
    - `sendsInitWithTheLaunchCmiAfterReady`;
    - `pendingCopyIsSentBeforeInitOnTheNextVisit` (Review Focus 3);
    - `staleCommitReloadsTheModuleWithServerStateAndWarns` (Review Focus 4);
    - `tocHiddenWithASingleModule`;
    - `tocShowsStatusWithText`;
    - `tocStartsFoldedAboveTheContentOnSmallScreens`;
    - `navigateFlushesThenNavigates`;
    - `reviewAndPreviewSayNothingIsSaved`;
    - `finishedAttemptClearsLocalCopies`;
    - `iframeSandboxIsExact`;
    - `fullscreenButton`;
    - axe.
  - `small-screen-notice.test.tsx`: aparece por debajo de 768 px con el texto exacto.
  - `page.test.tsx`: `launchesOnEveryMount`.
  - `proxy.test.ts`: `frameSrcIncludesTheScormContentOrigin`.
  - `tenant-shell.test.tsx`: cerrar sesión borra `scorm:*`.
- [ ] **Step 2: Run** `pnpm vitest run src/lib/scorm src/app/tenant/\(app\)/courses/\[id\]/scorm src/proxy.test.ts src/components/app` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** lo mismo, más `pnpm typecheck && pnpm lint && pnpm build` — Expected: PASS; `/tenant/courses/[id]/scorm/[itemId]` ≤ 300 KB.
- [ ] **Step 5: Commit** `feat(scorm): reproductor en el aula con índice, autoguardado por secuencia y copia local`

### Task 13: Frontend: calificador, «Mis notas» y calendario

**Files:**
- Modify:
  - `frontend/src/lib/gradebook/types.ts:20` (`ActivityKind` con `'SCORM'`);
  - `courses/[id]/grades/grade-grid.tsx:230-236`: el enlace al aula (`learnHref`) y el icono `Package`;
  - `courses/[id]/grades/my-grades-view.tsx:183-198`: el icono y la etiqueta «Paquete SCORM»;
  - `frontend/src/lib/calendar/types.ts:137` (`kind` con `'SCORM'`);
  - `courses/[id]/calendar/deadline-card.tsx`: chip «Cierre», etiqueta «Paquete SCORM del aula» y «Ir al paquete»;
  - mensajes es/en.
- Test: `grade-grid.test.tsx`, `my-grades-view.test.tsx` y `deadline-card.test.tsx`.

**Interfaces:**
- Consumes la vista del calificador con `kind = 'SCORM'` (Tarea 8) y `Deadline.kind = 'SCORM'`.

- [ ] **Step 1: Write the failing tests.**
  - `grade-grid.test.tsx`: `scormColumnLinksToTheClassroom`.
  - `my-grades-view.test.tsx`: `scormItemHasItsLabel`.
  - `deadline-card.test.tsx`: `scormDeadline`.
  - axe.
- [ ] **Step 2: Run** `pnpm vitest run src/app/tenant/\(app\)/courses/\[id\]/grades src/app/tenant/\(app\)/courses/\[id\]/calendar` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** lo mismo, más `pnpm typecheck && pnpm lint && pnpm build` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(scorm): columnas SCORM en el calificador, «Mis notas» y el calendario`

### Task 14: E2E, 320 px, runbook §47, changelog y memoria

**Files:**
- Create:
  - `frontend/e2e/scorm.spec.ts`;
  - `frontend/e2e/support/zip.ts`: `zipFolder(dir) → Buffer`, con entradas sin comprimir y `zlib.crc32` de Node 24;
  - `frontend/e2e/fixtures/scorm/dos-modulos-2004/`: manifiesto 2004 4.ª edición con `m1/index.html`, `m2/index.html` y `sco.js`. El SCO de prueba busca `API_1484_11` subiendo por `window.parent`; «Avanzar» guarda ubicación y `suspend_data` y llama a `Commit`; «Terminar módulo» pone `completion_status=completed` y `score.scaled` (0.8 en `m1`, 0.6 en `m2`) y llama a `Commit` y `Terminate`;
  - `frontend/e2e/fixtures/scorm/una-12/`: un SCO 1.2 que pone `lesson_status=completed` y `score.raw=85` sin rango, y llama a `LMSFinish`.
- Modify:
  - `frontend/e2e/support/course-fixtures.ts`: `createScorm(page, courseId, sectionId, folder) → itemId`, que sube por API y espera `READY`;
  - `frontend/e2e/mobile-reflow.spec.ts`: el panel, el diálogo, la pestaña «Paquete», «Resultados» y el reproductor a 320 px;
  - `infra/.env.example` y `infra/compose.prod.yml`: `SCORM_CONTENT_BASE_URL` y `SCORM_SIGNING_KEY`, como `MEDIA_EDGE_*`;
  - `docs/deploy.md` (§47 «Contenido SCORM (V57)»);
  - `CHANGELOG.md` («Sin publicar»);
  - `memory/context/estado-actual.md`, `memory/tasks/backlog.md` (los no objetivos de la spec §3 y los límites que queden) y `memory/knowledge/aprendizajes.md`.
- Test: los e2e.

**Interfaces:**
- Consumes todo lo anterior.
- **§47 debe incluir:**
  - **Requisitos de Cloudflare:**
    - la zona `kiwikoders.com` en la misma cuenta que los Workers (dominio personalizado y ruta);
    - el secreto `pnpm wrangler secret put SCORM_SIGNING_KEY`, con el mismo valor que `SCORM_SIGNING_KEY` del backend (`openssl rand -hex 32`);
    - el mismo bucket R2 por *binding*;
    - aviso: las demás aplicaciones de `kiwikoders.com` no deben fiarse de cookies de dominio.
  - **Orden:**
    1. Respaldo.
    2. Backend con las dos variables (Flyway V56 → V57).
    3. `make deploy-workers WORKERS=scorm`.
    4. Workers del frontend con `SCORM_CONTENT_ORIGIN`.
    5. Humos sin sesión: `curl -I https://aulas-contenido.kiwikoders.com/player/x` → 400; un token caducado → 403; `GET /bff/tenant/scorm/availability` → 401.
  - **Humos con sesión:** subir `dos-modulos-2004`, jugar, retomar, terminar, nota en el calificador, CSV y borrar intentos.
  - **★ Decisiones** de este plan y de la spec: un intento terminado se abre en revisión; un periodo cerrado, en revisión; un paquete sin SCO vale la máxima; borrar intentos no desmarca el ítem; aviso de pantalla pequeña; el `.zip` cuenta dos veces en la cuota.
  - **Vuelta atrás** (como §46: SQL con `psql -v ON_ERROR_STOP=1`, una transacción, la app parada, tras `backup.sh manual`):
    - guarda `DO $$` que exige `rolsuper OR rolbypassrls`;
    - recuento por institución de actividades, intentos y paquetes;
    - apartar las filas `asset` `SCORM_PACKAGE` en `rollback_v57_scorm_package` y borrarlas (la versión anterior no conoce el valor del enum);
    - `DELETE FROM course_item WHERE kind = 'SCORM'`;
    - guarda `DO $$` final que aborta si queda algo;
    - SQL de vuelta para reinsertar los assets;
    - los objetos `t/*/scorm/` y los `.zip` quedan en R2;
    - volver atrás también los Workers.
  - **Límites conocidos:** sin secuenciación 2004 (`adl.nav.request` se ignora); extracción secuencial; el token vale 6 h (una sesión más larga necesita recargar); sin informe de interacciones.

- [ ] **Step 1: Write the e2e.** `scorm.spec.ts` sigue spec §11:
  1. El docente agrega «Paquete SCORM» en «Recursos de aprendizaje» con `dos-modulos-2004`, ve «Procesando…» y luego `2004` y dos módulos, y publica.
  2. El estudiante abre, avanza en el primer módulo, vuelve al aula, entra de nuevo y retoma en su ubicación.
  3. Termina los dos módulos.
  4. La nota 7,00 aparece en el calificador y en «Mis notas».
  5. Informe con su fila «Terminado» y descarga del CSV.
  6. axe en las pantallas propias, sin el `iframe`.
  - Segundo caso: `una-12` termina con 8,50 (Review Focus 2 en el navegador).
- [ ] **Step 2: Run** con un backend de la rama en el perfil `dev` (Flyway V57; contenido por `/api/dev/scorm`) sobre una base desechable, como §46: `PATH=/Users/juanpabloparedesmunoz/.nvm/versions/node/v24.14.0/bin:$PATH pnpm exec playwright test e2e/scorm.spec.ts e2e/mobile-reflow.spec.ts` — Expected: PASS en `chromium` y `mobile`.
- [ ] **Step 3: Run** la e2e completa — Expected: sin fallos nuevos. Las fallas ajenas que pasan solas se anotan en el informe.
- [ ] **Step 4: Escribir** §47, el changelog y la memoria, con wikilinks y las propiedades `tipo`, `estado`, `fecha` y `tags`.
- [ ] **Step 5: Commit** `test(scorm): e2e y 320 px; docs: runbook §47, changelog y memoria`

## Decisiones de planificación (★ = las ve una persona)

1. **El token firma `<tenantId>/<packageId>` en el campo del paquete** y lleva todos sus campos en la ruta (`v1.<tenant>.<paquete>.<persona>.<origen base64url>.<exp>.<firma>`).
   - **Por qué:** el Worker no tiene base de datos y necesita la institución para armar la clave de R2. Además, una restauración en otra institución conserva el mismo `packageId`.
   - **Coste si es incorrecta:** el formato difiere en una línea del de la spec.
2. ★ **Un intento terminado se abre en revisión** (`lesson_mode`/`mode` = `review`): no guarda, como Moodle. Lo que el paquete envía después de terminar, en la **misma** sesión (tiempo, `suspend_data`), sí se guarda.
   - **Coste:** quien quiera mejorar su nota necesita «Nuevo intento».
3. ★ **Con la actividad cerrada o el periodo cerrado, el paquete se abre en revisión** si hay intentos; si no los hay, 409.
   - **Coste:** después del cierre no se puede empezar, solo mirar.
4. ★ **Un paquete solo con recursos (sin SCO) termina el intento al abrirlo y vale la nota máxima**, por coherencia con «sin puntaje y todo completado».
   - **Coste:** abrirlo basta para la nota.
5. ★ **«Al primer módulo empezado» = al crear el primer intento.**
   - **Coste:** el ítem se marca aunque el módulo no llegue a informar nada.
6. ★ **«Borrar intentos» no desmarca el ítem completado ni retira certificados emitidos.** El «registro» es una línea `INFO` con ids, porque el proyecto no tiene bitácora de auditoría.
   - **Coste:** sin historial consultable en la interfaz.
7. **Dependencia nueva `commons-compress`**, para leer el directorio central (enlaces simbólicos y ZIP64) sin escribir un lector propio.
   - **Coste:** una dependencia más.
8. **La relación 200:1 solo se aplica a entradas de más de 1 MiB**, para no rechazar archivos pequeños de relleno. Las barras invertidas de los `.zip` de Windows se toman como `/`.
   - **Coste:** una bomba hecha de muchas entradas pequeñas la frena el tope total de 2 GiB.
9. **Restaurar publica `shared.backup.TenantRestored`**, y `scorm` vuelve a encolar sus paquetes. Hay un estado nuevo `UNAVAILABLE` cuando falta el `.zip`. Un intento en curso sobre un paquete `UNAVAILABLE` pasa al paquete resubido, trasladando sus registros por identificador de módulo.
   - **Coste:** un evento más en `BackupService` y un caso raro con avance parcial descartado.
10. **Cuota descomprimida por un puerto `material.ExtraFileUsage`**, porque `material` no puede depender de `scorm`. La comprobación previa a descomprimir no es una reserva atómica, y dos procesos a la vez pueden pasarse un poco.
    - **Coste:** el sobreuso queda acotado a un paquete por réplica.
11. ★ **Nota máxima `> 0` y `≤ 1000`**, igual que tareas, cuestionarios y el calificador, aunque la spec diga «de 0 a 1000».
    - **Coste:** no se puede crear una actividad SCORM de 0 puntos.
12. **Sin avisos (`notification`) en E3:** la spec no los pide. Un recordatorio de cierre queda en el [[backlog]].
13. **La contenedora es un HTML estático generado por esbuild**, versionado en `scorm-worker/generated/` y copiado al backend para `dev`, con una prueba de sincronía. Sus pruebas corren en jsdom con `scorm-again` real; el navegador real lo cubre la e2e.
    - **Coste:** un archivo generado en el repositorio.
14. **Con `Range`, el Worker lee del bucket sin caché; sin `Range`, cachea el objeto entero.**
    - **Coste:** los vídeos dentro de los paquetes no aprovechan la caché del borde en los saltos.
15. **`frame-src` con el origen de contenido en todas las páginas de institución.** La navegación del cliente conserva la CSP del documento: la misma razón que `blobMedia` en `proxy.ts`.
    - **Coste:** un origen más en la CSP de páginas que no lo usan.
16. **Barrido cada 6 h** de los paquetes no vigentes sin intentos, con al menos 24 h desde que se reemplazaron, para no cortar una vista previa abierta. **El proceso corre cada 5 s.**
17. **Disponibilidad por `GET /api/tenant/scorm/availability`**, consultada por el menú «Agregar» con caché infinita, en vez de añadir un campo a la vista del material.
