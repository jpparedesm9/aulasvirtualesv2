---
tipo: backlog
actualizado: 2026-10-07
tags: [tarea, backlog]
---

# Backlog

Cada tarea es una nota `tasks/NNNN-titulo.md` con properties `tipo: tarea`, `estado`, `fecha`, `tags`. Ver la vista en [[dashboard.base|Dashboard]].

## Ejecutar el plan de la base backend
- ✅ Tareas 1–14 de `docs/superpowers/plans/2026-10-06-base-plataforma-multitenant.md` (ejecutadas; ver [[estado-actual]]).

## Ideas iniciales
- Definir alcance del MVP ([[objetivos]]).
- ✅ Crear estructura monorepo (backend Spring Boot, frontend Next.js).

- Revisar y aceptar/rechazar ADR 0001–0005 (ver [[moodle-sintesis-nueva-plataforma]]).
- Definir contrato `ActivityType` y bus de eventos ([[moodle-actividad-como-plugin]]).
- ✅ Diseñar DDL de identity/access/catalog/enrollment (hechos: V9 añade catálogo, matrícula, cohortes y respaldos) a partir de [[moodle-contextos-roles-capabilities]] y [[moodle-matricula-enrol]].
- Convertir las historias de [[moodle-flujos-funcionales-por-rol]] en épicas del MVP.
- Portar los casos dorados verificados a JUnit ([[moodle-validacion-calificaciones-casos-dorados]], [[moodle-validacion-permisos-restricciones-finalizacion]]).
- Montar escenario de carga reproducible (k6/Gatling) con la mezcla de [[moodle-prueba-carga-capacidad]].
- Revisar ADR 0006–0009 y decidir qué trampas de Moodle se copian o se corrigen.
- Integrar `golden/*.json` en la suite JUnit/Vitest ([[moodle-golden-fixtures-guia]]) y decidir el modo por defecto (ADR 0011).
- ✅ Presupuesto de bundle fijado (250 KB gzip real por ruta; gate en `pnpm build`, ADR 0010 enmendado). Pendiente: ejecutar `pnpm build`, tests y E2E con axe en un pipeline de CI.
- Revisión legal de reutilización de ideas/fixtures (ADR 0012).
- Estudios pendientes (ver huecos en [[moodle-requisitos-verificados-y-cobertura]]): carga real de Moodle, plugins de terceros, Moodle 5.1+.

## Antes de desplegar en Cloud Run (hallazgo de la revisión final: resuelto)
- RESUELTO (Task 2 frontend-base): `server.forward-headers-strategy=none` + `TrustedProxyResolver` (token del BFF o `PROXY_TRUSTED_HOPS`) son el único intérprete de `X-Forwarded-*`. Histórico: `ForwardedHeaderFilter` (strategy `framework`) ocultaba `X-Forwarded-For` y exponía en `getRemoteAddr()` un valor controlable por el cliente, anulando el límite de tasa.

## Siguiente fase (tras la base backend)
- ✅ Frontend Next.js base: shell multi-tenant por host, login, editor de tema con tokens v2, i18n con next-intl, CSP ([[0016-temas-tokens]], [[0018-frontend-bff-cloudflare]], [[0019-tokens-tema-v2]]).
- Backend: `PATCH /api/auth/me` para que cada usuario edite su propio perfil (hoy el perfil solo se edita con `users:manage`).
- Cloudflare for SaaS para dominios propios de las instituciones cuando el frontend corra en Workers.
- Caché incremental (R2/KV) para OpenNext: hoy `revalidateTag` es no-op y el tema se revalida por isolate (≤ 60 s).
- Subida de archivos grandes con progreso real (XHR en vez de `fetch`).
- Tema: `colorScheme: auto` (seguir `prefers-color-scheme`) además de `light`/`dark`.
- Búsqueda real en la paleta ⌘K (hoy solo filtra navegación).
- BFF: saltos de confianza configurables para `X-Forwarded-For` (hoy toma la última entrada: correcto tras Caddy o Cloud Run directo, no tras el Load Balancer de Google) — `frontend/src/lib/bff/upstream.ts`.
- Frontend: validar `pnpm cf:preview` con `proxy.ts` (middleware Node «experimental» en OpenNext/Cloudflare) antes del primer despliegue en Workers.
- ✅ Dominio: `catalog` (categorías, cursos) y `enrollment` sobre `scope_node` niveles 40/50 ([[0003-permisos-roles-contextos]], [[0023-matricula-metodos-roles-con-origen]]). Pendiente de `catalog`: secciones del curso.
- Auth: segundo `AuthMethod` (OIDC) y MFA (incluye 2FA TOTP para la plataforma); `tenant_auth_method` queda sin uso hasta el segundo `AuthMethod`.
- Operación: Redis para `RateLimitFilter` y caches cuando haya >5 instancias; adaptador SMTP/API real para `EmailSender` (ya fuera de v1 del portal) y envío de correo asíncrono (`@Async`); pin de imágenes Docker.
- Limpieza programada: barrido de assets `PENDING` (> 24 h) y de `refresh_token` expirados.
- Anti-abuso en registro: expiración de dominios `PENDING` (anti-squatting) y verificación de email del admin.
- Frontend/temas: el editor de temas no valida contraste; `text-status-*-fg` ([[0020-contraste-texto-estado]]) lo mitiga pero no lo garantiza para paletas arbitrarias. Valorar aviso de contraste en `/admin/theme` y revisar `fg.subtle`/`status.*` del catálogo.

