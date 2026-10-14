# Módulo de IA: proveedores, gateway, cola y caché — diseño

Fecha: 2026-10-10 · Estado: implementado en `feature/modulo-ia` (pendiente de merge y despliegue) · ADR previstos: [[0032-gateway-ia-un-solo-punto-de-entrada]], [[0033-cupo-global-de-concurrencia-en-postgres]], [[0034-cache-de-ia-en-postgres]] · Migración `V16__ai.sql` · Plan: `docs/superpowers/plans/2026-10-10-modulo-ia.md`

Base de código: `main` en `230f496` (última migración: V15). Referencia de diseño: el gateway de modelos de TblHome (`ec.edu.ammi.tblhome.ai.gateway`, ADR-0097/0111/0112/0113 de ese proyecto): se reutilizan las ideas, no el código.

## 1. Problema y objetivo

La plataforma va a usar IA en varios módulos (RAG sobre el material, chats, tutores, resúmenes). Hoy no existe ninguna pieza: ni credenciales, ni elección de modelo, ni control de consumo. Cada módulo que llegue tendría que decidir proveedor, autenticación, límites y caché por su cuenta.

**Objetivo.** Un módulo `ai` que sea **la única puerta** hacia los proveedores de IA, configurable en caliente desde el portal superadmin, con:

1. Dos proveedores iniciales: **Amazon Bedrock** y **DeepInfra**; añadir un tercero es implementar una interfaz.
2. Tres **secciones** de uso que el superadmin configura por separado: **Profesores** (modelo potente), **Estudiantes** (modelo liviano) y **Embeddings** (un único modelo para el índice RAG). Cada sección elige proveedor + modelo **primario** y, opcionalmente, proveedor + modelo de **respaldo**.
3. **Cupo de concurrencia global** por modelo (DeepInfra admite ~200 llamadas simultáneas por modelo y cuenta; por encima responde 429), parametrizable por el superadmin, con **cola**: el exceso espera en vez de fallar; si la espera supera el máximo, pasa al respaldo; nadie se queda sin respuesta por un pico salvo que primario y respaldo estén saturados.
4. **Caché** compartida entre réplicas para no pagar dos veces lo mismo: respuestas de chat deterministas, embeddings por texto, y *prompt caching* del proveedor.
5. **Registro de uso** por llamada (tokens, latencia, cola, USD; nunca texto) como base del tablero y de los topes futuros.

**No objetivos** (al backlog): streaming de respuestas, tablas pgvector y el pipeline RAG, override de modelos por institución, presupuestos y topes por institución, pantallas para profesores o estudiantes, Redis, otros proveedores (OpenAI, Anthropic directo, Vertex).

## 2. Decisiones de producto

| Tema | Decisión | Motivo |
|---|---|---|
| Secciones | Profesores, Estudiantes, Embeddings | **Profesores usan un modelo más inteligente (y más caro); Estudiantes, uno más sencillo y barato**: el volumen está en los estudiantes y la calidad crítica en los profesores. Embeddings es global porque un índice RAG solo admite un modelo |
| Respaldo | Por sección, proveedor + modelo independientes del primario | Un respaldo en otro proveedor tiene su propio cupo: absorbe los picos del primario |
| Alcance de la asignación | Solo global (superadmin) | `tenant_id` queda nullable en `ai_assignment` para un override futuro sin migrar datos |
| Catálogo | Tabla `ai_model` sembrada, editable, con precios y cupo; activar tras «Probar» | Evita ids mal escritos y da costo en USD |
| Cupo | Global en Postgres, no por réplica | Compose con N réplicas y Cloud Run con autoescalado; un semáforo por réplica no suma bien |
| Cola llena | Espera ≤ `max_wait` → respaldo (espera corta) → `AI_BUSY` | Una petición HTTP no puede esperar sin límite (Cloudflare corta a 100 s) |
| Caché | Postgres (tablas propias), no Redis | Sin infra nueva; `docs/deploy.md` ya difiere Redis a >5 instancias |
| Qué se cachea | Chat solo si `cacheable && temperature == 0`; embeddings siempre | Una respuesta creativa no debe repetirse; un vector es determinista |
| Uso | `ai_call` global, sin FK ni RLS, inserción por lotes | Es métrica, no historia; misma regla que `platform_audit` |
| Dónde corre | El gateway en la app pública (contexto de institución); el portal (`platform-app`) solo configura y prueba | Mismo reparto que Bunny |

## 3. Modelo de datos (`V16__ai.sql`)

Tablas globales (sin RLS) salvo `ai_chat_cache`, que lleva `tenant_id` y RLS forzada y entra en `RlsInvariantTest.EXPECTED`. Sin GRANT (default privileges, como V9+).

