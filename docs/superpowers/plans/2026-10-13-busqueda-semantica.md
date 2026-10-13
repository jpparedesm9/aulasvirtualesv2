# Búsqueda semántica del foro Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Buscar mensajes del foro de un curso por significado: un job programado indexa vectores por lotes y un modo aparte «Por significado» devuelve los más parecidos, con la misma visibilidad que la búsqueda por palabras.

**Architecture:** Tabla `forum_post_embedding` (V22) con el vector en `real[]` y su norma; función SQL `forum_dot`; `SemanticIndexJobs` (lee → `AiGateway.embed` fuera de transacción → guarda) lanzado por un scheduler por institución; `SemanticSearchService` embebe la consulta fuera de transacción y ejecuta una consulta SQL acotada por espacio que reutiliza el predicado de visibilidad extraído de `SearchStore`; el frontend añade un selector de modo a la página de búsqueda.

**Tech Stack:** Spring Boot 4 / Java 21 / Spring Modulith, PostgreSQL 17 con RLS (sin pgvector), Flyway, JdbcClient, Testcontainers; Next.js 16 BFF, TanStack Query v5, next-intl es/en, Vitest + axe.

**Spec:** `docs/superpowers/specs/2026-10-13-busqueda-semantica-diseno.md` (autoridad; este plan es su argumento). Rama `feature/busqueda-semantica`. Patrones a seguir: `forum/internal/{ActivityJobs, ActivityScheduler, SearchStore, ForumSearchService, RespondFirstFilter, ForumProperties}`, `gamification/internal/BadgeDispatcher` (cola acotada; no necesaria aquí), `V19/V20/V21` (migraciones con RLS), `RlsInvariantTest.EXPECTED`, `BackupFlowTest`, `lib/community/{api,hooks,keys,types}.ts` y `community/search/search-view.tsx`.

## Global Constraints

- Última migración existente: V21 → la nueva es **V22**, aditiva (tabla nueva + función SQL).
- Sin `pgvector`: el vector es `real[] NOT NULL` con `CHECK (cardinality(vector) = dimensions)`, `norm real NOT NULL CHECK (norm > 0)` y `text_hash bytea`. Parecido = `forum_dot(v, q) / (norm * qnorm)`.
- `AiGateway.embed` **nunca** dentro de una transacción abierta (el gateway lanza `IllegalStateException`): leer → cerrar la transacción → `embed` → guardar en otra. Aplica al job y a la consulta. Un fallo del gateway (`AI_NOT_CONFIGURED`, `AI_BUSY`, `AI_PROVIDER_ERROR`, cualquier `RuntimeException` del proveedor, `IllegalStateException`) en la **búsqueda** ⇒ 200 con `status=UNAVAILABLE` y lista vacía, nunca 5xx; en el **job** ⇒ la pasada de esa institución termina sin error y se reintenta en el siguiente tick.
- Si `AiGateway.status().embedding()` es falso, el job no llama al proveedor y la búsqueda responde `UNAVAILABLE`.
- Solo se usan vectores con `model_id` = modelo asignado hoy a Embeddings (el que devuelve `EmbeddingResponse.modelId()`/`dimensions()`) y mismas dimensiones que el vector de la consulta; nunca se mezclan modelos.
- Texto indexado: cuerpo del mensaje (Markdown tal cual) recortado a 8 000 caracteres; en la raíz de un tema se antepone «título\n\n», salvo en espacios `VIDEO` (el título «m:ss» no aporta); se descartan textos de menos de 3 caracteres útiles. Se indexan mensajes visibles (no ocultos, no eliminados) de cualquier espacio. `text_hash` = SHA-256 del texto indexado; (re)indexar si falta fila, el modelo difiere o el hash cambió.
- Configuración `app.forum.semantic.*` con `@DefaultValue` y validación: `enabled=true`, `tick=PT2M`, `initial-delay=PT2M`, `batch-size=64` (1..256), `max-per-tenant-per-tick=256`, `max-candidates=5000`, `min-similarity=0.30` (0..1), `limit=20` (1..50). Respeta `app.scheduling.enabled`. Recordatorio: `@DefaultValue` en records solo funciona vía Binder.
- La búsqueda semántica y la de palabras comparten **un solo** fragmento SQL de visibilidad (no oculto, no eliminado, «responde primero» vía `RespondFirstFilter.Scope.andPostVisible`, regla R8 del título oculto); extraerlo sin cambiar el comportamiento de la de palabras (sus pruebas existentes deben seguir verdes).
- `q`: 2–100 caracteres tras recortar, sin caracteres de control (422), como la búsqueda por palabras. Rutas: `…/forum/search/semantic` y `…/forum/spaces/{spaceId}/search/semantic` (misma forma de rutas dobles que el resto). Sin cursor; `limit` lo fija la configuración, no el cliente.
- Todo en `forum` (depende de `ai` solo por su API pública); `ModularityTest` verde; RLS forzada en la tabla nueva (en `RlsInvariantTest.EXPECTED`); excluida de `BackupFlowTest`.
- Los vectores, los textos y la consulta nunca se registran en logs; los fallos solo registran la clase de la excepción.
- Frontend: paridad es/en (prueba existente), axe, `isError` de TanStack v5 puede coexistir con datos, presupuesto de bundle 300 KB por ruta (ruta de búsqueda hoy ≈ 236 KB; `/tenant/admin/site` 298 KB no se toca; el gate cuenta los chunks de `next/dynamic`).
- Pruebas con proveedor de embeddings **falso y determinista** (p. ej. `@MockitoBean AiGateway` con vectores derivados del texto y dimensiones fijas); nunca llamadas reales a Bedrock/DeepInfra. Las pruebas que cuentan filas se acotan a sus propios datos (nunca `count(*)` global con conexión de superusuario).
- Sin `pgvector`, búsqueda híbrida, RAG/chat, material del curso, pantalla de búsqueda para actividades/vídeos (fuera de alcance).

