# Frente C, entrega 2: emisión de certificados — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Emitir certificados de verdad: plantillas con diseños listos, PDF con código y QR, emisión automática (solo por actos sobre la persona) y manual, regeneración y revocación, verificación pública, «Mis certificados», avisos y respaldo; y cerrar los obligatorios que dejó la entrega 1 antes del despliegue conjunto.

**Architecture:** El módulo `certificate` (entrega 1) gana plantillas (`certificate_template`), emitidos (`certificate`, una foto inmutable con su PDF) y una cola persistida de «revisar a esta persona» (`certificate_check`). La cola solo la alimentan actos sobre la persona — eventos `ItemCompleted` (nuevo, `material`), `MeetingJoined` (nuevo, `calendar`), `AssignmentSubmitted`/`AssignmentGraded` (existentes), el visto bueno y un barrido de tareas que cierran sin entrega —; los cambios del personal nunca la alimentan, así que nunca emiten (spec §4.6). Un trabajo por institución procesa la cola y las órdenes masivas; el PDF lo dibuja un `CertificateRenderer` puro con PDFBox + ZXing + fuentes Noto incrustadas y se guarda como archivo privado. La verificación pública vive en `/api/public/certificates/{code}` y resuelve también instituciones suspendidas, solo en esa ruta.

**Tech Stack:** Spring Boot 4, Java 21, Spring Modulith, PostgreSQL 17 (RLS forzada), Flyway, Apache PDFBox 3.0.8, ZXing core 3.5.4, Noto Sans/Serif (SIL OFL 1.1); Next.js 16, TanStack Query, next-intl, Vitest + vitest-axe, Playwright.

**Spec:** `docs/superpowers/specs/2026-11-11-frente-c-certificados-diseno.md` (aprobada 2026-11-11; §4.3/§13 precisadas por la ADR-0112). Esta entrega cubre §5, §6, §7, §8.1 (estado emitido en el recuadro), §8.2 (acciones de emisión), §8.3, §10 y §11, más los obligatorios de la entrega 1 (backlog, «Frente C, entrega 2 — obligatorios antes del despliegue conjunto»: Rulings 13 y 14). Plan anterior: `docs/superpowers/plans/2026-11-11-frente-c-entrega-1-criterios-certificado.md`.

## Global Constraints

- Migración nueva **V52**, primera línea `-- compat: additive`; tablas nuevas con `tenant_id … ON DELETE CASCADE`, RLS forzada y política `tenant_isolation`; en `RlsInvariantTest.EXPECTED` y en un `BackupContributor` o en la lista `excluded` de `BackupFlowTest` con comentario.
- Dependencias nuevas en `backend/pom.xml` con la versión en `<properties>`: `org.apache.pdfbox:pdfbox` **3.0.8**, `com.google.zxing:core` **3.5.4** (no `javase`). Fuentes TTF estáticas Noto Sans y Noto Serif (Regular, Bold, Italic) en `backend/src/main/resources/fonts/` con `OFL.txt`. Nada de AWT, fuentes del sistema ni navegadores.
- Módulos: lo público en el paquete raíz; `certificate` depende de los demás y nadie de él. Eventos: `ApplicationEventPublisher` + `@EventListener` síncrono.
- Permisos (entrega 1): `certificate:issue` en el nodo del curso para emitir a mano, emitir a todos los que cumplen y regenerar; `certificate:manage` (institución) para plantillas, revocar y la lista de la institución. Un docente restringido a paralelos solo actúa sobre **sus estudiantes** (Ruling 14: sin la excepción de «personal»).
- Un certificado emitido es una foto (spec §6.2): nada lo cambia salvo regenerar (mismo código y fecha) o revocar (con motivo, conserva registro y PDF).
- **La emisión automática solo la provoca un acto sobre la persona** (spec §4.6). Ninguna ruta del personal (configuración, marca «obligatorio», publicar/despublicar/borrar/mover, borrar eventos, matrículas) puede insertar en `certificate_check`.
- Periodo cerrado (spec §10): emitir, regenerar y revocar funcionan; la configuración y las plantillas de un curso cerrado siguen las reglas de la entrega 1.
- Textos en español en la interfaz, paridad es/en (`MessageBundlesTest`, `NotificationMessagesCompletenessTest`).
- Frontend: 320 px sin desplazamiento, axe limpio, presupuesto de `check-bundle.mjs`. **`/tenant/courses/[id]` tiene ≈0,13 KB de margen (321,36 de techo 321,49):** nada nuevo en esa ruta fuera del chunk diferido del recuadro; si aun así se pasa, subir el límite a 322 con comentario.
- Pruebas del backend con `./mvnw -B clean test`; intermitentes conocidas: `MembershipKeepTest` y el cuelgue de `PayPalClient.send` (repetir la clase sola). Nunca `git stash`. Commits en la rama de trabajo.
- Las entregas 1 y 2 se despliegan juntas; `main` local no se despliega hasta cerrar esta.

## Review Focus

1. **Activar el certificado en un curso con gente que ya cumple** → ninguna emisión ni correo hasta «Emitir a todos»; quien ya cumplía y después hace algo en el curso sí recibe el suyo (Tarea 6).
2. **Revocado y luego vuelve a cumplir** → la emisión automática no lo reemite (solo a mano, con código nuevo) y la verificación del código viejo sigue diciendo «Revocado» (Tareas 5 y 6).
3. **Nombre de 120 caracteres o curso de 255** → el PDF no se sale del papel: el texto encoge hasta el mínimo y luego parte en dos líneas (Tarea 3).
4. **Institución suspendida** → `/verificar/<código>` responde y muestra el certificado; el resto de la institución sigue cerrado (Tarea 8).
5. **Docente restringido con un estudiante que además es «personal» en el curso pero de otro paralelo** → no lo ve, no le da visto bueno ni le emite (Tarea 5).

---

## File Structure

**Backend** (`L/` = `backend/src/main/java/cloud/aulasvirtuales/lms/`, `T/` = tests):

