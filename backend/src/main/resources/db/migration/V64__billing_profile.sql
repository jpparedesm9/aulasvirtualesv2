-- compat: additive
-- Perfiles de facturación guardados (spec docs/superpowers/specs/2026-11-21-checkout-unico-y-perfiles-de-facturacion-diseno.md §5.3): los
-- datos del pagador que el checkout rellena la próxima vez. Ámbito INSTITUTION (owner_user_id nulo; los gestiona quien tiene
-- billing:manage) o PERSONAL (owner_user_id = el usuario; solo él). Hasta 5 por ámbito, uno predeterminado.
-- additive: tabla nueva; el backend N-1 no la conoce ni la lee.
--
-- A diferencia del resto de cobros (globales, sin RLS), es dato personal de una institución: RLS forzada como el resto del esquema, y el
-- servicio además filtra siempre por institución y dueño. Sin GRANT: default privileges (como V9+). Fuera del respaldo nativo: va cifrada
-- con la clave maestra de la plataforma y otra instalación no la abriría.
-- data_enc: los seis datos (tipo e identificación, nombre, dirección, teléfono y correo) en un JSON cifrado con SecretBox (AES-256-GCM) y
-- el contexto billing-profile:<institución>:<id>. Nada de la tarjeta, nunca.
CREATE TABLE billing_profile (
  id             uuid PRIMARY KEY,
  tenant_id      uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  owner_user_id  uuid REFERENCES app_user(id) ON DELETE CASCADE,
  label          text CHECK (label IS NULL OR length(label) BETWEEN 1 AND 40),
  data_enc       bytea NOT NULL,
  is_default     boolean NOT NULL DEFAULT false,
  consent_at     timestamptz NOT NULL,
  consent_by     uuid NOT NULL,
  created_at     timestamptz NOT NULL DEFAULT now(),
  updated_at     timestamptz NOT NULL DEFAULT now(),
  updated_by     uuid
);
CREATE INDEX billing_profile_owner_idx ON billing_profile (tenant_id, owner_user_id);
-- un predeterminado por ámbito: el de la institución y el de cada usuario
CREATE UNIQUE INDEX billing_profile_default_institution_uq ON billing_profile (tenant_id) WHERE is_default AND owner_user_id IS NULL;
CREATE UNIQUE INDEX billing_profile_default_personal_uq ON billing_profile (tenant_id, owner_user_id) WHERE is_default AND owner_user_id IS NOT NULL;

ALTER TABLE billing_profile ENABLE ROW LEVEL SECURITY;
ALTER TABLE billing_profile FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON billing_profile
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