## Review Focus

1. **Paridad de visibilidad**: la búsqueda semántica nunca devuelve algo que la de palabras ocultaría (oculto, eliminado, «responde primero» para un estudiante sin respuesta, título oculto R8 y respuestas de un tema con raíz oculta, mensajes de otro espacio/curso/institución) (T3).
2. **Ninguna llamada a `embed` dentro de una transacción** y fallos del gateway sin 5xx en la búsqueda ni excepciones fugadas en el job (T2/T3).
3. **Cambio de modelo, dimensiones distintas, norma cero y vector corrupto** nunca mezclan resultados, rompen la consulta ni dejan filas inválidas (T1/T2/T3).
4. **Mensaje editado, ocultado o eliminado entre la lectura del lote y el guardado**, y dos réplicas indexando a la vez (T2).
5. **Coste acotado**: topes por lote/pasada/candidatos, una sola llamada de `embed` por búsqueda, ninguna con la IA desactivada, y rendimiento medido sobre 5 000 mensajes sintéticos (T2/T3).

---

### Task 1: Migración V22, función `forum_dot` e invariantes

**Files:**
- Create: `backend/src/main/resources/db/migration/V22__forum_embedding.sql`, `backend/src/test/java/cloud/aulasvirtuales/lms/forum/V22MigrationTest.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java` (añadir `forum_post_embedding` a `EXPECTED`), `backend/src/test/java/cloud/aulasvirtuales/lms/backup/BackupFlowTest.java` (lista de tablas excluidas)