| Archivo | Responsabilidad |
|---|---|
| `resources/db/migration/V52__certificate_issue.sql` | Esquema de la entrega |
| `resources/fonts/*.ttf`, `resources/fonts/OFL.txt` | Fuentes incrustadas |
| `L/storage/Assets.java` (+ `internal/AssetService`, `AssetImporter`, `AssetTypePolicy`) | `store(byte[], ImportRequest)`, `open(UUID)`, propósito `CERTIFICATE` |
| `L/theming/ThemeAssets.java` (+ impl. interna) | `Optional<UUID> logoAssetId()` |
| `L/material/ItemCompleted.java` | Evento al completar un ítem |
| `L/calendar/MeetingJoined.java` | Evento al entrar a una sesión |
| `L/calendar/internal/CalendarBackupContributor.java` | `event_meeting_join` en el respaldo (Ruling 13) |
| `L/enrollment/CourseGroups.java` (+ `CourseGroupQueries`) | `visibleStudents` (Ruling 14) |
| `L/tenancy/TenantLookup.java` (+ resolver y filtro) | Resolver un host suspendido solo para la verificación |
| `L/certificate/internal/render/{CertificateRenderer,CertificateSnapshot,CertificateStyle,FitText,QrDrawer}.java` | PDF puro |
| `L/certificate/internal/TemplateStore.java`, `TemplateService.java`, `web/TemplateController.java` | Plantillas y vista previa |
| `L/certificate/internal/IssuedStore.java`, `CodeGenerator.java`, `SnapshotBuilder.java`, `IssuanceService.java` | Emitir, regenerar, revocar |
| `L/certificate/internal/CheckQueue.java`, `CertificateTriggers.java`, `CertificateJobs.java`, `CertificateScheduler.java` | Cola, disparadores y trabajo |
| `L/certificate/internal/CertificateNotificationTypes.java` | Aviso `certificate.issued` |
| `L/certificate/internal/web/{IssuanceController,MyCertificatesController,InstitutionCertificatesController,PublicCertificateController}.java` | API |

**Frontend** (`frontend/src/…`):

| Archivo | Responsabilidad |
|---|---|
| `lib/certificates/{api,hooks,types}.ts` (ampliar), `lib/certificates/verify-server.ts`, `lib/certificates/linkedin.ts` | Cliente |
| `app/tenant/(app)/admin/certificates/{page,certificates-admin-view,templates-list,template-editor,issued-list}.tsx` | Administración |
| `app/tenant/(app)/courses/[id]/certificates/participants-table.tsx` (+ diálogos diferidos) | Acciones de emisión |
| `app/tenant/(app)/courses/[id]/certificate-card.tsx` | Estado emitido y descarga |
| `app/tenant/(app)/profile/certificates/{page,my-certificates-view}.tsx`, `components/app/user-menu.tsx` | «Mis certificados» |
| `app/tenant/verificar/{page,[codigo]/page}.tsx`, `app/api/public/certificates/[code]/pdf/route.ts` | Verificación pública |
| `components/app/tenant-shell.tsx` | Entrada «Certificados» en administración |
| `e2e/certificates.spec.ts`, `e2e/mobile-reflow.spec.ts` | E2E y 320 px |

---

### Task 1: Esquema V52, propósito de archivo y errores

**Files:**
- Create: `backend/src/main/resources/db/migration/V52__certificate_issue.sql`
- Modify: `L/shared/error/ErrorCode.java`, `messages{,_en}.properties`, `T/RlsInvariantTest.java`, `L/certificate/internal/CertificateBackupContributor.java`, `L/calendar/internal/CalendarBackupContributor.java`, `T/backup/internal/BackupFlowTest.java`
- Test: `T/certificate/internal/CertificateIssueSchemaTest.java`

**Interfaces:**
- Produces (V52, exactamente):
  - `asset_purpose_check` reemplazado con `'CERTIFICATE'` añadido (plantilla: `V32__calendar.sql:35-37`).
  - `certificate_template (id uuid PK, tenant_id, name text NOT NULL CHECK 1..80, style text NOT NULL CHECK IN ('CLASSIC','MODERN','SOBER','BAND'), accent_color text NOT NULL CHECK (accent_color ~ '^#[0-9a-fA-F]{6}$'), logo_asset_id uuid REFERENCES asset(id) ON DELETE SET NULL, signatures jsonb NOT NULL DEFAULT '[]', show_hours boolean NOT NULL DEFAULT true, show_dates boolean NOT NULL DEFAULT true, show_grade boolean NOT NULL DEFAULT true, show_period boolean NOT NULL DEFAULT false, show_national_id boolean NOT NULL DEFAULT false, footer_text text CHECK (char_length(footer_text) <= 120), is_default boolean NOT NULL DEFAULT false, created_at, updated_at)`; índice único parcial `(tenant_id) WHERE is_default`; nombre único por institución sin distinguir mayúsculas.
  - `ALTER TABLE course_certificate ADD COLUMN template_id uuid REFERENCES certificate_template(id) ON DELETE RESTRICT;` (nulo = la plantilla por defecto).
  - `certificate (id uuid PK, tenant_id, course_id uuid REFERENCES course(id) ON DELETE SET NULL` — **nulo permitido**: un curso borrado conserva sus certificados (spec §10) —, `user_id uuid REFERENCES app_user(id) ON DELETE SET NULL`, `type text NOT NULL CHECK IN ('PARTICIPATION','APPROVAL')`, `code text NOT NULL`, `status text NOT NULL CHECK IN ('VALID','REVOKED')`, `issued_at timestamptz NOT NULL`, `issued_by uuid REFERENCES app_user(id) ON DELETE SET NULL` (nulo = automática), `manual boolean NOT NULL`, `manual_note text CHECK (char_length(manual_note) <= 500)`, `snapshot jsonb NOT NULL`, `pdf_asset_id uuid REFERENCES asset(id) ON DELETE SET NULL`, `regenerated_at`, `regenerated_by`, `revoked_at`, `revoked_by`, `revoke_reason text CHECK (char_length(revoke_reason) BETWEEN 1 AND 500)`, `expires_at timestamptz` (siempre nulo), CHECK `(status = 'REVOKED') = (revoked_at IS NOT NULL)`); **índice único global `certificate_code_uq (code)`** (sin tenant: el código es único en toda la instalación); índice único parcial `(course_id, user_id, type) WHERE status = 'VALID'`; índices `(tenant_id, issued_at DESC)` y `(user_id)`.
  - `certificate_check (tenant_id, course_id uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE, user_id uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE, enqueued_at timestamptz NOT NULL DEFAULT now(), attempts int NOT NULL DEFAULT 0, PRIMARY KEY (course_id, user_id))`.
  - `certificate_order (id uuid PK, tenant_id, course_id uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE, kind text NOT NULL CHECK IN ('ISSUE_QUALIFIED','REGENERATE'), type text CHECK IN ('PARTICIPATION','APPROVAL'), user_ids jsonb NOT NULL DEFAULT '[]', requested_by uuid REFERENCES app_user(id) ON DELETE SET NULL, status text NOT NULL CHECK IN ('PENDING','RUNNING','DONE','FAILED'), done int NOT NULL DEFAULT 0, failed int NOT NULL DEFAULT 0, created_at, finished_at)`.
  - `certificate_sweep (tenant_id uuid PRIMARY KEY REFERENCES tenant(id) ON DELETE CASCADE, closed_until timestamptz NOT NULL)`.