```sql
-- Catálogo de modelos. kind: CHAT | EMBEDDING. Precios USD por 1M tokens (null = desconocido: cost_usd = 0).
CREATE TABLE ai_model (
  id              uuid PRIMARY KEY,
  provider        text NOT NULL CHECK (provider IN ('BEDROCK','DEEPINFRA')),
  kind            text NOT NULL CHECK (kind IN ('CHAT','EMBEDDING')),
  model_id        text NOT NULL CHECK (length(model_id) BETWEEN 1 AND 160),
  label           text NOT NULL CHECK (length(label) BETWEEN 1 AND 80),
  price_in        numeric(10,4), price_out numeric(10,4), price_cached numeric(10,4),
  max_concurrency int  NOT NULL DEFAULT 100 CHECK (max_concurrency BETWEEN 1 AND 10000),
  supports_json   boolean NOT NULL DEFAULT false,
  dimensions      int CHECK (dimensions IS NULL OR dimensions BETWEEN 64 AND 8192),  -- solo EMBEDDING
  extra_params    jsonb,                 -- se fusiona en el cuerpo (p. ej. {"reasoning_effort":"low"}); nunca pisa model/messages
  active          boolean NOT NULL DEFAULT false,
  sort_order      int NOT NULL DEFAULT 100,
  notes           text CHECK (notes IS NULL OR length(notes) <= 500),
  last_test_ok    boolean, last_test_at timestamptz, last_test_ms int,
  updated_at      timestamptz NOT NULL DEFAULT now(),
  UNIQUE (provider, model_id)
);

-- Asignación por sección. slot: TEACHER | STUDENT | EMBEDDING. tenant_id NULL = global (único alcance en esta fase).
CREATE TABLE ai_assignment (
  slot              text NOT NULL CHECK (slot IN ('TEACHER','STUDENT','EMBEDDING')),
  tenant_id         uuid REFERENCES tenant(id) ON DELETE CASCADE,
  primary_model_id  uuid REFERENCES ai_model(id) ON DELETE SET NULL,
  fallback_model_id uuid REFERENCES ai_model(id) ON DELETE SET NULL,
  temperature       numeric(3,2) NOT NULL DEFAULT 0.30 CHECK (temperature BETWEEN 0 AND 2),
  max_tokens        int CHECK (max_tokens IS NULL OR max_tokens BETWEEN 16 AND 65536),
  updated_at        timestamptz NOT NULL DEFAULT now(),
  UNIQUE NULLS NOT DISTINCT (slot, tenant_id),
  CHECK (primary_model_id IS NULL OR fallback_model_id IS NULL OR primary_model_id <> fallback_model_id)
);
INSERT INTO ai_assignment (slot) VALUES ('TEACHER'), ('STUDENT'), ('EMBEDDING');

-- Cupo global: una fila por llamada en vuelo. model_key = provider || ':' || model_id. Caduca sola si la réplica muere.
CREATE TABLE ai_lease (
  id          uuid PRIMARY KEY,
  model_key   text NOT NULL,
  acquired_at timestamptz NOT NULL DEFAULT now(),
  expires_at  timestamptz NOT NULL
);
CREATE INDEX ai_lease_model_live_idx ON ai_lease(model_key, expires_at);

-- Caché de chat: solo llamadas deterministas. Lleva texto de la institución → RLS.
CREATE TABLE ai_chat_cache (
  cache_key         bytea NOT NULL,            -- sha256(provider, model_id, messages, max_tokens, json, extra_params)
  tenant_id         uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  model_key         text NOT NULL,
  content           text NOT NULL,
  prompt_tokens     int NOT NULL, completion_tokens int NOT NULL,
  hits              int NOT NULL DEFAULT 0,
  created_at        timestamptz NOT NULL DEFAULT now(),
  expires_at        timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, cache_key)
);
ALTER TABLE ai_chat_cache ENABLE ROW LEVEL SECURITY; ALTER TABLE ai_chat_cache FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON ai_chat_cache USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
CREATE INDEX ai_chat_cache_expires_idx ON ai_chat_cache(expires_at);

-- Caché de embeddings: global, sin texto (solo el hash). Un vector no identifica a nadie.
CREATE TABLE ai_embedding_cache (
  cache_key  bytea NOT NULL,                   -- sha256(model_key, texto normalizado)
  model_key  text NOT NULL,
  vector     real[] NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  expires_at timestamptz NOT NULL,
  PRIMARY KEY (model_key, cache_key)
);
CREATE INDEX ai_embedding_cache_expires_idx ON ai_embedding_cache(expires_at);

-- Registro de uso: métrica, no historia. Sin FK (ruta de inserción masiva), sin RLS (la lee el portal).
CREATE TABLE ai_call (
  id                uuid PRIMARY KEY,
  at                timestamptz NOT NULL DEFAULT now(),
  tenant_id         uuid,
  slot              text NOT NULL,
  provider          text NOT NULL,
  model_id          text NOT NULL,
  was_fallback      boolean NOT NULL DEFAULT false,
  from_cache        boolean NOT NULL DEFAULT false,
  prompt_tokens     int NOT NULL DEFAULT 0, completion_tokens int NOT NULL DEFAULT 0, cached_tokens int NOT NULL DEFAULT 0,
  latency_ms        int NOT NULL DEFAULT 0, queue_wait_ms int NOT NULL DEFAULT 0,
  outcome           text NOT NULL,             -- OK | CACHE | RATE_LIMITED | TIMEOUT | CIRCUIT_OPEN | BUSY | INVALID | ERROR
  cost_usd          numeric(12,6) NOT NULL DEFAULT 0
);
CREATE INDEX ai_call_at_idx ON ai_call(at DESC);
CREATE INDEX ai_call_tenant_at_idx ON ai_call(tenant_id, at DESC);
```