**Interfaces:**
- Produces: tabla `forum_post_embedding(post_id uuid PRIMARY KEY REFERENCES forum_post(id) ON DELETE CASCADE, tenant_id uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE, space_id uuid NOT NULL REFERENCES forum_space(id) ON DELETE CASCADE, model_id text NOT NULL, dimensions int NOT NULL CHECK (dimensions > 0), vector real[] NOT NULL, norm real NOT NULL CHECK (norm > 0), text_hash bytea NOT NULL, embedded_at timestamptz NOT NULL DEFAULT now(), CONSTRAINT forum_post_embedding_dims_ck CHECK (cardinality(vector) = dimensions))` con `ENABLE` + `FORCE ROW LEVEL SECURITY` y política `tenant_isolation` (USING y WITH CHECK `tenant_id = app_current_tenant()`), como `forum_activity` en V19; índice `forum_post_embedding_space_idx ON forum_post_embedding(space_id, model_id)`; función `forum_dot(a real[], b real[]) RETURNS double precision` (`LANGUAGE sql IMMUTABLE PARALLEL SAFE STRICT`; suma de `a[i]*b[i]` con `generate_subscripts`/`unnest … WITH ORDINALITY`; si las longitudes difieren devuelve `NULL`/lanza de forma documentada en el plan del test — elegir NULL y probarlo).

- [ ] **Step 1: Write the failing tests** — `V22MigrationTest`: `forumDotComputesTheDotProduct` (casos conocidos: [1,2,3]·[4,5,6]=32; ortogonales=0), `forumDotOfDifferentLengthsIsNull`, `forumDotIsNullForNullInput`, `dimensionsMustMatchTheVectorLength`, `normMustBePositive`, `deletingThePostDeletesItsEmbedding`, `deletingTheSpaceDeletesItsEmbeddings`, `rlsHidesOtherTenantsRows` (dos instituciones; inserción cruzada rechazada con "row-level security" en la causa raíz), `spaceModelIndexExists`. Añadir la tabla a `RlsInvariantTest.EXPECTED` y a las excluidas de `BackupFlowTest`. Contar solo filas propias.
- [ ] **Step 2: Run** `cd backend && ./mvnw -q test -Dtest='V22MigrationTest,RlsInvariantTest,BackupFlowTest'` → FAIL.
- [ ] **Step 3: Implement** `V22__forum_embedding.sql` con la forma de V19/V21 (cabecera citando la spec §3).
- [ ] **Step 4: Run** los mismos tests y `V19MigrationTest,V20MigrationTest,V21MigrationTest` → PASS.
- [ ] **Step 5: Commit** `feat(busqueda): migración V22 con vectores de mensajes y producto escalar`.

---

### Task 2: Indexado: texto, almacén, job y scheduler

**Files:**
- Create (todo en `backend/src/main/java/cloud/aulasvirtuales/lms/forum/internal/`): `SemanticProperties.java` (`@ConfigurationProperties("app.forum.semantic")`), `SemanticText.java`, `EmbeddingStore.java`, `SemanticIndexJobs.java`, `SemanticIndexScheduler.java`; Test: `forum/internal/SemanticTextTest.java`, `forum/internal/SemanticIndexJobsTest.java`
- Modify: `application.yml` (documentar los valores por defecto sin cambiarlos), el registro de propiedades si hace falta (seguir cómo se registra `ForumProperties`)

