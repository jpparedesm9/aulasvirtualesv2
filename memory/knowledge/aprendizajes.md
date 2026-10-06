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

Volver a [[00-index]] · [[estado-actual]]
