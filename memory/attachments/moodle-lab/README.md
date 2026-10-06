# Laboratorio Moodle 5.0.11 — scripts

Scripts usados en [[moodle-laboratorio-ejecucion-real]]. Las rutas absolutas apuntan al scratchpad de la sesión original: ajustarlas.

- `mkusers.php` — crea docente/estudiantes y los matricula (API `user_create_user`, `enrol_plugin::enrol_user`).
- `mkq.php` — añade preguntas truefalse/multichoice a un quiz (`save_question`, `quiz_add_quiz_question`).
- `adm.php` — recorre el árbol de ajustes de administración y cuenta por sección.
- `tour.js` — Playwright: 32 páginas por rol con capturas y métricas.
- `flow1.js` / `flow2.js` — Playwright: crear quiz, intento del estudiante, foro, informes.
Requisitos: PHP ≥ 8.2 con `max_input_vars=6000`, PostgreSQL, `debug=DEVELOPER` sólo para el generador.

## Prueba de carga y cron (segunda ronda)
- `load.js` — usuarios virtuales HTTP (login real, dashboard+AJAX, curso, notas, foro, intento completo de quiz). `node load.js '[{"vus":120,"secs":50},{"vus":120,"secs":70}]' 2000`
- `mon3.py` — CPU exacta por grupo (/proc), CPU de backends PostgreSQL vía `cutime` del postmaster y `pg_stat_database`.
- `runcfg2.sh` — ejecuta una configuración (workers FPM, VUs, think time).
- `seed.php` / `setpw.php` — 2 000 usuarios + 1 500 matrículas + quiz de 10 preguntas.
- `carga/*.json` — resultados; `carga/cron1.log` — cron real recortado.
Resultados interpretados en [[moodle-prueba-carga-capacidad]] y [[moodle-cron-colas-observado]].

## Backup / restore / copia / reset / borrado (carpeta `backup/`)
Resultados en [[moodle-ejecucion-backup-restore]] y [[moodle-ejecucion-copia-reset-borrado]]. Todos con rutas absolutas del scratchpad original (ajustar); `php -d max_input_vars=6000`.
- `bk_backup.php <curso> <users 0|1> <out.mbz>` — backup por `backup_controller` con tiempos/memoria. `bk_patch_qbank.py` — parche del XML para el curso 2 (preguntas bajo `top`).
- `bk_restore.php <mbz> <new|adding|deleting> <shortname|courseid> [users] [dir_captura]` — restore task a task con cronometraje y volcado de `backup_ids_temp` (tabla TEMPORAL de sesión).
- `bk_enrich.php`, `bk_users.php` — enriquecen un curso (eventos, finalización, availability, grupos, usuarios propios `bkusr1..3`).
- `bk_copy.php` + `bk_poll_controllers.sh` — copia asíncrona (`copy_helper`) y traza de estados; ejecutar con `admin/cli/adhoc_task.php --id=<n>`.
- `bk_reset.php`, `bk_recycle.php`, `bk_bin_restore.php`, `bk_bin_cleanup.php`, `bk_delete_course.php`, `bk_delete_user.php`, `bk_auto.php` — reset, papelera, borrados y backup automatizado de un curso.
- `bk_snapshot.sh` / `bk_diff.sh` (conteo exacto de todas las tablas antes/después), `bk_course_counts.php` (todo lo que cuelga de un curso), `bk_user_refs.php` (todo lo que referencia a un usuario), `bk_orphans.sql` (31 comprobaciones de huérfanos sin FKs).

## Validación del motor de preguntas
- `validacion-motor-preguntas.php [MOODLE_DIR] [filtro-regex] [salida.json]` — 362 comprobaciones del `question_engine` (19 qtypes, 11 comportamientos, estados, versionado, aleatorias, persistencia, microbenchmark). Crea el curso `LIVE_qe_motor` y `qe_student1`; resultados en [[moodle-validacion-motor-preguntas]]. Carga los *helpers* de pruebas de Moodle sin PHPUnit (extrae `question_test_helper`/`test_question_maker`).
