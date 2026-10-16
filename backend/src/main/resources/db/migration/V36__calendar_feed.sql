-- Calendario fase 3D: enlace de suscripción al calendario (spec 2026-10-16-calendario-fase-3-diseno §3D).
-- Un enlace secreto por usuario: solo se guarda el hash SHA-256 (64 hex) del token; generar uno nuevo sustituye la fila (rota) y
-- borrar el usuario o la institución la borra. El token es un secreto, así que esta tabla nunca entra en el respaldo.
CREATE TABLE calendar_feed (
  tenant_id    uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  user_id      uuid NOT NULL UNIQUE REFERENCES app_user(id) ON DELETE CASCADE,
  token_hash   text NOT NULL UNIQUE,
  created_at   timestamptz NOT NULL DEFAULT now(),
  last_used_at timestamptz,
  PRIMARY KEY (user_id),
  CONSTRAINT calendar_feed_token_hash_ck CHECK (char_length(token_hash) = 64)
);
CREATE INDEX calendar_feed_tenant_idx ON calendar_feed (tenant_id);

ALTER TABLE calendar_feed ENABLE ROW LEVEL SECURITY;
ALTER TABLE calendar_feed FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON calendar_feed
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
