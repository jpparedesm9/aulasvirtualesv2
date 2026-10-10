-- Módulo de IA (spec docs/superpowers/specs/2026-10-10-modulo-ia-proveedores-y-gateway-diseno.md §3).
-- Tablas globales sin RLS salvo ai_chat_cache (texto de la institución). Sin GRANT: default privileges (como V9+).

-- ---------------------------------------------------------------- catálogo
CREATE TABLE ai_model (
  id              uuid PRIMARY KEY,
  provider        text NOT NULL CHECK (provider IN ('BEDROCK','DEEPINFRA')),
  kind            text NOT NULL CHECK (kind IN ('CHAT','EMBEDDING')),
  model_id        text NOT NULL CHECK (length(model_id) BETWEEN 1 AND 160),
  label           text NOT NULL CHECK (length(label) BETWEEN 1 AND 80),
  price_in        numeric(10,4) CHECK (price_in IS NULL OR price_in >= 0),
  price_out       numeric(10,4) CHECK (price_out IS NULL OR price_out >= 0),
  price_cached    numeric(10,4) CHECK (price_cached IS NULL OR price_cached >= 0),
  max_concurrency int  NOT NULL DEFAULT 100 CHECK (max_concurrency BETWEEN 1 AND 10000),
  supports_json   boolean NOT NULL DEFAULT false,
  dimensions      int CHECK (dimensions IS NULL OR dimensions BETWEEN 64 AND 8192),
  extra_params    jsonb,
  active          boolean NOT NULL DEFAULT false,
  sort_order      int NOT NULL DEFAULT 100,
  notes           text CHECK (notes IS NULL OR length(notes) <= 500),
  last_test_ok    boolean,
  last_test_at    timestamptz,
  last_test_ms    int,
  updated_at      timestamptz NOT NULL DEFAULT now(),
  UNIQUE (provider, model_id)
);

-- ---------------------------------------------------------------- asignación por sección (solo global en esta fase)
CREATE TABLE ai_assignment (
  slot              text PRIMARY KEY CHECK (slot IN ('TEACHER','STUDENT','EMBEDDING')),
  primary_model_id  uuid REFERENCES ai_model(id) ON DELETE SET NULL,
  fallback_model_id uuid REFERENCES ai_model(id) ON DELETE SET NULL,
  temperature       numeric(3,2) NOT NULL DEFAULT 0.30 CHECK (temperature BETWEEN 0 AND 2),
  max_tokens        int CHECK (max_tokens IS NULL OR max_tokens BETWEEN 16 AND 65536),
  updated_at        timestamptz NOT NULL DEFAULT now(),
  CHECK (primary_model_id IS NULL OR fallback_model_id IS NULL OR primary_model_id <> fallback_model_id)
);
INSERT INTO ai_assignment (slot) VALUES ('TEACHER'), ('STUDENT'), ('EMBEDDING');

-- ---------------------------------------------------------------- cupo global: una fila por llamada en vuelo
CREATE TABLE ai_lease (
  id          uuid PRIMARY KEY,
  model_key   text NOT NULL,
  acquired_at timestamptz NOT NULL DEFAULT now(),
  expires_at  timestamptz NOT NULL
);
CREATE INDEX ai_lease_model_live_idx ON ai_lease(model_key, expires_at);

-- ---------------------------------------------------------------- caché de chat (determinista; texto de la institución → RLS)
CREATE TABLE ai_chat_cache (
  cache_key         bytea NOT NULL,
  tenant_id         uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  model_key         text NOT NULL,
  content           text NOT NULL,
  prompt_tokens     int NOT NULL DEFAULT 0,
  completion_tokens int NOT NULL DEFAULT 0,
  hits              int NOT NULL DEFAULT 0,
  created_at        timestamptz NOT NULL DEFAULT now(),
  expires_at        timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, cache_key)
);
ALTER TABLE ai_chat_cache ENABLE ROW LEVEL SECURITY;
ALTER TABLE ai_chat_cache FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON ai_chat_cache
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
CREATE INDEX ai_chat_cache_expires_idx ON ai_chat_cache(expires_at);

-- ---------------------------------------------------------------- caché de embeddings (global; solo hash y vector)
CREATE TABLE ai_embedding_cache (
  cache_key  bytea NOT NULL,
  model_key  text NOT NULL,
  vector     real[] NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  expires_at timestamptz NOT NULL,
  PRIMARY KEY (model_key, cache_key)
);
CREATE INDEX ai_embedding_cache_expires_idx ON ai_embedding_cache(expires_at);

