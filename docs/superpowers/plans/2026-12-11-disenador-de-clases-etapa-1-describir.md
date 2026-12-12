# Diseñador de clases con IA, etapa 1 (botón y pantalla «Describir») Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Un docente de una institución con el diseñador encendido ve «Diseñar con IA» en su unidad, llega a la pantalla Describir, guarda un borrador en el servidor y «Proponer plan» lo lleva a un paso 2 que solo avisa.

**Architecture:** Módulo backend nuevo `designer` (Spring Modulith) con tres tablas (`unit_design`, `unit_design_source`, `designer_access`, migración `V69`) y cuatro grupos de rutas: interruptor de plataforma, disponibilidad, borrador y fuentes. En el frontend, `lib/designer` (API, hooks, formulario), una ruta `…/units/[sectionId]/design`, el botón en `unit-view.tsx` y una tarjeta del interruptor en la consola de la plataforma.

**Tech Stack:** Spring Boot 4 / Java 21 / `JdbcClient` / PostgreSQL 17 con RLS / Flyway / Testcontainers; Next.js 16 / React 19 / TypeScript / TanStack Query / next-intl / Tailwind v4 / Vitest.

**Spec:** `docs/superpowers/specs/2026-12-11-disenador-de-clases-etapa-1-describir-diseno.md` (leerla antes de empezar; este plan la implementa y no repite sus tablas).

## Global Constraints

- Trabajo directo a `main`, sin rama ni PR (`CLAUDE.md`). Un commit por tarea; cada mensaje termina con `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`. No etiquetar ni desplegar.
- **Comentarios de código en inglés** con formato Natural Docs (`Class:` / `Function:` / `File:`, `Parameters:` / `Returns:` / `Throws:`, sin `@param` en Java): `docs/convencion-comentarios-natural-docs.md`. Textos de interfaz, errores y claves i18n en español (y su par en inglés en `en.json`).
- Valores del borrador (spec §5.3): objetivo ≤ 2000 caracteres al guardar y ≥ 20 para proponer plan; duración ∈ {1, 2, 3, 4, 6, 8} semanas, por defecto 2; nivel ≤ 60 caracteres, opcional; idioma ∈ {`es`, `en`}, por defecto `es`; tono ∈ {`WARM`, `FORMAL`, `MOTIVATING`}, por defecto `WARM`; apartados = subconjunto no vacío de `RESOURCES, ACTIVITIES, ASSESSMENT, PROJECT, LIVE`, por defecto los cinco.
- Fuentes (spec §5.4): tipo `TEXT`; título 1–120, texto 1–20 000 caracteres (tras recortar espacios); máximo 5 por unidad; la lectura del borrador devuelve título y número de palabras, nunca el texto.
- «Guardado» = `brief_saved_at` con fecha; una fila creada solo por una fuente es `saved: false`, no abre el paso 2 y no cuenta para heredar valores ni para las sugerencias de nivel.
- Códigos: interruptor apagado → 404 en las cuatro rutas del borrador (antes de mirar permisos); sin `course:update` → 403; curso en solo lectura al escribir → 409 `COURSE_READ_ONLY`; datos fuera de rango o sexta fuente → 422 `VALIDATION`; unidad inexistente → 404.
- Backend: tablas con `tenant_id` llevan RLS forzada con política `tenant_isolation` (como `V64`); `designer_access` queda fuera del respaldo; `unit_design` y `unit_design_source` entran. Los módulos existentes no pueden depender de `designer` (`ModularityTest`).
- Frontend: Node 24 (`export PATH=$HOME/.nvm/versions/node/v24.14.0/bin:$PATH`), componentes del sistema de diseño (`@/components/ui`), nada de colores literales fuera de la escala `iris` ya definida. Los contenedores `avmobile-*` que ya corren (puertos 3000 y 8080) son de otra sesión: no se paran.
- Comandos: backend `cd backend && ./mvnw -B -q test -Dtest=<Clase>`; frontend `cd frontend && pnpm vitest run <ruta>`.

## Review Focus

Entradas que la spec implica y ninguna tarea pensaría en probar sola; cada una tiene su prueba en la tarea que se indica.

1. Dos docentes agregan fuentes a la vez cuando ya hay 4: no puede haber 6 (Tarea 4).
2. Interruptor apagado con borradores ya guardados: todo da 404 y al reencender los datos siguen intactos (Tareas 2 y 3).
3. Heredar valores: solo de borradores guardados, solo del mismo curso, nunca de otra institución (Tarea 3).
4. Límites exactos: objetivo de 2000 y de 2001 caracteres, texto de 20 000 y de 20 001, título o texto de solo espacios, saltos de línea y emojis en el conteo de palabras (Tareas 3 y 4).
5. `?step=plan` escrito a mano con un borrador sin guardar o inválido: vuelve a Describir (Tarea 7).

---

### Task 1: Migración V69, módulo `designer` y registro en las pruebas de esquema

