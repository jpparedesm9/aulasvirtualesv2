# Laboratorio de actividades (huella en BD)
Scripts PHP CLI sobre Moodle 5.0.11 (ver [[moodle-ejecucion-actividades-evaluativas]]). `lib.php` define `begin()/end_()` (diferencia de filas por tabla, eventos de log, adhoc y `event` nuevos) y helpers.
Ajustar la ruta de `config.php` en `lib.php`. Ejecutar: `php -d max_input_vars=6000 10_assign.php`; salida en `out/<script>.txt` (copias en `resultados/`).
`snapctl.php begin|end` mide procesos externos (cron/adhoc CLI). `ui_tour.js` = flujos Playwright (capturas `80-`..`95-` en `moodle-ui/`). `act.zip` = paquete SCORM 1.2 mínimo.
Nota: los conteos son GLOBALES; otros agentes escribían en paralelo (ruido en role_assignments, question_*, quiz_attempts, logstore).
