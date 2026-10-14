# Gateway de IA multiproveedor (Anthropic + cadena de modelos con desborde) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Que cada sección de IA (Profesores, Estudiantes) use una cadena ordenada de varios modelos de distintos proveedores que absorba los picos de consultas sin interrupciones, y añadir Claude (Anthropic) como tercer proveedor.

**Architecture:** Se mantiene el único punto de entrada `AiGateway` (ADR-0032) y el cupo global en Postgres (ADR-0033). Dos cambios: (1) `ANTHROPIC` pasa a ser un proveedor más (`AnthropicClient`, Messages API) con credenciales en los ajustes cifrados de plataforma; (2) el «primario + 1 respaldo» de `ai_assignment` pasa a una **cadena ordenada de hasta 5 modelos** por sección, y el gateway hace **desborde inmediato**: primero intenta tomar cupo sin esperar en cada modelo de la cadena, y solo si todos están saturados espera en cola. Hoy el primario espera hasta 30 s antes de mirar al respaldo, que es lo que rompe el pico.

**Tech Stack:** Java 21 + Spring Boot (Modulith), JDBC plano en `ai.internal.catalog`, `java.net.http.HttpClient` (como `DeepInfraClient`), Flyway, Next.js + Vitest en `frontend/src/app/platform/console`.

**Spec:** `docs/superpowers/specs/2026-10-10-modulo-ia-proveedores-y-gateway-diseno.md` (el spec base; este plan lo enmienda en §14 al terminar). Decisiones previas: `memory/decisions/0032-gateway-ia-un-solo-punto-de-entrada.md`, `0033-cupo-global-de-concurrencia-en-postgres.md`, `0034-cache-de-ia-en-postgres.md`.

## Global Constraints

- `AiGateway.chat/embed` no se llama dentro de una transacción (lanza `IllegalStateException`); los llamadores solo pasan `AiSlot`, nunca un modelo.
- **Embeddings no tiene cadena ni desborde**: un índice usa un solo modelo (ADR-0032). Anthropic **no ofrece embeddings**: `kind=EMBEDDING` con proveedor `ANTHROPIC` se rechaza (422) y por CHECK en BD.
- Las claves van **solo** en `platform_setting` cifrado (portal → Inteligencia artificial → Proveedores). **Nunca** en el repo, `.env`, tests ni logs. La clave de Anthropic que ya se generó se pega en el portal tras el despliegue.
- Cambiar la URL base de un proveedor exige proponer su clave en la misma petición (regla de DeepInfra, se replica para Anthropic) y queda auditado con el host.
- `ai_call` nunca guarda texto; `was_fallback` = «lo atendió un modelo que no es el primero de la cadena».
- Cupo, breaker y caché se identifican por `AiModelSpec.key()` (`PROVIDER:modelId`); no cambia.
- Cadena máxima: 5 modelos (constante `AiCatalog.MAX_CHAIN = 5`), sin repetidos, todos `CHAT`, `active=true`.
- Mensajes y textos de UI en español con las claves i18n existentes (`frontend/messages/es.json` y `en.json`).
- Ids de modelos Claude a sembrar (inactivos hasta «Probar»): `claude-opus-5-5`, `claude-sonnet-5-5`, `claude-haiku-5-5`. Precios en `NULL` (se completan en el portal; costo 0 hasta entonces).

## Coordinación con el agente de la pasarela de pagos

Ambos trabajos tocan archivos compartidos. Reglas para no chocar:

| Punto de contacto | Riesgo | Regla para este plan |
|---|---|---|
| `db/migration/V*.sql` (hoy el último es `V26`) | mismo número | No fijar número hasta ejecutar: `git fetch origin main && ls backend/src/main/resources/db/migration \| sort -V \| tail -3` y tomar el siguiente libre. Una sola migración nuestra (Task 1 y 4 la comparten). |
| `SettingKeys.java`, `SettingRegistry.java` | ambos añaden claves | Añadir las `AI_ANTHROPIC_*` **junto al bloque `AI_*`** (no al final del archivo) y extender `SettingKeys.AI` en esa misma línea; no reordenar nada. |
| `ErrorCode.java`, `frontend/messages/{es,en}.json` | ambos añaden entradas | Solo inserciones dentro del bloque/espacio de nombres `ai`; sin reformatear. |
| `memory/context/estado-actual.md`, `00-index.md`, `backlog.md` | ambos editan | Se actualizan **una sola vez al final** (Task 8), tras `git merge origin/main`. |
| Módulo `payments` (nuevo) | dependencia cruzada | Este plan **no** toca nada fuera de `ai/`, `settings/` (solo claves), `shared/error` (solo si hace falta) y `frontend/.../console/{ai,settings/ai}`. Los pagos no deben llamar a `ai`. |