**Interfaces:**
- Consumes: V22 (Task 1); `AiGateway.embed/status`, `EmbeddingRequest(List<String> texts, Duration maxWait)`, `EmbeddingResponse(vectors, modelId, dimensions, fromCache)`; `ForumClock`; `TenantLookup.activeTenantIds()`; patrón de `ActivityScheduler`/`ActivityJobs`.
- Produces: `SemanticText.of(String title, String body, boolean root, SpaceView.Kind kind) → Optional<String>` (vacío si queda corto) y `SemanticText.hash(String) → byte[]` (SHA-256); `EmbeddingStore`: `List<Pending> pending(int limit, String currentModelId)` (id del mensaje, espacio, título del tema si es raíz, cuerpo, tipo de espacio; solo visibles; los más recientes primero; sin fila / otro modelo / hash distinto — el hash se compara en Java contra `text_hash` devuelto o en SQL con `digest`, decidido en el plan según disponibilidad de `pgcrypto`: **preferir comparar en Java** devolviendo el hash guardado), `void save(UUID postId, UUID spaceId, String modelId, int dims, float[] vector, double norm, byte[] hash)` con `INSERT … ON CONFLICT (post_id) DO UPDATE` que se omite si el mensaje ya no es visible (`INSERT … SELECT … WHERE EXISTS (SELECT 1 FROM forum_post WHERE id = :post AND hidden_at IS NULL AND deleted_at IS NULL)`); `SemanticIndexJobs.tick()`: por pasada de la institución actual, lotes de `batch-size` hasta `max-per-tenant-per-tick` mensajes; `AiGateway.status().embedding()` falso ⇒ no hace nada; el modelo actual se conoce con una **sonda**: al empezar la pasada de una institución se llama a `embed(List.of("sonda"))` con un texto fijo (la caché de embeddings del gateway la hace gratuita tras la primera vez) y se toma `modelId()`/`dimensions()` de la respuesta; así un cambio de modelo se detecta aunque no haya mensajes nuevos, y `pending(limit, modelId)` incluye los mensajes con vector de otro modelo. Si la sonda falla ⇒ la pasada termina sin error. Norma calculada en Java con acumulador `double`; vector con dimensión ≠ `EmbeddingResponse.dimensions()`, longitud ≠ dimensiones o norma 0 / NaN / Infinity ⇒ se descarta con un aviso sin datos. Fallo del gateway ⇒ termina la pasada sin excepción. `SemanticIndexScheduler`: `@Scheduled` con `fixedDelayString`/`initialDelayString` de las propiedades, bucle por `activeTenantIds` con `TenantContext.runAs` y `try/catch` registrando solo `e.getClass().getName()`.

- [ ] **Step 1: Write the failing tests** — `SemanticTextTest`: `rootPrependsTitle`, `replyUsesBodyOnly`, `videoRootDoesNotPrependTitle`, `truncatesTo8000`, `tooShortIsEmpty`, `hashIsStableAndSensitive`. `SemanticIndexJobsTest` (Testcontainers + `@MockitoBean AiGateway` determinista): `probeDetectsAModelChangeWithoutNewPosts`, `indexesPendingPostsInBatches`, `isIdempotent` (segunda pasada no llama a `embed`), `reindexesAnEditedPost` (hash), `ignoresHiddenAndDeletedPosts`, `postHiddenBetweenReadAndSaveIsNotSaved` (simular con un doble que oculta el mensaje durante la llamada a `embed`), `respectsBatchSizeAndPerTickCap`, `doesNothingWhenEmbeddingStatusIsOff` (verify never embed), `aiBusyEndsThePassWithoutError`, `gatewayFailureNeverEscapes`, `modelChangeReindexesAndKeepsOldRowsIgnorable` (tras cambiar `modelId`, las filas se reemplazan), `wrongDimensionsOrZeroNormOrNaNIsDiscarded`, `embedIsNeverCalledInsideATransaction` (la aserción de que no hay transacción activa en el hilo dentro del mock: `TransactionSynchronizationManager.isActualTransactionActive()` falso), `oneTenantFailureDoesNotStopTheOthers`, `twoConcurrentPassesLeaveOneRowPerPost` (dos hilos con latch), `rlsKeepsTenantsApart`, `schedulerIsDisabledByProperty`, `propertiesDefaultsAndValidation` (valores por defecto vía Binder; fuera de rango ⇒ error de arranque).
- [ ] **Step 2: Run** `cd backend && ./mvnw -q test -Dtest='SemanticTextTest,SemanticIndexJobsTest'` → FAIL.
- [ ] **Step 3: Implement** según Interfaces; estudiar primero `ActivityJobs`/`ActivityScheduler` (transacciones, aislamiento de fallos), `TopicStore`/`PostStore` (columnas, `hidden_at`/`deleted_at`), `ForumProperties` (registro y validación) y cómo otros tests simulan el gateway.
- [ ] **Step 4: Run** los tests nuevos + paquete `forum` + `gamification` + `ModularityTest` + `RlsInvariantTest` + `BackupFlowTest` → PASS.
- [ ] **Step 5: Commit** `feat(busqueda): indexado por lotes de los mensajes del foro`.

