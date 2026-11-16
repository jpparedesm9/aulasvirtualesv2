-- compat: additive
-- Los índices de V56 sobre (item_id, user_id) son parciales (quiz_attempt_number_uq: WHERE NOT preview; quiz_attempt_open_uq: WHERE
-- state = 'IN_PROGRESS'), así que el planificador no puede usarlos en las consultas que piden todos los intentos de una persona en un
-- cuestionario (p. ej. cuántas veces le salió ya cada pregunta, al empezar un intento) ni en el borrado en cascada desde quiz_activity
-- (item_id): ambas recorrían la tabla entera. Uno sin predicado sirve a las dos.
CREATE INDEX quiz_attempt_item_user_idx ON quiz_attempt(item_id, user_id);