Rama de trabajo: `claude/eager-mayer-brp1a3`. Antes de cada tanda de commits: `git fetch origin main && git merge origin/main` (merge, nunca rebase).

## Review Focus

Entradas que el spec no cubre y que más probablemente fallen (cada una tiene su test en la tarea indicada):

1. **Todos los modelos de la cadena saturados o caídos a la vez** → debe devolver `AI_BUSY` 503 con `Retry-After` dentro de `maxWait` + `fallbackWait`×(n−1), nunca colgarse (Task 5).
2. **Un modelo de la cadena cuyo proveedor no tiene credenciales** (p. ej. se borró la clave de Anthropic) → se omite sin error; si no queda ninguno, `AI_NOT_CONFIGURED` (Task 5).
3. **Anthropic responde 529 (overloaded) o 429** → transitorio: desborda al siguiente modelo y cuenta para el breaker (Task 2).
4. **Mensajes con roles que Anthropic no admite**: `system` fuera del primer lugar, dos `user` seguidos, conversación que empieza por `assistant` → se normalizan sin perder texto (Task 2).
5. **Borrar/desactivar un modelo que está en la cadena** → 409 `error.ai.model-in-use`; y datos existentes con `fallback_model_id` se migran a la posición 1 de la cadena sin perder la asignación (Task 4).
6. **Respuesta de desborde nunca envenena la caché** del primario (Task 5).

---

### Task 1: Proveedor `ANTHROPIC` en el modelo de datos y los ajustes

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/ai/AiProvider.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/SettingKeys.java` (junto a `AI_DEEPINFRA_*`, líneas ~35-49)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/internal/SettingRegistry.java` (junto a las `def(SettingKeys.AI_*` ~54-64)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/ai/internal/config/AiConfig.java`, `AiConfigProvider.java`
- Create: `backend/src/main/resources/db/migration/V<next>__ai_anthropic.sql`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/ai/internal/config/AiConfigProviderTest.java`, `backend/src/test/java/cloud/aulasvirtuales/lms/settings/internal/AiSettingRegistryTest.java`

**Interfaces:**
- Produces: `AiProvider.ANTHROPIC`; `SettingKeys.AI_ANTHROPIC_API_KEY = "ai.anthropic.api_key"` (secreto), `SettingKeys.AI_ANTHROPIC_BASE_URL = "ai.anthropic.base_url"`; `AiConfig` con los componentes nuevos `String anthropicApiKey, String anthropicBaseUrl` (justo después de `deepInfraBaseUrl`); `AiConfig.DEFAULT_ANTHROPIC_BASE_URL = "https://api.anthropic.com"`; `AiConfig.isConfigured(ANTHROPIC)` = clave y URL no vacías; `AiConfig.withAnthropicKey(String)`.
- Consumes: nada.

- [ ] **Step 1: Tests que fallan**
  - `AiConfigProviderTest.anthropicKeyAndDefaultBaseUrlAreRead`: con `ai.anthropic.api_key=sk-ant-test` el config tiene `isConfigured(ANTHROPIC)==true` y `anthropicBaseUrl()=="https://api.anthropic.com"`; sin clave, `false`.
  - `AiSettingRegistryTest.anthropicKeyIsSecretAndValidated`: la clave es secreta; `"con espacios"` se rechaza, `"sk-ant-api03-abc_DEF-123"` pasa; la URL `http://…` pública se rechaza igual que la de DeepInfra (reusar `SettingRegistry::apiBaseUrl`).
  - `AiConfig.toString()` no contiene la clave (test existente se extiende con la de Anthropic).