**Files:**
- Create: `backend/src/main/resources/db/migration/V69__designer.sql`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/designer/package-info.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/designer/internal/DesignerBackupContributor.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java` (añadir `"unit_design", "unit_design_source", "designer_access"` a `EXPECTED`)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/backup/internal/BackupFlowTest.java` (añadir `"designer_access"` al conjunto `excluded`, con su comentario «switch set by the platform: restoring must not change it»)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/designer/V69MigrationTest.java` (modelo: `scorm/internal/ScormSchemaTest.java`: JDBC con las credenciales de Flyway, un tenant, curso y unidad sembrados)

**Interfaces:**
- Produces: tablas y columnas de spec §5.6 más `brief_saved_at timestamptz NULL` en `unit_design`; `unit_design.created_by uuid` y `updated_by uuid` sin FK; `designer_access(tenant_id PK→tenant ON DELETE CASCADE, enabled boolean NOT NULL DEFAULT false, updated_at, updated_by uuid)`. `DesignerBackupContributor` registra `unit_design` (orden `t.section_id`) y `unit_design_source` (orden `t.section_id, t.created_at, t.id`) con un `getOrder()` posterior al del material (70) y anterior al de los cuestionarios (76): verificar con `grep -rn "getOrder" backend/src/main` que el número elegido (propuesto 72) está libre.

- [x] **Step 1: Escribir `V69MigrationTest` (falla: la migración no existe).** Pruebas: `unitDesignRejectsOutOfRangeValues` (duración 0 y 9, idioma `fr`, tono `LOUD`, bloques vacío y con un valor desconocido, objetivo de 2001 caracteres: cada uno `DataIntegrityViolationException`; el de 2000 pasa), `sourceLimitsAreChecked` (título vacío y de 121, texto vacío y de 20 001, `kind` distinto de `TEXT`), `designRowCannotPointToAnotherCourse` (FK compuesta `(section_id, course_id)`), `deletingTheSectionDeletesDraftAndSources`, `designerAccessCascadesWithTheTenant`, `newTablesAreProtectedByForcedRls` (otro tenant no ve las filas).
- [x] **Step 2: Ejecutar `./mvnw -B -q test -Dtest=V69MigrationTest`.** Esperado: falla (tabla inexistente).
- [x] **Step 3: Escribir `V69__designer.sql`** con la cabecera `-- compat: additive` y el estilo de `V64` (RLS `ENABLE` + `FORCE` + política `tenant_isolation` en las tres tablas); CHECKs que reflejan los rangos de «Global Constraints» (la duración en SQL es `BETWEEN 1 AND 8`; el conjunto exacto lo valida el servicio).
- [x] **Step 4: Crear `package-info.java`** (`@org.springframework.modulith.ApplicationModule(displayName = "Diseñador de clases")`, descripción en español como la de `quiz`) y `DesignerBackupContributor`.
- [x] **Step 5: Actualizar `RlsInvariantTest` y `BackupFlowTest`.**
- [x] **Step 6: Ejecutar `V69MigrationTest`, `RlsInvariantTest`, `BackupFlowTest` y `ModularityTest`.** Esperado: todas en verde.
- [x] **Step 7: Commit** `feat(designer): V69 tables for the class designer draft and its per-institution switch`.

### Task 2: Interruptor por institución (backend)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/designer/internal/DesignerAccessStore.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/designer/internal/web/PlatformDesignerController.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/designer/internal/web/DesignerAvailabilityController.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/designer/internal/web/DesignerSwitchTest.java` (modelo de arranque de plataforma: `tenancy/internal/web/PlatformTenantAdminTest.java`)

**Interfaces:**
- Produces: `DesignerAccessStore` (`@Component @Transactional`, `JdbcClient`): `boolean isEnabled()` (tenant del contexto; sin fila = `false`) y `void setEnabled(boolean enabled, UUID actor)` (upsert).
- Produces (HTTP): `GET` y `PUT /api/platform/tenants/{tenantId}/designer` con cuerpo `{"enabled": boolean}` y respuesta `{"tenantId": uuid, "enabled": boolean}`; `@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")` y `@ConditionalOnProperty(app.platform.admin-api-enabled)` como `PlatformMaintenanceController` (que es también el modelo: `TenantContext.runAs`, `requireTenant` → 404, y `settings.recordAudit(actor, "designer.access.update", null, "tenant=<id> enabled=<bool>")`). `GET /api/tenant/designer/availability` → `{"enabled": boolean}` para cualquier usuario autenticado de la institución.

- [x] **Step 1: Escribir `DesignerSwitchTest`.** Pruebas: `defaultsToOff` (disponibilidad `false` en una institución nueva), `platformAdminTurnsItOnAndOffAndItIsAudited` (PUT `true` → disponibilidad `true`; PUT `false` → `false`; existe la fila de auditoría `designer.access.update`, como lo comprueban las pruebas de mantenimiento), `switchIsPerInstitution` (encender una no enciende otra), `unknownTenantIs404`, `tenantAdminCannotUsePlatformEndpoint` (403), `availabilityRequiresLogin` (401).
- [x] **Step 2: Ejecutar la clase.** Esperado: falla (rutas inexistentes).
- [x] **Step 3: Implementar `DesignerAccessStore` y los dos controladores** con las firmas de arriba.
- [x] **Step 4: Ejecutar `DesignerSwitchTest` y `ModularityTest`.** Esperado: verde.
- [x] **Step 5: Commit** `feat(designer): per-institution switch managed from the platform console`.

### Task 3: Borrador: lectura, herencia, estado de la IA y guardado

**Files:**
- Create en `backend/src/main/java/cloud/aulasvirtuales/lms/designer/internal/`: `DesignViews.java`, `AiReadiness.java`, `DesignAccess.java`, `DesignDraftStore.java`, `DesignService.java`, `web/DesignController.java`, `web/DesignRequests.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/designer/internal/AiReadinessTest.java` (unitaria, sin Spring), `.../designer/DesignerTestSupport.java` (base de las pruebas de integración: institución provisionada con `TestFixtures`, curso y unidad por la API, un docente y un estudiante matriculados, el interruptor encendido; copiar la forma de `scorm/ScormFixtures.java`), `.../designer/internal/web/DesignDraftTest.java`

