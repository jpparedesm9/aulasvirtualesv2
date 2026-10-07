---
tipo: estado
proyecto: "Aulas Virtuales v2"
estado: en-construccion
actualizado: 2026-10-07
tags: [contexto, estado, portal-superadmin]
---

# Estado actual

Proyecto en **construcción**: la base backend multi-tenant está implementada (225+ tests de integración con Testcontainers Postgres 17 + MinIO). Antes, en fase de idea, solo se definió el stack base (Spring Boot, PostgreSQL, Next.js desplegable en Cloudflare Pages) y el propósito: un entorno de educación virtual.

- **Integración en `main` (2026-10-07):** `feature/base-backend` (30 commits, base backend multi-tenant) y `feature/frontend-base` (32 commits, frontend Next.js + BFF + sistema de diseño) se fusionan en `main` por fast-forward y se publican en `origin`. Gates en el árbol final: backend `verify` OK (262 tests), frontend lint/typecheck/402 tests/build (máx 275 KB), E2E 6/6. Trabajo siguiente en ramas nuevas desde `main` (ver [[backlog]]).
- **Cierre de la revisión final de rama (2026-10-07):** (1) backend: ventana de gracia de reutilización del refresh (`app.auth.refresh-reuse-grace`, 30 s): reusar un token recién rotado da 401 sin revocar la familia; fuera de la gracia se revoca como antes (`AuthFlowTest`, `RefreshGraceTest`); (2) BFF/proxy: los prefetch sin sesión reciben 401 sin refrescar, el éxito de `GET /bff/auth/refresh` ya no añade `r=1` (solo lo añade un TOKEN_INVALID, sin limpiar cookies) y, sin `av_rt` (enlace externo, cookie Strict), se rebota same-site a `?b=1` antes de ir a `/login`; el lock del refresh en cliente aborta a los 10 s; (3) fuentes: solo Geist, Geist Mono y Fraunces se precargan (3 archivos, 120 KB por ruta; antes 8 y 374 KB); (4) el gate de bundle cuenta los chunks lazy: máximo **275 KB** (`/design`: 209 + 66), límite 300 KB ([[0010-frontend-accesibilidad-presupuesto]]); (5) `/design` exige `tenant:theme:manage`, catálogo V7 validado con zod en test, `getTheme` cae a los tokens `aulas` si los del backend no pasan el esquema (tenants previos a V7), páginas de error con i18n, `STORAGE_ORIGINS` en `wrangler.jsonc`. E2E re-ejecutado tras estos cambios: 6/6 verde (×2) con el dev server calentado; en frío Turbopack recompila y recarga durante axe (ver aprendizajes).
- **E2E (Task 15, 2026-10-07):** Playwright + axe (`wcag2a/aa/22aa`) contra el backend real: registro por el asistente, login, tema (`/theme.css` gana sobre el valor por defecto), dominios, usuarios, logout y consola de plataforma (cancelar el AlertDialog no deja `pointer-events: none`). Las violaciones de contraste halladas se corrigieron en los componentes: [[0020-contraste-texto-estado]]. Perfil `dev` del backend: `app.proxy.token` y límites de login/registro holgados. Guía en `frontend/README.md` (E2E).

- **Frontend desplegado en Cloudflare Workers (2026-10-07):** Worker `aulasvirtuales-frontend` (cuenta Jpparedesm@gmail.com, zona `aulasvirtuales.cloud`), secretos `API_BASE_URL=https://api.aulasvirtuales.cloud` y `BFF_PROXY_TOKEN` (= `PROXY_TOKEN` del backend). Rutas sin Worker: lista completa en [[infra-produccion]]. **Producción del backend en CT dedicado 103 `AulasVirtualesCloud` (188.40.169.110)**, sustituye al plan del CT 110: [[0021-produccion-ct103-aulasvirtualescloud]], [[infra-produccion]]. **Backend desplegado en el CT 103** (Caddy + 2×app + Postgres 17, `https://api.aulasvirtuales.cloud` sano; el almacenamiento es Cloudflare R2, no MinIO). Frontend operativo con el parche de OpenNext (ver [[aprendizajes]]); DNS apex `@` y `*` creados y funcionando. R2 (bucket `aulasvirtualescloud`, configurado desde el portal) y el portal superadmin quedaron operativos el mismo día (ver bloque «Portal superadmin»); lo pendiente está en su lista «Pendiente».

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