**Semilla del catálogo** (todas `active = false`; el superadmin pulsa «Probar» y activa; precios al día de hoy, editables, marcados «por confirmar» en `notes`):

| provider | kind | model_id | label | notas |
|---|---|---|---|---|
| DEEPINFRA | CHAT | `deepseek-ai/DeepSeek-V3.2` | DeepSeek V3.2 | JSON ok; cupo 180 |
| DEEPINFRA | CHAT | `openai/gpt-oss-120b` | gpt-oss-120b | `{"reasoning_effort":"low"}`; el más rápido |
| DEEPINFRA | CHAT | `meta-llama/Llama-4-Maverick-17B-128E-Instruct-FP8` | Llama 4 Maverick | barato, calidad media |
| DEEPINFRA | EMBEDDING | `BAAI/bge-m3` | bge-m3 | 1024 dims, multilingüe |
| BEDROCK | CHAT | `anthropic.claude-sonnet-5-5` | Claude Sonnet 5.5 (Bedrock) | Sugerido para **Profesores** (inteligente); prompt caching; precio Bedrock por confirmar |
| BEDROCK | CHAT | `anthropic.claude-haiku-5-5` | Claude Haiku 5.5 (Bedrock) | Sugerido para **Estudiantes** (liviano); precio Bedrock por confirmar |
| BEDROCK | CHAT | `amazon.nova-lite-v1:0` | Amazon Nova Lite | respaldo barato |
| BEDROCK | EMBEDDING | `amazon.titan-embed-text-v2:0` | Titan Text Embeddings v2 | 1024 dims |

Los ids de Bedrock pueden requerir prefijo de *inference profile* regional (`us.`/`eu.`): «Probar» lo dice con el error exacto y el superadmin edita el id.

## 4. Ajustes de plataforma (`platform_setting`, `SettingKeys.AI`)

| Clave | Secreto | Validación | Por defecto |
|---|---|---|---|
| `ai.bedrock.region` | no | `^[a-z]{2}-[a-z]+-\d$` | — |
| `ai.bedrock.access_key` | sí | `^\S{16,128}$` | — |
| `ai.bedrock.secret_key` | sí | `^\S{16,128}$` | — |
| `ai.deepinfra.api_key` | sí | `^\S{16,256}$` | — |
| `ai.deepinfra.base_url` | no | https, sin credenciales ni query | `https://api.deepinfra.com/v1/openai` |
| `ai.queue.max_wait_ms` | no | 1 000–90 000 | 30 000 |
| `ai.queue.fallback_wait_ms` | no | 0–30 000 | 5 000 |
| `ai.cache.chat_ttl_hours` | no | 0–720 (0 = sin caché) | 24 |
| `ai.cache.embedding_ttl_days` | no | 0–365 (0 = sin caché) | 90 |
| `ai.provider.timeout_ms` | no | 5 000–120 000 | 60 000 |
| `ai.retry.fast_fail_ms` | no | 0–30 000 | 10 000 |

Un proveedor está «configurado» cuando tiene todas sus claves. `AiConfigProvider.current()` lee el `snapshot()` (recarga en caliente, TTL 30 s) y nunca lanza por BD caída: devuelve «sin configurar» (mismo criterio que `BunnyConfigProvider`).

## 5. API del módulo (lo que llaman los demás módulos)

Paquete `cloud.aulasvirtuales.lms.ai` (público); todo lo demás en `ai.internal.*`. Modulith: el módulo `ai` depende de `settings` y `shared`; ningún otro módulo depende de él todavía.

```java
public enum AiSlot { TEACHER, STUDENT, EMBEDDING }
public enum AiProvider { BEDROCK, DEEPINFRA }

public interface AiGateway {
    ChatResponse chat(ChatRequest request);          // bloquea; respeta cola, respaldo y caché
    EmbeddingResponse embed(EmbeddingRequest request);
    AiStatus status();                                // configurado por sección; para que un módulo esconda su botón de IA
}

public record ChatMessage(Role role, String content, boolean stable) { }   // stable = prefijo cacheable por el proveedor
public record ChatRequest(AiSlot slot, List<ChatMessage> messages, Integer maxTokens, Double temperature,
                          boolean json, boolean cacheable, Duration maxWait) {
    // slot ∈ {TEACHER, STUDENT}; maxTokens/temperature null = los de la asignación; maxWait null = ai.queue.max_wait_ms;
    // Duration.ZERO = sin espera (solo si hay cupo ahora); maxWait negativo no se admite. Un trabajo en segundo plano
    // pasa un maxWait largo (p. ej. 10 min): ese es el «sin límite» de los procesos asíncronos.
}
public record ChatResponse(String content, AiProvider provider, String modelId, boolean wasFallback, boolean fromCache,
                           int promptTokens, int completionTokens, int cachedTokens, long latencyMs, long queueWaitMs) { }

public record EmbeddingRequest(List<String> texts, Duration maxWait) { }   // ≤ 256 textos, ≤ 8 000 caracteres cada uno
public record EmbeddingResponse(List<float[]> vectors, String modelId, int dimensions, int fromCache) { }

public record AiStatus(boolean teacher, boolean student, boolean embedding) { }
```