**Interfaces:**
- Produces (`DesignViews`, records): `Brief(String objective, int durationWeeks, String level, String language, String tone, List<String> blocks)`; `SourceView(UUID id, String kind, String title, int words)`; `DesignView(UUID sectionId, UUID courseId, boolean saved, Brief brief, List<SourceView> sources, List<String> levelSuggestions, AiReadiness.State ai, Instant updatedAt)` (`updatedAt` nulo sin fila). JSON: exactamente la forma del ejemplo de spec §5.7.
- Produces (`AiReadiness`, `@Component`): `enum State { READY, NOT_IN_PLAN, QUOTA_EXHAUSTED, NOT_CONFIGURED }` y `State current()`: primero que aplique: `!AiGateway.status().teacher()` → `NOT_CONFIGURED`; `Entitlements.current()` con `!aiEnabled()` y `quotasEnforced()` y `quotas().aiCalls().exhausted()` → `QUOTA_EXHAUSTED`; `!aiEnabled()` → `NOT_IN_PLAN`; si no, `READY`. No lanza.
- Produces (`DesignAccess`, `@Component`): `CourseView require(UUID sectionId, boolean write)`: interruptor apagado → `DomainException(NOT_FOUND)`; `Materials.section(sectionId, Instant.now())` vacío → 404; `!Materials.canEdit(courseId)` → `FORBIDDEN`; con `write`, `Courses.require(courseId).requireWritable()` después del permiso.
- Produces (`DesignDraftStore`, `@Component @Transactional`, `JdbcClient`): `Optional<Row> find(UUID sectionId)`; `void upsertBrief(UUID sectionId, UUID courseId, Brief b, UUID actor)` (inserta o reemplaza los seis campos y fija `brief_saved_at = now()`); `Optional<Brief> latestSavedBrief(UUID courseId)`; `List<String> levelsOfSavedBriefs(UUID courseId)` (distintos, no vacíos, el más reciente primero, máximo 8); `List<SourceView> sources(UUID sectionId)` (palabras calculadas en SQL, sin traer el texto).
- Produces (`DesignService`, `@Service`, sin transacción propia): `DesignView get(UUID sectionId)` (sin fila: valores por defecto con herencia de `latestSavedBrief` del mismo curso, `saved=false`, sin fuentes; con fila: lo guardado), `DesignView save(UUID sectionId, SaveDesign body)` (valida el conjunto de duraciones, idioma, tono y apartados → 422; recorta objetivo y nivel).
- Produces (HTTP, `DesignController`, `/api/tenant`, `@PreAuthorize("hasRole('USER')")`, `CacheControl.noStore()`): `GET /sections/{sectionId}/design` → 200 `DesignView`; `PUT /sections/{sectionId}/design` con `SaveDesign(String objective, int durationWeeks, String level, String language, String tone, List<String> blocks)` → 200 `DesignView` con `saved=true`. El campo `ai` lo rellena el servicio con `AiReadiness.current()`.

- [x] **Step 1: Escribir `AiReadinessTest`** con dobles de `AiGateway` y `Entitlements`: `readyWhenTeacherModelAndPlanAllowIt`, `notConfiguredWinsOverEverything`, `quotaExhaustedWhenPlanHasAiButAllowanceIsSpent`, `notInPlanWhenAiIsOffWithoutQuotaCause`.
- [x] **Step 2: Escribir `DesignerTestSupport` y `DesignDraftTest`.** Pruebas: `readWithoutRowReturnsDefaultsAndSavedFalse`, `saveThenReadReturnsWhatWasSaved` (`saved: true`, `updatedAt` presente), `secondSaveReplacesTheFirst`, `newUnitInheritsDurationLevelLanguageToneOfTheLatestSavedDraftOfTheSameCourse` (nunca objetivo ni fuentes), `inheritanceIgnoresUnsavedRowsOtherCoursesAndOtherInstitutions`, `levelSuggestionsComeFromSavedDraftsOfTheCourse`, `limitsAreExact` (objetivo 2000 ok / 2001 → 422; duración 5 y 7 → 422; nivel de 61 → 422; blocks vacío o con `FOO` → 422; objetivo de solo espacios se guarda como vacío), `studentGets403`, `unknownSectionIs404`, `readOnlyCourseGets409OnPutButTeacherCanStillGet`, `switchOffGives404OnGetAndPutAndDataSurvivesTurningItBackOn`, `otherInstitutionTeacherGets404`, `aiFieldIsOneOfTheFourStates`.
- [x] **Step 3: Ejecutar ambas clases.** Esperado: fallan (no compila / rutas inexistentes).
- [x] **Step 4: Implementar las clases de «Interfaces».** `DesignRequests.SaveDesign` lleva validación de forma (`@Size`, `@NotNull`); la regla de los conjuntos permitidos vive en `DesignService`.
- [x] **Step 5: Ejecutar `AiReadinessTest`, `DesignDraftTest`, `ModularityTest`.** Esperado: verde.
- [x] **Step 6: Commit** `feat(designer): read and save the unit design draft with inherited defaults and AI state`.

### Task 4: Fuentes de texto (backend)

