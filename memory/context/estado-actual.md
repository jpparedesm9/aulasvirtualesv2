---
tipo: estado
proyecto: "Aulas Virtuales v2"
estado: planificacion
actualizado: 2026-10-06
tags: [contexto, estado]
---

# Estado actual

Proyecto en fase de **idea**. Repositorio vacío; solo se definió el stack base (Spring Boot, PostgreSQL, Next.js desplegable en Cloudflare Pages) y el propósito: un entorno de educación virtual.

## Hecho (2026-10-06)
- Estudio de **Moodle 5.0.11** desde su código fuente: 44 notas en `knowledge/moodle/` (arquitectura, identidad/roles/matrícula, cursos, actividades, evaluación, integración, datos/operación/seguridad). Entrada: [[moodle-00-mapa]]; conclusiones: [[moodle-sintesis-nueva-plataforma]].
- ADR 0001–0005 en estado *propuesta* (monolito modular, PostgreSQL con integridad real, permisos por contexto, actividades como SPI, gradebook como proyección).

- Laboratorio: Moodle 5.0.11 instalado y ejecutado (PostgreSQL 16); 45 capturas, huella de BD por flujo, historias de usuario por rol y catálogo de ajustes ([[moodle-laboratorio-ejecucion-real]]).

- Pase profundo (21 notas leídas en código) y **experimentos en vivo**: carga y capacidad, cron, validación de 222 casos dorados (gradebook, permisos, restricciones, finalización), actividades, API/REST v2/LTI y backup/restore. Cierre y huecos: [[moodle-requisitos-verificados-y-cobertura]].
- ADR 0006–0009 propuestos (rendimiento, API, export/clonación de curso, casos dorados).

- Segunda ronda de cierre: ablación de optimizaciones, contrato real de la app móvil (código de la app 5.3.0), notas de versión/roadmap/licencias desde `moodle/devdocs`, motor de preguntas validado (362 comprobaciones), frontend en navegador real, accesibilidad WCAG, y **fixtures JSON neutrales** (168 casos, 25 divergencias recomendadas). Estado final del estudio: [[moodle-requisitos-verificados-y-cobertura]].
- ADR 0010–0012 propuestos (frontend/accesibilidad, fixtures con modos, licencia).

- **Diseño y plan de la base backend** (2026-10-06): spec `docs/superpowers/specs/2026-10-06-base-plataforma-multitenant-diseno.md` y plan de 14 tareas `docs/superpowers/plans/2026-10-06-base-plataforma-multitenant.md` (Spring Boot 4 + Modulith, PostgreSQL 17 con RLS, registro de instituciones por subdominio/dominio propio, JWT stateless, permisos rol×capability×nodo, temas por tokens, S3, i18n es/en, Docker/Caddy/Cloud Run). ADR 0013–0017 propuestos.

## En curso
- Ejecutar el plan de la base backend (tareas 1–14). El frontend Next.js queda para la fase siguiente.
- Revisión de los ADR propuestos (0001–0017). El estudio de Moodle se considera **completo salvo los huecos listados** en [[moodle-requisitos-verificados-y-cobertura]] §4b.

## Bloqueos
- Ninguno.

Relacionado: [[00-index]] · [[objetivos]] · [[backlog]]