Errores (`ErrorCode`, mapeados por el manejador compartido):

| Código | HTTP | Cuándo |
|---|---|---|
| `AI_NOT_CONFIGURED` | 409 | Sección sin modelo primario activo, o proveedor sin credenciales |
| `AI_BUSY` | 503 + `Retry-After: 5` | Primario y respaldo saturados dentro de `maxWait` |
| `AI_PROVIDER_ERROR` | 502 | Proveedor devolvió error no transitorio o respuesta ilegible tras reintento y respaldo |
| `AI_INPUT_TOO_LARGE` | 422 | Mensajes o textos por encima del límite (ver §10, validación local, sin llamar al proveedor) |

La institución sale de `TenantContext.require()`: el gateway no se usa sin contexto de institución (los *probes* del portal van por otro camino, §8).

## 6. Flujo de una llamada de chat

```
chat(req)
 1. plan = Router.resolve(slot)                → primario, respaldo, params; AI_NOT_CONFIGURED si no hay primario
 2. si cacheable && temperature == 0:
      key = sha256(...); hit = ChatCache.get(tenant, key) → responde fromCache=true, registra ai_call(CACHE)
 3. intento(primario, maxWait):
      a. breaker.allows(modelKey)?  no → salta a 4
      b. permit = Capacity.acquire(modelKey, cap, maxWait)  → null (sin cupo a tiempo) → salta a 4
      c. llamada HTTP; si falla rápido (< fast_fail_ms) y es transitorio (429/5xx/IO) → un reintento con backoff 300 ms + jitter
      d. ok → parse → cache.put (si aplica) → ai_call(OK) → devuelve
      e. fallo → breaker.record(fail) → ai_call(outcome) → salta a 4
 4. si hay respaldo: intento(respaldo, fallback_wait_ms) con la misma secuencia (sin reintento: el usuario ya esperó)
 5. sin respaldo o respaldo fallido: AI_BUSY si el último motivo fue cupo/breaker; AI_PROVIDER_ERROR si fue el proveedor
```

`embed(req)` sigue el mismo esqueleto con el slot `EMBEDDING`: separa aciertos y fallos de caché, agrupa los fallos en lotes de ≤ 96 textos, pide un permiso por lote, y devuelve los vectores en el orden de entrada.

### 6.1 Cupo global (`ai.internal.capacity`)

Dos niveles, para que miles de esperas no golpeen la BD:

1. **Semáforo local justo** por `model_key`, de tamaño `cap` (el del catálogo), creado en la primera llamada y rehecho en cuanto una adquisición ve otro cupo (enmienda §14: el portal, otro proceso, no puede resetear el de la app pública). Quien espera aquí no tiene conexión a BD. Esto acota a ≤ `cap` por réplica los hilos que pueden intentar el paso 2.
2. **Lease en Postgres**: transacción corta → `pg_advisory_xact_lock(hashtext('ai:' || model_key))` → `SELECT count(*) FROM ai_lease WHERE model_key = ? AND expires_at > now()` → si `< cap`, `INSERT` con `expires_at = now() + TTL` → commit (TTL derivado de `timeout_ms`, fórmula en §14). Si no hay cupo, el hilo se aparca en una `Condition` local hasta que (a) llegue un `NOTIFY ai_lease` o (b) pase 1 s (sondeo de seguridad), y repite hasta agotar `maxWait`. Liberar = `DELETE` + `NOTIFY ai_lease, model_key`.
3. **Oyente** (`AiLeaseListener`): un hilo por proceso con una conexión JDBC **propia** (fuera de Hikari, `DriverManager` con la misma URL) en `LISTEN ai_lease`; al recibir una notificación despierta a los que esperan ese `model_key`. Si la conexión cae, la reabre con backoff; mientras tanto el sondeo de 1 s sostiene la cola.

Invariantes: `in_flight(model) ≤ cap` en todo el clúster salvo durante unos segundos tras editar el cupo a la baja (los permisos ya tomados terminan); un lease nunca sobrevive a su `expires_at` (el `count` lo ignora y el barrido lo borra). Virtual threads ya activos (`spring.threads.virtual.enabled`): una espera bloqueante no consume hilo de plataforma.