- Produces: `ErrorCode.CERTIFICATE_TEMPLATE_IN_USE` (409, «La plantilla la usa algún curso: cámbialo de plantilla antes de borrarla.»), `CERTIFICATE_TEMPLATE_IMAGE_INVALID` (422, «Las imágenes de la plantilla deben ser PNG o JPEG públicas.»), `CERTIFICATE_ALREADY_ISSUED` (409, «Ya tiene un certificado vigente de este tipo en el curso.»), `CERTIFICATE_REVOKED` (409, «El certificado está revocado.»), `CERTIFICATE_ENDORSEMENT_LOCKED` (409, «No se puede retirar el visto bueno: ya se emitió su certificado.»), con sus textos en inglés.
- Respaldo: `certificate_template` y `certificate` en `CertificateBackupContributor` (orden 70 > asset 30; `certificate` ordenado por `t.issued_at, t.id`); `certificate_check`, `certificate_order` y `certificate_sweep` a `excluded` («cola y estado de trabajo, no datos de la institución»). **Ruling 13:** `event_meeting_join` sale de `excluded` y entra en `CalendarBackupContributor` después de `event`, con `withRowFilter("t.event_id IS NOT NULL")`.

- [ ] **Step 1: Write the failing test** `CertificateIssueSchemaTest`: `newTablesHaveForcedRls()` (las cinco); `codeIsUniqueAcrossTenants()` (insertar el mismo `code` en dos instituciones falla con violación de unicidad); `onlyOneValidPerCourseUserAndType()` (segundo VALID falla; un REVOKED más un VALID se aceptan); `certificatePurposeIsAllowed()` (una fila `asset` con `purpose='CERTIFICATE'` se acepta). Y en `BackupFlowTest`: `meetingJoinsWithEventTravel()` — respaldo y restauración llevan las filas con `event_id` y omiten las que no lo tienen.
- [ ] **Step 2: Run** `cd backend && ./mvnw -B -q test -Dtest='CertificateIssueSchemaTest,BackupFlowTest'` — Expected: FAIL.
- [ ] **Step 3: Implement** V52, los `ErrorCode` con sus mensajes, `RlsInvariantTest.EXPECTED`, los dos contribuidores y la lista `excluded`.
- [ ] **Step 4: Run** `./mvnw -B -q test -Dtest='CertificateIssueSchemaTest,BackupFlowTest,CertificateBackupTest,RlsInvariantTest,MigrationHeaderTest,MessageBundlesTest'` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(certificados): V52 con plantillas, emitidos, cola y respaldo de las entradas a sesiones`

### Task 2: Puertas de archivos, tema, eventos y visibilidad

**Files:**
- Modify: `L/storage/Assets.java`, `L/storage/AssetPurpose.java`, `L/storage/internal/{AssetService,AssetImporter,AssetTypePolicy}.java`; Create `L/theming/ThemeAssets.java` (+ impl. en `theming/internal`); Create `L/material/ItemCompleted.java` (+ publicar en `material/internal/ProgressService`); Create `L/calendar/MeetingJoined.java` (+ publicar en `calendar/internal/MeetingService`); Modify `L/enrollment/CourseGroups.java`, `L/enrollment/internal/CourseGroupQueries.java`; Modify `L/certificate/internal/CertificateService.java` (usar `visibleStudents`)
- Test: `T/storage/internal/ServerStoredAssetTest.java`, `T/material/internal/ItemCompletedEventTest.java`, `T/calendar/internal/MeetingJoinedEventTest.java`, `T/enrollment/internal/VisibleStudentsTest.java`

**Interfaces:**
- Produces:
```java
// storage
AssetView store(byte[] content, ImportRequest request);   // fila READY + objeto; tamaño ≤ maxBytes del propósito
InputStream open(UUID assetId);                           // bytes de un asset READY del tenant; 404 si no
enum AssetPurpose { …, CERTIFICATE }                      // solo application/pdf, PRIVATE, no cuenta en la cuota, máx. 5 MB
// theming
public interface ThemeAssets { Optional<UUID> logoAssetId(); }
// material
public record ItemCompleted(UUID courseId, UUID itemId, UUID userId) { }   // al pasar de no completado a completado (AUTO y MANUAL)
// calendar
public record MeetingJoined(UUID eventId, UUID courseId, UUID userId) { }  // en cada MeetingService.join de un evento de curso
// enrollment
/** Solo estudiantes: sin restricción, todos los pedidos que sean estudiantes del curso; con restricción, los que comparten paralelo con el docente. Sin excepción de personal (Ruling 14). Cualquier estado de matrícula. */
Set<UUID> visibleStudents(UUID viewerId, UUID courseId, Collection<UUID> userIds);
```
- [ ] **Step 1: Write the failing tests:** `ServerStoredAssetTest` (`store` crea READY PRIVATE `CERTIFICATE` y `open` devuelve los mismos bytes; contenido no PDF → 422; propósito no cuenta en `QuotaService`); `ItemCompletedEventTest` (completar a mano, por umbral de vídeo y por `activityParticipated` publica una vez; completar uno ya completado no publica; descompletar no publica); `MeetingJoinedEventTest` (unirse a la sesión de un evento de curso publica con `courseId`; un evento de institución sin curso no publica); `VisibleStudentsTest` (docente restringido al A: un estudiante del B que además tiene matrícula de «Profesor» en el curso **no** sale; sin restricción salen todos los estudiantes pedidos y ningún no-estudiante). Ajustar `CertificateParticipantsFlowTest` con ese caso para lista y visto bueno.
- [ ] **Step 2: Run** esas clases — Expected: FAIL.
- [ ] **Step 3: Implement.** `store` reutiliza la clave canónica y `register` de `AssetImporter`; `AssetTypePolicy` con un conjunto `{"application/pdf"}` para `CERTIFICATE`; `maxBytes` 5 MB. `CertificateService` cambia `visiblePeople` por `visibleStudents` en lista y visto bueno (`AttendanceService` sigue con `visiblePeople`).
- [ ] **Step 4: Run** lo mismo y `-Dtest='*Asset*,*Storage*,*Progress*,*Meeting*,*CourseGroup*,Certificate*,ModularityTest'` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(certificados): puertas de archivo, tema, eventos de persona y visibilidad solo de estudiantes`

### Task 3: `CertificateRenderer` (PDF puro)