- [ ] **Step 2: Ejecutar y ver el fallo** — `cd backend && ./mvnw -q test -Dtest='AiConfigProviderTest,AiSettingRegistryTest'` → FAIL (símbolos inexistentes).
- [ ] **Step 3: Implementar** las claves, el registro (`API_KEY` existente para la clave), los componentes de `AiConfig` (actualizar `withKey`, `toString` y todos los `new AiConfig(` — `AiDtos.AiSettingsUpdate.applyTo` y los tests) y `AiConfigProvider.current()`.
- [ ] **Step 4: Migración** `V<next>__ai_anthropic.sql`: reemplazar el CHECK de `ai_model.provider` por `IN ('BEDROCK','DEEPINFRA','ANTHROPIC')`; añadir `CHECK (provider <> 'ANTHROPIC' OR kind = 'CHAT')`; sembrar los tres modelos Claude con `active=false`, `kind='CHAT'`, `supports_json=false`, `max_concurrency=50`, precios `NULL`, `notes='Completar precios y probar antes de activar'` (`ON CONFLICT (provider, model_id) DO NOTHING`).
- [ ] **Step 5: Verificar** — mismos tests en verde, más `./mvnw -q test -Dtest='AiCatalogTest'` (el seed no rompe nada) y `RlsInvariantTest` si existe (las tablas `ai_*` siguen fuera de RLS).
- [ ] **Step 6: Commit** — `git add -A backend && git commit -m "feat(ia): proveedor ANTHROPIC en ajustes, config y catalogo"`.

---

### Task 2: `AnthropicClient` (Messages API)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/ai/internal/provider/AnthropicClient.java`
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/support/FakeAnthropic.java` (mismo patrón que `FakeDeepInfra.java`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/ai/internal/provider/AiProviders.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/ai/internal/provider/AnthropicClientTest.java`

**Interfaces:**
- Consumes: `AiConfig.anthropicApiKey()/anthropicBaseUrl()`, `ChatProvider`, `ProviderChat`, `ProviderException(int status, boolean transient, String msg)` (ver `DeepInfraClient` para el uso exacto).
- Produces: `AnthropicClient implements ChatProvider` (`provider()==ANTHROPIC`); `List<String> listModels(AiConfig)`; `AiProviders.chat(AiProvider)` pasa a resolver por `switch` exhaustivo (ANTHROPIC → anthropic); `AiProviders.embedding(ANTHROPIC)` lanza `IllegalStateException("Anthropic no ofrece embeddings")`; `AiProviders.anthropic()`.

- [ ] **Step 1: Tests que fallan** (contra `FakeAnthropic`, servidor local que registra la petición):
  - `chat_sendsHeadersAndBody`: `POST {base}/v1/messages` con `x-api-key`, `anthropic-version: 2023-06-01`, `content-type: application/json`; cuerpo con `model`, `max_tokens` (4096 si `ChatParams.maxTokens()` es null), `temperature`, `system` y `messages`.
  - `chat_extractsSystemAndMergesRoles`: `[system "A", user "x", user "y", assistant "z"]` → `system="A"`, `messages=[user "x\n\ny", assistant "z"]`; `[assistant "hola", user "q"]` → se antepone un `user` con texto `"(continúa la conversación)"`; varios `system` se unen con `\n\n`.
  - `chat_jsonMode_appendsInstructionToSystem`: `params.json()==true` añade «Responde únicamente con un objeto JSON válido.» al `system` (Anthropic no tiene flag JSON universal).
  - `chat_parsesContentAndUsage`: concatena los bloques `type=text`; `usage.input_tokens`→prompt, `output_tokens`→completion, `cache_read_input_tokens`→cached.
  - `chat_errors`: 429 y 529 → `ProviderException` transitorio y `rateLimited()` para 429; 500 → transitorio; 401 → no transitorio; 400 → no transitorio; timeout → `timeout()==true`; respuesta sin bloques de texto → `ProviderException(200, …)`.
  - `listModels_readsData`: `GET /v1/models` → ids.
- [ ] **Step 2: Ejecutar y ver el fallo** — `./mvnw -q test -Dtest=AnthropicClientTest` → FAIL.
- [ ] **Step 3: Implementar `AnthropicClient`** copiando la estructura de `DeepInfraClient` (HttpClient sin redirecciones, tope `MAX_BODY` 4 MiB, ejecutor virtual para el plazo). Sin `model.extraParams()` sobrescribiendo `model`/`messages`/`system`/`max_tokens` (se aplican antes que los campos fijos). Errores de la API (`error.type`) nunca se copian a logs ni a `ProviderException.getMessage()` con la clave.
- [ ] **Step 4: Actualizar `AiProviders`** (constructor con `AnthropicClient`; `switch` sin `default` para que un proveedor nuevo no compile sin implementar).
- [ ] **Step 5: Verificar** — `./mvnw -q test -Dtest='AnthropicClientTest,DeepInfraClientTest,BedrockClientTest'` → PASS.
- [ ] **Step 6: Commit** — `feat(ia): cliente de Anthropic (Messages API)`.

