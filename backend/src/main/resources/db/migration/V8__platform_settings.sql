-- Ajustes de plataforma editables en caliente (tablas globales, sin RLS). Los secretos se guardan cifrados (AES-GCM) en value_cipher.
CREATE TABLE platform_setting (
  key          text PRIMARY KEY,
  value_plain  text,
  value_cipher bytea,
  version      bigint NOT NULL DEFAULT 1,
  updated_by   uuid REFERENCES platform_user(id),
  updated_at   timestamptz NOT NULL DEFAULT now(),
  CHECK (value_plain IS NULL OR value_cipher IS NULL)
);

-- Contador global: la app pública consulta solo esta fila para saber si debe recargar.
CREATE TABLE platform_setting_version (
  id      smallint PRIMARY KEY CHECK (id = 1),
  version bigint NOT NULL
);
INSERT INTO platform_setting_version (id, version) VALUES (1, 0);

-- Auditoría de operaciones de plataforma: quién y qué; nunca valores.
CREATE TABLE platform_audit (
  id     uuid PRIMARY KEY,
  at     timestamptz NOT NULL DEFAULT now(),
  actor  uuid NOT NULL REFERENCES platform_user(id),
  action text NOT NULL,
  key    text,
  detail text
);
CREATE INDEX platform_audit_at_idx ON platform_audit(at DESC);
