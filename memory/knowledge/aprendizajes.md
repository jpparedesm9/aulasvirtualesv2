---
tipo: conocimiento
actualizado: 2026-10-06
tags: [conocimiento, aprendizajes]
---

# Aprendizajes

Registro de lecciones y conocimiento acumulado.

## 2026-10-06
- Stack inicial: Spring Boot + PostgreSQL + Next.js (compatible Cloudflare Pages). Nuevas tecnologías se registrarán aquí.

- Moodle 5.0.11 (estudio del código): monolito PHP ~1,5 M LOC, 487 tablas, ~755 funciones web service. Su esquema **no crea FKs** (`$foreign_keys=false`), usa EAV/CSV/epoch int; su valor es el dominio. Detalle: [[moodle-sintesis-nueva-plataforma]].
- Moodle 5.0 eliminó `mod_chat`, `mod_survey`, Atto, Oracle, auth CAS/MNet; añadió `mod_subsection`, `mod_qbank` (bancos en contexto de módulo), router Slim `/api/rest/v2`, subsistemas `ai/`, `sms/`, `communication/`, penalización de calificación (`gradepenalty_duedate`).
- Core de Moodle **no** incluye certificados, Stripe, Elasticsearch ni proveedor OAuth2.
- Método: shallow clone de `MOODLE_500_STABLE` + 7 agentes en paralelo por área, escribiendo notas directamente en el vault.
- Verificado ejecutando Moodle: 487 tablas, **0 FKs reales**, 756 capabilities, 754 funciones web service, 1 767 ajustes de admin. Crear una actividad crea a la vez `course_modules`, la fila de la actividad y su `grade_item`; un intento de quiz es un log append-only (`todo → complete → gradedright/gaveup`) y publica la nota al libro en la misma petición. ([[moodle-huella-datos-por-flujo]])
- Trampas de instalación: `max_input_vars≥5000`, el instalador descarga idiomas de Internet, el generador de datos exige `debug=DEVELOPER`. ([[moodle-laboratorio-ejecucion-real]])
- Corrección: en matrícula manual `role_assignments.component` queda vacío; sólo los plugins con `roles_protected()` (cohort, meta…) llevan dueño `enrol_x`.

Volver a [[00-index]] · [[estado-actual]]