---

### Task 3: Consulta semántica, visibilidad compartida y API

**Files:**
- Create: `forum/internal/SemanticSearchService.java`, `forum/internal/web/ForumSemanticSearchController.java`; Test: `forum/internal/web/ForumSemanticSearchFlowTest.java`, `forum/internal/SemanticSearchPerformanceTest.java`
- Modify: `forum/internal/SearchStore.java` (extraer el predicado de visibilidad a un fragmento/método reutilizable `SearchVisibility`), `forum/internal/EmbeddingStore.java` (consulta de candidatos), `forum/internal/ForumSearchService.java` (solo si hace falta compartir `requireQuery`/mapeo de `SearchHit`)

**Interfaces:**
- Consumes: Task 2 (`EmbeddingStore`, `SemanticProperties`), `ForumAccess.requireView`, `RespondFirstFilter.Scope.andPostVisible/bind`, `ForumSearchService.SearchHit`, `ForumViews.authors/excerpt/canSeeContent`, `AiGateway`.
- Produces: `GET /api/tenant/courses/{courseId}/forum/search/semantic?q=` y `/forum/spaces/{spaceId}/search/semantic?q=` → `SemanticPage(List<SemanticHit> items, String status)` con `SemanticHit` = campos de `SearchHit` + `double score` (3 decimales); `status` ∈ `OK|NOT_READY|UNAVAILABLE`. `SemanticSearchService.search(SpaceRef, String q)`: autorizar (`requireView`) y validar `q` (422) **antes** de embeber; `AiGateway.status().embedding()` falso o cualquier fallo/`IllegalStateException` del gateway ⇒ `UNAVAILABLE` + lista vacía (200); `embed(List.of(q))` fuera de transacción (el servicio **no** es `@Transactional` en su método público; la consulta SQL va en un método transaccional de solo lectura del store); norma de la consulta en Java; SQL: candidatos = los `max-candidates` vectores más recientes del espacio con `model_id` = el de la respuesta y `dimensions` igual, unidos a los mensajes que cumplen el **mismo predicado de visibilidad que `SearchStore`** (fragmento compartido, aplicado a `p` y, para el título/raíz, a `r` igual que en `SearchStore`), `score = forum_dot(v, :q) / (norm * :qnorm)`, `score >= min-similarity`, `ORDER BY score DESC, post_id DESC LIMIT :limit`; sin ningún vector del modelo actual en el espacio ⇒ `NOT_READY`. Extracto: usar el cuerpo recortado por `ForumViews.excerpt` (no `ts_headline`, que no aplica a vectores). Solo mensajes (nunca "título oculto" como acierto: la búsqueda semántica no devuelve aciertos solo-título).