---

### Task 3: Portal de proveedores y guardas del catálogo para Anthropic

**Files:**
- Modify: `backend/.../ai/internal/web/AiDtos.java` (`AiSettingsView` + `AiSettingsUpdate` + `applyTo`), `PlatformAiSettingsController.java`, `AiProviderProbe.java`, `PlatformAiModelsController.java`, `AiModelProbe.java`, `ai/internal/catalog/AiCatalog.java`
- Test: `PlatformAiSettingsControllerTest`, `PlatformAiModelsControllerTest`, `AiCatalogTest` (en `backend/src/test/.../ai/internal/`)

**Interfaces:**
- Consumes: Task 1 (`AiConfig`, claves) y Task 2 (`providers.anthropic().listModels`, `chat`).
- Produces: `AiSettingsView(fields, bedrockConfigured, deepInfraConfigured, anthropicConfigured)`; `AiSettingsUpdate` con `anthropicApiKey` (`@Size(max=256)`) y `anthropicBaseUrl` (`@Size(max=512)`); `AiProviderProbe.test(ANTHROPIC, cfg)`; `AiModelProbe` prueba chat Anthropic; `AiCatalog.create/update` rechaza `ANTHROPIC`+`EMBEDDING` con `DomainException(VALIDATION, "provider: Anthropic no ofrece embeddings")`.

- [ ] **Step 1: Tests que fallan**
  - `PlatformAiSettingsControllerTest.updateAnthropicBaseUrlWithoutKeyIsRejected` (misma regla `step=config` que DeepInfra) y `...WithKeyIsAudited` (el audit `ai.settings.update` contiene `host=`, no la clave).
  - `...getReportsAnthropicConfigured`.
  - `PlatformAiSettingsControllerTest.testAnthropicListsModels` (con `FakeAnthropic`): `POST /api/platform/settings/ai/test/ANTHROPIC` → `ok=true`; con 401 → `ok=false`, mensaje «Anthropic rechazó las credenciales (HTTP 401)».
  - `PlatformAiModelsControllerTest.createAnthropicEmbeddingIsRejected` → 422.
  - `PlatformAiModelsControllerTest.testClaudeModelRunsOneChatCall` (con `FakeAnthropic`): `ok=true` y tokens > 0, y marca `last_test_ok`.
- [ ] **Step 2: Ejecutar y ver el fallo.**
- [ ] **Step 3: Implementar** los campos en DTO/controlador/probe (`label(ANTHROPIC)="Anthropic (Claude)"`, `switch` exhaustivo en `AiProviderProbe`) y la guarda en `AiCatalog.create/update`.
- [ ] **Step 4: Verificar** — `./mvnw -q test -Dtest='PlatformAi*Test,AiCatalogTest'` → PASS.
- [ ] **Step 5: Commit** — `feat(ia): portal de proveedores y pruebas para Anthropic`.

---

### Task 4: Cadena ordenada de modelos por sección (datos, catálogo, router)

**Files:**
- Modify: la migración de Task 1 (misma `V<next>`) — añadir `ai_assignment_model`
- Modify: `ai/internal/catalog/AiCatalog.java` (record `Assignment`, `query`, `assign`, `isAssigned`), `AiRouter.java`, `AiPlan.java`, `web/PlatformAiAssignmentsController.java`, `web/AiDtos.java` (`AssignmentView`, `AssignmentUpdate`), `PlatformAiModelsController.java` (409 en uso)
- Test: `AiCatalogTest`, `PlatformAiAssignmentsControllerTest`, nuevo `AiRouterTest` en `backend/src/test/.../ai/internal/catalog/`

