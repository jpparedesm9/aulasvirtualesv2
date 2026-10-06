# Laboratorio Moodle 5.0.11 — scripts

Scripts usados en [[moodle-laboratorio-ejecucion-real]]. Las rutas absolutas apuntan al scratchpad de la sesión original: ajustarlas.

- `mkusers.php` — crea docente/estudiantes y los matricula (API `user_create_user`, `enrol_plugin::enrol_user`).
- `mkq.php` — añade preguntas truefalse/multichoice a un quiz (`save_question`, `quiz_add_quiz_question`).
- `adm.php` — recorre el árbol de ajustes de administración y cuenta por sección.
- `tour.js` — Playwright: 32 páginas por rol con capturas y métricas.
- `flow1.js` / `flow2.js` — Playwright: crear quiz, intento del estudiante, foro, informes.
Requisitos: PHP ≥ 8.2 con `max_input_vars=6000`, PostgreSQL, `debug=DEVELOPER` sólo para el generador.