- [ ] **Step 1: Write the failing tests** — `ForumSemanticSearchFlowTest` (endpoints reales, `@MockitoBean AiGateway` determinista, indexado ejecutando `SemanticIndexJobs` directamente en la prueba): `returnsTheMostSimilarFirst`, `appliesMinSimilarityAndLimit`, `notReadyWhenSpaceHasNoVectors`, `unavailableWhenEmbeddingStatusIsOff`, `unavailableForEachGatewayFailure` (`AI_NOT_CONFIGURED`, `AI_BUSY`, `AI_PROVIDER_ERROR`, `RuntimeException`, `IllegalStateException` ⇒ 200 `UNAVAILABLE`), `embedIsCalledOnceAndOutsideATransaction`, `onlyCurrentModelVectorsAreUsed`, `differentDimensionsAreIgnored`, `queryValidation` (corta, larga, caracteres de control ⇒ 422; vacía; solo espacios), `unauthorizedOrOtherCourseOrOtherTenantIs404` idéntico al de la búsqueda por palabras, `worksOnWallActivityAndVideoSpacesBySpaceRoute`, y **paridad de visibilidad con la búsqueda por palabras** sobre un mismo conjunto de datos: `hiddenAndDeletedPostsNeverAppear`, `respondFirstRestrictedStudentSeesOnlyWhatLexicalSearchShows`, `replyOfTopicWithHiddenRootFollowsRuleR8`, `moderatorDoesNotSeeHiddenEither`, `otherSpacesPostsNeverAppear`, `titleOfHiddenRootIsNeverReturned`; `scoreIsRoundedAndDescending`; `lexicalSearchBehaviorUnchanged` (sus pruebas existentes verdes tras extraer el fragmento). `SemanticSearchPerformanceTest`: inserta 5 000 vectores sintéticos de 1 024 dimensiones en un espacio y mide la consulta; afirma una cota generosa (la que el implementador justifique tras medir, p. ej. < 3 s en el contenedor de pruebas) y **escribe la cifra medida en el informe**; si no es aceptable, lo reporta sin ocultarlo.
- [ ] **Step 2: Run** `cd backend && ./mvnw -q test -Dtest='ForumSemanticSearchFlowTest,SemanticSearchPerformanceTest'` → FAIL.
- [ ] **Step 3: Implement** según Interfaces; primero extraer el predicado en `SearchStore` con la prueba de la búsqueda por palabras como red de seguridad (verde antes y después).
- [ ] **Step 4: Run** los tests nuevos + `ForumSearch*` existentes + paquete `forum` + `gamification` + `ModularityTest` + `RlsInvariantTest` → PASS.
- [ ] **Step 5: Commit** `feat(busqueda): búsqueda por significado con la visibilidad de la de palabras`.

---

### Task 4: Frontend — cliente y selector «Por palabras | Por significado»

**Files:**
- Create: `frontend/src/lib/community/semantic.ts` (+ `semantic.test.tsx`: tipos, `forumApi.semanticSearch`, `useSemanticSearch`)
- Modify: `frontend/src/lib/community/{types.ts,api.ts,keys.ts}`, `frontend/src/app/tenant/(app)/courses/[id]/community/search/search-view.tsx` (+ `search-view.test.tsx`), `frontend/messages/{es,en}.json` (`community.search.*`)

**Interfaces:**
- Consumes: `GET tenant/courses/{courseId}/forum/search/semantic?q=` (y la ruta por espacio) → `{items:[SearchHit + score], status}` (Task 3); convenciones de `lib/community/{api,hooks,keys}.ts` (claves incluyen el espacio).
- Produces: tipos `SemanticStatus = 'OK'|'NOT_READY'|'UNAVAILABLE'`, `SemanticHit = SearchHit & { score: number }`, `SemanticPage`; `forumApi.semanticSearch(courseId, q, spaceId?)`; `useSemanticSearch(courseId, q, spaceId?, enabled)` con clave propia (`[…scopeKey, 'search', 'semantic', q]`, sin colisión con la de palabras); `SearchView` con selector accesible (grupo de botones con `aria-pressed` o radios con etiqueta «Tipo de búsqueda») «Por palabras | Por significado», modo en la URL (`?mode=semantic`), el texto de búsqueda se conserva al cambiar de modo; en modo semántico los resultados reutilizan el componente `Hit` y añaden una etiqueta de texto de parecido («Muy parecido» ≥ 0,60; «Parecido» < 0,60 — umbrales como constantes), no solo número ni color; estados: cargando (skeleton con `role="status"`), vacío, `NOT_READY` y `UNAVAILABLE` (Alert informativo con botón «Buscar por palabras» que cambia de modo), error de red sin datos (Alert + reintento), error con datos (datos visibles + aviso).