### 6.2 Circuit breaker y reintento

Por réplica y `model_key` (no hace falta compartirlo): ventana de 20 llamadas, abre al 50 % de fallos, 30 s abierto, una llamada de prueba al cerrar. Un breaker abierto manda al respaldo sin esperar cola. Reintento solo en el primario, solo si el fallo fue transitorio **y** rápido (`< fast_fail_ms`): un timeout ya consumió la paciencia del usuario. *(Enmienda)* Antes del reintento se vuelve a consultar el breaker: si el primer fallo lo abrió, no se reintenta. Un error 4xx distinto de 401, 403 y 429 (petición mal formada, contexto demasiado largo…) es un problema de la petición y **no** alimenta el breaker; sigue quedando en `ai_call` como `ERROR` no transitorio.

### 6.3 Caché

- **Chat**: `cacheable && temperature == 0`. Clave = SHA-256 del JSON canónico de (provider, model_id, messages, max_tokens, json, extra_params). TTL = `chat_ttl_hours`. `hits++` en cada acierto (estadística del panel). Aislada por institución (RLS).
- **Embeddings**: siempre. Clave = SHA-256(model_key, dimensions, extra_params ordenados, texto con espacios normalizados) *(enmienda §14)*. TTL = `embedding_ttl_days`. Global.
- **Proveedor**: los `ChatMessage` con `stable = true` deben ir primero; Bedrock recibe un `cachePoint` tras el último estable (Converse API); DeepInfra lo aprovecha solo (caché de prefijo automática en DeepSeek). `cachedTokens` viene del `usage` del proveedor.
- Barrido: tarea programada (app pública) cada 10 min borra filas vencidas de las dos cachés y los `ai_lease` caducados.

### 6.4 Uso

`AiCallRecorder`: cola en memoria acotada (10 000); un hilo la vacía en lotes cada 1 s (`INSERT ... VALUES (...)×n`). Si se llena, descarta y cuenta descartes en un contador de Micrometer. Costo = `price_in·fresh + price_cached·cached + price_out·out` / 1e6 (precio null → 0).

## 7. Proveedores (`ai.internal.provider`)

```java
interface ChatProvider      { ProviderChat chat(ModelSpec m, List<ChatMessage> msgs, ChatParams p, Duration timeout); }
interface EmbeddingProvider { List<float[]> embed(ModelSpec m, List<String> texts, Duration timeout); }
record ProviderChat(String content, int promptTokens, int completionTokens, int cachedTokens) { }
class ProviderException extends RuntimeException { int status(); boolean transientFailure(); }
```

- **DeepInfraClient**: `RestClient` (JDK HttpClient, timeout de la config). `POST {base_url}/chat/completions` con `model`, `messages`, `max_tokens`, `temperature`, `response_format={"type":"json_object"}` si `json && supports_json`, más `extra_params`. `POST {base_url}/embeddings` con `input[]`. 429 → `transientFailure=true`. `usage.prompt_tokens_details.cached_tokens` si viene.
- **BedrockClient**: `software.amazon.awssdk:bedrockruntime` (BOM 2.55.11 ya fijada). `Converse` con `system[]` (bloques estables + `cachePoint`), `messages[]`, `inferenceConfig{maxTokens,temperature}`, `additionalModelRequestFields` desde `extra_params`. JSON: instrucción en el system (Converse no tiene modo JSON universal). Embeddings: `InvokeModel` con el cuerpo de Titan v2 (`{"inputText"}`) o Cohere (`{"texts","input_type"}`) según prefijo del `model_id`. `ThrottlingException`/`ServiceUnavailable` → transitorio. Credenciales con `StaticCredentialsProvider` desde los ajustes; el cliente se reconstruye si cambian (versión del snapshot).
- Los dos clientes aceptan un `endpointOverride` por propiedad (`app.ai.bedrock.endpoint`, base_url de DeepInfra) para que los tests los apunten a un servidor local.

## 8. API del portal (`/api/platform/ai/**`, `PLATFORM_ADMIN`, `@ConditionalOnProperty admin-api-enabled`)