**Interfaces:**
- Produces (BD): `ai_assignment_model(slot text REFERENCES ai_assignment(slot) ON DELETE CASCADE, position int NOT NULL CHECK (position BETWEEN 1 AND 4), model_id uuid NOT NULL REFERENCES ai_model(id) ON DELETE CASCADE, PRIMARY KEY (slot, position), UNIQUE (slot, model_id))`; la migración copia cada `fallback_model_id` no nulo a `position=1` y **elimina** la columna `ai_assignment.fallback_model_id` (y su CHECK). `primary_model_id` se queda como posición 0.
- Produces (Java): `AiCatalog.Assignment(AiSlot slot, UUID primaryId, List<UUID> fallbackIds, double temperature, Integer maxTokens)`; `AiCatalog.assign(AiSlot slot, UUID primaryId, List<UUID> fallbackIds, double temperature, Integer maxTokens)`; `AiCatalog.MAX_CHAIN = 5`; `AiPlan(AiSlot slot, AiModelSpec primary, List<AiModelSpec> fallbacks, double temperature, Integer maxTokens)` con `chain()` = primario + respaldos activos en orden y `hasFallback()` = `!fallbacks.isEmpty()`; `AssignmentView(slot, ModelView primary, List<ModelView> fallbacks, temperature, maxTokens, ready)`; `AssignmentUpdate(UUID primaryModelId, List<UUID> fallbackModelIds, Double temperature, Integer maxTokens)`.
- Consumes: Task 1 (migración).

- [ ] **Step 1: Tests que fallan**
  - `AiCatalogTest.assignChainPersistsOrder`: asignar `[B, C, D]` y releer da el mismo orden.
  - `...assignRejectsDuplicatesPrimaryInChainOverFiveAndInactiveOrWrongKind` (4 casos, 422 cada uno, mensaje con el campo `fallbackModelIds`).
  - `...embeddingRejectsAnyFallback` (se conserva de ADR-0032).
  - `...isAssignedSeesModelsInTheChain` y `PlatformAiModelsControllerTest.deleteModelInChainReturns409`.
  - `AiRouterTest.chainSkipsInactiveFallbacksButKeepsOrder`, `...embeddingHasEmptyFallbacks`, `...missingPrimaryIsNotConfigured`.
  - `AiCatalogTest.migrationKeepsExistingFallback` (test de migración: partir de una fila con `fallback_model_id`, aplicar la migración, esperar `fallbackIds==[F]`; si el proyecto no tiene tests de migración, cubrirlo con un test SQL en `FlywayMigrationTest` existente).
- [ ] **Step 2: Ejecutar y ver el fallo.**
- [ ] **Step 3: Implementar** `query` (una segunda consulta `SELECT slot, model_id FROM ai_assignment_model ORDER BY slot, position`), `assign` (valida y reemplaza la cadena en una sola transacción: `DELETE` + `INSERT`s), `AiRouter.resolve` y las vistas. `assign` conserva `invalidate()` antes y después.
- [ ] **Step 4: Verificar** — `./mvnw -q test -Dtest='AiCatalogTest,AiRouterTest,PlatformAi*Test'` → PASS.
- [ ] **Step 5: Commit** — `feat(ia): cadena ordenada de modelos por seccion`.

---

### Task 5: Desborde inmediato en `AiGatewayService`

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/ai/internal/AiGatewayService.java` (`chat`, `attemptChat`, `attempt`), `capacity/AiCapacity.java` (solo si hace falta un `tryAcquire`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/ai/internal/AiGatewayServiceTest.java`