## Hecho (2026-10-07)
- **Frontend base implementado** (plan `docs/superpowers/plans/2026-10-06-frontend-base.md`): Next.js 16 con BFF y cookies httpOnly ([[0018-frontend-bff-cloudflare]]), tokens v2 y tema `aulas` ([[0019-tokens-tema-v2]]), librería de componentes del design system con galería `/design`, registro/login/consola/administración/editor de tema, i18n es/en, CSP con nonce, Docker + Caddy + OpenNext. Pruebas: Vitest + axe (371 tests); el E2E Playwright con axe (Task 15) está hecho, ver arriba.
- Backend: `server.forward-headers-strategy=none` y `TrustedProxyResolver` como único intérprete de `X-Forwarded-*` (token del BFF o `PROXY_TRUSTED_HOPS`); el hallazgo de la IP de cliente en Cloud Run queda RESUELTO ([[backlog]]).
- Presupuesto de bundle medido en gzip real, ahora sobre inicial + chunks lazy: límite 300 KB por ruta (máximo actual 275 KB en `/design`); ADR-0010 enmendado dos veces.
- Operación: `frontend/Dockerfile`, servicio `frontend` en `infra/docker-compose.prod.yml` tras Caddy, `wrangler.jsonc` + `open-next.config.ts` (`pnpm cf:build` genera `.open-next/worker.js`), sección «Frontend» en `docs/deploy.md`. (Desplegado después: ver «Frontend desplegado en Cloudflare Workers» y «Portal superadmin».)

- **Portal superadmin (2026-10-07):** consola de plataforma separada de la app pública ([[0022-portal-superadmin-separado]], aceptada; plan `docs/superpowers/plans/2026-10-07-portal-superadmin.md`, spec `docs/superpowers/specs/2026-10-07-portal-superadmin-diseno.md`). Segundo proceso `platform-app` (`admin-api.`) y Worker `aulasvirtuales-admin` (`admin.`, `APP_MODE=admin`) detrás de Cloudflare Access (3 apps); ajustes cifrados en `platform_setting` (V8) con auditoría y recarga en caliente; R2 configurado desde el portal (bucket `aulasvirtualescloud`, `s3.aulasvirtuales.cloud`). Corte hecho: `/api/platform/**` cerrado en la app pública (`PLATFORM_ADMIN_API_ENABLED_APP=false`), smoke OK. Corregidos de paso: ruta específica `admin.*` para ganar al comodín y `trusted_proxies` en Caddy (el backend ya recibe el host real del tenant). Detalle en [[infra-produccion]] y `docs/deploy.md` §6; lecciones en [[aprendizajes]].
  - **Pendiente:** guardar una copia de `SETTINGS_MASTER_KEY` fuera del servidor (acción del usuario); ampliar el disco del CT 103 (20 GB) y añadirlo a los vzdump; el resto de brechas y mejoras está en [[backlog]] (V9 REVOKE sobre `platform_audit`, reset de `BucketInitializer`, rotación de clave con UI, `STORAGE_ORIGINS` dinámico, SMTP real, 2FA TOTP).

## En curso
- Siguiente fase de dominio: categorías/cursos/secciones y matrícula ([[moodle-sintesis-nueva-plataforma]] §4 MVP), sobre `scope_node` niveles 40/50.

## Bloqueos
- Ninguno.

Relacionado: [[00-index]] · [[objetivos]] · [[backlog]]