| Método y ruta | Qué hace |
|---|---|
| `GET /api/platform/settings/ai` | `fields` (vista de ajustes, secretos enmascarados) + `configured{bedrock,deepinfra}` |
| `PUT /api/platform/settings/ai` | Mismo contrato que Bunny: no secreto en blanco = borrar; secreto en blanco = conservar |
| `POST /api/platform/settings/ai/test/{provider}` | Prueba credenciales (DeepInfra: `GET /models`; Bedrock: `ListFoundationModels` con 1 resultado) con lo propuesto sobre lo vigente; nada se guarda; auditoría `ai.test` |
| `GET /api/platform/ai/models` | Catálogo completo (incl. inactivos) |
| `POST /api/platform/ai/models`, `PUT /{id}`, `DELETE /{id}` | CRUD; borrar un modelo asignado → 409 `CONFLICT`; editar `max_concurrency` resetea el semáforo local (en la app pública se aplica al vencer el snapshot, ≤ 30 s, por versión del catálogo) |
| `POST /api/platform/ai/models/{id}/test` | Llamada real mínima («Responde solo OK» / embedding de «hola») con `maxTokens=8`; guarda `last_test_*`; devuelve ms, tokens, si respetó JSON; nunca cambia `active` |
| `GET /api/platform/ai/assignments` | Las tres secciones con modelo primario/respaldo resueltos |
| `PUT /api/platform/ai/assignments/{slot}` | `primaryModelId`, `fallbackModelId`, `temperature`, `maxTokens`; valida kind (CHAT para TEACHER/STUDENT, EMBEDDING para EMBEDDING), activo, y primario ≠ respaldo |
| `GET /api/platform/ai/usage?days=30` | Totales por proveedor/modelo (llamadas, tokens, USD, % respaldo, % caché, p50/p95 latencia y cola), top 20 instituciones por USD, en vuelo ahora por modelo (leases vivos) |

El catálogo y las asignaciones se leen en la app pública con una caché de 30 s invalidada por la versión global de `platform_setting_version` (cada mutación del portal la incrementa, como los ajustes). Toda mutación pasa por `PlatformSettings.recordAudit` (acción y clave; nunca valores).

Los *probes* del portal no tienen institución: corren con un `AiSlot` explícito y sin registrar `ai_call` (sí auditoría).

## 9. Interfaz del portal

Entrada de navegación **Inteligencia artificial** (`/console/ai`, icono `Sparkles`) en `platform-shell.tsx`, entre «Cuotas de material» y «Auditoría».

- **`/console/ai`** — tres tarjetas (Profesores, Estudiantes, Embeddings). La de Profesores lleva la ayuda «Modelo más capaz: corrección, generación de material, análisis»; la de Estudiantes, «Modelo liviano y barato: tutor, dudas, alto volumen». Cada una con: proveedor primario → modelo (select filtrado por proveedor, kind y `active`), proveedor de respaldo → modelo (opcional, «Sin respaldo»), temperatura y máx. tokens (solo chat), botón **Probar** (llama a `/models/{id}/test` del primario y del respaldo) y estado (verde configurado / ámbar sin probar / rojo sin modelo). Debajo, tarjeta **Uso (30 días)**: tabla por modelo y resumen (USD, % respaldo, % caché, en vuelo ahora). Aviso si un proveedor usado no tiene credenciales, con enlace a la pantalla de proveedores.
- **`/console/ai/models`** — tabla del catálogo (proveedor, modelo, tipo, precios, cupo, último test, activo) con diálogo crear/editar y acciones Probar / Activar / Desactivar / Borrar. Un modelo asignado no se puede borrar ni desactivar (badge «En uso»).
- **`/console/settings/ai`** — proveedores y parámetros: dos tarjetas de credenciales (Bedrock: región, access key, secret key; DeepInfra: API key, base URL) con **Probar conexión**, y una tarjeta de parámetros (esperas, TTL, timeout) con ayuda inline. Mismo patrón que `bunny-form.tsx` (`useApiForm`, zod/mini, secretos solo si se escriben).

Todo con `next-intl` (`platformAi.*` en `es.json`/`en.json`), `lazy-*-form.tsx` para no engordar el bundle común (presupuesto 275 KB) y tests `*.test.tsx` de cada formulario.

## 10. Seguridad

- Secretos cifrados con la clave maestra existente (`SettingsCipher`, AAD = clave); nunca se devuelven: `SettingView` enmascara.
- El gateway no acepta `model_id` del llamador: solo `AiSlot`. Un módulo no puede pedir un modelo que el superadmin no asignó.
- `ai_chat_cache` bajo RLS; `ai_embedding_cache` sin texto; `ai_call` sin texto. Los logs registran clase de error y status, nunca cuerpo de prompt ni respuesta.
- Límites de entrada validados antes de llamar (`AI_INPUT_TOO_LARGE`): ≤ 64 mensajes, ≤ 200 000 caracteres en total por chat; ≤ 256 textos × 8 000 caracteres por embedding.
- Rate limit por IP no aplica aquí (el gateway no es un endpoint); cada módulo que lo exponga pondrá el suyo.
- `admin-api-enabled=false` en la app pública cierra `/api/platform/ai/**` como el resto del portal.

## 11. Pruebas

**Unitarias**: clave de caché canónica (orden de campos estable, mismos mensajes → misma clave; distinto modelo → distinta); `ModelSpec.costUsd` (cacheados nunca > entrada; precio null → 0); decisión del gateway con proveedores falsos (cupo lleno → respaldo; breaker abierto → respaldo sin espera; fallo lento → sin reintento; respaldo fallido → `AI_BUSY` vs `AI_PROVIDER_ERROR`); `SettingRegistry` de las claves `ai.*`; parseo de respuestas DeepInfra/Bedrock (usage con y sin cached tokens).

