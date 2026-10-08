-- Material de curso, fase 2: Bunny Stream (spec docs/superpowers/specs/2026-10-07-material-de-curso-y-bunny-diseno.md §5).
-- Colección de Bunny por institución, cola global de borrados remotos y búsqueda de la institución de un vídeo para el webhook.
-- Sin GRANT: el rol de runtime recibe DML por las default privileges de init (como V9 y V11).

-- ---------------------------------------------------------------- colección de Bunny de cada institución
-- Una biblioteca para toda la plataforma y una colección por institución; si cambia la biblioteca se crea otra colección.
CREATE TABLE media_collection (
  tenant_id     uuid PRIMARY KEY REFERENCES tenant(id) ON DELETE CASCADE,
  library_id    text NOT NULL CHECK (library_id ~ '^[0-9]{1,12}$'),
  collection_id text NOT NULL CHECK (length(collection_id) BETWEEN 1 AND 64),
  created_at    timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE media_collection ENABLE ROW LEVEL SECURITY;
ALTER TABLE media_collection FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON media_collection
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- borrados pendientes en Bunny (global: solo biblioteca y GUID)
-- Borrar un ítem nunca espera a Bunny: la fila se procesa con reintentos y espera exponencial (tarea de media).
CREATE TABLE media_remote_deletion (
  id              uuid PRIMARY KEY,
  library_id      text NOT NULL,
  external_id     text NOT NULL,
  attempts        int NOT NULL DEFAULT 0 CHECK (attempts >= 0),
  next_attempt_at timestamptz NOT NULL DEFAULT now(),
  last_error      text CHECK (last_error IS NULL OR length(last_error) <= 200),
  created_at      timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT media_remote_deletion_uq UNIQUE (library_id, external_id)
);
CREATE INDEX media_remote_deletion_due_idx ON media_remote_deletion(next_attempt_at);

-- ---------------------------------------------------------------- subidas abandonadas (limpieza a las 48 h)
CREATE INDEX media_video_stale_upload_idx ON media_video(created_at)
  WHERE provider = 'BUNNY' AND status IN ('CREATED','UPLOADING');

-- ---------------------------------------------------------------- institución de un vídeo para el webhook (llega sin host)
-- Con FORCE ROW LEVEL SECURITY y un dueño que no es superusuario (producción migra con `aulas`), una función SECURITY DEFINER
-- sigue sujeta a tenant_isolation y no vería filas de ninguna institución. Esta política solo la cumple el dueño de la tabla
-- (dentro de la función current_user es el dueño); aulas_app nunca la cumple. Las políticas permisivas se combinan con OR.
CREATE POLICY definer_lookup ON media_video FOR SELECT
  USING (current_user = (SELECT pg_get_userbyid(c.relowner) FROM pg_class c WHERE c.oid = 'public.media_video'::regclass));

-- Devuelve solo el tenant_id de un GUID de Bunny (los GUID no son adivinables); nada más sale de la tabla.
CREATE FUNCTION media_video_tenant(p_external_id text) RETURNS uuid
  LANGUAGE sql STABLE SECURITY DEFINER
  SET search_path = pg_catalog, public
AS $$
  SELECT tenant_id FROM public.media_video WHERE provider = 'BUNNY' AND external_id = p_external_id
$$;