**Interfaces:**
- Consumes: Task 4 (`AiPlan.chain()`), Task 2 (`providers.chat(ANTHROPIC)`), `AiCapacity.acquire(key, cap, maxWait, ttl)` (con `Duration.ZERO` = «solo si hay cupo ahora»).
- Produces: comportamiento — en `chat`, con `chain = plan.chain()` filtrada por `cfg.isConfigured(provider)` y `breaker.allows(key)`:
  1. **Pasada de desborde:** para cada modelo de la cadena en orden, `attempt(..., maxWait=Duration.ZERO, allowRetry=(es el primero))`; el primero que consigue cupo y responde gana; un fallo transitorio pasa al siguiente.
  2. **Pasada de espera** (solo si todos devolvieron `capacityProblem()`): esperar `maxWait` en el primer modelo disponible y `cfg.fallbackWait()` en cada uno de los demás.
  3. Si nadie responde: `failure(a)` actual (`AI_BUSY` 503 + `Retry-After` si el último fallo fue de capacidad; `AI_PROVIDER_ERROR` si no). Si la cadena filtrada queda vacía: `AI_NOT_CONFIGURED`.
  `ChatResponse.fallback` = modelo usado ≠ primero de la cadena (no del filtrada). `Embeddings` no cambia. La caché solo se escribe si respondió el primario de la cadena.
  El TTL de lease de cada modelo sigue `leaseTtl(cfg, callTimeout, allowRetry)`; con `maxWait=ZERO` no hay espera previa.

  **Eficiencia bajo carga (revisión del cupo actual, `AiCapacity`/`AiLeases`):** cada intento de cupo es una transacción en Postgres (conexión del pool + `pg_advisory_xact_lock` por modelo + `count` + `insert`). La pasada de desborde con `maxWait=ZERO` repetiría esa transacción contra un modelo ya saturado, una vez por petición y por modelo de la cadena, justo en el pico y compitiendo por el pool Hikari con el resto de la app. Por eso esta tarea incluye:
  - **Pista de saturación local** en `AiCapacity`: `boolean looksSaturated(String modelKey)` / `void markCooling(String modelKey, Duration d)`. Cuando `leases.tryAcquire` devuelve null se guarda `(generation del listener, instante)`; mientras la generación no cambie (nadie liberó, ni en esta ni en otra réplica vía NOTIFY) y pasen < 500 ms, la pasada de desborde salta ese modelo **sin tocar la BD**. Un 429 de proveedor con `Retry-After` llama a `markCooling` por esa duración (tope 30 s) para no seguir golpeando un límite de tokens/minuto que el cupo de concurrencia no modela (típico de Anthropic y Bedrock).
  - **Espera por desborde, no solo en el primario:** la pasada de espera deja de dormir `maxWait` entero en el primario; repite la pasada de desborde cada vez que se libera cupo en **cualquier** modelo de la cadena (o cada 1 s, el sondeo de seguridad existente) hasta agotar `maxWait`. Así una petición no espera 30 s al primario si el segundo se liberó a los 2 s.
  - **Sin reintento en el mismo modelo si hay otro candidato:** el reintento con backoff de 0,3–0,8 s (`RETRY_BACKOFF_MS`/`RETRY_JITTER_MS`) solo se hace cuando es el último modelo de la cadena disponible; si queda otro, se pasa directamente a él.
  - **Reparto no ponderado a propósito:** el primario sigue siendo el preferido (costo/calidad) y se desborda por cupo; no se añade balanceo ponderado (ver «Decisión abierta» al final).

- [ ] **Step 1: Tests que fallan** (el test ya tiene helpers para modelos falsos y `FakeDeepInfra`/`FakeBedrock`; añadir `FakeAnthropic`):
  - `chat_saturatedModel_isSkippedWithoutDbRoundTrip`: con el primario saturado, 50 peticiones concurrentes hacen ≤ 1 `AiLeases.tryAcquire` al primario en 500 ms (espía sobre `AiLeases`).
  - `chat_provider429WithRetryAfter_coolsModelDown`: tras un 429 con `Retry-After: 2`, las llamadas siguientes no llegan a `FakeAnthropic` durante 2 s y luego se reanuda.
  - `chat_waitPass_picksFirstModelThatFreesUp`: primario y segundo saturados; el segundo se libera a los ~1 s → la petición responde en ~1 s, no en `maxWait`.
  - `chat_transientFailure_withNextCandidate_doesNotRetrySameModel`.
  - `chat_primarySaturated_spillsOverImmediatelyToSecond`: cupo del primario = 1 ocupado, cadena `[deepinfraA, anthropicB]` → responde B en < 1 s (no espera `maxWait`), `fallback=true`, fila `ai_call.was_fallback=true`.
  - `chat_threeProvidersChain_distributesUnderLoad`: 30 llamadas concurrentes, cupo 5 en cada uno de `[DEEPINFRA, BEDROCK, ANTHROPIC]` → las 30 terminan OK y cada proveedor atendió ≥ 1 (verificar con `ai_call`).
  - `chat_firstDown_secondServes_andBreakerOpens`: el primario responde 503 ×N → abre el breaker y las siguientes llamadas van directo al segundo sin llamar al primero.
  - `chat_allSaturated_returnsAiBusyWithinBudget`: todos con cupo lleno → `AI_BUSY` con `Retry-After` y duración total ≤ `maxWait + fallbackWait × (n−1) + 2 s`.
  - `chat_unconfiguredProviderInChain_isSkipped` y `chat_allUnconfigured_isNotConfigured`.
  - `chat_spilloverAnswerIsNotCached`: con `cacheable` y `temperature 0`, tras responder el segundo no existe fila en `ai_chat_cache` para el primario.
  - `chat_anthropic529_spillsOver` (Review Focus 3).
  - Regresión: los tests existentes de primario+respaldo siguen en verde sin cambios de aserciones (cadena de 2).
