-- compat: additive
-- PagoPlux, ola 1 de correcciones (I5, Ruling R1 del plan docs/superpowers/plans/2026-11-19-pagoplux-ola1.md): cuarentena de los avisos
-- AUTENTICADOS pero inaceptables (cuerpo vacío o mayor que el tope, no JSON, no objeto, campo obligatorio ausente o de tipo erróneo). El
-- webhook guarda aquí una fila y responde 200 (antes 401: el aviso se perdía y gastaba el cupo de rechazos por IP).
-- additive: tabla nueva que el backend N-1 no conoce ni lee; con la imagen anterior simplemente no se escribe.

-- Tabla GLOBAL sin tenant_id ni RLS, como pagoplux_event (V60): la lista el portal de plataforma. Sin GRANT: privilegios por defecto (V9+).
-- Nunca guarda el cuerpo ni valores libres: solo el motivo (código fijo), los NOMBRES de los campos que fallan, y si se pudieron leer, el
-- id_transaccion y el state saneados (solo [A-Za-z0-9_ -], a lo sumo 128 y 32 caracteres), el importe en centavos y el tamaño del cuerpo.
-- Sin índice único: una cuarentena no es un aviso (no liquida ni casa pedidos) y su reenvío es otra fila.
CREATE TABLE pagoplux_rejected_notice (
  id             uuid PRIMARY KEY,
  received_at    timestamptz NOT NULL DEFAULT now(),
  reason         text NOT NULL CHECK (reason IN ('EMPTY_BODY','BODY_TOO_LARGE','NOT_JSON','NOT_AN_OBJECT','INVALID_FIELDS')),
  failing_fields text CHECK (length(failing_fields) <= 64 AND failing_fields ~ '^[a-z_]+(,[a-z_]+)*$'),   -- p. ej. «state,amount»
  transaction_id text CHECK (length(transaction_id) BETWEEN 1 AND 128 AND transaction_id !~ '[^A-Za-z0-9_ -]'),
  state          text CHECK (length(state) BETWEEN 1 AND 32 AND state !~ '[^A-Za-z0-9_ -]'),
  amount_cents   int  CHECK (amount_cents > 0),
  body_size      int  NOT NULL CHECK (body_size >= 0)                 -- bytes; 16385 = «mayor que el tope de 16 KiB» (no se lee más)
);
-- La bandeja lista las más recientes primero.
CREATE INDEX pagoplux_rejected_notice_received_idx ON pagoplux_rejected_notice (received_at DESC);