**Files:**
- Create: `L/certificate/internal/render/{CertificateRenderer,CertificateSnapshot,CertificateStyle,FitText,QrDrawer}.java`, `backend/src/main/resources/fonts/` (Noto Sans y Noto Serif Regular/Bold/Italic + `OFL.txt`)
- Modify: `backend/pom.xml`
- Test: `T/certificate/internal/render/CertificateRendererTest.java`, `FitTextTest.java`

**Interfaces:**
- Produces:
```java
enum CertificateStyle { CLASSIC, MODERN, SOBER, BAND }
record Signature(byte[] image /* PNG o JPEG, puede ser nulo */, String name, String role) { }
record CertificateSnapshot(String locale, String type /* PARTICIPATION|APPROVAL */, String institutionName, String participantName,
        String nationalIdOrNull, String courseName, BigDecimal hoursOrNull, LocalDate startOrNull, LocalDate endOrNull,
        Integer gradePercentOrNull, String periodNameOrNull, LocalDate issuedOn, String code, String verificationUrl,
        CertificateStyle style, String accentColor, byte[] logoOrNull, List<Signature> signatures, String footerOrNull) { }
final class CertificateRenderer { byte[] render(CertificateSnapshot s); }   // A4 horizontal, una página
final class FitText { static float size(PDFont f, String text, float maxWidth, float maxSize, float minSize); static List<String> lines(PDFont f, String text, float maxWidth, float size, int maxLines); }
```
Texto fijo del título: «CERTIFICADO DE PARTICIPACIÓN» / «CERTIFICADO DE APROBACIÓN» (en): «CERTIFICATE OF PARTICIPATION» / «CERTIFICATE OF COMPLETION»; fechas con el formato largo del idioma. Las imágenes se dibujan con `PDImageXObject.createFromByteArray` dentro de su caja conservando proporción. QR con `QRCodeWriter` nivel M, dibujado módulo a módulo como rectángulos. Fechas de creación del PDF fijas a `issuedOn` y `/ID` fijo derivado del código, para que dos renders iguales den bytes iguales.