- Frontend/sesión: `?r=1`/`?b=1` residuales en la URL tras un refresh iniciado por el servidor: si el access caduca con la pestaña abierta y el usuario recarga, el proxy hace logout en vez de refresh (hallazgo de la re-revisión final, baja frecuencia). Mitigación: limpiar `r`/`b` con `history.replaceState` al montar `TenantShell`/`PlatformShell` ([[0018-frontend-bff-cloudflare]]).
- Frontend/E2E: Playwright arranca `pnpm dev` en frío y Turbopack recompila + recarga la página durante axe («Execution context was destroyed»); mitigar calentando rutas antes de la suite (script `e2e:warm`) o `webServer` con `next build && next start`.

## Portal superadmin: pendientes tras el despliegue (2026-10-07)
Contexto: [[0022-portal-superadmin-separado]], [[infra-produccion]].
- **Usuario:** guardar una copia de `SETTINGS_MASTER_KEY` fuera del servidor (PENDIENTE).
- Infra: ampliar el disco del CT 103 (20 GB; dos JVM + Postgres + imágenes) y añadir el CT 103 a los vzdump.
- Seguridad: V10 (la V9 ya es catálogo/matrícula/respaldos) con REVOKE UPDATE/DELETE sobre `platform_audit` para el rol de runtime (parametrizado por rol); validar el JWT de Access en el origen `admin-api` (hoy solo su presencia); rate limit por usuario en acciones de plataforma.
- Ajustes: UI/comando para rotar `SETTINGS_MASTER_KEY` (re-cifrado); UI/endpoint para quitar un secreto guardado; `SettingsConfig` fail-fast con clave vacía.
- Almacenamiento: `STORAGE_ORIGINS` dinámico en la CSP; reset de `done` en `BucketInitializer` al cambiar de bucket; silenciar su log mientras no haya configuración.
- BFF/frontend: tratar un 302 del upstream como «servicio no disponible» en vez de reenviarlo al navegador; `appMode()` estricto con valores desconocidos; tests de passthrough/CSP del modo admin en `proxy.test.ts`; ofrecer `ADMIN_URL`/enlaces desde el registro público.
- Frontend: acotar la comprobación por prefijo `http://localhost*` de `frontend/src/lib/platform-access.ts` a `http://localhost` exacto o `http://localhost:<puerto>`.
- Backend: deduplicar el flag `@Value("${app.platform.admin-api-enabled:true}")`.

## Catálogo, matrícula y respaldos: pendientes tras la primera entrega (2026-10-07)
**⚠ Fusionado en `main` pendiente de pruebas** (suite con Docker/MinIO, E2E en CI, `V9` sobre copia de producción, respaldo/restauración con S3 real): ver «Estado de verificación» en [[estado-actual]]. No desplegar hasta cerrarlo.
Contexto: [[0023-matricula-metodos-roles-con-origen]], [[0024-respaldo-nativo-institucion]], [[0025-archivos-solo-en-s3-videos-bunny]], [[matricula-moodle-vs-plataforma]].
- ✅ **Frontend** de catálogo, matrícula, cohortes, categorías y respaldos (con detalle del paquete) y E2E de matrícula/cohortes/CSV/autoservicio/móvil (2026-10-07). Pendiente: «Mis cursos» con progreso (cuando haya actividades), selector de usuarios con paginación, E2E del ciclo de respaldos con S3 real, E2E de registro en CI (falla en este sandbox solo por DNS de `*.localhost` en Node).
- **CI:** ejecutar la suite completa con Testcontainers (+ MinIO): en esta sesión no había Docker y solo se corrió contra un Postgres local (los tests que exigen MinIO no se ejecutaron).
- **Matrícula:** grupos/agrupamientos y matrícula a grupo; método `META` (cursos enlazados) y `category`; invitados sin matrícula (rol efímero); varios roles por matrícula; avisos de caducidad por correo (`expirynotify`, requiere envío asíncrono); pagos (`Payable`/`PaymentCompleted`) y entrada LTI; recuperar calificaciones al re-matricular; auditoría de altas/bajas; invalidación selectiva de la caché de permisos (hoy se vacía entera); paginación en BD de participantes (hoy en memoria, válido hasta unos miles); UI de edición de roles/permisos por curso.
- **Catálogo:** secciones/contenido del curso, imagen del curso (asset), clonado/export/import/reset **por curso** ([[0008-export-clonado-curso]]), papelera (soft delete) y búsqueda de texto completo.
- **Respaldos:** restaurar en otra institución de la misma BD (remapear UUID); streaming/multipart a S3 sin fichero temporal para instituciones muy grandes (en Cloud Run el temporal consume memoria); cifrado del paquete con clave del cliente; anonimización; notificación al terminar; limpieza programada de respaldos `PRE_RESTORE` antiguos y de objetos huérfanos en S3; reanudación de restauraciones; respaldo de los vídeos de bunny.net cuando exista el módulo.
- **Vídeo:** módulo `media` con bunny.net (referencia en BD, URL firmada de reproducción) — regla en [[0025-archivos-solo-en-s3-videos-bunny]].

Volver a [[00-index]] · [[estado-actual]]