- [ ] **Step 1: Write the failing tests:** `semantic.test.tsx` (`usesTheBffRouteAndKey`, `spaceRouteWhenSpaceId`, `doesNotCollideWithLexicalKey`, `disabledDoesNotFetch`), `search-view.test.tsx` (`selectorSwitchesModeAndKeepsTheText`, `modeIsReadFromTheUrl`, `semanticResultsShowSimilarityAsText`, `notReadyShowsTheMessageAndOfferALexicalButton`, `unavailableShowsTheMessageAndOfferALexicalButton`, `emptyState`, `networkErrorWithoutDataShowsRetry`, `errorWithDataKeepsTheResults`, `lexicalModeUnchanged`, `hasNoAxeViolations` en ambos modos), paridad es/en.
- [ ] **Step 2: Run** `cd frontend && npx vitest run src/lib/community "src/app/tenant/(app)/courses/[id]/community/search"` → FAIL.
- [ ] **Step 3: Implement.** **Step 4: Run** pruebas, la suite completa de vitest, `npx tsc --noEmit`, `npx eslint .`, i18n y `npm_config_engine_strict=false pnpm build` + gate (anotar la ruta de búsqueda, la del curso y `/tenant/admin/site`; ninguna debe acercarse a 300 KB) → PASS.
- [ ] **Step 5: Commit** `feat(busqueda): selector de búsqueda por significado en la comunidad`.

---

### Task 5: Despliegue, ADR, memoria y verificación final

**Files:**
- Create: `memory/decisions/0048-busqueda-semantica-del-foro-sin-pgvector.md`, `memory/tasks/0007-despliegue-busqueda-semantica.md`
- Modify: `docs/deploy.md` (§19), `memory/decisions/README.md`, `memory/context/estado-actual.md`, `memory/00-index.md`, `memory/context/foro-hoja-de-ruta.md` (4b hecho en rama; subproyecto 4 completo), `memory/tasks/backlog.md`, `memory/knowledge/aprendizajes.md` (solo apéndices), spec (§12 enmiendas durante la ejecución, factual)

- [ ] **Step 1:** ADR (formato de 0042–0047): columna `real[]` + función SQL en lugar de `pgvector` y por qué (sin cambio de infraestructura, escala por espacio) y cuándo pasar a `pgvector`; job programado en lugar de cola o indexado en la consulta; vector con modelo/dimensiones/hash/norma; modo aparte sin fusión de rankings; visibilidad compartida con la búsqueda por palabras; estados `NOT_READY`/`UNAVAILABLE` con 200; límites (retraso de minutos, tope de candidatos, privacidad: el texto viaja al proveedor de IA, coste de IA desde el primer tick, tokens de embeddings facturados en 0), resultado medido del rendimiento (cifra del informe de la Tarea 3), sin pantalla para actividades/vídeos. `docs/deploy.md` §19: V22 aditiva, comprobar el estado de V20/V21 en producción (Flyway aplica en orden), reconstruir `app` ×2 y los Workers, advertencia del consumo de IA al primer tick y cómo apagarlo (`app.forum.semantic.enabled=false`), ajustes `app.forum.semantic.*`, humo opcional (GET semántico), gate de bundle con cifras reales. Guion `0007`.
- [ ] **Step 2:** `cd backend && ./mvnw -q verify; echo EXIT=$?` y leer los totales de `target/surefire-reports`; frontend `npx vitest run` completo, `npx tsc --noEmit`, `npx eslint .`, `npm_config_engine_strict=false pnpm build` y citar tamaños → todo en verde; si algo falla, reportar sin tocar código de la feature.
- [ ] **Step 3:** Actualizar la memoria con cifras reales y SHAs; ningún número que no venga de una orden ejecutada o del ledger. Ediciones mínimas y verificadas con `git diff --stat` (sin borrados inesperados, especialmente en `aprendizajes.md`). Sin nombres de modelos de IA en archivos del repositorio salvo los del producto (Bedrock/DeepInfra).
- [ ] **Step 4: Commit** `docs(busqueda): ADR, despliegue y memoria de la búsqueda semántica`.