- [ ] **Step 2: Ejecutar y ver el fallo** — `./mvnw -q test -Dtest=AiGatewayServiceTest`.
- [ ] **Step 3: Implementar** las dos pasadas reutilizando `attempt(...)` tal cual (breaker, cupo, `once`, registro). Extraer a un método privado `Attempt runChain(List<AiModelSpec> chain, …)`; no duplicar lógica de `attempt`. Registrar un `log.info` por desborde (`modelo X saturado → Y`) sin texto de usuario.
- [ ] **Step 4: Verificar** — `./mvnw -q test -Dtest='AiGatewayServiceTest,AiCapacityTest,AiCircuitBreakerTest'` → PASS; y el test de concurrencia 5 veces seguidas (`-Dsurefire.rerunFailingTestsCount=0`) para descartar flakiness.
- [ ] **Step 5: Commit** — `feat(ia): desborde inmediato entre los modelos de la cadena`.

---

### Task 6: Observabilidad del desborde

**Files:**
- Modify: `ai/internal/usage/AiUsageQueries.java`, `AiCallRecorder.java` (solo si hace falta), `web/AiDtos.java` (`ModelUsageView`), `AiGateway`/`AiStatus` si exponen estado por proveedor
- Test: `backend/src/test/.../ai/internal/usage/AiCallRecorderTest.java`, `PlatformAiAssignmentsControllerTest`

**Interfaces:**
- Produces: `UsageView.inFlight` ya existe (`leases.liveByModel()`); añadir a `ModelUsageView` `long spilloverCalls` (= `fallbackCalls` actual, renombrado en la vista como «desbordadas») y por modelo `circuitOpen` (boolean, desde `AiCircuitBreaker`). `AiStatus` incluye `Map<AiProvider, Boolean> configured`.

- [ ] **Step 1: Tests que fallan** — `usage_reportsSpilloverAndCircuitState`: tras un desborde simulado, `GET /api/platform/ai/usage` muestra `fallbackCalls>0` para el segundo modelo y `circuitOpen=true` para un modelo con breaker abierto.
- [ ] **Step 2–3: Ejecutar, implementar** (consulta ya agrupa por `was_fallback`; solo exponer el estado del breaker con un método `AiCircuitBreaker.isOpen(String key)`).
- [ ] **Step 4: Verificar** — `./mvnw -q test -Dtest='PlatformAiAssignmentsControllerTest,AiCallRecorderTest'`.
- [ ] **Step 5: Commit** — `feat(ia): uso muestra desborde y estado del breaker`.

---

### Task 7: Frontend del portal (proveedores, modelos, cadena)

**Files:**
- Modify: `frontend/src/app/platform/console/settings/ai/ai-providers-form.tsx` (+ `.test.tsx`)
- Modify: `frontend/src/app/platform/console/ai/models/ai-model-dialog.tsx`, `ai-models-table.tsx` (+ `ai-models-table.test.tsx`)
- Modify: `frontend/src/app/platform/console/ai/ai-assignments-form.tsx` (+ `.test.tsx`), `ai-usage-card.tsx`
- Modify: `frontend/messages/es.json`, `en.json` (solo bajo el espacio de nombres de IA)

**Interfaces:**
- Consumes: contratos de Tasks 3, 4 y 6 (`anthropicConfigured`, `anthropicApiKey`, `anthropicBaseUrl`, `AssignmentView.fallbacks: ModelView[]`, `AssignmentUpdate.fallbackModelIds: string[]`, `ModelUsageView.spilloverCalls/circuitOpen`).

- [ ] **Step 1: Tests que fallan (Vitest)**
  - `ai-providers-form.test.tsx`: aparece la tarjeta «Anthropic (Claude)» con clave de solo escritura y URL base; «Probar» llama a `…/test/ANTHROPIC`; al cambiar la URL sin escribir la clave se muestra el error del servidor.
  - `ai-models-table.test.tsx`: el selector de proveedor incluye Anthropic; si se elige Anthropic el tipo «Embeddings» queda deshabilitado.
  - `ai-assignments-form.test.tsx`: en Profesores/Estudiantes se muestra «Primario» + lista ordenada de «Respaldos (desborde)» con añadir, quitar y subir/bajar (máx. 4, sin repetidos, solo modelos activos CHAT); Embeddings no muestra la lista; enviar `PUT` con `fallbackModelIds` en el orden mostrado.
