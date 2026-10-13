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
-- text_hash = SHA-256 del TEXTO FUENTE del mensaje, no del texto indexado (recortado), para que el job detecte en SQL qué cambió:
--   sha256(convert_to(CASE WHEN p.depth = 0 AND s.kind <> 'VIDEO' THEN t.title ELSE '' END || E'\n\n' || p.body, 'UTF8'))
-- (campos crudos, sin recortar; Java calcula la misma concatenación en SemanticText.sourceHash).

-- ---------------------------------------------------------------- recorrido del job: mensajes visibles de la institución, los más recientes primero
CREATE INDEX forum_post_visible_recent_idx ON forum_post(tenant_id, created_at DESC, id DESC)
  WHERE hidden_at IS NULL AND deleted_at IS NULL;

-- ---------------------------------------------------------------- producto escalar (NULL si las longitudes difieren o algún argumento es NULL)
CREATE FUNCTION forum_dot(a real[], b real[]) RETURNS double precision
LANGUAGE sql IMMUTABLE PARALLEL SAFE STRICT AS $$
  SELECT CASE WHEN cardinality(a) = cardinality(b)
              THEN (SELECT sum(x::double precision * y::double precision) FROM unnest(a, b) AS t(x, y))
         END
$$;
