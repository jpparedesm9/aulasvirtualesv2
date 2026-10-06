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
