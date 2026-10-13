---
tipo: conocimiento
actualizado: 2026-10-13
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

- **Capacidad medida (4 vCPU):** ~93 ms de CPU por petición (58 PHP + 33 PostgreSQL), ~41 req/s, ≈10 usuarios activos por vCPU a ritmo de 15 s; los workers de PHP no ayudan (CPU-bound); login ~25/s como máximo. ([[moodle-prueba-carga-capacidad]])
- El cron de Moodle se queda vivo `cron_keepalive`=180 s; en un sitio vacío el trabajo real fueron 17 s, casi todo compilar SCSS. ([[moodle-cron-colas-observado]])
- Casos dorados verificados: gradebook 96/102, permisos+restricciones 119/120; la lógica numérica de Moodle es fiable y reutilizable como oráculo. ([[moodle-requisitos-verificados-y-cobertura]])
- Moodle restore/copia con usuarios no escala (455–515 s para 1 506 usuarios y 2 301 intentos), sin rollback ni reanudación. ([[moodle-ejecucion-backup-restore]])
- Higiene: los agentes pueden dejar credenciales de laboratorio en el repo (tokens); revisar `git ls-files` antes de cada push.

- **Ablación (4 vCPU):** conexiones PG persistentes +46 %/+90 %, `debug=0` +11 %, log apagado +4 %; Redis local no acelera (sesiones −6 %, MUC −13 %): sirve para compartir estado entre nodos. ([[moodle-prueba-carga-ablacion-optimizaciones]])
- Las cachés de Moodle enmascaran datos dañados (categoría de preguntas inexistente) hasta el primer arranque en frío; no hay FKs que lo impidan.
- App móvil oficial: contrato duro por lista de funciones de `get_site_info`; Moodle devuelve errores con HTTP 200 y la app los detecta por `exception`. ([[moodle-profundo-app-movil-arquitectura-login]])
- Estado oficial a 2026-10-06: 5.0 sin soporte de seguridad desde 2026-10-05; 5.3 LTS vigente; ciclo semestral. Router es de 4.5, `public/` de 5.1. ([[moodle-profundo-notas-version-5x-roadmap]])
- Frontend de Moodle: ~1,3 MB por página y bundle AMD de 3,67 MB descargado varias veces; accesibilidad sólida pero con fallos 2.5.3/2.5.8/1.4.10/2.4.3. ([[moodle-ejecucion-frontend-rendimiento-navegador]], [[moodle-ejecucion-accesibilidad-wcag]])
- Motor de preguntas: estado ≠ nota (adaptive, interactive, CBM), la unidad equivocada solo penaliza, el intento conserva su versión. ([[moodle-validacion-motor-preguntas]])

- axe (WCAG AA) sobre los tokens por defecto: `fg-subtle` y todos los `status-*` fallan como texto; hay que derivar el color de texto (`color-mix` con `fg-primary`) en lugar de usar el token de relleno ([[0020-contraste-texto-estado]]) (T15).
- Playwright: el nombre accesible de los campos obligatorios acaba en «(obligatorio)» (sr-only), así que `getByLabel('Usuario')` colisiona con otros controles y `exact` no vale; usar `getByRole('textbox', { name: /^Usuario/ })`. `getByRole('alert')` también casa con el `__next-route-announcer__` de Next: filtrar por texto (T15).
- Los límites de rate limit del backend (login 20/min, registros 5/min por IP) rompen la repetición de la suite E2E: el perfil `dev` los sube; el tenant de prueba es un fixture por worker (T15).

- E2E con `pnpm dev` en frío: Turbopack compila cada ruta en la primera visita y puede recargar la página entera mientras axe analiza («Execution context was destroyed») y colgar logins hasta el timeout; la misma suite pasa 6/6 con el dev server ya caliente (`reuseExistingServer`). Calentar rutas antes de la suite o usar `next build && next start` como `webServer` (T15, cierre).

### Operación
- Los IDs de CT de la skill `proxmox-aulasvirtuales` pueden estar desfasados (103 pasó de `Conduccion` a `AulasVirtualesCloud`): confirmar con `pct list`/`pct config` antes de actuar. El wildcard `*.aulasvirtuales.cloud/*` del Worker captura `proxmox.`, `api.` y `s3.`: crear antes rutas sin script para ellos. El token OAuth de wrangler no gestiona DNS (2026-10-07).
- **Incidente 2026-10-07:** el wildcard `*.aulasvirtuales.cloud/*` del Worker capturó `gesadei.`, `adminriobamba.`, `istriobamba.` y `assets.` (todos proxied) y dejaron de servir su sitio hasta crear rutas sin Worker para cada uno. Regla: **antes de desplegar un Worker con ruta wildcard, listar todo subdominio proxied de la zona (DNS + `crt.sh`) y excluirlo**; el wildcard solo es seguro con una lista de exclusiones. Además, cada subdominio nuevo proxied que se cree después necesita su exclusión (o se rompe).

- **OpenNext + Next 16.4 (2026-10-07):** `@opennextjs/cloudflare@1.20.9` solo incrusta manifests `*-manifest.json`; Next 16.4 pide `preview-props.json` y el Worker lanza `Unexpected loadManifest(/.next/server/preview-props.json)` (error 1101 en Cloudflare). Parche de pnpm en `frontend/patches/` (añade `preview-props` al glob de `load-manifest.js`). Al actualizar OpenNext, comprobar si ya lo incluye y retirar el parche. Tras `pnpm cf:build`, verificar `grep -o 'endsWith("/server/preview-props.json")' .open-next/server-functions/default/handler.mjs`. Diagnóstico: `wrangler tail aulasvirtuales-frontend --format json`; probar sin DNS con `curl --resolve host:443:104.21.73.248`.

### Portal superadmin y despliegue (2026-10-07)
- `JdbcClient` sobre el `DataSource` evita el contexto multi-tenant de Hibernate al leer/escribir tablas globales (`platform_setting`, `platform_audit`), que no llevan `tenant_id` ni RLS ([[0022-portal-superadmin-separado]]).
- `APP_MODE` como variable de **runtime** permite un solo build OpenNext para dos Workers (público y admin) con configuración distinta (`wrangler.jsonc` / `wrangler.admin.jsonc`).
- Una ruta comodín (`*.dominio/*`) de un Worker GANA al dominio personalizado de otro Worker (`admin.` se servía por el Worker público: «institución no encontrada»). Regla: todo Worker con dominio dentro de una zona con ruta comodín necesita su ruta específica (`admin.dominio/*`).
- Caddy sobrescribe `X-Forwarded-Host/For/Proto` de clientes no confiables con los de la petición: el backend nunca veía el host real del tenant (síntoma: `There is no institution for host <host-de-la-api>`). Solución: `servers { trusted_proxies static 0.0.0.0/0 ::/0 }`; es seguro porque el backend solo acepta esas cabeceras con el `X-Proxy-Token` correcto (`TrustedProxyResolver`). Probar siempre con `curl --resolve` al origen con el token.
- Access con tokens de servicio: la política debe tener acción **Service Auth**, no Allow; con Allow el Worker recibe un 302 al login y el BFF lo reenvía al navegador («No hay conexión con el servidor»). Diagnóstico: `wrangler tail <worker> --format json` (302 en `/bff/auth/login`).
- Access delante de un origen con ACME HTTP-01 exige una app *Bypass* para `/.well-known/acme-challenge/*`. Emitir el certificado con nube GRIS primero, luego naranja; Caddy reintenta con backoff creciente (minutos) si el DNS aún no existía. El origen puede exigir `Cf-Access-Jwt-Assertion` (solo presencia: defensa en profundidad, no autenticación).
- R2 no implementa `GetBucketPolicy`/`PutBucketPolicy` (501): `BucketInitializer` lo trata como «sin políticas»; las lecturas públicas van por el dominio personalizado del bucket. Los tokens S3 de R2 se crean en R2 → «Manage API tokens» (Access Key ID + Secret); un token genérico de «Mi perfil → API Tokens» (prefijo `cfut_`) NO sirve como credencial S3. Nunca pegar tokens en chats; si ocurre, revocar.
- Bind mount de un archivo + `tar`: reemplazar el archivo cambia el inodo y el contenedor sigue viendo el viejo; usar `docker compose up -d --force-recreate <servicio>`.
- El token OAuth de wrangler caduca (`npx wrangler whoami` lo refresca) y no tiene alcance de DNS: los registros DNS se crean en el panel.
- Rotación de `SETTINGS_MASTER_KEY`: cambiar la clave en el `.env`, recrear `app` y `platform-app` y re-introducir `access_key` y `secret_key` en el portal. Los secretos indescifrables se omiten (se usa el entorno) y las páginas de los tenants no se caen. Guardar siempre una copia de la clave maestra FUERA del servidor.