**Files:**
- Modify: `designer/internal/DesignDraftStore.java`, `designer/internal/DesignService.java`, `designer/internal/web/DesignController.java`, `designer/internal/web/DesignRequests.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/designer/internal/web/DesignSourcesTest.java`

**Interfaces:**
- Consumes: `DesignAccess`, `DesignView`, `DesignService.get`, `DesignDraftStore.find` (Tarea 3).
- Produces (`DesignDraftStore`, transaccional): `void addSource(UUID sectionId, UUID courseId, Brief rowIfNew, String title, String body, UUID actor)`: en una sola transacción crea la fila de `unit_design` si no existe (con `rowIfNew`, `brief_saved_at` nulo, `ON CONFLICT DO NOTHING`), la bloquea con `SELECT … FOR UPDATE`, cuenta las fuentes y, si ya hay 5, lanza `DomainException(ErrorCode.VALIDATION)`; si no, inserta; `boolean removeSource(UUID sectionId, UUID sourceId)`.
- Produces (HTTP): `POST /sections/{sectionId}/design/sources` con `AddSource(String title, String body)` (`@NotBlank`, `@Size(max=120)` y `@Size(max=20000)`; el servicio recorta y exige 1 o más caracteres) → 201 con `DesignView`; `DELETE /sections/{sectionId}/design/sources/{sourceId}` → 200 con `DesignView` (404 si la fuente no es de esa unidad). Mismos permisos y códigos que `PUT` (escritura).

- [x] **Step 1: Escribir `DesignSourcesTest`.** Pruebas: `addingASourceCreatesAnUnsavedRowWithTheValuesTheReadWouldReturn` (`saved: false`, hereda del curso, `updatedAt` presente), `unsavedRowIsNotInheritedAndDoesNotFeedSuggestions`, `readNeverReturnsTheBody` (el JSON no contiene el texto), `wordCountHandlesNewlinesTabsAndEmoji` (`"hola  mundo\n\tuno 😀"` → 4), `titleAndBodyBoundaries` (120/121 y 20 000/20 001; solo espacios → 422), `sixthSourceIs422AndFifthIsOk`, `twoConcurrentAddsWithFourExistingEndWithFiveNeverSix` (dos hilos con `CountDownLatch`, como `scorm/internal/TrackConcurrencyTest.java`), `removeDeletesOnlyThatSource`, `removingAForeignSourceIs404`, `studentGets403`, `switchOffGives404`, `readOnlyCourseGets409`, `saveAfterSourceMarksTheDraftAsSaved`.
- [x] **Step 2: Ejecutar la clase.** Esperado: falla.
- [x] **Step 3: Implementar** `addSource`/`removeSource`, el servicio (que arma `rowIfNew` con la misma herencia que `get`) y las dos rutas.
- [x] **Step 4: Ejecutar `DesignSourcesTest`, `DesignDraftTest`, `ModularityTest`.** Esperado: verde.
- [x] **Step 5: Commit** `feat(designer): pasted-text sources for the unit design draft`.

### Task 5: `lib/designer` (tipos, API, hooks y reglas del formulario)

**Files:**
- Create: `frontend/src/lib/designer/types.ts`, `api.ts`, `hooks.ts`, `brief-form.ts`
- Test: `frontend/src/lib/designer/brief-form.test.ts`, `frontend/src/lib/designer/hooks.test.tsx`

**Interfaces:**
- Produces (`types.ts`): `DesignerAi = 'READY' | 'NOT_IN_PLAN' | 'QUOTA_EXHAUSTED' | 'NOT_CONFIGURED'`; `DesignTone = 'WARM' | 'FORMAL' | 'MOTIVATING'`; `DesignLanguage = 'es' | 'en'`; `DesignBrief { objective: string; durationWeeks: number; level: string; language: DesignLanguage; tone: DesignTone; blocks: ItemBlock[] }`; `DesignSource { id: string; kind: 'TEXT'; title: string; words: number }`; `DesignDraft { sectionId: string; courseId: string; saved: boolean; brief: DesignBrief; sources: DesignSource[]; levelSuggestions: string[]; ai: DesignerAi; updatedAt: string | null }`; constantes `DURATION_WEEKS = [1, 2, 3, 4, 6, 8] as const`, `TONES`, `LANGUAGES`, `MAX_SOURCES = 5`, `OBJECTIVE_MAX = 2000`, `OBJECTIVE_MIN_FOR_PLAN = 20`, `LEVEL_MAX = 60`, `SOURCE_TITLE_MAX = 120`, `SOURCE_BODY_MAX = 20000`.
- Produces (`api.ts`): `designerApi` con `get(sectionId): Promise<DesignDraft>` (`tenant/sections/{id}/design`), `save(sectionId, brief): Promise<DesignDraft>` (PUT), `addSource(sectionId, { title, body }): Promise<DesignDraft>` (POST `…/design/sources`), `removeSource(sectionId, sourceId): Promise<DesignDraft>` (DELETE), usando `api` de `@/lib/api/client` (rutas sin `/api` ni `/bff`, como `lib/scorm/api.ts`).
- Produces (`hooks.ts`): `designKey(sectionId)`; `useDesign(sectionId, initial: DesignDraft): DesignDraft` (`useQuery` con `initialData`, `staleTime: Infinity`); `useSaveDesign(sectionId)`, `useAddSource(sectionId)`, `useRemoveSource(sectionId)`: `useMutation` que al terminar escriben el `DesignDraft` devuelto en la caché con `setQueryData`.
- Produces (`brief-form.ts`): `countWords(text: string): number`; `isBriefDirty(a: DesignBrief, b: DesignBrief): boolean` (compara campo a campo, apartados sin importar el orden); `validateForPlan(brief: DesignBrief): { objective?: 'required' | 'tooShort'; blocks?: 'required' }` (objetivo recortado vacío → `required`, menor de 20 → `tooShort`; sin apartados → `required`; objetivo mayor de 2000 no se valida aquí: el campo lo limita con `maxLength`).