**Integración (Testcontainers Postgres 17)**:
- `AiCapacityTest`: 50 hilos virtuales contra cap 5 → nunca más de 5 leases vivos (contado por un hilo observador); todos terminan dentro de `maxWait`; con `maxWait = 0` y cupo lleno devuelve null al instante; un lease caducado no cuenta; `NOTIFY` despierta a un esperando antes del sondeo de 1 s.
- `AiCacheTest`: acierto/fallo de chat; `temperature > 0` no cachea; RLS: la institución B no ve la fila de A; embeddings mezcla aciertos y fallos y conserva el orden; el barrido borra lo vencido.
- `AiGatewayIT` con `FakeDeepInfra` (HttpServer local, como `FakeBunny`) y `FakeBedrock` (`endpointOverride`): respuesta normal, 429 en primario → respaldo, JSON mode, `ai_call` registra ambos intentos con `was_fallback`, `cachedTokens` del usage.
- `PlatformAiControllerIT` (MockMvc): CRUD del catálogo, 409 al borrar asignado, validación de kind en asignaciones, `/test` con ajustes propuestos sin persistir, usage agrega bien, auditoría sin valores.
- `RlsInvariantTest.EXPECTED` incluye `ai_chat_cache`; `ModularityTests` acepta el módulo `ai`.

**Frontend**: tests de `ai-assignments-form`, `ai-models-table`, `ai-providers-form` (render, envío, errores por campo del 422, secretos no enviados en blanco); presupuesto de bundle ≤ 275 KB.

## 12. Despliegue

Sin variables nuevas obligatorias. `docs/deploy.md` §12 (nuevo): el superadmin configura credenciales en `/console/settings/ai`; cupo recomendado para DeepInfra 180 por modelo; Bedrock requiere un usuario IAM con `bedrock:InvokeModel` y `bedrock:ListFoundationModels` y acceso al modelo habilitado en la región. La conexión `LISTEN` es una más por proceso (sumar 1 al dimensionado de `max_connections`). `smoke-ai.sh`: `GET /api/platform/ai/assignments` responde 200 con tres secciones.

## 13. Riesgos y puntos abiertos

- **Precios de Bedrock** no vienen de una fuente automática: la semilla los marca «por confirmar» y el panel los muestra editables. El costo en `ai_call` es orientativo hasta que el superadmin los fije.
- **Ids de Bedrock** cambian por región/perfil de inferencia; «Probar» es la fuente de verdad.
- **Hilos de Tomcat**: aunque los hilos son virtuales, un módulo que exponga chat síncrono bajo pico de 2 000 usuarios tendrá miles de esperas vivas; es aceptable con virtual threads, pero ese módulo debe fijar un `maxWait` acorde a su UX (≤ 30 s en interactivo).
- **Catálogo con 30 s de retraso en la app pública**: editar un cupo o una asignación tarda hasta 30 s en aplicarse en todas las réplicas; asumido (igual que los ajustes).
- **Un solo oyente `LISTEN` por proceso**: si Postgres va detrás de un pooler en modo transacción (no es el caso hoy), `LISTEN` no funciona y la cola se sostiene solo con el sondeo de 1 s; documentado.

## 14. Enmiendas durante la ejecución