## 2026-10-08 (material de curso, fase 2: Bunny)
- `SECURITY DEFINER` no salta `FORCE ROW LEVEL SECURITY` si el dueño no es superusuario: hace falta una política que solo cumpla el dueño (`definer_lookup`: `current_user = pg_get_userbyid(relowner)`). Los tests migran como superusuario y no lo detectan: el test crea una base con un dueño `NOSUPERUSER NOBYPASSRLS` y migra con Flyway programático. Efectos laterales: el predicado OR impide el índice por tenant (las consultas del sondeo llevan `tenant_id` explícito) y un backfill futuro del dueño ve filas que no puede actualizar. En el despliegue, verificar que el dueño de `media_video` es el rol que migra.
- `max_connections` de Testcontainers a 300: los contextos de Spring en caché agotaban las 100 conexiones con un dueño no superusuario.
- `TestFixtures.provision` con slug `prefijo + nanoTime % 1_000_000` colisionaba entre clases (`SLUG_TAKEN` intermitente): sufijo aleatorio.
- Spring Modulith (`spring-modulith-starter-jpa`) intercepta los `@TransactionalEventListener` y persiste el evento en `event_publication`, tabla que este proyecto no tiene: se usa `@EventListener` + `TransactionSynchronization.afterCommit` + `TransactionTemplate` `REQUIRES_NEW` (con el bloqueo del curso primero). Sin reintento si falla: el docente publica a mano.
- `interval * power(2, attempts)` sin acotar desborda `interval` tras ~37 intentos y envenena la cola global: `power(2, least(attempts, 10))`. Los borrados de otra biblioteca se reintentan sin descartar, para no huérfanar vídeos en silencio.
- `HttpRequest.timeout` no cubre la lectura del cuerpo: el cliente de Bunny impone un plazo total (hilo lector con `get(timeout)`), y los errores solo exponen el código HTTP, nunca cuerpo ni cabeceras.
- Un webhook firmado se valida sobre el `byte[]` exacto y con lectura acotada (16 KB) sin cargar el cuerpo entero; el GUID se pasa a minúsculas antes de resolver y se trunca en el log. El aviso solo despierta una relectura por API: su `Status` no se usa (los códigos no coinciden con los de la API). READY es terminal.
- Un webhook en `api.<dominio>` no pasa el filtro de institución por host: `TenantContextFilter` excluye `/api/webhooks/` y el servicio resuelve la institución con `media_video_tenant`.
- Reservar cuota contra un proveedor externo: comprobar antes de llamar (barato), crear en el proveedor fuera de transacción y comprobar otra vez bajo bloqueo antes de registrar; si el registro falla, compensar encolando el borrado remoto. Orden de bloqueos: curso primero, institución después.
- El token de reproducción de Bunny solo se valida al CARGAR el iframe: `usePlayback` devuelve la URL fijada al montar y no desmonta un reproductor en marcha por caducidad; se pide otra solo en un montaje nuevo. Con «Embed View Token Authentication» apagado o sin guardar, token válido, falso y ausente dan 200 (spike).
- YouTube rechaza embeds sin `Referer` (error 153): el iframe usa `referrerPolicy="strict-origin-when-cross-origin"`, no `no-referrer` (hotfix `1c93534`, verificado con Chromium real).
- Tiempos de Bunny: una biblioteca nueva tardó ~20 min en procesar el primer vídeo (estados 2 → 4; el panel mostraba 0 bytes mientras tanto); el título de los metadatos TUS sustituye al de la creación; la API no distingue «creado» de «subiéndose», así que el progreso vive en el cliente.
- `tus-js-client` cargado con `import()` en la acción de subir no cuenta en el bundle inicial ni en los chunks de la ruta (`/courses/[id]` 272 KB de 300).
- TanStack Query y URLs firmadas: no montar el reproductor con una URL a punto de caducar; tareas de subida en un almacén externo (`useSyncExternalStore`, `subscribe` memoizado) y `clearUploads()` al cerrar sesión.
- Tailwind 4 / movimiento: las barras de progreso animan `width` (no `transform`); la skill de diseño sugiere `linear` para progreso constante y una curva más fuerte que el token `--ease-out` (no aplicado, en el backlog).
- **Regla para futuros planes:** cuando un plan da el «archivo completo» de un fichero que ya existe, copiarlo rompe los arreglos del plan anterior (pasó con `QuotaService`, `MaterialService`, `errors.ts`, `item-row` y otros del Plan 1: `lockInstitution`, `checkAfterUpload`, `readOnly`, gestión de foco). Los planes deben dar solo el cambio sobre el código real, o el implementador aplicar el diff y no reescribir (regla R-A).
- Despliegue: un sistema externo con pasos que no tienen API (webhook, autenticación por token) necesita una comprobación negativa explícita (sin token / token falso → 403), no solo la feliz.

Volver a [[00-index]] · [[estado-actual]]

## 2026-10-06 — Diseño de la base backend
- La trampa de Moodle a evitar primero no es funcional sino operativa: sesión en servidor + archivos en disco impiden escalar horizontalmente. La base se diseñó stateless desde el día 1 (JWT, S3, caches con TTL) antes de pensar en cursos.
- Multi-tenancy: `tenant_id` + RLS **forzada** cuesta poco y convierte un bug de consulta en "cero filas" en vez de fuga de datos; la condición es que todo acceso a tablas de tenant pase por la conexión que fija `app.tenant_id` (JPA), nunca por `JdbcClient`.
- Registro de instituciones: exigir siempre el slug y tratar el dominio propio como añadido verificable evita que una institución quede sin acceso si su DNS falla, y permite verificar TXT sin bloquear el alta.
- Spring Boot 4 cambia nombres de starters y paquetes de test: el plan genera el proyecto con Initializr en lugar de fijar coordenadas a mano.