- [ ] **Step 2: Ejecutar y ver el fallo** — `cd frontend && npx vitest run src/app/platform/console`.
- [ ] **Step 3: Implementar** reutilizando los componentes de formulario ya usados en estas pantallas; botones de reordenar accesibles por teclado (ADR-0010) y con `aria-label`; textos solo vía `messages`.
- [ ] **Step 4: Verificar** — vitest verde + `npm run lint && npm run typecheck` (o los scripts equivalentes de `package.json`) + presupuesto de bundle (ADR-0010) sin regresión.
- [ ] **Step 5: Commit** — `feat(portal): Anthropic y cadena de respaldos en el portal de IA`.

---

### Task 8: Documentación, memoria y verificación final

**Files:**
- Modify: `docs/superpowers/specs/2026-10-10-modulo-ia-proveedores-y-gateway-diseno.md` (§14 enmiendas: cadena, Anthropic, desborde), `docs/deploy.md` (cómo cargar la clave de Anthropic en el portal), `memory/knowledge/aprendizajes.md`, `memory/context/estado-actual.md`, `memory/00-index.md`, `memory/tasks/backlog.md`
- Create: `memory/decisions/00NN-gateway-ia-multiproveedor-cadena-y-desborde.md` (ADR; el número siguiente libre tras `git merge origin/main`)

- [ ] **Step 1:** `git fetch origin main && git merge origin/main`; resolver conflictos de archivos compartidos conservando ambos lados (ver tabla de coordinación). Si el número de migración chocó, renombrar la nuestra al siguiente libre.
- [ ] **Step 2:** Escribir el ADR (properties `tipo: adr`, `estado: aceptada`, `fecha`, `tags`; wikilinks a `[[0032-gateway-ia-un-solo-punto-de-entrada]]`, `[[0033-cupo-global-de-concurrencia-en-postgres]]`) con las decisiones: cadena de hasta 5 sin pesos, desborde por cupo (no por balanceo ponderado), Anthropic sin embeddings, claves solo en el portal. Actualizar `estado-actual` (campo `actualizado` + qué cambió), `aprendizajes` y `backlog` (pendiente: pesos/balanceo ponderado, override por institución, presupuestos).
- [ ] **Step 3: Verificación completa** — `cd backend && ./mvnw -q verify` y `cd frontend && npx vitest run`; pegar el resultado real antes de afirmar que está listo (skill `verification-before-completion`).
- [ ] **Step 4: Prueba manual con Claude real** (la hace el humano, la clave nunca pasa por el repo): portal → Proveedores → pegar clave de Anthropic → «Probar» → Modelos → «Probar» `claude-sonnet-5-5` y activarlo → Profesores: primario DeepInfra/Bedrock + respaldo Claude → generar carga y comprobar en «Uso» llamadas desbordadas al modelo Claude.
- [ ] **Step 5: Commit y push** a `claude/eager-mayer-brp1a3` — `docs(ia): ADR y memoria del gateway multiproveedor`.

---

## Self-review

- **Cobertura del pedido:** Anthropic como proveedor (T1-T3) · grupos Profesores/Estudiantes con modelo configurable, ahora multi-modelo (T4, T7) · varios modelos y proveedores en picos (T5) · sin interrupciones: breaker + desborde + `AI_BUSY` acotado (T5) · convivencia con la pasarela de pagos (tabla de coordinación, T1/T8).
- **Consistencia de tipos:** `Assignment.fallbackIds`/`AiPlan.fallbacks`/`AssignmentView.fallbacks`/`AssignmentUpdate.fallbackModelIds` se usan igual en T4-T7; `AiConfig.anthropic*` en T1-T3.
- **Proporción:** tareas con firmas y aserciones, sin cuerpos de código.
- **Riesgo conocido, fuera de este plan:** no hay tope por institución; una sola institución puede ocupar todo el cupo de un modelo y dejar a las demás en cola. Se anota en el backlog (Task 8) como mejora futura (p. ej. máx. 25 % del cupo por institución).
- **Decisión abierta para el humano:** ¿pesos/balanceo ponderado además del desborde? Se deja fuera (YAGNI); el desborde por cupo ya reparte la carga en el pico y mantiene el primario preferente.