- [x] **Step 1: Escribir `brief-form.test.ts`.** Pruebas: `countWords` de vacío, solo espacios, `"a  b\nc"`; `isBriefDirty` ignora el orden de los apartados y detecta cada campo; `validateForPlan` con objetivo vacío, de 19, de 20 (ok) y con `blocks: []`.
- [x] **Step 2: Escribir `hooks.test.tsx`** (modelo: `lib/scorm` y `renderWithProviders`): `saveWritesTheReturnedDraftIntoTheCache`, `addSourceUpdatesTheSourceListWithoutTouchingTheBrief`, `removeSourceDropsIt`.
- [x] **Step 3: Ejecutar ambas.** Esperado: fallan (módulos inexistentes).
- [x] **Step 4: Implementar los cuatro archivos.**
- [x] **Step 5: Ejecutar `pnpm vitest run src/lib/designer` y `pnpm typecheck`.** Esperado: verde.
- [x] **Step 6: Commit** `feat(designer): frontend API, hooks and form rules for the unit design draft`.

### Task 6: Variante `ai` del botón y entrada en la página de la unidad

**Files:**
- Modify: `frontend/src/components/ui/button.tsx` (variante `ai` en `buttonVariants`)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/units/[sectionId]/page.tsx`, `unit-view.tsx`
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (espacio `designer`, clave `entry`: «Diseñar con IA» / «Design with AI»)
- Test: `frontend/src/components/ui/__tests__/actions.test.tsx`, `.../units/[sectionId]/page.test.tsx`, `.../units/[sectionId]/unit-view.test.tsx`

**Interfaces:**
- Produces: `buttonVariants({ variant: 'ai' })`: degradado `from-iris-600 to-iris-700` con texto blanco, hover y foco en la misma escala (blanco sobre `iris-600` ≈ 7:1; comprobar ≥ 4.5:1 en los dos estados).
- Produces: `UnitViewProps.designerEnabled?: boolean` (por defecto `false`). En `page.tsx`, la lectura `serverApi<{ enabled: boolean }>('/api/tenant/designer/availability', access).catch(() => ({ enabled: false }))` va junto a las otras lecturas de `loadWithPrimary` y su `enabled` se pasa como `designerEnabled`.
- Produces: en la cabecera de `UnitView`, junto a «Editar unidad» y a su izquierda, un `Link variant="button" buttonVariant="ai"` del mismo tamaño que «Editar unidad»: icono `Sparkles` (lucide, `aria-hidden`, `strokeWidth 1.75`), texto `t('entry')` del espacio `designer`, `href` `/courses/{curso}/units/{unidad}/design` (con `encodeURIComponent`); visible solo si `canEdit && designerEnabled`.

- [x] **Step 1: Escribir pruebas que fallan.** En `actions.test.tsx`: `aiVariantRendersWithItsDataAttribute`. En `unit-view.test.tsx`: `showsDesignWithAiLinkToTheDesignPageWhenEditorAndEnabled`, `hidesItWhenDisabled`, `hidesItForStudentsEvenIfEnabled` (`canEdit=false`), `staysNextToEditUnit`. En `page.test.tsx` (ampliar el mock de `serverApi` con la ruta de disponibilidad): `passesDesignerEnabledFromTheAvailabilityEndpoint`, `fallsBackToDisabledWhenAvailabilityFails`.
- [x] **Step 2: Ejecutar esas tres pruebas.** Esperado: fallan.
- [x] **Step 3: Implementar** la variante, la prop, la lectura y el enlace.
- [x] **Step 4: Ejecutar las tres pruebas, `pnpm typecheck` y `pnpm lint`.** Esperado: verde.
- [x] **Step 5: Commit** `feat(designer): «Diseñar con IA» entry on the unit page`.

### Task 7: Página de diseño, barra de pasos y paso Plan provisional

**Files:**
- Create en `frontend/src/app/tenant/(app)/courses/[id]/units/[sectionId]/design/`: `page.tsx`, `designer-view.tsx`, `steps-bar.tsx`, `plan-step.tsx`, `describe-step.tsx` (provisional, lo completa la Tarea 8)
- Modify: `frontend/messages/es.json`, `en.json` (espacio `designer`: `title`, `contextLine` «{course} · Unidad {n}: {title}», `fromCourse` «tomado del curso», `stepsLabel` «Pasos del diseñador», `steps.describe|plan|generate|edit|publish` = Describir, Plan, Generar, Editar, Publicar; `plan.saved` «Tu descripción quedó guardada. El plan de la unidad llega en la próxima etapa.», `plan.back` «Volver a describir»)
- Test: `design/page.test.tsx` (entorno `node`, mismo esqueleto de mocks que `units/[sectionId]/page.test.tsx`), `design/designer-view.test.tsx`, `design/steps-bar.test.tsx`

**Interfaces:**
- Consumes: `DesignDraft`, `designerApi` y `validateForPlan` (Tarea 5), `unitTitle` de `@/lib/material/blocks`.
- Produces (`page.tsx`, servidor): `DesignPage({ params: Promise<{ id; sectionId }>, searchParams })`. Primera etapa dentro de `requireSession(...)`/`loadWithPrimary`: ficha del curso, `/access`, `/api/tenant/designer/availability`, y `/api/tenant/courses/{id}/material` (vista de editor); luego, en este orden: disponibilidad `false` → `notFound()`; unidad ausente del material → `notFound()`; `!canUpdate` → `redirect('/courses/{id}/units/{sectionId}')`; y solo entonces lee `/api/tenant/sections/{sectionId}/design`. Calcula `step`: `'plan'` solo si `searchParams.step === 'plan'` **y** `draft.saved` **y** `validateForPlan(draft.brief)` sin errores; si no, `'describe'`. Renderiza `<DesignerView courseId course unit={{ id, title, position }} draft step />`.
- Produces (`DesignerView`, cliente): props `{ courseId: string; course: CourseDto; unit: { id: string; title: string; position: number }; draft: DesignDraft; step: 'describe' | 'plan' }`; muestra la barra superior (migas `Cursos › {shortName} › {Unidad N} › Diseñar con IA` y `StepsBar`), el título y la línea de contexto con «tomado del curso», y el paso. Monta `<DescribeStep sectionId draft courseHref onProposed />` con `DescribeStepProps { sectionId: string; draft: DesignDraft; courseHref: string; onProposed: () => void }` exportado desde `./describe-step`; en esta tarea `DescribeStep` es un componente vacío para que compile.
- Produces (`StepsBar`): `StepsBar({ current: 'describe' | 'plan' })`, lista ordenada de cinco rótulos con `aria-current="step"` en el activo; no son enlaces.
- Produces (`PlanStep`): estado vacío con `plan.saved` y un botón «Volver a describir» que navega a `…/design` (sin `step`).

- [x] **Step 1: Escribir las pruebas.** `page.test.tsx`: `notFoundWhenSwitchIsOff` (y no lee el borrador), `notFoundWhenUnitDoesNotExist`, `redirectsToTheUnitWithoutUpdatePermission`, `opensDescribeByDefault`, `stepPlanByHandWithoutSavedDraftFallsBackToDescribe`, `stepPlanByHandWithSavedButInvalidDraftFallsBackToDescribe`, `stepPlanWithSavedValidDraftOpensPlan`. `designer-view.test.tsx`: `showsBreadcrumbsTitleAndContextLine`, `showsPlanStubAndBackButtonOnPlanStep`. `steps-bar.test.tsx`: `marksTheCurrentStepAndOnlyThat`, `noAxeViolations`.
- [x] **Step 2: Ejecutar.** Esperado: fallan.
- [x] **Step 3: Implementar** los archivos y las claves.
- [x] **Step 4: Ejecutar las pruebas de `design/`, `pnpm typecheck`, `pnpm lint`.** Esperado: verde.
- [x] **Step 5: Commit** `feat(designer): design page shell with steps bar and provisional plan step`.

### Task 8: Paso Describir (campos, apartados, guardar y proponer, aviso al salir)

**Files:**
- Modify: `design/describe-step.tsx` (reemplaza el provisional de la Tarea 7), `design/designer-view.tsx` (conecta `onProposed` y las migas)
- Create: `design/use-unsaved-guard.ts`
- Modify: `frontend/messages/es.json`, `en.json` (claves bajo `designer.describe`: `objective` «Describe el objetivo de aprendizaje», `objectivePlaceholder`, `duration` «Duración» con `weeks` plural «{n} semana/semanas», `level` «Nivel», `levelPlaceholder`, `language` «Idioma» con `es` «Español» y `en` «Inglés», `tone` «Tono» con `WARM` «Cercano», `FORMAL` «Formal», `MOTIVATING` «Motivador», `blocks` «¿Qué apartados preparo?» (los nombres salen de `units.block.*`), `saveDraft` «Guardar borrador», `proposePlan` «Proponer plan», `savedToast` «Borrador guardado», `objectiveRequired`, `objectiveTooShort` «Cuéntanos un poco más: al menos 20 caracteres.», `blocksRequired`; avisos `ai.NOT_IN_PLAN` «El plan de tu institución no incluye IA.», `ai.QUOTA_EXHAUSTED` «Tu institución agotó el cupo de IA de este mes.», `ai.NOT_CONFIGURED` «La IA todavía no está configurada en la plataforma.», `ai.saveHint` «Puedes guardar la descripción.»; confirmación al salir: `leave.title` «¿Salir sin guardar?», `leave.body` «Tienes cambios sin guardar en la descripción.», `leave.confirm` «Salir», `leave.cancel` «Seguir editando»)
- Test: `design/describe-step.test.tsx`, `design/use-unsaved-guard.test.tsx`

**Interfaces:**
- Consumes: `useDesign`, `useSaveDesign`, `isBriefDirty`, `validateForPlan` (Tarea 5), `DescribeStepProps` (Tarea 7), `BLOCK_META` y `BLOCKS` de `@/lib/material/blocks`, `Textarea`, `Select`, `Input`, `Field`, `Button` y `useToast` de `@/components/ui`.
- Produces (`useUnsavedGuard(dirty: boolean): { confirmLeave(href: string): void; dialog: ReactNode }`): mientras `dirty`, registra `beforeunload` (como `admin/site/use-autosave.ts`); `confirmLeave(href)` navega directo si no hay cambios y, con cambios, abre un `AlertDialog` (copia `leave.*`); `dialog` es ese diálogo para montarlo en la vista. Las migas de `DesignerView` pasan a enlaces propios que llaman a `confirmLeave`.
- Produces (`DescribeStep`): formulario con el borrador como estado inicial; el objetivo con `maxLength` 2000; «Nivel» con `<datalist>` alimentado por `levelSuggestions`; los cinco apartados como botones conmutables (`aria-pressed`) con su color de `BLOCK_META`; aviso de IA (`Alert`) cuando `draft.ai !== 'READY'`, con `ai.saveHint`. «Guardar borrador»: `useSaveDesign` con los seis campos, toast `savedToast`, el formulario deja de estar sucio. «Proponer plan»: `validateForPlan` → errores en línea y sin llamada; sin errores, guarda y llama a `onProposed()` (que navega a `…/design?step=plan`). Error del servidor → `Alert` con el mensaje (`materialErrorMessage` o el genérico) y los datos se conservan. Sin botones de archivo ni video.

- [x] **Step 1: Escribir `describe-step.test.tsx`.** Pruebas: `startsFromTheDraft`, `saveDraftSendsTheSixFieldsAndShowsTheToast`, `proposeWithShortObjectiveShowsTheErrorAndDoesNotCallTheServer`, `proposeWithoutBlocksShowsTheError`, `proposeSavesThenCallsOnProposed`, `allBlocksCanBeUntoggledButProposalIsRefused`, `showsEachAiNoticeAndStillAllowsSaving` (tres estados), `noNoticeWhenReady`, `serverErrorKeepsTheTypedData`, `levelSuggestionsFeedTheDatalist`, `noAxeViolations`.
- [x] **Step 2: Escribir `use-unsaved-guard.test.tsx`.** Pruebas: `registersBeforeunloadOnlyWhileDirty`, `confirmLeaveNavigatesDirectlyWhenClean`, `confirmLeaveOpensTheDialogWhenDirtyAndStayKeepsTheForm`, `confirmLeaveGoesOnAfterConfirm`.
- [x] **Step 3: Ejecutar.** Esperado: fallan.
- [x] **Step 4: Implementar** `use-unsaved-guard.ts`, `describe-step.tsx` y su conexión en `designer-view.tsx`.
- [x] **Step 5: Ejecutar las pruebas de `design/`, typecheck y lint.** Esperado: verde.
- [x] **Step 6: Commit** `feat(designer): Describe step with save draft, propose plan and unsaved-changes guard`.

### Task 9: Fuentes: «Pegar texto»

**Files:**
- Create: `design/sources-field.tsx`, `design/paste-text-dialog.tsx`
- Modify: `design/describe-step.tsx` (monta `SourcesField` dentro del recuadro del objetivo)
- Modify: `frontend/messages/es.json`, `en.json` (claves bajo `designer.sources`: `paste` «Pegar texto», `dialogTitle` «Pegar texto», `titleLabel` «Título», `bodyLabel` «Texto», `add` «Agregar», `chip` «{title} · {words, plural, one {# palabra} other {# palabras}}», `remove` «Quitar «{title}»», `removeConfirm` «¿Quitar «{title}»?», `limit` «Ya agregaste las 5 fuentes permitidas.», `titleRequired`, `bodyRequired`)
- Test: `design/sources-field.test.tsx`, `design/paste-text-dialog.test.tsx`

**Interfaces:**
- Consumes: `useDesign`, `useAddSource`, `useRemoveSource`, `MAX_SOURCES`, `SOURCE_TITLE_MAX`, `SOURCE_BODY_MAX`, `countWords` (Tarea 5); `Dialog`/`DialogContent`/`AlertDialog` y el esqueleto de `content/add-link-dialog.tsx`.
- Produces: `SourcesField({ sectionId, draft }: { sectionId: string; draft: DesignDraft })`: una ficha por fuente (`chip`) con botón de quitar (confirma antes) y el botón «Pegar texto», deshabilitado con `limit` como descripción cuando hay 5. `PasteTextDialog({ open, onOpenChange, sectionId })`: título (`maxLength` 120) y texto (`maxLength` 20 000, con contador de caracteres), «Agregar» llama a `useAddSource`, cierra y devuelve el foco al botón «Pegar texto»; errores del servidor en el diálogo sin cerrarlo. Agregar o quitar una fuente **no** toca lo escrito en el formulario ni lo marca como guardado.

- [x] **Step 1: Escribir las pruebas.** `sources-field.test.tsx`: `rendersOneChipPerSourceWithWordCount`, `removeAsksForConfirmationThenCallsDelete`, `pasteButtonDisabledAtFiveSourcesWithTheReason`, `noFileOrVideoButtons`. `paste-text-dialog.test.tsx`: `addsASourceAndClosesAndReturnsFocus`, `blocksEmptyTitleOrBodyWithMessages`, `showsServerErrorAndStaysOpen`, `typingInTheBriefIsNotLostWhenASourceIsAdded` (se prueba montando `DescribeStep` completo), `noAxeViolations`.
- [x] **Step 2: Ejecutar.** Esperado: fallan.
- [x] **Step 3: Implementar** los dos componentes y montarlos.
- [x] **Step 4: Ejecutar las pruebas de `design/`, typecheck y lint.** Esperado: verde.
- [x] **Step 5: Commit** `feat(designer): paste-text sources on the Describe step`.

### Task 10: Tarjeta del interruptor en la consola de la plataforma

**Files:**
- Create: `frontend/src/app/platform/console/tenants/[id]/tenant-designer-card.tsx`
- Modify: `frontend/src/app/platform/console/tenants/[id]/page.tsx` (lectura `…/designer` con `.catch(() => null)` y `<div className="mt-7"><TenantDesignerCard …/></div>` tras la tarjeta de reuniones)
- Modify: `frontend/src/lib/api/types.ts` (`DesignerAccessDto { tenantId: string; enabled: boolean }`), `frontend/messages/es.json`, `en.json` (espacio `platformDesigner`: `title` «Diseñador de clases con IA», `description` «Mientras el recorrido esté en construcción, solo las instituciones con el interruptor encendido lo ven.», `switch` «Diseñador de clases con IA», `enabled`/`disabled` «Activado»/«Desactivado», `saved` «Diseñador guardado», `loadError`, `error`)
- Test: `frontend/src/app/platform/console/tenants/[id]/tenant-designer-card.test.tsx` (modelo: `tenant-meetings-card.test.tsx`)

**Interfaces:**
- Produces: `TenantDesignerCard({ tenantId, initial }: { tenantId: string; initial: DesignerAccessDto | null })`: `Switch` que hace `api.put<DesignerAccessDto>('platform/tenants/{tenantId}/designer', { enabled })`, toast `saved`, badge activado/desactivado; `initial === null` muestra el aviso `loadError`; error de la llamada → `Alert` con `error` y el interruptor vuelve a su valor.

- [x] **Step 1: Escribir las pruebas.** `rendersOffByDefaultWithItsBadge`, `enablingSendsPutWithEnabledTrueAndShowsSaved`, `disablingSendsFalse`, `failedPutShowsTheErrorAndKeepsTheOldState`, `nullInitialShowsTheLoadError`, `noAxeViolations`.
- [x] **Step 2: Ejecutar.** Esperado: falla.
- [x] **Step 3: Implementar** la tarjeta, el tipo, las claves y la lectura en `page.tsx`.
- [x] **Step 4: Ejecutar la prueba, typecheck y lint.** Esperado: verde.
- [x] **Step 5: Commit** `feat(designer): platform console card for the class designer switch`.

### Task 11: Verificación completa, memoria y envío a `main`

**Files:**
- Create: `memory/decisions/0155-disenador-de-clases-modulo-propio-e-interruptor-por-institucion.md` (propiedades `tipo`, `estado`, `fecha`, `tags`; wikilinks a [[0097-curso-por-unidades-y-apartados]], [[0064-gateway-ia-multiproveedor-cadena-y-desborde]] y [[0143-flujo-por-defecto-directo-a-main-y-despliegue-por-etiqueta]]; usar la skill `obsidian:obsidian-markdown`)
- Modify: `memory/context/estado-actual.md` (campo `actualizado` y una sección nueva arriba: qué hay, qué falta, cómo se enciende; la propuesta ya existe en la sección del 2026-11-27)
- Modify: `memory/knowledge/aprendizajes.md` solo si apareció algo no obvio.
- Modify: `docs/superpowers/specs/2026-12-11-disenador-de-clases-etapa-1-describir-diseno.md` (estado: `aprobado`) y este plan (casillas marcadas).

- [x] **Step 1: Suites completas.** `cd backend && ./mvnw -B verify` (o, si es demasiado largo, las clases de `designer`, `RlsInvariantTest`, `BackupFlowTest`, `ModularityTest` y las de `material` y `billing`, diciéndolo). `cd frontend && pnpm lint && pnpm typecheck && pnpm test`. Esperado: verde; cualquier fallo se diagnostica antes de seguir y las pruebas inestables conocidas se citan (ver [[aprendizajes]]).
- [x] **Step 2: Presupuesto de bundle.** `cd frontend && pnpm build` (Node 24). Esperado: `check-bundle` sin superar los límites de las rutas `/tenant/courses/[id]/units/[sectionId]`; la ruta nueva `…/design` no tiene excepción: si pasa de 300 KB se difiere lo que no se monta al cargar (el diálogo de «Pegar texto» con `next/dynamic`) y se documenta.
- [x] **Step 3: Verificación en el navegador** con una pila local desechable (receta en la nota de memoria `entorno-local-frontend-node24-y-pruebas` y `docs/manual-entorno-local.md`; sin parar los contenedores `avmobile-*`): sin encender no hay botón; encender desde la consola de la plataforma; como docente, pulsar «Diseñar con IA»; escribir, pegar un texto, guardar, recargar y ver todo igual; quitar la fuente; «Proponer plan» y ver el aviso; abrir `?step=plan` a mano con otra unidad y ver que vuelve a Describir; salir por las migas con cambios y ver el diálogo; probar con y sin IA (aviso); entrar como estudiante y comprobar que no hay botón y la ruta da 404/redirección. Capturas de pantalla para el usuario.
- [x] **Step 4: Escribir el ADR 0155 y actualizar `estado-actual.md`** (qué se construyó, qué falta de la etapa 1 si algo, siguiente etapa: Plan con IA, su dependencia de `AiReadiness`).
- [x] **Step 5: Commit** de memoria, spec y este plan (`docs(memory): class designer stage 1`; la spec y el plan están sin versionar hasta aquí), y `git status` limpio salvo los archivos sin seguimiento que ya estaban.
- [x] **Step 6: Empujar `main` a `origin`** (el flujo por defecto del proyecto: sin PR; empujar `main` no despliega) y avisar que no se ha etiquetado ni desplegado. Mirar la CI de ese commit con el navegador (no hay `gh`).