- `ai_assignment` sin `tenant_id` en esta fase: una columna `tenant_id` obligaría a RLS (`RlsInvariantTest`) y ocultaría las filas globales. El override por institución llegará con su migración.
- `ai_call` excluido explícitamente de `RlsInvariantTest` (métrica global sin texto).
- Catálogo y asignaciones se refrescan por TTL de 30 s en cada proceso (no por la versión de `platform_setting`): no hace falta tocar el módulo `settings`.
- `Retry-After` se emite desde `ProblemAdvice` cuando la `DomainException` trae la propiedad `retryAfterSeconds` (genérico, no solo IA).
- Las dependencias AWS añadidas son `bedrockruntime` y `bedrock` (esta última solo para «Probar conexión»).
- **La sección Embeddings no tiene respaldo**: un índice RAG admite un solo modelo; `AiRouter` ignora cualquier respaldo para EMBEDDING, `AiCatalog.assign` lo rechaza (422), `embed()` nunca cae a otro modelo y el portal no muestra el selector. Sustituye lo que esta spec dice en §1, §2 y §9 sobre «respaldo» para Embeddings.
- **Probar otra URL de DeepInfra exige proponer la clave**: `POST /settings/ai/test/DEEPINFRA` con una `base_url` distinta de la guardada y sin clave devuelve `step=config`, y el audit `ai.test` registra `host=` / `region=` del destino (evita que la clave guardada viaje a un host elegido por el admin).
- **Un modelo asignado no cambia de identidad**: el portal rechaza (409 `error.ai.model-in-use`) cambiar `kind` de un modelo asignado y, si es de Embeddings, cambiar proveedor, id o dimensiones.
- **`ai_call` y `ai_chat_cache` quedan fuera del respaldo por institución** (`BackupFlowTest`): métrica global y caché re-derivable.
- **`AiLeases` toma una conexión nueva del pool Hikari** (`dataSource.getConnection()`, JDBC plano, nunca la enlazada al hilo vía `DataSourceUtils`) con commit manual, solo durante la transacción corta de adquirir o liberar: con `JpaTransactionManager`, un `DataSourceTransactionManager` en `REQUIRES_NEW` reutiliza la conexión del llamador. Regla: nunca llamar a `AiCapacity.acquire` dentro de una transacción abierta (el oyente `LISTEN` sí va fuera del pool).
- **El cupo despierta de uno en uno con contador de generación** (no `notifyAll`) para no vaciar el pool al liberar; `expires_at` se calcula con el reloj de la BD.
- **Clientes de proveedor**: el cuerpo de la respuesta se lee acotado (4 MiB) y con plazo total `providerTimeout` también sobre la lectura; Bedrock sin reintentos del SDK (`doNotRetry`); `BedrockClient` publica clave y cliente en un solo holder y no imprime credenciales.
- **El registro de uso cuenta como descartadas las filas de un lote cuya inserción falla** (no reencola; el log es veraz y se limita a uno por minuto).
- **El breaker caduca la prueba en media apertura** (`probeUntil`) si nadie registra su resultado.
- **`ModelUpsert.supportsJson` y `active` son obligatorios** (`@NotNull Boolean`): omitirlos ya no activa ni desactiva un modelo por accidente.
- **Ola final de correcciones** (revisión de rama completa):
  - **TTL del lease derivado del plazo del proveedor** (sustituye «timeout_ms + 5 s» de §6.1): primario (puede reintentar) `providerTimeout × 2 + fast_fail_ms + 5 s` (llamada + backoff ≤ 0,8 s + reintento; el primer intento solo reintenta si duró menos de `fast_fail_ms`); respaldo `providerTimeout + 5 s`. En embeddings el plazo por llamada es `providerTimeout × tamaño del lote` cuando el modelo es Bedrock no Cohere (Titan: un `InvokeModel` por texto, en serie); DeepInfra y Cohere hacen una sola llamada por lote y usan `providerTimeout`. `AiCapacity.acquire(key, cap, wait)` sin TTL (65 s) queda para usos sin proveedor.
  - **El semáforo local se rehace cuando cambia el cupo** (`locals.compute`, tamaño ≠ cupo actual): en la app pública nadie llama a `reset()`; los permisos ya tomados liberan sobre el semáforo viejo.
  - **`Permit.close()` nunca lanza**: si liberar el lease falla (BD), se registra la clase de la excepción y el lease caduca por TTL; el permiso local se devuelve siempre.
  - **Clave de caché de embeddings con `dimensions` y `extra_params`**: un modelo reconfigurado (p. ej. Titan 1024 → 512) no sirve vectores con la forma anterior. Además `embed()` trata como `INVALID` (nunca cachea) cualquier vector cuya longitud difiera de `ai_model.dimensions` cuando no es null.
  - **`PUT /api/platform/settings/ai` aplica la regla de la prueba**: una `deepInfraBaseUrl` no vacía y distinta de la vigente (misma normalización: sin espacios ni barras finales) sin `deepInfraApiKey` en la misma petición → 422 `VALIDATION` y no se guarda nada; si la URL cambia se audita `ai.settings.update host=<host>` (además del `setting.update` genérico).
  - **`AiGateway.chat/embed` rechazan una transacción abierta** (`IllegalStateException`, documentado en la interfaz): el lease toma su propia conexión del pool y la del llamador quedaría retenida toda la llamada.
  - **Breaker** (§6.2): 4xx distintos de 401/403/429 no cuentan; el reintento vuelve a consultar el breaker.
  - **`platform-app` no abre el oyente** (`app.ai.listener-enabled: false` en `application-platform.yml`): el portal no llama al gateway.
- **Anthropic, cadena y desborde (2026-10-14, V28/V29; ADR [[0064-gateway-ia-multiproveedor-cadena-y-desborde]], plan `docs/superpowers/plans/2026-10-14-gateway-ia-multiproveedor.md`):**
  - Anthropic (Claude, Messages API) es el tercer proveedor, solo Chat (sin embeddings); clave y URL en los ajustes cifrados del portal; V28 siembra tres modelos Claude inactivos.
  - Cada sección de Chat admite una cadena ordenada de hasta 5 modelos (primario + 4 respaldos, `ai_assignment_model`, V29), sin pesos; Embeddings sigue sin respaldo (§14, enmienda anterior).
  - Desborde inmediato por cupo: si el primario está lleno, enfriándose tras un 429 (`Retry-After` ≤ 30 s) o con el breaker abierto, la llamada pasa al siguiente; si todos están ocupados hay una pasada de espera acotada por `maxWait`, no FIFO. `ai.queue.fallback_wait_ms` ya no afecta al chat.
  - Uso: `spilloverCalls` y `circuitOpen`; `status()` considera la cadena. Pendiente: equidad por institución, instantánea única en `AiCatalog`.