- [ ] **Step 1: Write the failing tests:** `rendersOneA4LandscapePage()` (PDFBox lo abre, 1 página, 842×595 pt); `textIsExtractable()` (`PDFTextStripper` encuentra nombre con tildes y eñe, curso, código y el título del tipo); `qrEncodesTheVerificationUrl()` (rasterizar con `PDFRenderer` a 150 dpi en modo headless y decodificar con ZXing → la URL; si el entorno no puede rasterizar, comprobar el número de rectángulos del QR); `deterministic()` (dos renders del mismo snapshot → mismo SHA-256); `longNameShrinksThenWraps()` (`FitTextTest`: 120 caracteres → tamaño ≥ mínimo y ≤ 2 líneas, cada una cabe en el ancho); `everyStyleRenders()` (los 4 estilos con y sin logo, con 0 y 3 firmas, sin cédula y con cédula); `missingOptionalDataOmitsLines()` (sin horas ni fechas no aparece «horas» ni la línea de fechas).
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='CertificateRendererTest,FitTextTest'` — Expected: FAIL.
- [ ] **Step 3: Implement** con PDFBox (`PDType0Font.load` desde `/fonts/*.ttf`, cargadas por documento). Diseño de los estilos a cargo del implementador dentro de esta regla: CLASSIC (serif, doble marco del acento), MODERN (sans, bloque de acento arriba a la izquierda), SOBER (sans, una línea fina de acento), BAND (sans, banda vertical de acento a la izquierda con el logo).
- [ ] **Step 4: Run** lo mismo — Expected: PASS. Guardar en el informe un PDF de muestra de cada estilo (ruta en el espacio de trabajo) para la revisión.
- [ ] **Step 5: Commit** `feat(certificados): PDF con cuatro estilos, QR y fuentes incrustadas`

### Task 4: Plantillas y vista previa

**Files:**
- Create: `L/certificate/internal/{TemplateStore,TemplateService}.java`, `L/certificate/internal/web/TemplateController.java`
- Modify: `L/certificate/internal/CertificateService.java` (`templateId` en ajustes)
- Test: `T/certificate/internal/TemplateFlowTest.java`

**Interfaces:**
- Produces (todo con `certificate:manage` salvo la lista, que también admite `certificate:issue` para elegir plantilla en un curso):
  - `GET /api/tenant/certificate-templates` → `[TemplateView{id,name,style,accentColor,logoAssetId,logoUrl,signatures:[{assetId,url,name,role}],showHours,showDates,showGrade,showPeriod,showNationalId,footerText,isDefault,usedBy:int}]`.
  - `POST` / `PUT /{id}` con `TemplateInput{name, style, accentColor, logoAssetId|null, signatures (≤3: assetId|null, name ≤80, role ≤80), show*, footerText ≤120, isDefault}`; `DELETE /{id}` (409 `CERTIFICATE_TEMPLATE_IN_USE` si algún curso la usa, o si es la por defecto y algún curso usa la por defecto: hay que marcar otra antes).
  - `POST /api/tenant/certificate-templates/preview` con `{template: TemplateInput, type}` → `application/pdf` con un participante de ejemplo («María Fernanda López Andrade», curso «Seguridad y salud ocupacional», 40 h, nota 82 %, código `XXXX-XXXX-XXXX`).
  - `PUT /api/tenant/courses/{courseId}/certificate` acepta `templateId` (nulo = por defecto); `CertificateSettings.templateId`.
  - Sin ninguna plantilla guardada, la institución usa una **por defecto implícita**: CLASSIC, acento `#0f3d63`, logo del tema, sin firmas, horas y fechas encendidas.
  - Imágenes: logo y firmas deben ser assets PUBLIC `BRANDING` READY de la institución con tipo `image/png` o `image/jpeg` → si no, 422 `CERTIFICATE_TEMPLATE_IMAGE_INVALID`. El logo nulo usa el del tema (`ThemeAssets.logoAssetId`) si es PNG o JPEG; si no, el PDF muestra el nombre de la institución en su lugar.

- [ ] **Step 1: Write the failing test** `TemplateFlowTest`: CRUD completo; `onlyOneDefault()` (marcar otra por defecto desmarca la anterior); `deleteInUseIs409()`; `svgLogoIs422()`; `moreThanThreeSignaturesIs422()` (`VALIDATION`); `previewReturnsAPdf()` (200, `application/pdf`, PDFBox lo abre); `teacherCannotManage()` (403); `courseUsesTheChosenTemplate()` (PUT del curso con `templateId` y GET lo devuelve).
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=TemplateFlowTest` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** lo mismo y `-Dtest='Certificate*,Template*'` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(certificados): plantillas de la institución con vista previa`

### Task 5: Emitir, regenerar y revocar

**Files:**
- Create: `L/certificate/internal/{IssuedStore,CodeGenerator,SnapshotBuilder,IssuanceService,CertificateNotificationTypes}.java`, `L/certificate/internal/web/IssuanceController.java`
- Modify: `L/certificate/internal/CertificateService.java` (bloquear retirar visto bueno), `messages{,_en}.properties`
- Test: `T/certificate/internal/IssuanceFlowTest.java`, `CodeGeneratorTest.java`

**Interfaces:**
- Produces:
```java
// CodeGenerator: 12 caracteres del alfabeto Crockford sin I L O U ("0123456789ABCDEFGHJKMNPQRSTVWXYZ"), SecureRandom, agrupados "XXXX-XXXX-XXXX"; normalize(String) → mayúsculas sin espacios ni guiones, O→0, I/L→1.
enum CertificateType { PARTICIPATION, APPROVAL }
record IssuedRef(UUID id, String code, String status, Instant issuedAt) { }
// IssuanceService
IssuedRef issue(UUID courseId, UUID userId, CertificateType type, boolean manual, String note, UUID actorOrNull);   // reintenta el código ante colisión (máx. 5)
IssuedRef regenerate(UUID certificateId, UUID actor);   // mismo código e issued_at; plantilla y datos actuales; borra el PDF anterior
void revoke(UUID certificateId, String reason, UUID actor);
```
- `SnapshotBuilder` toma: nombre visible y cédula del participante (`UserAccounts`), curso (`Courses`: nombre, horas, fechas; nombre del periodo si `show_period`), nota (`CertificateEvaluator`, solo aprobación), institución (`TenantLookup`/`TenantInfo`: nombre e idioma; `verificationUrl = "https://" + primaryHostname + "/verificar/" + code`), plantilla del curso (o la por defecto) e imágenes (`Assets.open`). Lo impreso se guarda en `snapshot` (sin bytes de imágenes: ids de asset).
- Endpoints (`/api/tenant/courses/{courseId}/certificate`), con `certificate:issue` y `visibleStudents` salvo revocar:
  - `POST /issue` `{userId, type, note?}` → 201 `IssuedRef`: emisión manual de una persona (cumpla o no; `manual=true`); 409 `CERTIFICATE_ALREADY_ISSUED` si ya hay uno vigente de ese tipo; la persona debe ser estudiante del curso (cualquier estado) → si no, 404.
  - `POST /certificates/{id}/regenerate` → 200 `IssuedRef`; 409 `CERTIFICATE_REVOKED` si está revocado.
  - `POST /api/tenant/certificates/{id}/revoke` `{reason}` (1..500) → 204, con `certificate:manage`; revocar dos veces → 409 `CERTIFICATE_REVOKED`.
- Aviso `certificate.issued` (`NotificationMode.ALL`, enlace `/profile/certificates`, params: tipo traducido y curso) al emitir (automática o manual, también en bloque); regenerar y revocar no avisan. Las seis claves por idioma.
- `PUT …/endorsements` con `endorsed:false` para alguien con un certificado VALID cuyo curso exige visto bueno → 409 `CERTIFICATE_ENDORSEMENT_LOCKED` (todo o nada).

- [ ] **Step 1: Write the failing tests:** `CodeGeneratorTest` (formato, alfabeto, `normalize("k7p3 9qx2-m4td")`, `normalize("O1L")` → `"011"`); `IssuanceFlowTest`: `manualIssueCreatesPdfAndNotifies()` (fila VALID, `pdf_asset_id` con PDF que contiene el nombre, aviso al participante); `secondValidIs409()`; `snapshotIsFrozen()` (cambiar la plantilla y el nombre del usuario no cambia el PDF ni el `snapshot`; regenerar sí, con el mismo `code` e `issued_at` y `regenerated_by`); `revokeKeepsRecordAndPdf()`; `revokeNeedsManage()` (profesor → 403); `restrictedTeacherCannotIssueOtherGroup()` (404, incluye el caso «personal» de Ruling 14); `endorsementRetractLocked()`; `closedPeriodStillIssues()`; `deletedCourseKeepsCertificates()` (borrar el curso deja `course_id` nulo y el certificado sigue con su `snapshot`).
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='IssuanceFlowTest,CodeGeneratorTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.** Cada emisión en su transacción: snapshot → `CertificateRenderer.render` → `Assets.store` → insertar fila; si algo falla, no queda fila.
- [ ] **Step 4: Run** lo mismo y `-Dtest='Certificate*,Template*,Issuance*'` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(certificados): emitir, regenerar y revocar con PDF y aviso`

### Task 6: Cola, disparadores y trabajo

**Files:**
- Create: `L/certificate/internal/{CheckQueue,CertificateTriggers,CertificateJobs,CertificateScheduler,OrderStore}.java`
- Modify: `L/certificate/internal/web/IssuanceController.java` (órdenes en bloque), `backend/src/main/resources/application.yml` (`app.certificate.*`)
- Test: `T/certificate/internal/AutoIssueFlowTest.java`, `BulkOrderFlowTest.java`

**Interfaces:**
- `CertificateTriggers` (`@EventListener`, síncrono) encola `(courseId, userId)` en `certificate_check` (`ON CONFLICT DO NOTHING`) **solo si el curso tiene algún tipo activo** al recibir: `ItemCompleted`, `AssignmentSubmitted`, `AssignmentGraded`, `MeetingJoined` y el visto bueno dado (`CertificateService.endorse` con `endorsed:true`). Nada más encola.
- Barrido de cierres (`CertificateJobs.sweepClosedAssignments(Instant now)`): con `certificate_sweep.closed_until` (al primer uso, `now`), busca tareas obligatorias vivas de cursos con aprobación activa cuyo cierre (corte, o entrega si no hay corte) cae en `(closed_until, now]`, y encola a sus estudiantes sin entrega; luego `closed_until = now`.
- Proceso de la cola (`CertificateJobs.processChecks(int max)`): `SELECT … FOR UPDATE SKIP LOCKED LIMIT max`, agrupa por curso, evalúa con `CertificateEvaluator` y emite (`IssuanceService.issue`, `manual=false`, actor nulo) cada tipo `QUALIFIED` para el que la persona **no tiene ningún certificado de ese tipo en el curso, vigente ni revocado**; borra la fila; si falla, `attempts++` y la deja (a los 5 intentos la borra y registra `WARN`).
- Órdenes en bloque: `POST /api/tenant/courses/{courseId}/certificate/orders` `{kind: "ISSUE_QUALIFIED"|"REGENERATE", type?: PARTICIPATION|APPROVAL, userIds?: [..] (≤500)}` → 202 `{orderId}`; `ISSUE_QUALIFIED` = todos los visibles `QUALIFIED` sin certificado vigente **ni revocado** de ese tipo (o los dos tipos si `type` es nulo), restringidos a `userIds` si viene; `REGENERATE` = los vigentes de `userIds` (o de todo el curso). `GET …/orders/{id}` → `{status, done, failed}`. `certificate:issue`; visibilidad con `visibleStudents` al crear la orden.
- `CertificateScheduler`: `@Scheduled(fixedDelayString="${app.certificate.process-delay:PT30S}", initialDelayString="${app.certificate.initial-delay:PT45S}")`, por institución activa: `sweepClosedAssignments`, `processChecks(${app.certificate.checks-per-tick:100})`, `processOrders(${app.certificate.order-items-per-tick:50})`, con `pg_try_advisory_xact_lock('certificate-jobs:'||tenant)` como `MaterialJobs`.

- [ ] **Step 1: Write the failing tests** (`AutoIssueFlowTest`, llamando a los métodos de `CertificateJobs` directamente bajo `TenantContext`):
  - `completingTheLastItemIssues()` — participación activa; el alumno completa el último obligatorio → tras `processChecks` tiene un VALID y un aviso.
  - `staffChangesNeverIssue()` — un alumno con todo completo salvo un ítem; el profesor quita la marca «obligatorio» de ese ítem; luego despublica otro y cambia la configuración → la cola está vacía y no hay certificado; `ISSUE_QUALIFIED` sí lo emite.
  - `activationDoesNotMassIssue()` — 3 alumnos ya cumplen; se activa la participación → cola vacía, 0 certificados, 0 avisos.
  - `alreadyQualifiedPersonActsAndGetsIt()` — uno de esos 3 completa un ítem no obligatorio → recibe su certificado.
  - `gradingTriggersApproval()` — aprobación al 70 %; calificar la última tarea con nota suficiente emite el de aprobación.
  - `closedWithoutSubmissionTriggers()` — una tarea obligatoria cuyo corte pasa sin entrega; el barrido encola al alumno; con la nota alcanzada se emite el de aprobación (Ruling 11).
  - `endorsementTriggers()` — visto bueno requerido; darlo encola y emite.
  - `meetingJoinTriggers()` — asistencia mínima 100 %; entrar a la última sesión celebrada encola y emite.
  - `revokedIsNotReissued()` — revocado y vuelve a cumplir tras un acto → no se emite; la verificación del código viejo sigue «Revocado».
  - `failedRenderRetriesThenGivesUp()` — con `Assets.store` fallando 5 veces la fila desaparece y no hay certificado.
  - `BulkOrderFlowTest`: `issueQualifiedIssuesOnlyQualifiedWithoutAnyCertificate()`, `regenerateKeepsCodes()`, `restrictedTeacherOrderOnlyHisStudents()`, `orderProgressIsReported()`.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='AutoIssueFlowTest,BulkOrderFlowTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** lo mismo y `./mvnw -B clean test` — Expected: BUILD SUCCESS (salvo las intermitentes conocidas, repetidas solas en verde).
- [ ] **Step 5: Commit** `feat(certificados): emisión automática por actos de la persona y órdenes en bloque`

### Task 7: Lecturas: lista, «Mis certificados», institución y PDF

**Files:**
- Create: `L/certificate/internal/web/{MyCertificatesController,InstitutionCertificatesController}.java`
- Modify: `L/certificate/internal/CertificateService.java` (`ParticipantRow` y `MyCertificateStatus` con lo emitido), `L/material/internal/CourseCompletionQueries.java` (proyección ligera en vez de entidades completas)
- Test: `T/certificate/internal/CertificateReadsFlowTest.java`

**Interfaces:**
- `ParticipantRow` y `MyCertificateStatus` ganan `participationCertificate: IssuedRef|null` y `approvalCertificate: IssuedRef|null` (el más reciente de cada tipo: vigente o, si no hay, revocado).
- `GET /api/tenant/me/certificates` → `[{id, code, type, status, courseName, hours, issuedAt, verificationUrl}]` (del `snapshot`), los revocados incluidos.
- `GET /api/tenant/certificates?q=&status=&courseId=&from=&to=&page=&size=` (`certificate:manage`) → página `{items:[{id, code, type, status, participantName, courseName, issuedAt, manual, revokedAt}], total}`; `q` busca en código normalizado, nombre y curso del `snapshot`; `size` ≤ 100.
- `GET /api/tenant/certificates/{id}/pdf` → 302 a la URL firmada (`Assets.downloadUrl(pdf, inline=true)`): el propio participante si está VALID, quien tiene `certificate:issue` en el curso (con `visibleStudents`) o `certificate:manage`; revocado → 409 `CERTIFICATE_REVOKED` para el participante.
- `CourseCompletion.requiredLiveItems` lee solo las columnas necesarias (sin `page_html` ni `page_doc`).

- [ ] **Step 1: Write the failing test** `CertificateReadsFlowTest`: fila y `/me` con los dos `IssuedRef`; `myCertificatesListsMine()` (y no los de otros); `institutionListSearchesAndPages()` (por código con y sin guiones, por nombre, por estado; paginación); `pdfAccessRules()` (participante VALID 302, revocado 409, otro alumno 404, profesor del curso 302, docente restringido de otro paralelo 404, administrador 302).
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=CertificateReadsFlowTest` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** lo mismo y `-Dtest='Certificate*,CourseCompletion*'` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(certificados): lo emitido en la lista y en «Tu certificado», «Mis certificados», lista de la institución y PDF`

### Task 8: Verificación pública

**Files:**
- Create: `L/certificate/internal/web/PublicCertificateController.java`
- Modify: `L/tenancy/TenantLookup.java`, `L/tenancy/internal/resolve/{TenantResolver,TenantContextFilter}.java`, `L/auth/internal/security/{RateLimitFilter,RateLimitProperties}.java`, `backend/src/main/resources/application.yml`, `src/test/resources/application-test.yml` si hace falta
- Test: `T/certificate/internal/PublicVerificationFlowTest.java`

**Interfaces:**
- `TenantLookup.resolveHostForVerification(String host)` → `Optional<UUID>` que acepta instituciones `ACTIVE` y `SUSPENDED` (no `PENDING`), con su propia caché. `TenantContextFilter` lo usa solo si la ruta normalizada empieza por `/api/public/certificates/` y no tiene trucos de ruta (`;`, `%`, `\`, `//`, `/./`, `/../`, como `MaintenanceFilter.isTrick`).
- `GET /api/public/certificates/{code}` → 200 `{status:"VALID"|"REVOKED", type, participantName, nationalIdMasked|null, courseName, hours|null, start|null, end|null, issuedAt, revokedAt|null, code, institution:{name, logoUrl}}`; código inexistente o de otra institución → 404 con el mismo cuerpo; `nationalIdMasked` = `"•••••• " + últimos 4` y solo si la plantilla del certificado la imprimía; nunca el motivo de revocación. `Cache-Control: no-store`. Código normalizado con `CodeGenerator.normalize`.
- `GET /api/public/certificates/{code}/pdf` → 200 `application/pdf` en línea (bytes por `Assets.open`) solo si VALID; si no, 404.
- Límite: clave `GET /api/public/certificates/*`, `app.rate-limit.certificate-verify-per-minute` (por defecto 30) por IP.

- [ ] **Step 1: Write the failing test** `PublicVerificationFlowTest`: válido, revocado (sin PDF), inexistente (404), de otra institución por su host (404), cédula enmascarada solo si la plantilla la mostraba, código en minúsculas con espacios encuentra el certificado, **institución suspendida responde 200 y el resto de su API sigue 404**, institución `PENDING` 404, el 31.º GET en un minuto desde la misma IP → 429, `Cache-Control: no-store`.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=PublicVerificationFlowTest` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** lo mismo y `-Dtest='*Tenant*,*RateLimit*,*Maintenance*,Certificate*'` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(certificados): verificación pública por código, también con la institución suspendida`

### Task 9: Frontend: administración de certificados

**Files:**
- Create: `frontend/src/app/tenant/(app)/admin/certificates/{page.tsx,lazy.tsx,certificates-admin-view.tsx,templates-list.tsx,template-editor.tsx,issued-list.tsx}` (+ tests), `frontend/src/lib/certificates/admin-api.ts`, `admin-hooks.ts`
- Modify: `frontend/src/components/app/tenant-shell.tsx` (entrada con `certificate:manage`, icono de certificado), `messages/{es,en}.json` (`nav.certificates`, `certificates.admin.*`)

Pantalla (spec §5, §8.3; boceto 1, opción A): página con `requireCapability('/admin/certificates', 'certificate:manage', …)` y dos pestañas, **Plantillas** y **Emitidos**. Plantillas: lista con «Por defecto», «Usada por N cursos», editar, duplicar, borrar (con el error 409 traducido). Editor (diferido): nombre, estilo (4 tarjetas con miniatura dibujada en CSS, sin imágenes), color de acento, logo («Usar el logo de la institución» o subir PNG/JPEG con el patrón de `admin/theme/brand-uploader.tsx`, `uploadAsset(file,'PUBLIC')`), hasta 3 firmas (imagen, nombre, cargo), interruptores de datos, texto libre (≤120), «Plantilla por defecto», y **vista previa**: botón «Actualizar vista previa» que pide `POST …/preview` y muestra el PDF en un `<iframe>` con `URL.createObjectURL` (añadir `blob:` a `frame-src` del CSP solo si hace falta, con comentario y prueba de `csp.test.ts`), con selector «Participación / Aprobación». Emitidos: búsqueda (código, nombre o curso), filtros de estado y fechas, tabla paginada (código, participante, curso, tipo, fecha, manual, estado), «Revocar» con diálogo de motivo obligatorio, «Ver PDF», «Exportar CSV» de la página actual (BOM y `;`, protegido contra fórmulas como `lib/certificates/csv.ts`).

- [ ] **Step 1: Write the failing tests:** vista con las dos pestañas; crear y guardar una plantilla (cuerpo exacto del POST); SVG rechazado en el cliente con el mismo texto que el servidor; más de 3 firmas no se ofrecen; vista previa pide el PDF y pinta el iframe; borrar en uso muestra el 409; emitidos: búsqueda por código, revocar exige motivo y llama al endpoint; axe y 320 px de etiquetas apiladas; la entrada del menú solo con `certificate:manage`.
- [ ] **Step 2: Run** `pnpm vitest run src/app/tenant/\(app\)/admin/certificates src/lib/certificates` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `pnpm vitest run`, `pnpm typecheck`, `pnpm lint`, `pnpm build` — Expected: PASS y presupuesto en verde (la ruta nueva bajo 300 KB).
- [ ] **Step 5: Commit** `feat(certificados): administración con plantillas, vista previa y emitidos`

### Task 10: Frontend: emisión en el curso y recuadro

**Files:**
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/certificates/{participants-table,settings-form,certificates-view}.tsx` (+ diálogos diferidos `issue-dialog.tsx`, `revoke-dialog.tsx`), `frontend/src/lib/certificates/{api,hooks,types}.ts`, `frontend/src/app/tenant/(app)/courses/[id]/certificate-card.tsx`, `frontend/src/lib/material/hooks.ts` (`moveItem` invalida `['certificates', curso]`), `messages/{es,en}.json`

- Lista: columna «Certificado» por tipo activo con el estado emitido («Emitido K7P3…», «Revocado») o el de la entrega 1; acciones por fila: «Emitir a mano» (diálogo: tipo, nota opcional, aviso si no cumple), «Regenerar», «Ver PDF», «Revocar» (solo con `certificate:manage`, diálogo con motivo). Barra: «Emitir a todos los que cumplen (N)» y «Regenerar seleccionados» → orden en bloque y aviso con el progreso (`GET orders/{id}` cada 2 s hasta terminar).
- Configuración: selector de plantilla (lista de la institución; «Por defecto»).
- Recuadro «Tu certificado»: con certificado vigente, «Descargar PDF» y «Ver verificación»; con revocado, «Tu certificado fue revocado»; **en un curso solo de aprobación, sin «Te falta completar» ni barra cuando ningún tipo activo está «En curso»** (menor de la re-revisión final de la entrega 1). Todo dentro del chunk diferido del recuadro.

- [ ] **Step 1: Write the failing tests:** acciones por fila según permisos; emitir a mano llama a `POST /issue` con tipo y nota; «Emitir a todos» crea la orden y muestra el progreso hasta «Terminada»; revocar exige motivo; selector de plantilla guarda `templateId`; recuadro con vigente/revocado/solo aprobación; `moveItem` invalida certificados; axe.
- [ ] **Step 2: Run** las pruebas tocadas — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `pnpm vitest run`, `pnpm typecheck`, `pnpm lint`, `pnpm build` — Expected: PASS; `/tenant/courses/[id]` dentro de su techo.
- [ ] **Step 5: Commit** `feat(certificados): emitir, regenerar y revocar desde el curso; el recuadro muestra lo emitido`

### Task 11: Frontend: «Mis certificados» y verificación pública

**Files:**
- Create: `frontend/src/app/tenant/(app)/profile/certificates/{page.tsx,my-certificates-view.tsx}` (+ tests), `frontend/src/lib/certificates/{linkedin.ts,verify-server.ts}`, `frontend/src/app/tenant/verificar/page.tsx`, `frontend/src/app/tenant/verificar/[codigo]/page.tsx` (+ tests), `frontend/src/app/api/public/certificates/[code]/pdf/route.ts`
- Modify: `frontend/src/components/app/user-menu.tsx` (ítem «Mis certificados» solo en el shell de la institución), `messages/{es,en}.json`

- «Mis certificados» (spec §8.1; boceto 2): lista con curso, tipo, horas y fecha; «Descargar PDF» (enlace al endpoint de PDF), «Copiar enlace de verificación», «Añadir a LinkedIn» (`https://www.linkedin.com/profile/add?startTask=CERTIFICATION_NAME&name=<tipo y curso>&organizationName=<institución>&issueYear=<año>&issueMonth=<mes>&certUrl=<verificación>&certId=<código>`); los revocados como tales y sin descarga. Vacío: «Aún no tienes certificados».
- `/verificar` (formulario de código con `AuthLayout`) y `/verificar/[codigo]` (spec §7; boceto 1 de pantallas): datos por `fetchBackend('/api/public/certificates/{code}')` en el servidor sin caché; «✓ Certificado válido» o «✕ Revocado el …», datos, cédula enmascarada si viene, «Ver PDF» (ruta `app/api/public/certificates/[code]/pdf` que reenvía host y `BFF_PROXY_TOKEN`, como el feed del calendario) solo si es válido; inexistente: «No encontramos ese certificado» con 404; `robots: { index: false, follow: false }`.

- [ ] **Step 1: Write the failing tests:** enlace de LinkedIn con los parámetros exactos y codificados; copiar enlace; revocado sin descarga; página de verificación válida, revocada y no encontrada (con `notFound`), metadatos `noindex`; formulario normaliza y navega; ruta de PDF reenvía cabeceras; menú muestra «Mis certificados» en el shell de institución; axe.
- [ ] **Step 2: Run** — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `pnpm vitest run`, `pnpm typecheck`, `pnpm lint`, `pnpm build` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(certificados): «Mis certificados» con LinkedIn y verificación pública`

### Task 12: E2E, 320 px, runbook, changelog y memoria

**Files:**
- Modify: `frontend/e2e/certificates.spec.ts`, `frontend/e2e/mobile-reflow.spec.ts`, `docs/deploy.md` (§43 «Certificados, entrega 2 (V52)» y el despliegue conjunto con §42), `CHANGELOG.md`, `memory/context/estado-actual.md`, `memory/tasks/backlog.md`

- [ ] **Step 1: Write** la e2e: el administrador crea una plantilla (estilo, color, firma) y la marca por defecto; el profesor activa participación; el alumno completa lo obligatorio y, tras el trabajo (esperar con sondeo de la API, tope 90 s), ve «Descargar PDF» en el recuadro y el certificado en «Mis certificados»; abre `/verificar/<código>` como visitante y ve «Certificado válido»; el administrador revoca con motivo y la verificación dice «Revocado»; «Emitir a todos» emite a otro alumno que ya cumplía; axe en administración, «Mis certificados» y verificación. 320 px: `admin: certificados`, `mis certificados`, `verificar` (visitante).
- [ ] **Step 2: Run** la e2e completa contra el backend de la rama sobre una base desechable — Expected: 0 fallos.
- [ ] **Step 3: Write** §43: V52, dependencias nuevas y fuentes (licencia OFL), qué cambia para el usuario (★: emisión automática solo por actos de la persona; quien ya cumplía la recibe al hacer algo; revocado no se reemite solo; verificación con la institución suspendida; correo y aviso al emitir; `event_meeting_join` ahora en el respaldo), orden de despliegue conjunto con §42 (V51 y V52), propiedades `app.certificate.*` y `app.rate-limit.certificate-verify-per-minute`, comprobaciones con sesión, vuelta atrás (V52 aditiva; los PDF quedan en el almacén), límites conocidos y pruebas. `CHANGELOG.md` en «Sin publicar». Memoria: frente C completo en la rama, cerrar en el backlog los obligatorios hechos.
- [ ] **Step 4: Run** `cd backend && ./mvnw -B clean test` (lo corre el controlador si hay backend de e2e en marcha) y `cd frontend && pnpm vitest run && pnpm typecheck && pnpm lint && pnpm build` — Expected: verde.
- [ ] **Step 5: Commit** `docs(certificados): e2e, runbook §43, changelog y memoria de la entrega 2`

---

## Decisiones de planificación (★ = las ve una persona)

1. **PDFBox 3.0.8 + ZXing core 3.5.4 + Noto (OFL) incrustadas**: licencias permisivas, sin AWT ni fuentes del sistema (la imagen solo trae `curl`), PDF determinista.
2. **Cola persistida de revisiones** alimentada solo por actos de la persona, en la misma transacción del acto (no se pierde); los actos del personal no existen para la cola, así que nunca emiten (spec §4.6).
3. ★ **Quien ya cumplía al activarse el certificado y luego hace algo en el curso recibe el suyo** sin esperar a «Emitir a todos».
4. ★ **Un revocado no se reemite solo**, ni por «Emitir a todos»: solo a mano, con código nuevo.
5. **Emisión de una persona, inmediata; en bloque y automática, por el trabajo** (cada 30 s), con progreso de la orden.
6. ★ **Imágenes de plantilla solo PNG o JPEG**; el logo del tema en SVG o WebP se sustituye por el nombre de la institución en el PDF.
7. ★ **Sin ninguna plantilla guardada hay una por defecto implícita** (clásica, logo del tema).
8. **Código global de 12 caracteres Crockford** (`XXXX-XXXX-XXXX`), normalizado al buscar; verificación en el dominio principal de la institución.
9. **Ruling 13**: `event_meeting_join` (solo filas con `event_id`) entra en el respaldo de calendario. **Ruling 14**: `CourseGroups.visibleStudents` sin excepción de personal en lista, visto bueno y emisión.
10. ★ **Curso borrado**: sus certificados siguen y se verifican (`course_id` nulo, datos en el `snapshot`).
11. **El correo del aviso no adjunta el PDF** (`EmailMessage` no admite adjuntos): enlaza a «Mis certificados».
12. **Lista de participantes sin paginar** (se mide y declara en §43; paginar queda para después); `requiredLiveItems` deja de cargar entidades completas.
