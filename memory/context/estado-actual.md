---
tipo: estado
proyecto: "Aulas Virtuales v2"
estado: en-construccion
actualizado: 2026-10-06
tags: [contexto, estado]
---

# Estado actual

Proyecto en **construcción**: la base backend multi-tenant está implementada (225+ tests de integración con Testcontainers Postgres 17 + MinIO). Antes, en fase de idea, solo se definió el stack base (Spring Boot, PostgreSQL, Next.js desplegable en Cloudflare Pages) y el propósito: un entorno de educación virtual.

## Hecho (2026-10-06)
- Estudio de **Moodle 5.0.11** desde su código fuente: 44 notas en `knowledge/moodle/` (arquitectura, identidad/roles/matrícula, cursos, actividades, evaluación, integración, datos/operación/seguridad). Entrada: [[moodle-00-mapa]]; conclusiones: [[moodle-sintesis-nueva-plataforma]].
- ADR 0001–0005 en estado *propuesta* (monolito modular, PostgreSQL con integridad real, permisos por contexto, actividades como SPI, gradebook como proyección).

- Laboratorio: Moodle 5.0.11 instalado y ejecutado (PostgreSQL 16); 45 capturas, huella de BD por flujo, historias de usuario por rol y catálogo de ajustes ([[moodle-laboratorio-ejecucion-real]]).

- Pase profundo (21 notas leídas en código) y **experimentos en vivo**: carga y capacidad, cron, validación de 222 casos dorados (gradebook, permisos, restricciones, finalización), actividades, API/REST v2/LTI y backup/restore. Cierre y huecos: [[moodle-requisitos-verificados-y-cobertura]].
- ADR 0006–0009 propuestos (rendimiento, API, export/clonación de curso, casos dorados).

- Segunda ronda de cierre: ablación de optimizaciones, contrato real de la app móvil (código de la app 5.3.0), notas de versión/roadmap/licencias desde `moodle/devdocs`, motor de preguntas validado (362 comprobaciones), frontend en navegador real, accesibilidad WCAG, y **fixtures JSON neutrales** (168 casos, 25 divergencias recomendadas). Estado final del estudio: [[moodle-requisitos-verificados-y-cobertura]].
- ADR 0010–0012 propuestos (frontend/accesibilidad, fixtures con modos, licencia).

- **Diseño y plan de la base backend** (2026-10-06): spec `docs/superpowers/specs/2026-10-06-base-plataforma-multitenant-diseno.md` y plan de 14 tareas `docs/superpowers/plans/2026-10-06-base-plataforma-multitenant.md` (Spring Boot 4 + Modulith, PostgreSQL 17 con RLS, registro de instituciones por subdominio/dominio propio, JWT stateless, permisos rol×capability×nodo, temas por tokens, S3, i18n es/en, Docker/Caddy/Cloud Run). ADR 0013–0017 propuestos.

- **Base backend implementada** (plan `docs/superpowers/plans/2026-10-06-base-plataforma-multitenant.md`): monolito modular Spring Boot 4 (módulos `shared`, `tenancy`, `identity`, `access`, `auth`, `theming`, `storage`, `platform`), multi-tenant por fila con RLS forzada ([[0013-multitenancy-rls]]), registro de instituciones con subdominio o dominio propio verificado por TXT y TLS bajo demanda ([[0014-resolucion-host-dominios]]), login local con JWT RS256 + refresh rotatorio y SPI `AuthMethod` ([[0015-auth-jwt-stateless]]), permisos rol×capability×nodo ([[0003-permisos-roles-contextos]]), temas por tokens con overrides ([[0016-temas-tokens]]), assets en S3 por URL prefirmada ([[0017-almacenamiento-s3]]), i18n es/en, Docker + Caddy + guía Cloud Run (`docs/deploy.md`). Cubierta por 225+ tests de integración (Testcontainers Postgres 17 + MinIO). ADR 0013–0017 pasan a *aceptada*. Lecciones: [[aprendizajes]].

- **Revisión final de rama** (2026-10-06): 29 commits en `feature/base-backend`, 241 tests de integración verdes. Un hallazgo abierto y documentado: la IP de cliente para el rate limit no es fiable en Cloud Run con `forward-headers-strategy=framework` (seguro tras Caddy en servidor único) → corregir antes del primer despliegue en Cloud Run (ver [[backlog]]).

## En curso
- Frontend Next.js (consume `GET /api/public/tenant`, `GET /api/public/theme`, `GET /api/public/auth-methods`, `POST /api/auth/*`).
- Siguiente fase de dominio: categorías/cursos/secciones y matrícula ([[moodle-sintesis-nueva-plataforma]] §4 MVP), sobre `scope_node` niveles 40/50.

## Bloqueos
- Ninguno.

Relacionado: [[00-index]] · [[objetivos]] · [[backlog]]