## 2026-10 — Base backend multi-tenant
- **RLS + Hibernate**: `MultiTenantConnectionProvider` fija `app.tenant_id` con `set_config(..., false)` y lo limpia al devolver la conexión; `FORCE ROW LEVEL SECURITY` filtra incluso al dueño de la tabla. `JdbcClient` no pasa por ahí → ve cero filas: regla "tablas con `tenant_id` solo vía JPA".
- Spring Boot 4.1.1 **no** auto-cablea `CurrentTenantIdentifierResolver`/`MultiTenantConnectionProvider`: hizo falta un `HibernatePropertiesCustomizer` (`HibernateMultiTenancyConfig`).
- Los superusuarios de Postgres ignoran RLS incluso con `FORCE`: el runtime usa el rol `aulas_app` (NOSUPERUSER NOBYPASSRLS), Flyway el rol dueño, y `RlsRoleGuard` aborta el arranque si el rol es superuser/bypassrls.
- **`runAs` y transacciones**: `TenantContext.runAs` debe ENVOLVER la transacción (`runAs(t, () -> txTemplate.execute(...))`); dentro de un método ya `@Transactional` no cambia el tenant de la sesión Hibernate (aplica a inicializadores de aprovisionamiento, `PermissionService.initializeTenant`, `ThemeService.initializeTenant`).
- **Lanzar + persistir no conviven**: marcar un estado y lanzar una excepción en la misma tx se revierte. Contadores de login con `REQUIRES_NEW` en un bean aparte; revocación de familia de refresh con `noRollbackFor = DomainException`; en otros casos (verificación de dominio, assets rechazados) se acepta no persistir.
- Los caches locales (host→tenant, permisos, `TenantInfo`) se invalidan `afterCommit`, nunca dentro de la tx.
- Las carreras check-then-insert (slug, dominio, usuario, `tenant_theme`) se cierran con `saveAndFlush` + captura de `DataIntegrityViolationException` → 409; las rotaciones (refresh, reset token) con UPDATE condicional atómico (`where revoked_at is null`).
- **Spring Boot 4**: generar con Initializr para obtener los starters correctos (`-webmvc`, `-test` separados); Initializr devolvió `4.1.1.RELEASE` (inexistente en Maven Central) → usar `4.1.1`; `search.maven.org` está desactualizado, consultar `maven-metadata.xml` en repo1. `@AutoConfigureMockMvc` vive ahora en `org.springframework.boot.webmvc.test.autoconfigure`; `MockMvcTester` + AssertJ es la forma cómoda de probar.
- **Testcontainers 2**: artefacto `testcontainers-minio`, clase `org.testcontainers.postgresql.PostgreSQLContainer`; la imagen `minio/minio` ya no existe en Docker Hub → `chainguard/minio`.
- **Modulith**: las interfaces de extensión (`TenantInitializer`, `AuthMethod`, `DnsVerifier`, `EmailSender`) viven en el paquete raíz del módulo dueño o en `shared`; `ApplicationModules.verify()` atrapa ciclos pronto. Su observability (añadida por Initializr) proxyaba `ProblemAdvice` con CGLIB y rompía `ResponseEntityExceptionHandler` (método final) → se eliminó.
- **Rate limit** sobre `getRequestURI()` se evade con percent-encoding → usar `UrlPathHelper.getPathWithinApplication`.
- Un `Bearer` obsoleto rompe endpoints `permitAll` (incl. `/refresh`) → `BearerTokenResolver` que ignora la cabecera en login/refresh/reset/public.
- **Objetos S3**: prefijos `pub/`/`prv/` con política anónima solo en `t/*/pub/*`; `contentLength` firmado en el PUT y `If-None-Match: *` contra sobrescritura ([[0017-almacenamiento-s3]]).
- **Theming**: `fontFamily` por allowlist y `CustomCssPolicy` (rechaza `<`, `@import`, `\`, etc.); el frontend debe aplicar CSP ([[0016-temas-tokens]]).
- **Operación**: prod arranca con el proveedor `log` del módulo `mail` (solo destinatario/asunto; antes `LoggingEmailSender`, retirado el 2026-10-11, ver [[0035-correo-proveedor-intercambiable]]) hasta que se configure un proveedor real en el portal; `/internal/*` solo accesible por Caddy vía listener interno con `X-Internal-Token`.
- **Lecciones Moodle aplicadas**: orden de `authenticate_user_login` (usuario → suspendido → bloqueado → contraseña), ventana deslizante de bloqueo, re-hash transparente, `PROHIBIT` absoluto en la cadena de nodos, rol implícito AUTHENTICATED ([[moodle-autenticacion-sesiones]], [[moodle-profundo-diseno-equivalente-spring-postgresql]]).

## 2026-10 — Frontend base
Lecciones observadas durante la implementación (entre paréntesis, la tarea del plan `docs/superpowers/plans/2026-10-06-frontend-base.md`). Decisiones: [[0018-frontend-bff-cloudflare]], [[0019-tokens-tema-v2]].

### Backend y operación
- `DomainException.getMessage()` devuelve solo el código de error; el detalle («color.bg.app: …») va en `args()[0]`: los tests del validador de temas comprueban `code()` y `args()`, no el mensaje (T1).
- La sentencia `UPDATE tenant_theme SET overrides='{}'` de V7 no afecta a ninguna fila bajo `FORCE ROW LEVEL SECURITY` cuando la ejecuta el rol dueño `aulas` (no BYPASSRLS): sin error y sin efecto. Aceptado porque no hay tenants en producción (T1, [[0019-tokens-tema-v2]]).
- Con `server.forward-headers-strategy=framework`, `ForwardedHeaderFilter` reescribe `getServerName()` con `X-Forwarded-Host` y oculta `X-Forwarded-For` antes de que actúe `TrustedProxyResolver`: el token del BFF no protegía el host y el límite de tasa se podía falsear. Con `none` la resolución queda en un único sitio y se verifica con tests (`ProxyTokenFlowTest`) (T2).
- El backend en desarrollo necesita `PROXY_TOKEN=dev-proxy-token` (igual a `BFF_PROXY_TOKEN`): sin él ignora `X-Forwarded-Host`, no resuelve el tenant y el frontend responde 500 (T5).
- En esta máquina 8080/8081/5432 estaban ocupados por servicios ajenos; se trabajó con un proyecto compose aislado (`-p`), Postgres en otro puerto, backend con `PORT` y `DB_URL`, y `APP_STORAGE_ENDPOINT`/`APP_STORAGE_PUBLIC_BASE_URL` cuando MinIO no está en :9000 (T5, T13).
- `initOpenNextCloudflareForDev()` en `next.config.ts` arranca `workerd` también en `next build`; el binario es glibc y no existe en `node:alpine`, así que el build de la imagen Docker fallaba con `spawn …/workerd ENOENT`. Se llama solo con `NODE_ENV=development` (T14).
- Caddy valida el token de Cloudflare al cargar el plugin: `caddy validate` con un token de 1 carácter falla («API token appears invalid»); la imagen oficial `caddy:2` no trae el plugin `dns.providers.cloudflare` y hay que validar con la imagen construida de `infra/caddy` (T14).
- `/api/*` del dominio público lo enruta Caddy al backend, de modo que el `GET /api/health` del frontend solo es alcanzable dentro de la red compose (healthchecks), no desde Internet (T14).
- `pnpm cf:build` genera `.open-next/worker.js`, pero avisa de que el middleware Node de Next 16 (`proxy.ts`) es «experimental» en OpenNext/Cloudflare (T14).

### Next.js 16 y CSP
- Node 24 es obligatorio (`.nvmrc`, `engine-strict`; el Node por defecto de la máquina era 18). `jsdom` 30 exige Node ≥ 24.15, así que se fijó jsdom 29.1.1 con Node 24.14 (T3).
- Next 16 con Turbopack ya no emite `app-build-manifest.json`: el script de presupuesto reconstruye el JS inicial de cada ruta con `build-manifest.json` + `otherChunks` + `entryJSFiles` y mide gzip real (T3).
- `middleware.ts` pasa a `src/proxy.ts`; los route groups `(platform)`/`(tenant)` no sirven (dos `page.tsx` resuelven a `/` → 500; reescribir a `/(x)/` → 404): se usan segmentos reales `platform/` y `tenant/` y el proxy reescribe (T5).
- `cookies().set` lanza en layouts («solo en Server Action o Route Handler»): los orígenes S3 (configuración de plataforma) pasan por la env `STORAGE_ORIGINS`, no por una cookie (T5).
- La CSP debe ponerse también como cabecera de la PETICIÓN en el proxy: Next saca el nonce de ahí para sellar sus propios scripts; sin ello `strict-dynamic` los bloquea (T5).
- El proxy no ve `av_rt` (`Path=/bff/auth`): la señal para decidir refresh vs login es `av_kind` (`Path=/`) (T5).
- `next dev` escribe `frontend/AGENTS.md` (función de Next 16.4): se ignora en `frontend/.gitignore` (T5).
- `revalidateTag` en Next 16 exige un segundo argumento: `revalidateTag(tag, { expire: 0 })` para que el siguiente render vea el dato nuevo (T13).
- `router.refresh()` vuelve a renderizar el layout con un nonce nuevo, distinto del de la CSP del documento ya cargado: un `<style nonce>` con el tema se bloqueaba y todas las variables volvían a los valores por defecto. Solución: hoja externa del mismo origen `/theme.css?v=<versión>`, permitida por `style-src 'self'` ([[0019-tokens-tema-v2]]) (T13).
- Los atributos `style="…"` que llegan en el HTML del servidor (ProgressBar, muestras de color, inputs ocultos de Radix) los bloquea `style-src` sin `'unsafe-inline'`, y React no los reaplica tras hidratar; se añadió `style-src-attr 'unsafe-inline'` y una regla CSS para ocultar los `<input>`/`<select>` nativos de Radix, que aparecían duplicados (T12, T13).
- `frame-ancestors 'none'` bloquea incluso un iframe del mismo origen: la vista previa del editor necesita `'self'` solo en `/design?preview=1` (T13).
- El origen S3 que emite el backend debe estar en `STORAGE_ORIGINS` (`img-src` y `connect-src`); si no, la CSP bloquea la subida de logo/favicon y las imágenes (T13).

### BFF, sesión y red
- undici: un 401 con cuerpo en streaming lanza «expected non-null body source» (intenta reenviar el stream como desafío de autenticación); `credentials: 'omit'` en la petición al upstream lo evita (T6).
- msw 3: la opción es `onUnhandledFrame`, no `onUnhandledRequest` (se ignora en silencio) (T6).
- El origen de `req.url` dentro de Next es el interno (`http://localhost:3000`), no el host del tenant: las redirecciones del BFF usan `Location` relativo (T6).
- `safeNext` debe re-parsear: el parser WHATWG conserva segmentos vacíos y `/.//evil.com` produce `pathname` `//evil.com`; se rechaza tras el parseo cualquier resultado que empiece por `//` o `/\`, además de TAB/LF/CR/espacios y backslash (T6).
- `GET /bff/auth/refresh` con el backend caído responde 503 en vez de redirigir a `next`: el proxy volvería a mandar a refresh y formaría un bucle (T6).
- El backend revoca la familia de refresh sin período de gracia: dos pestañas refrescando a la vez cerraban la sesión. Se serializa con `navigator.locks` y relectura de `/bff/auth/session` (si `exp` ya es fresco se omite el POST), y el retorno de refresh lleva `r=1` para cortar bucles si `/me` sigue dando 401 (T10).
- `apiFetch` debe leer `text()` antes de `json()`: `password-reset/request` responde 202 sin cuerpo (T10).
- Revisión final: el refresh del servidor (redirecciones del proxy, prefetch de `NextLink`) no pasa por el lock del cliente y rotaba en paralelo con el POST de otra pestaña, lo que revocaba la familia: se añadió una gracia de reutilización en el backend (`app.auth.refresh-reuse-grace`, 30 s; el instante de rotación es `revoked_at` con `replaced_by` informado) y los prefetch sin sesión no redirigen a refresh.
- Una cookie `SameSite=Strict` no viaja en una cadena de redirecciones iniciada desde otro sitio, aunque cada salto sea same-site: un 302 a `?b=1` no basta; hace falta una página (`meta refresh`) que lance una navegación nueva. Y no se debe limpiar `av_rt` cuando simplemente no llegó.
- `next/font` precarga por defecto todas las familias declaradas (8 archivos, 374 KB en cada ruta); con `preload: false` el navegador solo baja las que el tema calcula (medir en `.next/server/next-font-manifest.json`).
- `scripts/check-bundle.mjs` debe sumar los chunks `next/dynamic` de `server/app/<ruta>/page/react-loadable-manifest.json`: se renderizan en SSR pero hay que descargarlos para hidratar.
- `GET /bff/auth/logout` limpia cookies por navegación; no se protege con `Sec-Fetch-Site` porque la cadena 302 desde Server Components lo rompería (riesgo aceptado) (T10).

### Design system y bundle
- La escala de espaciado propia (claves enteras 0–13 en px) invalida las clases «por defecto» de Tailwind (`size-4` = 8 px): se añadieron tokens `size-icon*`, `h-control*`, `size-avatar-*`, `text-2xs`, `text-stat`, `text-display` documentados al inicio de `tailwind.css` (T7, T11).
- `tailwind-merge` trata `text-stat` como un color y lo descarta frente a `text-fg-primary`: `cn()` usa `extendTailwindMerge` con los tokens propios (T7).
- Radix en jsdom: `{ArrowDown}` no mueve el foco (el listener de `document` y el `setTimeout` de Radix); se usa `{ArrowDown>}` + `waitFor` + `{/ArrowDown}`. `ColorField` con `value` fijo no puede escribirse (`maxLength=7`): lleva un borrador interno (T7).
- La regla `react-hooks/set-state-in-effect` obliga a patrones sin `useEffect(setState)`: subcomponente que se desmonta al cerrar (`PaletteBody`) o ajustar estado durante el render (`seenPath`) (T8, T9).
- Medido en gzip real, Next 16 + React 19 pesan ≈ 132 KB y con next-intl + react-query ≈ 153 KB: el límite original de 170 KB no era viable y pasó a 250 KB ([[0010-frontend-accesibilidad-presupuesto]]) (T3, T9).
- Importar del barrel `@/components/ui` en un módulo que viaja en rutas ligeras arrastraba todos los componentes (~58 KB de Radix en una Server Component); `"sideEffects": ["*.css"]` permite tree-shaking y las páginas del servidor importan módulos concretos. `zod/mini` ahorra ≈ 7 KB frente a zod clásico y los formularios pesados van con `next/dynamic` (T9, T10).
- Dos botones condicionales en la misma posición del árbol (Continuar/Crear) comparten nodo DOM: React cambia `type` a `submit` mientras el clic aún se despacha y el navegador envía el formulario antes de tiempo. Solo ocurría en un navegador real, no en jsdom; `key` distintas lo evitan (T11).
- `Button asChild` no sirve con varios hijos (Slot lanza): el botón de subida es un `<label>` con `buttonVariants` envolviendo el `<input type=file>` (T13).
- Los paneles del navegador en segundo plano retrasan la hidratación selectiva de componentes lazy hasta la primera interacción: puede parecer que falta un toast tras recargar (T13).

Volver a [[00-index]] · [[estado-actual]]

## 2026-10-07 — catálogo, matrícula y respaldos
- **`JdbcTemplate.query(psc, RowCallbackHandler)` posiciona cada fila** antes de llamar a `processRow`: hacer `while (rs.next())` dentro del handler se salta la primera fila (una tabla de 1 fila volcaba 0). Lo cazó el test de ida y vuelta del respaldo; usar `processRow` solo con la fila actual o un `ResultSetExtractor`.
- **`ltree`:** `subpath(path, nlevel(viejo))` en el propio nodo da `invalid positions`; al reubicar un subárbol hay que tratar aparte el nodo raíz (`CASE WHEN nlevel(path) = nlevel(viejo) …`). Mover cualquier nodo exige rechazar ciclos (`new.path <@ old.path`).
- **Migraciones con datos bajo RLS forzada:** el dueño no superusuario también está sujeto a la política; para el *backfill* de V9 se recorre `tenant` y se hace `set_config('app.tenant_id', id, true)` en cada vuelta (probado con un dueño `NOSUPERUSER`). `DefaultRoles` (Java) y el backfill (SQL) deben cambiar juntos.
- **Restauración genérica:** `jsonb_populate_record` deja `NULL` en las columnas ausentes del JSON (no el `DEFAULT`) → insertar solo la intersección de columnas del paquete con las de la tabla (así un paquete de esquema anterior se restaura). Las FK autorreferenciadas (`course_category.parent_id`, `course.category_id`) son `DEFERRABLE` para insertar en cualquier orden con `SET CONSTRAINTS ALL DEFERRED`. Ids de `scope_node` (identidad global): reinsertar y recalcular el `ltree`.
- **Un paquete de respaldo es entrada no confiable:** se fuerza `tenant_id`, las claves S3 deben empezar por `t/<tenant del paquete>/` (se reescriben al destino; `..` prohibido), se verifican filas + SHA-256 por tabla y hay tope de bytes descomprimidos.
- **Jackson 3 (`tools.jackson`)**: `JsonNode.asString()`, `propertyNames()`; `ObjectMapper.writeValue(OutputStream…)` cierra el flujo → para entradas de un ZIP usar `writeValueAsBytes`.
- **Probar sin Docker:** `AbstractIntegrationTest` acepta `-Dtest.external-db=jdbc:postgresql://localhost:5433/aulas` (Postgres con `contrib` y el rol `aulas_app` de `db-test-app-role.sql`; Flyway como `postgres`). S3 queda sin configurar, así que los tests de MinIO fallan en ese modo (esperado); los nuevos usan `InMemoryObjectStorage` con `@Import` de una `@TestConfiguration` `@Primary`. Para CI sigue valiendo Testcontainers.
- **Test de cobertura de tablas de respaldo** (`BackupFlowTest.everyTenantTableIsEitherBackedUpOrExplicitlyExcluded`) y `RlsInvariantTest.EXPECTED`: añadir una tabla con `tenant_id` obliga a tocar ambos.
- La caché de permisos (`PermissionService`, 60 s) se invalida entera tras cada asignación de rol: aceptable ahora, pero matricular masivamente en muchas instituciones la vacía continuamente → invalidación selectiva por usuario/tenant ([[backlog]]).
- **Frontend sin Node 24:** `pnpm` aborta por `engines`, pero `npx tsc`, `npx eslint`, `npx vitest run` y `npx next build && node scripts/check-bundle.mjs` funcionan con Node 22 (instalación: `npm_config_engine_strict=false pnpm i --frozen-lockfile`).
- **Tests de componentes con `initialData` + refetch:** `useApiQuery(..., { initialData })` refetch al montar; si el `fetch` simulado devuelve otra cosa (p. ej. página vacía) la tabla cambia a mitad del test. Hacer que el mock devuelva los mismos datos. `next/dynamic` no carga fiable en Vitest: mockear `./lazy` con los componentes reales.
- **Encabezados:** `CardTitle` es un `h3`; bajo un `h1` sin `h2` axe lo marca (heading-order) en la página real aunque pase aislado: usar `h2` en tarjetas de primer nivel.
- **Formularios de diálogo simples** se hacen con `useState` (sin react-hook-form/zod) y se cargan con `next/dynamic` al abrirse: mantienen `/courses/[id]` en 241 KB gzip.
- **E2E sin Docker:** backend con `spring-boot:run -Dspring-boot.run.profiles=dev` contra un Postgres local (`DB_URL`, `DB_MIGRATION_USER=postgres`, `PROXY_TOKEN=dev-proxy-token`) + `npx next dev` + `E2E_CHROMIUM=<ruta a chrome>` (la config de Playwright lo admite) y `pkill -f` mata el propio shell: cerrar por puerto (`fuser -k 3000/tcp 8080/tcp`). Los toasts duplican el texto en la región `aria-live`: en Playwright usar `.first()` o `exact`.
- El E2E en 375 px encontró un desbordamiento del shell (botón de la paleta ⌘K sin `min-w-0`): comprobar siempre `scrollWidth - clientWidth` en móvil.


## 2026-10-07 — Despliegue del backend con `pgrep -f` y tests sin S3
- Un bucle de espera `until ! pgrep -f "docker compose"` dentro de `bash -c` **se detecta a sí mismo** (su línea de comandos contiene el patrón) y no termina nunca; el despliegue ya había acabado. Comprobar con `docker ps` y `tail /root/deploy.log` en lugar de esperar al bucle.
- Los tests de integración no deben exigir S3: el almacenamiento real es R2 y `InMemoryObjectStorage` cubre los respaldos. Tras borrar tests, limpiar `target/surefire-reports`: los reportes viejos de clases borradas parecen fallos.
- pnpm exige Node ≥ 24; con nvm: `PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH`.

## 2026-10-08 (material de curso, fase 1)
- `Map.of` admite como máximo 10 pares: el registro de ajustes de plataforma (`SettingRegistry`) pasó a `Map.ofEntries` al crecer.
- Un UNIQUE global sobre `(provider, external_id)` en una tabla con RLS no sirve para YouTube (el mismo vídeo se reutiliza entre cursos e instituciones): `V11` usa un índice único parcial solo para Bunny.
- Reordenar con UNIQUE `DEFERRABLE INITIALLY DEFERRED` exige serializar: todo `move`/`update` de secciones o ítems bloquea el curso (bloqueo asesor) **antes** de cargar la entidad, y se añade `@DynamicUpdate`; si no, las posiciones se duplican bajo concurrencia. Orden de bloqueos: curso, luego institución.
- Los assets `PENDING` no cuentan en el uso de cuota: dos tickets simultáneos pueden salir aceptados. La cuota se recomprueba al completar, con el bloqueo de la institución en la misma transacción, y la prueba de concurrencia debe verificarse por mutación.
- La CSP necesita `media-src` para `<audio>` desde S3 y `frame-src` para PDF prefirmados; `img-src` no cubre ninguno de los dos (y `i.ytimg.com` va en `img-src`).
- `Button asChild` del sistema de diseño no admite icono + texto como hijos múltiples (Slot): para un enlace con aspecto de botón, `buttonVariants` en el `<a>`.
- Tailwind 4 emite `scale-*` como la propiedad CSS `scale`, no `transform`: `transition-[…,transform]` no anima; hay que listar `scale` (comprobado en el CSS compilado).
- axe mide contraste durante un fundido de entrada (`animate-in fade-in`) con colores a medio camino: en E2E esperar `document.getAnimations()` (con tope) antes de `expectAccessible`.
- Radix: al abrir un diálogo desde un menú, el foco vuelve al disparador del menú ya cerrado y se pierde. Pasar el foco explícitamente en `onCloseAutoFocus` (al botón de menú de la fila por `data-item-id`, al vecino o al botón «Agregar»).
- Con carreras entre mutaciones optimistas (reordenar dos veces seguidas), `cancelQueries` solo al inicio no basta: contar las mutaciones en vuelo por curso y refrescar solo cuando llegue a 0.
- Un campo editable en sitio no debe pasar a `disabled` mientras guarda (pierde el foco si falla): `readOnly` + `aria-busy`. Un indicador de cuota es `role="meter"`, no `progressbar`.
- `iframes` en jsdom: axe no puede comunicarse con ellos; auditar los marcos por `title` (`expectNoA11yViolations(..., { iframes: false })`).

## 2026-10-08 (spike TUS Bunny)
- Preflight `OPTIONS https://video.bunnycdn.com/tusupload` desde `https://demo.aulasvirtuales.cloud` y `http://spike.localhost:8787` (POST y PATCH): 204, `Access-Control-Allow-Origin: *`, métodos `GET, POST, PUT, PATCH, DELETE, OPTIONS` (HEAD es un método seguro de CORS y no hace falta listarlo), `Allow-Headers: *`, `Expose-Headers: *`.
- Subida real con `tus-js-client@4.3.1` desde un Chromium (Playwright) en `http://spike.localhost:8787`: POST 201 y PATCH 204, `onSuccess` con la URL de `tusupload`; `HEAD` firmado devuelve `Upload-Offset == Upload-Length` (3 114 374 bytes). La reanudación tras corte de red no se probó (el Plan 3 la cubre con pruebas de `upload-task`).
- Procesado en una biblioteca nueva: el primer vídeo tardó unos 20 min en pasar de estado 2 a 4; mientras tanto el panel muestra «Processing» con 0 bytes y 00:00:00, aunque la subida ya esté completa. No es un fallo de la subida.
- El título de los metadatos TUS (`title`) sustituye al título con el que se creó el vídeo por la API.
- Token de reproducción `SHA256_HEX(tokenKey + videoId + expires)` confirmado: con «Embed view token authentication» activo, token válido → 200; sin token, token falso o vencido → 403. Con la opción apagada TODAS las variantes dan 200 (la biblioteca debe tener la opción activa y guardada).
- El proyecto antiguo `AulasVirtuales` ya usaba el mismo flujo (firma `SHA256(libraryId + apiKey + expire + guid)`, TUS directo, `chunkSize` de 5 MB).
- Veredicto: APROBADO. El diseño de «ningún byte por el backend» es viable sin pasarela.

## 2026-10-08 (ola final del Plan 2, backend)
- **La firma TUS de Bunny no fija el tamaño**: lo declarado al crear la subida es solo una reserva. El único dato fiable es `storageSize` de la API, que suma todas las resoluciones (≈ 2 × el original): por eso el corte `over-quota` usa 3 × lo declarado + 100 MiB o 3 × el máximo por vídeo ([[0027-video-bunny-subida-directa-reproduccion-firmada]]).
- **`Propagation.NOT_SUPPORTED` dentro de una transacción no libera la conexión**: la transacción suspendida conserva la suya. Para «HTTP sin conexión retenida» la llamada a Bunny tiene que ir antes de abrir la transacción (la limpieza relee primero y abre después la transacción con el bloqueo asesor).
- **Con una FK `ON DELETE NO ACTION` no se puede borrar primero la fila referenciada**: el «DELETE condicional» del vídeo va precedido de un `SELECT … FOR UPDATE` con el mismo predicado (orden curso → vídeo), luego se quitan los ítems y por último el `DELETE … WHERE status IN (…)`.
- **Mensaje propio sin código nuevo**: `DomainException.withMessageKey(...)` cambia solo el texto (mismo código y estado HTTP); `MessageBundlesTest` exige la paridad es/en.
- **Flyway calcula el checksum con los comentarios**: corregir el texto de una migración ya aplicada (aunque solo en desarrollo o E2E) rompe `validate`; la corrección de V12 se documentó en `docs/deploy.md` §9.1 sin tocar el archivo.
- **Antirrebote del webhook y filas recién creadas**: `updated_at` nace con la creación, así que un «no releer si < 10 s» puro se tragaría el primer aviso de una subida corta; el antirrebote no aplica a vídeos aún `CREATED`.

## 2026-10-09 (vídeo en S3 por defecto, [[0028-video-s3-por-defecto-bunny-con-permiso]])
- Un asset referenciado desde otra tabla con `ON DELETE NO ACTION` obliga a ordenar los barridos: el de `PENDING` excluye `COURSE_VIDEO` y una fase propia borra primero el vídeo; si no, una carrera de microsegundos entre `asset.created_at` y `media_video.created_at` aborta la limpieza de la institución entera.
- Un propósito de asset nuevo arrastra tres sitios que filtraban por `COURSE_MATERIAL`: la cuota de archivos (`readyBytes`/`pendingBytes`), el barrido de huérfanos y la API genérica `/api/tenant/assets/**` (que debe admitir solo `BRANDING`).
- El Chromium de Playwright no trae códecs propietarios: un E2E que reproduzca vídeo necesita WebM (se puede grabar en la página con `MediaRecorder` sobre un `<canvas>`).
- Un `<video>` con URL prefirmada caducada da el mismo error que un códec no soportado: se distingue por el tiempo (un fallo justo después de una URL nueva es el formato).
- Cambiar el destino por defecto de un proveedor rompe las pruebas que crean una segunda institución y esperan el proveedor antiguo (`BunnyWebhookFlowTest`): el permiso hay que activarlo también en esa institución.
- Sin Docker se puede ejecutar todo: Postgres local con `max_connections` alto (`-Dtest.external-db`), un S3 simulado con `moto_server` (PyPI) en lugar de MinIO y `E2E_CHROMIUM` apuntando al Chromium preinstalado; el único E2E que no pasa ahí es el del registro (`getaddrinfo` de `*.localhost` en Node).
- `BunnyWebhookFlowTest#aRejectionRevealsNothingAboutTheVideo` falla 1 de cada 256 ejecuciones: sustituye los dos primeros caracteres de la firma por `ab` y, si la firma ya empieza por `ab`, queda válida (200 en vez de 401).
- Cifras de la verificación final (2026-10-09, sin Docker: Postgres 16 local con `-Dtest.external-db`, S3 simulado con moto): backend `./mvnw verify` 621 tests verdes; frontend lint y typecheck limpios, 716 Vitest (100 ficheros), `next build` con presupuesto OK (`/tenant/courses/[id]` 270 KB, máximo 288 KB en `/tenant/design`; límite 300 KB); E2E 16 de 17 verdes (el del registro de institución falla solo por el DNS de `*.localhost` de Node en este entorno).
- **Skills disponibles en el agente en la nube:** `enabledPlugins` en `.claude/settings.json` no bastó (ni `superpowers` ni `obsidian` se cargaron en la sesión del vídeo S3). Se copiaron las 15 skills de `obra/superpowers` a `.claude/skills/` (versionadas, MIT, ver `.claude/skills/README.md`), que funcionan sin marketplace ni red. `obsidian-markdown` sigue dependiendo del plugin: si tampoco aparece, copiar también esa skill de `kepano/obsidian-skills`.
- **Revisión independiente con las skills de superpowers (2026-10-09, `requesting-code-review`):** dos revisores (backend y frontend) sin críticos y con 6 importantes; todos reales y corregidos o documentados. Lecciones: (1) en un reintento que crea un ítem nuevo, borrar antes el abandonado si su tamaño sigue reservado en la cuota; (2) separar «subir» de «completar» para no repetir 1 GiB si solo falló el segundo paso; (3) un error de `<video>` no es siempre el formato: `MediaError.code` 1/2 es carga/red; (4) no deshabilitar un control con foco mientras guarda (se pierde el foco): ignorar la reentrada; (5) `signUpload` debe filtrar el proveedor antes de exigir la configuración, para no dar `MEDIA_NOT_CONFIGURED` en un vídeo S3; (6) bajar los valores de fábrica de vídeo arrastra el corte anti-coste de Bunny (3 × el máximo): ver `docs/deploy.md` §10.2 punto 5.
- **Navegación lenta con backend rápido (2026-10-09, [[0029-feedback-de-navegacion-sin-loading-tsx]]):** causa raíz medida con un proxy contador y Chromium real (`next start`): un `loading.tsx` monta su esqueleto al instante y React (`FALLBACK_THROTTLE_MS = 300` en react-dom 19.3) retrasa ~300 ms revelar el contenido aunque los datos lleguen a los 100 ms (350-870 ms con él, 107-163 ms sin él). Segunda causa: cada página esperaba `/me` y después pedía sus datos (una ida y vuelta de más). Ocultar el esqueleto con CSS no sirve (el fallback se monta igual). Solución: sin `loading.tsx` en ningún segmento (guarda en `src/app/no-segment-loading.test.ts`), `NavigationFeedback` (barra a 400 ms, esqueleto sobre la página anterior a 1 s, punto en el ítem del menú a 150 ms por CSS) y `requireSession/requireCapability(path, [cap], load)` que lanza los datos a la vez que `/me`.
- **Trampa de `async`:** una función `async` que devuelve una promesa la aplana; para lanzar algo en segundo plano y esperarlo después hay que devolverlo dentro de un objeto (`{ data }`). La primera prueba no lo detectaba: hay que probar la *concurrencia* (que `/me` se pida mientras `load` sigue sin resolver), no solo que `load` empezó.
- **Medir en este entorno:** `pkill -f` / `pgrep -f` dentro de un comando que contiene el patrón mata al propio shell (exit 144): usar archivos de PID o scripts aparte con `[p]atrón`. Un `next start` antiguo en el puerto 3000 hace que las reconstrucciones no se sirvan (EADDRINUSE): comprobar `/tmp/next.log`.


- **El estado de una transición pertenece a quien sigue montado:** `useTransition` dentro de un diálogo o de la paleta de comandos pierde el «pendiente» en cuanto se cierra (se desmonta) justo tras `router.push`. Se vio solo en navegador real; la prueba unitaria pasaba porque su arnés mantenía montado al dueño. La prueba que lo cubre desmonta al llamante a propósito. Moraleja: tras una prueba unitaria de comportamiento temporal, comprobarlo una vez en un navegador real con el backend lento.
\n
- **Cierre de pendientes (2026-10-09):** (1) `Duration.between` entre `Instant.now()` de dos hilos puede salir negativo: tratarlo como 0, no como «antes de la gracia» (era el origen real del `RefreshGraceTest` intermitente, reproducido con carga de CPU y fijado con una prueba determinista con Mockito); (2) una prueba que sustituye un trozo de la firma por un valor fijo coincide 1 de cada 16 veces con la firma válida: corromper siempre con un carácter distinto; (3) el corte anti-coste de Bunny (`QuotaService#maxVideoBytes`) no debe bajar con el valor de fábrica de S3: conserva 5 GiB sin máximo propio ni de plataforma; (4) un solo plazo (`app.material.orphan-asset-age`) para lo que cuenta en la cuota y lo que la limpieza borra; (5) `video/mp4; codecs=…` se normaliza a `video/mp4`; (6) un respaldo sin archivos restaura filas sin objetos: la restauración avisa con `filesMissing`; (7) `putWithProgress` aborta a los 60 s sin avance (`upload failed: stalled`, reintentable); (8) un ítem S3 `CREATED` sin tarea en el navegador se marca «Subida interrumpida» y no ofrece «Publicar cuando esté listo»; (9) el E2E ya no depende del DNS de Node para `*.localhost` y `e2e/global-setup.ts` calienta el servidor de desarrollo (antes `theme` y catálogo fallaban en frío).


## 2026-10-09 — Portada editable y mantenimiento ([[0030-portada-por-bloques-json-validado]], [[0031-modo-mantenimiento-por-institucion]])
- **ReDoS en los enlaces Markdown:** un validador de enlaces con expresiones regulares tuvo evasiones y un caso de backtracking catastrófico (revisión de la tarea 2). Se sustituyó por un **escáner lineal** y por una política de **falla cerrado**: solo enlaces en línea, nada de enlaces por referencia (`]:`, `][`), ni HTML crudo (`<[A-Za-z/!?]`), ni destinos con `&` o `\` (una decodificación de entidades podría producir `//host`). Coste: prosa como «[nota]: x» o «a<b» es inválida.
- **Un renderizador no debe fiarse del validador:** el frontend vuelve a comprobar cada `href` producido (`safeHref`, `safeMarkdownHref`) y no usa autoenlaces. Los límites de URL del backend y del frontend deben cambiar juntos; el gate de fixtures compara con `diff -r` los JSON compartidos (77 ficheros idénticos).
- **Dos claves de caché para lo mismo causaron un bucle de redirección:** las guardas pedían el estado de mantenimiento con una clave y `/maintenance` con otra (`Accept-Language`); tras el inicio o fin programado, discrepaban y `/` ↔ `/maintenance` rebotaban. Regla: **una sola clave**; el idioma sale de `next-intl` dentro de la función, no de un parámetro.
- **`React.lazy` guarda la promesa rechazada:** un reintento tras un fallo de carga necesita un componente `lazy` **nuevo**, no repetir el render del mismo.
- **`fetch` con `keepalive` rechaza en silencio los cuerpos mayores de 64 KiB** (y la cuota de 64 KiB se comparte entre peticiones): el guardado al salir perdía en silencio documentos grandes. Se limita el tamaño con margen y el guardado al salir pasa también por el refresco de sesión si da 401.
- **Pruebas con temporizadores falsos:** con `vi.useFakeTimers` y Testing Library hace falta un global `jest` de relleno para que `waitFor` avance los temporizadores, y **axe debe ejecutarse con temporizadores reales**.
- **Vista previa interactiva sin comportamiento:** el lienzo del editor marca el contenido con `inert` y lo envuelve en un elemento con `role="button"` (seleccionable por teclado) para que enlaces y botones del bloque no se activen al editar.
- **Un `Sheet` modal de Radix oculta las regiones `aria-live` del resto de la página** y pelea con el foco: la hoja de propiedades en móvil es **no modal**.
- **Deshacer por ráfagas:** empujar un snapshot por pulsación inundaba el historial y un borrado de bloque dejaba de poder deshacerse. Diseño: la acción `update` lleva una clave `coalesce` y una marca de tiempo (`at`); el estado guarda `lastEdit` y las ediciones de la misma clave dentro de 1 s se funden; una actualización que no cambia nada no empuja nada.
- **Una lista reordenable con claves por índice pierde el foco al mover** y no anuncia el movimiento: claves estables y un anuncio `aria-live` (`ListEditor`).
- **`revalidateTag(tag, { expire: 0 })`** (Next 16) para expirar al instante al publicar; la acción vive en `frontend/src/lib/site/actions.ts` (`'use server'`).
- **El gate de bundle solo ve `next/dynamic`:** `check-bundle.mjs` lee `react-loadable-manifest` y no ve `React.lazy` ni `import()`. Una pieza que se monta al cargar (barra de guardado, estado, interruptores) es JS usable de la ruta y **cuenta** aunque el gate no la vea; la regla quedó en la cabecera del script. La ruta del editor llegó a ≈ 301 KB reales con la barra en un `React.lazy` no contado.
- **Los informes de los implementadores pueden ser falsos; verificar en el repositorio.** Caso 1: el informe de la tarea 16a decía haber escrito la regla en la cabecera de `check-bundle.mjs` y no estaba. Caso 2: en la tarea 16b hicieron falta cuatro rondas de arreglo para que las aserciones de las plantillas comprobaran de verdad las hojas del resultado; la ronda 4 se verificó con `grep` y mutación (146 fallos al desactivar `clean()`).
- **Un guardado cuya respuesta se pierde parece un conflicto 409 contra uno mismo:** tras un fallo ambiguo hay que resolverlo (comprobar qué quedó en el servidor) antes de ofrecer «recargar o sobrescribir».
- **Zod rechaza `null` en propiedades opcionales; el backend lo trata como ausente:** el editor debe **omitir** las claves, no poner `null`. Y `newBlock` exige una semilla para `image`, `featuredCourses` y `video` (no pueden existir válidos sin entrada).
- **Interpolar el nombre de la institución en Markdown de plantillas es un vector:** un nombre con `<` o `][` volvía inválido el `richText` y detenía el autoguardado. Se sanea a fondo (incluida la marca de dirección U+061C) y las pruebas deben comprobar las hojas del resultado.
- **El almacenamiento de desarrollo es `http`:** el renderizador (solo `https`) omitía las imágenes subidas en dev/E2E. Se aceptan URLs de asset `http` solo en hosts de bucle local (`localhost`, `127.0.0.1`, `[::1]`, `*.localhost`); en producción son `https`.
- **Una brecha entre tareas se ve al planificar el consumidor:** el editor necesitaba URLs de imágenes del borrador tras recargar y la vista de administración no las tenía; se añadió el mapa `assets` en una pequeña tarea de backend previa (T15b-0) en vez de parchear el frontend.
- **Auditar a personas de institución en `platform_audit` obligó a quitar la FK** (V15): atajo con coste en integridad; la tabla por institución queda en [[backlog]].
- **Probar la caída del mantenimiento con la retención de plataforma:** las pruebas E2E deben levantar la retención en un `finally`, o dejan una institución bloqueada para el resto de la suite.
- **Cifras de la última pasada completa (Task 18, informadas por el libro de ejecución):** eslint y tsc limpios; Vitest 149 ficheros / 1862 tests; bundle máx. 291 KB (`/admin/site` 287 KB); backend `verify` 880 tests; E2E 26 passed. Después solo se re-ejecutaron pruebas enfocadas.

## Prueba integral en producción (2026-10-09)
- **El scroll-lock de Radix (`react-style-singleton`) inyecta un `<style>` en tiempo de ejecución** al abrir menús y diálogos y toma el nonce de `window.__webpack_nonce__`; Turbopack no lo define, así que la CSP (`style-src` con nonce) lo bloqueaba (violación `style-src-elem`, ~27 por pantalla). Arreglo: `<script nonce>` en `<head>` de `app/layout.tsx` que fija `__webpack_nonce__`. Se localizó con un listener `securitypolicyviolation` (da `sourceFile`/columna). Verificar en producción tras desplegar.
- **`DialogContent` no tenía alto máximo ni scroll:** en ventanas bajas (~800 px) «Nuevo usuario» y «Añadir método» quedaban cortados y sin botones alcanzables. Ahora `max-h-[calc(100dvh-2rem)] overflow-y-auto`.
- **Diálogos perezosos (`next/dynamic`) con `loading: () => null` parecen botones muertos:** la gente vuelve a pulsar y el segundo clic cierra el diálogo. Ahora usan `DialogLoading` (overlay + spinner).
- **Publicar una sección no publica sus ítems** (estado independiente; el estudiante ve un ítem solo si sección e ítem están publicados). El aviso decía «ya lo ven los estudiantes»; ahora avisa cuántos ítems siguen en borrador (`toastSectionPublishedDrafts`).
- Navegador integrado del panel: no controla el selector de archivos nativo; la subida de PDF/MP4 hay que hacerla a mano. Datos de la prueba en `testing`: usuarios `qa.profesor`, `qa.est1`, `qa.est2`, `QA-Cohorte`, `QA-Categoría`, `QA101`.

## 2026-10-10 (despliegue de V16)
- El bucle de espera del runbook (`until ! pgrep -f "docker compose"`) se encuentra a sí mismo cuando corre dentro de `bash -c` por SSH (su propia línea de comandos contiene el patrón) y no termina nunca; usar un patrón que no se autoempareje: `pgrep -f "[c]ompose.*up -d"`. Mientras tanto, `docker ps` ya mostraba los contenedores recreados y sanos.
- Consultas SQL con comillas simples a través de `ssh … pct exec … bash -c "docker exec psql -c …"` se rompen con el escapado anidado; pasar el SQL por `stdin` a un archivo (`cat > /root/x.sql`) y ejecutarlo con `psql < archivo` evita el problema.
- Probar una migración sobre una copia de producción es barato: `pg_dump -Fc` (148 KB) → `CREATE DATABASE … OWNER aulas` → `pg_restore` → aplicar el SQL con `ON_ERROR_STOP` → comprobar `has_table_privilege` para `aulas_app` y `pg_class.relforcerowsecurity` → `DROP DATABASE`.

## 2026-10-10 — Módulo de IA ([[0032-gateway-ia-un-solo-punto-de-entrada]], [[0033-cupo-global-de-concurrencia-en-postgres]], [[0034-cache-de-ia-en-postgres]])
- **DeepInfra limita concurrencia, no req/s:** ~200 llamadas simultáneas por modelo y cuenta; por encima responde 429. El cupo se mide en vuelo, no por segundo (recomendado 180).
- **Con `FORCE ROW LEVEL SECURITY` un barrido global no ve filas:** el barrido de `ai_chat_cache` va institución por institución, y los tests deben leer `ai_chat_cache` como tenant (no como superusuario de la prueba).
- **`LISTEN` necesita una conexión fuera del pool:** una conexión de Hikari devuelta al pool pierde la escucha; el oyente abre la suya. Tras un pooler en modo transacción no funciona (`AI_LISTENER_ENABLED=false`, sondeo de 1 s).
- **`DataSourceTransactionManager` en `REQUIRES_NEW` no aísla de `JpaTransactionManager`:** reutiliza la conexión del llamador (mismo `DataSource`). Para un lease realmente independiente hay que usar una conexión JDBC propia con commit manual. Regla: nunca llamar a `AiCapacity.acquire` dentro de una transacción abierta.
- **`HttpRequest.timeout` no cubre la lectura del cuerpo con `ofInputStream`:** hace falta un plazo total sobre la lectura y un tope de tamaño (4 MiB).
- **`pg_advisory_xact_lock` devuelve `void`:** se ejecuta con `queryForRowSet`/`execute`, no con `queryForObject(Long)`.
- **`Document` y `CachePoint` existen en la BOM del SDK de AWS 2.55.11** (Bedrock Converse con prompt caching).
- **`notifyAll` al liberar un cupo vacía el pool:** despertar de uno en uno con un contador de generación; `expires_at` con el reloj de la BD, no el de la JVM.
- **Un modelo asignado no puede cambiar de identidad** (kind, y en Embeddings proveedor/id/dimensiones): invalidaría el índice o las asignaciones en silencio.
- **Un `reset()` solo afecta al proceso que lo llama:** el portal (otro proceso) no puede resetear el semáforo local de la app pública; el estado local derivado de un dato compartido debe rehacerse solo al ver el dato cambiado (`compute` con tamaño ≠ cupo).
- **El TTL de un lease debe cubrir todo lo que el permiso abarca** (llamada + backoff + reintento, o un lote secuencial de Titan), no solo una llamada: si caduca en vuelo, otra réplica supera el cupo.
- **`DomainException(VALIDATION, "…")` no lleva el texto al cliente:** `ProblemAdvice` usa el mensaje genérico de `error.validation` (los argumentos no se interpolan); la explicación para el usuario va en la ayuda del campo.

## 2026-10 — Correo saliente (módulo `mail`)
Decisiones: [[0035-correo-proveedor-intercambiable]], [[0036-envio-asincrono-acotado-sin-cola-duradera]].

- **Brevo devuelve 401 con una clave correcta si hay Authorized IPs activas y la IP del servidor no está en la lista:** el mensaje al administrador debe decir «Brevo rechazó la clave API, o la IP del servidor no está autorizada en Brevo (Authorized IPs)», no solo «clave incorrecta».
- **Un envío síncrono tras el commit filtra por tiempo si una cuenta existe:** en «olvidé mi contraseña» solo se envía si la cuenta existe y está activa, así que la respuesta tardaría distinto; por eso `send` encola y vuelve de inmediato.
- **`@DefaultValue` en un `record` de `@ConfigurationProperties` solo actúa a través del `Binder`:** construir el record a mano en un test (`new MailProperties(...)`) no aplica los valores por defecto.
- **El manejador global oculta el detalle de un 422** (`DomainException(VALIDATION, …)` no lleva el texto al cliente): una propiedad estructurada, como `missing` con las claves que faltan, es el canal utilizable para la interfaz.
- **El envío del portal («Probar») debe ser síncrono y no pasar por la cola:** el administrador necesita el resultado real de Brevo en la misma petición.

## 2026-10 — Notificaciones (módulo `notification`)
Decisiones: [[0037-aviso-persistido-correo-derivado]], [[0038-sondeo-en-lugar-de-tiempo-real]].

- **`JdbcClient` no tiene API de lotes:** para inserciones masivas (`NotificationStore.insertAll`) se usa `JdbcTemplate.batchUpdate`.
- **Un `@PreAuthorize` de método reemplaza al de clase:** no se suman. `POST /test` repite `hasRole('USER')` y añade la capacidad.
- **`SecurityConfig` solo restringe `/api/platform/**`:** los endpoints de institución deben excluir los tokens de plataforma explícitamente (`hasRole('USER')` en la clase).
- **Un cursor de paginación por clave debe acotarse al rango que admite `timestamptz` de Postgres** (años 1 a 9999); si no, un cursor manipulado provoca un 500.
- **El margen del bundle del shell es de 3 KB:** un `Popover` de Radix nuevo en la cabecera costó +6 KB en la peor ruta (de 291 a 297 KB, límite 300 KB).
- **`Messages` devuelve la clave cuando falta el texto:** una prueba de completitud de textos debe leer los archivos de propiedades, no llamar a `Messages`.
- **Un sondeo con peticiones superpuestas necesita «gana la última»:** una respuesta lenta del contador no debe pisar la de una petición posterior (p. ej. tras «marcar todas»); `useUnreadCount` numera las peticiones y descarta las antiguas.
- **Una acción masiva no puede depender solo de lo cargado:** «Marcar todas» se habilitaba mirando la primera página; con avisos sin leer en páginas posteriores quedaba deshabilitado. Usar el contador del servidor.

## 2026-10 — Comunidad del curso (módulo `forum`)
Decisiones: [[0039-foro-motor-con-espacios]], [[0040-lectura-por-marca-de-agua]], [[0041-moderacion-posterior]].

- **Un plan puede olvidar el endpoint que expone los permisos a la interfaz:** el muro no tenía cómo saber `canPost`/`canModerate`/`writable`; se descubrió al escribir la primera pantalla y costó un endpoint extra (`GET …/forum/space`). Al planificar un módulo con permisos, listar qué endpoint le dice a la UI lo que el usuario puede hacer.
- **`REQUIRES_NEW` para crear algo de forma perezosa puede esperarse a sí mismo:** si la transacción exterior creó o bloquea la fila del padre (el curso), la interna espera el `KEY SHARE` de la FK sobre esa fila. No llamarlo desde transacciones que tocan el padre; dejarlo escrito en el Javadoc.
- **Un cursor por clave sobre un rango de tipo `real` se codifica con los bits IEEE-754 en hexadecimal:** el texto redondea y repite o salta filas; con empates exactos se desempata por id y se rechaza NaN, infinito y negativos al decodificar.
- **«Marca de agua = lo que vio el lector» y no `now()`:** `now()` en Postgres es el inicio de la transacción, así que una respuesta concurrente quedaba marcada como leída. Guardar el `last_activity_at` visto y hacer monótono el de la actividad (`GREATEST`).
- **TanStack Query v5: `isError` puede ser verdadero con `data` presente** (falla un refresco o `fetchNextPage`). Comprobar `data` antes que `isError`, o un fallo de fondo vacía la pantalla y pierde borradores.
- **Doble envío: bloqueo síncrono con un `ref`, no solo el estado `disabled`:** dos Enter en el mismo tick pasan antes de que React repinte. Liberar el bloqueo al fallar para permitir el reintento.
- **`AbortController` por envío, no por montaje:** abortar al desmontar evita publicar tras salir de la pantalla, pero un controlador por montaje se queda abortado tras el primer envío.
- **Un evento publicado antes de la cascada permite limpiar recursos externos:** `CourseDeleted` se emite antes de borrar el curso en la misma transacción, así que los adjuntos todavía se pueden leer y borrar en S3; si se emitiera después, la cascada ya los habría perdido.
- **`ts_headline` devuelve texto plano si se vacían `StartSel`/`StopSel`:** así el extracto no lleva marcas HTML; igualmente se renderiza como texto, nunca como HTML.
- **Ocultar un mensaje no basta si el título del tema lo sigue mostrando:** al revisar la moderación apareció que el título del tema con la raíz oculta se filtraba por el muro, el tema y la búsqueda; y que los avisos que llevan el título como parámetro son otra vía de fuga. Revisar cada superficie que repite un dato oculto.
- **Un borrado físico en cascada puede esquivar una regla de conservación de pruebas:** el autor no podía borrar su mensaje oculto, pero sí la raíz del tema, que lo arrastraba con su reporte. Las reglas de borrado deben mirar también lo que se lleva la cascada.
- **El gate de bundle comprueba todas las rutas pero solo imprime las 10 más pesadas:** para ver el peso de las rutas nuevas hay que medir con una copia del script. El margen de la ruta más pesada es de 2 KB.
- **Una migración con superusuario como dueño no está sujeta a RLS:** todo `INSERT … SELECT` de *backfill* debe filtrar por `tenant_id` a mano.
- **Un barrido de huérfanos necesita el mismo bloqueo que quien adopta el recurso:** en READ COMMITTED el barrido no ve un `forum_attachment` aún sin confirmar y su `DELETE` del asset espera al `KEY SHARE` de la FK; al confirmarse, la cascada borra en silencio el adjunto recién publicado. Bloqueo asesor por asset compartido (`AttachmentStore.lockAsset`, en orden ascendente) y volver a comprobar tras tomarlo. Se prueba esperando en `pg_stat_activity` a que el barrido quede en `wait_event_type = 'Lock'` antes de confirmar.
- **Un aviso puede repetir un dato que la vista ya oculta:** con la raíz oculta, `forum.reply`/`forum.moderated` seguían citando el título (y el modo ALL lo manda por correo). Citar el texto propio del destinatario o no avisar.
- **`isSafeUrl` rechaza el almacenamiento de desarrollo:** las URL prefirmadas de MinIO son `http://localhost:9000`; para `src`/`href` de un activo, `safeAssetUrl` (https, ruta interna o http solo a localhost).
- **ESLint del frontend prohíbe px literales en clases** (`text-[44px]`, `min-h-[300px]`): usar la escala (`gap-6`=16 px, `p-12`=72 px, `h-16`=64 px) o tokens (`text-display`); los fondos decorativos van como clases en `tailwind.css`. El `html` mide 15 px, así que `rem` y `max-w-7xl` valen 6 % menos.
- **Una landing con datos opcionales del backend debe degradar sin fallar:** el directorio público se valida con zod, descarta lo defectuoso y se oculta si el endpoint no existe; en `next dev` usa muestra.
- **El Worker público se despliega desde un árbol que coincida con el backend desplegado, no desde `main` a ciegas:** `main` puede traer interfaz cuyas migraciones aún no están en producción (foro V18, notificaciones V17). Técnica: `git worktree add --detach <dir> <último-commit-desplegado>`, copiar encima solo los archivos nuevos, clonar `node_modules` con `cp -Rc` (Turbopack rechaza el symlink) y construir allí.


## 2026-10 — Foro académico (actividad del curso)
Decisiones: [[0042-motor-del-foro-por-espacio-y-actividad]], [[0043-responde-primero-filtro-de-lectura]], [[0044-informe-de-participacion-y-csv]].

- **Una regla de visibilidad, un predicado:** `RESPOND_FIRST` se centralizó en `RespondFirstFilter` (un `Scope` por petición y un fragmento SQL) y se aplica dentro de la consulta, nunca recortando una página en memoria. Aun así hay que enumerar cada superficie de lectura (conteos, última actividad, cursores, reacciones, adjuntos, búsqueda, avisos) y probar cada una.
- **Bloqueo asesor por clave para «un recurso por persona»:** `ONE_PER_STUDENT` toma `pg_advisory_xact_lock` por espacio y autor antes de contar e insertar; sin él dos peticiones simultáneas dejan dos temas. Decidir qué cuenta (un tema propio oculto sí, uno borrado libera el cupo) y probarlo.
- **Un aviso idempotente se reclama con un `UPDATE` atómico:** el trabajo programado hace `UPDATE … SET x_at = now() WHERE x_at IS NULL` y publica solo si reclamó la fila, en la misma transacción; sin ShedLock y seguro con dos instancias.
- **Un aviso programado también debe mirar si la actividad estaba viva:** un cierre ocurrido mientras la actividad estaba sin publicar avisaba al publicarla después; se reclama en silencio (R11). Editar la fecha límite no reinicia las marcas de aviso: documentarlo.
- **Una regla nueva de solo lectura necesita su límite exacto y su excepción explícita:** justo en `close_at` ya es solo lectura, y `reopened_at` (fin de curso) no anula `close_at`; «tarde» es estrictamente `created_at > due_at`.
- **Mantener sincronizados el gating de la interfaz y las reglas del servidor:** «Participación» y «Editar» se habían condicionado solo a `canModerate`, pero el servidor permite el informe a moderadores o a quien edita el curso y el `PUT` solo exige `course:update` (R12). Al exponer una acción, copiar la regla del servidor y probarla.
- **El orden de las comprobaciones de acceso es parte del contrato:** el informe pasa primero por `requireView` (R10), así que un usuario con solo `course:update` sin matrícula recibe 404; fijar y documentar el orden en el ADR.
- **Dos tareas de un plan pueden contradecirse en silencio:** el análisis previo del plan encontró cinco conflictos (visibilidad de espacios `ACTIVITY` entre T3 y T5, una prueba que dependía de un oyente posterior, el informe filtrado o no, el dueño del aviso de respuesta aceptada); resolverlos con una regla escrita antes de empezar evitó rehacer.
- **Un ayudante de pruebas que crea datos debe crearlos completos:** insertar un espacio `ACTIVITY` sin su ítem y su actividad rompe en cuanto la visibilidad real exista (R2).
- **El oyente de borrado debe llegar con el primer camino que crea el recurso:** `ItemDeleted` limpia el espacio y sus adjuntos por espacio, y se probó de punta a punta; un espacio huérfano rompía el notificador (R9).
- **No capturar la excepción de dominio de otro módulo dentro de la transacción:** puede marcarla de solo retroceso; consultar antes con un método que no lanza (`materials.canView`, R6).
- **Rechazar el `null` en lugar de interpretarlo como «el muro»:** un `spaceId` nulo cayendo en el muro habría mezclado espacios (R8).
- **Las claves de caché viven en un módulo aparte (`lib/community/keys.ts`):** así `activity.ts`, que usa la ruta del material, no arrastra todos los hooks (ni ciclos de importación ni peso de bundle); y las claves por espacio (`['forum', courseId, 'in', spaceId, …]`) hacen que invalidar el muro no toque ninguna actividad ni al revés.
- **El gate de bundle cuenta los chunks dinámicos:** el diálogo, la tabla de participación y las páginas de la actividad van tras `next/dynamic` y aun así suman en su ruta; medir en cada tarea de frontend.
- **Un BFF con lista de cabeceras permitidas descarta `Content-Disposition`:** el CSV se guardaba como `participation.csv`; hay que reenviarla y probar la descarga.
- **Una celda de CSV que empieza por `=`, `+`, `-`, `@`, tabulación o retorno es una fórmula:** prefijar con `'`, añadir BOM para Excel, no incluir correos y poner `no-store`; un tope de filas con 422 evita construir exportaciones sin límite.
- **Un estudiante restringido no debe ver ni en las cifras:** en el filtro de lectura, recalcular respuestas, última actividad y su autor solo con lo visible; copiar `t.reply_count` revelaría que hay mensajes.
- **Revisar el ciclo de vida, no solo cada operación ([[0045-invariantes-del-ciclo-de-vida-de-la-actividad]]):** cada tarea pasó su revisión, pero la revisión de la rama encontró estados sin salida: borrar la consigna dejaba la política inservible, una fecha pasada al crear disparaba «Actividad cerrada», y apagar `accept_answers` dejaba marcas visibles imposibles de quitar. Preguntar por cada dato «¿qué pasa si esto se borra, se apaga o se fija en el pasado?».
- **Una opción que se apaga se aplica en la lectura, no borrando:** condicionar las vistas a `accept_answers` con un solo predicado SQL es no destructivo (encenderla devuelve las marcas) y no obliga a una migración de datos.
- **Una marca de «ya avisado» debe nacer puesta cuando la fecha ya pasó:** si no, el siguiente tick del trabajo periódico avisa de algo que nadie vio; y con una sola marca por tipo, reabrir no vuelve a avisar (decisión explícita).
- **Un estado derivado debe coincidir con el permiso que lo explica:** `state` decía `OPEN` mientras `writable` era falso por fin de curso; derivar `CLOSED` de `!writable` deja una sola fuente de verdad.
- **Comprobar la documentación de respaldo contra el contribuidor real:** el material respalda `course_item` de todos los tipos, así que un ítem `FORUM` vuelve sin su actividad (excluida); la doc decía que ninguno de los dos volvía.

## 2026-10 — Gamificación: insignias del foro ([[0046-insignias-por-eventos-del-foro]])
- **No usar `@TransactionalEventListener` aquí:** la tabla `event_publication` de Spring Modulith no existe y el commit del foro fallaría; el patrón es `@EventListener` + sincronización `afterCommit` (como `MaterialService.onVideoStatusChanged`).
- **`afterCommit` en la hebra de la petición retiene una segunda conexión:** la transacción del foro aún tiene su conexión y la concesión (`REQUIRES_NEW`) pide otra; con el pool de 8 una ráfaga puede parar la instancia ~30 s. Solución: `afterCommit` solo encola en una cola acotada (`BadgeDispatcher`, 2 trabajadores, 1000, `AbortPolicy`) y el trabajador restablece la institución. Coste: se pierde el evento si la cola se llena o se apaga.
- **Un bloqueo asesor de Postgres por usuario** (`pg_advisory_xact_lock(hashtextextended('badge:' || user, 0))`) serializa los contadores de una misma persona (marcas «a tiempo») sin bloquear a las demás.
- **Eventos públicos del módulo origen evitan el ciclo de Modulith:** `forum` publica registros en su paquete raíz y `gamification` los escucha; `forum` no conoce a `gamification`. Cualquier dato extra (la columna del informe) se pide aparte desde el frontend.
- **Un aviso y su efecto en la misma transacción se confirman o se revierten juntos:** un aviso que falla deshace la insignia y la marca de actividad; es simple y sin duplicados (`ON CONFLICT DO NOTHING` y aviso solo con fila nueva), pero el progreso de esa actividad se pierde.
- **Verificar la pertenencia a la institución antes de escribir con una FK que no aplica la RLS:** la comprobación de la FK no aplica la RLS; por eso se verifica la pertenencia a la institución antes de insertar (`BadgeAwarding.member()`).
- **Las pruebas con trabajo asíncrono necesitan una espera sin dormir** (`awaitIdle` sobre el contador de pendientes) y las clases que publican eventos sin vaciar la cola pueden dejar concesiones tardías.

## 2026-10-12 — Despliegue de V17–V19 a producción
- **`tar | ssh` solo añade archivos, no borra:** `LoggingEmailSender.java` (retirado del repo el 2026-10-11) seguía en `/opt/aulasvirtuales/backend/src` y el jar tenía dos beans `EmailSender`: `app` no arrancó (502 unos 3 min) tras migrar. Regla: antes de reconstruir, vaciar `backend/src` en el CT y re-subirlo completo, y comparar el recuento de archivos con el local (742). Idealmente actualizar `docs/deploy.md` con este paso.
- **Una migración aplicada no se repite al reintentar:** el primer arranque fallido ya dejó Flyway en 19; el despliegue corregido solo validó. Por eso el fallo de arranque no exigía restaurar el respaldo.
- **Frontend:** `pnpm build` exige Node ≥ 24 (`nvm` tiene v24.14.0; el shell traía v18) y `wrangler` necesita `CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83` porque ve tres cuentas.
- **El humo sin sesión contra `api.` da 404:** falta el host del tenant (necesita el token de proxy). Verificar a través del BFF del tenant (`https://<slug>.aulasvirtuales.cloud/bff/tenant/...`), que da 401.


## 2026-10-13 — Comentarios en vídeo: panel del reproductor (frontend)
- **El gate de bundle solo ve los `next/dynamic` que cuelgan de la página renderizada en SSR:** un `next/dynamic` anidado dentro de otro chunk diferido (el panel de comentarios bajo `VideoPlayer`, dentro de la pestaña de contenido) no aparece en el `react-loadable-manifest.json` de la ruta, así que no suma a los 300 KB aunque se descargue al abrir un vídeo S3. Se difiere solo lo que NO se monta al cargar la página (regla de `scripts/check-bundle.mjs`); medir el chunk aparte (~4 KB gzip el propio panel) para no engañarse con el número del gate.
- **Reutilizar el foro sin copiarlo:** `PostItem`/`ReplyBox` ya recibían `spaceId`; solo faltaba `noAttachments` (un espacio de vídeo rechaza adjuntos) y extraer `PostReplies` (lista de respuestas a dos niveles) de `TopicView` para que el panel y el tema compartan una sola implementación.
- **`useSpace(courseId)` sin `spaceId` pide el muro:** un componente que depende de un espacio aún desconocido debe montarse solo cuando ya hay `spaceId` (el panel se parte en una cáscara que espera a `useVideoSpace` y un cuerpo que ya lo tiene).
- **Un `controlRef` externo no se muta en un hook (regla `react-hooks/immutability`):** `VideoPlayer` expone un control estable con `useImperativeHandle` que delega en el ref interno del `<video>`.
