-- compat: additive
-- PagoPlux, ola 2 (Rulings R3, R4 y R8 del plan docs/superpowers/plans/2026-11-19-pagoplux-ola2.md): «Registrar aviso». Una fila de
-- cuarentena con state = PAGADO es dinero recibido que nunca se aplicó; el portal la convierte en un aviso abierto y sin casar
-- (pagoplux_event) que «Vincular a pedido» liquida, y la fila queda RESUELTA: sale de la lista de la bandeja pero la tabla la conserva.
-- additive: columna nueva y nula. El backend N-1 no la conoce: sigue insertando sin ella (V61 no la pide) y leyendo por nombre de
-- columna, así que con la imagen anterior las filas resueltas simplemente siguen apareciendo en su lista (ver el retroceso en docs/deploy.md §54.7).

-- Nula = sin resolver. La fija «Registrar aviso», en la misma transacción que bloquea la fila (FOR UPDATE) y crea el aviso, así dos
-- operadores a la vez no crean dos avisos. Tabla global sin RLS, como V61: no cambia sus privilegios.
-- Sin índice nuevo: con el orden fijado (las PAGADO sin resolver primero y después por received_at DESC) la consulta de la bandeja es un
-- escaneo filtrado (resolved_at IS NULL) con top-N, y con el volumen esperado (la tabla solo crece con avisos autenticados ilegibles) un
-- índice no se justifica; si la tabla crece, se decide junto con la retención y los índices de la cuarentena, en otra migración.
ALTER TABLE pagoplux_rejected_notice ADD COLUMN resolved_at timestamptz;
