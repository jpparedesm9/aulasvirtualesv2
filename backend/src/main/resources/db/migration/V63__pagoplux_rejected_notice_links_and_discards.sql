-- compat: additive
-- PagoPlux, ola 3 (Rulings R1, R4 y R9 del plan docs/superpowers/plans/2026-11-19-pagoplux-ola3.md): «Anular registro» y «Descartar fila de
-- cuarentena». Hasta V62 una fila de cuarentena resuelta no decía CÓMO se resolvió, así que un aviso registrado con el id o el importe
-- equivocados no se podía deshacer desde la aplicación (solo por SQL) y una fila que no era un cobro real solo se cerraba por SQL. Dos
-- columnas nuevas y nulas lo resuelven sin tocar lo que ya hay:
--   registered_event_id: el aviso que CREÓ «Registrar aviso» desde esta fila. Es lo que permite anular ese aviso y reabrir exactamente
--     esta fila (y no otra de la misma transacción: R7).
--   discard_note: la nota de quien la descartó. Texto libre de una persona de la plataforma: solo se lee por SQL; ni la API, ni la bandeja,
--     ni la auditoría la exponen.
-- Cómo se lee una fila resuelta (resolved_at no nulo):
--   registered_event_id no nulo => la registró «Registrar aviso» y ese es su aviso (mientras exista: si se borra queda nulo).
--   discard_note no nula        => se descartó desde la bandeja.
--   ninguna de las dos          => ya existía el aviso de esa transacción (ALREADY_RECORDED) o la cerró a mano el SQL de la ola 2.
--
-- additive: dos columnas nuevas y nulas, sin índice (la tabla solo crece con avisos autenticados ilegibles y la bandeja las lista con un
-- escaneo filtrado). El backend N-1 (v2.15.0) no las conoce ni las pide: sigue insertando (V61) y resolviendo (V62) sin ellas y leyendo por
-- nombre de columna. Con la imagen anterior, un aviso registrado a mano queda SIN enlace a su fila: «Anular registro» responde que no se
-- puede (NO_SOURCE) y sigue valiendo la receta SQL de docs/deploy.md §54.9; y las filas descartadas con esta versión están resueltas, así
-- que N-1 simplemente no las lista (como las de V62).

-- ON DELETE SET NULL: borrar el aviso (lo hace «Anular registro», y también la receta SQL) ni se bloquea por esta fila ni la borra; solo
-- se pierde el enlace. Por eso «Anular registro» reabre la fila ANTES de borrar el aviso: el SET NULL borraría el enlace que necesita
-- para saber qué fila reabrir. Solo «Registrar aviso» escribe la columna, en la misma transacción que crea el aviso y bloquea la fila
-- (FOR UPDATE).
ALTER TABLE pagoplux_rejected_notice ADD COLUMN registered_event_id uuid REFERENCES pagoplux_event (id) ON DELETE SET NULL;

-- Nota obligatoria de 1 a 500 caracteres cuando existe (la valida el servicio antes; el CHECK es la barrera de la tabla). Nula = no
-- descartada. Tabla global sin RLS, como V61: no cambia sus privilegios.
ALTER TABLE pagoplux_rejected_notice ADD COLUMN discard_note text CHECK (discard_note IS NULL OR length(discard_note) BETWEEN 1 AND 500);
