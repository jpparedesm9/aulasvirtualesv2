-- Búsqueda semántica: vectores de mensajes del foro y producto escalar (spec docs/superpowers/specs/2026-10-13-busqueda-semantica-diseno.md §3).
-- Tabla nueva con RLS forzada y sin GRANT (default privileges, como V9+). No hay backfill: no se toca ninguna fila existente.

-- ---------------------------------------------------------------- vector de un mensaje (1:1 con forum_post)
CREATE TABLE forum_post_embedding (
  post_id     uuid PRIMARY KEY REFERENCES forum_post(id) ON DELETE CASCADE,
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  space_id    uuid NOT NULL REFERENCES forum_space(id) ON DELETE CASCADE,
  model_id    text NOT NULL,
  dimensions  int NOT NULL CHECK (dimensions > 0),
  vector      real[] NOT NULL,
  norm        real NOT NULL CHECK (norm > 0),
  text_hash   bytea NOT NULL,
  embedded_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT forum_post_embedding_dims_ck CHECK (cardinality(vector) = dimensions)
);
ALTER TABLE forum_post_embedding ENABLE ROW LEVEL SECURITY;
ALTER TABLE forum_post_embedding FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON forum_post_embedding
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
CREATE INDEX forum_post_embedding_space_idx ON forum_post_embedding(space_id, model_id);

-- ---------------------------------------------------------------- producto escalar (NULL si las longitudes difieren o algún argumento es NULL)
CREATE FUNCTION forum_dot(a real[], b real[]) RETURNS double precision
LANGUAGE sql IMMUTABLE PARALLEL SAFE STRICT AS $$
  SELECT CASE WHEN cardinality(a) = cardinality(b)
              THEN (SELECT sum(x::double precision * y::double precision) FROM unnest(a, b) AS t(x, y))
         END
$$;