-- ---------------------------------------------------------------- uso: métrica, no historia (sin FK ni RLS; nunca texto)
CREATE TABLE ai_call (
  id                uuid PRIMARY KEY,
  at                timestamptz NOT NULL DEFAULT now(),
  tenant_id         uuid,
  slot              text NOT NULL,
  provider          text NOT NULL,
  model_id          text NOT NULL,
  was_fallback      boolean NOT NULL DEFAULT false,
  from_cache        boolean NOT NULL DEFAULT false,
  prompt_tokens     int NOT NULL DEFAULT 0,
  completion_tokens int NOT NULL DEFAULT 0,
  cached_tokens     int NOT NULL DEFAULT 0,
  latency_ms        int NOT NULL DEFAULT 0,
  queue_wait_ms     int NOT NULL DEFAULT 0,
  outcome           text NOT NULL CHECK (outcome IN ('OK','CACHE','RATE_LIMITED','TIMEOUT','CIRCUIT_OPEN','BUSY','INVALID','ERROR')),
  cost_usd          numeric(12,6) NOT NULL DEFAULT 0
);
CREATE INDEX ai_call_at_idx ON ai_call(at DESC);
CREATE INDEX ai_call_tenant_at_idx ON ai_call(tenant_id, at DESC);

-- ---------------------------------------------------------------- semilla del catálogo: todo inactivo hasta «Probar»
INSERT INTO ai_model (id, provider, kind, model_id, label, price_in, price_out, price_cached, max_concurrency, supports_json, dimensions, extra_params, sort_order, notes) VALUES
 (gen_random_uuid(), 'DEEPINFRA', 'CHAT', 'deepseek-ai/DeepSeek-V3.2', 'DeepSeek V3.2', 0.26, 0.38, 0.13, 180, true, NULL, NULL, 10,
  'Precios 2026-10 por confirmar. Cupo 180 (< 200 concurrentes por modelo en DeepInfra).'),
 (gen_random_uuid(), 'DEEPINFRA', 'CHAT', 'openai/gpt-oss-120b', 'gpt-oss-120b', 0.05, 0.45, NULL, 180, true, NULL, '{"reasoning_effort":"low"}', 20,
  'El más rápido. Modelo razonador: sin reasoning_effort=low gasta tokens ocultos. Precios por confirmar.'),
 (gen_random_uuid(), 'DEEPINFRA', 'CHAT', 'meta-llama/Llama-4-Maverick-17B-128E-Instruct-FP8', 'Llama 4 Maverick', 0.15, 0.60, NULL, 180, true, NULL, NULL, 30,
  'Barato, calidad media. Precios por confirmar.'),
 (gen_random_uuid(), 'DEEPINFRA', 'EMBEDDING', 'BAAI/bge-m3', 'bge-m3', 0.01, 0, NULL, 180, false, 1024, NULL, 40,
  'Multilingüe, 1024 dimensiones. Precio por confirmar.'),
 (gen_random_uuid(), 'BEDROCK', 'CHAT', 'anthropic.claude-sonnet-5-5', 'Claude Sonnet 5.5 (Bedrock)', 2.00, 10.00, 0.20, 50, false, NULL, NULL, 50,
  'Sugerido para Profesores (inteligente). Puede requerir prefijo de perfil de inferencia (us./eu.). Precio Bedrock por confirmar.'),
 (gen_random_uuid(), 'BEDROCK', 'CHAT', 'anthropic.claude-haiku-5-5', 'Claude Haiku 5.5 (Bedrock)', 0.10, 0.50, 0.01, 50, false, NULL, NULL, 60,
  'Sugerido para Estudiantes (liviano). Puede requerir prefijo de perfil de inferencia. Precio Bedrock por confirmar.'),
 (gen_random_uuid(), 'BEDROCK', 'CHAT', 'amazon.nova-lite-v1:0', 'Amazon Nova Lite', 0.06, 0.24, NULL, 50, false, NULL, NULL, 70,
  'Respaldo barato. Precio por confirmar.'),
 (gen_random_uuid(), 'BEDROCK', 'EMBEDDING', 'amazon.titan-embed-text-v2:0', 'Titan Text Embeddings v2', 0.02, 0, NULL, 50, false, 1024, NULL, 80,
  '1024 dimensiones. Precio por confirmar.');
