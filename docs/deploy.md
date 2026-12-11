# Despliegue

> [!note] Cómo leer este documento
> El **procedimiento genérico** de desplegar el backend (respaldo previo, construir la imagen, arrancar una réplica para migrar, escalar, humo, volver atrás) es
> **`infra/bin/deploy.sh <etiqueta>`** y `infra/bin/rollback.sh`, descritos en §6.5; los respaldos y la restauración, en §6.5.4 y `infra/bin/README.md`.
> Los **runbooks por módulo** (§7 en adelante) conservan solo lo que es propio de cada versión: la migración y su ensayo, la configuración, las variables y el humo.
> Donde uno diga «respaldo previo», «reconstruir y arrancar `app` ×2 y `platform-app`» o «recrear Caddy», hoy es `deploy.sh` (el respaldo `pre-deploy-<etiqueta>` es automático).
> Los Workers de Cloudflare se despliegan aparte, desde tu máquina, con `make deploy-workers` (§6.6), siempre **después** del backend.
> Las rutas del servidor son `/opt/aulasvirtuales` (clon de solo lectura) y `/opt/aulasvirtuales-env/.env` (entorno, fuera del clon); donde un runbook antiguo diga
> `/opt/aulasvirtuales/infra/.env` o `infra/.env` léase `/opt/aulasvirtuales-env/.env`.

## 0. Requisitos de producción (léelos antes de desplegar)

1. **Dos roles de base de datos.** La aplicación DEBE conectarse con un rol `NOSUPERUSER NOBYPASSRLS` (los
   superusuarios y los roles con `BYPASSRLS` se saltan la Row Level Security y rompen el aislamiento entre tenants).
   - Runtime (`DB_URL` / `DB_USER` / `DB_PASSWORD`): `aulas_app`, sin privilegios de DDL.
   - Migraciones (`DB_MIGRATION_URL` / `DB_MIGRATION_USER` / `DB_MIGRATION_PASSWORD`): `aulas`, dueño del esquema; solo lo usa Flyway.
   - `RlsRoleGuard` aborta el arranque si el rol de runtime es superuser o `BYPASSRLS`. `APP_RLS_GUARD=false` lo desactiva:
     **nunca en producción** (el compose productivo ni siquiera lo expone).
2. **`INTERNAL_TOKEN` es OBLIGATORIO.** `GET /internal/tls/allow` queda abierto si el token está en blanco y
   `application-prod.yml` no puede forzarlo. El compose falla al interpolar si falta. Además `/internal/*` **no se publica**:
   la plantilla `routes` del `Caddyfile` (retirado con el compose de servidor único, §1) respondía 404 y solo Caddy llamaba al endpoint.
3. **Correo: por defecto solo registro en el log; el envío real se configura en el portal.** El proveedor por defecto es `log`
   (`mail.provider` vacío): el perfil `prod` arranca, pero **no envía correo**; solo registra `to` y `subject` en el log y emite un WARN al
   iniciar ("No hay proveedor de correo real configurado..."). En `prod` el cuerpo (que incluye los enlaces de restablecimiento de
   contraseña) **no** se escribe en el log (`app.mail.log-body=false`, variable `MAIL_LOG_BODY`; ponla en `true` solo para depurar).
   Mientras no se configure un proveedor no funcionan los flujos que dependen del correo (restablecer contraseña, avisos). Para enviar correo
   real basta configurar **Cloudflare Email Sending** (proveedor por defecto) o Brevo en el portal superadmin (`/console/settings/mail`),
   sin escribir código ni redesplegar: ver §13.
4. **El puerto de la app no se publica y la IP del cliente solo se confía tras proxies conocidos.**
   `server.forward-headers-strategy=none`: Spring no interpreta `X-Forwarded-*`; solo lo hace la propia app, en `TrustedProxyResolver`,
   y únicamente con `PROXY_TOKEN` válido (BFF) o según `PROXY_TRUSTED_HOPS` (Caddy/Load Balancer). Caddy conserva el `Host` original
   en `reverse_proxy`, así que `getServerName()` es correcto en la ruta directa `/api/*`. Aun así, la app debe ser alcanzable
   únicamente a través del proxy (Caddy, Cloud Run/Load Balancer). El compose productivo no declara `ports` en `app` (ni en
   `postgres`); no los añadas. En Cloud Run restringe el ingreso (`--ingress internal-and-cloud-load-balancing`) si hay
   Load Balancer delante.
   - **`PROXY_TRUSTED_HOPS`** (`app.proxy.trusted-hops`, por defecto `0`) indica cuántos proxies de confianza hay delante. El límite de
     tasa y la IP guardada en `refresh_token` usan la entrada `size - hops` de `X-Forwarded-For` (o la IP del socket con `0` o si la
     cadena es más corta). Cada proxy **añade** a la derecha, así que las entradas de la izquierda las controla el cliente y se ignoran.
     - Docker Compose con Caddy: `PROXY_TRUSTED_HOPS=1` (ya fijado en `infra/compose.prod.yml`).
     - Cloud Run detrás del Global External HTTPS Load Balancer de Google: `PROXY_TRUSTED_HOPS=2` (cliente, LB). El LB añade
       `<IP del cliente>, <IP del LB>` al final de la cabecera; con `0` todos los clientes compartirían la IP del frontend de Google y
       con un valor menor el atacante podría falsificar su IP. Si pones Cloudflare delante del LB, suma un salto más.
     - Sin proxy (ejecución directa): `0`.
   - **`PROXY_TOKEN`**: el frontend (BFF) se identifica con `X-Proxy-Token`; con token válido el backend toma la IP del cliente de `X-Forwarded-For` y el tenant de `X-Forwarded-Host` tal como los envía el BFF. Sin token válido se aplica `PROXY_TRUSTED_HOPS`.
5. **S3 externo accesible desde los navegadores.** El almacenamiento es **siempre un S3 externo** (cualquiera compatible con S3; Cloudflare R2 en producción hasta el corte a OVHcloud, §59); la plataforma no
   instala ni levanta ningún S3 propio. Las URLs prefirmadas incrustan `S3_ENDPOINT`; el navegador sube/baja directamente.
   - El almacenamiento se configura desde el portal superadmin (`/console/settings/storage`, §6.8); `S3_ENDPOINT` y `S3_ACCESS_KEY` vacíos en el
     entorno significan «sin almacenamiento configurado» (`STORAGE_NOT_CONFIGURED`). `S3_PUBLIC_BASE_URL` apunta al dominio público del bucket.
   - `S3_PUBLIC_BASE_URL` debe ser un **origen distinto** al de la app: los assets públicos (incluido SVG) no deben
     compartir origen con la aplicación. El slug `s3` está reservado para que ninguna institución colisione con ese host.
   - Las subidas desde el navegador son cross-origin hacia el bucket: necesita regla CORS (botón «Preparar bucket» del portal, que incluye los
     orígenes de los tenants y de los dominios propios verificados).
   - Solo `t/*/pub/*` debe ser legible sin firma; los objetos `prv` solo con URL prefirmada. Lo garantiza `aulasvirtuales-media` en `s3.<dominio>`, que solo sirve claves `t/<uuid>/pub/<año>/<uuid>` y responde 404 a todo lo demás (`prv/`, SCORM y respaldos), con cualquier proveedor (§59.9).
     La regla WAF «Bloquear objetos privados de R2» (§2 y §6.8) solo hacía falta cuando el dominio público era el del bucket de R2: tras el despliegue de la fase 1 ya no protege nada que el Worker no proteja y se borra en el corte (§59.10).
     La app intenta aplicar una política de bucket al arrancar y, si el proveedor la rechaza (R2 y OVHcloud no tienen políticas de bucket), lo registra una vez y continúa sin reintentar.
6. **Documentación de la API:** `/v3/api-docs` y `/swagger-ui.html` están desactivadas en `prod`
   (`SPRINGDOC_ENABLED=false` por defecto). Actívalas solo temporalmente con `SPRINGDOC_ENABLED=true`.
7. **Respaldos y custodia de claves.** La base se respalda sola, cifrada y fuera del servidor (§6.5.4; puesta en marcha en `infra/bin/README.md`). Las **dos** claves que
   ningún respaldo de la base puede reemplazar viven en el gestor de contraseñas del usuario: la clave **privada de `age`** (sin ella no se descifra nada) y
   `SETTINGS_MASTER_KEY` (sin ella los secretos guardados en el portal son irrecuperables). La clave de **verificación** de `age` sí vive en el servidor
   (`/etc/aulasvirtuales/age-check.key`, modo 600) y solo la usa la prueba semanal de restauración; con ella un servidor comprometido puede leer los **dumps** subidos al bucket,
   pero ya tendría acceso a la base y al token de R2; los **secretos** (`.env`) se cifran solo a la clave del usuario.

### Comprobaciones antes de etiquetar una versión

No hay CI que las ejecute por nosotros: quien etiqueta una versión corre estas dos comprobaciones en su máquina y no etiqueta si alguna falla.

1. `make check`: pruebas del backend y del frontend, lint, tipos y `pnpm build` (este último incluye el presupuesto de peso por ruta de `frontend/scripts/check-bundle.mjs`).
2. `make e2e-mobile`: la suite móvil de Playwright (`frontend/e2e/mobile-reflow.spec.ts` y `data-saver.spec.ts`, proyecto `mobile`, Pixel 7). Comprueba que las rutas principales no desbordan a 320 px de ancho (WCAG 1.4.10), que axe no encuentra violaciones de WCAG 2.0/2.1/2.2 A y AA y que el modo de ahorro de datos no carga vídeos ni imágenes antes de pedirlo.
   Necesita el backend de desarrollo en marcha (`make infra` y el backend en el 8080); las rutas que dependen de almacenamiento S3 o de credenciales de plataforma (`E2E_STORAGE_ORIGINS`, `E2E_PLATFORM_EMAIL`/`E2E_PLATFORM_PASSWORD`) se omiten solas si no están configuradas.

Ambas sustituyen al CI: son el único control automático de accesibilidad y de uso móvil antes de publicar.

### Después de desplegar la versión de accesibilidad y modo adaptable

- **Fijar el contacto de accesibilidad** en la consola de plataforma, `/console/settings/accessibility`. Hasta entonces `/accesibilidad` responde 404 y el pie del acceso (`/login`) no muestra el enlace.
- La migración **V44** corre sola al arrancar el backend (Flyway) y oscurece dos tonos (`fg.muted` y `fg.subtle`) del tema `aurora` del catálogo para que cumplan el contraste mínimo; no toca nada más y sube la versión del tema (la caché de `/theme.css` se renueva sola).

## 1. Servidor único (retirado)

El compose de servidor único (`docker-compose.prod.yml`, con `frontend`, un S3 propio y un Caddy con TLS bajo demanda) **se retiró el 2026-11-04**: la
plataforma usa siempre un S3 externo y ese compose nunca estuvo en producción. Producción es el backend en el CT 103 (§6) más los Workers de Cloudflare (§3) y R2; el desarrollo local usa
`infra/compose.dev.yml` (Postgres; con `--profile full`, también backend y frontend; `make up`). Su texto sigue en el historial de git (`git log --follow -- infra/docker-compose.prod.yml`).
**Las referencias a ese compose que quedan más abajo en este documento son históricas** (describen cómo se comportaba aquella topología): vale lo
dicho para `infra/compose.prod.yml` (el compose de producción actual; no confundir con el retirado `docker-compose.prod.yml`). Tampoco existe ya el
nombre anterior de `compose.prod.yml` (el compose de la API, renombrado el 2026-11-04).

## 2. Google Cloud Run

- Imagen: `gcloud builds submit backend --tag REGION-docker.pkg.dev/PROJECT/aulas/backend:TAG`.
- Base de datos: Cloud SQL PostgreSQL 17 por IP privada + Serverless VPC Access (`DB_URL=jdbc:postgresql://10.x.x.x:5432/aulas`). El
  conector de Cloud SQL (`com.google.cloud.sql:postgres-socket-factory`) se añade al `pom.xml` cuando se adopte.
- **Roles (Cloud SQL).** El usuario `postgres` de Cloud SQL no es un superusuario real, pero no lo uses como rol de runtime. Crea los dos roles a mano:

  ```sql
  -- 1) como `postgres` (cloudsqlsuperuser), conectado a la base `postgres`
  CREATE ROLE aulas LOGIN PASSWORD '<migraciones>';
  GRANT aulas TO postgres;            -- necesario: sin ser miembro de `aulas`, CREATE DATABASE ... OWNER aulas falla
  CREATE DATABASE aulas OWNER aulas;
  -- 2) conectado a la base `aulas`
  CREATE ROLE aulas_app LOGIN PASSWORD '<runtime>' NOSUPERUSER NOBYPASSRLS;
  GRANT USAGE ON SCHEMA public TO aulas_app;
  ALTER DEFAULT PRIVILEGES FOR ROLE aulas IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO aulas_app;
  ALTER DEFAULT PRIVILEGES FOR ROLE aulas IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO aulas_app;
  ```

  **Extensiones.** Flyway V1 crea las extensiones `ltree` y `pgcrypto`; en Cloud SQL solo pueden crearlas los miembros de
  `cloudsqlsuperuser`. Elige una opción antes del primer arranque:
  (a) `GRANT cloudsqlsuperuser TO aulas;` (el rol de migraciones podrá crearlas; es el rol dueño, nunca el de runtime), o
  (b) crearlas tú con el usuario `postgres` conectado a `aulas`: `CREATE EXTENSION IF NOT EXISTS ltree; CREATE EXTENSION IF NOT EXISTS pgcrypto;`
  (V1 usa `CREATE EXTENSION IF NOT EXISTS`, así que las encontrará ya creadas; compruébalo con `\dx`).

  `DB_USER/DB_PASSWORD` = `aulas_app`; `DB_MIGRATION_USER/DB_MIGRATION_PASSWORD` = `aulas`. Los privilegios por defecto aplican a lo que
  cree `aulas` (Flyway) después; si ya hay tablas, concede también `GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public` y
  `GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public` a `aulas_app`. Verifica con `SELECT rolsuper, rolbypassrls FROM pg_roles WHERE rolname = 'aulas_app'` (ambos `false`).
- Almacenamiento: el esquema `pub`/`prv` exige que **solo** `t/*/pub/*` sea legible anónimamente (los `prv` solo con URL prefirmada). La app lo
  consigue con una política de bucket S3 al arrancar (`putBucketPolicy`, con reintentos en segundo plano); si el proveedor no la soporta, ese paso falla, se registra un WARN y el
  arranque continúa **sin** lectura pública. Opciones soportadas:
  (a) **AWS S3** (API con política de bucket): funciona tal cual (`S3_ENDPOINT` público, `S3_PUBLIC_BASE_URL=https://<host>/<bucket>`).
  (b) **GCS con interoperabilidad S3** (claves HMAC; `S3_ENDPOINT=https://storage.googleapis.com`, `S3_PATH_STYLE=true`): no hay API de política S3 y dar
  `allUsers: objectViewer` al bucket expondría también `prv`. Deja el bucket privado y publica solo `pub` por delante con Cloud CDN: *backend bucket* + URL map con
  regla de ruta `/t/*/pub/*` (el resto responde 404) y fija `S3_PUBLIC_BASE_URL` al host del CDN. Configura también el CORS del bucket para las subidas prefirmadas.
  (c) **Cloudflare R2** (`S3_ENDPOINT=https://<account>.r2.cloudflarestorage.com`): la lectura pública es todo-o-nada por bucket y no hay política por prefijo. Sirve el
  bucket privado y expón solo `pub/` con un Worker (o dominio propio con regla) que limite las rutas a `/t/*/pub/*`, y apunta `S3_PUBLIC_BASE_URL` a ese host.
  **En producción (2026-10-14, hasta la fase 1 de §59)** esto se cumple con una regla WAF personalizada en la zona: `(http.host eq "s3.aulasvirtuales.cloud" and http.request.uri.path contains "/prv/")` → Bloquear.
  Verifica tras cualquier cambio de dominio o bucket: `curl -sI https://s3.<dominio>/t/<tenant>/prv/<año>/<assetId>` debe dar `403` y un objeto `pub/` (logo) `200`.
  En todos los casos `S3_PUBLIC_BASE_URL` debe ser un origen distinto al de la app.
- Despliegue:

  ```bash
  gcloud run deploy aulas-backend --image ... --region REGION --min-instances 1 --max-instances 20 --concurrency 80 --cpu 2 --memory 1Gi \
    --ingress internal-and-cloud-load-balancing \
    --set-env-vars '^@^SPRING_PROFILES_ACTIVE=prod@PROXY_TRUSTED_HOPS=2@APP_BASE_DOMAIN=aulasvirtuales.cloud@APP_PLATFORM_HOSTS=aulasvirtuales.cloud,www.aulasvirtuales.cloud' \
    --set-secrets AUTH_JWT_PRIVATE_KEY_PEM=jwt-key:latest,DB_PASSWORD=db-app-pass:latest,DB_MIGRATION_PASSWORD=db-mig-pass:latest,S3_SECRET_KEY=s3-secret:latest,INTERNAL_TOKEN=internal-token:latest,PROXY_TOKEN=proxy-token:latest
  ```

  (añade `DB_URL`, `DB_USER=aulas_app`, `DB_MIGRATION_URL`, `DB_MIGRATION_USER=aulas`, `S3_*` y `AUTH_ISSUER` a ese mismo `--set-env-vars`, separados por `@`: el
  prefijo `^@^` cambia el delimitador porque `APP_PLATFORM_HOSTS` contiene comas). Recuerda aportar un `EmailSender` real (§0.3).
- `INTERNAL_TOKEN`: obligatorio también aquí. Si la verificación de certificados la hace Cloudflare for SaaS o Certificate Manager, el componente que llama a
  `/internal/tls/allow` debe enviar `X-Internal-Token`; no lo expongas sin él.
- Probes: startup/liveness `GET /actuator/health/liveness`, readiness `GET /actuator/health/readiness`.
- Dominios: wildcard `*.aulasvirtuales.cloud` con **Global External HTTPS Load Balancer + Certificate Manager** (autorización DNS) delante del servicio, o Cloudflare
  (proxy) con origen Cloud Run. Dominios propios: Cloudflare for SaaS (custom hostnames) o Certificate Manager por dominio.
- Estado: nada en disco; caches locales con TTL 60 s. Con más de ~5 instancias, mover `RateLimitFilter` y las caches de host/permisos a Redis (Memorystore).

## 3. Frontend

Next.js 16 (`frontend/`), un **BFF**: el navegador solo habla con él; reenvía `/bff/*` a la API con `X-Forwarded-Host`, `X-Forwarded-For` y
`X-Proxy-Token` y guarda la sesión en cookies httpOnly. Variables (solo de servidor; detalle en `frontend/README.md`): `API_BASE_URL`, `BFF_PROXY_TOKEN`
(secreto), `APP_BASE_DOMAIN`, `CLIENT_IP_HEADER`, `COOKIE_SECURE`, `STORAGE_ORIGINS`, `APP_MODE` (`public` | `admin`; de runtime, un solo build sirve a ambos Workers; ver §6), `ADMIN_URL` (URL del portal; enlace de acceso a plataforma del Worker público) y, solo en el Worker del portal, `CF_ACCESS_CLIENT_ID` / `CF_ACCESS_CLIENT_SECRET` (secretos del service token de Access).

Requisitos comunes a los tres destinos:

- **`BFF_PROXY_TOKEN` (frontend) = `PROXY_TOKEN` (backend).** Es lo que hace que el backend confíe en la IP y el host reenviados (§0.4). Sin él el backend ignora
  `X-Forwarded-Host` y no resuelve el tenant: el frontend devolvería 500.
- **`STORAGE_ORIGINS` = origen S3 que emite el backend** (en producción el endpoint de R2 y `https://s3.<dominio-base>`; el origen de `S3_PUBLIC_BASE_URL`/`S3_ENDPOINT`). La CSP del
  frontend lo añade a `img-src` y `connect-src`; si no coincide, la subida de logo/favicon y las imágenes de marca quedan bloqueadas por el navegador.
- La CSP (nonce por petición) la genera el propio frontend; el CSS del tema se sirve como hoja del mismo origen (`/theme.css?v=<versión>`). No hay que configurar nada en el proxy.
- El backend sigue siendo la fuente de verdad del tenant: el frontend consulta `GET /api/public/tenant` y `GET /api/public/theme` con el host recibido.

### Docker Compose (servidor único) — retirado

Ya no existe un servicio `frontend` en ningún compose de producción: el frontend de producción corre en Cloudflare Workers (más abajo) y el compose retirado (§1) no se
reactiva. Para ver el frontend en contenedor sin Node, el compose de desarrollo lo construye con `frontend/Dockerfile` (`node:24-alpine`, salida `standalone`, usuario sin
privilegios, healthcheck `GET /api/health`) en el perfil `full`: `make up` (`infra/README.md`). El `/api/health` del frontend solo existe dentro de esa red; desde Internet,
`/api/*` del dominio público va al backend.

### Google Cloud Run

- Imagen: `gcloud builds submit frontend --tag REGION-docker.pkg.dev/PROJECT/aulas/frontend:TAG` (usa `frontend/Dockerfile`; puerto `3000`).
- Despliegue:

  ```bash
  gcloud run deploy aulas-frontend --image ... --region REGION --port 3000 --min-instances 1 --max-instances 20 --concurrency 80 --cpu 1 --memory 512Mi \
    --set-env-vars 'API_BASE_URL=<URL interna del servicio aulas-backend>,APP_BASE_DOMAIN=aulasvirtuales.cloud,CLIENT_IP_HEADER=x-forwarded-for,COOKIE_SECURE=true,STORAGE_ORIGINS=https://s3.aulasvirtuales.cloud' \
    --set-secrets BFF_PROXY_TOKEN=proxy-token:latest
  ```

  `API_BASE_URL` es la URL por la que el frontend alcanza al backend (la interna del servicio si usas VPC/ingreso interno). `BFF_PROXY_TOKEN` sale del mismo secreto
  `proxy-token` que usa el backend (`PROXY_TOKEN`, §2). Probe de startup/liveness: `GET /api/health`.
- IP del cliente: el BFF toma la **última** entrada de `X-Forwarded-For`. Con Cloud Run expuesto directamente es la IP real; **detrás de un Load Balancer externo de Google**
  la última entrada sería la del propio LB (`<cliente>, <LB>`) y habría que restar un salto: hoy no es configurable (pendiente en `memory/tasks/backlog.md`).
- Dominios: igual que el backend (§2): wildcard con Global External HTTPS Load Balancer + Certificate Manager, o Cloudflare (proxy) con origen Cloud Run.
  El frontend debe recibir el `Host` original del tenant (no lo reescribas).

### Cloudflare Workers (OpenNext)

Mismo build de Next, empaquetado con `@opennextjs/cloudflare`:

```bash
cd frontend
pnpm cf:build                              # genera .open-next/worker.js y .open-next/assets
wrangler secret put API_BASE_URL           # URL pública del backend, p.ej. https://api.aulasvirtuales.cloud
wrangler secret put BFF_PROXY_TOKEN        # mismo valor que PROXY_TOKEN del backend
wrangler deploy                            # o: pnpm cf:deploy (build + deploy)
```

- `wrangler.jsonc` fija `vars` no secretas (`APP_BASE_DOMAIN`, `CLIENT_IP_HEADER=cf-connecting-ip`, `COOKIE_SECURE`, `STORAGE_ORIGINS=https://s3.aulasvirtuales.cloud`; cámbialo si usas otro dominio base o un CDN) y las rutas `aulasvirtuales.cloud/*` y `*.aulasvirtuales.cloud/*`.
  **`API_BASE_URL` y `BFF_PROXY_TOKEN` se crean con `wrangler secret put`, nunca en `vars`.**
- El Worker llama al backend por Internet: debe ser alcanzable en `https://api.<dominio>` (el slug `api` está reservado).
- **Los dominios propios de las instituciones requieren Cloudflare for SaaS** (custom hostnames hacia el Worker); está fuera del alcance de esta fase.
- **Caché incremental por colo (ADR-0082):** `open-next.config.ts` envuelve un almacén nulo (`open-next-cache-store.ts`) con `withRegionalCache` (`long-lived`): los `fetch` con `next.revalidate` (tenant, tema, portada, mantenimiento, membresía, directorio, planes) viven en la Cache API del centro de datos (`caches.open('incremental-cache')`, TTL = el `revalidate` de cada entrada) y se comparten entre todos los isolates del colo; antes vivían en memoria de cada isolate. Sin bindings nuevos. Sin `tagCache`: `POST /bff/revalidate` (`revalidateTag`) sigue sin efecto y el desfase máximo tras guardar un tema o la portada sigue siendo el `revalidate` (60 s). R2 como almacén de fondo se probó y se descartó (lecturas de 150–200 ms desde MIA; ver el ADR).
- **Activos estáticos:** `frontend/public/_headers` fija `Cache-Control: public, max-age=31536000, immutable` para `/_next/static/*` (Workers Static Assets sirve `max-age=0, must-revalidate` por defecto y el `headers` de `next.config.ts` no llega a los activos). Cambiarlo exige redesplegar. Ver ADR-0081.
- **Smart Placement y observability** (`placement.mode = smart`, `observability.enabled = true` en los dos `wrangler*.jsonc`): el Worker encadena varias subpeticiones al backend (Alemania) y Cloudflare lo ejecuta cerca de él; comprobar con la cabecera `cf-placement` (p. ej. `remote-FRA`; tarda hasta 15 min tras el despliegue). Ver ADR-0081.
- `pnpm cf:build` avisa de que el middleware Node de Next 16 (`proxy.ts`) es «experimental» en OpenNext/Cloudflare: valida con `pnpm cf:preview` antes del primer despliegue.
- `initOpenNextCloudflareForDev()` solo se llama en `next dev`: en `next build` arrancaría `workerd` (binario glibc), que no existe en Alpine y rompe el build de la imagen.

## 4. Variables de entorno

Ver `infra/.env.example` (plantilla del `.env` de producción, que en el servidor es `/opt/aulasvirtuales-env/.env`; `deploy.sh` escribe `APP_VERSION` ahí). Obligatorias en producción: `DB_URL`, `DB_USER`, `DB_PASSWORD`, `DB_MIGRATION_URL`, `DB_MIGRATION_USER`, `DB_MIGRATION_PASSWORD`,
`APP_BASE_DOMAIN`, `APP_PLATFORM_HOSTS`, `AUTH_ISSUER`, `AUTH_JWT_PRIVATE_KEY_PEM`, **`INTERNAL_TOKEN`**, `S3_ENDPOINT` (URL pública), `S3_BUCKET`, `S3_ACCESS_KEY`,
`S3_SECRET_KEY`, `S3_PUBLIC_BASE_URL`, `PLATFORM_ADMIN_EMAIL`, `PLATFORM_ADMIN_PASSWORD` (solo primer arranque; después se cambia con `POST /api/auth/password/change`), `PROXY_TRUSTED_HOPS` (compose: 1; Cloud Run tras LB de Google: 2), `PROXY_TOKEN` (obligatoria en el compose; mismo valor que `BFF_PROXY_TOKEN` del frontend).
Portal superadmin (§6): `SETTINGS_MASTER_KEY` (clave maestra AES-GCM de los ajustes cifrados; guardar una copia fuera del servidor), `ADMIN_PROXY_TOKEN` (token del proceso `platform-app`; = `BFF_PROXY_TOKEN` del Worker del portal) y `PLATFORM_ADMIN_API_ENABLED_APP` (`false` cierra `/api/platform/**` en la app pública).
Frontend (§3): `BFF_PROXY_TOKEN` (= `PROXY_TOKEN`), `API_BASE_URL`, `APP_BASE_DOMAIN`, `STORAGE_ORIGINS` (= origen S3 que emite el backend).
Opcionales: `APP_SCHEDULING_ENABLED` (true; el perfil `platform` lo apaga), `BACKUP_TEMP_DIR` (espacio efímero de los respaldos, §7), `DB_POOL_SIZE` (8), `DB_POOL_CONNECTION_TIMEOUT_MS` (10000; §55), `APP_MEM_LIMIT` (6g), `ADMIN_MEM_LIMIT` (4g), `POSTGRES_MEM_LIMIT` (4g; §55), `SPRINGDOC_ENABLED` (false), `MAIL_LOG_BODY` (false en prod), `APP_REPLICAS` (2; réplicas de `app`, la aplica `deploy.sh` con `--scale`), `APP_VERSION` (la fija `deploy.sh`; obligatoria para Compose). Nunca en producción: `APP_RLS_GUARD=false`.
Los respaldos **no** leen este `.env` sino `/etc/default/aulasvirtuales-backup` (`AGE_RECIPIENT`, `AGE_RECIPIENT_CHECK`, `BACKUP_REMOTE`, `SECRETS_FILES`, `HC_*`; `infra/bin/README.md`).

## 5. Logs y observabilidad

En `prod` los logs salen en JSON por stdout (`logstash-logback-encoder`) con los campos `app` y `tenant` (MDC). Probes: `/actuator/health/liveness`
y `/actuator/health/readiness`; solo `health` e `info` están expuestos por actuator (`prometheus` no se expone aún: requeriría JWT y Caddy no lo publica). Los logs de los contenedores rotan solos (`json-file`, 50 MB × 5 por servicio). Estado del servidor, disco y edad del último respaldo: `infra/bin/status.sh` (§6.5.4); logs a mano en §6.5.4.

## 6. Portal superadmin separado

Decisión: ADR 0022 (`memory/decisions/0022-portal-superadmin-separado.md`). Spec: `docs/superpowers/specs/2026-10-07-portal-superadmin-diseno.md`; plan: `docs/superpowers/plans/2026-10-07-portal-superadmin.md`.

### 6.1 Estado final (desplegado el 2026-10-07)

- **Backend (CT 103, `/opt/aulasvirtuales`):** `infra/compose.prod.yml` levanta `app` ×2 (`api.aulasvirtuales.cloud`, público), `platform-app` ×1 (mismo jar, perfil `prod,platform`, `admin-api.aulasvirtuales.cloud`), `postgres:17` y `caddy:2` (HTTP-01). `app` tiene `/api/platform/**` y el login de plataforma desactivados con `PLATFORM_ADMIN_API_ENABLED_APP=false`.
- **Frontend:** un único bundle OpenNext (`pnpm cf:build`) con dos Workers que se distinguen por la variable de runtime `APP_MODE`: `aulasvirtuales-frontend` (`APP_MODE=public`, `ADMIN_URL=https://admin.aulasvirtuales.cloud`) y `aulasvirtuales-admin` (`APP_MODE=admin`, dominio personalizado `admin.aulasvirtuales.cloud` más la ruta específica `admin.aulasvirtuales.cloud/*`). Despliegue: `pnpm cf:deploy:public` y `pnpm cf:deploy:admin`.
- **Secretos del Worker admin** (`wrangler secret put ... -c wrangler.admin.jsonc`): `API_BASE_URL=https://admin-api.aulasvirtuales.cloud`, `BFF_PROXY_TOKEN` (= `ADMIN_PROXY_TOKEN` del servidor), `CF_ACCESS_CLIENT_ID` y `CF_ACCESS_CLIENT_SECRET` (service token `aulasvirtuales-admin-worker`).
- **`.env` del servidor** (`/opt/aulasvirtuales-env/.env`, fuera del clon, modo 600, root; antes `/opt/aulasvirtuales/infra/.env`): además de las variables de §4 contiene `ADMIN_PROXY_TOKEN`, `SETTINGS_MASTER_KEY` y `PLATFORM_ADMIN_API_ENABLED_APP`.
- `STORAGE_ORIGINS` (ambos Workers) = `https://9f2195939eccc3a8be1a44f6f3427f83.r2.cloudflarestorage.com https://s3.aulasvirtuales.cloud`.

### 6.2 DNS y rutas

| Registro | Destino |
|---|---|
| `api` | A `188.40.169.110`, solo DNS |
| `admin-api` | A `188.40.169.110`; nube gris para emitir el certificado, luego proxied (naranja) |
| `*` y apex | proxied, A `192.0.2.1` (ficticio; actúa el Worker) |

Rutas **sin Worker** (excluidas del comodín del Worker público): `api`, `s3`, `proxmox`, `gesadei`, `www`, `assets`, `adminriobamba`, `istriobamba`, `admin-api`. Toda ruta sin Worker se crea con la API de Cloudflare (`POST /zones/<zone>/workers/routes` con `{"pattern":"<host>/*"}` sin `script`).

**Un Worker con dominio propio dentro de una zona con ruta comodín necesita su ruta específica.** La ruta `*.aulasvirtuales.cloud/*` del Worker público gana al dominio personalizado de otro Worker; por eso `wrangler.admin.jsonc` declara también la ruta `admin.aulasvirtuales.cloud/*`.

### 6.3 Cloudflare Access (team `kiwikoders`)

1. **Service token** `aulasvirtuales-admin-worker` (Access, Service Auth, sin caducidad). El secreto se muestra una sola vez: pegarlo solo en el terminal propio, nunca en un chat.
2. App **«Portal superadmin»**: self-hosted en `admin.aulasvirtuales.cloud`, política *Allow* por correos del equipo.
3. App **«API portal superadmin»**: self-hosted en `admin-api.aulasvirtuales.cloud`. Políticas: (a) acción **Service Auth** con el service token (con *Allow* el Worker recibiría un 302 al login); (b) *Allow* por los mismos correos, para diagnóstico desde el navegador.
4. App **«ACME admin-api»**: `admin-api.aulasvirtuales.cloud`, ruta `/.well-known/acme-challenge/*`, acción *Bypass* para *Everyone*. Sin ella Caddy no puede renovar el certificado con Access delante.

El origen `admin-api` exige además la cabecera `Cf-Access-Jwt-Assertion` (Caddy solo comprueba su presencia, no valida el JWT: es defensa en profundidad; la protección real es Access más `ADMIN_PROXY_TOKEN`).

### 6.4 Certificado de `admin-api`

Crear el registro A con nube gris, esperar a que Caddy emita el certificado (con backoff creciente: pueden ser varios minutos si el DNS aún no existía) y comprobar:

```bash
curl -s -o /dev/null -w '%{http_code}\n' https://admin-api.aulasvirtuales.cloud/actuator/health/readiness
```

Con respuesta 200, activar la nube naranja (después de crear la app Bypass de ACME y la ruta sin Worker).

### 6.5 Desplegar o actualizar el backend (`deploy.sh <etiqueta>`)

> **Servidor desde 2026-12-09: OVH `pve-bhs`, `root@51.222.109.228`** (mismos CT: 103 backend, 117 base de datos). Donde este documento diga `94.130.223.29` (el Hetzner anterior), usa la IP de OVH. El host está en UTC.

El backend se despliega **por etiqueta** con `infra/bin/deploy.sh vX.Y.Z`. El servidor es un «puller»: `/opt/aulasvirtuales` es un **clon de solo lectura** del
repositorio (deploy key de GitHub sin permiso de escritura) y el `.env` vive **fuera** del clon, en `/opt/aulasvirtuales-env/.env` (modo 600, root). Un
`git checkout -f <etiqueta>` deja `compose.prod.yml`, `Caddyfile.api`, `infra/postgres/init-prod`, `infra/bin/*` y los `smoke-*.sh` exactamente como en esa etiqueta
y **retira** los archivos que ya no existen. Los procedimientos anteriores (`tar | ssh` más un bucle con `pgrep`) se retiraron: dejaban en el servidor archivos
viejos (dos incidentes, 2026-10-12 y 2026-11-04) y el `pgrep` se encontraba a sí mismo dentro de `bash -c`. Esta sección es el procedimiento genérico; los
runbooks de módulo (§7 en adelante) conservan solo lo específico de cada versión.

**1. Secretos nuevos (una vez por secreto).** Se generan en el servidor y no se muestran (`grep -q` evita pisar los existentes):

```bash
ssh root@94.130.223.29 'pct exec 103 -- bash -c "cd /opt/aulasvirtuales-env && umask 077 && grep -q ^ADMIN_PROXY_TOKEN= .env || printf \"ADMIN_PROXY_TOKEN=%s\n\" \"\$(openssl rand -hex 32)\" >> .env"'
```

Lo mismo para `SETTINGS_MASTER_KEY` (generador `openssl rand -base64 32`; sustituir en el comando anterior el nombre y el generador). La bandera es un literal, no un secreto:

```bash
ssh root@94.130.223.29 'pct exec 103 -- bash -c "cd /opt/aulasvirtuales-env && grep -q ^PLATFORM_ADMIN_API_ENABLED_APP= .env || echo PLATFORM_ADMIN_API_ENABLED_APP=true >> .env"'
```

Ningún comando imprime los valores. Guardar una copia de `SETTINGS_MASTER_KEY` **fuera del servidor** (gestor de contraseñas): sin ella los secretos guardados no se pueden descifrar y ningún respaldo de la base la recupera.

**2. Etiquetar** (en tu máquina, sobre el commit de `main` que se despliega; reglas de versión y de migraciones en `CONTRIBUTING.md`):

```bash
git tag -a vX.Y.Z -m "vX.Y.Z: resumen" && git push origin vX.Y.Z
```

Después, también en tu máquina, **publica la imagen del backend de esa etiqueta** en el registro (§6.5.1). El servidor la descarga de allí; ya no la compila:

```bash
make release TAG=vX.Y.Z
```

**3. Entrar al servidor dentro de `tmux`** (`apt install tmux` si falta). Una caída del SSH envía `SIGHUP` al script: antes del cambio de versión deshace lo que puede, pero **después del punto de no retorno nada se revierte solo y no se imprime ninguna ayuda**.

```bash
ssh -t root@94.130.223.29 pct enter 103
tmux new -A -s deploy
```

**4. Leer el plan (`--dry-run`: no ejecuta nada, ni red, ni Docker, ni bloqueo) y desplegar:**

```bash
/opt/aulasvirtuales/infra/bin/deploy.sh vX.Y.Z --dry-run
/opt/aulasvirtuales/infra/bin/deploy.sh vX.Y.Z
```

`deploy.sh <etiqueta> [--build | --image ARCHIVO.tar] [--yes] [--dry-run]` ejecuta, en este orden, y **cada paso aborta con un mensaje sin tocar el siguiente**. La imagen puede salir de tres sitios, excluyentes (`--build` y `--image` juntos son un error de uso):

| Origen | Cuándo | Qué hace |
| --- | --- | --- |
| registro (por defecto) | siempre | descarga `IMAGE_REGISTRY_REPO:<etiqueta>`, la comprueba y la reetiqueta como `aulasvirtuales/backend:<etiqueta>` |
| `--build` | emergencia: el registro no responde | compila en el servidor con `docker compose build app` |
| `--image ARCHIVO.tar` | emergencia: el servidor no llega al registro | `docker load -i` (§6.5.1) |

1. `git fetch --tags`, comprueba que la etiqueta existe y que sus migraciones están planas, y lee la versión de Flyway aplicada (si aún no hay tabla de Flyway, §6.12). **Solo en modo registro**, comprueba además, **antes del respaldo y sin tocar nada**, que `IMAGE_REGISTRY_REPO` está en el `.env` y que `<registro>:<etiqueta>` existe (`docker manifest inspect`). Si falta la variable (o no es válida), aborta y dice que se defina `IMAGE_REGISTRY_REPO` o se use `--build` / `--image`. Si la imagen no está publicada, o el servidor no ha iniciado sesión en el registro, aborta y dice que se publique con `make release TAG=<etiqueta>` en tu máquina o se use `--build` / `--image`; el mensaje termina con la última línea que escribió `docker manifest inspect` (`docker dijo: …`), que distingue «no publicada» de una sesión caducada, un fallo de DNS o de proxy. En los tres modos comprueba la arquitectura del servidor.
2. Lee la versión en marcha (`APP_VERSION` del `.env`) y toma el **respaldo `pre-deploy-<etiqueta>`** con `backup.sh` (cifrado y subido a R2), todavía con el árbol y el compose de la versión en marcha: el manifest anota esa versión, que es la de la base volcada. Si falla, **no se despliega nada** y el árbol no se ha tocado. `backup.sh` espera (hasta `BACKUP_LOCK_WAIT`, 3600 s) si hay un respaldo de cron en curso.
3. `git checkout -f <etiqueta>` (con `umask 022`: el `umask 077` del script no debe llegar a los archivos del clon).
4. Lista las migraciones pendientes que sean `-- compat: breaking`, no traigan cabecera o tengan un número no entero, y **pide confirmación** (`si`/`no`). `--yes` solo omite la pregunta si **no** hay ninguna de esas.
5. Obtiene la imagen `aulasvirtuales/backend:<etiqueta>`, todavía antes del punto de no retorno. En modo registro: `docker pull`, comprobación, reetiquetado con el nombre local y borrado del alias del registro (el compose y la limpieza semanal solo conocen `aulasvirtuales/backend`; si el borrado falla, solo avisa). La comprobación exige que la **arquitectura** de la imagen sea la del servidor (evita el `exec format error` después del punto de no retorno) y que la marca `cloud.aulasvirtuales.revision` sea el commit de la etiqueta: sin marca, o con otro commit, aborta. Es una marca **propia del proyecto** que pone `release.sh`: la OCI `org.opencontainers.image.revision` también se pone, pero no se comprueba, porque la imagen base podría traerla y la heredaría cualquier imagen hecha con `--build` o con el `.tar`. Con `--build`, compila y comprueba solo la arquitectura (se acaba de construir desde el árbol de la etiqueta). Con `--image`, carga el `.tar`, comprueba la arquitectura y el commit **si la imagen trae la marca** (las hechas con el procedimiento antiguo no la traen: avisa y sigue). `docker load` pisa el nombre que traiga el `.tar`, sea cual sea (también otra versión local, la que está en marcha o la de `.previous`), así que antes de cargar toma una foto de todas las etiquetas locales con su id (`docker images`); si la comprobación falla, devuelve a la etiqueta cargada la imagen que tenía antes (o la quita si no existía), dice cuál restauró o quitó, y aborta. En cualquier fallo de este paso el `.env` sigue en la versión anterior.
6. Escribe `APP_VERSION=<etiqueta>` en el `.env` (de forma atómica, modo 600): **punto de no retorno**. Solo entonces guarda la versión que estaba en marcha en `/opt/aulasvirtuales-env/.previous` (un despliegue abortado antes de este paso no pierde el destino del rollback), y solo si esa versión es una etiqueta git: en el primer despliegue es `latest`, que no lo es, y `.previous` se deja como estaba (§6.12, paso 5).
7. Arranca **una** réplica de `app` (aplica Flyway) y espera `readiness`; después escala a `APP_REPLICAS` (por defecto 2) con `platform-app` y espera que todo esté `healthy` (tope `WAIT_TIMEOUT`, 300 s). **Mientras dura el canario la API no responde:** `up --no-deps --scale app=1 app` retira de inmediato la segunda réplica, así que hasta que la JVM nueva esté lista (normalmente 1 a 2 minutos, más si aplica migraciones) no hay ninguna `app` atendiendo; no son «unos segundos». Además, `up -d` sin nombrar servicio recrea **cualquier** contenedor cuya definición cambió: el **primer despliegue**, y cualquier etiqueta que toque `caddy` en `compose.prod.yml` recrea ese contenedor (desde 2026-11-23 Postgres ya no está en el compose, §6.13, y no se reinicia; los datos y los certificados persisten en sus volúmenes). Hazlo en horario de poco uso y **no interrumpas** (`Ctrl-C`) el script pasado el punto de no retorno: la API ya está caída y lo correcto es esperar el resultado o seguir el comando de vuelta atrás que imprime.
8. **Humo de solo lectura:** readiness de `app` y `platform-app`, `jwks.json` y la readiness pública por Caddy (`https://api.<dominio>/actuator/health/readiness`). **No** ejecuta `infra/smoke.sh` (registra una institución `smoke-<epoch>` y dejaría datos de prueba en producción): el humo de cada módulo se lanza a mano (§6.7 y el runbook del módulo).
9. Recrea Caddy solo si `Caddyfile.api` cambió (compara su `sha256` con `/opt/aulasvirtuales-env/.caddyfile.sha256`; sustituye al viejo «recrear Caddy tras tocar el bind mount»).
10. Resumen: versión anterior y nueva, Flyway antes y después y el comando para volver atrás.

Hay un solo despliegue o rollback a la vez (bloqueo `/var/lock/aulasvirtuales-deploy.lock`). Tras un `kill -9` el bloqueo queda y el mensaje de error dice cómo borrarlo a mano, una vez que sepas que no corre ninguno.

Esperado: `infra-app-1`, `infra-app-2`, `infra-platform-app-1`, `infra-postgres-1`, `infra-caddy-1` sanos (`infra/bin/status.sh`). Si `platform-app` queda `unhealthy`: `docker logs infra-platform-app-1 | tail -50`. Los **Workers** no pasan por `deploy.sh`: después del backend, `make deploy-workers` desde tu máquina (§6.6).

#### 6.5.1 Publicar la imagen (`make release`)

La imagen del backend se construye **en tu máquina** y se sube a un registro (GHCR, paquete privado); el servidor solo la descarga. Esto sustituye al procedimiento manual con `.tar`, que queda más abajo como salida de emergencia.

**Requisitos (una vez):** `docker` con `buildx` (viene con Docker Desktop), el clon con la etiqueta ya subida a `origin` (§6.5, paso 2) y la sesión iniciada en el registro con un token personal con permiso de **escribir** paquetes (cómo se crea, en §6.5.5). El script no crea tokens, no ejecuta `docker login` y no imprime credenciales:

```bash
make release TAG=vX.Y.Z
```

Sin `TAG`, `make` imprime el uso y termina con código 2. `make release` llama a `infra/bin/release.sh` con `IMAGE_REGISTRY_REPO='$(REGISTRY_IMAGE)'` (etiqueta y registro van entre comillas). `REGISTRY_IMAGE` sale, por orden: de la línea de `make` (`REGISTRY_IMAGE=ghcr.io/cuenta/nombre`, para otra instalación o registro), de un `IMAGE_REGISTRY_REPO` exportado en tu terminal y, si no hay ninguno, del valor por defecto del `Makefile`, `ghcr.io/jpparedesm9/aulasvirtualesv2-backend`. Para ver qué ejecutaría sin ejecutarlo: `make -n release TAG=vX.Y.Z`. Para leer los pasos sin ejecutar nada (ni `git fetch`, ni Docker):

```bash
IMAGE_REGISTRY_REPO=ghcr.io/jpparedesm9/aulasvirtualesv2-backend infra/bin/release.sh vX.Y.Z --dry-run
```

`make release` pone `IMAGE_REGISTRY_REPO` solo (desde `REGISTRY_IMAGE`) y no tiene opción de `--dry-run`; la llamada directa a `release.sh` necesita la variable definida, también con `--dry-run`: sin ella dice «falta IMAGE_REGISTRY_REPO».

Qué hace, en orden (cada paso aborta sin tocar el siguiente):

1. Valida la etiqueta y `IMAGE_REGISTRY_REPO` (sin `:etiqueta`, en minúsculas, sin `-`, `/` ni `.` al principio y sin `//`; la validación no depende del idioma de la terminal) y comprueba que existen `git`, `docker` y `docker buildx`.
2. Hace `git fetch --tags origin` y exige que la etiqueta del clon y la de `origin` apunten **al mismo commit** (la del clon se resuelve siempre como `refs/tags/<etiqueta>`, nunca como rama u otra referencia del mismo nombre). Si el `fetch` falla solo avisa; la comparación con el commit que devuelve `origin` es la que manda. Si no coinciden, se niega e indica cómo resolverlo.
3. Si `docker manifest inspect <registro>:<etiqueta>` responde, la etiqueta ya está publicada y **se niega a pisarla**. Si falla (no existe, no hay sesión o no hay red) sigue adelante: desde fuera no se distinguen, y en los dos últimos casos el `push` fallará por sí solo.
4. Crea una copia limpia y desechable de la etiqueta (`git worktree add --detach`), que se borra al salir pase lo que pase: la imagen contiene exactamente ese árbol, no tu directorio de trabajo.
5. Construye con `docker buildx build --platform linux/amd64 --provenance=false --sbom=false` y las marcas `cloud.aulasvirtuales.revision` (el commit; la que comprueba el servidor), `org.opencontainers.image.revision` (el commit), `org.opencontainers.image.version` (la etiqueta) y, si el remoto `origin` es de GitHub, `org.opencontainers.image.source` (la URL https del repositorio, derivada de `origin`; con otro remoto la marca se omite). El CT 103 es x86_64 y una Mac con Apple Silicon construye `arm64` por defecto: por eso se fuerza la plataforma. En `backend/Dockerfile` la etapa de compilación usa `FROM --platform=$BUILDPLATFORM`, así Maven corre nativo y solo la etapa final es `amd64`. `--provenance=false --sbom=false` dejan un manifiesto simple, que cualquier versión de Docker del servidor sabe leer.
6. Comprueba que la imagen construida es `amd64`.
7. `docker push` e imprime el resumen (*digest*) y el comando de despliegue.

**La imagen va en capas.** `backend/Dockerfile` extrae el jar en sus capas de Spring Boot: las dependencias (~100 MB) en una capa y el código propio en otra (unos pocos MB). Con `project.build.outputTimestamp` fijo en `backend/pom.xml` y las fechas de los archivos extraídos fijadas, el mismo `pom.xml` produce siempre la misma capa de dependencias. Por eso, mientras no cambien las dependencias, `make release` sube y el servidor descarga solo la capa del código; el registro y el disco del servidor guardan las dependencias una sola vez. Una versión que cambia `pom.xml` vuelve a subir la capa entera.

Si hubo que publicar mal una etiqueta y de verdad hay que pisarla, `FORCE=1` lo permite:

```bash
make release TAG=vX.Y.Z FORCE=1
```

En el servidor, `deploy.sh vX.Y.Z` y `rollback.sh` solo descargan lo que ya está publicado. El primer `make release` tarda (descarga las dependencias de Maven); los siguientes aprovechan la caché de Docker.

**Salida de emergencia: sin registro (`--image`).** Si el servidor no llega al registro, o este no responde, se puede construir en tu máquina y copiar la imagen como `.tar`. `deploy.sh <etiqueta> --image archivo.tar` carga el archivo y, si la imagen cargada no se llama como la etiqueta, la renombra. Dos reglas, porque la imagen del `.tar` no viene del registro y su contenido solo se comprueba en parte (arquitectura siempre; commit solo si la imagen trae la marca `cloud.aulasvirtuales.revision`, que el procedimiento de abajo pone):

- **Se construye desde una copia limpia de la etiqueta, nunca desde tu árbol de trabajo.** `deploy.sh` hace `git checkout -f <etiqueta>` en el servidor y analiza las migraciones (`breaking`, confirmación) sobre el árbol de esa etiqueta: la imagen debe contener exactamente ese árbol, y tu directorio de trabajo puede tener cambios sin confirmar, otra rama o archivos sin seguimiento.
- **La imagen debe ser `linux/amd64`**: el CT 103 es x86_64 (`uname -m`) y una Mac con Apple Silicon construye `arm64` por defecto. `deploy.sh` ya lo comprueba **antes** del punto de no retorno y aborta, pero conviene no llegar ahí: se fuerza la plataforma y se comprueba antes de copiar.

```bash
(
set -euo pipefail
TAG=vX.Y.Z
W="${TMPDIR:-/tmp}/av-build-$TAG"
trap 'git worktree remove --force "$W" 2>/dev/null || true' EXIT

# (a) la etiqueta existe en tu clon y ya está en origin con el MISMO commit (es lo que verá el servidor con `git fetch --tags`)
git fetch --tags origin
LOCAL_SHA=$(git rev-parse --verify "refs/tags/$TAG^{commit}")
REMOTE_SHA=$(git ls-remote origin "refs/tags/$TAG" "refs/tags/$TAG^{}" | awk 'NR==1{c=$1} /\^\{\}$/{c=$1} END{print c}')
echo "local:  $LOCAL_SHA"; echo "origin: $REMOTE_SHA"
[ "$LOCAL_SHA" = "$REMOTE_SHA" ] || { echo "la etiqueta no está en origin con el mismo commit: no sigas"; exit 1; }

# (b) copia limpia y desechable de exactamente esa etiqueta; se construye desde ella (y se borra al salir)
git worktree add --detach "$W" "refs/tags/$TAG^{commit}"
# la marca de commit es la que comprueba deploy.sh --image (sin ella solo avisa y no comprueba el commit)
docker build --platform linux/amd64 --label "cloud.aulasvirtuales.revision=$LOCAL_SHA" -t "aulasvirtuales/backend:$TAG" "$W/backend"

# (c) arquitectura (debe ser amd64), empaquetado y copia
[ "$(docker image inspect --format '{{.Architecture}}' "aulasvirtuales/backend:$TAG")" = amd64 ] || { echo "la imagen no es amd64"; exit 1; }
docker save "aulasvirtuales/backend:$TAG" | gzip > "backend-$TAG.tar.gz"
scp "backend-$TAG.tar.gz" root@94.130.223.29:/root/
ssh root@94.130.223.29 "pct push 103 /root/backend-$TAG.tar.gz /root/backend-$TAG.tar.gz"
)
# dentro del CT, en tmux (docker load lee el .tar.gz directamente):
/opt/aulasvirtuales/infra/bin/deploy.sh vX.Y.Z --image /root/backend-vX.Y.Z.tar.gz
```

#### 6.5.2 Si algo falla

- **Antes del paso 6** (incluidas las comprobaciones de la imagen: registro, descarga, arquitectura y commit): el script se detiene con el motivo, devuelve el árbol de trabajo a la versión en marcha y no ha arrancado nada nuevo.
- **Después del paso 6:** **no hay rollback automático** (una migración aplicada no se deshace sola). El script imprime el comando de vuelta atrás; si lo mataron (SSH caído sin `tmux`) no imprime nada: mira `infra/bin/status.sh` y los logs (§6.5.4) y decide entre `rollback.sh` y `restore.sh`.

#### 6.5.3 Rollback (`rollback.sh [etiqueta]`)

```bash
/opt/aulasvirtuales/infra/bin/rollback.sh            # a la versión de /opt/aulasvirtuales-env/.previous
/opt/aulasvirtuales/infra/bin/rollback.sh vX.Y.Z     # a una etiqueta concreta
```

Vuelve **sin reconstruir**, con la imagen local `aulasvirtuales/backend:<etiqueta>` (la limpieza semanal conserva las tres últimas).
Si la imagen local **está**, no usa la red para la imagen, pero **la comprueba** antes del `git checkout` y de escribir `APP_VERSION`: arquitectura siempre, y commit solo si la imagen trae la marca `cloud.aulasvirtuales.revision` (las antiguas y las compiladas en el servidor no la traen y se aceptan con un aviso; una `org.opencontainers.image.revision` heredada de la imagen base no cuenta). Si no pasa, aborta y propone borrarla (`docker rmi`) y repetir, o `deploy.sh <etiqueta> --build` / `--image`.
Si la imagen local **falta** y `IMAGE_REGISTRY_REPO` está en el `.env`, comprueba que la variable es válida (si no, aborta sin descargar), la **descarga** del registro, la comprueba y la reetiqueta, también antes de tocar nada (aquí sí usa la red; necesita la sesión del servidor en el registro, §6.5.5); si la descarga falla o la imagen descargada no pasa la comprobación, aborta («no se pudo descargar o no pasó la comprobación»; el motivo exacto queda escrito justo encima) y propone `deploy.sh <etiqueta> --build` o `--image`. Si la imagen falta y la variable no está, el mensaje de siempre: `deploy.sh <etiqueta> --build`.
Necesita **las dos etiquetas en el clon local** (haz `git -C /opt/aulasvirtuales fetch --tags` antes: `rollback.sh` no hace `fetch`; si le falta la etiqueta destino, su mensaje da esa misma orden). Decide con el árbol de la **etiqueta destino**:
toma su migración más alta y examina las migraciones de la versión actual por encima de ella que **ya estén aplicadas**; si alguna es `breaking`, no trae cabecera o tiene
un número no entero, **se niega** e imprime el `restore.sh` con el respaldo `pre-deploy-<versión actual>` (restaurar descarta las escrituras posteriores a ese respaldo). Si Flyway no se puede
leer (postgres caído) decide con todas las migraciones de la versión actual por encima de la destino, que es lo más prudente.

#### 6.5.4 Estado, restauración y respaldos

- `infra/bin/status.sh`: versiones (`.env`, imágenes, `git describe`, Flyway), salud, disco, edad del último respaldo y `runc`. Sale con 1 y avisa a Healthchecks si `df /` supera el 75 %, hay más de 5 GB recuperables en `docker system df` o el último respaldo tiene más de 8 h. Corre solo cada día a las 07:00.
- **Respaldos** (automáticos, cifrados con `age` y fuera del servidor): `pg_dump -Fc` como `aulas` cada 6 h (minuto 17) a `/var/backups/aulasvirtuales` (1 copia local) y al bucket R2 `aulasvirtuales-backups` (Bucket Lock de 35 días y reglas de ciclo de vida que crea el operador en el panel; **la retención remota es por antigüedad**, no 14 + 8 + 6: una regla de prefijo `20` que borra dumps, manifests y `pre-deploy-*` a los N días, con **N ≥ 35** (si es menor, no borra nada), y otra de prefijo `secrets-` a los 180 días; ver `infra/bin/README.md`, paso 8. Una retención por tipo exigiría prefijos por directorio, pendiente), más un `pre-deploy-<etiqueta>` por despliegue y `secrets-<fecha>.tar.age` (`.env`, deploy key). No sustituyen a los respaldos nativos por institución de §7 ni al revés. **RPO 6 h, RTO objetivo < 1 h.** Cada domingo 03:30 `restore-check.sh` restaura el último dump en una base desechable y la compara con producción; si falla, Healthchecks avisa. Puesta en marcha, claves y custodia: `infra/bin/README.md`.
- **Restaurar** (la base `aulas` se **reemplaza**; la anterior queda como `aulas_old_<fecha>`, nada se borra):

  ```bash
  STOP_SERVICES=1 /opt/aulasvirtuales/infra/bin/restore.sh /var/backups/aulasvirtuales/<fecha>-pre-deploy-vX.Y.Z.dump.age --yes-database aulas
  # pega la clave privada del USUARIO (gestor de contraseñas) y termina con Ctrl-D, o usa AGE_IDENTITY_FILE=ruta
  # un dump que ya no esté en local se pasa por su nombre en el bucket, con BACKUP_REMOTE cargada:
  #   set -a; . /etc/default/aulasvirtuales-backup; set +a
  ```

  El script restaura primero en `aulas_restoring` y solo si sale bien cambia los nombres dentro de **una transacción** (`aulas` → `aulas_old_<fecha>`, con `ALLOW_CONNECTIONS false` durante el cambio). `STOP_SERVICES=1` para `app` y `platform-app` antes: úsalo siempre en una restauración real. Si falla, conserva `aulas_restoring` e imprime los comandos para terminar a mano; si lo matan en pleno cambio, reabre las conexiones con `ALTER DATABASE aulas WITH ALLOW_CONNECTIONS true;` (casos completos en `infra/bin/README.md`). Al terminar imprime `app_version` y `flyway_version` del dump: levanta esa etiqueta con `infra/bin/deploy.sh <app_version>`.
- **Comandos de Compose a mano** (diagnóstico, logs). Todo comando de `docker compose -f infra/compose.prod.yml` necesita `APP_VERSION`: `--env-file` la aporta desde el `.env` (sin ella Compose se niega a arrancar). Recrear `app` a mano exige `--scale app=2` (el valor de `APP_REPLICAS`): sin él queda **una** réplica.

  ```bash
  cd /opt/aulasvirtuales
  docker compose -f infra/compose.prod.yml --env-file /opt/aulasvirtuales-env/.env ps
  docker compose -f infra/compose.prod.yml --env-file /opt/aulasvirtuales-env/.env logs --since 30m app
  # recrear app tras cambiar una variable del .env (sin cambiar de versión):
  docker compose -f infra/compose.prod.yml --env-file /opt/aulasvirtuales-env/.env up -d --no-deps --force-recreate --scale app=2 app
  # y, si la variable también la lee platform-app:
  docker compose -f infra/compose.prod.yml --env-file /opt/aulasvirtuales-env/.env up -d --no-deps --force-recreate platform-app
  ```

  Compose lee por su cuenta `infra/.env` si existe y no se le pasa `--env-file`; en el servidor no debe quedar ninguno (§6.12).

**Caddy y `X-Forwarded-*`:** `Caddyfile.api` declara `servers { trusted_proxies static 0.0.0.0/0 ::/0 }`. Sin ello Caddy sobrescribe `X-Forwarded-Host/For/Proto` con los datos de la petición y el backend nunca ve el host real del tenant (síntoma: `There is no institution for host <host-de-la-api>`). Es seguro porque el backend solo acepta esas cabeceras con el `X-Proxy-Token` correcto (`TrustedProxyResolver`). Para probar el origen: `curl --resolve <host>:443:188.40.169.110` con el token.

#### 6.5.5 Puesta en marcha del registro (una vez)

**Estado de esta puesta en marcha: hecha el 2026-11-21 (noche, hora de Ecuador).** Ensayo real de compilación en la Mac del operador (`amd64`, Java 21, Spring arranca; dos versiones con código distinto comparten 12 de 13 capas). Tokens clásicos creados (`write:packages` en la Mac, `read:packages` en el servidor) y `docker login ghcr.io` en ambos. `IMAGE_REGISTRY_REPO=ghcr.io/jpparedesm9/aulasvirtualesv2-backend` en el `.env` de producción. Publicadas `v2.17.0` (en marcha; 225 MB comprimidos, resumen `sha256:48d21a39…`) y `v2.16.0` (la de `.previous`, `sha256:2ba109f5…`), ambas con la marca de commit correcta y `amd64`. Ensayo sin riesgo en el servidor (Docker 29.1.3): `manifest inspect` y `pull` de `v2.17.0` con el mismo resumen. Primer despliegue con los scripts nuevos: `v2.18.0`, 2026-11-22 02:15 UTC, correcto (compiló todavía en el servidor, paso 7). **Desde la versión siguiente, `deploy.sh` descarga del registro.** Los pasos siguen abajo para una instalación nueva.

**El cambio del `Dockerfile` (`FROM --platform=$BUILDPLATFORM`) se ejecuta por primera vez de verdad EN EL SERVIDOR**, en el primer despliegue de la versión que trae este cambio: ahí corre el `deploy.sh` antiguo (paso 7), que compila en el servidor con el `Dockerfile` nuevo. En el servidor `$BUILDPLATFORM` es `amd64` y la compilación debería ser la de siempre; el ensayo del 2026-11-21 en la Mac ya compiló y arrancó este `Dockerfile` (también la extracción en capas), pero nunca en el servidor. Si fallara, el `deploy.sh` antiguo aborta en el build, **antes del punto de no retorno**: el `.env` sigue en la versión anterior y no se ha arrancado nada nuevo. El ensayo del paso 1 lo adelanta en tu máquina, pero no lo sustituye.

**1. Ensayo real de compilación, antes de nada** (en tu máquina; no sube nada). Si Docker Desktop no resuelve Docker Hub, aparece aquí y no en mitad de un `make release`:

```bash
docker buildx build --platform linux/amd64 --provenance=false --sbom=false --load -t av-release-ensayo:local backend
```

```bash
docker image inspect --format '{{.Architecture}}' av-release-ensayo:local
```

Debe imprimir `amd64`.

```bash
docker run --rm --platform linux/amd64 --entrypoint java av-release-ensayo:local -version
```

Debe imprimir la versión 21 de Java. `java -version` no ejercita el jar: arranca además la imagen una vez, tal cual:

```bash
docker run --rm --platform linux/amd64 av-release-ensayo:local
```

Lo esperado es ver el arranque de Spring (las primeras líneas de su log) y que termine con un error de configuración: no hay base de datos ni variables. Eso ya demuestra que el jar carga en `amd64`. La señal mala sería un `exec format error`, o un fallo de la JVM antes de que aparezca el arranque de Spring.

```bash
docker rmi av-release-ensayo:local
```

**2. Crear los dos tokens en GitHub** (los crea el usuario; ningún script los crea ni los imprime). Hasta donde se sabe, el registro de contenedores solo admite tokens personales **clásicos**: confirmarlo al crearlos.

- Para tu máquina: permiso de **escribir** paquetes (`write:packages`; implica leer).
- Para el servidor: solo **lectura** de paquetes (`read:packages`).

El paquete queda **privado** (valor por defecto en una cuenta personal). La primera subida lo crea; si el remoto `origin` es de GitHub, la marca `org.opencontainers.image.source` lo enlaza con el repositorio (con otro remoto la marca no se pone y el paquete no queda enlazado).

**3. Iniciar sesión en el registro**, en tu máquina y en el servidor. El token se lee de la entrada estándar, nunca se escribe en la línea de comandos. En tu máquina (pega el token de escritura y termina con Ctrl-D):

```bash
docker login ghcr.io -u <tu-usuario-de-github> --password-stdin
```

En el servidor, como root dentro del CT 103 (token de lectura, de la misma forma):

```bash
docker login ghcr.io -u <tu-usuario-de-github> --password-stdin
```

La sesión del servidor queda en `/root/.docker/config.json` (modo 600). **No** entra en el respaldo de secretos: se regenera en un minuto.

**4. Añadir `IMAGE_REGISTRY_REPO` al `.env` de producción** (nombre del paquete sin etiqueta, en minúsculas; sin ella `deploy.sh` en modo registro aborta antes de tocar nada):

```bash
ssh root@94.130.223.29 'pct exec 103 -- bash -c "cd /opt/aulasvirtuales-env && grep -q ^IMAGE_REGISTRY_REPO= .env || echo IMAGE_REGISTRY_REPO=ghcr.io/jpparedesm9/aulasvirtualesv2-backend >> .env"'
```

El `grep -q` da por buena una línea `IMAGE_REGISTRY_REPO=` que ya existiera vacía y entonces no añade nada. Comprueba que quedó con valor (la variable no es secreta, se puede mostrar):

```bash
ssh root@94.130.223.29 'pct exec 103 -- grep ^IMAGE_REGISTRY_REPO= /opt/aulasvirtuales-env/.env'
```

Si imprime `IMAGE_REGISTRY_REPO=` sin valor, edita esa línea a mano en `/opt/aulasvirtuales-env/.env` y pon el nombre del paquete.

**5. Ensayo sin riesgo, antes de depender del registro.** Publica la versión que está en marcha (la de `APP_VERSION` en el `.env` del servidor):

```bash
make release TAG=vX.Y.Z
```

Después, en el servidor, a mano y **sin desplegar nada** (con la misma `vX.Y.Z`):

```bash
docker manifest inspect ghcr.io/jpparedesm9/aulasvirtualesv2-backend:vX.Y.Z
```

```bash
docker pull ghcr.io/jpparedesm9/aulasvirtualesv2-backend:vX.Y.Z
```

Esto confirma que las dos versiones de Docker se entienden y que los tokens sirven. Quita el alias descargado, para no dejar basura (la imagen del servidor se llama `aulasvirtuales/backend`):

```bash
docker rmi ghcr.io/jpparedesm9/aulasvirtualesv2-backend:vX.Y.Z
```

**6. Publicar también la versión anterior** (la de `/opt/aulasvirtuales-env/.previous`), con otro `make release TAG=<esa versión>`. Así `rollback.sh` podrá descargar la versión en marcha y la anterior cuando la limpieza semanal borre las locales. Con el `Dockerfile` antiguo esas dos compilaciones van bajo emulación (lentas; se espera que funcionen, pero no se ha probado).

**7. Qué esperar en los primeros despliegues.** `deploy.sh` se ejecuta desde el clon del servidor, que en ese momento está en la etiqueta **anterior**: corre el script antiguo, que compila en el servidor. Por tanto, **el primer despliegue de la versión que trae este cambio todavía compila en el servidor**, y es la primera vez que el `Dockerfile` nuevo compila de verdad (si falla, aborta antes del punto de no retorno: ver el aviso al principio de esta sección); el registro se usa a partir del despliegue siguiente. Esa imagen compilada en el servidor no lleva la marca `cloud.aulasvirtuales.revision`: un `rollback.sh` que vuelva a esa versión con la imagen local la acepta con un aviso (comprueba solo la arquitectura). Lo mismo pasa **tras un `rollback.sh` a una versión anterior a este cambio**: el árbol vuelve a tener los scripts antiguos y el despliegue siguiente vuelve a compilar. No es un fallo.

#### 6.5.6 Despliegue con GitHub Actions

**Estado: probado con dobles (`pct`, `tmux` y `ssh` falsos; `actionlint` 1.7.12) y ejecutado de verdad el 2026-11-22: el ensayo (ejecución nº 1, `v2.18.0`) y el primer despliegue real de `v2.18.1` por Actions (ejecución nº 2; ver «Primer despliegue real» abajo). Sigue sin verificar: un `rollback.sh`, la ruta del Worker SCORM más allá de que el job terminó bien, los permisos del token fuera de los cuatro Workers y el riesgo residual de GHCR.** Conserva el camino manual (§6.5 a §6.6) como emergencia. Diseño: `docs/superpowers/specs/2026-11-22-despliegue-con-github-actions-diseno.md` y, para la aprobación, `docs/superpowers/specs/2026-11-22-aprobacion-en-el-host-diseno.md`; decisión: ADR-0141 (con su enmienda del 2026-11-22).

**La aprobación es del host, no de GitHub.** El diseño original pedía *Required reviewers* en el Environment `production`. Comprobado el 2026-11-22 en la cuenta real (cuenta personal con GitHub Pro, repositorio privado): la página del Environment **no tiene** la sección *Deployment protection rules* ni *Required reviewers*, aunque Pro esté activo. La tarjeta del plan Pro dice «Required reviewers in private repos», pero se refiere a las revisiones de *pull requests*, no a los Environments. Por lo que se recuerda de la documentación de GitHub, la aprobación por Environment en repositorios privados exige GitHub Enterprise (**sin verificar** contra la documentación). Por eso la aprobación se movió al host: un `start` real solo arranca si el operador creó antes, en una sesión suya en el host, una aprobación vigente para esa etiqueta (ver «Aprobar un despliegue»). El Environment `production` se conserva solo para los secretos y la restricción de ramas y etiquetas (`main`, `v*`); **no tiene revisores**.

**Primer despliegue real (2026-11-22, hora de Ecuador).** El operador ejecutó `approve v2.18.1 120` en el host y empujó la etiqueta anotada `v2.18.1` (commit `4f174631` de `main`). El ruleset de etiquetas (creación restringida) y el de `main` (cambios solo por pull request) se saltaron con el rol de administrador del repositorio (GitHub imprimió «Bypassed rule violations»): el salto está verificado. Ejecución nº 2 (empuje de la etiqueta): `meta` 9 s; `image` 2 min 32 s (publicación real en GHCR); `backend` 1 min 34 s: versión en marcha v2.18.0 → v2.18.1, Flyway V64 → V64, copia previa `pre-deploy-v2.18.1` subida a R2, sin migraciones `breaking`, `docker pull` desde GHCR, `app` ×2 y `platform-app` sanos, humo de solo lectura correcto, Caddy sin recrear (`Caddyfile.api` sin cambios), marcador final `AV_DEPLOY_CI_EXIT=0` y la pista de rollback impresa; la aprobación se consumió (un solo uso). `workers` falló en el primer intento a los 3 min 9 s (ver el aviso del token de Cloudflare en el paso 4) y, tras corregir el token, «Re-run failed jobs» volvió a ejecutar **solo** `workers` y salió bien en 3 min 14 s; la ejecución completa terminó en Success en 3 min 21 s. Comprobaciones tras el despliegue: API *readiness* 200, `https://aulasvirtuales.cloud/` 200, admin 302 (redirección de Cloudflare Access), raíz de `media` y de SCORM 404 (esos Workers solo sirven sus rutas; esperado, no se comprobó más). **Sigue sin verificar:** un `rollback.sh`, el comportamiento de la ruta del Worker SCORM tras el reintento más allá de que el job terminó bien, los permisos del token fuera de estos cuatro Workers, y el riesgo residual de GHCR (el PAT en el Environment no está hecho).

**Alcance real de la aprobación.** La aprobación del host protege **solo el arranque del backend** (`deploy.sh`). **No impide** que quien tenga permiso de escritura en el repositorio empuje una etiqueta `v*` sobre un commit con el workflow editado (el Environment admite `v*` y `main`; corre el `release.yml` de ese commit y las comprobaciones de `meta` viven dentro de ese mismo archivo) o empuje a una `main` sin proteger, y así obtenga los secretos del Environment (`CLOUDFLARE_API_TOKEN`, `DEPLOY_SSH_KEY`) y despliegue Workers sin aprobación alguna. El objetivo (c) del diseño original **no** queda restaurado del todo solo con la aprobación del host. Por eso son **requisitos previos** (no decisiones opcionales), **antes de guardar los secretos** en el Environment (paso 3 bis): (1) un *ruleset* del repositorio de tipo *Tag* que restrinja la creación, la actualización y el borrado de etiquetas `v*` (salto solo para administradores del repositorio) y (2) protección de `main` (pull request obligatorio, sin empujes directos; salto solo para administradores si aceptas serlo como único mantenedor). Si eres el único colaborador, el riesgo hoy es teórico, pero no está cerrado. Alternativa explícita: no guardar `CLOUDFLARE_API_TOKEN` en GitHub y desplegar los Workers a mano con `make deploy-workers WORKERS="media scorm"`; en ese caso el job `workers` tendría que quitarse del workflow o dejarse solo en ensayo (esto se describe, **no** está hecho: el workflow no se ha cambiado).

**Qué hace.** Empujar una etiqueta `vX.Y.Z` (o lanzar el workflow a mano) ejecuta `.github/workflows/release.yml`, con cuatro jobs en cadena (cada fallo detiene los siguientes):

1. `meta`: valida que la etiqueta sea `vX.Y.Z`, que exista y que su commit sea ancestro de `origin/main`, y **que ese commit ya tenga una ejecución de la CI (`ci.yml`) terminada en verde** (`infra/ci/check-ci-green.sh`, §6.5.7). Sin CI verde (en rojo, en curso, ausente o si la API de GitHub falla) el workflow se detiene antes de construir la imagen; en un ensayo (`dry_run`) solo avisa.
2. `image`: `infra/bin/release.sh <etiqueta>` (de la etiqueta, que debe ser ≥ v2.18.0) publica la imagen en `ghcr.io/jpparedesm9/aulasvirtualesv2-backend` con el `GITHUB_TOKEN` (sustituye a `make release`).
3. `backend` (Environment `production`, sin revisores; **espera la aprobación del host**, hasta 20 min): `infra/ci/deploy-remote.sh <etiqueta>` entra por SSH al host, espera a que el operador ejecute `approve` en el host y sigue el despliegue hasta el final. Este job descarga el **commit del propio workflow** (`github.sha`), no la etiqueta, porque solo necesita `infra/ci/`; `image` y `workers` sí descargan la etiqueta.
4. `workers` (Environment `production`; sin aprobación propia: solo corre si `backend` terminó bien, es decir, si el operador aprobó en el host): equivale a `make deploy-workers WORKERS="media scorm"`: despliega siempre los cuatro Workers (frontend público y de administración, `media` y `scorm`), así que cada ejecución aprobada redespliega también `media` y `scorm` aunque no hayan cambiado (el `make` por defecto solo despliega los dos primeros). En un ensayo (`dry_run`) corre igual pero **sin** `CLOUDFLARE_API_TOKEN`: compila (`pnpm install --frozen-lockfile`, `pnpm cf:build`; en SCORM también `build:player`, las pruebas y `typecheck`) y sustituye cada despliegue por `pnpm exec wrangler deploy --dry-run`. **Ojo:** `workers` no tiene aprobación propia; que dependa de `backend` solo garantiza el orden en el flujo normal, no frena a quien edite el workflow en una etiqueta o rama sin proteger (ver «Alcance real de la aprobación»).

Con Actions **no** se ejecutan `make release` ni `make deploy-workers`: se etiqueta y se empuja (§6.5, paso 2) y se aprueba en el host.

**Cómo llega al servidor.** La llave SSH del workflow solo puede ejecutar `/usr/local/sbin/av-deploy-ci.sh` (orden forzada en `authorized_keys`, con `restrict`). Para la llave, el script acepta dos órdenes y nada más (cualquier otra sale con 2): `start vX.Y.Z [dry-run]` lanza, en el host, una sesión `tmux` desatendida llamada `av-deploy` (en su **propio servidor** `tmux -L av-deploy-ci -f /dev/null`: no comparte sesiones ni `~/.tmux.conf` con el tuyo) que ejecuta `pct exec 103 -- /opt/aulasvirtuales/infra/bin/deploy.sh <etiqueta> --yes` (con `--dry-run` en lugar de `--yes` si se pidió ensayo; la entrada estándar va cerrada) y escribe salida y una última línea `AV_DEPLOY_CI_EXIT=<código>` (marcador único: una línea `EXIT=` de la propia salida del deploy no cuenta) en `/var/lib/av-deploy-ci/<etiqueta>.log`; `poll vX.Y.Z <desplazamiento>` imprime los bytes del registro desde ese desplazamiento. **Aprobación:** un `start` real (no el ensayo) exige una aprobación vigente para la etiqueta (archivo `/var/lib/av-deploy-ci/approvals/<etiqueta>`, ver «Aprobar un despliegue»); sin ella sale con el código 6. **Guarda contra degradaciones:** después de la aprobación, un `start` real lee la `APP_VERSION` de `/opt/aulasvirtuales-env/.env` en el CT y, si es una `vX.Y.Z` y la etiqueta pedida es **anterior**, lo rechaza con el código 5 antes de tocar el registro o `tmux`. La misma etiqueta se permite (repetir un despliegue fallido); si la versión en marcha es `latest` (primer despliegue), está vacía, no se entiende o no se puede leer, la comprobación se omite. Volver atrás **sigue siendo manual** con `rollback.sh` (§6.5.3); el cliente avisa con ese mensaje. El despliegue **no depende de la conexión SSH**: si el runner o la red caen, el `tmux` del host sigue. `deploy-remote.sh` llama a `start` (y lo repite mientras responda 6, hasta `APPROVAL_WAIT_SECONDS`) y después a `poll` cada 10 s. **Modo de administración:** el mismo script, ejecutado a mano en una sesión del host con argumentos de línea de comandos y sin `SSH_ORIGINAL_COMMAND` definida, acepta solo `approve vX.Y.Z [minutos]`; cualquier otro argumento sale con 2. La llave de Actions no puede usarlo: su `command=` es fijo, no admite argumentos, y `sshd` define `SSH_ORIGINAL_COMMAND` siempre que el cliente envía una orden (aunque sea vacía), y entonces los argumentos se ignoran.

| Código de `av-deploy-ci.sh` | Significado |
| --- | --- |
| 0 | `start` lanzado, o `poll` con el despliegue aún en marcha |
| 1 | error interno (no se pudo crear `/var/lib/av-deploy-ci`, escribir el registro, crear la sesión `tmux` o leer el registro); el cliente trata cualquier código distinto de 0 en `start` como fallo, salvo el 6, que reintenta |
| 2 | orden o argumentos no válidos (también en modo de administración: solo se admite `approve vX.Y.Z [minutos]`) |
| 3 | ya hay un despliegue en marcha (sesión `av-deploy`); en `start`, no se inicia otro |
| 4 | `poll` sin registro para esa etiqueta |
| 5 | `start` real: la etiqueta es anterior a la versión en producción (guarda contra degradaciones; el rollback es manual) |
| 6 | `start` real: no hay aprobación vigente para esa etiqueta (falta, caducó o está mal formada); el mensaje trae el comando `approve` exacto. El ensayo (`dry-run`) nunca da 6 |
| 10 | `poll`: terminó con `AV_DEPLOY_CI_EXIT=0` |
| 11 | `poll`: terminó con otro código |
| 12 | `poll`: no hay `AV_DEPLOY_CI_EXIT=` y la sesión `tmux` ya no existe |

`deploy-remote.sh` sale con 0 solo si el despliegue terminó con `AV_DEPLOY_CI_EXIT=0`; con 1 en cualquier otro desenlace; con 2 si la etiqueta, el segundo argumento o `DEPLOY_SSH` no son válidos. Si el propio `start` se corta con `ssh` 255, avisa de que el despliegue **puede haberse iniciado** (revisa el host con `tmux -L av-deploy-ci ls` y `/var/lib/av-deploy-ci/<etiqueta>.log` antes de reintentar). Tolera hasta 5 fallos seguidos de `ssh` (código 255) al sondear y se rinde al sexto, y se rinde también a los `MAX_WAIT_SECONDS` (2700 s = 45 min); el job `backend` tiene además un tope de 90 min (20 de espera de la aprobación + 45 de despliegue + margen). **Espera de la aprobación:** solo el código 6 de `start` se reintenta (cada `POLL_SECONDS`, 10 s); los demás (3, 5, 1, 255) fallan al instante como antes. El mensaje del servidor, con el comando exacto, se muestra la primera vez y se repite como mucho cada `APPROVAL_NOTICE_SECONDS` (60 s; 0 = en cada intento). La espera acaba a `APPROVAL_WAIT_SECONDS` (1200 s = 20 min; entero positivo) de tiempo transcurrido o tras ese mismo número de intentos rechazados, lo que ocurra primero (el tope de intentos mantiene el bucle finito si `POLL_SECONDS=0`); entonces sale con 1 y un mensaje que dice que el despliegue **no se inició** y qué hacer.

**1. En el host (una vez, como root).** `av-deploy-ci.sh` se instala en el **host** Proxmox, no en el CT: el clon de `/opt/aulasvirtuales` vive dentro del CT 103. Cópialo desde tu clon (en la etiqueta que trae el workflow):

```bash
scp infra/ci/av-deploy-ci.sh root@94.130.223.29:/usr/local/sbin/av-deploy-ci.sh
ssh root@94.130.223.29 'chown root:root /usr/local/sbin/av-deploy-ci.sh && chmod 755 /usr/local/sbin/av-deploy-ci.sh && apt install -y tmux && install -d -m 700 /var/lib/av-deploy-ci'
```

Un cambio posterior en `infra/ci/av-deploy-ci.sh` **no llega solo** al host: hay que volver a copiarlo (ver el paso 1 bis). Las actualizaciones posteriores se copian a un nombre temporal y se mueven encima (`scp … /usr/local/sbin/av-deploy-ci.sh.nuevo && ssh root@host 'chown root:root … && chmod 755 … && mv /usr/local/sbin/av-deploy-ci.sh.nuevo /usr/local/sbin/av-deploy-ci.sh'`), para que un `bash` en marcha no lea un script a medio escribir; la **primera** reinstalación puede sobrescribir en el sitio porque todavía ninguna llave ni CI se conectan.

**1 bis. Reinstalar el script en el host (obligatorio: la copia instalada el 2026-11-22 es la versión anterior, sin `approve`).** Los pasos 1 a 3 se hicieron el 2026-11-22 con la versión sin aprobación en el host (la copia instalada tenía sha256 `34aea352…a87d`; **es la versión vieja**). Sin la versión nueva, el modo `approve` no existe y el flujo no tiene aprobación alguna. Desde tu clon, con la rama de este trabajo (o `main` ya fusionada):

```bash
scp infra/ci/av-deploy-ci.sh root@94.130.223.29:/usr/local/sbin/av-deploy-ci.sh
ssh root@94.130.223.29 'chown root:root /usr/local/sbin/av-deploy-ci.sh && chmod 755 /usr/local/sbin/av-deploy-ci.sh'
shasum -a 256 infra/ci/av-deploy-ci.sh
ssh root@94.130.223.29 'sha256sum /usr/local/sbin/av-deploy-ci.sh'
```

Los dos hashes deben ser idénticos y deben ser, para esta versión del script, `25b29e8c39f3f1069dc784eaa0636b0b6131d42498d608a22b88d9b5cccb60e2` (en el host es `sha256sum`; en macOS, `shasum -a 256`; si más adelante cambia `infra/ci/av-deploy-ci.sh`, este valor cambia con él). No hace falta tocar `authorized_keys` ni `/var/lib/av-deploy-ci`: el directorio de aprobaciones (`/var/lib/av-deploy-ci/approvals`, modo 700) lo crea `approve` la primera vez. Prueba el modo de administración sin riesgo: `ssh root@94.130.223.29 '/usr/local/sbin/av-deploy-ci.sh approve v0.0.0 1'` imprime `aprobada v0.0.0 hasta <fecha UTC>`; bórrala (`rm /var/lib/av-deploy-ci/approvals/v0.0.0`). Esto funciona porque tu llave no tiene `command=`: `sshd` solo define `SSH_ORIGINAL_COMMAND` cuando una orden forzada está en vigor, así que en tu sesión queda sin definir y el script entra en modo de administración. Es lo esperado, pero **no está comprobado en el host real**: si esa prueba respondiera «orden no válida», entra con una sesión interactiva (`ssh root@94.130.223.29`) y ejecuta `approve` allí.

**Comprobaciones de solo lectura del host, antes de que existan los secretos** (hazlas ahora): `ssh root@94.130.223.29 "sshd -T | grep -iE 'forcecommand|acceptenv|permituserenvironment'"` (debe salir `acceptenv LANG LC_*` solo y `permituserenvironment no`; `forcecommand` no debería salir salvo que lo hayas puesto tú) y `ssh root@94.130.223.29 "grep -n 'command=' /etc/pve/priv/authorized_keys"` (debe aparecer **solo** la línea `aulasvirtuales-actions`: si hay otra llave con orden forzada, no es la de este flujo). Son las mismas del paso 6, adelantadas porque no necesitan nada más.

**2. La llave de despliegue.** En tu máquina (sin frase de paso; vive solo como secreto de GitHub):

```bash
ssh-keygen -t ed25519 -N '' -C aulasvirtuales-actions -f ./deploy_key
```

Añade la **pública** (`deploy_key.pub`) al final de `/root/.ssh/authorized_keys` del host, en una sola línea, con este prefijo, y comprueba que no sirve para nada más:

```text
command="/usr/local/sbin/av-deploy-ci.sh",restrict ssh-ed25519 AAAA... aulasvirtuales-actions
```

```bash
ssh -i ./deploy_key -o IdentitiesOnly=yes root@94.130.223.29 ls
# esperado: «ERROR: orden no válida; se espera: start vX.Y.Z [dry-run] | poll vX.Y.Z <desplazamiento>» y código 2; nunca un listado
```

Guarda el contenido de `deploy_key` en el secreto y **borra los dos archivos** de tu disco. No se usa `from=` en el prefijo: los rangos de IP de GitHub son amplios y cambian; el control real es la orden forzada más la aprobación del host (ADR-0141, enmienda del 2026-11-22).

*En el host real (hecho el 2026-11-22):* la llave se generó, su mitad pública se añadió con ese prefijo y la prueba `ssh -i … ls` devolvió el código 2 con el mensaje esperado. **`/root/.ssh/authorized_keys` es allí un enlace simbólico a `/etc/pve/priv/authorized_keys`** (archivo del clúster de Proxmox): si la línea de `av-deploy-ci` desapareciera tras una operación de certificados o del clúster, vuelve a añadirla con el mismo `command=…,restrict`. Hay una copia en `/root/.ssh/authorized_keys.bak-actions`.

**3. `DEPLOY_SSH_KNOWN_HOSTS`: verifica la huella.** El workflow conecta con `StrictHostKeyChecking=yes`, así que este valor es lo que impide hablar con un impostor. No pegues a ciegas lo que devuelva `ssh-keyscan`:

```bash
ssh-keyscan -t ed25519 94.130.223.29 > known_hosts.nuevo
ssh-keygen -lf known_hosts.nuevo                                        # huella según la red
ssh root@94.130.223.29 'ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub'   # huella según el host
```

Las dos huellas `SHA256:...` deben ser idénticas (el 2026-11-22 la del host se verificó por tres vías y fue `SHA256:pTx12ltgxXAeQnxmxoKMJctFlcJDeJB85p/4z37a0gY`; vuelve a comprobarla tú antes de guardar el secreto); solo entonces guarda el contenido de `known_hosts.nuevo` en el secreto. Si todavía no tienes ninguna confianza previa en la llave del host (primera conexión, o el `ssh` de arriba pide aceptar una huella desconocida), **no** te fíes de ese `ssh`: lee la huella en la consola o la GUI de Proxmox (`proxmox.aulasvirtuales.cloud`; en el host, `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub`) y compárala con la de `ssh-keyscan`.

**3 bis. Requisitos previos a guardar los secretos (hazlos ANTES del paso 4).** La aprobación del host protege **solo el arranque del backend** (`deploy.sh`). **No impide** que quien tenga permiso de escritura en el repositorio empuje una etiqueta `v*` sobre un commit con el workflow editado (el Environment admite `v*` y `main`; corre el `release.yml` de ese commit y las comprobaciones de `meta` viven dentro de ese mismo archivo) o empuje a una `main` sin proteger, y así obtenga los secretos del Environment (`CLOUDFLARE_API_TOKEN`, `DEPLOY_SSH_KEY`) y despliegue Workers sin aprobación alguna. El objetivo (c) del diseño original **no** queda restaurado del todo solo con la aprobación del host. Mientras esos dos controles no existan, guardar `CLOUDFLARE_API_TOKEN` y `DEPLOY_SSH_KEY` en el Environment es **exponerlos** a cualquiera con escritura. Haz, en *Settings > Rules > Rulesets*: (1) un ruleset de tipo ***Tag*** sobre `v*` que restrinja crear, actualizar y borrar (*Bypass list*: solo administradores del repositorio); (2) protección de `main` (ruleset de rama o *Branch protection*: pull request obligatorio, sin empujes directos; *bypass* solo de administradores, si aceptas serlo como único mantenedor). **Confirma en la interfaz de GitHub que los rulesets de etiquetas están disponibles en un repositorio privado de una cuenta personal con Pro** (**sin verificar**; ya hubo una sorpresa con los revisores del Environment). **Si no lo están, detente antes de guardar `CLOUDFLARE_API_TOKEN`** y elige: o dejarlo fuera de GitHub y desplegar los Workers a mano con `make deploy-workers WORKERS="media scorm"` (entonces el job `workers` habría que quitarlo del workflow o dejarlo solo en ensayo; lo describo, no está cambiado), o aceptar el riesgo por escrito. Si eres el único colaborador, el riesgo hoy es teórico, pero no está cerrado.

**4. Environment y secretos.** En GitHub: *Settings > Environments > New environment* `production`. **Sin revisores:** la página del Environment no ofrece *Deployment protection rules* ni *Required reviewers* en este repositorio privado (cuenta personal con Pro; hallazgo del 2026-11-22, ver el inicio de esta sección), y la aprobación es la del host. *Hecho el 2026-11-22:* el Environment `production` existe con *Deployment branches and tags* limitado a la rama `main` y la etiqueta `v*` (hoy `v*` casa con 38 etiquetas existentes). **Pendiente, y solo después del paso 3 bis:** crear los secretos **en ese Environment** (solo los ven los jobs que lo usan, y solo desde `main` o una etiqueta `v*`, que es justo lo que el paso 3 bis protege):

| Secreto | Contenido |
| --- | --- |
| `DEPLOY_SSH_KEY` | la llave privada del paso 2 |
| `DEPLOY_SSH_KNOWN_HOSTS` | la línea de `ssh-keyscan` del paso 3 |
| `DEPLOY_SSH_HOST` | solo el nombre o la IP (`94.130.223.29`); el usuario es `root`, fijo en el workflow. Debe coincidir con el nombre que lleva `DEPLOY_SSH_KNOWN_HOSTS`; el workflow rechaza lo que no sea un nombre o una IP |
| `CLOUDFLARE_API_TOKEN` | token con permiso de editar Workers (el mismo que usa `make deploy-workers`), con **las dos zonas** `aulasvirtuales.cloud` y `kiwikoders.com` en *Zone Resources* |

**Zonas del token de Cloudflare (aprendido en el primer despliegue).** `scorm-worker/wrangler.jsonc` enruta `aulas-contenido.kiwikoders.com`, que está en la zona `kiwikoders.com`. Un token limitado solo a `aulasvirtuales.cloud` sube el script del Worker SCORM («Uploaded aulasvirtuales-scorm») pero **falla al actualizar su ruta**: `A request to the Cloudflare API (/zones/<id de la zona>/workers/routes) failed. No access to the specified resource.` Un `wrangler deploy` parcial así deja el script subido y la ruta sin actualizar. Arreglo: añadir la zona `kiwikoders.com` a *Zone Resources* del token (el valor del token no cambia) y pulsar «Re-run failed jobs». **Comprobación obligatoria:** para cada Worker, la zona de su ruta debe estar en el token: revisa `routes` en los cuatro `wrangler*.jsonc` antes de guardar el secreto.

Y el paquete de GHCR: *Packages > aulasvirtualesv2-backend > Package settings > Manage Actions access > Add repository*, con rol **Write**. Sin eso el `GITHUB_TOKEN` no puede escribir en un paquete creado con un token personal (**pendiente**, igual que los cuatro secretos y el ruleset de etiquetas `v*` del paso 3 bis). **Esto tiene un riesgo residual (ver el paso 5):** una vez concedido, cualquier workflow del repositorio, **de cualquier rama**, con `packages: write` puede sobrescribir las imágenes de release.

**5. Ajustes del Environment y límites (léelos antes del primer uso).**

- El Environment `production` tiene las *Deployment branches and tags* restringidas a `main` y `v*` (ya hecho el 2026-11-22; no lo quites). Un `workflow_dispatch` desde otra rama ejecuta el archivo del workflow de **esa** rama con los secretos de producción, y `meta` solo valida la etiqueta, no la rama desde la que se lanzó.
- Un ensayo (`workflow_dispatch` con `dry_run=true`) **no necesita aprobación del host**: el host solo la pide en un `start` real, y un ensayo no consume una aprobación que ya exista.
- Un despliegue real pide **una sola aprobación**, la del host para `backend`; `workers` corre solo si `backend` terminó bien. No hay aprobaciones de GitHub.
- El grupo de concurrencia `deploy` deja como máximo una ejecución en espera: una tercera ejecución en cola cancela a la segunda. Nunca cancela la que está en curso.
- **Variables de entorno de `av-deploy-ci.sh`.** El programa `tmux` se elige con `TMUX_BIN` (antes `TMUX`, que chocaba con la variable que el propio `tmux` define dentro de una sesión); `PCT`, `DEPLOY_SH`, `STATE_DIR`, `APPROVALS_DIR`, `TMUX_BIN` y otras se leen del entorno (así las pruebas usan dobles). En producción solo son seguras si `sshd` no deja a la llave fijar variables: ver la comprobación `sshd -T` del paso 6.
- **Lo que puede hacer quien tenga la llave.** `poll` de cualquier registro (sin aprobación), `start ... dry-run` (sin aprobación) y un `start` real de **cualquier etiqueta `vX.Y.Z` que exista** y no sea más antigua que la versión en marcha, **pero solo si el operador creó antes una aprobación vigente para esa etiqueta** en el host (la llave no puede crearla: ver el modo de administración). Sin aprobación, el `start` real sale con el código 6. No puede ejecutar nada más. Una aprobación es de **una etiqueta y un solo uso**: no autoriza otra etiqueta ni un segundo despliegue. Aun con aprobación, la llave podría desplegar una etiqueta existente aunque no esté en `main`; la guarda del código 5 impide solo volver atrás. La aprobación del host cubre también el caso de una **llave filtrada**, que la aprobación de GitHub nunca habría cubierto. Esto **no** cubre quien tenga escritura en el repositorio y edite el workflow (ver «Alcance real de la aprobación» y el paso 3 bis).
- **Riesgo residual de GHCR.** Con *Manage Actions access* en **Write**, cualquier workflow del repositorio que pida `packages: write` (uno nuevo, el de una rama o el de un PR del propio repo) puede sobrescribir una imagen `vX.Y.Z` ya publicada, y `backend` la desplegaría. El ruleset de etiquetas `v*` (creación, actualización y borrado) y la protección de `main` del paso 3 bis son **necesarios pero NO suficientes**: un workflow de **cualquier otra rama** con `packages: write` puede seguir sobrescribiendo `backend:vX.Y.Z` mientras el repositorio tenga *Write* sobre el paquete. **Solo cierra esto** la alternativa de no dar acceso al `GITHUB_TOKEN` y publicar con un PAT *fine-grained* con solo `write:packages`, guardado como secreto del Environment `production` (que solo ven `main` y `v*`), **combinada** con el ruleset y la protección. Además, **la aprobación nombra una etiqueta, no el digest de una imagen**, y `deploy.sh` descarga por etiqueta en el momento del despliegue: antes de aprobar, compara el digest que imprime el job `image` (o `docker buildx imagetools inspect ghcr.io/jpparedesm9/aulasvirtualesv2-backend:<etiqueta>`) con `docker manifest inspect ghcr.io/jpparedesm9/aulasvirtualesv2-backend:<etiqueta>` en el host. Mientras no se adopte el PAT, el riesgo está aceptado.
- **Etiquetas.** `v*` en la protección del Environment y en el ruleset es una regla de **etiquetas** (*Tag*), no de ramas. **Empuja una etiqueta cada vez:** GitHub no dispara los workflows de etiquetas cuando se empujan **más de tres** a la vez.
- Que `deploy-remote.sh` se rinda (tope de 45 min o el sexto fallo seguido de `ssh`) o que el job caduque **no detiene el despliegue en el servidor**. Míralo en el host: `tail -n 50 /var/lib/av-deploy-ci/<etiqueta>.log`, `tmux -L av-deploy-ci ls` (la sesión `av-deploy`; `tmux -L av-deploy-ci attach -t =av-deploy` para verla) e `infra/bin/status.sh` dentro del CT (§6.5.4). Un `start` con aprobación vigente, o un ensayo, mientras la sesión `av-deploy` existe da el código 3 (hay un solo despliegue a la vez en el host); sin aprobación, un `start` real responde 6 antes que 3; un `start` de una etiqueta ya desplegada reescribe su registro (también el de un ensayo).
- Un despliegue con migraciones pendientes `-- compat: breaking` (o sin cabecera) **aborta** en la pregunta de `deploy.sh`: la entrada estándar está cerrada, el registro acaba en `AV_DEPLOY_CI_EXIT=` distinto de 0 y el job falla (mensaje con la remisión a §6.5). Esos se despliegan **a mano** (§6.5, pasos 3 y 4), y después `make deploy-workers` (§6.6) porque `workers` no habrá corrido.
- `rollback.sh` sigue siendo manual (§6.5.3).
- **`image` sigue publicando sin aprobación.** Empujar `v*.*.*` publica la imagen en GHCR aunque nadie la apruebe después. Riesgo residual aceptado: puede quedar publicada una imagen que nadie despliega (publicar no despliega nada).
- **Orden de las comprobaciones del host** en un `start` real: primero la aprobación (6), luego la guarda de degradación (5) y luego «ya hay un despliegue» (3). Un `start` sin aprobación que además sería rechazado por 5 o 3 muestra el 6 primero. Los rechazos 5, 3 y 1 **no consumen** la aprobación; solo se borra cuando la sesión `tmux` ya existe.
- El script del CT que se ejecuta es el del clon en la etiqueta **en marcha**, no el de la nueva (§6.5.5, paso 7): el primer despliegue por Actions de una versión que cambie `deploy.sh` usa todavía el `deploy.sh` anterior.

**6. Primer ensayo y comprobaciones del host (antes de la primera etiqueta real).**

*El ensayo.* *Actions > Release > Run workflow* (`workflow_dispatch`) con `dry_run` activado (es el valor por defecto) y como `tag` **cualquier etiqueta ya existente ≥ v2.18.0 que esté en `main` y que NO sea la que está desplegada ahora** (un `start` de ensayo reescribe el registro de esa etiqueta; no pises el de la versión en marcha), lanzado **desde una rama que contenga `infra/ci/`** (esta rama antes de fusionarla, o `main` después). **No hace falta ninguna aprobación** (el host no la pide en un ensayo y no consume las que existan). Un ensayo no publica ni despliega nada, pero **sí compila**:

- `meta`: valida la etiqueta y su pertenencia a `main`.
- `image`: `release.sh <etiqueta> --dry-run` (de esa etiqueta); solo imprime su plan.
- `backend`: `infra/ci/deploy-remote.sh` **del commit de la rama desde la que lanzaste** recorre el camino real: SSH con la llave, la orden forzada, `start`, el sondeo y el seguimiento del registro, con `deploy.sh <etiqueta> --dry-run` en el CT (imprime su plan).
- `workers`: `pnpm install`, `pnpm cf:build` (primera compilación de OpenNext en CI), el reproductor, las pruebas y `typecheck` de SCORM, y `wrangler deploy --dry-run` de los cuatro Workers, sin el token de Cloudflare.

Comprueba que el registro del job muestra el plan y termina con «Despliegue de vX.Y.Z terminado correctamente.», y que en el host el registro `/var/lib/av-deploy-ci/<etiqueta>.log` termina en `AV_DEPLOY_CI_EXIT=0`.

*Lo que el ensayo NO comprueba.* `deploy.sh --dry-run` sale **antes** del bloqueo y de las comprobaciones previas, así que no se ejercita: el entorno de `pct exec` (variables, `PATH`), `git fetch`, `docker manifest inspect` de la imagen, `backup.sh`, la lectura con la entrada estándar cerrada ni que `tmux` sobreviva al cierre de la sesión SSH. Tampoco el despliegue de Cloudflare en sí (solo su compilación y `--dry-run`), ni la guarda del código 5 (solo actúa en un `start` real). Por eso, **antes de la primera etiqueta real, en el host (y en el CT)**:

1. `sshd -T | grep -iE 'acceptenv|permituserenvironment|permitrootlogin'`: debe salir `acceptenv LANG LC_*` (solo eso) y `permituserenvironment no`. Es lo que impide que quien tenga la llave fije `PCT`, `DEPLOY_SH`, `STATE_DIR`, `APPROVALS_DIR` o `TMUX_BIN` (con `APPROVALS_DIR` podría apuntar la comprobación a una aprobación que él mismo creó) y cambie el programa que se ejecuta. Si `AcceptEnv` es más ancho, ciérralo antes de seguir.
2. `loginctl show-user root -p KillUserProcesses` (con `yes`, systemd mataría los procesos de `root` al cerrar la sesión SSH y `tmux` no sobreviviría) y una sonda de que `tmux` sobrevive al cierre de SSH: `ssh root@host 'tmux -L av-deploy-ci -f /dev/null new-session -d -s probe "sleep 120"'`, desconecta, vuelve a entrar y ejecuta `tmux -L av-deploy-ci has-session -t =probe && echo vivo`; después `tmux -L av-deploy-ci kill-session -t =probe`.
3. `pct exec 103 -- env </dev/null`: el entorno que verá `deploy.sh` (con `PATH`, `HOME`, etc. razonables).
4. `pct exec 103 -- bash -c 'read -r a; echo rc=$?' </dev/null`: debe imprimir `rc=1` sin quedarse esperando (la entrada cerrada hace fallar las preguntas en lugar de colgarlas).
5. `pct exec 103 -- bash -c 'cd /opt/aulasvirtuales && git fetch --dry-run --tags && docker manifest inspect ghcr.io/jpparedesm9/aulasvirtualesv2-backend:<etiqueta actual> >/dev/null && echo ok' </dev/null`: debe terminar en `ok` (el CT llega a GitHub y a GHCR).
6. `tmux -L av-deploy-ci ls`: sin sesiones residuales (`no server running` es lo normal entre despliegues).
7. Compara el registro del host con lo que imprimió el job (mismo contenido, sin bytes repetidos ni perdidos); `cmp` si copias la salida del job a un archivo.
8. Confirma que la llave sigue rechazando otras órdenes: `ssh -i <llave> -o IdentitiesOnly=yes root@host ls` debe salir con el código 2 (si ya borraste la llave de tu disco, esa prueba es la del paso 2, hecha antes de borrarla).

*La primera etiqueta real.* **Aprueba antes de empujar** (ver «Aprobar un despliegue» más abajo). Hazla **fuera de la ventana de `vzdump`** (sábados y domingos, 02:00 hora de Ecuador), con **solo migraciones aditivas**, con la **consola del host abierta** y `make deploy-workers WORKERS="media scorm"` **a mano para lo que haga falta**, y vigila el job `workers`: es la primera vez que el CI compila y despliega los Workers. Todo esto son comprobaciones de primera ejecución para el operador: nada de ello se ha ejecutado todavía contra el host real.

**Avisos del ensayo.** (a) Un `workflow_dispatch` desde una rama que no es `main` ejecuta los scripts **de esa rama** con los secretos de producción: restringe antes el Environment `production` (*Deployment branches and tags*, paso 5) y añade a la lista solo la rama desde la que ensayes, y quítala después. (b) **Empujar una etiqueta `v*.*.*` nueva no es un ensayo:** dispara el flujo real; `image` publica en GHCR **sin aprobación** y `backend` queda esperando hasta 20 min a que apruebes en el host. Empuja solo una etiqueta a la vez.

**7. Desplegar y seguir un fallo.** `git tag -a vX.Y.Z -m "..." && git push origin vX.Y.Z` (sobre un commit de `main`; una etiqueta cada vez), **con la aprobación del host creada antes o durante la espera** (ver abajo). El registro de `deploy.sh` se imprime en el job a medida que llega. Si falla: `AV_DEPLOY_CI_EXIT≠0` es el código de `deploy.sh`; sigue §6.5.2 (antes del punto de no retorno no se tocó nada; después no hay rollback automático: `status.sh`, los logs y `rollback.sh` o `restore.sh`). Si el fallo fue del propio runner o de `ssh`, el `tmux` del host puede seguir: revisa el registro del host antes de volver a lanzar nada. Tres desenlaces y qué hacer:

- **El cliente se rindió o caducó el tiempo** (el job falló con «puede seguir en marcha»): lee el registro del host. Si termina en `AV_DEPLOY_CI_EXIT=0`, el backend quedó desplegado pero `workers` **nunca corrió**: ejecuta `make deploy-workers WORKERS="media scorm"` a mano (§6.6). Si sigue en marcha, espera; si terminó con otro código, es un fallo de `deploy.sh` (arriba).
- **«Re-run failed jobs»** vuelve a lanzar solo los jobs que fallaron y los que dependen de ellos. Verificado el 2026-11-22: tras un fallo de `workers` (token sin la zona de la ruta de SCORM), volvió a ejecutar **solo** `workers` y `backend` no se repitió, así que no hizo falta otra aprobación. Si falla `backend`, vuelve a lanzar `backend` (y `workers` después): es un **segundo despliegue completo de la misma etiqueta** (nueva copia de seguridad y nuevo canario) y **pide una aprobación nueva**, porque la anterior se consumió al arrancar. Hazlo solo si el primero no llegó al punto de no retorno o si quieres repetirlo de verdad.
- **Se agotó la espera de la aprobación** (el job falló con «el despliegue de vX.Y.Z no se inició»): no hay nada que detener en el servidor. Aprueba (`approve vX.Y.Z`) y pulsa «Re-run failed jobs».
- **«Re-run all jobs»**, o un `workflow_dispatch` con una etiqueta ya publicada, **falla en `image`**: `release.sh` se niega a sobrescribir una imagen existente y el CI no usa `--force`. Para repetir solo el despliegue, usa «Re-run failed jobs» cuando fallen `backend` o `workers`, o el camino manual.

**8. Emergencia.** El camino manual (§6.5, `--build` e `--image` de §6.5.1, `make release`, `make deploy-workers`) sigue valiendo tal cual si GitHub, el runner o la llave fallan. Para retirar el acceso de Actions basta quitar la línea de `/root/.ssh/authorized_keys` (recuerda que en el host es un enlace a `/etc/pve/priv/authorized_keys`). Para anular una aprobación pendiente, borra el archivo: `rm /var/lib/av-deploy-ci/approvals/<etiqueta>`.

**Aprobar un despliegue.** Desde tu máquina, por `ssh` con tu propia llave (no la de Actions):

```bash
ssh root@94.130.223.29 '/usr/local/sbin/av-deploy-ci.sh approve vX.Y.Z [minutos]'
# esperado: aprobada vX.Y.Z hasta 2026-…T…Z  (hora UTC)
```

- **Antes de empujar la etiqueta (recomendado)**: usa `approve vX.Y.Z 120`, porque el job `image` puede tardar más de 60 min con la cola (la aprobación caduca mientras `image` compila). O **después**, cuando el job `backend` imprima el mensaje del 6: espera hasta 20 min (`APPROVAL_WAIT_SECONDS`=1200), reintenta cada 10 s e imprime en su registro el comando exacto que falta.
- Caduca a los **60 min** por defecto; `minutos` es un entero de 1 a 240. **Un solo uso:** se borra cuando el despliegue arranca (cuando la sesión `tmux` ya existe); un rechazo por 5, 3 o 1 (o un `ssh` 255 anterior al host) no la consume: **sigue vigente, y reutilizable, hasta que caduque**; si no vas a reintentar, bórrala con `rm /var/lib/av-deploy-ci/approvals/<etiqueta>`. Es por etiqueta: aprobar `v2.30.0` no sirve para `v2.30.1`.
- Vive en `/var/lib/av-deploy-ci/approvals/<etiqueta>` (directorio 700, archivo 600, una línea con la caducidad en segundos Unix). Argumentos no válidos salen con 2.
- Si se agota la espera: el job falla diciendo que el despliegue **no se inició**; aprueba y usa «Re-run failed jobs» (una aprobación nueva por cada reintento de `backend`).
- Un ensayo (`dry_run`) no la necesita ni la consume.

#### 6.5.7 Pruebas automáticas (CI) antes de etiquetar

`.github/workflows/ci.yml` corre las pruebas en cada *push* a `main` y en cada *pull request* (y a mano: Actions > CI > Run workflow, que ejecuta todo sin filtros). `release.yml` **no** repite las pruebas: una etiqueta `vX.Y.Z` debe ir sobre un commit cuya CI ya salió en verde, y su job `meta` lo **comprueba** con `infra/ci/check-ci-green.sh` (consulta la API de GitHub por las ejecuciones de `ci.yml` sobre el commit de la etiqueta y exige una en `success`). Si la CI está en curso, en rojo o no existe, la etiqueta no despliega nada (error antes de `image`); en un ensayo (`dry_run`, valor por defecto) solo imprime un aviso para poder ensayar con etiquetas antiguas sin CI. Si la API de GitHub falla, la comprobación **falla cerrada** (relanza el job). Para etiquetar un commit al que nunca se le corrió la CI: Actions > CI > *Run workflow* sobre `main` (corre todo) y espera el verde.

| Job | Qué corre | Cuándo corre |
| --- | --- | --- |
| `backend` | `./mvnw -B verify` en `backend/` (Java 21, Testcontainers con el Docker del runner) | cambia `backend/` |
| `frontend` | `pnpm lint`, `pnpm typecheck`, `pnpm test` en `frontend/` (Node 24, pnpm 9.15.0) | cambia `frontend/` o `scorm-worker/player/protocol.ts` |
| `scorm` | `pnpm typecheck` y `pnpm test` en `scorm-worker/` | cambia `scorm-worker/` o `frontend/src/lib/scorm/protocol.ts` |
| `infra` | `actionlint` sobre los workflows y las pruebas de shell (`av-deploy-ci_test.sh`, `deploy_test.sh`, `release_test.sh`) | cambia `infra/` o `.github/` |
| `ci-ok` | resultado agregado: falla si algún job falló; uno omitido cuenta como pasado | siempre |

- **Filtros por carpeta:** el job `changes` compara con `git diff` (base del PR, o el commit anterior del *push*); un cambio solo de frontend no ejecuta Maven. Sin base utilizable (ejecución manual, *force push*) corre todo. Editar `ci.yml` también lo corre todo. `protocol.ts` del frontend y del Worker de SCORM deben ser idénticos byte a byte, por eso cada lado dispara al otro.
- **Caché:** Maven (`actions/setup-java`, por `backend/pom.xml`) y pnpm (`actions/setup-node`, por cada `pnpm-lock.yaml`).
- **Seguridad:** acciones fijadas por SHA con `# vX.Y.Z`, `contents: read` por job, sin secretos y sin `${{ }}` de valores no confiables dentro de `run:`. `actionlint` va fijado por *digest* de la imagen.
- **Sin e2e ni suite móvil:** Playwright y `make e2e-mobile` quedan fuera de la CI por defecto; se ejecutan a mano **antes de una versión** (con el backend de desarrollo en marcha).
- **Antes de etiquetar:** abre la última ejecución de CI sobre el commit de `main` que vas a etiquetar y comprueba que `CI en verde` esté en verde (si no, `meta` rechazará la etiqueta). Consumo: el *job* de backend es el más lento (decenas de minutos) y el plan Pro da 3.000 minutos al mes de Actions; los filtros existen para no gastarlos en cambios que no lo necesitan.
- **Flujo por defecto (2026-11-23):** se trabaja directo a `main`, así que la CI corre una vez, sobre `main`; `CI en verde` **no** se exige en el ruleset (ADR 0143 en `memory/decisions/`). Si algún día se vuelve a trabajar por PR, se activa así:
  - **Exigirla en `main`:** *Settings > Rules > Rulesets* > ruleset de `main` > activar *Require status checks to pass* y añadir **`CI en verde`** (el nombre del job `ci-ok`). Como los jobs filtrados se omiten, solo `ci-ok` sirve como requisito (un job de carpeta omitido nunca informa su propio estado). **No** actives «Require branches to be up to date»: con un backend de 28 a 40 min obligaría a repetir la CI sin necesidad. El salto de administrador se conserva para urgencias. Nota: `CI en verde` solo aparece en la lista de comprobaciones después de haberse ejecutado al menos una vez (ya ocurrió en la CI nº 10).
- **Pruebas que eran inestables** y por qué ya no lo son (causa real: el planificador de Spring encendido en las pruebas): ADR 0142 (`memory/decisions/0142-ci-de-pruebas-en-github-actions.md`).

### 6.6 Desplegar los Workers

Desde tu máquina, **después** del backend, `make deploy-workers` (con `WORKERS=media` añade el Worker de vídeo; pide confirmación, `YES=1` la omite): fija Node 24, `CLOUDFLARE_ACCOUNT_ID`, `pnpm cf:build` y los dos `cf:deploy`. Los secretos de los Workers ya viven en Cloudflare y no se tocan. Los pasos manuales de la primera vez:

```bash
cd frontend && pnpm cf:build
printf 'https://admin-api.aulasvirtuales.cloud' | npx wrangler secret put API_BASE_URL -c wrangler.admin.jsonc
```

`BFF_PROXY_TOKEN` se toma del `.env` del servidor (`ADMIN_PROXY_TOKEN`) por tubería, sin mostrarlo (desde `frontend/`, con Node 24 y `CLOUDFLARE_ACCOUNT_ID` exportado):

```bash
ssh root@94.130.223.29 "pct exec 103 -- grep '^ADMIN_PROXY_TOKEN=' /opt/aulasvirtuales-env/.env" | cut -d= -f2- | tr -d '\r\n' | npx wrangler secret put BFF_PROXY_TOKEN -c wrangler.admin.jsonc
```

`CF_ACCESS_CLIENT_ID` / `CF_ACCESS_CLIENT_SECRET` los introduce el operador en su terminal:

```bash
npx wrangler secret put CF_ACCESS_CLIENT_ID -c wrangler.admin.jsonc
```

```bash
npx wrangler secret put CF_ACCESS_CLIENT_SECRET -c wrangler.admin.jsonc
```

```bash
pnpm cf:deploy:admin
```

```bash
pnpm cf:deploy:public
```

Notas: `CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83` debe estar exportado. El token OAuth de wrangler caduca (`npx wrangler whoami` lo refresca) y no tiene alcance de DNS: los registros DNS se crean en el panel.

### 6.7 Verificación

```bash
API=https://api.aulasvirtuales.cloud ADMIN_API=https://admin-api.aulasvirtuales.cloud ./infra/smoke-admin.sh
```

Tras el corte se ejecuta con `PROXY_TOKEN` (del `.env`) y `EXPECT_PLATFORM_CLOSED=1`; debe terminar en `OK` («login de plataforma cerrado en la app pública»). Además: `https://aulasvirtuales.cloud/console/tenants` y `/login` del apex dan 404, `https://aulasvirtuales.cloud/` da 200, `https://admin.aulasvirtuales.cloud/` redirige a Access (302), y los hosts sin Worker (`gesadei`, `istriobamba`, `www`, `proxmox`) siguen igual.

Diagnóstico: si el portal muestra «No hay conexión con el servidor», el BFF está reenviando al navegador un 302 de Access (la política del service token no es *Service Auth*). Se ve con `wrangler tail aulasvirtuales-admin --format json` (status 302 en `/bff/auth/login`).

### 6.8 Almacenamiento (R2) desde el portal

1. En Cloudflare → R2: bucket `aulasvirtualescloud`, región `auto`. **El dominio personalizado `s3.aulasvirtuales.cloud` ya no se conecta al bucket** desde la fase 1 de §59 (59.9 paso 3): lo sirve el Worker `aulasvirtuales-media` y la URL pública de objetos sigue siendo `<base>/<clave>`, sin prefijo de bucket. (Hasta esa fase, en producción el dominio sigue conectado al bucket.)
2. R2 → *Manage API tokens* → token *Object Read & Write* limitado al bucket; da *Access Key ID* y *Secret Access Key*. Un token genérico de «Mi perfil → API Tokens» (prefijo `cfut_`) **no** sirve como credencial S3. Nunca pegar tokens en un chat; si ocurre, revocarlos.
3. Portal → Almacenamiento: endpoint `https://<account-id>.r2.cloudflarestorage.com`, región, bucket, URL pública, access key y secret key → **Probar conexión** → **Guardar** → **Preparar bucket (CORS)**. Las claves quedan cifradas en `platform_setting` (AES-GCM con `SETTINGS_MASTER_KEY`).
4. `app` recarga el cliente S3 en caliente (caché de ajustes de hasta 30 s) sin reiniciar; en el log aparece «Bucket aulasvirtualescloud preparado».

Notas:

- R2 no implementa `GetBucketPolicy`/`PutBucketPolicy` (501) y OVHcloud tampoco en las regiones normales: `BucketInitializer` trata cualquier rechazo del proveedor (salvo 429, 500, 502, 503 y 504, que se reintentan) como «sin políticas», lo registra en una línea y deja de reintentar; las lecturas públicas van por `aulasvirtuales-media` en `s3.<dominio>` (§59).
- Para cambiar de proveedor sigue el runbook de §59: además del portal hay un secreto `STORAGE_S3` en cada Worker.
- **Limitación:** `STORAGE_ORIGINS` (CSP de los Workers) sigue siendo estático. Si el portal cambia el endpoint o el dominio público, hay que copiar el valor de «Configuración del Worker público», actualizar `wrangler.jsonc` / `wrangler.admin.jsonc` y redesplegar ambos Workers. Lo dinámico está en el backlog.
- Sin endpoint no hay almacenamiento: con `S3_ENDPOINT` vacío en el entorno y sin endpoint en el portal, la app responde `STORAGE_NOT_CONFIGURED` aunque haya claves guardadas (vaciar el endpoint en el portal desconecta el almacenamiento; nunca se cae al endpoint por defecto de AWS). Para S3 de AWS, también con IAM, hay que fijar `S3_ENDPOINT=https://s3.<región>.amazonaws.com`.
- `BucketInitializer` no se reinicia al cambiar de bucket desde el portal: tras cambiar de bucket, reiniciar `app` (o prepararlo desde el portal).
- `app.storage.bucket-init.retry` (por defecto `true`): reintento en segundo plano de `BucketInitializer` tras un primer intento fallido o mientras el almacenamiento está sin configurar. Va en su propio hilo, así que `app.scheduling.enabled=false` no lo apaga; el perfil de pruebas lo pone a `false`. En producción no se toca.

### 6.9 Orden de corte y rollback

Orden (solo con el portal verificado):

1. Backend nuevo (`app`, `platform-app`) levantado y migrado (V8), con `PLATFORM_ADMIN_API_ENABLED_APP=true`.
2. DNS, certificado y ruta sin Worker de `admin-api`; apps de Access; Worker `aulasvirtuales-admin` desplegado; `smoke-admin.sh` en OK; acceso al portal y configuración de R2 comprobados.
3. `STORAGE_ORIGINS` actualizado en ambos `wrangler*.jsonc`.
4. Cerrar la app pública:

```bash
ssh root@94.130.223.29 "pct exec 103 -- bash -c \"sed -i 's/^PLATFORM_ADMIN_API_ENABLED_APP=.*/PLATFORM_ADMIN_API_ENABLED_APP=false/' /opt/aulasvirtuales-env/.env && cd /opt/aulasvirtuales && docker compose -f infra/compose.prod.yml --env-file /opt/aulasvirtuales-env/.env up -d --no-deps --scale app=2 app\""
```

5. Redesplegar el Worker público (`pnpm cf:build && pnpm cf:deploy:public`) y ejecutar el smoke con `EXPECT_PLATFORM_CLOSED=1`.

Rollback de este corte (no de una versión: para eso `rollback.sh`, §6.5.3): poner `PLATFORM_ADMIN_API_ENABLED_APP=true` en el `.env` y recrear `app` (con `--scale app=2`: sin él quedaría una sola réplica):

```bash
ssh root@94.130.223.29 "pct exec 103 -- bash -c \"sed -i 's/^PLATFORM_ADMIN_API_ENABLED_APP=.*/PLATFORM_ADMIN_API_ENABLED_APP=true/' /opt/aulasvirtuales-env/.env && cd /opt/aulasvirtuales && docker compose -f infra/compose.prod.yml --env-file /opt/aulasvirtuales-env/.env up -d --no-deps --scale app=2 app\""
```

Después redesplegar el Worker público con `APP_MODE` quitado de `vars` (modo `all`).

### 6.10 Rotación de la clave maestra

Cambiar `SETTINGS_MASTER_KEY` en el `.env` (y actualizar su copia en el gestor de contraseñas), recrear `app` (`--scale app=2`, §6.5.4) y `platform-app` y **re-introducir `access_key` y `secret_key` en el portal** (Almacenamiento). Mientras no se reintroduzcan, los secretos indescifrables se omiten (se usa el entorno) y las páginas de los tenants no se caen. No hay re-cifrado automático ni UI de rotación todavía. **Los perfiles de facturación guardados** (`billing_profile`, §57) también quedan ilegibles: aparecen como «No se pueden leer» y se pueden borrar, o se borran sus filas como parte de la rotación (§57.4).

### 6.11 Recursos del CT 103

Dos procesos Java más Postgres e imágenes en un disco de 20 GB: vigilar disco y memoria (`docker system df`). Ampliar el disco (a 60 GB, `pct resize 103 rootfs +40G`) y añadir el CT 103 a los respaldos `vzdump` semanales están pendientes (acciones del usuario, §6.12). `infra/bin/status.sh` avisa con `df /` por encima del 75 % o más de 5 GB recuperables en `docker system df`; la tarea de los domingos conserva las tres últimas imágenes `aulasvirtuales/backend` (son el rollback sin reconstruir).

### 6.12 Primera puesta en marcha de los scripts (transición del servidor actual)

Solo se hace **una vez**, la ejecuta el operador y no se ha probado contra el servidor real (nada de `infra/bin/` se ha ejecutado aún en el CT 103, ni contra R2 ni contra Healthchecks). Hoy `/opt/aulasvirtuales` es una copia subida por `tar` que contiene `infra/docker-compose.api.yml` (el compose **anterior a la migración**, hoy renombrado `compose.prod.yml`; es el único sitio de este documento donde se nombra) y `infra/.env`; la imagen en marcha es `aulasvirtuales/backend:latest`, construida en el CT.

El orden evita que un comando dependa de algo que se crea después: **primero** el directorio de entorno, la deploy key y el clon en su sitio definitivo; **después** los respaldos, que así se configuran una sola vez, sin rutas provisionales que haya que deshacer. Mover el directorio no para los contenedores.

**Antes (acciones del usuario):** copiar `SETTINGS_MASTER_KEY` y la clave privada de `age` al gestor de contraseñas; ampliar el disco del CT (`pct resize 103 rootfs +40G`); añadir el CT 103 al `vzdump` semanal del host; crear el bucket R2 `aulasvirtuales-backups` (Bucket Lock de 35 días **por verificar** que la cuenta lo ofrece, ciclo de vida y token `Object Read & Write` limitado a ese bucket); alta en Healthchecks.io.

1. **Directorio de entorno y deploy key** (en el CT, como root). La clave vive **solo** en `/opt/aulasvirtuales-env/deploy_key` (modo 600, fuera del clon); `infra/bin/README.md` la incluye en `SECRETS_FILES` para respaldarla cifrada:

   ```bash
   install -d -m 700 /opt/aulasvirtuales-env
   ssh-keygen -t ed25519 -N '' -C aulasvirtuales-deploy -f /opt/aulasvirtuales-env/deploy_key
   cat /opt/aulasvirtuales-env/deploy_key.pub
   ```

   Añade esa clave pública en GitHub (repositorio → Settings → Deploy keys) **sin** «Allow write access».
2. **Mover el `.env`** (copia; el original sigue en el directorio viejo) y asegurar `APP_VERSION`, que `compose.prod.yml` exige:

   ```bash
   cp -p /opt/aulasvirtuales/infra/.env /opt/aulasvirtuales-env/.env && chmod 600 /opt/aulasvirtuales-env/.env
   grep -q '^APP_VERSION=' /opt/aulasvirtuales-env/.env || echo APP_VERSION=latest >> /opt/aulasvirtuales-env/.env
   ```
3. **Sustituir `/opt/aulasvirtuales` por el clon.** El `git` de root usa la deploy key por la opción `core.sshCommand` del propio clon (la que lee `deploy.sh` en su `git fetch --tags`); no hace falta tocar `~/.ssh/config`:

   ```bash
   mv /opt/aulasvirtuales /opt/aulasvirtuales.viejo
   SSH='ssh -i /opt/aulasvirtuales-env/deploy_key -o IdentitiesOnly=yes -o StrictHostKeyChecking=accept-new'
   GIT_SSH_COMMAND="$SSH" git clone <url-ssh-del-repositorio> /opt/aulasvirtuales
   git -C /opt/aulasvirtuales config core.sshCommand "$SSH"
   git -C /opt/aulasvirtuales fetch --tags                      # debe terminar sin pedir nada
   test ! -e /opt/aulasvirtuales/infra/.env && echo "sin infra/.env: bien"
   docker compose -f /opt/aulasvirtuales/infra/compose.prod.yml --env-file /opt/aulasvirtuales-env/.env ps
   ```

   El último comando debe listar los contenedores `infra-*` que siguen corriendo (mismo nombre de proyecto, `infra`). Con el directorio viejo queda `/opt/aulasvirtuales.viejo/infra/docker-compose.api.yml`: **no lo borres hasta que el primer despliegue haya salido bien** (es la vuelta atrás manual del paso 5 y el contenedor de Caddy en marcha sigue viendo el `Caddyfile.api` de ese directorio). Si en cambio conservaras el directorio, borra ese archivo a mano: comparte el nombre de proyecto `infra` y su `APP_VERSION` por defecto es `latest`. **No debe existir `infra/.env`** (Compose lo leería por su cuenta). El primer `deploy.sh` recrea Caddy porque aún no hay `sha256` guardado de `Caddyfile.api` (y, además, `postgres` y `caddy` por el cambio de definición: paso 7).
4. **Respaldos** (valor inmediato, no cambia el despliegue): sigue `infra/bin/README.md`, pasos 1 a 9 (el 8 son las reglas de ciclo de vida del bucket), ya con las rutas definitivas. En `/etc/default/aulasvirtuales-backup` pon `SECRETS_FILES="/opt/aulasvirtuales-env/.env /opt/aulasvirtuales-env/deploy_key"` (existen tras los pasos 1 y 2; `backup.sh` falla si falta una ruta) y **no definas `COMPOSE_FILE` ni `ENV_FILE`**: los valores por defecto ya apuntan a `/opt/aulasvirtuales/infra/compose.prod.yml` y `/opt/aulasvirtuales-env/.env`, y `deploy.sh` carga ese mismo archivo para su respaldo previo. Ejecuta `install-cron.sh` **desde `/opt/aulasvirtuales/infra/bin/`** (cron queda apuntando a la carpeta desde la que se ejecuta; si algún día mueves el clon, vuelve a ejecutarlo). Comprueba `backup.sh manual` (tres objetos en el bucket) y `restore-check.sh` en verde. Anota tamaño de la base y duración del volcado.
5. **Versión de partida:** la imagen actual es `latest` y `APP_VERSION=latest`. `latest` **no es una etiqueta de git**: `deploy.sh` lo detecta, **no** la guarda en `.previous` y, si algo falla, imprime el comando manual en lugar de `rollback.sh latest`; `rollback.sh` no sirve para este primer despliegue. La vuelta atrás es manual, mientras la imagen `aulasvirtuales/backend:latest` siga en el servidor. Los contenedores ya se recrearon con las definiciones nuevas, así que se levanta `latest` con el **`compose.prod.yml` nuevo** (el `docker-compose.api.yml` viejo ya no coincide con lo que corre) y se **devuelve `APP_VERSION=latest` al `.env`**:

   ```bash
   sed -i 's/^APP_VERSION=.*/APP_VERSION=latest/' /opt/aulasvirtuales-env/.env      # (a) el .env debe volver a latest
   APP_VERSION=latest docker compose -f /opt/aulasvirtuales/infra/compose.prod.yml \
     --env-file /opt/aulasvirtuales-env/.env up -d --no-build --scale app=2          # (b) recrea con la imagen latest
   ```

   (el mismo comando, con los valores exactos, lo imprime `deploy.sh` al fallar y en su resumen). Si el fallo se produjo después de aplicar migraciones, `latest` puede no entender el esquema nuevo: antes hay que restaurar el respaldo `pre-deploy-<etiqueta>` (`restore.sh`, §6.5.4). A partir del segundo despliegue `.previous` existe y `rollback.sh` funciona con normalidad.
6. **Flyway:** `deploy.sh` lee la versión con `SELECT max(version::int) FROM flyway_schema_history WHERE success`. Esa tabla existe en la base actual (V39 aplicada); solo si no existiera, exporta `FLYWAY_VERSION_OVERRIDE=0` en esa ejecución.
7. **Primer despliegue con una etiqueta SIN migración nueva** (para probar solo la mecánica; **no es un corte de unos segundos:** (a) la **API está caída durante todo el canario**, hasta que la JVM nueva esté lista (≈ 1 a 2 minutos): `--scale app=1` retira de inmediato la segunda réplica; (b) el primer `up -d` **recrea también `postgres` y `caddy`** (`compose.prod.yml` añade `logging:` a todos los servicios, así que su definición cambió) y de nuevo `caddy` al no haber `sha256` guardado: reinicio breve de la base y de Caddy; los datos (volumen `infra_pgdata`) y los certificados persisten. Hazlo **fuera de horario** y **no interrumpas** el script una vez pasado el punto de no retorno) y siempre con `--dry-run` primero: `deploy.sh vX.Y.Z --dry-run`, luego sin `--dry-run` dentro de `tmux` (§6.5). Después `infra/bin/status.sh` limpio y el humo de §6.7.
8. **Restauración completa cronometrada** en un CT desechable o en local (`make up` y `restore.sh`), con el último dump bajado del bucket: anotar la duración (RTO real) y la fecha en `memory/knowledge/infra-produccion.md` y repetirla cada trimestre.
9. **Comprobación externa** de `api.`, `testing.` y `admin.` en Healthchecks.io y prueba de alerta (parar un servicio 2 minutos).

### 6.13 Postgres en su propio CT (CT 117 `av-db`, desde 2026-11-23)

Postgres **ya no corre en el compose** del CT 103. Vive en un contenedor LXC exclusivo, **sin IP pública**, en una red interna del mismo servidor Proxmox. Decisión: ADR-0144.

| Pieza | Valor |
|---|---|
| CT | **117 `av-db`** (Debian 12, 8 núcleos, 16 GB, disco 60 GB, `onboot`, arranca antes que el CT 103) |
| Red | bridge interno **`vmbr100`** `10.100.0.0/24`: host `10.100.0.1`, base **`10.100.0.2`**, CT 103 **`10.100.0.3`** (segunda NIC `eth1`). Sin puerto físico: nada de fuera llega a la base |
| Salida a internet | solo para `apt` (NAT del host por `vmbr0`, regla persistida en `/etc/network/interfaces` junto a `forwarding=1` de `vmbr100`) |
| Motor | PostgreSQL 17 de PGDG (`postgresql-17`), cluster `17/main`, `en_US.UTF-8` (igual que la base anterior). Actualizaciones: `apt-get upgrade` dentro del CT |
| Acceso a la base | `pg_hba.conf`: solo `10.100.0.3/32` con `scram-sha-256` (roles `aulas` y `aulas_app`); socket local con `trust` para `aulas` (solo procesos dentro del CT) |
| Ajustes | `/etc/postgresql/17/main/conf.d/10-aulasvirtuales.conf` (`shared_buffers` 4 GB, `max_connections` 100, `log_min_duration_statement` 1 s...) |
| Aplicación | `compose.prod.yml` ya no define `postgres`; `DB_URL`/`DB_MIGRATION_URL` por defecto `jdbc:postgresql://${DB_HOST:-10.100.0.2}:5432/aulas`. Las contraseñas siguen en el `.env` (`DB_PASSWORD`, `DB_MIGRATION_PASSWORD`) |

**Cómo llegan los scripts (`backup.sh`, `restore.sh`, `restore-check.sh`, `status.sh`, `deploy.sh`) a la base.** Usaban `docker compose exec postgres`. Ahora `infra/bin/lib/common.sh` usa `lib/pg-ssh.sh` como `PG_EXEC` cuando existe `/etc/aulasvirtuales/db-ssh.env` (en el CT 103): ejecuta el mismo comando dentro del CT 117 por SSH con una **llave exclusiva** (`/etc/aulasvirtuales/db-ssh/id`, restringida en el CT 117 a `from="10.100.0.3"`, `known_hosts` fijado). En desarrollo y en las pruebas no existe ese archivo y todo sigue como antes (`PG_EXEC` explícita siempre gana). Para el programador **no cambia nada**: mismos comandos, mismo flujo de despliegue.

**Operar la base a mano** (desde el host Proxmox):

```bash
pct exec 117 -- su postgres -c "psql -d aulas"      # consola SQL (superusuario local)
pct exec 117 -- systemctl status postgresql@17-main
pct exec 117 -- tail -50 /var/log/postgresql/postgresql-17-main.log
```

**Qué se hizo el 2026-11-23** (para entender el estado): respaldo cifrado a R2 (`pre-db-ct`) → parar `app` y `platform-app` → `pg_dump -Fc` del contenedor viejo → `pg_restore --no-owner --role=aulas` en el CT 117 → comparación (128 tablas con las mismas filas, 92 políticas RLS, 129 objetos con las mismas ACL y marca RLS, Flyway 64) → arrancar `app`/`platform-app` contra `10.100.0.2` → `backup.sh` y `restore-check.sh` por la ruta nueva → borrar el contenedor y el volumen `infra_pgdata`. El volcado usado queda en `CT117:/root/migracion-20261123/` (modo 700): bórralo cuando ya no haga falta. Interrupción total: unos 3 minutos.

**Vuelta atrás** (si el CT 117 quedara inservible): restaurar el último `*.dump.age` con `restore.sh` en un Postgres nuevo (cualquiera con `aulas` y `aulas_app`), y apuntar `DB_HOST`/`DB_URL` del `.env` ahí. Los respaldos de R2 cada 6 h siguen siendo la red de seguridad.

**Pendiente (decisión del dueño del servidor):** el CT 117 **no está en ningún job de vzdump** (la base se respalda lógicamente con `backup.sh`, cada 6 h a R2). Para una copia del CT entero, añadir el 117 a un job de `/etc/pve/jobs.cfg`.

**Hasta la primera etiqueta posterior a `v2.18.2`** el clon `/opt/aulasvirtuales` del CT 103 tiene `compose.prod.yml`, `lib/common.sh` y `lib/pg-ssh.sh` copiados a mano (las versiones originales están en `CT103:/root/*.v2.18.2.bak`); `deploy.sh` hace `git checkout -f` de la etiqueta y los sustituye por los de `main`, que son los mismos.

## 7. Matrícula y respaldos (V9)

- La migración `V9` añade catálogo, matrícula, cohortes y respaldos, y **da a las instituciones existentes** los roles `teacher`, `assistant` y
  `student` y las capabilities nuevas (el rol `admin` recibe todas). Corre con el rol dueño; las políticas RLS se respetan fijando el tenant por vuelta.
- **Archivos solo en S3.** El backend no guarda nada en disco: los respaldos son objetos `t/<tenant>/prv/backups/<id>.zip` del mismo bucket
  (R2). Para armar un paquete usa un **directorio temporal efímero** que se borra al terminar (`BACKUP_TEMP_DIR`, por defecto el temporal del
  sistema). En Cloud Run ese disco es memoria: dimensiona la instancia según el tamaño de las instituciones que respaldes.
- **Tareas periódicas** (reconciliación de matrículas cada minuto, respaldos programados cada 5 min): `APP_SCHEDULING_ENABLED=false` las apaga en
  una instancia concreta. Son seguras con varias instancias (bloqueo asesor / reclamo atómico en SQL).
- **Restaurar**: `POST /api/tenant/backups/{id}/restore` con `{"confirm":"<slug de la institución>"}`; hace antes un respaldo `PRE_RESTORE`. Para
  mover una institución a otra instalación: descargar el paquete (`/download`), registrar la institución en el destino, `POST /backups/uploads`,
  subir con la URL prefirmada, `POST /backups/{id}/complete` y restaurar.
- Los respaldos de seguridad previos y los programados ocupan espacio en el bucket: ajusta `keepLast` en la política de cada institución.
- **Qué lleva el paquete (frente B, entrega 1).** Además de usuarios, roles, cursos, matrículas, cohortes, material, tareas, calendario y tema, el
  paquete trae `item_progress` (el avance de cada estudiante) y `assignment_submission` con `assignment_submission_file` (las entregas con su nota).
  Los **archivos** de las entregas viajan como los demás: su fila de `asset` siempre, su contenido solo con «incluir archivos» y dentro del tope de
  tamaño. Un paquete **anterior** a este cambio se sigue restaurando: esas tres tablas quedan vacías y el trabajo lo avisa en `stats.warnings`
  («table … not present in the backup»). Siguen fuera los mensajes del foro y las insignias. No hay migración.
  - **Antes de desplegar, revisar el tope de 2 GB de los respaldos con archivos.** Los archivos de las entregas pasan a contar para el tope del
    paquete (`app.backup.max-archive-bytes`, 2147483648) y **no** están limitados por la cuota de archivos de la institución. Un respaldo con
    archivos que lo supere termina `FAILED` entero, también los datos; en los **programados** nadie recibe aviso y la siguiente ejecución vuelve a
    fallar. Esta consulta (como `aulas`, en la base de producción) lista las instituciones con respaldo automático con archivos y lo que pesarían:

    ```sql
    SELECT t.slug, pg_size_pretty(sum(a.size_bytes)) AS archivos, sum(a.size_bytes) > 2147483648 AS supera_el_tope
      FROM backup_policy p JOIN tenant t ON t.id = p.tenant_id
      LEFT JOIN asset a ON a.tenant_id = p.tenant_id AND a.status = 'READY'
     WHERE p.enabled AND p.include_files GROUP BY t.slug ORDER BY sum(a.size_bytes) DESC NULLS LAST;
    ```

    Si alguna supera el tope, avisar a esa institución y desmarcar «incluir archivos» en su política (el respaldo de datos sigue llevando las
    notas) antes de desplegar. **Después de `v2.7.0`** un respaldo **programado** con archivos que supere el tope ya no falla: se guarda solo con los datos (`includeFiles` pasa a falso y `stats.filesSkipped` guarda motivo, total y tope), la lista lo marca «Sin archivos: superaban el tope» y se avisa (`backup.files-skipped`, campana y correo) a quien tenga `backup:manage`. El **manual** sigue fallando con el motivo. La consulta sigue sirviendo para avisar antes a las instituciones afectadas.
  - **Tras un rollback a la versión anterior, no restaurar paquetes creados con esta.** La versión anterior ignora las tres tablas pero sí inserta
    las filas de `asset` de las entregas, que quedan sin entrega asociada; su barrido diario de huérfanos borra entonces esas filas **y sus
    objetos en S3**, sin vuelta atrás. Si hay que volver a la versión anterior: restaurar solo paquetes de antes del cambio, o apagar las tareas
    periódicas (`APP_SCHEDULING_ENABLED=false`) hasta volver a esta versión.

## 8. Material de curso (V11)

Decisión: `memory/decisions/0026-modelo-material-curso.md` (ADR-0026).

- **Migración `V11__material_contenido.sql`**: tablas `course_section`, `course_item`, `media_video`, `tenant_quota` (RLS forzada) y columna
  `asset.purpose` (`BRANDING` por defecto: los assets existentes no cambian). No hace backfill. Flyway aplica V11 aunque no exista V10, pero
  **después ya no aplicará una V10** (versión inferior a la última aplicada; el proyecto no activa `out-of-order` y la validación falla): el
  REVOKE de `platform_audit` que estaba reservado como V10 se numerará con la siguiente versión libre (V12 o superior).
- **Archivos**: van directos del navegador a R2 (PUT prefirmado) con el CORS que ya prepara «Preparar bucket». Tope técnico por PUT:
  `S3_MATERIAL_MAX_UPLOAD_BYTES` (por defecto 1 GiB, `app.storage.material.max-upload-bytes`); los límites de negocio son las cuotas.
- **Cuotas**: por defecto 5 GiB por institución y 200 MiB por archivo (claves de ajuste `material.default.file_bytes_limit` y
  `material.default.max_file_bytes`); se cambian en el portal (`/console/settings/material`) y por institución en su ficha
  (`/console/tenants/<id>`). Prioridad: `tenant_quota` > ajuste de plataforma > valor de fábrica; el máximo por archivo nunca supera el tope
  técnico del PUT. El uso es la suma de los assets `COURSE_MATERIAL` en estado `READY`.
- **Respaldos**: `course_section`, `course_item` y `media_video` entran en el respaldo de la institución; `tenant_quota` no (es de plataforma). Los
  metadatos de los archivos de material están en `asset`; su contenido solo se incluye si se pide, como el resto de archivos.
- **CSP del frontend**: `STORAGE_ORIGINS` debe incluir el origen de las URL prefirmadas (el endpoint S3 que emite el backend): ahora también se
  usa en `frame-src` (PDF en línea) y `media-src` (audio). YouTube (`www.youtube-nocookie.com` en `frame-src`, `i.ytimg.com` en `img-src`) va fijo en la CSP.
- **YouTube**: el título se pide por oEmbed (3 s, sin redirecciones). `MEDIA_YOUTUBE_OEMBED_ENABLED=false` lo apaga (E2E o redes cerradas).
- **Tarea periódica**: publica lo programado cada `MATERIAL_PUBLISH_DELAY` (por defecto `PT1M`) con bloqueo asesor por institución; la lectura
  ya muestra lo programado en cuanto llega su fecha. Solo corre en la app pública: `platform-app` (perfil `platform`) tiene
  `app.scheduling.enabled=false`; en cualquier instancia se apaga con `APP_SCHEDULING_ENABLED=false` (§4).
- **Vídeos de Bunny**: fase 2 (aún no hay subida de vídeo; el editor lo indica).
- **Cuota y tickets abandonados**: al pedir un ticket de subida, el uso comparado con la cuota incluye el tamaño declarado de los assets
  `COURSE_MATERIAL` en `PENDING` creados en las últimas 24 h (pedir tickets en bucle sin completar topa con la cuota). Pasadas 24 h dejan de
  contar, pero la fila y el objeto huérfano en R2 **no se limpian todavía**: esa limpieza llega en la fase 2.
- **Restaurar un respaldo**: deja en R2 objetos huérfanos del material subido después del respaldo (la BD vuelve atrás, los objetos no);
  su limpieza llega en la fase 2. Para poder recuperar material borrado, el respaldo debe incluir archivos.
- **Respaldo con archivos**: falla con `BACKUP_INVALID` si el total de archivos supera `app.backup.max-archive-bytes` (2 GiB por defecto, el
  mismo tope con que se importa un paquete); en ese caso, crea el respaldo sin archivos o sube el tope en ambas instancias.
- **Volver a un binario anterior a V11 con la BD ya migrada**: no se recomienda sin restaurar también la BD. Efectos: el endpoint genérico
  de assets serviría material de curso (se saltaría la política propia del módulo) y borrar un curso no limpiaría sus objetos en R2.

## 9. Vídeo con Bunny Stream (V12)

> **Retirado en V68 (2026-12-11).** Bunny Stream ya no existe en la aplicación: no sigas los pasos de esta sección ni los de Bunny en la §10. Ni `/console/settings/bunny`, ni las variables `MEDIA_CDN_ORIGINS` y `MEDIA_BUNNY_*`, ni `infra/smoke-media.sh` siguen vigentes. Se conserva como historial.

Decisión: `memory/decisions/0027-video-bunny-subida-directa-reproduccion-firmada.md` (ADR-0027). Los bytes del vídeo van del navegador a Bunny
(TUS con firma de 24 h); el backend solo crea el vídeo, firma, recibe el aviso (webhook) y firma la reproducción (token de 15 min).

### 9.1 Migración `V12__media_bunny.sql`

- Tablas `media_collection` (colección de Bunny por institución, RLS forzada; **no** entra en los respaldos) y `media_remote_deletion` (cola
  global de borrados en Bunny: solo biblioteca y GUID, sin datos de la institución); índice de subidas abandonadas; política `definer_lookup` sobre
  `media_video` y función `media_video_tenant(text)` `SECURITY DEFINER`, con las que el webhook (que llega sin host) encuentra la institución de
  un vídeo. La política solo la cumple el **dueño de `media_video`** (`pg_get_userbyid(relowner)`); el rol de runtime (`aulas_app`) nunca la
  cumple.
- **Quién es el dueño en producción.** En aquella topología de servidor único (compose retirado `infra/docker-compose.prod.yml`, ver §1; en producción hoy es igual con `infra/compose.prod.yml`) el dueño es `aulas`, el
  `POSTGRES_USER` de la imagen oficial de PostgreSQL, que **es SUPERUSER**: allí `media_video_tenant` funciona por privilegio (un superusuario
  se salta la RLS) y `definer_lookup` no interviene. La política existe para un dueño **no** superusuario (p. ej. Cloud SQL, §2.2), donde un
  `SECURITY DEFINER` sujeto a `FORCE ROW LEVEL SECURITY` no vería ninguna fila; ese camino está probado en `MediaVideoTenantLookupRlsTest`
  con un dueño `NOSUPERUSER`. El comentario de `V12__media_bunny.sql` dice que «producción migra con `aulas`» como dueño no superusuario:
  es inexacto, pero **no se corrige en el archivo** porque cambiar un comentario altera el checksum de Flyway en las bases donde V12 ya se
  aplicó (desarrollo y el entorno aislado de E2E); la versión correcta es esta.
- **Al desplegar, comprueba qué rol es el dueño y si es superusuario**:

  ```sql
  SELECT r.rolname, r.rolsuper FROM pg_class c JOIN pg_roles r ON r.oid = c.relowner WHERE c.oid = 'media_video'::regclass;
  SELECT rolsuper FROM pg_roles WHERE rolname = 'aulas';
  ```

  `rolsuper = true` (lo esperado en el CT 103): la búsqueda funciona por privilegio. `false`: funciona por `definer_lookup`, siempre que el dueño
  sea el rol que ejecuta Flyway (siguiente punto). En ambos casos `aulas_app` debe seguir con `rolsuper = false` y `rolbypassrls = false` (§1).
- **Antes de migrar, verifica que el dueño de `media_video` es el rol con el que corre Flyway** (`DB_MIGRATION_USER`, `aulas`):

  ```sql
  SELECT pg_get_userbyid(relowner) FROM pg_class WHERE oid = 'media_video'::regclass;
  ```

  Si el dueño fuera otro rol (p. ej. la base se creó con otro usuario), `media_video_tenant` devolvería siempre `NULL` y los avisos de Bunny no
  se aplicarían (el sondeo cada 2 min seguiría cubriendo el estado, con retraso).
- **El REVOKE de `platform_audit`** sigue pendiente y irá en la siguiente migración libre (Flyway no aplica versiones menores que la última
  aplicada y el proyecto no activa `out-of-order`: hoy V11 = material y V12 = Bunny).

### 9.2 Orden de despliegue

1. Respaldo de la BD (`pg_dump` en el CT 103, como antes de V9 y V11).
2. Verificar el dueño de `media_video` y `rolsuper` de `aulas` (9.1) y probar **V12 sobre una copia de la base de producción** antes de tocar
   producción.
3. Reconstruir y arrancar el backend (`app` ×2 y `platform-app`): Flyway aplica V12. Sin Bunny configurado todo sigue funcionando: los
   docentes ven un aviso al intentar subir un vídeo.
4. Configurar Bunny (9.3), añadir `MEDIA_CDN_ORIGINS` (9.4) y redesplegar **ambos** Workers.
5. Humo (9.7).

**Rollback.** No hay migración inversa. Un backend anterior con la BD ya en V12 ignora las tablas nuevas, pero los vídeos subidos quedarían
sin reproducción ni limpieza y la política `definer_lookup` seguiría en `media_video`. Para deshacer de verdad, restaura el `pg_dump` del paso 1
con el backend anterior y borra a mano los vídeos de prueba en el panel de Bunny. Quitar las credenciales del portal desactiva la subida sin
tocar nada más.

### 9.3 Configurar Bunny (pasos MANUALES en el panel de Bunny)

1. En Bunny → **Stream** → **Add Video Library**: crea la biblioteca. La región principal **no se puede cambiar después**; las réplicas
   adicionales son opcionales (omítelas para ahorrar). **Confirma las tarifas vigentes antes de fijar las cuotas** (almacenamiento y entrega se cobran
   por GB).
2. Biblioteca → **API**: copia **Video Library ID**, **API Key** (la de la biblioteca, no la de la cuenta) y **Read-only API Key**; anota también el
   **CDN Hostname**.
3. Biblioteca → **Security**: activa **«Embed View Token Authentication»**, **pulsa Guardar** y copia la **Token Authentication Key**. Si la
   opción queda apagada o sin guardar, cualquiera con la URL del reproductor ve el vídeo sin sesión.
4. Biblioteca → **API → Webhooks**: pega la URL que muestra la pantalla del portal (`https://api.<dominio-base>/api/webhooks/bunny-stream`;
   `MEDIA_BUNNY_WEBHOOK_BASE_URL` la cambia si la API se publica en otro host) y guarda. No hay otra forma de configurarlo (no existe API).

Pega las credenciales **solo en el portal** (`/console/settings/bunny`, «Vídeo (Bunny)»): id de biblioteca, clave API, clave de token, clave de solo
lectura y host del CDN. Nunca en variables de entorno, el repositorio, el chat ni las capturas. Se guardan cifradas con `SETTINGS_MASTER_KEY`, se
auditan sin valores y `app` las recarga en caliente (caché de ajustes de hasta 30 s). **Probar conexión** consulta las colecciones con la
clave real (límite de 10/min).

> **No se puede cambiar de biblioteca de Bunny cuando ya hay vídeos.** `media_video` no guarda el id de biblioteca: los vídeos antiguos se
> firmarían, sondearían y borrarían contra la biblioteca nueva (y la reproducción dejaría de funcionar). El guardado lo impide: si alguna
> institución tiene vídeos en otra biblioteca, el portal responde 422 («Ya hay vídeos subidos…»). Dejar la biblioteca en blanco (desactivar el
> vídeo) sí se permite, y volver después a la **misma**. Si hace falta cambiar, primero hay que migrar los vídeos (ver el backlog).
>
> **La primera vez, una biblioteca nueva tarda en procesar.** En el spike el primer vídeo tardó unos 20 min en pasar de «Processing» a
> «Finished»; el panel de Bunny mostraba 0 bytes y 00:00:00 aunque la subida estuviera completa. No es un fallo: espera antes de depurar.

### 9.4 CSP del Worker

Asigna `MEDIA_CDN_ORIGINS` (`vars` de `frontend/wrangler.jsonc` y `frontend/wrangler.admin.jsonc`, hoy vacía) a `https://<cdn-host>`; el portal muestra el
valor exacto en «Configuración del Worker público». Redespliega **ambos** Workers (`aulasvirtuales-frontend` y `aulasvirtuales-admin`; con
`CLOUDFLARE_ACCOUNT_ID` exportada, wrangler tiene dos cuentas). Solo sirve para las miniaturas; el reproductor
(`player.mediadelivery.net`) y la subida TUS (`video.bunnycdn.com`) ya están fijos en la CSP. En la topología de servidor único la variable viajaba
por el compose retirado `infra/docker-compose.prod.yml` (`MEDIA_CDN_ORIGINS`, vacía por defecto); hoy es solo un `var` de los Workers y ya no figura en `infra/.env.example`.

### 9.5 Variables y tareas periódicas

| Variable | Valor por defecto | Uso |
|---|---|---|
| `MEDIA_BUNNY_API_BASE_URL` | `https://video.bunnycdn.com` | API de Bunny (solo se cambia para pruebas). |
| `MEDIA_BUNNY_WEBHOOK_BASE_URL` | `https://api.${APP_BASE_DOMAIN}` | Base de la URL del webhook que se pega en Bunny. |
| `MEDIA_BUNNY_POLL_DELAY` | `PT2M` | Sondeo de vídeos pendientes (lee por API el estado de los que llevan ≥ 3 min sin noticias, `app.media.bunny.poll-min-age`). |
| `MEDIA_BUNNY_DELETION_DELAY` | `PT1M` | Cola de borrados en Bunny (reintentos exponenciales acotados). |
| `MATERIAL_CLEANUP_DELAY` | `PT1H` | Limpieza: subidas sin terminar a las 48 h desde su creación, assets `PENDING` y material `READY` sin ítem a las 24 h. |
| `APP_SCHEDULING_ENABLED` | `true` | Apaga todas las tareas periódicas; `platform-app` ya las tiene apagadas. Sin ellas no hay sondeo ni cola de borrados. |
| `SETTINGS_MASTER_KEY` | (obligatoria) | Cifra las credenciales de Bunny; guarda una copia fuera del servidor. |

Las claves de plataforma son `media.bunny.library_id`, `media.bunny.api_key`, `media.bunny.token_key`, `media.bunny.readonly_key` y
`media.bunny.cdn_host`. Ninguna variable de entorno las sustituye.

> **Desde V37 (§33)** el permiso por institución ya no es `tenant_quota.bunny_enabled`: lo sustituye `tenant_quota.video_provider` (`S3`, `BUNNY`, `VIDEO_SERVICE` o `NULL` = el de la plataforma), con *backfill* `true` → `'BUNNY'`, `false` → `NULL`; la columna `bunny_enabled` ya no existe. Esta sección describe el estado de V12/V13.

- **Cuotas de vídeo**: por defecto **50 GiB por institución y 5 GiB por vídeo** (desde V13 son 20 GiB y 1 GiB, ver §10); se cambian en `/console/settings/material` y en la ficha de cada
  institución (el guardado envía los cuatro valores: archivos y vídeo). El uso es el real de los vídeos `READY` más el tamaño declarado de los
  pendientes; los `FAILED` no cuentan.
- **Límites de tasa (por IP)**: crear una subida de vídeo, 30/min (`app.rate-limit.video-uploads-per-minute`); webhook de Bunny, 300/min. Un
  colegio tras una sola IP comparte el cupo: súbelo por configuración si hace falta.
- **Tokens**: firma de subida TUS de 24 h (renovable); token de reproducción de 15 min (el reproductor solo lo valida **al cargar**, así que un
  vídeo ya en marcha no se corta al caducar).
- **Rutas**: el webhook entra por `api.<dominio-base>` (`Caddyfile.api` reenvía `/api/*` a `app`; el filtro de institución lo excluye) y no lleva
  host de institución ni sesión: se autentica con la firma HMAC del cuerpo (cabecera `X-BunnyStream-Signature`, clave de solo lectura). En
  la topología de servidor único vale `https://<dominio-base>/api/webhooks/bunny-stream`.
- **Respaldos**: solo se respaldan las filas de `media_video`; los vídeos de Bunny no ([[0025-archivos-solo-en-s3-videos-bunny]]).
  Restaurar un respaldo propio borra las filas `media_video` posteriores **sin encolar su borrado en Bunny** (quedan vídeos huérfanos que
  cuestan almacenamiento), y una institución borrada deja sus vídeos en Bunny. Ambos casos están en el backlog.

### 9.6 Protecciones de coste y límites conocidos

- **Vídeo mucho mayor que lo declarado (I-1).** La firma TUS no fija el tamaño: un docente podría declarar 1 byte y subir 100 GB. Al leer
  `PROCESSING`/`READY` con el tamaño ya informado por Bunny (`storageSize`), si supera **3 × lo declarado + 100 MiB** o **3 × el máximo por
  vídeo efectivo** (institución > plataforma > fábrica), el vídeo pasa a `FAILED` con `error = 'over-quota'`, se encola su borrado en Bunny y
  queda un `WARN` en el log (id interno, tamaños; sin claves ni GUID completo). El margen existe porque `storageSize` suma **todas las
  resoluciones** codificadas (≈ 2 × el original en la práctica); deja de contar en la cuota (los `FAILED` no cuentan). Mientras Bunny no
  informa el tamaño, cuenta lo declarado.
- **Ventana de subida (I-2).** La limpieza borra a las 48 h desde `created_at` las subidas que siguen sin terminar. Desde la **hora 47** la
  firma (crear/renovar, `…/video-upload/renew`) responde **409** con un mensaje propio («elimínalo y vuelve a subirlo»), y ninguna firma TUS
  caduca después de la hora 48. Antes de borrar, la limpieza **relee cada candidato en Bunny** (fuera de toda transacción): solo borra lo que
  Bunny sigue viendo sin subir o ya no conoce (404); si la API no responde lo deja para la pasada siguiente. Un respaldo restaurado con filas
  `CREATED` antiguas cuyo vídeo ya terminó no pierde nada. Sin Bunny configurado la fase de vídeos se salta entera.
- **Webhook (M-1).** Un aviso no relee por API un vídeo ya `READY` ni uno releído hace menos de 10 s (los avisos repetidos o reenviados no
  multiplican las llamadas a Bunny); un vídeo aún `CREATED` siempre se relee. Lo que se salte lo recoge el sondeo (≤ 5 min).
- **Bunny desconfigurado (M-4).** Borrar un vídeo encola su borrado en la biblioteca de la colección de la institución (`media_collection`); la
  cola lo procesa cuando vuelva a configurarse esa biblioteca.
- **No implementado (documentado):**
  - **Filas `READY` fantasma tras restaurar (M-5).** Restaurar un respaldo puede traer filas `READY` cuyo vídeo ya no existe en Bunny (se borró
    después del respaldo). `READY` es terminal: no se degrada a `FAILED` con un 404, así que el ítem aparece listo y el reproductor de Bunny
    falla. Hoy: el docente borra el ítem y vuelve a subirlo. En el backlog.
  - **Multipart global (M-2).** El webhook público lee su cuerpo acotado a 16 KB, pero Spring analiza una petición `multipart/*` antes de llegar
    al controlador, con los límites globales de `spring.servlet.multipart` y sin `resolve-lazily`: una petición multipart grande a cualquier
    ruta pública se procesa (y se descarta) antes de comprobar la firma. El límite de tasa (300/min por IP) acota el abuso; activar
    `resolve-lazily` y bajar los límites queda en el backlog.

### 9.7 Comprobaciones

- **Humo contra la biblioteca real**, con las credenciales **solo como variables de entorno de tu terminal** (nunca en un archivo del repositorio):

  ```bash
  export BUNNY_LIBRARY_ID=… BUNNY_API_KEY=… BUNNY_TOKEN_KEY=…
  ./infra/smoke-media.sh https://api.<dominio-base> https://<institución>.<dominio-base> video-corto.mp4
  ```

  Comprueba la clave API, que el webhook responde 401 sin firma (404 = ruta o host mal publicados), el CORS de TUS, una subida real, la
  codificación (hasta 10 min) y la reproducción con token (200) frente a la reproducción sin token (no debe ser 200). Borra su vídeo de prueba al terminar.
- **Comprobación NEGATIVA del token (obligatoria)**: con un vídeo ya `READY`, abre
  `https://player.mediadelivery.net/embed/<library>/<video>` **sin** `?token=…` y luego con un token falso (`?token=abc&expires=9999999999`): ambos deben dar
  **403**. Si alguno reproduce, «Embed View Token Authentication» no está activo o no se guardó en Bunny. (La clave de token no se puede
  validar desde el portal: un 403 en el reproductor de la plataforma con token real significa clave de token incorrecta.)
- **Prueba funcional**: en un curso de prueba, sube un vídeo corto, espera a «Listo» (el webhook lo marca en segundos; sin webhook, el sondeo en ≤ 5 min),
  publícalo y ábrelo como estudiante. Un vídeo que sigue «Procesando» con Bunny en «Finished» durante más de 5 min = el aviso no llega: revisa el paso 4
  de 9.3 y que `curl -X POST https://api.<dominio-base>/api/webhooks/bunny-stream` responda 401.

## 10. Vídeo en S3 por defecto y Bunny con permiso (V13)

Decisión: `memory/decisions/0028-video-s3-por-defecto-bunny-con-permiso.md` (ADR-0028). Por defecto los vídeos van del navegador a R2 con
una URL prefirmada y se reproducen con un `<video>` nativo (URL de 1 h, `Range`); Bunny Stream solo para las instituciones con el permiso
activado por el superadmin (ficha de la institución → «Vídeo en Bunny Stream»).

### 10.1 Migración `V13__video_s3.sql`

- `media_video`: proveedor `S3`, columna `asset_id` (FK a `asset`, `ON DELETE NO ACTION`, única), `CHECK` «`asset_id` si y solo si S3» e
  índice de subidas abandonadas. `asset.purpose` admite `COURSE_VIDEO`. `tenant_quota.bunny_enabled boolean NOT NULL DEFAULT false` *(sustituida por `tenant_quota.video_provider` en V37, §33: la columna ya no existe)*.
- Sin tablas nuevas ni `GRANT`. **No hay migración inversa**: un backend anterior no sabe leer filas `provider = 'S3'` (enum desconocido) y
  fallaría al listar el material de esos cursos; deshacer = restaurar el `pg_dump` del paso 1 con el backend anterior.

### 10.2 Antes de desplegar

1. Respaldo: `pg_dump` en el CT 103 (`/root/backups/pre-v13-<fecha>.dump`), como antes de V9, V11 y V12.
2. Probar **V13 sobre una copia de la base de producción** (V12 → V13) antes de tocar producción.
3. Instituciones que ya usan Bunny (si no se activa su permiso, sus vídeos **nuevos** irían a R2):
   ```sql
   SELECT DISTINCT t.slug FROM media_video v JOIN tenant t ON t.id = v.tenant_id WHERE v.provider = 'BUNNY';
   ```
   (como `aulas`, superusuario; `aulas_app` no ve filas sin institución). Tras desplegar, activa su permiso en `/console/tenants/<id>`.
4. Valores de fábrica nuevos: **20 GiB de vídeo por institución y 1 GiB por vídeo** (antes 50 GiB / 5 GiB). Si en
   `/console/settings/material` ya hay valores de plataforma guardados, mandan ellos: revísalos. Las instituciones con Bunny que suban vídeos de
   más de 1 GiB necesitan un «Tamaño máximo por vídeo» propio en su ficha.
5. **Valores de fábrica nuevos y Bunny.** El corte `over-quota` de Bunny (borra un vídeo cuyo tamaño real supera 3 × lo declarado + 100 MiB, o
   3 × el «máximo por vídeo» de la institución) **ya no baja** con el valor de fábrica nuevo: sin máximo propio ni de plataforma conserva la
   base anterior de 5 GiB (`QuotaService#maxVideoBytes`), así que un vídeo de Bunny creado antes del despliegue y aún en proceso no se
   borra. Lo que sí cambia: el «máximo por vídeo» que se aplica a las subidas **nuevas** (1 GiB) y el límite total (50 → 20 GiB). Para cada
   institución del paso 3 que suba vídeos de más de 1 GiB, fija un «Tamaño máximo por vídeo» propio en su ficha, y revisa las que ya usen
   más de 20 GiB: `SELECT t.slug, sum(coalesce(nullif(v.size_bytes, 0), v.declared_size_bytes, 0)) AS bytes FROM media_video v JOIN tenant t ON t.id = v.tenant_id WHERE v.provider = 'BUNNY' AND v.status <> 'FAILED' GROUP BY 1 ORDER BY 2 DESC;`
6. R2: el PUT de un vídeo va al endpoint S3 de R2 (`https://<account>.r2.cloudflarestorage.com`, hasta 5 GiB por PUT); nunca a través de un
   dominio con proxy de Cloudflare (límite de 100 MB por petición). `S3_MATERIAL_MAX_UPLOAD_BYTES` (por defecto `1073741824`) es el tope por
   vídeo y por archivo. El CORS del bucket ya admite `PUT`/`GET` desde las instituciones (§6.8, «Preparar bucket»). `STORAGE_ORIGINS` de ambos
   Workers ya incluye el endpoint de R2 (la CSP ya permite `media-src` desde él): no hay variables nuevas.

### 10.3 Orden de despliegue

1. Backend (`app` ×2 y `platform-app`): Flyway aplica V13.
2. **Inmediatamente después**, ambos Workers (`aulasvirtuales-frontend` y `aulasvirtuales-admin`): un frontend anterior recibiría un ticket
   `provider: "S3"` que no sabe subir (la subida fallaría con un error genérico hasta redesplegar).
3. Activar el permiso de Bunny en las instituciones del paso 10.2.3, si procede.
4. Humo (10.5).

### 10.4 Operación y límites conocidos

- Los vídeos S3 cuentan en la **cuota de vídeo** (una sola para S3 y Bunny), no en la de archivos. Un vídeo no completado reserva su tamaño 24 h;
  la limpieza horaria borra a las 24 h el ítem, el vídeo, el asset y el objeto.
- Solo MP4 (H.264/AAC) y WebM en S3; otros formatos se rechazan antes de subir. Un MP4 con otro códec (HEVC, ProRes…) se sube pero el navegador
  no lo reproduce: el visor lo explica. Sin calidades adaptativas ni subida reanudable: para vídeos grandes o conexiones malas, Bunny.
- El plazo en que un vídeo S3 o un ticket de archivo sin completar cuenta en la cuota y el plazo tras el que la limpieza lo borra son el mismo:
  `app.material.orphan-asset-age` (24 h por omisión).
- Un respaldo creado **sin archivos** restaura las filas (incluidos los vídeos S3) pero no los objetos: el detalle de la restauración muestra
  `filesMissing` y un aviso con cuántos archivos no están en el almacenamiento.
- Los respaldos «con archivos» incluyen los bytes de los vídeos S3 y cuentan para `app.backup.max-archive-bytes`; si se supera, el respaldo
  pide crearse sin archivos.
- Apagar el permiso de Bunny no toca los vídeos de Bunny existentes (siguen reproduciéndose, sondeándose y limpiándose); encenderlo no migra los
  de S3. El cambio queda en la auditoría de plataforma («Destino de vídeo de una institución»).

### 10.5 Comprobaciones

- `SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1;` → `13`.
- En una institución **sin** permiso: subir un MP4 corto como docente → la fila muestra el progreso y termina sin «Procesando»; publicarlo y
  abrirlo como estudiante → se reproduce, y saltar a mitad del vídeo funciona (peticiones `206` en la pestaña Red). Subir un `.mov` → mensaje de
  formato antes de subir.
- En una institución **con** permiso y Bunny configurado: el flujo de §9.7 sigue igual (TUS, «Procesando», webhook).
- Ficha de la institución en el portal: la tarjeta «Vídeo en Bunny Stream» muestra el destino real y avisa si Bunny no está configurado.

## 11. Portada editable y modo mantenimiento (V14, V15)

Decisiones: `memory/decisions/0030-portada-por-bloques-json-validado.md` (ADR-0030) y `memory/decisions/0031-modo-mantenimiento-por-institucion.md`
(ADR-0031). Spec: `docs/superpowers/specs/2026-10-09-portada-editable-y-mantenimiento-diseno.md`. No se despliega desde la sesión de desarrollo: lo decide el usuario.

### 11.1 Migraciones

- **`V14__site_home_maintenance.sql`** (aditiva): tablas `site_home`, `site_home_revision` y `site_maintenance` (RLS forzada por institución); capacidades
  `tenant:site:manage`, `tenant:maintenance:manage` y `tenant:maintenance:bypass` con *backfill* para el rol administrador de las instituciones existentes;
  `asset.purpose` admite `SITE_IMAGE`. `site_home` entra en los respaldos; `site_home_revision` y `site_maintenance` quedan excluidas a propósito
  (restaurar una copia no debe dejar la institución en mantenimiento).
- **`V15__platform_audit_tenant_actor.sql`**: elimina la FK `platform_audit_actor_fkey` (`platform_audit.actor → platform_user`) para que las
  acciones de personas de una institución (publicar la portada, cambiar el mantenimiento) se puedan auditar. Las filas de auditoría de usuarios de
  institución quedan sin integridad referencial y llevan `tenant=<id>` en el detalle (ver ADR-0031 y el backlog).
- Sin tablas de runtime nuevas que exijan `GRANT` propios: `aulas_app` recibe el DML por los privilegios por defecto del dueño, como en §9.1 y §10.

### 11.2 Antes de desplegar

1. Respaldo: `pg_dump` en el CT 103 (`/root/backups/pre-v14-<fecha>.dump`), como antes de V9, V11, V12 y V13.
2. Probar **V14 y V15 sobre una copia de la base de producción** (V13 → V15) antes de tocar producción; comprobar que el *backfill* de capacidades dio
   `tenant:maintenance:bypass` y `tenant:site:manage` al rol administrador de las instituciones existentes.
3. Confirmar que `aulas_app` puede leer y escribir las tablas nuevas por los privilegios por defecto (y que sigue sin ser superusuario ni saltarse la RLS):

   ```sql
   SELECT rolname, rolsuper, rolbypassrls FROM pg_roles WHERE rolname IN ('aulas', 'aulas_app');
   SELECT has_table_privilege('aulas_app', 'site_home', 'SELECT,INSERT,UPDATE,DELETE') AS home,
          has_table_privilege('aulas_app', 'site_home_revision', 'SELECT,INSERT,UPDATE,DELETE') AS revisions,
          has_table_privilege('aulas_app', 'site_maintenance', 'SELECT,INSERT,UPDATE,DELETE') AS maintenance;
   ```

   Lo esperado: `aulas` con `rolsuper = true` (el CT 103, como en §9.1: allí funciona por privilegio) y `aulas_app` con `rolsuper = false` y
   `rolbypassrls = false`; las tres columnas `true`. Si alguna sale `false`, los privilegios por defecto no cubrieron las tablas: aplica el `GRANT`
   de DML del esquema a `aulas_app` y vuelve a comprobar.
4. **Diagnóstico de V9 en producción (solo lectura, antes de desplegar).** El *backfill* de `V9__catalog_enrollment_backup.sql` (bloque `DO`, ~l. 213-225)
   elige el nodo raíz, el rol MANAGER y los roles `teacher`/`assistant`/`student` **sin filtrar por `tenant_id`** y confía en la RLS; como `aulas` es
   superusuario la RLS no aplica, así que en producción pudo usar el rol o el nodo de **otra** institución. V14 tenía el mismo defecto y está corregido
   (filtra por `tenant_id`, `V14MigrationTest`); V9 ya está aplicada y **no se edita**. Ejecutar como dueño (`aulas`):

   ```sql
   -- 1) Filas de capacidades cuyo rol o nodo es de otra institución (lo esperado: 0 y 0).
   SELECT count(*) FROM role_capability rc JOIN role r ON r.id = rc.role_id WHERE r.tenant_id <> rc.tenant_id;
   SELECT count(*) FROM role_capability rc JOIN scope_node n ON n.id = rc.node_id WHERE n.tenant_id <> rc.tenant_id;
   -- 2) Instituciones cuyo rol MANAGER no tiene alguna capacidad de V9 en su nodo raíz (lo esperado: ninguna fila).
   SELECT t.id, t.slug, c.code AS falta
   FROM tenant t
   JOIN LATERAL (SELECT id FROM role WHERE tenant_id = t.id AND archetype = 'MANAGER' ORDER BY sort_order LIMIT 1) r ON true
   JOIN scope_node n ON n.tenant_id = t.id AND n.level = 10
   CROSS JOIN unnest(ARRAY['course:browse','course:view','course:viewhidden','course:create','course:update','course:delete',
       'category:manage','enrol:view','enrol:manage','enrol:config','enrol:self','cohort:view','cohort:manage','backup:manage']) AS c(code)
   WHERE NOT EXISTS (SELECT 1 FROM role_capability rc
                     WHERE rc.role_id = r.id AND rc.node_id = n.id AND rc.capability_code = c.code AND rc.permission = 1)
   ORDER BY t.slug, c.code;
   ```

   Si alguna consulta devuelve filas, **no desplegar a ciegas**: la decisión de una migración correctiva (borrar las filas cruzadas y reasignar las
   capacidades por institución) es del dueño tras inspeccionar producción (está en el backlog). Si todo da 0, en producción solo había una institución
   cuando se aplicó V9 o el orden de filas fue favorable, y no hace falta nada.
5. **Sin variables de entorno nuevas**, ni en el backend ni en los Workers.
6. **Almacenamiento**: los objetos `SITE_IMAGE` son **públicos** y viven bajo `t/<tenant>/pub/...`, igual que el logo y los recursos de marca. Hacen falta lo mismo
   que ya exigen esos recursos: `S3_PUBLIC_BASE_URL` (origen distinto al de la app, §1) sirviendo `t/*/pub/*` de R2, `STORAGE_ORIGINS` de ambos Workers
   con ese origen en `img-src` y el CORS del bucket para el `PUT` prefirmado del navegador (§6.8, «Preparar bucket»). Si los logos ya se ven, las
   imágenes de la portada también.

### 11.3 Orden de despliegue

1. Backend (`app` ×2 y `platform-app`): Flyway aplica V14 y V15.
2. **Inmediatamente después**, ambos Workers: `aulasvirtuales-frontend` (portada pública, `/maintenance`, editor `/admin/site`, `/admin/maintenance`) y
   `aulasvirtuales-admin` (interruptor de retención de plataforma en la ficha de la institución). Un frontend anterior no conoce las rutas nuevas, y
   un backend nuevo con un frontend anterior sigue redirigiendo `/` a `/login`.
3. Humo (11.5).

### 11.4 Aviso: cambio de comportamiento

**Desde el despliegue, `/` de cada institución deja de redirigir a `/login`** y muestra la **portada por defecto** (héroe con el nombre de la
institución y botón «Ingresar»); las instituciones no tienen que migrar nada, pero los administradores pueden diseñar la suya en `/admin/site`. Avisa a las
instituciones antes de desplegar. Las personas con sesión siguen viendo su panel en `/`; los enlaces y marcadores a `/login` no cambian.
Los administradores existentes reciben el permiso de mantenimiento (`bypass`) por el *backfill*; un rol personalizado con `tenant:maintenance:manage`
pero sin `bypass` puede dejarse fuera al activar el mantenimiento (la pantalla lo advierte y pide confirmación).

### 11.5 Comprobaciones tras desplegar

- `SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1;` → `15`.
- **Visitante:** abrir `https://<institución>.<dominio-base>/` sin sesión → se ve la portada por defecto (no el login) y «Ingresar» lleva a `/login`.
- **Publicar:** como administrador de una institución de prueba, entrar en `/admin/site`, editar, esperar «Guardado», publicar y comprobar como visitante (puede
  tardar hasta 60 s por la caché) que la portada publicada sustituye a la por defecto. Subir una imagen y comprobar que se ve en el lienzo y en la portada pública.
- **Mantenimiento:** en una institución de **prueba** activar el mantenimiento en `/admin/maintenance`: el visitante ve `/maintenance` (200 con `noindex`),
  `GET /api/tenant/...` de un usuario sin `bypass` da 503 con `Retry-After`, `/api/public/**` y `/api/auth/**` siguen respondiendo, y el administrador sigue
  entrando y ve la franja. Apagarlo y comprobar que todo vuelve (hasta 60 s).
- **Retención de plataforma:** desde la ficha de la institución en el portal, activar la retención con un mensaje: los visitantes ven **ese** mensaje (sustituye
  al de la institución, sin fin estimado; `Retry-After: 300`), y el administrador de la institución no puede apagarla y la interfaz se lo indica. Quitar la retención al terminar.
- Auditoría de plataforma: aparecen `site.home.publish` y `site.maintenance.update` / `site.maintenance.platform_hold`.

### 11.6 Rollback y límites conocidos

- **Primero apagar el mantenimiento** si algo sale mal (desde `/admin/maintenance` o, para una retención de plataforma, desde el portal).
- V14 y V15 son **aditivas** (tablas nuevas, capacidades y propósito de asset nuevos, y una FK eliminada): volver a la aplicación anterior = redesplegar la versión
  previa del backend y de los dos Workers. Las tablas y las revisiones se conservan; la aplicación anterior las ignora (y vuelve a redirigir `/` a `/login`).
  No hay migración inversa: la FK de `platform_audit` no se restituye (restituirla fallaría si ya hay filas de actores de institución).
- El HTML de mantenimiento responde 200 con `noindex`, no un 503 real; la API sí responde 503 con `Retry-After`.
- Los **límites programados** de la ventana (inicio y fin) se aplican **al instante** en todas partes: la API los evalúa con la configuración cacheada 5 s y el
  frontend recalcula `active` con su reloj a partir de la ventana cruda (`window`) de `/api/public/site/maintenance`; un 503 `MAINTENANCE` en una
  página renderizada en el servidor lleva a `/maintenance` (no a la página de error). Los **cambios manuales** (activar o apagar, cambiar la ventana,
  la retención, los textos) y los cursos ocultos tardan hasta 5 s (caché del backend) más 60 s (caché del BFF) en notarse, salvo cuando el propio
  administrador de la institución guarda (revalida la etiqueta `site:<host>`).

## 12. Inteligencia artificial (módulo `ai`, V16)

Decisiones: `memory/decisions/0032-gateway-ia-un-solo-punto-de-entrada.md`, `0033-cupo-global-de-concurrencia-en-postgres.md` y `0034-cache-de-ia-en-postgres.md`.
Spec: `docs/superpowers/specs/2026-10-10-modulo-ia-proveedores-y-gateway-diseno.md`. **Desplegado en producción el 2026-10-10** (CT 103, Flyway 15 → 16; respaldo previo `/root/backups/pre-v16-2026-10-10-2020.dump`; V16 probada antes sobre una copia de la base; Workers `admin` y `frontend` redesplegados; `smoke-admin.sh` y `smoke-ai.sh` OK).

Sin variables nuevas obligatorias: credenciales y parámetros se configuran en el portal (`/console/settings/ai`), cifrados con `SETTINGS_MASTER_KEY`.

- **Migración `V16__ai.sql`** (aditiva): `ai_model`, `ai_assignment`, `ai_lease`, `ai_call`, `ai_embedding_cache` y `ai_chat_cache` (esta última con RLS forzada por institución). Volver atrás = redesplegar la versión anterior; las tablas se conservan y la aplicación anterior las ignora.
- **DeepInfra**: clave API de la cuenta. Cupo recomendado por modelo: **180** (el proveedor admite ~200 llamadas simultáneas por modelo y cuenta; por encima responde 429). Cambiar la URL base exige escribir también la clave en la misma petición, tanto para **probar** como para **guardar** (si no, 422 y no se guarda nada): así la clave guardada, que es solo escritura, no viaja a un host nuevo sin que quien lo elige la conozca. El cambio de URL queda auditado (`ai.settings.update host=<host>`), igual que cada prueba (`ai.test … host=<host>`).
- **Amazon Bedrock**: usuario IAM con `bedrock:InvokeModel` y `bedrock:ListFoundationModels`, con acceso a los modelos habilitado en la región. Algunos ids exigen el prefijo del perfil de inferencia (`us.`, `eu.`): «Probar» en el catálogo lo revela.
- **Conexiones a Postgres**: cada proceso `app` abre **una conexión más**, fuera del pool (oyente `LISTEN ai_lease`). El cupo usa una conexión **del pool Hikari** solo durante la transacción corta de adquirir y la de liberar (nunca durante la llamada al proveedor) y no la del llamador: por eso `AiGateway.chat/embed` rechazan ejecutarse dentro de una transacción abierta (`IllegalStateException`), que retendría una segunda conexión toda la llamada. Sumar 1 por réplica de `app` a `max_connections`. El portal (`platform-app`, perfil `platform`) no llama al gateway: `application-platform.yml` fija `app.ai.listener-enabled: false` para que no abra el oyente. Tras un pooler en modo transacción, `AI_LISTENER_ENABLED=false` también en `app` (la cola sigue con sondeo de 1 s).
- **TTL del lease**: derivado de `ai.provider.timeout_ms` (no fijo): primario `plazo × 2 + ai.retry.fast_fail_ms + 5 s` (cubre llamada, backoff y reintento), respaldo `plazo + 5 s`; en lotes de embeddings de Bedrock Titan (un `InvokeModel` por texto) el plazo por llamada se multiplica por el tamaño del lote. Solo importa si un proceso muere con permisos tomados: ese cupo vuelve al caducar el lease.
- **Cambio de cupo de un modelo**: el portal resetea su semáforo local; cada réplica de `app` rehace el suyo en la siguiente adquisición al ver el cupo nuevo (no hace falta reiniciar).
- **Secuencia de puesta en marcha**: Proveedores → Probar conexión → Catálogo → Probar modelo → Activar → Inteligencia artificial → asignar primario y respaldo por sección (Embeddings no tiene respaldo) → Probar.
- **Comprobación**: `API=https://api.<dominio> ADMIN_API=https://admin-api.<dominio> ./infra/smoke-ai.sh` (con `PLATFORM_TOKEN` además prueba `assignments` y `usage` contra el portal).
- **Pendiente antes de activar en producción**: probar con modelos reales de Bedrock y DeepInfra y confirmar los precios de Bedrock (la semilla los marca «por confirmar»).

## 13. Correo saliente (módulo `mail`)

Decisiones: `memory/decisions/0035-correo-proveedor-intercambiable.md`, `0036-envio-asincrono-acotado-sin-cola-duradera.md` y `0051-cloudflare-email-sending-por-defecto.md`.
Spec: `docs/superpowers/specs/2026-10-11-correo-brevo-diseno.md`. Plan: `docs/superpowers/plans/2026-10-11-correo-brevo.md`.

**Sin migración y sin cambio de comportamiento hasta configurar un proveedor:** sin ajustes el proveedor efectivo es `log` (solo registra `to` y `subject`). Proveedores: **`cloudflare`** (Cloudflare Email Sending, el **por defecto**), `brevo` (alternativa) y `log`. Si `mail.provider` no está guardado pero Cloudflare tiene cuenta, token y remitente, se envía por Cloudflare. Credenciales y remitente se guardan cifrados con `SETTINGS_MASTER_KEY`; no hay variables obligatorias nuevas.

### 13.1 En Cloudflare (proveedor por defecto)

1. **Dar de alta el dominio remitente:** panel de Cloudflare → Compute → Email Service → Email Sending → **Onboard Domain** → `aulasvirtuales.cloud`. Cloudflare añade en la zona los registros MX, SPF y DKIM del subdominio `cf-bounce` y el DMARC en `_dmarc` (suelen propagarse en 5-15 min). El dominio debe usar DNS de Cloudflare.
2. **Crear el token API:** My Profile (o Manage Account) → API Tokens → Create Token → Custom token con el permiso **de cuenta** «Email Sending: Edit» (no de zona). Se muestra una sola vez. Sirve tanto un token de cuenta como uno de usuario.
3. **Account ID:** página de inicio de la cuenta (32 caracteres hexadecimales). Va en la URL de la API (`/accounts/{id}/email/sending/send`).
4. **Remitente:** cualquier dirección del dominio dado de alta, p. ej. `noreply@aulasvirtuales.cloud` (el buzón no necesita existir). El portal la propone por defecto.
5. Cuotas: Cloudflare aplica un **límite diario por cuenta** que empieza conservador y crece con la reputación; no publica un límite por segundo. Si se supera la tasa responde 429 (código 10004) y el despachador reintenta (§13.6).

### 13.2 En Brevo (alternativa)

1. **Autenticar el dominio remitente** (Senders, Domains & Dedicated IPs → Domains): Brevo muestra los registros DNS que debes crear en Cloudflare (zona del dominio): el **código de Brevo** (TXT), la clave o claves **DKIM** (CNAME o TXT, según indique Brevo) y **DMARC** (TXT en `_dmarc`, p. ej. `v=DMARC1; p=none; rua=mailto:…`). Copia los valores tal como los muestra Brevo y, en Cloudflare, deja los CNAME en «solo DNS» (nube gris). Espera a que Brevo marque el dominio como autenticado.
2. **Crear el remitente** (Senders) con una dirección del dominio autenticado; esa será `mail.from_address`.
3. **Generar la clave API** (SMTP & API → API Keys). Se muestra una sola vez.
4. **IP autorizada, si procede:** si en Security → Authorized IPs hay restricción activa, añade la **IP pública del servidor** desde la que sale el tráfico. Con IPs autorizadas activas y una IP no listada, Brevo responde **401 aunque la clave sea correcta**; el portal lo indica con el texto «Brevo rechazó la clave API, o la IP del servidor no está autorizada en Brevo (Authorized IPs)».

### 13.3 En el portal superadmin

`/console/settings/mail`: sin nada guardado, el formulario propone **Cloudflare Email Sending** y el remitente `noreply@aulasvirtuales.cloud`. Rellena el Account ID y el token (o, si eliges Brevo, su clave API), el nombre del remitente y `reply_to` si lo quieres. Los secretos son de solo escritura: después solo se ve que están definidos y sus 4 últimos caracteres. **Probar conexión** verifica las credenciales sin enviar nada (Cloudflare: `GET /accounts/{id}/tokens/verify` y, si no es un token de cuenta, `GET /user/tokens/verify`; Brevo: `GET /account`). En Cloudflare el permiso «Email Sending» y el alta del dominio solo se comprueban al enviar: usa siempre «Enviar correo de prueba» antes de dar por buena la configuración. La prueba no guarda nada; **Guardar** sí. Un guardado que dejara incompleto el proveedor elegido se rechaza (422) y no guarda nada. Si el proveedor elegido está incompleto, los envíos fallan con un mensaje claro (nunca caen al log).

### 13.4 Comprobación

`API=https://api.<dominio> ADMIN_API=https://admin-api.<dominio> ./infra/smoke-mail.sh`: comprueba que `/api/platform/settings/mail` está cerrado en la app pública (401 o 404). Con `ADMIN_API` y `PLATFORM_TOKEN` además lee la configuración del portal (debe incluir `"provider"`) y hace un `POST /test` con cuerpo `{}` que verifica la configuración guardada y exige `"ok":true` (no envía ningún correo). **Solo si se da `TEST_SEND_TO=<correo>`** hace además un `POST /test` con ese destinatario y exige `"ok":true` (envía un correo real); el valor se rechaza si contiene comillas, barras invertidas o caracteres de control.

### 13.5 Propiedades de arranque (`app.mail`)

No son editables en el portal.

| Propiedad | Variable | Por defecto |
|---|---|---|
| `app.mail.log-body` | `MAIL_LOG_BODY` | `true` (en `prod`: `false`) |
| `app.mail.cloudflare.api-base-url` | `MAIL_CLOUDFLARE_API_BASE_URL` | `https://api.cloudflare.com/client/v4` (https obligatorio salvo `localhost`/`127.0.0.1`) |
| `app.mail.cloudflare.connect-timeout` / `request-timeout` | — | `5s` / `15s` |
| `app.mail.brevo.api-base-url` | `MAIL_BREVO_API_BASE_URL` | `https://api.brevo.com/v3` (https obligatorio salvo `localhost`/`127.0.0.1`; se valida al arrancar porque la clave viaja en cada petición) |
| `app.mail.brevo.connect-timeout` / `request-timeout` | — | `5s` / `10s` |
| `app.mail.send.workers` | — | `8` |
| `app.mail.send.queue-capacity` | — | `2000` |
| `app.mail.send.shutdown-wait` | — | `10s` |
| `app.mail.send.max-attempts` | — | `3` (intentos en total ante 429/5xx; `1` = sin reintentos) |
| `app.mail.send.retry-backoff` / `max-retry-backoff` | — | `2s` / `30s` |

Las propiedades sin variable propia se pueden fijar con el enlace relajado de Spring (p. ej. `APP_MAIL_SEND_WORKERS=4`).

### 13.6 Ajuste fino y límites conocidos

- **Envío en paralelo:** la API de Cloudflare entrega **un mensaje por petición** (no hay envío por lotes de mensajes distintos; los hasta 50 destinatarios por petición verían las direcciones de los demás). El paralelismo lo dan los `workers` (8) del despachador sobre hilos virtuales; el cliente HTTP negocia HTTP/2, así que las peticiones simultáneas comparten conexión. Con ~200-300 ms por llamada son del orden de 25-40 correos por segundo por instancia (estimación, no garantía).
- **Reintentos:** un 429 o un 5xx se reintenta en el mismo trabajador con espera exponencial (2 s, 4 s… ±20 %, o lo que diga `Retry-After`, como máximo 30 s) hasta `max-attempts`. Mientras espera, ese trabajador no toma otro correo: una ráfaga que el proveedor frena reduce sola el ritmo. **No se reintenta** un 4xx (credenciales, permiso, remitente, mensaje) ni un fallo sin respuesta (tiempo agotado, red), porque el correo pudo haber salido. Si los 429 son constantes, baja `app.mail.send.workers`.
- **Rebotes:** si Cloudflare devuelve al destinatario en `permanent_bounces`, se registra como fallo permanente.
- **Envío asíncrono:** `send` encola y vuelve de inmediato; así la respuesta de «olvidé mi contraseña» no tarda distinto según la cuenta exista o no. Cada fallo definitivo se registra una vez en el log con el destinatario enmascarado (`a***@dominio`), el HTTP y el número de intentos. «Probar conexión» y «Enviar correo de prueba» son síncronos y no reintentan.
- **Sin durabilidad:** la cola está en memoria. Al apagar el proceso se pierden los correos pendientes salvo los que terminen dentro de `shutdown-wait` (un correo esperando para reintentar se abandona). Si la cola supera `queue-capacity`, el correo se descarta con un aviso en el log.
- **Varias instancias:** cada instancia de `app` tiene su propia cola y sus trabajadores; con 2 instancias el paralelismo hacia el proveedor es el doble.
- Fuera de alcance por ahora: cola duradera, eventos de entrega de Cloudflare (Queues), correo HTML y remitente por institución.

### 13.7 Correos que envía la plataforma

| Correo | Cuándo | Contenido |
|---|---|---|
| Bienvenida al administrador | Al crear una institución (registro o portal) | URL de acceso y correo con el que entrar |
| Bienvenida a una cuenta | Al crear un usuario desde Administración (casilla marcada por defecto) | Usuario, correo y enlace «crear contraseña» válido `app.auth.welcome-link-ttl` (7 días); nunca la contraseña temporal |
| Recuperar contraseña | «¿Olvidaste tu contraseña?» en el acceso | Enlace válido 1 hora, un solo uso; silencioso si la cuenta no existe |
| Contraseña cambiada | Tras recuperar o cambiar la contraseña | Aviso de seguridad con enlace a `/forgot-password` |
| Notificaciones | Foro, insignias, aviso de prueba (§14) | Según las preferencias de cada persona |

Prueba de extremo a extremo tras configurar el proveedor: crear un usuario de prueba con tu correo → abrir el enlace de bienvenida y elegir contraseña → entrar → comprobar el aviso de cambio → cerrar sesión y usar «¿Olvidaste tu contraseña?».

## 14. Notificaciones (módulo `notification`, V17)

Decisiones: `memory/decisions/0037-aviso-persistido-correo-derivado.md` y `0038-sondeo-en-lugar-de-tiempo-real.md`.
Spec: `docs/superpowers/specs/2026-10-11-notificaciones-diseno.md`. Plan: `docs/superpowers/plans/2026-10-11-notificaciones.md`.

**Qué hace:** los módulos publican avisos con `Notifications.publish`; cada destinatario recibe una fila en la campana de la cabecera (`/notifications` muestra la lista completa) y, según sus preferencias, un correo inmediato por el módulo `mail`. Cada usuario elige en `/profile/notifications` el modo por tipo (todo, solo campana o nada) y puede silenciar cursos.

**Migración aditiva:** `V17__notifications.sql` crea `notification` y `notification_preference` (RLS forzada, sin cambios en tablas existentes); una versión anterior de la aplicación simplemente las ignora. No hay variables obligatorias nuevas.

### 14.1 Propiedades de arranque (`app.notifications`)

No son editables en el portal.

| Propiedad | Variable (enlace relajado de Spring) | Por defecto |
|---|---|---|
| `app.notifications.retention` | `APP_NOTIFICATIONS_RETENTION` | `90d` |
| `app.notifications.max-email-per-publish` | `APP_NOTIFICATIONS_MAX_EMAIL_PER_PUBLISH` | `1500` |
| `app.notifications.default-page-size` | `APP_NOTIFICATIONS_DEFAULT_PAGE_SIZE` | `20` |
| `app.notifications.max-page-size` | `APP_NOTIFICATIONS_MAX_PAGE_SIZE` | `50` |
| `app.notifications.unread-cap` | `APP_NOTIFICATIONS_UNREAD_CAP` | `100` (el contador de la campana se muestra como «N+» al superarlo) |
| `app.notifications.cleanup-delay` | `APP_NOTIFICATIONS_CLEANUP_DELAY` | `PT24H` |
| `app.notifications.cleanup-initial-delay` | `APP_NOTIFICATIONS_CLEANUP_INITIAL_DELAY` | `PT10M` |

Un valor no positivo, o un `default-page-size` mayor que `max-page-size`, impide arrancar.

### 14.2 Probar de punta a punta

Con el módulo de correo ya configurado (Cloudflare o Brevo, §13): inicia sesión como administrador de la institución, abre `/profile/notifications` y pulsa **«Enviar aviso de prueba»** (solo lo ven los administradores; el aviso va siempre al propio usuario). Debe aparecer un aviso en la campana (hasta 60 s después, ver 14.4) y llegar un correo a la dirección del administrador. Si el proveedor de correo sigue en `log`, solo se registra en el log y la campana funciona igual.

### 14.3 Comprobación

`API=https://api.<dominio> ./infra/smoke-notifications.sh`: sin sesión, `GET /api/tenant/notifications/unread-count` y `/preferences` deben responder 401. Con `USER_TOKEN=<token de acceso de un usuario de institución>` además exige que `unread-count` devuelva `"count"` y `preferences` devuelva `"types"`; el script nunca imprime el token.

### 14.4 Límites y consecuencias conocidas

- **Tope de correos por publicación:** un `publish` pide como máximo `max-email-per-publish` (1500) correos inmediatos; el resto de destinatarios recibe solo el aviso en la campana y se registra un aviso en el log. La cola de correo tiene 2000 plazas (`app.mail.send.queue-capacity`, §13.5): el tope deja 500 de margen para otros correos (recuperación de contraseña, altas). Si ese margen se queda corto, baja el tope o sube la capacidad de la cola.
- **Correo derivado y sin reintentos:** el correo sale tras el commit del productor y es de mejor esfuerzo; un fallo se registra con el id de usuario, el código del tipo y la clase de la excepción (no la dirección) y solo se reintenta ante 429 o 5xx del proveedor. Hereda las limitaciones de §13.6.
- **Retención:** una tarea diaria (primera ejecución 10 min tras arrancar) borra, institución por institución, los avisos de más de 90 días. `app.scheduling.enabled=false` la apaga.
- **Fuera del respaldo:** `notification` y `notification_preference` no forman parte del respaldo de la institución; al restaurar, los usuarios recuperan las preferencias por defecto y no hay avisos previos.
- **Sin productores hasta el foro:** la campana está vacía salvo por el aviso de prueba. Es lo esperado.
- **Sondeo cada 60 s:** el contador se pide cada 60 s (en pausa con la pestaña oculta; también al volver a ella, al abrir el panel y al marcar avisos), así que un aviso nuevo puede tardar hasta un minuto en aparecer.
- **Idioma:** los textos de cada aviso se generan al leerlos en el idioma de la sesión (claim del token; si falta, `Accept-Language`), por lo que un cambio de idioma se ve en el siguiente refresco del token o inicio de sesión. El correo usa el idioma guardado del destinatario.

## 15. Comunidad del curso (módulo `forum`, V18)

Decisiones: `memory/decisions/0039-foro-motor-con-espacios.md`, `0040-lectura-por-marca-de-agua.md` y `0041-moderacion-posterior.md`.
Spec: `docs/superpowers/specs/2026-10-12-comunidad-del-curso-diseno.md` (enmiendas en §14). Plan: `docs/superpowers/plans/2026-10-12-comunidad-del-curso.md`. Rama `feature/foro-comunidad`.

**Qué hace:** un muro de conversación por curso (`/courses/{id}/community`): cuatro categorías fijas, temas, respuestas en 2 niveles, reacciones, no leídos, adjuntos en S3, búsqueda de texto completo y moderación posterior. Publica avisos por el módulo `notification` (§14): `forum.announcement`, `forum.reply` y `forum.moderated`. Al terminar el curso queda en solo lectura y un administrador puede reactivarlo.

**Migración aditiva:** `V18__forum.sql` crea `forum_space`, `forum_topic`, `forum_post`, `forum_reaction`, `forum_read`, `forum_report` y `forum_attachment` (RLS forzada, sin `GRANT`), amplía el propósito de `asset` con `FORUM_ATTACHMENT` y da las capabilities `forum:*` a los roles existentes. Una versión anterior de la aplicación ignora las tablas nuevas. **No hay migración inversa**: deshacer = restaurar el `pg_dump` del paso 1 con el backend anterior.

### 15.1 Antes de desplegar

1. Respaldo: `pg_dump` en el CT 103 (`/root/backups/pre-v18-<fecha>.dump`), como antes de V16 y V17.
2. Probar **V18 sobre una copia de la base de producción** (V17 → V18) antes de tocar producción. Comprobar que el *backfill* dio capabilities `forum:*` a los roles existentes **por arquetipo**: `STUDENT` recibe `forum:view` y `forum:post`; `TEACHER` y `EDITING_TEACHER`, además `forum:announce` y `forum:moderate`; `MANAGER`, todas (incluida `forum:reopen`). El *backfill* filtra siempre por `tenant_id` porque el dueño de la migración (`aulas`) es superusuario y no está sujeto a RLS: verifica que cada institución solo recibió filas propias y que el recuento por rol coincide con lo esperado.
3. Confirmar que `aulas_app` sigue sin ser superusuario ni saltarse la RLS y que puede leer y escribir las tablas nuevas por los privilegios por defecto:

   ```sql
   SELECT rolname, rolsuper, rolbypassrls FROM pg_roles WHERE rolname IN ('aulas', 'aulas_app');
   SELECT relname, relrowsecurity, relforcerowsecurity FROM pg_class WHERE relname LIKE 'forum\_%' AND relkind = 'r' ORDER BY 1;
   ```

### 15.2 Orden de despliegue

1. Reconstruir y arrancar el backend (`app` ×2 y `platform-app`): Flyway aplica V18 (17 → 18).
2. Reconstruir y redesplegar los **dos Workers** del frontend (`aulasvirtuales-frontend` y `aulasvirtuales-admin`) con `pnpm build` + `pnpm cf:build` (§3): las rutas nuevas están bajo `/tenant/courses/[id]/community`.
3. Humo (15.5).

### 15.3 Propiedades de arranque

No son editables en el portal. Las variables salen del enlace relajado de Spring, salvo la del tope de adjuntos, que tiene variable propia.

| Propiedad | Variable | Por defecto |
|---|---|---|
| `app.forum.edit-window` | `APP_FORUM_EDIT_WINDOW` | `PT15M` (el autor edita o borra hasta 15 min después, o mientras el mensaje no tenga respuestas) |
| `app.forum.report-retention` | `APP_FORUM_REPORT_RETENTION` | `P90D` (se borran los reportes **resueltos**; los pendientes no se borran nunca) |
| `app.forum.cleanup-delay` | `APP_FORUM_CLEANUP_DELAY` | `PT24H` |
| `app.forum.cleanup-initial-delay` | `APP_FORUM_CLEANUP_INITIAL_DELAY` | `PT10M` |
| `app.forum.default-page-size` | `APP_FORUM_DEFAULT_PAGE_SIZE` | `20` |
| `app.forum.max-page-size` | `APP_FORUM_MAX_PAGE_SIZE` | `50` |
| `app.storage.forum.max-attachment-bytes` | `S3_FORUM_MAX_ATTACHMENT_BYTES` | `10485760` (10 MiB; el efectivo nunca supera `app.storage.material.max-upload-bytes`) |

Un valor no positivo, o un `default-page-size` mayor que `max-page-size`, impide arrancar. La limpieza periódica (reportes resueltos de más de 90 días y adjuntos huérfanos `READY` de más de 24 h que ningún mensaje referencia, cada uno bajo el bloqueo asesor de adjuntar y tras volver a comprobarlo) corre por institución; `app.scheduling.enabled=false` la apaga. Los adjuntos `PENDING` abandonados los barre el trabajo de assets ya existente. Borrar un curso borra su comunidad en cascada y el módulo limpia los assets de los adjuntos al recibir `CourseDeleted`.

Tipos de adjunto: png, jpeg, webp, gif, pdf y texto plano; ningún vídeo ni SVG (422 `ASSET_INVALID`). Los vídeos de la comunidad son enlaces de YouTube.

### 15.4 Presupuesto de bundle (300 KB gzip por ruta)

Medido por `pnpm build` en el árbol final (Task 15, sin cambios posteriores de frontend): **pasa**. La ruta más pesada sigue siendo `/tenant/admin/site` con **298 KB (222 inicial + 76 diferido), margen de 2 KB**; es anterior a esta funcionalidad (297 KB antes) y no la toca. Rutas nuevas de la comunidad: tema 241 KB, moderación 238 KB, muro 238 KB y búsqueda 235 KB. `/tenant/courses/[id]` pasó de 282 a 283 KB (solo el enlace «Comunidad»). El gate comprueba todas las rutas y falla con la peor, pero solo imprime las 10 más pesadas; los pesos de la comunidad salen de una copia del script que imprime las rutas nuevas. El margen de 2 KB deja poco hueco para cualquier cambio del shell o de `/tenant/admin/site`.

### 15.5 Comprobación

`API=https://api.<dominio> [USER_TOKEN=<token de acceso de un usuario de institución> COURSE_ID=<uuid de un curso donde sea miembro>] ./infra/smoke-forum.sh`. Solo hace `GET`; no escribe nada.

- Sin sesión: `GET /api/tenant/courses/<uuid>/forum/space` y `/forum/topics` deben responder 401.
- Con `USER_TOKEN` y `COURSE_ID`: `forum/space` devuelve `"writable"` y `"canPost"`, y `forum/topics` devuelve `"items"`. El script nunca imprime el token.
- Si da 404 sin sesión, puede faltar la cabecera `X-Forwarded-Host` (resolución del tenant por host), como en `smoke-notifications.sh`.

Prueba manual: como docente, abrir un curso → «Comunidad» → «Nuevo tema» en «Anuncios»; el alumno matriculado debe recibir el aviso en la campana (hasta 60 s, §14.4) y el correo si hay un proveedor de correo configurado (§13). Como alumno, publicar con un adjunto, reaccionar, reportar; como docente, ocultar y comprobar que el alumno ve el marcador. Comprobar también las capabilities en roles existentes (`forum:view`, `forum:post`, `forum:announce`, `forum:moderate`, `forum:reopen`) con una consulta como `aulas` filtrando por `tenant_id`.

### 15.6 Límites y consecuencias conocidas

- **Sin cuota ni límite de subida por usuario o institución:** `QuotaService` solo cuenta `COURSE_MATERIAL`. Quien tiene `forum:post` puede pedir tickets de subida repetidamente (10 MiB cada uno). Las subidas abandonadas o sin mensaje las barre la limpieza (arriba), pero no hay tope mientras existan. Pendiente de decisión de producto (`memory/tasks/backlog.md`).
- **Fuera del respaldo de la institución:** las tablas `forum_*` están en `BackupFlowTest.excluded`; al restaurar, la comunidad no vuelve.
- **La política de URLs puede rechazar contenido legítimo:** `SafeUrlPolicy` (heredada de la portada) rechaza cualquier `<` seguido de letra y las secuencias `]:` y `][`. Un mensaje con `List<String>`, `if x<y` o un enlace de referencia es rechazado con 422. Afecta sobre todo a cursos de programación; es una decisión de producto pendiente.
- **Borrar un tema (mensaje raíz) lo hace el autor y se lleva las respuestas ajenas:** al borrar el mensaje raíz de su tema (si ningún mensaje del tema está oculto), desaparecen también las respuestas, reacciones y adjuntos de otros usuarios, y los avisos de respuesta ya enviados enlazan a un 404. Es lo que mandan la spec y el plan; revisar con producto.
- **Mientras el contenido está oculto, su autor no puede borrarlo** (así no se pierde la evidencia de un reporte); tampoco puede borrar la raíz de un tema que contenga algún mensaje oculto. Un moderador sí.
- **Avisos y raíz oculta:** con la raíz oculta o eliminada, `forum.reply` no se envía y `forum.moderated` no cita el título (cita el extracto del propio mensaje del destinatario), así el título no llega por la campana ni por correo a quien ya no lo ve.
- **Sin tiempo real:** el muro se refresca al volver a la pestaña (campana: sondeo de 60 s, §14.4).
- **Anuncios masivos:** hereda el tope de 1500 correos inmediatos por publicación (§14.4); el resto recibe solo la campana.

## 16. Foro académico (actividad del curso, V19)

Decisiones: `memory/decisions/0042-motor-del-foro-por-espacio-y-actividad.md`, `0043-responde-primero-filtro-de-lectura.md` y `0044-informe-de-participacion-y-csv.md`.
Spec: `docs/superpowers/specs/2026-10-12-foro-academico-diseno.md` (enmiendas en §14). Plan: `docs/superpowers/plans/2026-10-12-foro-academico.md`. Rama `feature/foro-academico` (base `main` en `d8ce499`). Requiere la comunidad (§15, V18) ya desplegada.

**Qué hace:** un ítem `FORUM` en las secciones del material: una actividad con consigna, política de participación (`OPEN`, `SINGLE_DEBATE`, `ONE_PER_STUDENT`, `RESPOND_FIRST`), fecha límite blanda (`due_at`, solo marca «tarde») y de cierre (`close_at`, solo lectura), respuesta aceptada, informe de participación con exportación CSV y avisos (`forum.due-reminder`, `forum.activity-closed`, `forum.answer-accepted`). Páginas `/courses/{id}/community/activities/{itemId}` (y `/{topicId}`, `/participation`).

**Migración aditiva y que toca tablas existentes:** `V19__forum_activity.sql` crea `forum_activity` (RLS forzada, sin `GRANT`), amplía `forum_space.kind` a `WALL`/`ACTIVITY`, **sustituye `UNIQUE(course_id)` por el índice único parcial `forum_space_wall_uq`** (`WHERE kind = 'WALL'`), añade `forum_post.accepted_at/accepted_by` (con índice único parcial por tema) y `forum_topic.seed`, y hace **`DROP`/`ADD` de `course_item_kind_check` y de `course_item_kind_ck`** para admitir `FORUM`. No hay *backfill* ni capabilities nuevas (se usan `forum:*` y `course:update`). **No hay migración inversa**: deshacer = restaurar el `pg_dump` del paso 1 con el backend anterior. Una versión anterior de la aplicación no entiende los ítems `FORUM`: no mezclar versiones tras crear una actividad.

### 16.1 Antes de desplegar

1. Respaldo: `pg_dump` en el CT 103 (`/root/backups/pre-v19-<fecha>.dump`), como antes de V16, V17 y V18.
2. Probar **V19 sobre una copia de la base de producción** (V18 → V19) antes de tocar producción. Como `course_item` ya tiene filas, comprobar que el `ADD CONSTRAINT course_item_kind_ck` valida contra todas las filas existentes (si fallara, Flyway se detiene sin aplicar nada) y que el índice parcial funciona:

   ```sql
   SELECT conname FROM pg_constraint WHERE conrelid = 'course_item'::regclass AND conname LIKE 'course\_item\_kind%';
   SELECT indexname, indexdef FROM pg_indexes WHERE tablename = 'forum_space';
   SELECT kind, count(*) FROM forum_space GROUP BY kind;   -- solo WALL antes de crear actividades
   SELECT relname, relrowsecurity, relforcerowsecurity FROM pg_class WHERE relname = 'forum_activity';
   ```
3. Confirmar que `aulas_app` sigue sin ser superusuario ni saltarse la RLS (`SELECT rolname, rolsuper, rolbypassrls FROM pg_roles WHERE rolname IN ('aulas', 'aulas_app');`) y que puede leer y escribir `forum_activity` por los privilegios por defecto.

### 16.2 Orden de despliegue

1. Reconstruir y arrancar el backend (`app` ×2 y `platform-app`): Flyway aplica V19 (18 → 19). Con dos instancias, Flyway serializa la migración; arrancar una y esperar el readiness.
2. Reconstruir y redesplegar los **dos Workers** del frontend (`aulasvirtuales-frontend` y `aulasvirtuales-admin`) con `pnpm build` + `pnpm cf:build` (§3), con `CLOUDFLARE_ACCOUNT_ID` si wrangler ve varias cuentas.
3. Humo (16.5).

### 16.3 Propiedades de arranque

Se suman a las de §15.3 (`app.forum.*`); no son editables en el portal.

| Propiedad | Variable | Por defecto |
|---|---|---|
| `app.forum.activity-tick` | `APP_FORUM_ACTIVITY_TICK` | `PT15M` (cadencia del trabajo de recordatorio y cierre; recorre las instituciones) |
| `app.forum.activity-initial-delay` | `APP_FORUM_ACTIVITY_INITIAL_DELAY` | `PT1M` |
| `app.forum.reminder-lead` | `APP_FORUM_REMINDER_LEAD` | `PT24H` (antelación del recordatorio respecto a `due_at`) |

Un `activity-tick` no positivo impide arrancar. Los avisos se reclaman con un `UPDATE` atómico (`reminder_sent_at`, `closed_notified_at`), así que dos instancias no duplican; no hay ShedLock. La precisión de un recordatorio o cierre es la del tick (hasta 15 min de retraso). `app.scheduling.enabled=false` apaga el trabajo, y `platform-app` ya lo tiene apagado. Subir el tick reduce la carga pero retrasa los avisos.

### 16.4 Presupuesto de bundle (300 KB gzip por ruta)

Medido por `pnpm build` en el árbol final (tras la ola de invariantes: las 10 rutas más pesadas no cambian; las cifras de las rutas de la comunidad son las de `15adbc3`): **pasa**. La ruta más pesada sigue siendo `/tenant/admin/site` con **298 KB (222 inicial + 76 diferido), margen de 2 KB**, anterior a esta funcionalidad y que no la toca. La ruta del curso `/tenant/courses/[id]` pasó de 283 a **290 KB** (246 inicial + 44 diferido; margen 10 KB) por los cambios de material de esta rama (ítem `FORUM`). Rutas nuevas: tema de la actividad 248 KB, participación 244 KB, actividad 242 KB (el tema del muro también 242 KB); muro y moderación 239 KB y búsqueda 236 KB. El gate comprueba todas las rutas pero solo imprime las 10 más pesadas; los pesos de las rutas de la comunidad salen de una copia del script que filtra por `community`. Si `/tenant/courses/[id]` o el shell crecen, el margen de `/tenant/admin/site` (2 KB) es el primero en romperse.

### 16.5 Comprobación

`API=https://api.<dominio> [USER_TOKEN=<token de acceso> COURSE_ID=<uuid de un curso donde sea miembro> ITEM_ID=<uuid de un ítem FORUM publicado de ese curso>] ./infra/smoke-forum.sh`. Solo hace `GET`; no escribe nada.

- Sin sesión: además de `forum/space` y `forum/topics`, `forum/activities/by-item/<uuid>` y `forum/spaces/<uuid>/space` deben responder 401.
- Con `USER_TOKEN` y `COURSE_ID`: lo de §15.5. Con además `ITEM_ID`: `forum/activities/by-item/$ITEM_ID` devuelve `"spaceId"` y `"policy"`, y `forum/spaces/{spaceId}/space` devuelve `"writable"` y el tipo `ACTIVITY`. El script nunca imprime el token.
- Si da 404 sin sesión, puede faltar la cabecera `X-Forwarded-Host`, como en `smoke-notifications.sh`.

Prueba manual (crea datos; en un curso de prueba): como docente, en «Contenido» añadir «Foro» con política `RESPOND_FIRST` y una fecha límite próxima; publicarlo. Como alumno sin participar, abrir la actividad: solo ve la consigna; responder en el tema semilla y comprobar que aparecen las demás respuestas. Como docente, «Participación» y «Descargar CSV» (abrir en Excel: acentos bien, sin fórmulas); como autor del tema o moderador, «Marcar como aceptada» y ver el aviso al autor de la respuesta; tras el cierre, comprobar el solo lectura (409) y el aviso de cierre en la campana (hasta 15 min + 60 s de sondeo).

### 16.6 Límites y consecuencias conocidas

- **Sin calificación, finalización ni grupos:** la participación por estudiante queda lista para engancharlos; hoy es solo un informe.
- **Respaldo parcial de las actividades:** el respaldo de la institución **sí** incluye el ítem `FORUM` (`course_item` lo respalda el material con todos sus tipos), pero **no** `forum_activity` ni `forum_space`/`forum_*` (están en `BackupFlowTest.excluded`). Tras restaurar, el ítem `FORUM` reaparece en el material, pero `GET /forum/activities/by-item/{itemId}` responde **404** (la página de la actividad no carga) y no se puede volver a crear la actividad sobre ese ítem. Solución: borrar el ítem huérfano y crear una actividad nueva (se pierden consigna, configuración y mensajes, que no estaban en el respaldo). Incluir la actividad en el respaldo es una decisión de producto pendiente (`memory/tasks/backlog.md`).
- **La consigna no se borra:** la raíz del tema semilla (`SINGLE_DEBATE`, `RESPOND_FIRST`) devuelve 409 `FORUM_POLICY` a cualquiera (también a quien modera) y no ofrece «Eliminar»; para quitar la actividad se borra su ítem del material (borra el espacio en cascada). Ocultarla sigue permitido (es moderación).
- **Fechas ya pasadas al crear o editar:** una `due_at`/`close_at` ≤ ahora al crear, o que al editar **cambia** a un instante ≤ ahora, pone su marca (`reminder_sent_at`/`closed_notified_at`) en la misma escritura: no se envía recordatorio ni «Actividad cerrada» por ellas. Guardar la actividad con las mismas fechas no toca las marcas (un cierre natural aún sin avisar se avisa en la siguiente pasada). Una fecha futura no borra una marca existente: reabrir una actividad ya avisada no repite el aviso.
- **Estado y respuesta aceptada:** `state` es `CLOSED` siempre que el espacio no es escribible (también con el curso terminado y sin reactivar). Las marcas de respuesta aceptada (`accepted`, `resolved`, `acceptedAnswers` del informe) solo se muestran con `acceptAnswers` encendido: apagarlo las oculta sin borrarlas y volver a encenderlo las muestra; quitarlas exige la opción encendida.
- **Avisos con precisión de 15 min** (`activity-tick`); un cierre ocurrido con la actividad sin publicar se reclama en silencio (no avisa al publicarla después); editar `due_at` no reinicia el recordatorio ya enviado.
- **`reopened_at` no anula `close_at`:** reactivar el curso (§15) no reabre una actividad cerrada por su fecha; hay que mover o quitar `close_at` editando la actividad.
- **El informe cuenta ocultos y no eliminados** y está limitado a 20 000 filas en el CSV (422 `FORUM_REPORT_TOO_LARGE`); la paginación del informe ordena todo el roster (O(matrícula)).
- **`PUT` de la actividad reemplaza las fechas:** un cuerpo sin ellas las borra (la interfaz siempre las envía).
- **`RESPOND_FIRST`:** residuos aceptados documentados en `0043` (una consulta de permisos por estudiante al anunciar; un docente sin `forum:moderate` se trata como estudiante).
- **Heredados de §15.6:** sin cuota de subida, rechazo de `<letra`, `]:` y `][`, borrado de la raíz por su autor.

## 17. Gamificación: insignias del foro (módulo `gamification`, V20)

Decisión: `memory/decisions/0046-insignias-por-eventos-del-foro.md`. Spec: `docs/superpowers/specs/2026-10-12-gamificacion-diseno.md` (enmiendas en §13). Plan: `docs/superpowers/plans/2026-10-12-gamificacion.md`. Rama `feature/gamificacion` (base `main` en `a08b850`). Requiere la comunidad (§15, V18) y el foro académico (§16, V19) ya desplegados.

**Qué hace:** tres insignias fijas y privadas (`FIRST_PARTICIPATION`, `ON_TIME_5`, `ACCEPTED_ANSWER`), concedidas por eventos del foro académico. El estudiante las ve en «Mis insignias» del perfil y recibe un aviso `gamification.badge-earned` (en la campana por defecto; el estudiante puede optar por correo en sus preferencias); el docente ve cuáles tiene cada estudiante en la columna «Insignias» del informe de participación. Sin ajustes ni propiedades de arranque nuevas, sin capabilities nuevas ni script de humo nuevo.

**Migración aditiva:** `V20__gamification.sql` crea `badge_award` y `activity_mark` (RLS forzada, sin `GRANT`: privilegios por defecto). No toca tablas existentes, no hay *backfill* ni FK a `forum`/material. **No hay migración inversa**: deshacer = restaurar el `pg_dump` del paso 1 con el backend anterior (el backend anterior ignora las tablas nuevas).

### 17.1 Antes de desplegar

1. Respaldo: `pg_dump` en el CT 103 (`/root/backups/pre-v20-<fecha>.dump`), como antes de V16 a V19.
2. Desplegar antes V18 y V19. Probar **V20 sobre una copia de la base** (V19 → V20) y comprobar:

   ```sql
   SELECT relname, relrowsecurity, relforcerowsecurity FROM pg_class WHERE relname IN ('badge_award', 'activity_mark');
   SELECT rolname, rolsuper, rolbypassrls FROM pg_roles WHERE rolname IN ('aulas', 'aulas_app');
   ```
   Ambas tablas con RLS activa y forzada; `aulas_app` ni superusuario ni `bypassrls`, con lectura y escritura sobre las dos tablas por los privilegios por defecto.

### 17.2 Orden de despliegue

1. Reconstruir y arrancar el backend (`app` ×2 y `platform-app`): Flyway aplica V20 (19 → 20). Con dos instancias, Flyway serializa la migración; arrancar una y esperar el readiness.
2. Reconstruir y redesplegar los **dos Workers** del frontend (`aulasvirtuales-frontend` y `aulasvirtuales-admin`) con `pnpm build` + `pnpm cf:build` (§3), con `CLOUDFLARE_ACCOUNT_ID` si wrangler ve varias cuentas.
3. Comprobación (17.4).

### 17.3 Presupuesto de bundle (300 KB gzip por ruta)

Medido por `pnpm build` en el árbol final de la rama: **pasa**. La ruta más pesada sigue siendo `/tenant/admin/site` con **298 KB (222 inicial + 76 diferido), margen de 2 KB**, anterior a esta funcionalidad y que no la toca. `/tenant/profile` (con «Mis insignias») mide **280 KB** (223 inicial + 57 diferido; margen 20 KB). La ruta de participación mide **244 KB** (cifra del informe de la Tarea 6; el gate solo imprime las 10 más pesadas). Si el shell o `/tenant/courses/[id]` (290 KB) crecen, el margen de 2 KB de `/tenant/admin/site` es el primero en romperse.

### 17.4 Comprobación

No hay script de humo: la API de insignias exige sesión y datos de un curso. Prueba manual (crea datos; en un curso de prueba con una actividad de foro): como estudiante, publicar en la actividad y comprobar el aviso «insignia» en la campana (tras el sondeo de 60 s) y «Mis insignias» en el perfil; como docente, la columna «Insignias» del informe de participación muestra la insignia del estudiante, y el docente no gana ninguna al publicar. En el registro de la aplicación no debe aparecer el descarte de concesiones (`BadgeDispatcher`) en uso normal.

### 17.5 Límites y consecuencias conocidas

- **Evento perdido sin reconciliación:** la concesión corre en una cola en memoria (2 trabajadores, capacidad 1000). Con la cola llena, al apagar con tareas pendientes o si la concesión falla, el evento se descarta (se registra el tipo y el id del mensaje) y no se recupera: quien lo merecía no recibe la insignia. Reconciliación en `memory/tasks/backlog.md`.
- **Aviso fallido = progreso perdido:** el aviso y la insignia van en una transacción; si el aviso falla se revierte también la marca «a tiempo» de esa actividad, hasta que la persona vuelva a participar en ella.
- **Vista del docente:** `forum:moderate` o `course:update` en el curso (sin exigir estar matriculado, a diferencia del informe de participación); máximo 5 000 estudiantes, truncado en silencio.
- **Las insignias no se respaldan:** `badge_award` y `activity_mark` están excluidas del respaldo de la institución; una restauración no las devuelve (coherente con las tablas del foro).
- **Por persona e institución, nunca revocadas:** borrar la actividad o el curso no quita la insignia; el nombre en el aviso queda en el idioma del destinatario al conceder; `first_post_at` es la hora de la concesión.
- **Docentes y moderadores no ganan insignias.** El umbral de «A tiempo» (5) es una constante de código.

## 18. Comentarios anclados a un segundo del vídeo (módulo `forum`, V21)

Decisión: `memory/decisions/0047-comentarios-de-video-sobre-el-motor-del-foro.md`. Spec: `docs/superpowers/specs/2026-10-13-comentarios-en-video-diseno.md` (enmiendas en §12). Plan: `docs/superpowers/plans/2026-10-13-comentarios-en-video.md`. Rama `feature/comentarios-video` (base `main` en `3ecaee4`). Requiere la comunidad (§15, V18) y el foro académico (§16, V19) ya desplegados.

**Qué hace:** en el visor de un vídeo alojado en S3 aparece, bajo el reproductor, el panel «Comentarios del vídeo»: cualquier matriculado con permiso de publicar comenta en el segundo actual, ve los comentarios ordenados por minuto y salta a uno con «Ir al minuto m:ss». Las respuestas disparan el aviso `forum.reply` con el enlace `/courses/{id}?item={itemId}&t={s}`. Sin ajustes ni propiedades de arranque nuevas, sin capabilities nuevas y sin script de humo.

**Migración aditiva:** `V21__forum_video.sql` hace DROP/ADD de `forum_space_kind_check` (admite `VIDEO`), añade la columna nullable `forum_topic.video_second` (CHECK 0..86399) y su índice parcial, y crea la tabla `forum_video` (RLS forzada, sin `GRANT`: privilegios por defecto). No hay *backfill*. **No hay migración inversa**: deshacer = restaurar el `pg_dump` del paso 1 con el backend anterior (el backend anterior ignora la tabla y la columna nuevas).

### 18.1 Antes de desplegar

1. Respaldo: `pg_dump` en el CT 103 (`/root/backups/pre-v21-<fecha>.dump`), como antes de V16 a V20.
2. **Orden de migraciones.** Flyway aplica en orden: V21 no depende funcionalmente de V20 (gamificación), pero si V20 aún no está en producción se aplicará junto con ella. **Comprobar si V20 ya está** (`SELECT max(version::int) FROM flyway_schema_history WHERE success;` o `memory/context/estado-actual.md`): V17 a V19 se desplegaron el 2026-10-12; que V20 esté desplegado no está confirmado. Si falta, seguir también §17.
3. Probar **V21 sobre una copia de la base de producción** (de V19 o V20 a V21) y comprobar:

   ```sql
   SELECT relname, relrowsecurity, relforcerowsecurity FROM pg_class WHERE relname = 'forum_video';
   SELECT conname, pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = 'forum_space_kind_check';
   SELECT rolname, rolsuper, rolbypassrls FROM pg_roles WHERE rolname IN ('aulas', 'aulas_app');
   ```
   `forum_video` con RLS activa y forzada; el CHECK de `forum_space.kind` con `WALL`, `ACTIVITY` y `VIDEO`; `aulas_app` ni superusuario ni `bypassrls`, con lectura y escritura sobre `forum_video` por los privilegios por defecto. El DROP/ADD del CHECK recorre `forum_space` (tabla pequeña): el bloqueo es breve.

### 18.2 Orden de despliegue

1. Reconstruir y arrancar el backend (`app` ×2 y `platform-app`): Flyway aplica V21. Con dos instancias, Flyway serializa la migración; arrancar una y esperar el readiness.
2. Reconstruir y redesplegar los **dos Workers** del frontend (`aulasvirtuales-frontend` y `aulasvirtuales-admin`) con `pnpm build` + `pnpm cf:build` (§3), con `CLOUDFLARE_ACCOUNT_ID` si wrangler ve varias cuentas.
3. Comprobación (18.4).

### 18.3 Presupuesto de bundle (300 KB gzip por ruta)

Medido por `pnpm build` en el árbol final de la rama: **pasa**. La ruta del curso, `/tenant/courses/[id]`, mide **289 KB en el gate** (límite 300). La más pesada sigue siendo `/tenant/admin/site` con **298 KB**, sin cambios y anterior a esta funcionalidad. **El gate no cuenta los `next/dynamic` anidados** (el panel bajo el visor, el hilo, el cuadro de respuesta): se midió una traza de red real (Playwright, `next start` con API simulada, transferencia gzip de `/_next/static/*.js`) en `/tenant/courses/[id]` como estudiante con un vídeo S3: carga de la página 263,1 KB; abrir el vídeo 270,9; expandir un hilo 276,6; pulsar «Responder» 283,2; abrir «Reportar» 284,5 ⇒ **peor flujo de un estudiante 284,5 KB**. Si se añade algo bajo el visor del vídeo, volver a medir con una traza de red.

### 18.4 Comprobación

Humo opcional con un ítem real: con la sesión de un matriculado (a través del BFF del tenant), `GET /api/tenant/courses/{courseId}/forum/video/by-item/{itemId}` de un ítem de vídeo S3 listo y publicado responde 200 con `{spaceId, durationSeconds, writable}` (la primera vez crea el espacio; repetirlo devuelve el mismo `spaceId`); con un ítem de Bunny, de YouTube o de otro tipo, 404. Sin sesión, 401. Prueba manual (crea datos; en un curso de prueba con un vídeo S3): como estudiante, abrir el vídeo, pulsar «Comentar en este momento», publicar, ver el comentario en la lista y pulsar su minuto para saltar; como docente, responder y comprobar que el estudiante recibe el aviso en la campana y que su enlace abre el vídeo en ese segundo; como docente, ocultar un comentario.

### 18.5 Límites y consecuencias conocidas

- **Solo vídeo S3.** Con Bunny o YouTube no hay panel (exigen `player.js` / la IFrame API; ver el ADR).
- **Duración desconocida:** la duración de un vídeo S3 puede ser `null`; entonces solo rige el máximo absoluto (86 399 s) y un comentario más allá del final real queda sin efecto al saltar.
- **Los comentarios no se respaldan:** `forum_video` y sus temas quedan fuera del respaldo de la institución; una restauración devuelve los ítems pero no los comentarios (coherente con el resto del foro).
- **Sin adjuntos** en los comentarios de vídeo (422), y **no se pueden fijar** (409 `FORUM_POLICY`).
- **Cambio de comportamiento de la API:** un `videoSecond` no nulo al crear un tema en el muro o en una actividad es 422 (antes se ignoraba); ningún cliente lo enviaba.
- **Sin eventos de gamificación** para los espacios de vídeo.
- **Un comentario oculto conserva el minuto** (`videoSecond`) aunque el título se anule.
- **Pendientes menores** (ticket de subida de adjuntos que aún acepta un espacio `VIDEO`, creación que no vuelve a comprobar S3/`READY`, mensaje genérico de 422 sobre la duración real, etc.): `memory/tasks/backlog.md` → «Comentarios en vídeo: pendientes y menores diferidos».
- **Bundle:** el gate no ve los diferidos anidados; cifras reales en 18.3.

## 19. Búsqueda semántica del foro (módulo `forum`, V22)

Decisión: `memory/decisions/0048-busqueda-semantica-del-foro-sin-pgvector.md`. Spec: `docs/superpowers/specs/2026-10-13-busqueda-semantica-diseno.md` (enmiendas en §12). Plan: `docs/superpowers/plans/2026-10-13-busqueda-semantica.md`. Rama `feature/busqueda-semantica` (base `main` en `c131727`). Requiere la comunidad (§15, V18), el módulo de IA con la sección de embeddings (§12, V16) y, por orden de migraciones, V20 (§17) y V21 (§18).

**Qué hace:** en la búsqueda de la comunidad del curso aparece el selector «Por palabras | Por significado». El modo «Por significado» busca mensajes por parecido de significado, con la misma visibilidad que la búsqueda por palabras. Un trabajo programado (cada 2 min, por institución) calcula los vectores de los mensajes visibles; no hay pantalla para actividades ni vídeos (el backend sí sirve sus rutas).

**Migración aditiva:** `V22__forum_embedding.sql` crea la tabla `forum_post_embedding` (RLS forzada), la función `forum_dot(real[], real[])` y los índices (incluido `forum_post_visible_recent_idx`). No hay *backfill* en la migración: el reindexado lo hace el trabajo programado. **No hay migración inversa**: deshacer = restaurar el `pg_dump` del paso 1 con el backend anterior (que ignora la tabla nueva).

### 19.1 Antes de desplegar

1. Respaldo: `pg_dump` en el CT 103 (`/root/backups/pre-v22-<fecha>.dump`).
2. **Orden de migraciones.** Flyway aplica en orden. **Comprobar el estado de V20 y V21 en producción** (`SELECT max(version::int) FROM flyway_schema_history WHERE success;` o `memory/context/estado-actual.md`); lo que falte se aplicará junto con V22 (seguir también §17 y §18).
3. Probar **V22 sobre una copia de la base de producción** y comprobar:

   ```sql
   SELECT relname, relrowsecurity, relforcerowsecurity FROM pg_class WHERE relname = 'forum_post_embedding';
   SELECT proname FROM pg_proc WHERE proname = 'forum_dot';
   SELECT indexname FROM pg_indexes WHERE indexname IN ('forum_post_embedding_space_idx', 'forum_post_visible_recent_idx');
   SELECT rolname, rolsuper, rolbypassrls FROM pg_roles WHERE rolname IN ('aulas', 'aulas_app');
   ```
   `forum_post_embedding` con RLS activa y forzada; `aulas_app` ni superusuario ni `bypassrls`, con lectura y escritura por los privilegios por defecto.

### 19.2 Orden de despliegue

1. Reconstruir y arrancar el backend (`app` ×2 y `platform-app`): Flyway aplica V22. Con dos instancias, Flyway serializa la migración; arrancar una y esperar el readiness.
2. Reconstruir y redesplegar los **dos Workers** (`aulasvirtuales-frontend` y `aulasvirtuales-admin`) con `pnpm build` + `pnpm cf:build` (§3), con `CLOUDFLARE_ACCOUNT_ID` si wrangler ve varias cuentas.
3. Comprobación (19.4).

### 19.3 Consumo de IA, privacidad y ajustes

**Advertencia: el consumo de IA empieza en el primer tick tras desplegar** (a los 2 min de arrancar). El reindexado inicial hace hasta un embed por mensaje visible y réplica en la primera tanda (con dos réplicas arrancando a la vez, la primera tanda puede costar el doble; para evitarlo, desactivar `app.forum.semantic.enabled=false` en una de ellas durante el reindexado), en lotes de 64, con un máximo de 256 por institución y tick; en comunidades grandes durará varios ticks. **El texto de los mensajes se envía al proveedor de IA configurado, y no hay opt-out por institución: una vez configurados los embeddings, se indexa el foro de todas las instituciones activas.** Los tokens de los embeddings se registran como 0, así que ese gasto no aparece en el uso de IA del portal.

**Apagarlo:** `app.forum.semantic.enabled=false` (en las dos instancias de `app`; reiniciar). Con eso el trabajo no embebe nada y la búsqueda semántica responde `UNAVAILABLE`; la búsqueda por palabras no cambia. Si el módulo de IA no tiene embeddings activos, el trabajo no hace nada.

Ajustes `app.forum.semantic.*` (todos con valor por defecto; documentados en `application.yml`):

| Propiedad | Defecto | Rango |
|---|---|---|
| `enabled` | `true` | |
| `tick` | `PT2M` | |
| `initial-delay` | `PT2M` | |
| `batch-size` | 64 | 1..256 |
| `max-per-tenant-per-tick` | 256 | >= 1 |
| `max-candidates` | 2000 | >= 1 |
| `min-similarity` | 0,30 | 0..1 |
| `limit` | 20 | 1..50 |
| `max-searches-per-user-per-minute` | 20 | 1..600 |

### 19.4 Comprobación

Humo opcional con la sesión de un matriculado (a través del BFF del tenant): `GET /api/tenant/courses/{courseId}/forum/search/semantic?q=<texto>` responde 200 con `{items, status}`; `NOT_READY` mientras el espacio no tenga vectores, `OK` después, `UNAVAILABLE` si la IA está apagada o falla. Sin sesión, 401. Prueba manual: en la búsqueda de la comunidad, elegir «Por significado», buscar por una idea (no por palabras exactas) y comprobar que aparece el mensaje con su rótulo de parecido («Muy parecido» o «Parecido»), y que la dirección lleva `?mode=semantic`.

### 19.5 Límites y consecuencias conocidas

- **Retraso de minutos** entre publicar o editar y poder encontrar el mensaje por significado.
- **Tope de candidatos:** `max-candidates` = 2000. En espacios con más de 2 000 mensajes con vector, los más antiguos no se encuentran por significado (la búsqueda por palabras sí). Rendimiento medido con 1 024 dimensiones: mediana de 0,27–0,30 s con el tope de 2 000 (p95 0,3–0,4 s); 5 000 candidatos 0,63 s de mediana y 0,78 s de p95. `forum_dot` queda sin uso en producción.
- **Cupo por persona:** 20 búsquedas por minuto por réplica; pasado el cupo, `UNAVAILABLE`.
- **Espera:** los 3 s de espera solo acotan el permiso de capacidad; el tiempo del proveedor (hasta 60 s, `ai.provider.timeout_ms`) no.
- **Costes conocidos del trabajo:** en régimen estable el SQL calcula el hash de cada mensaje visible de la institución en cada pasada (≈25 ms por 5 000 mensajes); el aplazamiento de mensajes veneno es por réplica, en memoria (tope compartido de 10 000) y se pierde al reiniciar.
- **Extracto** en texto plano; un texto como «a < b y c > d» pierde la parte entre los signos.
- **Textos largos:** las peticiones de embed por lote de `BedrockClient` llevan `"truncate":"END"` (corregido tras la rama de búsqueda semántica), así que el proveedor recorta en vez de rechazar el lote.
- **Pendientes menores:** `memory/tasks/backlog.md` → «Búsqueda semántica: pendientes y menores diferidos».
- **Bundle:** búsqueda 236 KB, ruta del curso 289 KB, `/tenant/admin/site` 298 KB (gzip, límite 300).

## 20. Cobros: planes de plataforma y PayPal (módulo `billing`, V27)

Spec: `docs/superpowers/specs/2026-10-14-cobros-a-planes-de-plataforma-diseno.md` (§14 pruebas, §15 despliegue, enmiendas en §17). Plan: `docs/superpowers/plans/2026-10-14-cobros-a-planes-de-plataforma.md`. Rama `feat/cobros-a-planes`.

**Qué hace:** cada institución tiene un plan (Gratis con tope de 5 usuarios y sin IA; Básico, Estándar y Pro de pago por tramos de usuarios; Comunidad sin tope, no contratable por la institución en V27; **desde V30, COMMUNITY es contratable: ver §24**). El plan limita el alta de usuarios y la IA (búsqueda semántica del foro e indexado). La institución contrata y cambia de plan con una suscripción de PayPal (mensual o anual con descuento), o el superadmin le regala un periodo con un cupón o una suscripción manual. Un repaso programado vence, avisa y concilia con PayPal. El portal gestiona planes, cupones, suscripciones, pagos y el reembolso manual, y la configuración de PayPal.

**Migración aditiva:** `V27__billing_plans.sql` crea seis tablas **globales y sin RLS a propósito** (`billing_plan`, `billing_coupon`, `tenant_subscription`, `billing_coupon_redemption`, `billing_payment`, `paypal_event`: son registros de dinero que el portal lista entre instituciones y no entran en el respaldo por institución), siembra el catálogo y concede la capability `billing:manage` al rol `admin` de cada institución. **No hay migración inversa automática**: ver 20.7.

### 20.1 Respaldo y prueba de V27 sobre una copia

1. Respaldo: `pg_dump` en el CT 103 (`/root/backups/pre-v27-<fecha>.dump`). Comprobar también el estado de las migraciones anteriores (`SELECT max(version::int) FROM flyway_schema_history WHERE success;`; V27 sigue a V26).
2. Probar **V27 sobre una copia de la base de producción** y comprobar:

   ```sql
   -- 5 planes, 4 activos (COMMUNITY existe pero inactivo). Tras V30: 5 activos (desde V30, COMMUNITY es contratable: ver §24)
   SELECT code, kind, max_users, monthly_price_cents, active FROM billing_plan ORDER BY sort_order;
   SELECT count(*) AS planes, count(*) FILTER (WHERE active) AS activos FROM billing_plan;
   -- billing:manage en todos los admin
   SELECT count(DISTINCT t.id) AS instituciones, count(DISTINCT rc.tenant_id) AS con_billing_manage
     FROM tenant t LEFT JOIN role_capability rc ON rc.tenant_id = t.id AND rc.capability_code = 'billing:manage';
   -- las seis tablas SIN RLS a propósito (relrowsecurity = false)
   SELECT relname, relrowsecurity, relforcerowsecurity FROM pg_class
    WHERE relname IN ('billing_plan','billing_coupon','tenant_subscription','billing_coupon_redemption','billing_payment','paypal_event');
   SELECT rolname, rolsuper, rolbypassrls FROM pg_roles WHERE rolname IN ('aulas', 'aulas_app');
   ```
   `billing_plan` con 5 filas (4 activas en V27; 5 una vez aplicada V30, que activa COMMUNITY: ver §24); `billing:manage` en todos los `admin`; las seis tablas con `relrowsecurity = false` (no es un olvido: una RLS aquí rompería el listado del portal); `aulas_app` ni superusuario ni `bypassrls`, con acceso por los privilegios por defecto. Las instituciones existentes no tienen suscripción: su plan efectivo es Gratis (tope de 5 usuarios, **también para las que ya tienen más**: no se les quita nada, pero no pueden añadir usuarios hasta contratar o recibir un plan; avisar antes de desplegar).

### 20.2 Variables

Todas viajan por `infra/compose.prod.yml` (con el valor por defecto de la tabla) y se fijan en `/opt/aulasvirtuales-env/.env`; están listadas en `infra/.env.example`. Tras cambiarlas hay que recrear `app` (y `platform-app` si la variable también le llega; comandos con `--env-file` y `--scale app=2` en §6.5.4). `APP_BILLING_ENFORCE_PLAN` llega a `app` y `platform-app`; las demás, solo a `app` (único con el repaso y el checkout activos).

| Variable | Valor por defecto | Uso |
|---|---|---|
| `PUBLIC_API_BASE_URL` | `https://api.${APP_BASE_DOMAIN}` | Base pública de la API: de ella sale la URL del webhook de PayPal (`<base>/api/webhooks/paypal`). Declarada en `app` y `platform-app` (`infra/compose.prod.yml`) y en `infra/.env.example`. Debe ser el host por el que PayPal alcanza la API pública. |
| `BILLING_PAYPAL_API_BASE_URL` | vacío | Solo pruebas: base de la API de PayPal (vacío = la del modo `sandbox`/`live`). En producción, vacío. |
| `SETTINGS_MASTER_KEY` | (obligatoria) | Cifra las credenciales de PayPal guardadas en el portal (como las de Bunny y correo). |
| `APP_BILLING_ENFORCE_PLAN` | `true` | Propiedad `app.billing.enforce-plan` (Spring la lee como variable de entorno por enlace relajado). `false` desactiva **todos** los límites del plan (tope de usuarios, IA, venta de cursos): el plan y el estado siguen siendo los reales pero no limitan. **No fijarla nunca en producción**; existe para pruebas y transiciones. |
| `APP_RATE_LIMIT_CHECKOUT_PER_MINUTE` | `10` | Propiedad `app.rate-limit.checkout-per-minute`: `POST /api/tenant/billing/checkout` por IP y minuto (cada uno crea una suscripción en PayPal). |
| `APP_BILLING_RECONCILE_DELAY` | `PT6H` | Propiedad `app.billing.reconcile-delay`: cadencia del repaso programado. |
| `APP_BILLING_RECONCILE_INITIAL_DELAY` | `PT5M` | Propiedad `app.billing.reconcile-initial-delay`: espera tras arrancar antes del primer repaso. |

Límites que **no** se configuran (constantes en el código): **10 suscripciones de PayPal por institución y hora** (429 `RATE_LIMITED` con `retryAfterSeconds`; se cuenta en BD, así que vale entre réplicas; reutilizar un pendiente no cuenta), además del tope por IP anterior, y **60 peticiones rechazadas (4xx, p. ej. firma inválida) por minuto y por IP** en `POST /api/webhooks/paypal`; los avisos verificados no gastan cupo (PayPal entrega las renovaciones en ráfaga, desde 2026-11-16).

### 20.3 Reconstruir y desplegar

1. Reconstruir y arrancar el backend (`app` ×2 y `platform-app`): Flyway aplica V27. Con dos instancias, Flyway serializa la migración; arrancar una y esperar el readiness.
2. Reconstruir y redesplegar los **dos Workers** (`aulasvirtuales-frontend` y `aulasvirtuales-admin`) con `pnpm build` + `pnpm cf:build` (§3), con `CLOUDFLARE_ACCOUNT_ID` si wrangler ve varias cuentas.
3. **Repaso programado y sesión de BD.** El repaso (`BillingReconciler`) corre sin transacción externa bajo un **candado consultivo de sesión** de Postgres (`pg_try_advisory_lock`), de modo que solo una réplica concilia a la vez. Eso exige que el *datasource* sea una conexión **directa o en modo sesión** a Postgres: con un *pooler* en modo transacción (PgBouncer `transaction`) el candado de sesión se pierde o se filtra entre clientes. El compose actual conecta directo a `postgres:5432`: no cambiarlo. `platform-app` tiene las tareas periódicas apagadas; el repaso corre en las réplicas de `app`.

### 20.4 Configurar PayPal en el portal

1. En `/console/settings/paypal` pegar las credenciales **sandbox** (Client ID y Secret de la app REST de PayPal), elegir el modo `sandbox`, pulsar «Probar» (obtiene un token; 10 por minuto) y «Registrar webhook». El portal muestra la URL del webhook (`webhookUrl`), que sale de `PUBLIC_API_BASE_URL`. Equivalente por API: `GET/PUT /api/platform/settings/paypal`, `POST .../test`, `POST .../webhook`.
2. En una institución de pruebas hacer un checkout (`/admin/billing`) con una cuenta *buyer* del sandbox de PayPal. Comprobar `ACTIVE` en `/console/billing/subscriptions` y el pago en `/console/billing/payments`.
3. **Sandbox y live son entornos distintos y no comparten nada:** los ids de producto, plan y webhook difieren por entorno. **Cambiar el modo o el Client ID con `PUT /api/platform/settings/paypal` reinicia el entorno:** el backend borra `paypal.product_id` y `paypal.webhook_id`, pone a NULL los ids de plan de PayPal (mensual y anual) de todos los planes y anota `paypal.environment.reset` en la auditoría (solo claves, sin secretos); la respuesta trae `webhookConfigured=false`. Cambiar solo el secreto, o reenviar los mismos valores, no reinicia nada. Pasos para pasar a `live`: (a) cambiar el modo y pegar el Client ID y el Secret reales; (b) pulsar «Probar»; (c) pulsar de nuevo **«Registrar webhook»** (obligatorio: el id del webhook quedó vacío); (d) el producto y los planes se crean solos, en PayPal live, con el primer checkout. **Las suscripciones ya creadas en el entorno anterior no se migran** (quedan huérfanas y su webhook ya no llega): hacer el cambio antes de que haya clientes reales suscritos, o cancelarlas antes.
4. El webhook se verifica contra PayPal con el cuerpo **original** recibido; un proxy que reescriba el cuerpo (reformatear el JSON) hace fallar la verificación con 401. El webhook **no pasa por el Worker ni por el BFF**: PayPal llama directo a la API pública (`PUBLIC_API_BASE_URL`), así que Caddy debe pasarlo tal cual y, si hay reglas WAF de Cloudflare delante de la API, deben permitir `POST /api/webhooks/paypal`. Registrarlo solo en la API pública (no en `admin-api`).

### 20.5 Vigilancia la primera semana

```sql
-- Eventos de PayPal que fallaron al procesarse o quedaron sin procesar
SELECT id, event_type, resource_id, received_at, processed_at, error FROM paypal_event
 WHERE error IS NOT NULL OR processed_at IS NULL ORDER BY received_at DESC LIMIT 50;
-- Suscripciones abiertas que llevan días sin avanzar
SELECT id, tenant_id, source, status, current_period_end, updated_at FROM tenant_subscription
 WHERE status IN ('PENDING','PAST_DUE') ORDER BY updated_at;
```

Revisar también `platform_audit` (acciones del portal de cobros), el log del repaso (cada 6 h) y que los avisos de vencimiento llegan a los administradores.

### 20.6 Comprobación

Humo: `TENANT=https://<slug>.aulasvirtuales.cloud API=https://api.aulasvirtuales.cloud ./infra/smoke-billing.sh` (`public/plans` y `tenant/billing` se prueban por el BFF de una institución: el host `api.` no resuelve institución; con `ADMIN_API=https://admin-api.aulasvirtuales.cloud PLATFORM_TOKEN=<token>` añade la comprobación de `settings/paypal` y la del cierre del portal). Comprueba que `public/plans` devuelve los planes con el descuento anual, que el webhook sin firma responde 401, que `tenant/billing` exige sesión y que `/api/platform/billing/**` no admite acceso anónimo (401/404; ojo: sin sesión responde 401 también si la app pública lo sirviera, así que esa comprobación sola no prueba que esté cerrado). Con `PLATFORM_TOKEN`, además, un token de plataforma contra la app pública debe rechazarse (401/403/404); un 200 indica que `PLATFORM_ADMIN_API_ENABLED_APP` sigue en `true` (§6), lo normal solo antes del corte.

### 20.7 Reversión (solo si nada se ha cobrado)

Si ya hay pagos de PayPal reales **no revertir**: las tablas son el único registro de lo cobrado. Si no:

1. Cancelar en PayPal las suscripciones de prueba que sigan abiertas.
2. **Parar `app` y `platform-app`** y ejecutar, con el rol dueño (superusuario en producción, para saltar la RLS de `role_capability`), **antes** de desplegar el backend anterior. Esto también descarta los cupones canjeados y las concesiones manuales (viven en `tenant_subscription`):

   ```sql
   BEGIN;
   DROP TABLE billing_payment;
   DROP TABLE billing_coupon_redemption;
   DROP TABLE paypal_event;
   DROP TABLE tenant_subscription;
   DROP TABLE billing_coupon;
   DROP TABLE billing_plan;
   DELETE FROM role_capability WHERE capability_code = 'billing:manage';
   DELETE FROM capability WHERE code = 'billing:manage';
   DELETE FROM flyway_schema_history WHERE version = '27';
   COMMIT;
   ```
3. Los ajustes `paypal.*` y `billing.*` de `platform_setting` pueden quedarse (el backend anterior los ignora).
4. Alternativa más simple: restaurar el `pg_dump` del paso 20.1 con el backend anterior.

### 20.8 Límites y consecuencias conocidas

- **Estado vía webhook:** el estado local se confirma por webhook; si PayPal no lo entrega, el repaso (cada 6 h) lo corrige leyendo PayPal antes de vencer una suscripción. Una baja pedida por la institución no cierra la suscripción local hasta que PayPal confirma la cancelación.
- **Una sola suscripción abierta por institución:** al activarse la primera, el resto de las abiertas de esa institución se retiran (PayPal primero, estado local solo tras confirmar).
- **Gracia:** una suscripción de PayPal `ACTIVE` (sin marca de baja) o `PAST_DUE` sigue concediendo el plan hasta el fin del periodo más los días de gracia (`billing.grace_days`, 7 por defecto); una `ACTIVE` marcada para cancelar al fin del periodo concede solo hasta `current_period_end`, sin gracia; cupones y suscripciones manuales, hasta `current_period_end`.
- **Cancelar un cambio programado:** la suscripción vigente ya estaba marcada para terminar al fin del periodo, así que la institución pasa a Gratis al terminar salvo que vuelva a contratar.
- **Cambios de plan:** mientras exista un cambio programado aprobado, un nuevo checkout responde 409 `BILLING_STATE`.
- **Comunidad:** en V27 existe pero inactivo (solo por asignación del superadmin); **desde V30, COMMUNITY es contratable: ver §24**.

## 21. Anthropic (Claude) en el gateway de IA (V28 y V29)

### 21.1 Cargar la clave en el portal
- Las claves nunca van en el repositorio ni en variables de despliegue: se cargan en el portal de plataforma, que las guarda cifradas.
- Plataforma → Inteligencia artificial → Proveedores → Anthropic: pegar la clave de API (y la URL base solo si se usa una distinta de la predeterminada) y guardar. Pulsar «Probar» y comprobar que responde bien.
- Plataforma → Inteligencia artificial → Modelos: V28 crea tres modelos Claude **inactivos**. Pulsar «Probar» en el que se vaya a usar, completar sus precios y activarlo.
- Plataforma → Inteligencia artificial → Asignaciones: en la sección de Chat (Profesores o Estudiantes), añadir el modelo Claude a la cadena (hasta 5: primario + 4 respaldos, en orden de preferencia). Embeddings no admite Claude ni cadena.

### 21.2 Comprobación
- Pestaña «Uso»: con carga alta, las llamadas que salten a un modelo de la cadena se cuentan como desbordadas (`spilloverCalls`); `circuitOpen` indica un breaker abierto.
- El despliegue no exige configuración previa y Claude queda sin uso hasta que se active y se asigne.
- **V28/V29 NO son aditivas:** V28 siembra filas `ANTHROPIC` en `ai_model` y V29 elimina `ai_assignment.fallback_model_id` (pasa a `ai_assignment_model`). El backend anterior falla en cada carga del catálogo de IA (`AiProvider.valueOf` sobre todas las filas y `SELECT fallback_model_id`), así que no se pueden ejecutar versiones antigua y nueva a la vez tras migrar.
- **Antes de desplegar:** tomar un `pg_dump`. **Durante el despliegue:** parar o reemplazar a la vez **todos** los contenedores `app` y `platform-app` (nada de convivencia de versiones tras la migración) o aceptar errores de IA durante el cambio.
- **Rollback:** restaurar el `pg_dump` con el backend anterior, o ejecutar el SQL inverso: volver a crear `ai_assignment.fallback_model_id`, rellenarlo desde `ai_assignment_model` (posición 1) y borrar las filas `ANTHROPIC` de `ai_model` (y luego redesplegar la versión anterior).

## 22. Vídeo S3 por el borde de Cloudflare (Worker `aulasvirtuales-media`)

Spec `docs/superpowers/specs/2026-10-14-video-s3-entrega-por-el-borde-diseno.md` · ADR [[0065-video-s3-entrega-por-el-borde]] · paquete `media-worker/`.
Sin migración. Sin configurar, la reproducción sigue siendo el GET prefirmado de R2 (§10): el despliegue es seguro en cualquier orden y el
rollback es quitar dos variables.

### 22.1 Requisitos
- Ya **no hace falta** que el bucket y los Workers estén en la misma cuenta de Cloudflare ni que sea R2: el Worker lee el bucket por la **API S3** con el secreto `STORAGE_S3` (JSON con endpoint, región, bucket, clave de **solo lectura** y estilo de ruta; §59.5) y no declara `r2_buckets`. Sin ese secreto, o con un JSON inválido, responde `503` sin llamar al almacén.
- Plan **Workers Paid** (cada `Range` del reproductor es una petición al Worker; el plan Free comparte 100 000/día con el frontend).
- No debe existir un registro DNS `media` en la zona: `wrangler deploy` crea el dominio personalizado y la ruta (`media.<dominio>/*`, más
  específica que el comodín del Worker público, igual que `admin`).
- Ninguna institución con slug `media` (el Worker taparía su host): `SELECT slug FROM tenant WHERE slug = 'media';` debe devolver 0 filas
  (a partir de esta versión el slug está reservado para altas y renombrados).
- El host público `s3.<dominio>` lo sirve este mismo Worker (var `PUBLIC_HOST`) y **solo** responde claves `t/<uuid>/pub/<año>/<uuid>`; `prv/` no sale por ahí (§0.5, §59): el Worker
  es la única vía anónima a los vídeos y exige el token.

### 22.2 Clave compartida y Worker
1. `openssl rand -hex 32` → la clave. Guárdala en el gestor de secretos; va en dos sitios y nunca en el repositorio.
2. `cd media-worker && pnpm install && pnpm test && pnpm typecheck`.
3. `pnpm wrangler login` (o `CLOUDFLARE_API_TOKEN`), `pnpm wrangler secret put MEDIA_SIGNING_KEY` (pega la clave) y `pnpm wrangler deploy` (**no** `pnpm deploy`: es un comando propio de pnpm y falla fuera de un workspace).
   El primer despliegue crea `media.aulasvirtuales.cloud` (certificado incluido) y la ruta. Hasta cargar el secreto el Worker responde 503.

### 22.3 Backend
1. En `/opt/aulasvirtuales-env/.env`: `MEDIA_EDGE_BASE_URL=https://media.aulasvirtuales.cloud` y `MEDIA_EDGE_SIGNING_KEY=<la clave>`
   (`MEDIA_EDGE_TTL`, opcional, `PT1H` por omisión: vigencia de la URL de reproducción, tanto del token del borde como del GET prefirmado
   cuando el borde está apagado; `expiresAt` de la respuesta de `playback` es el mismo instante que lleva el token).
2. Recrear `app` ×2 (comando de §6.5.4: `docker compose -f infra/compose.prod.yml --env-file /opt/aulasvirtuales-env/.env up -d --no-deps --force-recreate --scale app=2 app`); `platform-app` también la lee pero no la usa.
3. En el log de `app`: «Entrega de vídeo por el borde activa en https://media.aulasvirtuales.cloud».

### 22.4 Workers del frontend (CSP)
- `STORAGE_ORIGINS` de `frontend/wrangler.jsonc` y `wrangler.admin.jsonc` ya incluye `https://media.aulasvirtuales.cloud`: redesplegar ambos
  (`pnpm cf:build && pnpm cf:deploy:public && pnpm cf:deploy:admin`). Sin esto la CSP bloquea `media-src` y el reproductor no carga.

### 22.5 Comprobaciones
Con la sesión de un alumno, `GET /bff/tenant/items/<itemId>/playback` de un vídeo S3 → `url` empieza por `https://media.aulasvirtuales.cloud/v/`.
```bash
URL='<url>'
curl -sI "$URL" | grep -iE "^HTTP|accept-ranges|content-type"            # 200, bytes, video/mp4
curl -sI -H 'Range: bytes=0-1023' "$URL" | grep -iE "^HTTP|content-range" # 206, bytes 0-1023/<tamaño>
curl -sI "${URL%&sig=*}" | head -1                                        # 400 (sin firma)
curl -sI "${URL%????}0000" | head -1                                      # 403 (firma distinta)
```
- Abrir el vídeo como alumno y saltar a mitad: peticiones `206` a `media.` en la pestaña Red; el segundo visionado en la misma zona arranca
  más rápido (caché por trozos; en el panel de R2 las operaciones de clase B dejan de crecer con cada alumno).
- Informe de reproducción: tras ver un vídeo, en el log de `app` una línea `video.playback tenant=… delivery=edge startupMs=… stalls=…`;
  `/actuator/metrics/video.playback.reports` (si actuator está expuesto) suma uno.

### 22.6 Rollback y límites conocidos
- **Rollback:** vaciar `MEDIA_EDGE_BASE_URL` y `MEDIA_EDGE_SIGNING_KEY` y recrear `app`: vuelve el GET prefirmado sin tocar el Worker ni los
  Workers del frontend. Las URL ya emitidas del borde siguen válidas hasta su hora.
- **Rotar la clave:** `secret put` nuevo + `.env` + recrear `app`; mientras tanto las URL firmadas con la clave vieja fallan y el reproductor
  pide otra (reanuda en el mismo segundo).
- La caché del borde es por centro de datos y por trozo de 8 MiB; el primer alumno de cada zona paga la lectura de R2 (si 500 arrancan a la
  vez la misma clase, ese primer trozo se lee 500 veces: aceptado, cuesta centavos).
- Un objeto borrado puede seguir en caché hasta 30 días pero no hay forma de pedirlo: el backend no firma assets inexistentes.
- El informe de reproducción no se guarda en base de datos: solo registro y contadores Micrometer por proceso (sin panel).
- Pendiente (backlog): subproyecto 2 (preparación del vídeo en el navegador: `moov`, códec, bitrate, duración).

## 23. Preparación del vídeo S3 en el navegador (moov, códec, bitrate, duración)

Spec `docs/superpowers/specs/2026-10-14-video-s3-preparacion-en-el-navegador-diseno.md` · ADR [[0066-video-s3-preparacion-en-el-navegador]].
Sin migración ni variables nuevas. Todo ocurre en el navegador del docente antes de pedir el ticket (solo camino S3, solo MP4; WebM
solo lee la duración): el `moov` pasa al principio, HEVC y otros códecs irreproducibles se bloquean antes de subir, un bitrate > 5 Mbps
avisa, y la duración se envía al completar (`POST …/video-upload/complete` con `{durationSeconds}`, cuerpo opcional).

### 23.1 Orden de despliegue
- Backend (`app` ×2) y los dos Workers del frontend, **en cualquier orden**: un frontend nuevo con backend viejo envía un cuerpo que el
  backend viejo ignora (sigue dejando el vídeo READY sin duración); un frontend viejo con backend nuevo no envía cuerpo y el backend lo acepta.

### 23.2 Comprobaciones
- Subir un MP4 grabado con OBS (índice al final): el diálogo muestra «Preparando el vídeo…» un instante, el toast dice «Vídeo preparado»,
  el ítem muestra la duración y, como alumno, el vídeo arranca con el primer `Range` (una sola petición `206` antes de reproducir).
- Subir un MP4 HEVC (iPhone en «alta eficiencia»): error antes de subir con la indicación de exportar a H.264/AAC; no se crea ningún ítem.
- Subir un MP4 de pantalla a 10 Mbps: la subida arranca y el toast avisa del peso por minuto.
- Subir un WebM: sin inspección de cajas; la duración llega de la sonda del navegador si este lo decodifica.

### 23.3 Límites conocidos
- Los vídeos ya subidos no se reprocesan (sin duración y con el `moov` donde esté); resubirlos los prepara.
- `stco` no se convierte a `co64` (imposible desbordar con el tope de 1 GiB); un `moov` comprimido (`cmov`) o mayor de 32 MiB se sube tal cual con aviso.
- La sonda confirma solo lo que el navegador del docente decodifica: AV1/VP9 en MP4 pasan el filtro aunque un Safari antiguo del alumno no los reproduzca.

## 24. Cobros: membresía de la institución, alta pública y libro mayor (módulo `membership`, V30)

Spec: `docs/superpowers/specs/2026-10-14-cobros-b-membresias-de-institucion-diseno.md` (§10 enmiendas). Plan: `docs/superpowers/plans/2026-10-14-cobros-b-membresias-de-institucion.md`. Rama `feat/cobros-b-membresias`. Decisión: `memory/decisions/0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor.md`. Requiere A ya desplegado (§20).

**Qué hace:** una institución con el plan Comunidad fija el precio de una membresía mensual de toda la institución (≥ 0; 0 = gratuita con correo confirmado) y abre la venta. Cualquier persona se une desde `/unirse` (cuenta nueva o con sesión), paga con PayPal Subscriptions y entra con matrícula en los cursos visibles de la institución. Cada cobro, reembolso y disputa queda en un libro mayor de solo añadir por institución, con saldo disponible y retenido (`billing.hold_days`, 7 por defecto). El administrador ve «Membresía» e «Ingresos» y el miembro «Mi membresía». El retiro del dinero es del subproyecto C: B no mueve dinero fuera.

**Migración aditiva:** `V30__membership.sql` no borra ni reescribe datos de negocio. Crea tres tablas **globales y sin RLS a propósito** (`membership_offer`, `member_subscription`, `ledger_entry`: registros de dinero que lista el portal y que no entran en el respaldo por institución) y, sobre lo existente:

- `member_subscription` lleva `swept_at` (rotación justa del barrido), `expiring_notified_at`, `created_account` (el alta pública creó la cuenta: solo entonces su cierre la borra) y `client_ip_hash` (huella de la IP del alta pública para el tope por IP); `billing_payment` gana `member_subscription_id` y su `CHECK` de `kind` pasa a admitir `MEMBERSHIP`.
- `enrol_method.type` admite `MEMBERSHIP` (reescritura del `CHECK`; índice único parcial `enrol_method_one_membership`: un método por curso).
- `ledger_entry` tiene un trigger que rechaza `UPDATE` (solo añadir; una corrección es un asiento `ADJUSTMENT`) y `UNIQUE (payment_id, kind)`.
- Se concede la capability `membership:manage` al rol `admin` de cada institución (relleno sobre las existentes) y el plan **`COMMUNITY` pasa a `active = true`**.

> **Nota importante: `COMMUNITY` pasa a ser contratable desde el instante en que se aplica V30.** Hasta hoy existía pero inactivo (solo por asignación del superadmin); a partir de V30 aparece en «Plan y pagos» de cada institución y en `public/plans`, a 20 USD/mes y sin tope de usuarios, y cualquier administrador puede contratarlo con el checkout de A. Es lo buscado (sin Comunidad no se abre la venta), pero hay que avisar antes de desplegar y, si no se quiere exponer aún, desactivarlo de nuevo en `/console/billing/plans` justo después de V30.

### 24.1 Respaldo y prueba de V30 sobre una copia

1. **Respaldo previo a V30:** `pg_dump` en el CT 103 (`/root/backups/pre-v30-<fecha>.dump`). Comprobar el estado de las migraciones (`SELECT max(version::int) FROM flyway_schema_history WHERE success;` debe dar 27).
2. **Ensayar V30 sobre una copia** de la base de producción (restaurar el respaldo en una base aparte y arrancar el backend contra ella, o aplicar el SQL con el rol dueño) y comprobar:

   ```sql
   -- las tres tablas SIN RLS a propósito (relrowsecurity = false)
   SELECT relname, relrowsecurity FROM pg_class WHERE relname IN ('membership_offer','member_subscription','ledger_entry');
   -- COMMUNITY activo
   SELECT code, active FROM billing_plan WHERE code = 'COMMUNITY';
   -- membership:manage en todos los admin (instituciones = con_membership_manage)
   SELECT count(DISTINCT t.id) AS instituciones, count(DISTINCT rc.tenant_id) AS con_membership_manage
     FROM tenant t LEFT JOIN role_capability rc ON rc.tenant_id = t.id AND rc.capability_code = 'membership:manage';
   -- los CHECK reescritos admiten MEMBERSHIP
   SELECT conname, pg_get_constraintdef(oid) FROM pg_constraint WHERE conname IN ('enrol_method_type_check','billing_payment_kind_check');
   -- el trigger de solo añadir
   SELECT tgname FROM pg_trigger WHERE tgname = 'ledger_entry_no_update';
   ```

   Esperado: las tres tablas con `relrowsecurity = false` (no es un olvido: una RLS aquí rompería el listado del portal); `COMMUNITY` con `active = true`; `instituciones = con_membership_manage`; ambos `CHECK` con `'MEMBERSHIP'`; el trigger presente. Comprobar también que los recuentos de `billing_payment`, `enrol_method` y `enrollment` no cambiaron y que `aulas_app` sigue sin superusuario ni `bypassrls` (consulta de §20.1).

### 24.2 Variables

Viajan por `infra/compose.prod.yml` (con el valor por defecto de la tabla) y se fijan en `/opt/aulasvirtuales-env/.env`; están listadas en `infra/.env.example`. Tras cambiarlas hay que recrear `app` (y `platform-app` si la variable también le llega; comandos con `--env-file` y `--scale app=2` en §6.5.4). Solo llegan a `app` (el alta pública se sirve ahí).

| Variable | Valor por defecto | Uso |
|---|---|---|
| `APP_RATE_LIMIT_MEMBERSHIP_JOIN_PER_MINUTE` | `5` | Propiedad `app.rate-limit.membership-join-per-minute`: `POST /api/public/membership/join` por IP y minuto (cada alta crea una cuenta PENDING y una suscripción en PayPal). |
| `APP_RATE_LIMIT_MEMBERSHIP_PUBLIC_PER_MINUTE` | `30` | Propiedad `app.rate-limit.membership-public-per-minute`: `POST /api/public/membership/return` y `/confirm` por IP y minuto (el retorno sondea mientras PayPal confirma). |
| `APP_RATE_LIMIT_WITHDRAWAL_REQUEST_PER_MINUTE` | `10` | Propiedad `app.rate-limit.withdrawal-request-per-minute`: `POST /api/tenant/withdrawals` (solicitud de retiro) por IP y minuto; además del tope de 5 solicitudes por institución y día. Solo cuenta el POST de la ruta exacta (el historial y la cancelación no se limitan). |

Límites que **no** se configuran (constantes en el código): **200 altas por institución y hora** y, en el alta pública, **10 por IP y hora** (contadas en BD, valen entre réplicas; la IP se guarda solo como huella SHA-256 salada con la institución, `member_subscription.client_ip_hash`), y una alta **PENDING sin aprobar o sin confirmar se cierra a las 24 h** y su cuenta PENDING se borra (solo si la creó el alta pública). El alta con sesión de una persona ya registrada usa el tope por IP del checkout (`APP_RATE_LIMIT_CHECKOUT_PER_MINUTE`); la lectura de la oferta pública usa el cupo de lecturas del sitio público.

Ajuste del portal nuevo: `billing.hold_days` (0–30, por defecto 7) en `/console/billing/plans`: días que un cobro tarda en contar como disponible. Reembolsos y disputas restan al instante.

### 24.3 Reconstruir y desplegar

1. **Backend primero:** reconstruir y arrancar `app` ×2 y `platform-app`; Flyway aplica V30 (con dos instancias, arrancar una y esperar el readiness). Esperar a que ambas estén sanas **antes** de tocar los Workers: el frontend nuevo llama a rutas que el backend anterior no tiene.
2. **Workers después:** reconstruir y redesplegar `aulasvirtuales-frontend` y `aulasvirtuales-admin` (`pnpm build` + `pnpm cf:build`, §3; Node 24; `CLOUDFLARE_ACCOUNT_ID` si wrangler ve varias cuentas). El `pnpm build` aplica el presupuesto de 300 KB por ruta.
3. **Barrido y sesión de BD.** El barrido de membresías (`PayPalSubscriptionHandler.sweep()`) corre dentro del repaso de cobros de A, bajo su mismo candado de sesión y sin transacción exterior: vale lo dicho en §20.3 (datasource directo o en modo sesión, nunca PgBouncer en modo transacción). El candado de sesión `membership:plan:<institución>` que serializa la creación del plan de PayPal tiene la misma exigencia. Cada pasada del barrido procesa un lote por rotación (`swept_at`), así que con muchos miembros se completa en varias vueltas del repaso (6 h); la sincronía de matrículas la repara además el repaso de matrículas (~10 min).
4. **Webhook:** no cambia. Los eventos de suscripciones de miembros llegan al mismo `POST /api/webhooks/paypal` de §20.4 y se enrutan por el id de suscripción de PayPal verificado, nunca por `custom_id`.

### 24.4 Prueba con sandbox

1. En una institución de pruebas, darle el plan Comunidad (checkout de A con una cuenta *buyer* del sandbox, o suscripción manual del portal). Sin Comunidad la venta no se abre (aviso en «Membresía»).
2. En `/admin/membership` fijar el precio (p. ej. 5 USD), título y beneficios, y abrir la venta.
3. Desde una ventana privada, abrir `/unirse` y unirse con otra cuenta *buyer* del sandbox. Comprobar: el retorno de PayPal («¡Listo!»), pulsar «Iniciar sesión» y entrar con la cuenta creada, la matrícula en los cursos visibles, el aviso de bienvenida, el cobro en «Ingresos» (retenido 7 días) y que ese pago **no** aparece en `/console/billing/payments` ni en «Plan y pagos» (los pagos de membresía no se mezclan con los de plataforma, R11).
4. Probar también el precio 0: alta con correo y contraseña, correo de confirmación, `/unirse/confirmar` y acceso.
5. Reembolsar desde PayPal el cobro de prueba: debe aparecer un asiento negativo en el libro mayor (saldo reducido al instante) sin que la membresía se cancele. En «Mi membresía», cancelar: el acceso sigue hasta el fin del periodo.

### 24.5 Vigilancia la primera semana

```sql
-- Eventos de PayPal que fallaron o quedaron sin procesar. Una nota «unknown subscription» sobre una suscripción de miembro
-- indica un fallo de enrutado
SELECT id, event_type, resource_id, received_at, processed_at, error FROM paypal_event
 WHERE error IS NOT NULL OR processed_at IS NULL ORDER BY received_at DESC LIMIT 50;
-- Altas PENDING de más de 36 h (no debería haber). El cierre a las 24 h lo hace el barrido, que pasa cada 6 h: filas de 24–30 h son
-- normales; más de 36 h indica que el barrido no corre o no avanza (lote por rotación)
SELECT id, tenant_id, user_id, source, created_at FROM member_subscription
 WHERE status = 'PENDING' AND created_at < now() - interval '36 hours' ORDER BY created_at;
-- Cuadre: las ventas del libro mayor por institución deben igualar los pagos de membresía
SELECT tenant_id, sum(amount_cents) FILTER (WHERE kind = 'SALE') AS ventas, sum(amount_cents) AS saldo_total
  FROM ledger_entry GROUP BY 1;
SELECT tenant_id, sum(amount_cents) AS pagos FROM billing_payment WHERE kind = 'MEMBERSHIP' GROUP BY 1;
-- Cobros de membresía sin asiento de venta (no debería haber)
SELECT p.id, p.tenant_id, p.amount_cents, p.paid_at FROM billing_payment p
 WHERE p.kind = 'MEMBERSHIP' AND NOT EXISTS (SELECT 1 FROM ledger_entry e WHERE e.payment_id = p.id AND e.kind = 'SALE');
```

Revisar también el log del repaso (cada 6 h), que llegan los avisos a miembros y administradores y que el recuento de matrículas `MEMBERSHIP` coincide con los miembros activos.

### 24.6 Comprobación

Humo: `TENANT=https://<slug>.aulasvirtuales.cloud API=https://api.aulasvirtuales.cloud ./infra/smoke-membership.sh`. Las rutas de institución van por el BFF de la institución (el host `api.` no resuelve institución: 404 `TENANT_NOT_FOUND`) y solo el webhook contra `api.`. Comprueba que `public/membership` responde, que `join` valida el cuerpo (422), que `confirm` rechaza un token falso (401), que `offer`, `income` y `me` exigen sesión (401), que `/unirse` responde 200 y, con `API`, que el webhook sin firma responde 401.

### 24.7 Reversión (solo si no hay pagos de membresía reales)

Si ya hay cobros reales de membresía **no revertir**: `member_subscription`, `billing_payment` y `ledger_entry` son el único registro de lo cobrado y de lo adeudado a las instituciones. Si no:

1. Cancelar en PayPal las suscripciones de prueba de miembros que sigan abiertas y, en `/admin/membership`, cerrar la venta.
2. Si el subproyecto C (retiros, V31) ya se aplicó, revertir C antes con su propia reversión (§25.8): sus retiros referencian `ledger_entry`. Si C no se aplicó, saltar este paso.
3. **Parar `app` y `platform-app`** y ejecutar, con el rol dueño (superusuario en producción, para saltar la RLS de `role_assignment`, `enrollment`, `enrol_method` y `role_capability`), **antes** de desplegar el backend anterior. Deshace V30 en orden inverso:

   ```sql
   BEGIN;
   -- libro mayor: la tabla (con su trigger) y la función del trigger
   DROP TABLE ledger_entry;
   DROP FUNCTION ledger_entry_append_only();
   -- matrículas MEMBERSHIP: primero sus roles (origen 'enrol'), luego las matrículas y los métodos
   DELETE FROM role_assignment
    WHERE source_type = 'enrol'
      AND source_id IN (SELECT e.id::text FROM enrollment e JOIN enrol_method m ON m.id = e.method_id WHERE m.type = 'MEMBERSHIP');
   DELETE FROM enrollment WHERE method_id IN (SELECT id FROM enrol_method WHERE type = 'MEMBERSHIP');
   DELETE FROM enrol_method WHERE type = 'MEMBERSHIP';
   DROP INDEX enrol_method_one_membership;
   ALTER TABLE enrol_method DROP CONSTRAINT enrol_method_type_check;
   ALTER TABLE enrol_method ADD CONSTRAINT enrol_method_type_check CHECK (type IN ('MANUAL','SELF','COHORT'));
   -- pagos MEMBERSHIP y la columna que los une a la membresía; CHECK original de billing_payment
   DELETE FROM billing_payment WHERE kind = 'MEMBERSHIP';
   DROP INDEX billing_payment_member_idx;
   ALTER TABLE billing_payment DROP COLUMN member_subscription_id;
   ALTER TABLE billing_payment DROP CONSTRAINT billing_payment_kind_check;
   ALTER TABLE billing_payment ADD CONSTRAINT billing_payment_kind_check CHECK (kind IN ('PLATFORM_PLAN'));
   -- membresías y ofertas
   DROP TABLE member_subscription;
   DROP TABLE membership_offer;
   -- COMMUNITY vuelve a inactivo
   UPDATE billing_plan SET active = false, updated_at = now() WHERE code = 'COMMUNITY';
   -- capability
   DELETE FROM role_capability WHERE capability_code = 'membership:manage';
   DELETE FROM capability WHERE code = 'membership:manage';
   DELETE FROM flyway_schema_history WHERE version = '28';
   COMMIT;
   ```

   Antes de ejecutarlo, comprobar que ninguna institución contrató `COMMUNITY` desde V30 (`SELECT t.slug FROM tenant_subscription s JOIN tenant t ON t.id = s.tenant_id JOIN billing_plan p ON p.id = s.plan_id WHERE p.code = 'COMMUNITY' AND s.source = 'PAYPAL' AND s.status IN ('PENDING','ACTIVE','PAST_DUE');`): dejar el plan inactivo no les quita lo contratado, pero no podrían renovarlo ni cambiarlo. El ajuste `billing.hold_days` de `platform_setting` puede quedarse (el backend anterior lo ignora).
4. Alternativa más simple: restaurar el `pg_dump` del paso 24.1 con el backend anterior (pierde lo ocurrido desde el respaldo).

### 24.8 Límites y consecuencias conocidas

- **Reembolsos parciales múltiples (R10):** un pago admite un asiento `REFUND` y uno `REVERSAL` (único por pago y tipo). Un segundo reembolso parcial del mismo pago no genera asiento: queda como nota en `paypal_event` («reembolso parcial adicional no registrado: ajustar a mano») y exige un asiento `ADJUSTMENT` manual.
- **Reembolsos por mes de la venta:** los ingresos por mes atribuyen un reembolso al mes de la venta original (neto por mes de la venta), no al mes en que se reembolsó.
- **Visibilidad de categorías (R7):** el cambio de visibilidad de un **curso** matricula o retira al instante; el de una **categoría** lo repara el repaso periódico de matrículas (~10 min). Un curso que se oculta conserva las matrículas de membresía (los estudiantes ya no lo ven).
- **Cuentas anónimas PENDING durante 24 h:** el alta pública crea la cuenta antes de la aprobación de PayPal; una alta abandonada deja una cuenta PENDING hasta que el repaso la cierra a las 24 h (y la borra). Quien reintenta con el mismo correo y la misma contraseña reanuda el alta (pasadas 20 h no se reanuda: la PENDING se cierra como en el barrido y empieza un alta nueva, para no entregar un enlace que el cierre de las 24 h dejaría sin cuenta); en cualquier otro caso recibe 409 `MEMBERSHIP_EXISTS`. Una cuenta que ya existía (alta con sesión abandonada) nunca se borra.
- **Suspender una institución da de baja sus membresías de PayPal:** al suspenderla (`POST /api/platform/tenants/{id}/suspend`) sus miembros dejan de llegar al sitio, así que el barrido siguiente (repaso de cobros, cada 6 h) cancela en PayPal cada suscripción de miembro abierta y, solo con la baja confirmada, la cierra (`CANCELLED`, matrículas `MEMBERSHIP` suspendidas); si PayPal no confirma, la deja abierta y marcada para terminar y reintenta en cada pasada. Lo ya cobrado sigue en el libro mayor. **Reactivar la institución no resucita esas membresías:** cada miembro debe volver a unirse desde `/unirse`.
- **`PAST_DUE` puede volver a `ACTIVE`** durante los reintentos de cobro de PayPal sin que haya una venta registrada, igual que en A (el miembro sigue dentro de la gracia y PayPal suspende la suscripción si los reintentos fallan).
- **Los pagos de membresía no están en las vistas de A (R11):** «Plan y pagos» y `/console/billing/payments` muestran solo `PLATFORM_PLAN`, y el reembolso manual del portal rechaza un pago `MEMBERSHIP` (409): los reembolsos de membresías entran solo por webhook para que el libro mayor no diverja.
- **`MANUAL` reservado (R13):** el `CHECK` de `member_subscription.source` admite `MANUAL`, pero nada lo crea en B.
- **Solo mensual y solo USD:** sin niveles, anual, cupones ni prueba gratuita (supuestos 2, 5 y 6 de la spec); los planes de PayPal se crean en USD.
- **El saldo puede quedar negativo:** reembolsos y disputas restan al instante y sin tope; la retención solo protege lo que aún no es retirable.

## 25. Cobros C: retiros (módulo `withdrawal`, V31)

Spec: `docs/superpowers/specs/2026-10-14-cobros-c-retiros-diseno.md` (§10 enmiendas). Plan: `docs/superpowers/plans/2026-10-14-cobros-c-retiros.md`. Rama `feat/cobros-b-membresias` (C continúa sobre B). Requiere A (§20) desplegado; B (§24) y C se despliegan **juntos** (25.1).

**Qué hace:** el administrador principal de una institución con saldo disponible en el libro mayor de B (§24) solicita un retiro (por PayPal o por transferencia bancaria), con una comisión de plataforma (`billing.withdrawal_commission_pct`, 10 % por defecto) y un mínimo (`billing.withdrawal_min_cents`, 2000 centavos = 20 USD por defecto). Una institución tiene como máximo **una solicitud abierta** (`REQUESTED`/`APPROVED`) y 5 solicitudes cada 24 h. La solicitud reserva el importe bruto en el libro mayor; el superadmin la aprueba o rechaza en el portal («Cobros › Retiros»), **paga fuera del sistema** (PayPal o banco) y la marca pagada con una **referencia única**; el rechazo o la cancelación liberan la reserva. El destino (cuenta de PayPal o datos bancarios) se guarda **cifrado** (`withdrawal.destination_enc`, AES-256-GCM con `SETTINGS_MASTER_KEY`, contexto = institución + retiro) y solo el portal lo descifra, auditado. El portal ve además el historial unificado de cobros, reembolsos y retiros («Pagos») y el libro mayor de cada institución.

**Migración aditiva:** `V31__withdrawals.sql` no borra ni reescribe datos de negocio. Crea dos tablas **globales y sin RLS a propósito** (`withdrawal`, `withdrawal_event`: registros de dinero que lista el portal entre instituciones y que no entran en el respaldo por institución) y, sobre lo existente:

- `ledger_entry` gana la clave foránea `ledger_entry_withdrawal_fk` (`ON DELETE CASCADE`; nunca `SET NULL`, porque el trigger `ledger_entry_no_update` rechaza cualquier `UPDATE`) y el índice único parcial `ledger_entry_withdrawal_kind` (un asiento por retiro y tipo).
- El ajuste `billing.payout_fee_pct` de A se **renombra** a `billing.withdrawal_commission_pct` (mismo valor; el ajuste admite 0–50 en el portal, y la columna `withdrawal.commission_pct` solo acota 0–100); no se siembran claves nuevas: `billing.withdrawal_min_cents` y `billing.contact_email` toman su valor por defecto hasta que el superadmin las guarde.
- Se concede la capability `withdrawal:manage` al rol con código `admin` de cada institución (solo ese rol: no a los roles MANAGER personalizados).
- `withdrawal` lleva `CHECK`s de coherencia: `APPROVED`/`PAID`/`REJECTED` con `decided_by` y `decided_at`, `PAID` con `paid_by` y `paid_reference`, `REJECTED` con motivo, y la pista del destino de 1 a 80 caracteres.

Sin cambio de comportamiento hasta que una institución con saldo disponible solicite un retiro. **No hay migración inversa automática**: ver 25.8.

### 25.1 Requisito: despliegue conjunto de B y C

Producción está en **V27** (A desplegado; B y C no llegaron a producción). B y C salen **juntos, en un único despliegue**: Flyway aplica V30 y V31 en el mismo arranque. **Si el gateway de IA (§21: V28 y V29) tampoco se ha desplegado**, ese mismo arranque aplica V28 → V31 de una vez: el respaldo de abajo cubre las cuatro y el ensayo de la copia debe comprobar también §21.1 (clave de Anthropic, modelos inactivos). Las migraciones V28/V29 de la IA **no son aditivas** (el backend anterior falla al cargar el catálogo): reemplazar `app` y `platform-app` a la vez. C no se puede desplegar sin B (V31 referencia `ledger_entry`, que crea V30), ni conviene desplegar B solo y C después (dos ventanas de corte y dos respaldos). Orden:

1. **Un solo respaldo previo a V30:** `pg_dump` en el CT 103 (`/root/backups/pre-v30-<fecha>.dump`) con `SELECT max(version::int) FROM flyway_schema_history WHERE success;` = 27. Ese respaldo cubre también V31 (no hace falta un `pre-v29` aparte; el de 25.2 paso 1 es este mismo).
2. **Ensayo sobre una copia** restaurada de ese respaldo, arrancando el backend nuevo contra ella (aplica V28 → V31 si la IA no estaba desplegada): primero las comprobaciones de §24.1 y después las de 25.2. Las dos deben pasar antes de tocar producción.
3. **Desplegar una vez:** backend primero (`app` ×2 y `platform-app`; con dos instancias, arrancar una, esperar el readiness y luego la otra) y, cuando todas estén sanas, los Workers (25.4). Luego §24.4 y 25.5 en sandbox y vigilancia de §24.5 y 25.6.

**Entre el backend nuevo y los Workers nuevos** (minutos) conviven el backend nuevo y el Worker del portal anterior: el ajuste de A `payoutFeePct` ya no existe (V31 lo renombra a `withdrawalCommissionPct`), así que un `PUT /api/platform/billing/settings` del portal anterior con `payoutFeePct` responde 200 **sin guardar nada** (el campo se ignora) y su `GET` muestra la comisión vacía/indefinida. Se acepta: no guardar ajustes de cobros en el portal hasta que el Worker nuevo esté desplegado. El Worker de las instituciones anterior no tiene «Retiros», así que no llega a llamar a las rutas nuevas.

**Contrato que cambia con C (para quien pruebe a mano o con scripts):**

- `POST /api/tenant/withdrawals` exige `expectedCommissionPct` (la comisión que la vista previa mostró). Si el superadmin cambió la comisión entre la vista previa y la solicitud, responde **409 `WITHDRAWAL_TERMS_CHANGED`** con `commissionPct` y `minCents` vigentes y **no reserva nada**; el portal de la institución relee las condiciones y pide confirmar de nuevo. Sin el campo, 422.
- La referencia de pago del portal se normaliza (recortada y **en mayúsculas**) antes de validarla y compararla: `abc-123` y `ABC-123` son la misma referencia (409 si ya está en otro retiro) y se guarda en mayúsculas.
- Si el destino de un retiro no se puede descifrar (otra `SETTINGS_MASTER_KEY` en `platform-app`, clave cambiada o dato alterado), el detalle del portal responde igual con `destination: null`, `destinationReadable: false` y `destinationIssue` (`DESTINATION_UNREADABLE` o, sin clave, `WITHDRAWAL_UNAVAILABLE`); la lectura queda auditada con detalle `unreadable`/`unavailable`. Aprobar y marcar pagado se deshabilitan **solo en la interfaz del portal** (la API los sigue admitiendo); **rechazar** funciona siempre y libera el bruto.

### 25.2 Respaldo y prueba de V31 sobre una copia

1. **Respaldo previo:** el mismo `pre-v30-<fecha>.dump` de 25.1 (B y C se despliegan juntos), antes de arrancar ningún backend nuevo.
2. **Ensayar V31 sobre una copia** de la base de producción (restaurar el respaldo en una base aparte y arrancar el backend contra ella, o aplicar el SQL con el rol dueño) y comprobar **con el rol dueño** (con `aulas_app` la RLS oculta `role_capability` y `tenant`: las consultas darían 0 filas):

   ```sql
   -- las dos tablas SIN RLS a propósito (relrowsecurity = false): una RLS rompería el listado del portal
   SELECT relname, relrowsecurity FROM pg_class WHERE relname IN ('withdrawal','withdrawal_event');
   -- restricción e índices de V31 (nombres exactos)
   SELECT conname FROM pg_constraint WHERE conname = 'ledger_entry_withdrawal_fk';
   SELECT indexname FROM pg_indexes
    WHERE indexname IN ('withdrawal_one_open','withdrawal_paid_reference','withdrawal_tenant_idx','withdrawal_status_idx',
                        'withdrawal_event_withdrawal_idx','ledger_entry_withdrawal_kind');
   -- withdrawal:manage en todos los admin (instituciones = con_withdrawal_manage)
   SELECT count(DISTINCT t.id) AS instituciones, count(DISTINCT rc.tenant_id) AS con_withdrawal_manage
     FROM tenant t LEFT JOIN role_capability rc ON rc.tenant_id = t.id AND rc.capability_code = 'withdrawal:manage';
   SELECT count(*) FROM role_capability WHERE capability_code = 'withdrawal:manage';
   -- el ajuste renombrado: payout_fee_pct ya no existe y withdrawal_commission_pct conserva el valor que hubiera
   SELECT key, value_plain FROM platform_setting WHERE key LIKE 'billing.%' ORDER BY key;
   ```

   Esperado: las dos tablas con `relrowsecurity = false` (no es un olvido); la clave foránea y los seis índices presentes; `instituciones = con_withdrawal_manage` y el recuento de `role_capability` igual al número de instituciones (un `admin` por institución); ninguna fila `billing.payout_fee_pct` y, si A tenía un valor guardado, el mismo en `billing.withdrawal_commission_pct`. Comprobar también que los recuentos de `ledger_entry`, `billing_payment` y `member_subscription` no cambiaron y que `aulas_app` sigue sin superusuario ni `bypassrls` (consulta de §20.1).

### 25.3 Variables

Viajan por `infra/compose.prod.yml` (con el valor por defecto de la tabla) y se fijan en `/opt/aulasvirtuales-env/.env`; están listadas en `infra/.env.example`. Tras cambiarlas hay que recrear `app` (y `platform-app` si la variable también le llega; comandos con `--env-file` y `--scale app=2` en §6.5.4).

| Variable | Valor por defecto | Uso |
|---|---|---|
| `SETTINGS_MASTER_KEY` | (obligatoria) | **Desde C es obligatoria también en `app`** (el compose falla al arrancar sin ella): la app pública cifra el destino al solicitar el retiro; sin clave los retiros responden 503 `WITHDRAWAL_UNAVAILABLE`. Debe ser **la misma** en `app` y en `platform-app` (este último descifra el destino). |
| `APP_RATE_LIMIT_WITHDRAWAL_REQUEST_PER_MINUTE` | `10` | Propiedad `app.rate-limit.withdrawal-request-per-minute`: `POST /api/tenant/withdrawals` por IP y minuto (ya listada en §24.2). Solo `app`. |

> **No hay rotación de `SETTINGS_MASTER_KEY`.** Cambiarla deja **ilegibles** los destinos guardados de los retiros (`destination_enc`): el portal no podrá mostrarlos ni pagarlos. No hay re-cifrado automático ni interfaz de rotación (como en §6). Guardar una copia de la clave fuera del servidor; si hubiera que cambiarla, hacerlo sin ningún retiro abierto (`REQUESTED`/`APPROVED`: rechazarlos o pagarlos antes) y pedir a las instituciones que los soliciten de nuevo.
>
> El compose retirado `infra/docker-compose.prod.yml` (despliegue de un solo host; ya no existe) pasaba `SETTINGS_MASTER_KEY` a `app` en su forma opcional (`${SETTINGS_MASTER_KEY:-}`): sin la variable en el `.env` el compose arrancaba, pero los retiros responden 503 `WITHDRAWAL_UNAVAILABLE`. El despliegue de producción de Aulas Virtuales usa `infra/compose.prod.yml` (§6), donde es obligatoria.

**El portal nunca debe servirse en la app pública:** `GET /api/platform/withdrawals/{id}` devuelve el destino **descifrado**. `PLATFORM_ADMIN_API_ENABLED_APP` **debe ser `false` en `app`** (§6) y el humo de 25.7 lo comprueba también con un token de plataforma válido. Con `true` (solo antes del corte de §6) cualquier token de plataforma podría leer cuentas bancarias desde el host público. Las rutas del portal limitan el tamaño de página a 100 (el frontend nunca debe pedir más).

### 25.4 Reconstruir y desplegar

1. **Backend primero:** reconstruir y arrancar `app` ×2 y `platform-app`; Flyway aplica V31 (con dos instancias, arrancar una y esperar el readiness). Esperar a que todas estén sanas **antes** de tocar los Workers: el frontend nuevo llama a rutas que el backend anterior no tiene.
2. **Workers después:** reconstruir y redesplegar `aulasvirtuales-frontend` y `aulasvirtuales-admin` (`pnpm build` + `pnpm cf:build`, §3; Node 24).
3. El webhook de PayPal no cambia: C no recibe eventos de PayPal; el pago del retiro ocurre fuera del sistema.

### 25.5 Configuración y prueba en el portal

1. En «Cobros › Planes» revisar **«Comisión de retiros»** (10 %) y **«Retiro mínimo»** (20 USD) y poner el **«Contacto de cobros»** (`billing.contact_email`, el correo que recibe el aviso de cada solicitud).
2. Con una institución de pruebas en modo comunidad y saldo disponible (una venta de B con la retención vencida o `billing.hold_days` en 0), solicitar un retiro pequeño desde «Ingresos › Retiros», **aprobarlo** en el portal, **marcarlo pagado** con una referencia y comprobar: el aviso en la institución en cada paso, el correo al contacto de cobros, la fila en «Pagos» y la auditoría (`withdrawal.destination.read` al abrir el detalle).
3. Repetir con un retiro **rechazado** (motivo obligatorio) y uno **cancelado** por la institución: el importe vuelve a estar disponible.

### 25.6 Vigilancia la primera semana

```sql
-- Retiros por estado; los REQUESTED/APPROVED de más de 24 h incumplen el compromiso «se procesa en hasta 24 h»
SELECT status, count(*) FROM withdrawal GROUP BY status;
SELECT id, tenant_id, status, gross_cents, requested_at FROM withdrawal
 WHERE status IN ('REQUESTED','APPROVED') AND requested_at < now() - interval '24 hours' ORDER BY requested_at;
-- Auditoría del portal: aprobar, rechazar, pagar y cada lectura del destino en claro
SELECT at, actor, action, detail FROM platform_audit WHERE action LIKE 'withdrawal.%' ORDER BY at DESC LIMIT 100;
-- Lecturas del destino registradas también en el historial del retiro
SELECT withdrawal_id, actor_id, at FROM withdrawal_event WHERE action = 'DESTINATION_READ' ORDER BY at DESC LIMIT 50;
-- Asientos de cada retiro en el libro mayor (un asiento por retiro y tipo)
SELECT w.id, w.status, w.gross_cents, w.commission_cents, w.net_cents,
       coalesce(string_agg(e.kind || ':' || e.amount_cents, ', ' ORDER BY e.kind), '') AS asientos
  FROM withdrawal w LEFT JOIN ledger_entry e ON e.withdrawal_id = w.id GROUP BY w.id ORDER BY w.requested_at DESC LIMIT 50;
-- Saldo negativo por institución (puede ocurrir: ver 25.9)
SELECT tenant_id, sum(amount_cents) AS saldo FROM ledger_entry GROUP BY 1 HAVING sum(amount_cents) < 0;
```

Revisar también el log por avisos fallidos (el aviso o el correo nunca deshacen el cambio de estado: se envían tras el commit y no lanzan) y que `platform_audit` tenga una fila por cada aprobación, rechazo y pago.

### 25.7 Humo

```bash
API=https://<slug>.aulasvirtuales.cloud \
PUBLIC_API=https://api.aulasvirtuales.cloud \
ADMIN_API=https://admin-api.aulasvirtuales.cloud PLATFORM_TOKEN=<token de plataforma> \
./infra/smoke-withdrawals.sh
```

`API` es el host de una institución, que sirve el Worker de Next: solo expone `/bff/**` y `/api/health` (en el host `api.` no hay institución y `/api/tenant/**` responde 404). Por eso comprueba, por el BFF y con `Origin` propio en el POST (el BFF exige mismo origen: sin él, 403), que `/bff/tenant/withdrawals/summary` y `POST /bff/tenant/withdrawals` exigen sesión (401). El cierre del portal se comprueba **directamente contra el backend público** (`PUBLIC_API`, `https://api.<dominio>`), sin BFF de por medio (el BFF no reenvía un `Authorization` entrante, así que una sonda con token solo significa algo ahí): `/api/platform/withdrawals` y `/api/platform/withdrawals/{id}` deben responder 401/403/404 (**nunca 200**), sin token y con el token de plataforma. `PLATFORM_TOKEN` **exige** `PUBLIC_API` (el script falla si falta); sin ninguno de los dos el script imprime «NO COMPROBADO» para ese cierre y termina con 0: **no darlo por bueno** y ejecutarlo con `PUBLIC_API` antes de habilitar retiros reales. Con `ADMIN_API` y `PLATFORM_TOKEN` comprueba además que `platform/withdrawals/counts` y `platform/payments` (con totales) responden en `admin-api.`. Un 200 en la app pública significa que `PLATFORM_ADMIN_API_ENABLED_APP` sigue en `true` (§6): **cerrarlo antes de habilitar retiros reales**.

### 25.8 Reversión (solo si no hay retiros)

Si ya existe alguna fila en `withdrawal` **no revertir**: `withdrawal`, `withdrawal_event` y sus asientos en `ledger_entry` son el único registro de lo pagado y reservado a las instituciones, y el dinero pagado fuera del sistema no se deshace con SQL. Comprobarlo: `SELECT count(*) FROM withdrawal;` y `SELECT count(*) FROM ledger_entry WHERE withdrawal_id IS NOT NULL;` deben dar 0. Si no hay filas:

1. **Parar `app` y `platform-app`** y ejecutar, con el rol dueño (superusuario en producción, para saltar la RLS de `role_capability`), **antes** de desplegar el backend anterior. Deshace V31 en orden inverso de dependencias. La **primera sentencia** de la transacción es una guarda: si existe cualquier fila en `withdrawal` aborta con `hay retiros: no revertir` y no se borra nada (la transacción completa se revierte).

   ```sql
   BEGIN;
   -- guarda: con retiros reales no se revierte
   DO $$ BEGIN IF EXISTS (SELECT 1 FROM withdrawal) THEN RAISE EXCEPTION 'hay retiros: no revertir'; END IF; END $$;
   -- libro mayor: la clave foránea y el índice que V31 añadió
   ALTER TABLE ledger_entry DROP CONSTRAINT ledger_entry_withdrawal_fk;
   DROP INDEX ledger_entry_withdrawal_kind;
   -- historial y retiros (withdrawal_event depende de withdrawal)
   DROP TABLE withdrawal_event;
   DROP TABLE withdrawal;
   -- capability
   DELETE FROM role_capability WHERE capability_code = 'withdrawal:manage';
   DELETE FROM capability WHERE code = 'withdrawal:manage';
   -- ajustes: el renombrado vuelve al nombre de A y se borran los nuevos
   UPDATE platform_setting SET key = 'billing.payout_fee_pct' WHERE key = 'billing.withdrawal_commission_pct';
   DELETE FROM platform_setting WHERE key IN ('billing.withdrawal_min_cents', 'billing.contact_email');
   UPDATE platform_setting_version SET version = version + 1 WHERE id = 1;
   DELETE FROM flyway_schema_history WHERE version = '29';
   COMMIT;
   ```

2. Desplegar el backend anterior (V30) y los Workers anteriores.
3. Alternativa más simple: restaurar el `pg_dump` del paso 25.2 con el backend anterior (pierde lo ocurrido desde el respaldo). Para revertir también B, seguir §24.7 después de este paso.

### 25.9 Límites y consecuencias conocidas

- **Aviso legal y operativo:** custodiar y transferir fondos de terceros puede requerir licencia o contrato (spec §8). **No activar retiros reales sin la revisión legal del dueño.** Operativamente, el superadmin **paga fuera del sistema** (PayPal o banco) y solo después marca el retiro pagado con una **referencia única** (la del pago externo; una misma referencia no puede registrarse en dos retiros: 409). El sistema no mueve dinero ni verifica el pago externo.
- **Los reembolsos de B no toman el candado de retiros (C9):** las escrituras `SALE`/`REFUND` de B no toman el candado `withdrawal:tenant:<institución>`. «Nunca supera el saldo» vale **entre retiros**; un reembolso o disputa confirmado al mismo tiempo que se solicita un retiro puede dejar el saldo **negativo** (aceptado por la spec §2: el reembolso resta al instante y sin tope). Ver la consulta de saldo negativo de 25.6.
- **Reembolsos parciales adicionales (C7):** los reembolsos parciales extra de B que se registran a mano como asiento `ADJUSTMENT` (§24.8) **no aparecen como `REFUND` en «Pagos»**, por lo que los totales de reembolsos los subestiman; sí se ven en el libro mayor de la institución. Un pago de plan reembolsado aparece dos veces en «Pagos» (la fila del cobro y la fila `REFUND` negativa): el flujo neto de ese pago da 0.
- **Referencias de pago sin distinguir mayúsculas:** se guardan normalizadas en mayúsculas (25.1); el índice único `withdrawal_paid_reference` compara el valor guardado, así que una referencia escrita a mano en SQL sin normalizar no la detectaría: escribir siempre por el portal.
- **Una solicitud abierta por institución:** mientras haya una `REQUESTED` o `APPROVED`, otra solicitud responde 409 `WITHDRAWAL_OPEN`. Tope de 5 solicitudes por institución en 24 h (cuentan las canceladas y rechazadas).
- **Sin rotación de la clave maestra:** ver 25.3.

## 26. Calendario de eventos (módulo `calendar`, V32)

Spec: `docs/superpowers/specs/2026-10-15-calendario-de-eventos-diseno.md`. Fase 1 del calendario: no depende de cobros ni de la IA. **Desplegado en producción el 2026-10-15** (CT 103, Flyway 31 → 32; respaldo previo `/root/backups/pre-v32-20261015-2156.dump`; V32 ensayada antes sobre una copia de la base con las comprobaciones de 26.1: `event` con RLS forzada, 2 roles `MANAGER` y 2 filas `event:manage`, recuento de `asset` intacto; `app` ×2 y `platform-app` sanos, 0 errores en el log; Workers `frontend` y `admin` redesplegados; `smoke-admin.sh` OK y `/calendar` responde en el tenant `testing`. Pendiente el humo autenticado de 26.4, puntos 2–5).

**Qué hace:** el calendario reúne en una sola vista los eventos de los cursos del usuario, los de toda la institución y las fechas límite de tareas y actividades. El profesor (o quien tenga `event:manage`) crea eventos de un curso o de la institución con título, descripción en Markdown, inicio, duración, zona horaria, lugar (en línea con enlace o presencial con dirección) y portada opcional. Cada evento se descarga como `.ics` (`GET /api/tenant/events/{id}.ics`), avisa a su audiencia al crearse y al cancelarse (`event.created`, `event.cancelled`) y genera un recordatorio 24 h antes (`event.reminder`) que envía un trabajo programado. Cambiar la hora no tiene aviso propio: si el recordatorio ya había salido, se desarma y se reenvía con la hora nueva (en la siguiente pasada si el evento queda dentro de las 24 h; si queda más lejos, por el camino normal). Los eventos entran en el respaldo por institución (orden 80, tras los cursos; la restauración devuelve también `reminder_sent_at`, así que no se repiten recordatorios ya enviados).

**Cambio visible en toda la plataforma: las fechas pasan a mostrarse en la zona horaria del usuario.** `GET /api/auth/me` devuelve ahora `timezone` (la del perfil; `UTC` si no está fijada o para cuentas de plataforma) y las fechas y horas se muestran con ella. **Avisar a las instituciones** antes del despliegue: horas que antes se veían en UTC cambiarán de aspecto. Quien tenga `UTC` en su perfil y pueda editarlo (`users:manage`) verá en el calendario un aviso para fijar su zona; alumnos y docentes no pueden cambiarla por sí mismos (la fija un administrador en su ficha de usuario), así que no ven el aviso. Una zona vacía o que no sea IANA en el perfil se muestra como `UTC` (`/me`) y el `PATCH` de usuario la rechaza con 422 (vacía ⇒ `UTC`).

**Migración aditiva:** `V32__calendar.sql` no borra ni reescribe datos de negocio. Crea la tabla `event` (con RLS `ENABLE` + `FORCE` y la política `tenant_isolation`, y los índices `event_tenant_starts_idx`, `event_course_starts_idx` y `event_reminder_idx`) y, sobre lo existente:

- Amplía `asset_purpose_check` con el propósito `EVENT_COVER` (portada pública del evento).
- Crea la capability `event:manage` y la concede a todos los roles de arquetipo `MANAGER` de cada institución existente, incluidos los personalizados (las nuevas la reciben por `DefaultRoles`). Salta las instituciones sin nodo de alcance de nivel 10, como V27/V31.

Sin cambio de comportamiento hasta que alguien cree un evento, salvo el formato de fechas de arriba. **No hay migración inversa automática**: ver 26.6.

### 26.1 Respaldo previo y prueba de V32 sobre una copia

1. **Respaldo previo:** `pg_dump` en el CT 103 (`/root/backups/pre-v32-<fecha>.dump`) con `SELECT max(version::int) FROM flyway_schema_history WHERE success;` = 31.
2. **Ensayar V32 sobre una copia** restaurada de ese respaldo, arrancando el backend nuevo contra ella, y comprobar **con el rol dueño** (con `aulas_app` la RLS oculta `role_capability` y `tenant`: las consultas darían 0 filas):

   ```sql
   -- la tabla con RLS forzada (relforcerowsecurity = true)
   SELECT relname, relforcerowsecurity FROM pg_class WHERE relname = 'event';
   -- event:manage en todos los roles de arquetipo MANAGER (incluidos los personalizados)
   SELECT count(*) AS roles_manager FROM role WHERE archetype = 'MANAGER';
   SELECT count(*) AS con_event_manage FROM role_capability WHERE capability_code = 'event:manage';
   ```

   Esperado: `event` con `relforcerowsecurity = true`; el recuento de `role_capability` con `event:manage` **igual al de roles `MANAGER`** (no al número de instituciones: V32 la concede a cada rol de ese arquetipo, también a los personalizados). Si sale menor, mirar si alguna institución no tiene nodo de alcance de nivel 10 (V32 la salta, como V27/V31): `SELECT count(*) FROM role r WHERE r.archetype = 'MANAGER' AND EXISTS (SELECT 1 FROM scope_node s WHERE s.tenant_id = r.tenant_id AND s.level = 10);` debe coincidir exactamente. Comprobar también que el recuento de `asset` no cambió y que `aulas_app` sigue sin superusuario ni `bypassrls` (consulta de §20.1).

### 26.2 Variables

**Sin cambios en `compose.prod.yml` ni en `.env` para los valores por defecto.** Son propiedades de Spring con valor por defecto (`app.calendar.*` en `application.yml`): sin definirlas el comportamiento es el de la tabla. Para cambiarlas hay que pasarlas al contenedor `app` (`compose.prod.yml` aún no las lista: añadirlas a su bloque `environment` y a `/opt/aulasvirtuales/infra/.env`) y recrear los contenedores (`docker compose up -d`).

| Variable | Valor por defecto | Uso |
|---|---|---|
| `CALENDAR_TICK` | `PT15M` | Propiedad `app.calendar.tick`: cada cuánto el trabajo programado busca eventos cuyo recordatorio toca enviar. |
| `CALENDAR_INITIAL_DELAY` | `PT1M` | Propiedad `app.calendar.initial-delay`: espera tras el arranque antes de la primera pasada. |
| `CALENDAR_REMINDER_LEAD` | `PT24H` | Propiedad `app.calendar.reminder-lead`: antelación del recordatorio respecto al inicio del evento. |

### 26.3 Reconstruir y desplegar

1. **Backend primero:** reconstruir y arrancar `app` ×2 y `platform-app`; Flyway aplica V32 (con dos instancias, arrancar una y esperar el readiness). Esperar a que todas estén sanas **antes** de tocar los Workers: el frontend nuevo llama a rutas y a un campo de `/api/auth/me` que el backend anterior no tiene.
2. **Workers después:** reconstruir y redesplegar `aulasvirtuales-frontend` y `aulasvirtuales-admin` (`pnpm build` + `pnpm cf:build`, §3; Node 24).

### 26.4 Humo

En la institución `testing`:

1. `GET /api/auth/me` incluye `timezone`.
2. Con un profesor o administrador, crear un evento de curso (`POST /api/tenant/courses/{curso}/events`) con inicio en el futuro; un alumno matriculado lo ve en `GET /api/tenant/calendar` y en los próximos eventos del curso.
3. `GET /api/tenant/events/{id}.ics` responde **200** con `Content-Type: text/calendar` y `Content-Disposition: attachment`.
4. Al crearse, el aviso `event.created` aparece en la campana de los alumnos; para probar el recordatorio, crear un evento que empiece en menos de `CALENDAR_REMINDER_LEAD` y esperar a la siguiente pasada (`CALENDAR_TICK`): llega `event.reminder` a la campana.
5. Hacer un respaldo de la institución y comprobar en el detalle del trabajo que `stats.event` es al menos 1.

### 26.5 Vigilancia la primera semana

Con el **rol dueño** (con `aulas_app` la RLS forzada de `event` oculta todas las filas fuera de una institución y las consultas darían 0):

```sql
-- Eventos por institución y cuántos tienen ya el recordatorio enviado
SELECT tenant_id, count(*) AS eventos, count(reminder_sent_at) AS con_recordatorio FROM event GROUP BY 1;
-- Eventos que debieron avisar y no lo hicieron (empezaron hace menos de 1 día y sin marca)
SELECT id, tenant_id, title, starts_at FROM event
 WHERE reminder_sent_at IS NULL AND starts_at < now() AND starts_at > now() - interval '1 day' ORDER BY starts_at;
```

Revisar también el log del trabajo del recordatorio y las quejas de usuarios con horas «movidas»: casi siempre es un perfil con `UTC` (ver el aviso de arriba).

### 26.6 Reversión (solo si no hay eventos)

Si ya existe alguna fila en `event` **no revertir**: son datos de las instituciones. Comprobarlo: `SELECT count(*) FROM event;` debe dar 0. Si no hay filas, con el rol dueño y con `app` y `platform-app` parados, antes de desplegar el backend anterior (las guardas abortan la transacción completa si hay eventos o portadas):

```sql
BEGIN;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM event) THEN RAISE EXCEPTION 'hay eventos: no revertir'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM asset WHERE purpose = 'EVENT_COVER') THEN RAISE EXCEPTION 'hay portadas: no revertir'; END IF; END $$;
DROP TABLE event;
DELETE FROM role_capability WHERE capability_code = 'event:manage';
DELETE FROM capability WHERE code = 'event:manage';
-- asset_purpose_check vuelve a la lista de V24 (sin EVENT_COVER)
ALTER TABLE asset DROP CONSTRAINT asset_purpose_check;
ALTER TABLE asset ADD CONSTRAINT asset_purpose_check
  CHECK (purpose IN ('BRANDING','COURSE_MATERIAL','COURSE_VIDEO','SITE_IMAGE','FORUM_ATTACHMENT','ASSIGNMENT_SUBMISSION'));
DELETE FROM flyway_schema_history WHERE version = '32';
COMMIT;
```

Alternativa más simple: restaurar el `pg_dump` de 26.1 con el backend anterior (pierde lo ocurrido desde el respaldo).

## 27. Calendario fase 2: eventos que se repiten (V33)

Spec: `docs/superpowers/specs/2026-10-15-calendario-fase-2-recurrencia-diseno.md`. ADR: `memory/decisions/0074-calendario-fase-2-eventos-que-se-repiten.md`. Fase 2 del calendario de §26: no depende de cobros ni de la IA. **Desplegada en producción el 2026-10-16** (`main` `ca83ccad`, Flyway 32 → 33; respaldo previo `/root/backups/pre-v33-20261016-0835.dump`; V33 ensayada antes sobre una copia con las comprobaciones de 27.1 correctas). Pendiente el humo autenticado de 27.3. Requiere V32 (§26) ya aplicada: Flyway 32 → 33.

**Qué hace:** el docente (o quien tenga `event:manage`, para los de institución) crea un evento que se repite: cada día, cada semana (con los días elegidos) o cada mes, con intervalo de 1 a 4 y fin obligatorio (en una fecha o tras N veces; como mucho 100 ocurrencias y 366 días). Cada ocurrencia es una fila normal de `event`, así que la consulta por rango, el recordatorio de 24 h, el `.ics`, el enlace `?evento=` y el respaldo funcionan como en la fase 1. Editar y borrar ofrecen el alcance «Solo este evento» (`scope=THIS`, por defecto) o «Todos los eventos de la serie» (`scope=ALL`). Crear una serie avisa **una vez** (`event.created` de la primera ocurrencia); `GET /api/tenant/events/{id}.ics?scope=ALL` descarga todas las ocurrencias futuras en un archivo. La serie entra en el respaldo por institución antes que los eventos.

**Migración aditiva:** `V33__event_series.sql` no borra ni reescribe datos. Crea la tabla `event_series` (regla, zona, `start_date` —día local del ancla de la regla, `NOT NULL`— y `excluded_dates date[]`; RLS `ENABLE` + `FORCE` con la política `tenant_isolation`; los `CHECK` `event_series_weekdays_ck` y `event_series_end_ck`; el índice `event_series_tenant_idx`) y añade a `event` las columnas `series_id` (FK con `ON DELETE CASCADE`), `series_date` (día local del hueco) y `detached`, con `event_series_pair_ck`, `UNIQUE (series_id, series_date)` (`event_series_date_uq`) y el índice parcial `event_series_starts_idx`. Los eventos existentes quedan sin serie. Sin cambio de comportamiento hasta que alguien cree una serie. **Reversión manual solo si `event_series` está vacía**: ver 27.4.

### 27.1 Respaldo previo y prueba de V33 sobre una copia

1. **Respaldo previo:** anotar antes el recuento original de eventos con el rol dueño (`SELECT count(*) FROM event;`, el número que se compara en el paso 2) y hacer el `pg_dump -Fc` en el CT 103 (`/root/backups/pre-v33-<fecha>.dump`) con `SELECT max(version::int) FROM flyway_schema_history WHERE success;` = 32.
2. **Ensayar V33 sobre una copia** del respaldo (por ejemplo `aulas_v33test`, creada con `createdb` y `pg_restore`): aplicar el script con `psql -v ON_ERROR_STOP=1 -f V33__event_series.sql` y comprobar **con el rol dueño** (con `aulas_app` la RLS oculta las filas y las consultas darían 0):

   ```sql
   -- la tabla con RLS forzada (relforcerowsecurity = true) y su política
   SELECT relname, relforcerowsecurity FROM pg_class WHERE relname = 'event_series';
   SELECT policyname FROM pg_policies WHERE tablename = 'event_series';
   -- los CHECK y el UNIQUE
   SELECT conname FROM pg_constraint
    WHERE conname IN ('event_series_end_ck', 'event_series_weekdays_ck', 'event_series_pair_ck', 'event_series_date_uq');
   -- el día del ancla de la regla, obligatorio
   SELECT data_type, is_nullable FROM information_schema.columns WHERE table_name = 'event_series' AND column_name = 'start_date';
   -- los eventos existentes conservan su recuento (todos sin serie)
   SELECT count(*) AS eventos, count(series_id) AS con_serie FROM event;
   ```

   Esperado: `event_series` con `relforcerowsecurity = true`; la política `tenant_isolation`; las cuatro restricciones; `start_date` de tipo `date` con `is_nullable = NO`; el recuento de `event` **igual al anotado en el paso 1** y `con_serie` = 0. Comprobar también que `aulas_app` sigue sin superusuario ni `bypassrls` (consulta de §20.1).
3. **Borrar la copia** (`dropdb aulas_v33test`) al terminar las comprobaciones.

### 27.2 Despliegue

**Sin variables nuevas**: ni `compose.prod.yml` ni `.env` cambian (siguen valiendo las `CALENDAR_*` opcionales de §26.2).

1. **Backend primero:** reconstruir y arrancar `app` ×2 y `platform-app`; Flyway aplica V33 (32 → 33; con dos instancias, arrancar una y esperar el readiness). Esperar a que todas estén sanas **antes** de tocar los Workers.
2. **Workers después:** reconstruir y redesplegar `aulasvirtuales-frontend` y `aulasvirtuales-admin` (`pnpm build` + `pnpm cf:build`, §3; Node 24). El frontend nuevo manda `recurrence` y `scope`, que el backend anterior ignoraría (crearía un evento suelto en vez de una serie) o rechazaría.

El presupuesto de bundle de `/tenant/courses/[id]` queda en 323 KB frente a la excepción de 325 KB (la fase 1 dejó 319): **solo 2 KB de margen**. Si `npm run build` falla por el presupuesto, ver el pendiente de recorte de esa ruta en `memory/tasks/backlog.md` antes de subir la excepción.

### 27.3 Humo

En la institución `testing`:

1. Crear una serie semanal de 3 ocurrencias en un curso (`POST /api/tenant/courses/{curso}/events` con `recurrence: {"freq":"WEEKLY","interval":1,"weekdays":["TU"],"count":3}`, o con «Repetir» en el diálogo): responde la primera ocurrencia (201) y `GET /api/tenant/calendar` devuelve las 3, cada una con su `series`.
2. Verla como alumno matriculado: las 3 ocurrencias en la pestaña Calendario y **un solo** aviso `event.created` en la campana.
3. Borrar una ocurrencia (`DELETE /api/tenant/events/{id}?scope=THIS`): quedan 2 y el alumno recibe `event.cancelled` de esa ocurrencia.
4. Cambiar la hora de toda la serie (`PATCH /api/tenant/events/{id}?scope=ALL` con otra `startsAt` el mismo día): las ocurrencias futuras pasan a la hora nueva y conservan sus ids.
5. `GET /api/tenant/events/{id}.ics?scope=ALL` responde **200** con `Content-Type: text/calendar` y un `VEVENT` por ocurrencia futura.
6. Limpiar: borrar el resto de la serie con `?scope=ALL`.

### 27.4 Reversión (solo si `event_series` está vacía)

Si ya existe alguna fila en `event_series` **no revertir**: son datos de las instituciones y sus ocurrencias dependen de ella. Comprobarlo: `SELECT count(*) FROM event_series;` debe dar 0. Si está vacía, con el rol dueño y con `app` y `platform-app` parados, antes de desplegar el backend anterior:

```sql
BEGIN;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM event_series) THEN RAISE EXCEPTION 'hay series: no revertir'; END IF; END $$;
ALTER TABLE event DROP COLUMN detached, DROP COLUMN series_date, DROP COLUMN series_id;
DROP TABLE event_series;
DELETE FROM flyway_schema_history WHERE version = '33';
COMMIT;
```

El `DROP COLUMN` arrastra `event_series_pair_ck`, `event_series_date_uq` y `event_series_starts_idx`. Alternativa más simple: restaurar el `pg_dump` de 27.1 con el backend anterior (pierde lo ocurrido desde el respaldo).

**Revertir solo el código** (backend y Workers anteriores sobre el esquema V33, sin tocar la base) es seguro: el cambio es aditivo y el código anterior no lee `event_series` ni las columnas nuevas de `event`, así que sus ocurrencias quedan como eventos sueltos. Es la vía cuando ya existen series; Flyway del backend anterior no se queja de una versión aplicada más nueva que las suyas (`spring.flyway.ignore-migration-patterns` por defecto ignora las futuras). Al volver a desplegar la fase 2 las series siguen ahí.

### 27.5 Vigilancia la primera semana

Con el rol dueño: series por institución y cuántas ocurrencias tiene cada una, para detectar series vacías o desproporcionadas.

```sql
SELECT s.tenant_id, s.id, s.freq, count(e.id) AS ocurrencias, count(*) FILTER (WHERE e.detached) AS desprendidas
  FROM event_series s LEFT JOIN event e ON e.series_id = s.id
 GROUP BY 1, 2, 3 ORDER BY ocurrencias DESC;
```

Revisar las que pasen de 100 ocurrencias: una serie nueva tiene como mucho 100, pero regenerar con «Todos» desde una ocurrencia intermedia conserva las anteriores (pasadas y futuras) y suma las nuevas, así que una serie editada puede superarlas sin ser un error.

## 28. Calendario fase 3A: vista de mes y recorte de portada (solo frontend)

Spec: `docs/superpowers/specs/2026-10-16-calendario-fase-3-diseno.md` (§3A). ADR: `memory/decisions/0075-calendario-fase-3a-vista-de-mes-y-recorte.md`. Primer subproyecto de la fase 3 del calendario (§26 y §27): **solo frontend, sin migración ni variables** (Flyway sigue en 33; `compose.prod.yml` y `.env` no cambian). Implementada en la rama `feat/calendario-fase-3`, **fusionada a `main` (`d1aa9eb1`) y desplegada el 2026-10-16** (Workers: frontend `e1036eee`, admin `c7834dea`; backend sin cambios). Humo sin sesión hecho; el humo autenticado de §28.3 queda pendiente de un usuario de prueba.

**Qué hace:** la pestaña Calendario del curso y `/calendar` ganan un conmutador «Agenda / Mes» (`?vista=mes` en la URL, Agenda por defecto) con una cuadrícula de mes en la zona del usuario (lunes primero, «+N más», lista del día, teclado); y el diálogo del evento recorta la portada a 3:1 en el navegador antes de subirla. Usa el mismo `GET /api/tenant/calendar` de siempre (una consulta por mes, ≤ 42 días). Además baja la ruta `/tenant/courses/[id]` de 323 a 312 KB y su excepción de bundle de 325 a 315 KB (queda en 313 KB con la vista de mes y el recortador, que son diferidos).

### 28.1 Despliegue

Solo Workers: **no hace falta reconstruir el backend ni aplicar migración** (un backend de la fase 2 ya sirve; Flyway sigue en 33). Desde `frontend/`, con Node 24 (`nvm use 24`):

1. Comprobar el presupuesto: `pnpm build` debe terminar con «✔ Presupuesto OK» (`/tenant/courses/[id]` en 313 KB frente a 315).
2. Construir el bundle de OpenNext y desplegar los dos Workers, con la cuenta indicada en cada comando (wrangler ve varias, §3):

   ```bash
   pnpm cf:build
   ```

   ```bash
   CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83 pnpm cf:deploy:public
   ```

   ```bash
   CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83 pnpm cf:deploy:admin
   ```

   Si el token OAuth de wrangler caducó, `npx wrangler whoami` lo refresca.

### 28.2 Reversión

Redesplegar la versión anterior de los Workers. No hay esquema ni datos que deshacer; las portadas ya subidas son imágenes normales.

### 28.3 Humo

En la institución `testing`, con un usuario docente y uno alumno:

1. Abrir `/calendar` (o la pestaña Calendario de un curso) y elegir «Mes»: la URL pasa a `?vista=mes`; recargar la página conserva la vista de mes y quitar el parámetro vuelve a la Agenda.
2. Navegar con «‹», «›» y «Hoy»: el título cambia de mes en el idioma del usuario y se ven los eventos del mes (hasta 3 por día y «+N más»).
3. Pulsar un día: debajo aparece la lista de ese día. Pulsar un evento: se abre el detalle (`?evento=ID`).
4. Teclado: Tab entra a la cuadrícula **una sola vez** (no recorre cada celda), flechas mueven entre días, RePág/AvPág cambian de mes e Intro abre la lista del día.
5. Como docente, «Nuevo evento» → elegir una imagen de portada: aparece el recortador 3:1; mover y hacer zoom, «Aplicar» y guardar el evento; la portada se ve encuadrada a 3:1 en el detalle del evento; en la tarjeta, la miniatura. Cancelar el recorte deja el evento sin portada nueva. Con el recortador abierto, «Guardar» no envía y pide aplicar o cancelar el recorte, y Escape cancela el recorte sin cerrar el diálogo.
6. Limpiar el evento de prueba.

## 29. Calendario fase 3B: asistencia (V34)

Spec: `docs/superpowers/specs/2026-10-16-calendario-fase-3-diseno.md` (§3B). ADR: `memory/decisions/0076-calendario-fase-3b-asistencia.md`. Segundo subproyecto de la fase 3 del calendario (§26, §27 y §28). Implementada en la rama `feat/calendario-fase-3b`, **fusionada a `main` (`5e30dd13`) y desplegada el 2026-10-16: respaldo `/root/backups/pre-v34-20261016-1532.dump`, V34 ensayada sobre una copia con las comprobaciones de §29.1 correctas, Flyway 33 → 34, Workers frontend `9a824140` y admin `db587477`**. Humo sin sesión hecho (rutas protegidas redirigen al login, `PUT …/attendance` sin sesión da 401 por el BFF y 403 CSRF sin `Origin`); el humo con sesión de 29.3 queda pendiente de un usuario docente y uno alumno de prueba. Requiere V33 (§27) ya aplicada: Flyway 33 → 34. Sin variables nuevas.

**Qué hace:** quien ve un evento y es de su audiencia (de curso: matrícula vigente y curso no oculto para él; de institución: cualquier usuario de la institución) responde «Asistiré» o «No asistiré» desde la tarjeta o el detalle, y puede cambiar o retirar la respuesta mientras el evento no haya terminado (después, 422 `EVENT_ATTENDANCE_CLOSED`). La respuesta es por ocurrencia; en una serie, «También para las siguientes de la serie» (`scope=ALL`) la escribe en esa ocurrencia y en las siguientes que aún no hayan terminado. Todos ven los totales; quien puede editar el evento ve además, tras «Ver asistentes», quién asistirá, quién no y cuántos de la audiencia no han respondido. Responder no avisa a nadie. La tabla entra en el respaldo por institución tras `event`.

**Migración aditiva:** `V34__event_attendance.sql` no toca filas existentes. Crea la tabla `event_attendance` (`tenant_id`, `event_id`, `user_id`, `status`, `responded_at`; PK `(event_id, user_id)`; tres FK —institución, evento y usuario— con `ON DELETE CASCADE`), el `CHECK` `event_attendance_status_ck` (`GOING` o `NOT_GOING`), los índices `event_attendance_tenant_idx` y `event_attendance_user_idx`, y RLS `ENABLE` + `FORCE` con la política `tenant_isolation`. Sin cambio de comportamiento hasta que alguien responda. **Reversión de esquema manual solo si `event_attendance` está vacía**: ver 29.4.

### 29.1 Respaldo previo y prueba de V34 sobre una copia

1. **Respaldo previo:** anotar antes el recuento de eventos con el rol dueño (`SELECT count(*) FROM event;`, el número que se compara en el paso 2) y hacer el `pg_dump -Fc` en el CT 103 (`/root/backups/pre-v34-<fecha>.dump`) con `SELECT max(version::int) FROM flyway_schema_history WHERE success;` = 33.
2. **Ensayar V34 sobre una copia** del respaldo (por ejemplo `aulas_v34test`, creada con `createdb` y `pg_restore`): aplicar el script con `psql -v ON_ERROR_STOP=1 -f V34__event_attendance.sql` y comprobar **con el rol dueño** (con `aulas_app` la RLS oculta las filas y las consultas darían 0):

   ```sql
   -- la tabla con RLS forzada (relforcerowsecurity = true) y su política
   SELECT relname, relforcerowsecurity FROM pg_class WHERE relname = 'event_attendance';
   SELECT policyname FROM pg_policies WHERE tablename = 'event_attendance';
   -- la PK, el CHECK y las FK
   SELECT conname FROM pg_constraint WHERE conrelid = 'event_attendance'::regclass ORDER BY 1;
   SELECT confrelid::regclass, confdeltype FROM pg_constraint WHERE conrelid = 'event_attendance'::regclass AND contype = 'f' ORDER BY 1;
   -- los eventos existentes conservan su recuento
   SELECT count(*) FROM event;   -- igual al anotado antes
   ```

   Esperado: `event_attendance` con `relforcerowsecurity = true`; la política `tenant_isolation`; la PK, el `CHECK` `event_attendance_status_ck` y las tres FK (a `app_user`, `event` y `tenant`) con `confdeltype = c` (cascada); el recuento de `event` **igual al anotado en el paso 1**. Comprobar también que `aulas_app` sigue sin superusuario ni `bypassrls` (consulta de §20.1).
3. **Borrar la copia** (`dropdb aulas_v34test`) al terminar las comprobaciones.

### 29.2 Despliegue

**Sin variables nuevas**: ni `compose.prod.yml` ni `.env` cambian.

1. **Backend primero:** reconstruir y arrancar `app` ×2 y `platform-app`; Flyway aplica V34 (33 → 34; con dos instancias, arrancar una y esperar el readiness). Esperar a que todas estén sanas **antes** de tocar los Workers: el frontend nuevo llama a `/attendance` y espera `attendance` en cada evento, que el backend anterior no tiene.
2. **Workers después:** desde `frontend/`, con Node 24 (`nvm use 24`), `pnpm build` debe terminar con «✔ Presupuesto OK»; luego construir el bundle de OpenNext y desplegar los dos Workers con la cuenta indicada en cada comando (como en §28.1):

   ```bash
   pnpm cf:build
   ```

   ```bash
   CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83 pnpm cf:deploy:public
   ```

   ```bash
   CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83 pnpm cf:deploy:admin
   ```

   Si el token OAuth de wrangler caducó, `npx wrangler whoami` lo refresca.

El presupuesto de bundle de `/tenant/courses/[id]` queda en **314 KB** (256 inicial + 57/58 diferidos) frente a la excepción de **315 KB** (eran 313 KB antes de 3B): **solo 1 KB de margen**. La lista de asistentes va con `React.lazy` y se monta al pulsar «Ver asistentes», así que no cuenta. Si `pnpm build` falla por el presupuesto, ver el pendiente de recorte de esa ruta en `memory/tasks/backlog.md` antes de subir la excepción.

### 29.3 Humo

En la institución `testing`, con un usuario docente y uno alumno matriculado en un curso con un evento futuro (una serie semanal de 3 ocurrencias sirve para todo):

1. Como alumno, pulsar «Asistiré» en la tarjeta del evento: el botón queda pulsado y se ve «1 asistirá · 0 no».
2. Pulsar «No asistiré»: cambia la respuesta y los totales («0 asistirán · 1 no»). Pulsar el botón activo la retira.
3. En una serie, marcar «También para las siguientes de la serie» y responder: la respuesta aparece en esa ocurrencia y en las siguientes, no en las anteriores.
4. Como docente, abrir el detalle y pulsar «Ver asistentes»: aparece el nombre del alumno bajo «Asistirán (1)» y el recuento de las personas «sin responder».
5. Un evento ya terminado **con respuestas previas** muestra los totales sin botones (p. ej. la primera ocurrencia de la serie del paso 3, respondida antes de que terminara); sin respuestas no muestra nada. En ambos casos `PUT /api/tenant/events/{id}/attendance` responde 422 `EVENT_ATTENDANCE_CLOSED`.
6. Limpiar: borrar el evento o la serie de prueba (las respuestas se borran en cascada).

### 29.4 Reversión

**Revertir solo el código** (backend y Workers anteriores sobre el esquema V34, sin tocar la base) es seguro: el cambio es aditivo y el código anterior no lee `event_attendance`. Flyway del backend anterior no se queja de una versión aplicada más nueva que las suyas. Es la vía cuando ya existen respuestas.

**Orden al revertir solo el código: primero los Workers anteriores y después el backend.** Así el frontend nuevo nunca habla con un backend sin `attendance` en las vistas de evento: aunque ahora lo tolera (no pinta botones ni totales), no es un estado que se deba dejar a propósito.

**Reversión de esquema solo si `event_attendance` está vacía** (`SELECT count(*) FROM event_attendance;` debe dar 0; si hay respuestas **no revertir**: son datos de las instituciones). Con el rol dueño y con `app` y `platform-app` parados, antes de desplegar el backend anterior:

```sql
BEGIN;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM event_attendance) THEN RAISE EXCEPTION 'hay respuestas: no revertir'; END IF; END $$;
DROP TABLE event_attendance;
DELETE FROM flyway_schema_history WHERE version = '34';
COMMIT;
```

Alternativa más simple: restaurar el `pg_dump` de 29.1 con el backend anterior (pierde lo ocurrido desde el respaldo).

## 30. Landing del apex, quinta pasada (solo frontend)

ADR: `memory/decisions/0078-landing-del-apex-quinta-pasada-geist-escenario-bento.md`. Rediseño visual de `aulasvirtuales.cloud` (`frontend/src/components/landing/` y `messages/*.json`): **solo el Worker público, sin backend, migración ni variables** (Flyway sigue en 34). Fusionada a `main` (`40b6c32e`) y **desplegada el 2026-10-16: Worker `aulasvirtuales-frontend` versión `f3a15913` (anterior `9a824140`)**; las enmiendas 1 y 2 del ADR-0078 (portada con el arte del tema y pasada de detalle, `main` `de518ac4`) **desplegadas el mismo día en la versión `7a2962da` (anterior `f3a15913`, para rollback)**. El Worker `admin` no cambia (la landing no se sirve en modo `admin`).

### 30.1 Despliegue

Desde `frontend/`, con Node 24: `pnpm build` («✔ Presupuesto OK»), `pnpm cf:build` y `CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83 pnpm cf:deploy:public` (§28.1).

### 30.2 Reversión

Redesplegar la versión anterior del Worker público (`wrangler rollback` o `wrangler versions deploy` a `9a824140`). No hay datos que deshacer.

### 30.3 Humo (hecho el 2026-10-16, repetido con `7a2962da`)

- `https://aulasvirtuales.cloud/` 200 con el titular «Tu campus virtual, listo esta tarde.» y sin `font-serif`; con `7a2962da`, además, `data-site-art="aurora"` en la portada del campus de muestra, «12 lecciones» en el catálogo, botones con `transform` en la transición y `/landing/hero.webp` 404 (borrada); `/register` 200; `/login` y `/console/tenants` del apex 404 (portal cerrado); `testing.aulasvirtuales.cloud/` y `/login` 200; `/landing/hero.webp` y `/brand/logo-lockup.svg` 200.
- `GET /bff/public/slugs/testing/availability` responde `{"available":false}` (el lanzador del hero comprueba direcciones reales).
- En el navegador a 1440 px: hero con el campus de muestra sobre el escenario, bento de «Funciones», precios con los planes reales; sin errores de consola. La sección «Instituciones» no aparece porque el backend no expone el directorio público (comportamiento esperado, §ADR-0035).

## 31. Calendario fase 3C: audiencia por cohorte (V35)

Spec: `docs/superpowers/specs/2026-10-16-calendario-fase-3-diseno.md` (§3C). ADR: `memory/decisions/0079-calendario-fase-3c-audiencia-por-cohorte.md`. Tercer subproyecto de la fase 3 del calendario (§26 a §29). Implementada en la rama `feat/calendario-fase-3c` (base `main` `756557df`), **fusionada a `main` (`c1fa757b`) y desplegada el 2026-10-16: respaldo `/root/backups/pre-v35-20261016-1823.dump`, V35 ensayada sobre una copia con las comprobaciones de §31.1 correctas, Flyway 34 → 35, Workers frontend `c17e1ddd` y admin `9347eb40`**. Al fusionar, `main` traía la landing del apex (ADR-0077 y 0078, §30), así que esta sección pasó a §31 y su ADR a 0079. Humo sin sesión hecho (rutas protegidas redirigen al login; `GET /bff/tenant/calendar/cohorts` sin sesión da 401); el humo con sesión de 31.3 queda pendiente de un docente y dos alumnos de prueba. Requiere V34 (§29) ya aplicada: Flyway 34 → 35. Sin variables nuevas.

**Qué hace:** un evento, o una serie, se puede limitar a **una cohorte** de la institución. Un evento de curso con cohorte lo ven los miembros con matrícula vigente del curso que además son de la cohorte; uno de institución con cohorte, los miembros de la cohorte; quien puede editar el evento lo ve siempre. La audiencia decide la visibilidad (calendario, próximos eventos, lista del curso, `.ics`), los avisos (creado, recordatorio, cancelado) y la asistencia de 3B (`canRespond`, «sin responder»). Se calcula al consultar: entrar o salir de la cohorte cambia lo que se ve al momento; los avisos ya enviados no se retiran. El diálogo del evento ofrece «Para: Todo el curso / Una cohorte» con las cohortes elegibles (`GET /api/tenant/calendar/cohorts?courseId=`: en un curso, las que tienen algún miembro matriculado en él; en la institución, todas) y la tarjeta y el detalle muestran «Solo para {nombre}». **Borrar una cohorte no borra eventos:** quedan sin cohorte y vuelven a verse en todo su ámbito (la cohorte acota relevancia, no es un permiso de confidencialidad; ver el ADR).

**Migración aditiva:** `V35__event_cohort.sql` no toca filas existentes. Añade `event_series.cohort_id` y `event.cohort_id` (`uuid`, nulables, FK a `cohort(id)` con `ON DELETE SET NULL`) y los índices parciales `event_series_cohort_idx` y `event_cohort_idx` (`WHERE cohort_id IS NOT NULL`). Sin cambio de comportamiento hasta que alguien elija una cohorte. **Reversión de esquema manual solo si ninguna fila tiene `cohort_id`**: ver 30.4.

### 31.1 Respaldo previo y prueba de V35 sobre una copia

1. **Respaldo previo:** anotar antes los recuentos con el rol dueño (`SELECT (SELECT count(*) FROM event) AS eventos, (SELECT count(*) FROM event_series) AS series;`, los números que se comparan en el paso 2) y hacer el `pg_dump -Fc` en el CT 103 (`/root/backups/pre-v35-<fecha>.dump`) con `SELECT max(version::int) FROM flyway_schema_history WHERE success;` = 34.
2. **Ensayar V35 sobre una copia** del respaldo (por ejemplo `aulas_v35test`, creada con `createdb` y `pg_restore`): aplicar el script con `psql -v ON_ERROR_STOP=1 -f V35__event_cohort.sql` y comprobar **con el rol dueño** (con `aulas_app` la RLS oculta las filas y las consultas darían 0):

   ```sql
   -- las dos columnas: uuid y nulables
   SELECT table_name, column_name, data_type, is_nullable FROM information_schema.columns
     WHERE column_name = 'cohort_id' AND table_name IN ('event', 'event_series') ORDER BY 1;
   -- las FK a cohort con ON DELETE SET NULL (confdeltype = 'n')
   SELECT conrelid::regclass, confrelid::regclass, confdeltype::text FROM pg_constraint
     WHERE contype = 'f' AND confrelid = 'cohort'::regclass AND conrelid IN ('event'::regclass, 'event_series'::regclass) ORDER BY 1;
   -- los dos índices
   SELECT indexname FROM pg_indexes WHERE indexname IN ('event_cohort_idx', 'event_series_cohort_idx') ORDER BY 1;
   -- los recuentos no cambian y ninguna fila tiene cohorte
   SELECT count(*) FROM event;                 -- igual al anotado antes
   SELECT count(*) FROM event_series;          -- igual al anotado antes
   SELECT count(cohort_id) FROM event;         -- 0
   SELECT count(cohort_id) FROM event_series;  -- 0
   ```

   Esperado: `event.cohort_id` y `event_series.cohort_id` de tipo `uuid` y `is_nullable = YES`; dos FK a `cohort` con `confdeltype = n`; los índices `event_cohort_idx` y `event_series_cohort_idx`; los recuentos de `event` y `event_series` **iguales a los anotados en el paso 1** y `count(cohort_id)` = 0 en ambas tablas. Comprobar también que `aulas_app` sigue sin superusuario ni `bypassrls` (consulta de §20.1).
3. **Borrar la copia** (`dropdb aulas_v35test`) al terminar las comprobaciones.

### 31.2 Despliegue

**Sin variables nuevas**: ni `compose.prod.yml` ni `.env` cambian.

1. **Backend primero:** reconstruir y arrancar `app` ×2 y `platform-app`; Flyway aplica V35 (34 → 35; con dos instancias, arrancar una y esperar el readiness). Esperar a que todas estén sanas **antes** de tocar los Workers: el frontend nuevo llama a `/api/tenant/calendar/cohorts`, manda `audience` al crear y espera `cohort` en cada evento, que el backend anterior no tiene.
2. **Workers después:** desde `frontend/`, con Node 24 (`nvm use 24`), `pnpm build` debe terminar con «✔ Presupuesto OK»; luego construir el bundle de OpenNext y desplegar los dos Workers con la cuenta indicada en cada comando (como en §28.1):

   ```bash
   pnpm cf:build
   ```

   ```bash
   CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83 pnpm cf:deploy:public
   ```

   ```bash
   CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83 pnpm cf:deploy:admin
   ```

   Si el token OAuth de wrangler caducó, `npx wrangler whoami` lo refresca.

El presupuesto de bundle de `/tenant/courses/[id]` sigue en **314 KB** frente a la excepción de **315 KB** (3C no lo cambia: el diálogo va con `React.lazy`): **1 KB de margen**. Si `pnpm build` falla por el presupuesto, ver el pendiente de recorte de esa ruta en `memory/tasks/backlog.md` antes de subir la excepción.

### 31.3 Humo

En la institución `testing`, con un docente y dos alumnos matriculados en un curso de prueba. **Crear una cohorte propia para el humo** (p. ej. «Humo 3C») con solo el primer alumno como miembro; el segundo alumno no pertenece a ella. No usar una cohorte existente: el paso 5 la borra.

1. Como docente, crear un evento del curso que se repita cada semana, 3 veces, con «Para: Una cohorte» y elegir «Humo 3C» (solo salen las cohortes que tienen algún miembro matriculado en el curso). La tarjeta muestra «Solo para Humo 3C». Desprender la tercera ocurrencia editándola con «Solo este evento» (p. ej. cambiando su título).
2. Como el primer alumno (de la cohorte), ver el evento en el calendario y en la lista del curso, y recibir el aviso de creación.
3. Como el segundo alumno, **no** ver el evento (ni en el calendario, ni en próximos, ni abriendo su enlace: 404) y no recibir el aviso.
4. Como docente, comprobar que sigue viendo el evento aunque no sea de la cohorte. Editar la **primera** ocurrencia (no la desprendida) con «Todos» y cambiar «Para» a «Todo el curso»: las ocurrencias futuras, también la desprendida, quedan abiertas al segundo alumno. Volver a elegir «Humo 3C» con «Todos» desde esa misma ocurrencia antes del paso 5.
5. Borrar la cohorte «Humo 3C» y comprobar que el evento queda **abierto** a todo el curso y sin etiqueta.
6. Limpiar: borrar el evento o la serie de prueba (la cohorte «Humo 3C» ya se borró en el paso 5).

### 31.4 Reversión

**Revertir solo el código** (backend y Workers anteriores sobre el esquema V35, sin tocar la base) es seguro: el cambio es aditivo y el código anterior no lee `cohort_id`. Flyway del backend anterior no se queja de una versión aplicada más nueva que las suyas. Ojo: mientras tanto los eventos que ya tengan cohorte **se verán en todo su ámbito**. Es la vía cuando ya existen eventos con cohorte.

**Orden al revertir solo el código: primero los Workers anteriores y después el backend.** Así el frontend nuevo nunca habla con un backend sin `cohort` en las vistas de evento ni sin `/calendar/cohorts`.

**Reversión de esquema solo si ninguna fila tiene `cohort_id`** (`SELECT count(cohort_id) FROM event;` y `SELECT count(cohort_id) FROM event_series;` deben dar 0; si hay filas con cohorte **no revertir**: son decisiones de las instituciones). Con el rol dueño y con `app` y `platform-app` parados, antes de desplegar el backend anterior:

```sql
BEGIN;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM event WHERE cohort_id IS NOT NULL) OR EXISTS (SELECT 1 FROM event_series WHERE cohort_id IS NOT NULL) THEN RAISE EXCEPTION 'hay eventos con cohorte: no revertir'; END IF; END $$;
ALTER TABLE event DROP COLUMN cohort_id;
ALTER TABLE event_series DROP COLUMN cohort_id;
DELETE FROM flyway_schema_history WHERE version = '35';
COMMIT;
```

Al quitar las columnas desaparecen también sus FK e índices. Alternativa más simple: restaurar el `pg_dump` de 31.1 con el backend anterior (pierde lo ocurrido desde el respaldo).

## 32. Calendario fase 3D: suscripción al calendario por enlace secreto (V36)

Spec: `docs/superpowers/specs/2026-10-16-calendario-fase-3-diseno.md` (§3D). ADR: `memory/decisions/0080-calendario-fase-3d-suscripcion.md`. Cuarto y último subproyecto de la fase 3 del calendario (§26 a §29 y §31). Implementada en la rama `feat/calendario-fase-3d` (base `main` `9e9f6ae8`, el commit del plan, hijo de `31a67ef5`; commits `6bb78361`, `f6617104`, `d30e51e5`, `0d5873e7`, `069b1931`, `c496e1d3` más el de documentación) y **fusionada a `main` (`4611329c`, avance rápido) y desplegada el 2026-10-16: respaldo `/root/backups/pre-v36-20261016-2023.dump`, V36 ensayada sobre una copia con las comprobaciones de §32.1 correctas, Flyway 35 → 36, Workers frontend `0e44626c` y admin `b5301cab`**. Humo sin sesión hecho (token inventado de 43 caracteres, token corto y sin `.ics` dan `404` `application/problem+json` con `no-store` y sin `Set-Cookie`; `GET /bff/tenant/calendar/feed` sin sesión da 401; `/calendar` redirige al login); el humo con sesión de 32.3 queda pendiente de un usuario de prueba. Requiere V35 (§31) ya aplicada: Flyway 35 → 36. **Sin variables nuevas** (la propiedad `app.rate-limit.calendar-feed-per-minute` tiene valor por defecto 60).

**Qué hace:** cada usuario de una institución puede suscribir su calendario externo (Google Calendar, Outlook, Apple) a un enlace secreto que se refresca solo: `https://<institución>/api/public/calendar/feed/<token>.ics` (y su forma `webcal://`). El feed trae los eventos **que ese usuario ve** (mismas reglas que `/calendar`, con la audiencia por cohorte de 3C) desde 30 días atrás hasta 180 adelante, como mucho 500, con el mismo `VEVENT` del `.ics` actual y sin entregas. El usuario gestiona su enlace desde `/calendar` → «Suscribirse» (copiar, instrucciones para Google, Outlook y Apple, «Generar un enlace nuevo», que invalida el anterior, y «Desactivar»). Un solo enlace por usuario; no caduca solo. En la base solo está el hash SHA-256 del token, que no entra en el respaldo por institución ni se registra en logs.

**Migración aditiva:** `V36__calendar_feed.sql` crea la tabla `calendar_feed(tenant_id, user_id, token_hash, created_at, last_used_at)` con `user_id` clave primaria y único (FK a `app_user` `ON DELETE CASCADE`), `tenant_id` FK a `tenant` `ON DELETE CASCADE`, `token_hash` único global con `CHECK (char_length(token_hash) = 64)`, el índice `calendar_feed_tenant_idx` y **RLS forzada** con la política `tenant_isolation`. No toca ninguna fila existente. **El feed solo funciona con backend y Workers desplegados**: la URL pública es una ruta de Next en el Worker de la institución que reenvía al backend sin cookies.

### 32.1 Respaldo previo y prueba de V36 sobre una copia

1. **Respaldo previo:** anotar antes el recuento con el rol dueño (`SELECT count(*) AS eventos FROM event;`, el número que se compara en el paso 2) y hacer el `pg_dump -Fc` en el CT 103 (`/root/backups/pre-v36-<fecha>.dump`) con `SELECT max(version::int) FROM flyway_schema_history WHERE success;` = 35.
2. **Ensayar V36 sobre una copia** del respaldo (por ejemplo `aulas_v36test`, creada con `createdb` y `pg_restore`): aplicar el script **con el rol dueño** y `psql -v ON_ERROR_STOP=1 -f V36__calendar_feed.sql`, y comprobar también con el rol dueño (con `aulas_app` la RLS oculta las filas):

   ```sql
   -- la tabla y sus columnas
   SELECT column_name, data_type, is_nullable FROM information_schema.columns
     WHERE table_name = 'calendar_feed' ORDER BY ordinal_position;
   -- RLS activada y forzada, y la política
   SELECT relrowsecurity, relforcerowsecurity FROM pg_class WHERE oid = 'calendar_feed'::regclass;
   SELECT polname, pg_get_expr(polqual, polrelid), pg_get_expr(polwithcheck, polrelid) FROM pg_policy
     WHERE polrelid = 'calendar_feed'::regclass;
   -- clave primaria, únicos, CHECK y claves foráneas
   SELECT conname, contype::text, pg_get_constraintdef(oid) FROM pg_constraint
     WHERE conrelid = 'calendar_feed'::regclass ORDER BY contype, conname;
   -- las FK en cascada (confdeltype = 'c')
   SELECT conrelid::regclass, confrelid::regclass, confdeltype::text FROM pg_constraint
     WHERE contype = 'f' AND conrelid = 'calendar_feed'::regclass ORDER BY 2;
   -- el índice
   SELECT indexname FROM pg_indexes WHERE tablename = 'calendar_feed' ORDER BY 1;
   -- la tabla nace vacía y el recuento de eventos no cambia
   SELECT count(*) FROM calendar_feed;   -- 0
   SELECT count(*) FROM event;           -- igual al anotado antes
   ```

   Esperado: columnas `tenant_id`, `user_id`, `token_hash`, `created_at`, `last_used_at` (`last_used_at` nulable, el resto `NOT NULL`); `relrowsecurity` y `relforcerowsecurity` en `true`; la política `tenant_isolation` con `tenant_id = app_current_tenant()` en `USING` y en `WITH CHECK`; la clave primaria sobre `user_id` (PostgreSQL descarta el `UNIQUE` en línea de `user_id` porque repite la clave primaria), el único de `token_hash`, el `CHECK` `calendar_feed_token_hash_ck` (`char_length(token_hash) = 64`) y dos FK (a `app_user` y a `tenant`) con `confdeltype = c`; los tres índices `calendar_feed_pkey`, `calendar_feed_tenant_idx` y `calendar_feed_token_hash_key` (no hay `calendar_feed_user_id_key`; comprobado en el ensayo del 2026-10-16); `calendar_feed` vacía y el recuento de `event` **igual al anotado en el paso 1**. Comprobar también que `aulas_app` sigue sin superusuario ni `bypassrls` (consulta de §20.1).
3. **Borrar la copia** (`dropdb aulas_v36test`) al terminar las comprobaciones.

### 32.2 Despliegue

**Sin variables nuevas**: ni `compose.prod.yml` ni `.env` cambian.

1. **Backend primero:** reconstruir y arrancar `app` ×2 y `platform-app`; Flyway aplica V36 (35 → 36; con dos instancias, arrancar una y esperar el readiness). Esperar a que todas estén sanas **antes** de tocar los Workers: la ruta de Next del feed y el diálogo «Suscribirse» llaman a `/api/public/calendar/feed/…` y a `/api/tenant/calendar/feed`, que el backend anterior no tiene.
2. **Workers después:** desde `frontend/`, con Node 24 (`nvm use 24`), `pnpm build` debe terminar con «✔ Presupuesto OK»; luego construir el bundle de OpenNext y desplegar los dos Workers con la cuenta indicada en cada comando (como en §28.1):

   ```bash
   pnpm cf:build
   ```

   ```bash
   CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83 pnpm cf:deploy:public
   ```

   ```bash
   CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83 pnpm cf:deploy:admin
   ```

   Si el token OAuth de wrangler caducó, `npx wrangler whoami` lo refresca.

**El feed solo funciona con los dos desplegados:** el backend sin el Worker nuevo no tiene la URL pública en el host de la institución, y el Worker nuevo sin el backend nuevo reenvía a una ruta que el backend no tiene y no devuelve ningún feed. Presupuesto de bundle: `/tenant/calendar` en **250 KB** y `/tenant/courses/[id]` en **314 KB** frente a la excepción de **315 KB** (3D no lo cambia: el diálogo va con `React.lazy`). `wrangler.jsonc` no tiene `observability`: los Workers Logs no capturan URLs, así que el token no queda en ellos; **no activarla** sin quitar antes las URL del feed de lo que registra.

### 32.3 Humo

En la institución `testing`, con un usuario de prueba que vea al menos un evento. **No anotar ni pegar el enlace en ningún sitio compartido**: es un secreto; al terminar se desactiva.

1. Como el usuario, abrir `/calendar` → «Suscribirse»: se muestra el enlace y «Copiar»; el diálogo avisa de que quien lo tenga ve los eventos.
2. Abrir el enlace con `curl` (sin cookies): `curl -si 'https://testing.aulasvirtuales.cloud/api/public/calendar/feed/<token>.ics'` debe dar `200`, `Content-Type: text/calendar` y `Cache-Control: private, max-age=900`, sin `Set-Cookie`, y un `VCALENDAR` con `X-WR-CALNAME` (el nombre de la institución) y los `VEVENT` del usuario.
3. Con un evento de una cohorte a la que el usuario no pertenece, comprobar que **no** sale en el feed (y sí en el de un miembro de la cohorte).
4. Pegar el enlace en un Google Calendar de prueba («Otros calendarios» → «Desde URL») y comprobar que aparecen los eventos (Google tarda en refrescar).
5. «Generar un enlace nuevo»: el enlace viejo da `404` con `curl` y el nuevo funciona. Dos rotaciones seguidas dejan solo el último.
6. «Desactivar»: el enlace da `404`; el diálogo vuelve a ofrecer generar uno. Un token inventado (43 caracteres) y uno malformado también dan `404`.
7. Limpiar: quitar la suscripción del Google Calendar de prueba y comprobar que no queda ningún enlace activo.

**Vigilar tras desplegar:** los `429` de la clave de límite del feed del calendario (`GET /api/public/calendar/feed/*`, 60 por minuto e IP, un solo contador por IP para todos los tokens). Los rastreadores compartidos de Google y Microsoft (misma IP para muchos usuarios) y la NAT de una escuela grande pueden toparse con el tope. Si ocurre, seguimiento posible: un tope por IP más generoso más un tope por token (ver `memory/tasks/backlog.md`).

### 32.4 Reversión

**Revertir solo el código** (backend y Workers anteriores sobre el esquema V36, sin tocar la base) es seguro: el cambio es aditivo y el código anterior no lee `calendar_feed`. Flyway del backend anterior no se queja de una versión aplicada más nueva que las suyas. Mientras tanto los enlaces ya entregados dejan de funcionar pero las filas se conservan, y vuelven a servir al redesplegar 3D. Es la vía cuando ya hay enlaces creados.

**Orden al revertir solo el código: primero los Workers anteriores y después el backend.** Así el frontend nuevo nunca llama a rutas que el backend ya no tiene.

**Reversión de esquema solo si `calendar_feed` está vacía** (`SELECT count(*) FROM calendar_feed;` debe dar 0; si hay filas **no revertir**: son enlaces de los usuarios, que habría que volver a generar). Con el rol dueño y con `app` y `platform-app` parados, antes de desplegar el backend anterior. La guarda `DO` supone que el rol dueño es `SUPERUSER` o tiene `BYPASSRLS` (con `FORCE ROW LEVEL SECURITY` y un dueño normal el recuento daría 0 aunque haya enlaces): comprobarlo antes con `SELECT rolsuper, rolbypassrls FROM pg_roles WHERE rolname = current_user;` (al menos uno en `true`):

```sql
BEGIN;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM calendar_feed) THEN RAISE EXCEPTION 'hay enlaces de suscripción: no revertir'; END IF; END $$;
DROP TABLE calendar_feed;
DELETE FROM flyway_schema_history WHERE version = '36';
COMMIT;
```

Al borrar la tabla desaparecen también sus índices, restricciones y política de RLS. Alternativa más simple: restaurar el `pg_dump` de 32.1 con el backend anterior (pierde lo ocurrido desde el respaldo).

## 33. Proveedor de vídeo propio (V37)

Spec: `docs/superpowers/specs/2026-10-27-proveedor-video-service-diseno.md` (su §10 es el origen de esta sección). Contrato del servicio: `docs/integration/video-service/`. Implementada en la rama `feat/video-service-provider` (base `main` `b9dbbe94`); **sin fusionar ni desplegar** al escribir esta sección. Requiere V36 (§32) ya aplicada: Flyway 36 → 37.

**Qué hace:** añade un tercer destino de vídeo, `VIDEO_SERVICE` (el servicio propio de Kiwikoders, `https://video-api.kiwikoders.com`), junto a S3 y Bunny (§9). El navegador sube directo al bucket con una URL prefirmada que entrega el servicio (con reanudación), el servicio codifica a HLS y avisa por webhook; la reproducción es un `<iframe>` del dominio de entrega (`https://video.kiwikoders.com`) con un token de reproducción firmado por AulasVirtuales. Opcionalmente el servicio analiza cada vídeo (transcripción, resumen, capítulos) y AulasVirtuales lo indexa. Los vídeos S3, Bunny y YouTube existentes no cambian.

**Migración `V37__video_service.sql`:** amplía `media_video_provider_check` con `VIDEO_SERVICE`; añade a `media_video` las columnas de subida y análisis (`upload_expires_at`, `analysis_status`, `analysis_arev`, `analysis_error`, `analysis_ingest_failures`) y sus índices; crea la función `media_video_tenant_by_provider` (la usa el webhook para hallar la institución sin sesión); añade `media_remote_deletion.provider` (`BUNNY` por defecto) y crea tres tablas con **RLS forzada** y política `tenant_isolation`: `media_video_knowledge`, `media_video_chunk` y `media_video_chunk_embedding`. **Sustituye `tenant_quota.bunny_enabled` por `tenant_quota.video_provider`** (`S3`, `BUNNY`, `VIDEO_SERVICE` o `NULL` = el de la plataforma): *backfill* `bunny_enabled = true` → `'BUNNY'`, `false` → `NULL`, y la columna `bunny_enabled` **se elimina**. Es la única parte no aditiva (ver 33.4).

**Claves de plataforma** (ajustes cifrados con `SETTINGS_MASTER_KEY`; ninguna variable de entorno las sustituye): en `/console/settings/video-service` se escriben `media.videoservice.api_key`, `api_base_url`, `profile`, `analysis` y `analysis_language`; `project_id`, `delivery_base_url`, `playback_secret`, `webhook_secret`, `secrets_version` y `registered_webhook_url` los guarda la conexión. **La clave API se pega solo en la consola: nunca en `.env`, en el repositorio ni en un chat.** Los cambios se aplican en menos de un minuto, sin reiniciar.

### 33.1 Pasos manuales en el panel del servicio de vídeo

Los hace el operador del servicio, en `https://video-api.kiwikoders.com`, antes de configurar AulasVirtuales.

1. **Proyecto:** crear (o reutilizar) el proyecto de AulasVirtuales y anotar su `prj_…`.
2. **Perfil de almacenamiento:** el **mismo bucket R2 que ya usa AulasVirtuales** (endpoint, región `auto`, bucket, credenciales de escritura y, recomendado, credenciales de solo lectura), con `rootPrefix` p. ej. `video/`. Marcarlo como perfil por defecto del proyecto (`defaultOutputProfileId`) **o** anotar su nombre para el ajuste `media.videoservice.profile`. Pulsar «Probar» en el panel (comprueba conexión y CORS del bucket).
3. **CORS del bucket:** no se escribe a mano. Lo escribe AulasVirtuales (`BucketCorsPreparer`, botón «Preparar bucket» de `/console/settings/storage`) y la sincronización de orígenes con los dominios propios. **Atención: `PutBucketCors` reemplaza TODA la configuración CORS del bucket**, y desde V37 se ejecuta **automáticamente**: en la **primera sincronización de orígenes tras cada arranque del backend (cada despliegue o reinicio)**, y además cada vez que un guardado de ajustes o «Sincronizar orígenes ahora» detecta un cambio en la lista de orígenes o en los dominios propios verificados. Cualquier regla CORS añadida a mano en el bucket se borra en cada reinicio o despliegue, no solo cuando cambia la lista. Tras el despliegue, comprobar que «Probar» del perfil en el panel del servicio informa CORS correcto para `https://*.aulasvirtuales.cloud`.
4. **Clave API:** crearla en la consola de ComputeHub para el servicio «video»; se muestra **una sola vez**. Es lo único que se pega en AulasVirtuales.
5. **Proyecto, entrega, secretos y webhook:** nada que copiar ni pegar. Al «Conectar», AulasVirtuales los obtiene del gateway (`/v1/integration/connect`, sin rotar nada) y registra `https://api.aulasvirtuales.cloud/api/webhooks/video-service` (`MEDIA_VIDEOSERVICE_WEBHOOK_BASE_URL` + ruta).
6. **Rotaciones:** si se rota un secreto en el servicio, AulasVirtuales lo recoge sola en un máximo de 10 minutos. **Ante una clave filtrada: revocarla y además rotar los dos secretos.** El gateway debe tener las rutas `/v1/integration` antes de desplegar esta versión (sin ellas no se guarda nada).
7. **Análisis:** dejar `analysisEnabled=true` y `analysisEnabledDefault=false` en el proyecto (AulasVirtuales pide el análisis vídeo a vídeo); fijar `analysisLanguage`/`analysisOutputLanguage` = `es` si procede, y `analysisMinutesLimit` y `monthlyBudgetUsd` según presupuesto. **El análisis cuesta ≈ 0,19 USD por hora de vídeo y lo paga el proyecto del servicio**, no AulasVirtuales. Se apaga globalmente con el ajuste `media.videoservice.analysis` (en la consola: «Análisis de vídeo» → «Desactivado»); **ausente = activado**.
8. **Orígenes:** no hace falta tocarlos a mano; AulasVirtuales los sincroniza. Comprobar en el panel que aparecen `https://*.aulasvirtuales.cloud` y los dominios propios tras el primer «Sincronizar orígenes ahora». **Un dominio propio recién verificado tarda hasta 10 min en sincronizarse (`MEDIA_VIDEOSERVICE_ORIGINS_SYNC_DELAY`) y hasta 1 min más en la caché de entrega antes de poder reproducir**; hasta entonces el embed de esa institución no carga (la consola lo avisa en «Orígenes permitidos»). La lista deseada es el comodín `*.<dominio-base>` más los dominios propios verificados (el dominio base desnudo no se lista); si supera el tope del servicio, la consola muestra el aviso de exceso.

### 33.2 Despliegue de AulasVirtuales

**Variables nuevas.** Backend, todas opcionales (valor por defecto entre paréntesis; `infra/compose.prod.yml` no las pasa, igual que las de Bunny: solo llegan al contenedor `app` si se añaden a su bloque `environment`): `MEDIA_VIDEOSERVICE_WEBHOOK_BASE_URL` (`https://api.<APP_BASE_DOMAIN>`), `MEDIA_VIDEOSERVICE_PLAYBACK_TTL` (`PT2H`; el servicio admite hasta `PT24H` y con más el arranque falla), `MEDIA_VIDEOSERVICE_ORIGINS_SYNC_DELAY` (`PT10M`) y `MEDIA_VIDEOSERVICE_INDEX_ENABLED` (`true`, indexación de embeddings del conocimiento del vídeo). Frontend: **`VIDEO_SERVICE_ORIGINS`**, lista separada por espacios de orígenes que entra en `frame-src` y `connect-src` de la CSP: `"https://video.kiwikoders.com https://<endpoint del bucket R2>"` (el endpoint S3 de la cuenta, `https://<account>.r2.cloudflarestorage.com`, o el dominio público del bucket si el perfil lo usa). Vive como `vars` en `frontend/wrangler.jsonc` y `frontend/wrangler.admin.jsonc` (hoy `""`: hay que rellenarla en los dos); el compose retirado `infra/docker-compose.prod.yml` la leía de `infra/.env` y hoy no la lee ningún compose. Los secretos del servicio **no** son variables.

**Orden: backend primero, frontend inmediatamente después, configuración del servicio al final.**

1. **Respaldo previo:** `pg_dump -Fc` en el CT 103 (`/root/backups/pre-v37-<fecha>.dump`) con `SELECT max(version::int) FROM flyway_schema_history WHERE success;` = 36. Anotar `SELECT count(*) FROM tenant_quota WHERE bunny_enabled;` (con el rol dueño).
2. **Ensayar V37 sobre una copia** del respaldo (p. ej. `aulas_v37test`), con el rol dueño y `psql -v ON_ERROR_STOP=1 -f V37__video_service.sql`. Comprobar: `media_video_provider_check` admite `VIDEO_SERVICE`; existe la función `media_video_tenant_by_provider`; `SELECT count(*) FROM tenant_quota WHERE video_provider='BUNNY'` es igual al número anotado de `bunny_enabled = true`; `bunny_enabled` ya no existe; `media_video_knowledge`, `media_video_chunk` y `media_video_chunk_embedding` tienen `relrowsecurity` y `relforcerowsecurity` en `true` con la política `tenant_isolation` (consultas de §32.1); y `aulas_app` sigue sin superusuario ni `bypassrls` (§20.1). Borrar la copia al terminar.
3. **Backend:** reconstruir y arrancar `app` ×2 y `platform-app` (Flyway 36 → 37; con dos instancias, arrancar una y esperar el readiness). Esperar a que todas estén sanas.
4. **Workers, sin esperar:** un frontend antiguo no entiende `provider: "VIDEO_SERVICE"` en los tickets de subida ni `protocol` en la reproducción, y necesita `VIDEO_SERVICE_ORIGINS` en la CSP. Con `VIDEO_SERVICE_ORIGINS` ya rellena en los dos `wrangler*.jsonc`, desde `frontend/` con Node 24 (`nvm use 24`): `pnpm build` debe terminar con «✔ Presupuesto OK»; luego `pnpm cf:build` y los dos despliegues con la cuenta indicada en cada comando (como en §28.1):

   ```bash
   CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83 pnpm cf:deploy:public
   ```

   ```bash
   CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83 pnpm cf:deploy:admin
   ```

5. **Conectar el servicio** en `/console/settings/video-service`: pegar la clave API y pulsar «Conectar» («Avanzado» trae la URL del gateway ya puesta, el perfil y el análisis). Una instalación ya configurada no necesita nada: la tarea periódica completa la huella de los secretos.

**Cambio de comportamiento al configurar (importante).** Hasta que el servicio esté configurado, todo sigue yendo a S3 (o Bunny), así que los pasos 1 a 4 son seguros. **Pero en cuanto el servicio queda configurado, el destino por defecto de toda institución sin asignación explícita pasa a ser `VIDEO_SERVICE`**: configurarlo en producción cambia el comportamiento de inmediato. Para que una institución siga en S3, **antes** de configurar el servicio asignarle `S3` en su ficha («Destino de los vídeos nuevos»; la opción «Por defecto de la plataforma» sigue al destino de la plataforma). Las instituciones con Bunny ya quedaron en `BUNNY` explícito por el *backfill* de V37 y no se mueven. Solo cambia el destino de los vídeos **nuevos**; los existentes no se tocan.

**Ingesta del conocimiento y sesión de BD.** La ingesta del conocimiento de los vídeos (`VideoKnowledgeJobs`, cada minuto por institución) corre sin transacción exterior bajo un **candado consultivo de sesión** `media-knowledge:<institución>`: vale lo dicho en §20.3 (datasource directo o en modo sesión, nunca PgBouncer en modo transacción).

**Guarda de la consola.** `project_id` **no se puede cambiar (ni vaciar) mientras existan vídeos `VIDEO_SERVICE`** en cualquier institución (error `project-in-use`): los vídeos pertenecen a ese proyecto del servicio y la fila `media_video` no guarda el proyecto. Para cambiarlo hay que borrar antes esos vídeos. Repetir el mismo valor no hace nada.

**Ejecutar el e2e `frontend/e2e/material-video-service.spec.ts` solo contra una base de datos desechable o de desarrollo:** ese spec **sobrescribe los ajustes de plataforma `media.videoservice.*`** (apunta el servicio a un falso local); nunca contra producción ni contra un entorno cuyos ajustes reales se quieran conservar.

**Subtítulos y transcripción bajo demanda (V38, desplegada en producción el 2026-10-28, `main` en `2b674fbb`).** V38 (`media_video.subtitle_languages` y `storyboard`, aditiva) la aplica la reconstrucción del backend, igual que V37; no requiere volcado previo para revertirse. Para que el botón «Transcribir» funcione, el interruptor de análisis del proyecto debe estar **activado** en el panel del servicio de vídeo (§33.1 paso 7). «Transcribir» cubre los vídeos subidos antes (los analizados antes del 2026-10-28 usan «Volver a transcribir» para guardar sus idiomas); los procesados antes de la SDK 0.2.0 necesitan reproceso desde el panel del servicio (AV no ofrece botón por el coste de GPU). Ver [[0092-video-service-sdk-0-2-0-subtitulos-y-transcripcion-bajo-demanda]].

**Bucket del perfil fuera de `STORAGE_ORIGINS` (2026-12-03): `VIDEO_UPLOAD_ORIGINS`.** Con el almacenamiento de ComputeHub (OVH) el perfil del servicio de vídeo apunta a `https://s3.bhs.io.cloud.ovh.net`, y el navegador sube el archivo con un `PUT` directo a su URL firmada. Ese origen debe estar en `connect-src`: si falta, Chrome corta la petición sin enviarla (estado 0, «No se pudo subir el archivo»). `VIDEO_UPLOAD_ORIGINS` (lista separada por espacios, solo `https://` estricto) entra **solo** en `connect-src`, nunca en `img-src`, `frame-src`, `media-src` ni `script-src`. Vive en las `vars` de `frontend/wrangler.jsonc` y `frontend/wrangler.admin.jsonc`; cambiarla exige redesplegar los dos Workers. El bucket necesita además su regla CORS para `https://*.aulasvirtuales.cloud` (en ComputeHub: Almacenamiento → bucket → Ajustes → «Orígenes permitidos (CORS)»).

**Aula cómoda: mini reproductor y miniaturas (desplegada en producción el 2026-10-29, `main` en `0130e5c5`).** Sin migración V ni variable nueva (`VIDEO_SERVICE_ORIGINS` ya cubre la CSP; `MEDIA_VIDEOSERVICE_POSTER_VALIDITY` es opcional, entre `PT1H` y `PT23H`, `PT3H` por defecto). Reconstruir el backend y redesplegar los dos Workers (`aulasvirtuales-frontend` y `aulasvirtuales-admin`). Después, comprobar que `poster.jpg` responde 200 para un vídeo antiguo y uno nuevo, y que el mini reproductor y las miniaturas funcionan en un navegador real, en escritorio y en móvil. Ver [[0093-aula-comoda-poster-en-endpoint-aparte-y-mini-reproductor-css]].

**SDK 0.3.1: límites y descargas en el SDK (fusionada en `main` y desplegada en producción el 2026-11-04 junto con §34).** Sin migración V ni variable nueva: reconstruir solo el backend (`app` ×2 y `platform-app`); no hay cambio de frontend. `app.media.videoservice.request-timeout` debe ser positivo (si no, el arranque falla). Tras desplegar, comprobar que un análisis real se ingiere (conocimiento, fragmentos y Markdown) y que ninguna línea de registro lleva URLs. Ver [[0094-video-sdk-0-3-limites-ayudas-y-descargas-en-el-sdk]].

### 33.3 Humo

En una institución de prueba, con el servicio ya configurado.

1. En `/console/settings/video-service`, «Probar conexión»: debe pasar los tres pasos `auth`, `profile` y `delivery` («Conexión correcta»). «Sincronizar orígenes ahora»: la tarjeta de estado queda en verde («Orígenes sincronizados») y los orígenes coinciden con el panel del servicio. Revisar la auditoría («Prueba del servicio de vídeo», «Orígenes del servicio de vídeo sincronizados»).
2. En la ficha de la institución de prueba, «Destino de los vídeos nuevos» muestra «Servicio de vídeo» como efectivo (o asignarlo explícitamente).
3. Subir un vídeo corto como docente: aparece la fila de subida, la barra avanza y pasa a `PROCESSING`; reproducir el original en el embed mientras procesa.
4. El webhook lleva el vídeo a `READY` (o, si el aviso se pierde, el sondeo en ≤ 2 min); reproducir el HLS. Comprobar el progreso del curso (`timeupdate`) y un comentario anclado. Un token caducado a mitad de reproducción se renueva sin recargar ni perder la posición.
5. Con el análisis activado, el panel de conocimiento aparece a los pocos minutos, y «Buscar en los vídeos» funciona tras el primer tick de embeddings.
6. Borrar el ítem y comprobar en el panel del servicio que el vídeo pasa a `deleted`.
7. Con un dominio propio recién verificado, comprobar que reproduce tras ≤ 11 min (sincronización + caché de entrega).

**Vigilar tras desplegar:** `media_remote_deletion` con `provider = 'VIDEO_SERVICE'` y `attempts > 3`; los logs `videoservice` (solo clases y códigos, nunca claves ni URLs prefirmadas); los `429` del webhook (`POST /api/webhooks/video-service`, 300 por minuto e IP); y el coste del análisis en el panel del servicio (≈ 0,19 USD por hora de vídeo).

### 33.4 Reversión

**V37 no tiene migración inversa automática (solo hacia delante).** Elimina `tenant_quota.bunny_enabled` y un backend anterior no sabe leer filas `provider = 'VIDEO_SERVICE'` (enum desconocido): deshacer = restaurar el `pg_dump` del paso 1 de 33.2 con el backend anterior (se pierde lo ocurrido desde el respaldo), igual que V13 (§10).

**Reversión suave, sin tocar el esquema** (la vía normal si solo hay que dejar de usar el servicio): vaciar las URLs `api_base_url` y `delivery_base_url` en `/console/settings/video-service`. Con eso el servicio deja de estar «configurado» y toda institución que iba a `VIDEO_SERVICE` (asignada explícitamente o por defecto) pasa a **S3** hasta que se vuelva a configurar; las asignadas a `BUNNY` o `S3` no cambian. No hace falta reasignar nada (y reasignar perdería la elección explícita). No se revierte nada más. Los vídeos que ya estén en el servicio quedan en `PROCESSING`/`READY` pero **dejan de reproducirse en el acto** (`MEDIA_NOT_CONFIGURED`: la reproducción exige que el servicio esté configurado con los cinco ajustes) hasta que se reconfigure el servicio; el contenido en S3 y Bunny no se ve afectado.

**Idea de reversión manual del esquema** (no probada; solo si no hay filas `VIDEO_SERVICE` y no se puede restaurar el respaldo): con el rol dueño y `app`/`platform-app` parados, volver a crear `tenant_quota.bunny_enabled boolean NOT NULL DEFAULT false` y ponerla en `true` donde `video_provider = 'BUNNY'`, quitar las tablas y columnas nuevas de V37 y la fila `version = '37'` de `flyway_schema_history`. Se pierde la distinción de `S3` explícito (el modelo anterior no la tiene). Preferir restaurar el volcado.

### 33.5 Documentos (OCR) — V65

Mismo gateway, proyecto y URL de webhook que el vídeo. Diseño: `docs/superpowers/specs/2026-12-04-documentos-conexion-y-ocr-diseno.md`.

**Antes de desplegar (en ComputeHub, proyecto de AulasVirtuales; lo hace el responsable de la plataforma):**

1. Activar **Documentos** en el proyecto.
2. Poner precio a `document-mb` y `ocr-mb`.
3. Revisar saldo y tope de gasto.
4. Crear una **clave de documentos**. Se pega solo en la consola de plataforma: nunca en un chat, en el repositorio ni en una variable de entorno.

**Despliegue.** Sin variables nuevas obligatorias (`app.media.documents.poll-delay` y `upload-timeout` traen `PT15S` y `PT2M`). V65 (`media_document_job`) es aditiva: el backend N-1 la ignora. Reconstruir `app` ×2 y `platform-app` y redesplegar los Workers. La API de pruebas la sirve `platform-app`, que **sube el archivo desde el servidor** a la URL firmada del servicio (necesita salida HTTPS al gateway y al bucket del perfil); la recogida, la limpieza y el webhook corren en `app`. Los ajustes son `media.documents.*`.

**Conectar.** `/console/settings/video-service`, sección **Documentos**: pegar la clave. Debe decir «Documentos conectado», el mismo proyecto que el vídeo y «Webhook registrado».

**Antes del primer archivo real: dónde escribe el servicio sus intermedios.** El original y la salida quedan en el bucket del perfil de almacenamiento del proyecto (`vp-docs/<documento>/…`, **sin** `/prv/`) hasta que se recogen (segundos; hasta 2 h si algo se atasca, 7 días si el borrado remoto falla). Si ese bucket tiene lectura pública (como `s3.aulasvirtuales.cloud`), cubrirlo antes: un `rootPrefix` del perfil que contenga `/prv/`, o una regla WAF para `/vp-docs/`.

**Comprobado en producción el 2026-12-04:** el perfil del proyecto (`aulasvirtuales-bucket`) escribe en el bucket OVH `aulas-virtuales` (`s3.bhs.io.cloud.ovh.net`, `rootPrefix` `videos/`, así que los intermedios irán a `videos/vp-docs/<documento>/…`). Sin credenciales, `https://aulas-virtuales.s3.bhs.io.cloud.ovh.net/` responde `403 AccessDenied` al listado y a los archivos de un vídeo listo del mismo bucket; `s3.aulasvirtuales.cloud` no sirve ese bucket, y el código del servicio no pone permisos públicos. **No hace falta WAF ni cambiar el `rootPrefix`.** Límites: no se leyó la política del bucket (pide sus credenciales), OVH también responde 403 a un objeto inexistente (la existencia consta en la base del gateway) y aún no había ningún documento. Repetir la comprobación si el proyecto cambia de perfil o de bucket (en OVH hay que usar la forma `<bucket>.s3.<región>…`: la ruta `/<bucket>/…` sin firma responde `400`, que no dice nada).

**Prueba real (gasta GPU: pide aprobación aparte).** `/console/settings/ocr-test`: subir un PDF pequeño escaneado con OCR activado; debe pasar a «Lista» y mostrar texto, imágenes, JSON y avisos. Borrar la prueba al terminar.

**Vigilar:** filas `media_document_job` en `FAILED` (`error_code`) o con `remote_deleted = false` terminadas (el servicio las borra solo a los 7 días); logs de `DocumentCollector` (solo estados y códigos). En la primera corrida real, mirar `ARTIFACT_URL_REJECTED` (el bucket resuelve a una dirección no pública desde `app`) y `UPLOAD_HTTP_403` (firma o cabeceras de subida): el servicio simulado no puede detectarlos. La subida es síncrona (hasta 2 min): un proxy que corte antes (Cloudflare, 100 s) pierde la respuesta, pero la prueba aparece igual en la lista.

**Reversión:** «Desconectar documentos» en la consola. El vídeo no se toca. La tabla puede quedarse.

## 34. Reuniones en la plataforma con RealtimeKit (V39)

Spec: `docs/superpowers/specs/2026-11-03-reuniones-realtimekit-diseno.md` (sus §6, §8, §10 y §11 son el origen de esta sección) · plan: `docs/superpowers/plans/2026-11-03-reuniones-realtimekit.md` · decisiones y desviaciones: ADR 0095, `memory/decisions/0095-reuniones-realtimekit-grabadas-a-r2.md`. Fusionada en `main` (`03438ea6`) y **desplegada en producción el 2026-11-04** (pasos 1 a 4 de 34.4: respaldo `pre-v39-20261104.dump`, V39 ensayada y aplicada, backend y los dos Workers); el interruptor sigue **apagado** en todas las instituciones y los pasos 5 a 7 (consola, webhook, activar en `testing`) y 34.5 siguen pendientes. Requiere V38 ya aplicada: Flyway 38 → 39.

> **Antes de usarlo con usuarios reales hay que cerrar las «Verificaciones pendientes» de 34.5.** Nada de esto se ha probado contra RealtimeKit real ni en un navegador: el código se escribió contra la documentación pública de Cloudflare (2026-11-03) y contra un servidor falso en las pruebas. Todo lo marcado **POR VERIFICAR** es una suposición que solo se confirma en staging.

**Qué hace:** un evento ONLINE del calendario puede ser «Reunión en la plataforma» (Cloudflare RealtimeKit). Docente y alumnos entran desde `https://<institución>/meet/<eventId>`; la reunión se crea en la primera entrada y **toda sesión se graba sola** como MP4 (H.264 + AAC, 720p, ≈300 MB/h) directamente en un bucket R2 «bandeja» (**opcional desde §59**: con el nombre del bucket de la bandeja vacío no hay bandeja y la grabación se queda 7 días en RealtimeKit, de donde el backend la importa por la URL de la API autenticada); al terminar, el backend mueve el objeto al bucket principal como `asset` (copia entre buckets, sin descargar ni transcodificar) y el docente lo ve en la sección «Grabaciones» del evento y puede **publicarlo en el curso**, donde se reproduce como cualquier vídeo S3 (§22). Hay un **interruptor por institución** (`tenant_quota.meetings_enabled`, apagado por defecto) porque RealtimeKit factura por minuto. Los eventos con enlace externo (Meet, Zoom…) no cambian.

**Migración `V39__event_meeting.sql` (aditiva):**

- `event` gana `meeting_provider` (`NULL` o `REALTIMEKIT`), `meeting_id` (uuid de la reunión en RealtimeKit; `NULL` hasta la primera entrada; índice único parcial `event_meeting_id_uq`) y `meeting_live_since`.
- Tabla nueva `event_recording` (una fila por grabación; `status` `RECORDING`/`UPLOADING`/`IMPORTING`/`READY`/`FAILED`; `asset_id` con `ON DELETE CASCADE`; `published_item_id`) con **RLS forzada**, política `tenant_isolation` y política `definer_lookup` (esta también sobre `event`).
- Función `event_tenant_by_meeting(uuid)` (`SECURITY DEFINER`): la usa el webhook para hallar la institución sin sesión.
- `tenant_quota.meetings_enabled boolean NOT NULL DEFAULT false`.
- **`event_recording` queda FUERA de los respaldos por institución** (son datos derivados de un `asset` y de RealtimeKit; ver el ADR). `event.meeting_*` sí se respalda. Tras restaurar una institución, un evento puede conservar `meeting_id` sin filas de grabación (inofensivo) y las grabaciones no restauradas hay que reimportarlas a mano.

**Claves de plataforma** (ajustes cifrados con `SETTINGS_MASTER_KEY`, se editan en `/console/settings/realtimekit`; ninguna variable de entorno las sustituye): `meetings.realtimekit.account_id`, `app_id`, `api_token`, `inbox_bucket`, `inbox_access_key`, `inbox_secret_key`, `preset_host` y `preset_participant`. **Los tres secretos (`api_token`, `inbox_access_key`, `inbox_secret_key`) se pegan solo en la consola: nunca en `.env`, en el repositorio ni en un chat.** Los cambios se aplican en menos de un minuto, sin reiniciar.

### 34.1 Prerrequisitos en Cloudflare (a mano, una vez por entorno)

Hazlo primero en **staging** y repite en producción solo cuando 34.5 esté cerrado. Staging y producción usan apps, buckets y tokens **separados**.

1. **App de RealtimeKit:** en el panel de Cloudflare (Realtime → RealtimeKit) crear un app por entorno. Anotar el **ID de la cuenta** (32 hex) y el **ID del app** (uuid).
2. **Presets:** el app necesita dos presets (rol del participante: permisos e interfaz). AulasVirtuales los referencia por **nombre** (ajustes `preset_host` y `preset_participant`; vacíos = `group_call_host` y `group_call_participant`).
   - **POR VERIFICAR:** que esos dos nombres existan con ese texto exacto en el app (si el panel crea otros, se escriben los reales en la consola).
   - **POR VERIFICAR (seguridad):** que el preset de **participante NO pueda iniciar ni parar la grabación, ni expulsar a otros**. Si lo permite, editarlo en el panel antes de abrirlo a alumnos. El de anfitrión (docente) sí puede moderar.
3. **Token de API de Cloudflare** con el permiso **Realtime Admin** (acotado a esa cuenta). Es el `api_token`.
4. **Bucket R2 «bandeja»** `aulasvirtuales-rtk-inbox` (si staging y producción comparten cuenta de Cloudflare, usar un bucket por entorno con otro nombre, p. ej. un sufijo, y escribir el real en la consola). Aquí aterriza la grabación; el Worker de media **no** lo sirve nunca.
5. **Token R2 de la bandeja (para RealtimeKit):** Cloudflare → R2 → Manage API tokens → crear un token con permiso **Object Read & Write limitado SOLO al bucket de la bandeja** (los tokens R2 se limitan por bucket, no por prefijo). Su *Access Key ID* y *Secret Access Key* son `inbox_access_key` e `inbox_secret_key`; **se muestran una sola vez**. Con esta credencial RealtimeKit nunca puede tocar `aulasvirtualescloud`.
6. **Ampliar el token S3 del backend a los DOS buckets** (`aulasvirtualescloud` **y** la bandeja; Object Read & Write en ambos): editar el token R2 que ya usa el backend (el de `/console/settings/storage`, §22) o crear uno nuevo con los dos buckets y pegarlo ahí. **La bandeja se alcanza con las MISMAS credenciales de almacenamiento del backend** (no hay un segundo juego de credenciales para el backend): sin este paso, la copia bandeja → principal y la comprobación `inboxOk` de «Probar conexión» fallan. Si se crea un token nuevo, pegarlo en `/console/settings/storage` y comprobar que «Probar» sigue en verde.
7. **No hace falta tocar el CORS de la bandeja**: el navegador no la usa.
8. **Regla de ciclo de vida en la bandeja:** en R2 → bucket `aulasvirtuales-rtk-inbox` → Settings → Object lifecycle rules, añadir una regla que **borre los objetos a los 30 días**. El backend mueve (y borra de la bandeja) cada grabación al importarla; lo que quede allí pasado ese plazo pertenece a grabaciones descartadas o fallidas (`FAILED`, sesiones de una reunión que se descartó) y solo ocupa espacio. 30 días sobra: RealtimeKit conserva su propia copia 7 días y el sondeo da por perdida una grabación a los 7 (`rtk-missing`).

### 34.2 Webhook de RealtimeKit (a mano, una vez por entorno)

En el panel de RealtimeKit (webhooks del app) registrar **un** webhook:

- **URL:** `https://api.<dominio>/api/webhooks/realtimekit`, p. ej. `https://api.aulasvirtuales.cloud/api/webhooks/realtimekit` en producción. **La consola la muestra ya compuesta** (`webhookUrl` en `/console/settings/realtimekit`); copiarla de ahí. Sale de `CALENDAR_REALTIMEKIT_WEBHOOK_BASE_URL` + `/api/webhooks/realtimekit` (ver 34.3).
- **Eventos:** `recording.statusUpdate`, `meeting.started` y `meeting.ended`. Los dos últimos solo pintan el punto «En curso» del evento; la grabación depende solo del primero.
- **Firma:** cada entrega lleva la cabecera `rtk-signature` (RSA-SHA256 en Base64 sobre el cuerpo crudo). El backend verifica con la clave pública que publica Cloudflare en `https://api.realtime.cloudflare.com/.well-known/webhooks.json` (`data.publicKey`), la cachea 1 h y la refresca si una firma falla (como mucho una vez cada 30 s; si el refresco falla sigue con la última clave buena). **No hay secreto de webhook que pegar.** Responde `400` solo a firma inválida o cuerpo ilegible y `200` a todo lo demás (RealtimeKit reintenta con `5xx`). Límite de tasa: 300 por minuto e IP (como el webhook del servicio de vídeo, §33). **POR VERIFICAR** que esa clave sea X.509 PEM (`-----BEGIN PUBLIC KEY-----`, que es lo que el verificador espera; ver 34.5, punto 6).

### 34.3 Configuración de AulasVirtuales

**Variables de entorno.** Backend, opcional: `CALENDAR_REALTIMEKIT_WEBHOOK_BASE_URL` (por defecto `https://api.${APP_BASE_DOMAIN}`; solo la lee la consola para componer la URL del webhook de 34.2). **`infra/compose.prod.yml` no la pasa** (igual que `MEDIA_VIDEOSERVICE_WEBHOOK_BASE_URL`): solo hace falta definirla en el entorno del contenedor `app` si la URL pública del API no es `api.<dominio>`. Frontend, **`REALTIMEKIT_ORIGINS`**: lista (espacios o comas) de orígenes de red de RealtimeKit que la CSP de **`/meet/*`** añade a `connect-src` (cada `https://` y su gemela `wss://`; **la gemela `wss://` ya va escrita explícitamente en el valor provisional, no hace falta repetirla**: la lista se deduplica), `media-src` (`blob:`) y `worker-src` (`'self' blob:`); en el resto de rutas la CSP **no cambia** (tampoco `img-src`, `font-src` ni `style-src`). Vive como `vars` en `frontend/wrangler.jsonc` (el Worker público; `wrangler.admin.jsonc` no la necesita) (en el despliegue de servidor único retirado, §1, la leía el servicio `frontend` de `infra/.env`; hoy ningún compose la lee y ya no está en `infra/.env.example`; vacía = la sala no conecta). El proxy (`frontend/src/proxy.ts`) además relaja `Permissions-Policy` en `/meet/*` (`camera=(self), microphone=(self), display-capture=(self), geolocation=()`); en el resto sigue `camera=(), microphone=(), geolocation=()`.

> **El valor actual es PROVISIONAL:** `https://*.realtime.cloudflare.com wss://*.realtime.cloudflare.com`. La documentación de Cloudflare no lista los orígenes que usa el kit. **Cómo confirmarlo en staging:** abrir `/meet/<id>` con la consola del navegador abierta (pestañas Consola y Red), entrar a la sala y anotar todo origen bloqueado por la CSP («Refused to connect…», «Refused to load the worker…»); añadir cada uno a `REALTIMEKIT_ORIGINS` en `wrangler.jsonc`, redesplegar el Worker público y repetir hasta que la sala conecte sin infracciones. **Vigilar también `style-src`** (solo `nonce`): si el kit (componentes web) inyecta `<style>` sin nonce, la sala se vería rota y haría falta ampliar `style-src` en `/meet/*` (cambio de código en `frontend/src/lib/security/csp.ts`, hoy no previsto). Dejar la lista final anotada aquí y en el ADR.

**Consola de plataforma** (`https://admin.<dominio>/console/settings/realtimekit`, «Ajustes → Reuniones (RealtimeKit)»):

> **La bandeja es opcional (§59).** Sin nombre de bucket de la bandeja, RealtimeKit queda configurado con cuenta, app y token; las dos claves de la bandeja se ignoran (no se pueden vaciar desde la consola: un secreto en blanco significa «sin cambios»), no se envía `storage_config` al crear la reunión y `RecordingImportJob` salta la bandeja y descarga por la URL de la API. Los pasos 4 a 8 de 34.1 solo hacen falta **con** bandeja, y esa bandeja, al ser un bucket R2 de la misma cuenta, se alcanza con las credenciales de almacenamiento del backend: tras pasar el almacenamiento principal a OVHcloud, la bandeja deja de ser alcanzable con ellas, por eso el corte a OVH la quita (§59.10).

1. Rellenar `account_id`, `app_id`, `api_token`, bucket de la bandeja (opcional), `inbox_access_key`, `inbox_secret_key` y, si los nombres reales de los presets difieren de los por defecto, `preset_host` y `preset_participant`. Los secretos se guardan cifrados con `SETTINGS_MASTER_KEY` y no se vuelven a mostrar; dejar un secreto en blanco al guardar lo conserva.
2. Guardar y pulsar **«Probar conexión»** (también acepta valores sin guardar). Devuelve dos comprobaciones:
   - **`apiOk`**: la cuenta, el app y el token de API existen y están autorizados (llamada de solo lectura a la API de RealtimeKit).
   - **`inboxOk`**: **`null` si no hay bandeja** (no se comprueba nada); si la hay, **el backend alcanza la bandeja** (con las credenciales de almacenamiento del backend, 34.1 punto 6). **No prueba** que `inbox_access_key`/`inbox_secret_key` (las que usa RealtimeKit) sean válidas ni que tengan escritura: eso solo se comprueba con una grabación real (34.6).
   - Códigos de error: `not-configured`, `api-unreachable`, `inbox-unreachable`.
3. Mientras la plataforma no esté configurada (faltan cuenta, app, token o bandeja con sus credenciales) **solo la tarjeta de la consola** impide *activar* el interruptor de una institución (apagarlo siempre se puede). **La API no lo comprueba:** `PUT /api/platform/tenants/{id}/meetings` acepta el cambio aunque RealtimeKit no esté configurado. Tampoco afecta al diálogo del evento: `meetingsEnabled` en la página del calendario depende solo de la cuota de la institución, así que la opción «Reunión en la plataforma» **sí aparece** con el interruptor activo aunque falte configurar. La comprobación llega al entrar: `join` responde 409 `MEETINGS_NOT_CONFIGURED`.

**Por institución:** en la ficha de la institución (consola de plataforma), tarjeta «Reuniones en la plataforma», activar el interruptor (auditoría `calendar.meetings.update`). **Empezar por la institución `testing`.** Hasta que se active, nada cambia para nadie. Solo hace falta para *crear o asignar* el proveedor (409 `MEETINGS_NOT_ENABLED`); la entrada a una reunión también lo vuelve a comprobar, así que apagarlo corta las entradas (los eventos siguen existiendo con su URL).

### 34.4 Despliegue

**Orden: respaldo y ensayo → backend → Workers → configuración → webhook → activar en `testing`.** Hasta activar el interruptor de una institución, los pasos 1 a 4 son seguros.

1. **Respaldo previo:** `pg_dump -Fc` en el CT 103 (`/root/backups/pre-v39-<fecha>.dump`) con `SELECT max(version::int) FROM flyway_schema_history WHERE success;` = 38 (mismo procedimiento que 33.2). Anotar `SELECT count(*) FROM event;` (con el rol dueño).
2. **Ensayar V39 sobre una copia** del respaldo (p. ej. `aulas_v39test`), con el rol dueño y `psql -v ON_ERROR_STOP=1 -f V39__event_meeting.sql`. Comprobar:

   ```sql
   -- columnas nuevas de event y de tenant_quota
   SELECT table_name, column_name, data_type, is_nullable FROM information_schema.columns
     WHERE (table_name='event' AND column_name IN ('meeting_provider','meeting_id','meeting_live_since'))
        OR (table_name='tenant_quota' AND column_name='meetings_enabled') ORDER BY 1, 2;
   -- event_recording con RLS forzada (relrowsecurity y relforcerowsecurity en true)
   SELECT relname, relrowsecurity, relforcerowsecurity FROM pg_class WHERE relname = 'event_recording';
   -- políticas: tenant_isolation en event_recording; definer_lookup en event y event_recording
   SELECT tablename, policyname FROM pg_policies WHERE tablename IN ('event','event_recording') ORDER BY 1, 2;
   -- la función de búsqueda por reunión (SECURITY DEFINER) y los índices
   SELECT proname, prosecdef FROM pg_proc WHERE proname = 'event_tenant_by_meeting';
   SELECT indexname FROM pg_indexes WHERE tablename IN ('event','event_recording') ORDER BY 1;
   -- nada cambia en los datos existentes
   SELECT count(*) FROM event;                                  -- igual al anotado
   SELECT count(*) FROM event_recording;                        -- 0
   SELECT count(*) FROM tenant_quota WHERE meetings_enabled;    -- 0
   ```

   Esperado: `meetings_enabled` `boolean` `NOT NULL`; las tres columnas nuevas de `event` nulables; `event_recording` con las dos banderas en `true`; `prosecdef` en `true`; y `aulas_app` sigue sin superusuario ni `bypassrls` (§20.1). Borrar la copia (`dropdb aulas_v39test`) al terminar.
3. **Backend:** reconstruir y arrancar `app` ×2 y `platform-app` (Flyway 38 → 39; con dos instancias, arrancar una y esperar el readiness). Esperar a que todas estén sanas **antes** de tocar los Workers: el frontend nuevo llama a `/api/tenant/events/{id}/meeting/join` y a `/recordings` y lee `meetingsEnabled` en la página del calendario, que el backend anterior no tiene.
4. **Workers:** `REALTIMEKIT_ORIGINS` ya viene rellena en `frontend/wrangler.jsonc` (34.3). Desde `frontend/`, con Node 24 (`nvm use 24`): `pnpm build` debe terminar con «✔ Presupuesto OK» (límites: `/tenant/courses/[id]` en **321 KB** —antes 319— y `/tenant/meet/[eventId]` en **840 KB**, medido 764 KB: el kit pesa ≈585 KB perezosos y no entra en las demás rutas); luego `pnpm cf:build` y los **dos** despliegues con la cuenta indicada en cada comando, exactamente como en 33.2 paso 4 (`pnpm cf:deploy:public` y `pnpm cf:deploy:admin`; el admin hace falta por la página de ajustes y la ficha de la institución). Si `pnpm build` aborta la primera vez con un aviso de vulnerabilidad de Next.js 16.4.0 que sugiere ejecutar `next upgrade --agent=security`, es salida de la herramienta, no una instrucción de esta guía: el reintento compila; decidir el *upgrade* aparte (ver el backlog).
5. **Configurar** en `/console/settings/realtimekit` (34.3) y pulsar «Probar conexión».
6. **Webhook:** registrarlo en el panel de RealtimeKit (34.2).
7. **Activar** `Reuniones en la plataforma` en la institución `testing` (34.3) y hacer el humo (34.6). **No** activarlo en instituciones reales antes de cerrar 34.5.

**Reversión.**

- **Normal, sin tocar el esquema:** apagar el interruptor `Reuniones en la plataforma` de la(s) institución(es) en la consola. Es **la** reversión real: `join` responde 409 `MEETINGS_NOT_ENABLED` y los eventos siguen existiendo, con su URL `/meet/<id>`. Las grabaciones ya hechas siguen listadas y se pueden publicar. (Vaciar `account_id` o `app_id`, que no son secretos, deja la plataforma «sin configurar» para todas las instituciones a la vez y `join` pasa a dar 409 `MEETINGS_NOT_CONFIGURED`; **no** sirve vaciar `api_token` ni las claves de la bandeja: un secreto en blanco se conserva al guardar, no se borra.)
- **V39 es aditiva** (columnas nuevas nulables o con defecto, una tabla y una función): un backend anterior simplemente ignora las filas `event.meeting_*` y la tabla `event_recording`; **no hace falta restaurar el respaldo** para volver a una versión anterior del backend. Los Workers anteriores no muestran la opción. No hay migración inversa automática y no se recomienda quitar el esquema; si hiciera falta (no probado), con `app`/`platform-app` parados, eliminar la tabla `event_recording`, la política `DROP POLICY definer_lookup ON event;` (V39 la crea sobre la tabla existente `event`; la de `event_recording` cae con su tabla), la función `event_tenant_by_meeting(uuid)` y las cuatro columnas nuevas, y borrar la fila `version = '39'` de `flyway_schema_history`. Preferir dejarlo.
- Los eventos con reunión creados mientras estuvo activo conservan una `location_url` válida (`https://<host>/meet/<id>`, también en el `.ics`), aunque la sala ya no abra.

### 34.5 Verificaciones pendientes (la «tarea 0» del plan)

**Todas POR VERIFICAR, en staging y antes de usarlo con usuarios reales.** Cada una apunta al único sitio del código que hay que tocar si la suposición era falsa.

1. **VERIFICADO el 2026-11-04 con la API real: `type: "cloudflare"` y `account_id` dan 400** (`invalid_enum_value` y `unrecognized_keys`); la API solo admite `aws|azure|digitalocean|gcs|sftp`. El código usa ahora `type: "aws"`, `region: "auto"` y `host: <cuenta>.r2.cloudflarestorage.com`. **Sigue POR VERIFICAR** con una grabación real que `host` se use como endpoint de R2. (Texto original:) ~~tipo de `storage_config` para R2.~~ El código envía `storage_config.type: "cloudflare"` (la guía «Upload Recording to Your Cloud» lo dice; la referencia OpenAPI solo lista `aws|azure|digitalocean|gcs|sftp`). Prueba: una reunión de 1 min crea el objeto en la bandeja. Si RealtimeKit lo rechaza, alternativa: `type: "aws"` con `host` = `<account_id>.r2.cloudflarestorage.com` y `region: "auto"`. La constante está en `RealtimeKitClient.STORAGE_TYPE` (host y región requerirían tocar además el cuerpo que arma `createMeeting`). Si ninguna funciona, la ruta de respaldo (bucket de RealtimeKit, 7 días, descarga por el backend) pasa a ser la principal.
2. **POR VERIFICAR — forma real del JSON** del webhook `recording.statusUpdate` y de `GET …/recordings/{id}`: camelCase o snake_case, nombres de campo, unidades de `duration` y `fileSize` (el código supone segundos y bytes). El parseo del webhook vive en `RecordingPayloadParser` (tolera camelCase y snake_case) y el de la API en `RealtimeKitClient` (lee `recording_duration`, `file_size`, `output_file_name`).
3. **POR VERIFICAR — ubicación de `realtimekit_bucket_config`.** El código lo envía **dentro de `recording_config`** (`{"enabled": true}`, la red de seguridad de 7 días). Confirmar que ese es su sitio en el cuerpo de `POST …/meetings`.
4. **POR VERIFICAR — `CopyObject` entre buckets en R2** (bandeja → principal, con la clave canónica `t/<tenant>/prv/<año>/<assetId>`). El backend ya cae a streaming GET→PUT si R2 no lo admite o lo rechaza, pero ese comportamiento solo está probado con mocks; comprobar en el registro cuál de las dos rutas se usó.
5. **POR VERIFICAR — orígenes de red del kit** (34.3: valor provisional de `REALTIMEKIT_ORIGINS`, y `style-src`).
6. **POR VERIFICAR — formato de la clave pública del webhook:** que `data.publicKey` sea X.509 PEM (`BEGIN PUBLIC KEY`). Si las entregas legítimas dan `400` en el registro, empezar por aquí (`RealtimeKitWebhookVerifier`).
7. **POR VERIFICAR — idioma del kit:** probablemente inglés (la documentación no expone textos). Se acepta; está en el backlog.
8. **POR VERIFICAR — nombres de campo de las peticiones y rutas de las respuestas.** `POST …/meetings` (`createMeeting`) envía `title`, `record_on_start`, `persist_chat` y `recording_config` (`file_name_prefix`, `max_seconds`, `video_config`, `audio_config`, `storage_config`, `realtimekit_bucket_config`) y lee el id en `data.id`; `POST …/meetings/{id}/participants` (`addParticipant`) envía `custom_participant_id`, `preset_name`, `name`, `picture` y `token.expires_on`, y lee el token en `data.token`. Todo vive en `RealtimeKitClient` (`createMeeting`, `addParticipant`); si la API rechaza un campo o el token llega en otra ruta, es el único sitio a tocar (los tests usan un servidor falso con esos mismos nombres, no prueban nada contra la API real).
9. **POR VERIFICAR — sonda `GET …/presets`.** «Probar conexión» (`apiOk`) da por buena la cuenta, el app y el token si `GET …/presets` responde 200 (`RealtimeKitClient.probe`). Confirmar que esa ruta existe con ese método y que un token válido sin permiso de lectura de presets no da un falso negativo.
10. **POR VERIFICAR — evento de salida del kit y estados de `LeaveRoomState`.** La sala se escucha con `meeting.self.on('roomLeft', …)` y vuelve al calendario/curso solo en `left`, `ended`, `kicked` o `rejected` (ADR 0095, desviación 15; `frontend/src/app/tenant/meet/[eventId]/rtk-meeting.tsx`). Comprobar en staging que el nombre del evento y los valores del estado son los reales de la versión fijada del kit (`@cloudflare/realtimekit-react` 2.0.4, `-react-ui` 2.0.3): si no, la persona queda en la sala sin poder volver al terminar.

Al cerrar cada punto, anotar el resultado aquí y en el ADR (con el nombre real de los presets).

### 34.6 Humo manual en `testing.`

Con 34.1 a 34.4 hechos y la institución `testing` con el interruptor activado. Dos navegadores (o un perfil normal y uno privado): docente (o `event:manage`) y un alumno matriculado en el curso.

1. Como docente, crear un evento del curso (ONLINE, que empiece en menos de 15 min), elegir **«Reunión en la plataforma»** (sin campo de URL; el texto dice «La reunión se abre 15 min antes. Se graba solo si el servicio de reuniones de la institución lo permite») y guardar. La tarjeta muestra el botón **«Entrar a la reunión»** (habilitado desde 15 min antes).
2. Docente y alumno pulsan «Entrar a la reunión» → `/meet/<eventId>`: pantalla completa, aviso fijo «Esta reunión se graba», el kit pide cámara/micrófono (si el navegador los bloquea, revisar `Permissions-Policy` de `/meet/*`). Comprobar que se ven y se oyen, y mirar la consola del navegador por infracciones de CSP (34.3).
3. Permanecer **≥ 1 minuto juntos**; compartir pantalla una vez. Comprobar que el alumno **no** puede parar la grabación ni expulsar al docente (34.1 punto 2).
4. Salir los dos (el kit devuelve al calendario/curso). El punto «En curso» del evento se apaga.
5. En el evento (diálogo del evento, botón «Ver grabaciones», sección **«Grabaciones»**, solo docente) esperar el estado **`READY`** («Lista»): pasa por «Grabando» → «Subiendo» → «Procesando»; normalmente unos minutos (el sondeo cierra lo que el webhook no cerró a los 30–45 min: umbral de 30 min más el tick de 15). Pulsar **«Ver»**: reproduce el MP4 con una URL firmada.
6. **«Publicar en el curso…»**: elegir sección y título (prellenado «<título> — <fecha>») y confirmar. Aparece el ítem de vídeo en el curso **como borrador** (oculto a los alumnos aunque la sección esté publicada). El botón «Publicar en el curso…» desaparece y la fila pasa a mostrar «Publicada en el curso»; el 409 `RECORDING_ALREADY_PUBLISHED` solo se comprueba por API o con dos pestañas abiertas.
7. Comprobar que el alumno **NO** ve el ítem. Como docente, publicar el ítem en la pestaña de contenido (y la sección si no lo estaba); entonces el alumno abre el curso y reproduce el vídeo (progreso y comentarios funcionan como con cualquier vídeo S3).
8. Descargar el `.ics` del evento (`GET /api/tenant/events/{id}.ics`) y comprobar que lleva `https://<host>/meet/<eventId>`.

**Qué mirar** (sin tokens ni URLs prefirmadas en ningún registro; si alguna línea los lleva, es un fallo):

```bash
cd /opt/aulasvirtuales && docker compose -f infra/compose.prod.yml --env-file /opt/aulasvirtuales-env/.env logs --since 30m app | grep -i recording
```

```sql
-- con el rol dueño (la RLS oculta event_recording a aulas_app sin tenant)
SELECT status, error, size_bytes, duration_seconds, inbox_key, asset_id IS NOT NULL AS tiene_asset, published_item_id IS NOT NULL AS publicada
  FROM event_recording ORDER BY created_at DESC LIMIT 10;
```

`status = READY` con `asset_id`, `size_bytes` y `duration_seconds` coherentes y `error` nulo. Errores cortos posibles (columna `error`): `inbox-error` (fallo de almacenamiento al leer la bandeja que no es «el objeto no existe»: un 403, la red…; no se baja por URL), `import-failed` (fallo inesperado, p. ej. copia entre buckets que falla), `download-failed` (la ruta de respaldo, descarga de la URL de RealtimeKit, falló; también si el archivo supera el tope de 5 GiB o el plazo de 30 min), `download-expired` (sin URL vigente, pasaron los 7 días; `FAILED` al instante), `rtk-errored` (RealtimeKit falló; las grabaciones de menos de 5 s pueden llegar así), `rtk-missing` (RealtimeKit no tiene la grabación y pasaron 7 días) y `event-missing` (el evento ya no existe). Mientras quedan reintentos la columna guarda `<código>#<n>`, con n = intentos fallidos (p. ej. `import-failed#3`); al décimo la fila queda `FAILED` con el código solo. `import-limit` **no** se guarda nunca en la columna: solo es el detalle de la excepción interna de la descarga por URL (tope de 5 GiB o plazo de 30 min), que queda registrada como `download-failed`. Un intento fallido registrado se reintenta en ≈5–20 min (reposo de 5 min más el tick de 15); solo una fila que se queda en `IMPORTING` por una **caída del importador** tarda ≈50–65 min (arrendamiento de 45 min más sondeo). Hasta 10 intentos y luego `FAILED`. Comprobar también en el panel de R2 que la bandeja queda **vacía** tras importar (el backend borra el objeto de origen) y que el bucket principal tiene el objeto bajo `t/<tenant>/prv/…`.

### 34.7 Observaciones operativas

- **Ventana de la sala:** abre **15 min antes** del inicio y cierra a **fin + 2 h**; fuera de ella, `join` responde 409 `MEETING_CLOSED` con `opensAt`/`closesAt`. El token de cada entrada caduca al cerrar la ventana y no se guarda ni se registra.
- **Grabación:** empieza con el primer participante y se detiene sola a los **60 s sin nadie**; una sesión nueva en la misma reunión crea **otra** grabación (un evento puede tener varias). Una reunión graba como máximo hasta el cierre de la ventana (`max_seconds` entre 60 y 86 400, es decir, hasta 24 h).
- **Cambiar la hora o la duración** de un evento con reunión ya creada la descarta (`meeting_id = NULL`); la próxima entrada crea una nueva. Una grabación de la reunión anterior de la que aún no llegó ningún webhook se pierde del evento (queda 7 días en RealtimeKit). Aceptado.
- **Retención en RealtimeKit:** la «bandeja de RealtimeKit» (`realtimekit_bucket_config`) está activada como red de seguridad: si falla nuestra bandeja o la importación, RealtimeKit conserva el MP4 **7 días**; pasado ese plazo la grabación es irrecuperable (`download-expired`).
- **Borrado:** una grabación solo se elimina desde el evento si está `READY` o `FAILED` y **no publicada**; una publicada se elimina desde el curso (su fila cae con el asset). Borrar el evento borra sus grabaciones no publicadas (los assets, tras confirmar el borrado del evento). Las grabaciones no publicadas no cuentan en la cuota de vídeo; al publicar sí.
- **Coste:** RealtimeKit factura 0,002 USD por minuto de participante con vídeo y 0,010 USD por minuto grabado, tras una cuota gratis mensual (10 000 min de participante y 100 min de grabación); una clase de 1 h con 20 alumnos ≈ 3,1 USD (spec §2.7). Más el almacenamiento R2 (≈300 MB/h). Por eso el **interruptor por institución** (apagado por defecto): hoy evita pagar minutos de quien no lo ha pedido y es donde se engancha el cobro futuro (backlog).
- **Vigilar:** filas `event_recording` en `FAILED` o `IMPORTING` con `updated_at` antiguo; los `429` del webhook (`POST /api/webhooks/realtimekit`, 300 por minuto e IP); entregas legítimas con `400` (clave pública, 34.5 punto 6); y el consumo en el panel de RealtimeKit.

## 35. Cupones de invitación por correo (V41)

ADR [[0102-cupones-de-invitacion-por-correo]] (`memory/decisions/0102-cupones-de-invitacion-por-correo.md`). Backend + frontend (Worker público para el registro y Worker admin para el portal).

**Qué hace:** en `/console/billing/coupons` el superadmin pega una lista de correos, elige plan, duración de la prueba en días, «canjeable hasta» opcional, mensaje e idioma; cada correo recibe su propio código de un solo uso con un botón a `https://<dominio base>/register?cupon=<código>`. El asistente de registro precarga el código (campo opcional «Código de invitación» en el paso del administrador) y, al crear la institución, el plan queda activo durante esos días. El cupón manual gana el campo opcional «Duración (días)».

**Migración `V41__coupon_invitations.sql` (aditiva, sin reversión necesaria):** `billing_coupon` gana `recipient_email`, `grant_days` (1–730), `sent_at` y `batch_id`, todas opcionales, más el índice parcial `billing_coupon_batch_idx`. Un backend anterior sigue funcionando con la tabla migrada (ignora las columnas). Sin RLS (la tabla ya era global).

**Variables y ajustes:** ninguno nuevo. Los correos salen por el proveedor de correo de la plataforma ya configurado (Cloudflare o Brevo) y usan `app.tenancy.base-domain` para el enlace de registro.

**Orden:** respaldo previo → `deploy.sh <etiqueta>` (Flyway 40 → 41 la aplica el backend al arrancar) → publicar los dos Workers.

**Humo:**
1. Portal → Cobros → Cupones: la tarjeta «Enviar cupones por correo» aparece; enviar a un correo propio con 7 días. El resultado dice «1 de 1 correos enviados» y la lista muestra el destinatario con la etiqueta «Enviado».
2. El correo llega con código, plan, «7 días» y el botón. El botón abre `https://<dominio base>/register?cupon=…` con el campo «Código de invitación» relleno.
3. Registrar una institución de prueba: la pantalla final dice «Tu plan … está activo hasta el …» y en su panel Administración › Plan aparece el plan con origen cupón y fin a 7 días. En el portal el cupón pasa a «Canjeado» (`1/1`).
4. Reintentar el mismo código en otra institución: «El cupón no es válido» (un solo uso).
5. Borrar la institución de prueba desde el portal.

**Reversión:** desplegar la imagen anterior; la V41 puede quedarse (columnas opcionales). Los cupones ya enviados siguen canjeables desde el panel de la institución con la duración del periodo del plan (el backend anterior ignora `grant_days`).

## 36. Modelo de precios v2: cupos, exención, paquetes (V42)

ADR [[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]] y [[0103-exencion-de-cobros-por-institucion]] · spec `docs/superpowers/specs/2026-11-06-modelo-de-precios-v2-diseno.md` · plan `docs/superpowers/plans/2026-11-06-modelo-de-precios-v2.md`. Backend + los dos Workers.

**Qué cambia para el usuario:** un solo eje de precio (usuarios activos al mes: quien entró o se creó en los últimos 30 días), planes Gratis (30) / Básico $25 (100) / Pro $59 (300) / Campus $169 (1 000) con cupos mensuales de consultas de IA, minutos de reunión por participante, minutos de grabación, minutos de subtítulos y búsqueda y GB de vídeo; venta de cursos en **todos** los planes con comisión por plan (10 / 8 / 5 / 3 %); paquetes de pago único que no caducan (IA $7 por 1 000 consultas; reuniones $6 por 1 000 minutos + 100 de grabación) con PayPal Orders; anual con dos meses gratis (`billing.annual_free_months`, sustituye al porcentaje); exención total por institución desde el portal. Los planes `STANDARD` y `COMMUNITY` quedan ocultos pero vigentes para quien los tiene (conservan la comisión global).

**Migración `V42__pricing_v2.sql` (aditiva):** columnas de cupos y comisión en `billing_plan` y siembra de la escalera v2 (BASIC pasa a $25 y PRO a $59: se anulan sus ids de PayPal, el próximo pago crea el plan nuevo en PayPal y **las suscripciones ya aprobadas conservan su precio**); tablas `billing_exemption`, `tenant_usage_month`, `tenant_credit`, `billing_addon_pack` (+ 2 paquetes), `tenant_pack_order`; `billing_payment.kind` admite `ADDON_PACK`; `event_meeting_join` (RLS forzada) y `event_recording.billed_seconds`. Sin reversión necesaria (un backend anterior ignora las columnas; las tablas nuevas no estorban).

**Variables y ajustes:**
- `APP_BILLING_ENFORCE_QUOTAS` (`app.billing.enforce-quotas`, **por defecto `false`**): con `false` los cupos solo se **miden** y se muestran; nada se corta, las reuniones siguen gobernadas por el interruptor manual por institución y el almacenamiento por `tenant_quota`/ajustes. Con `true` rigen los cupos del plan (IA, reuniones, transcripción, vídeo) y las reuniones se habilitan solas si el plan trae minutos. **Desplegar con `false`, revisar `tenant_usage_month` una o dos semanas y activarlo después.**
- `APP_BILLING_ENFORCE_PLAN=false` sigue siendo el interruptor global para instalaciones on-premise que no cobran; la exención por institución (ADR-0103) es la alternativa por inquilino.
- Webhook de PayPal: hay que **volver a registrarlo** desde `/console/settings/paypal` (o añadir a mano los eventos `CHECKOUT.ORDER.APPROVED` y `PAYMENT.CAPTURE.COMPLETED` al webhook existente) para que las compras de paquetes se acrediten también sin el retorno del navegador.
- Portal → Cobros → Planes: revisar precios, cupos y comisión sembrados; ajustes → «Meses gratis del pago anual» (2).

**Orden:** respaldo previo → `deploy.sh <etiqueta>` (Flyway 41 → 42 al arrancar) → publicar Workers público y admin → registrar de nuevo el webhook de PayPal → humo.

**Humo:**
1. Landing: la sección Precios muestra Gratis / Básico / Pro / Campus con sus cupos, el bloque de paquetes y las tres preguntas; sin `COMMUNITY`.
2. Institución → Administración › Plan y uso: tarjeta «Uso de este mes» con las cuatro barras y el texto «Por ahora los cupos solo se miden»; tarjeta «Paquetes» con los dos paquetes; los planes muestran «Incluye…» y la comisión.
3. Hacer una búsqueda semántica en un foro y recargar «Plan y uso»: «Consultas de IA» sube en 1. Entrar a una reunión y terminarla: al llegar `meeting.ended` suben los minutos (minutos × participantes).
4. Portal → Cobros → una institución: interruptor «Exenta de cobros» → la institución ve la banda verde y deja de ver planes; quitarlo la devuelve a su plan.
5. Portal → regalar 100 créditos de IA → aparecen en «Plan y uso» como «+100 de paquetes».
6. (Sandbox) Comprar «Paquete de IA» → PayPal → al volver, «Paquete añadido» y 1 000 créditos; el pago aparece en Pagos como «Paquete».

**Reversión:** desplegar la imagen anterior y los Workers anteriores; V42 puede quedarse. Las suscripciones no cambian; las instituciones verán de nuevo el modelo anterior (COMMUNITY/STANDARD seguirán inactivos: reactivarlos desde el portal si se vuelve atrás de forma prolongada).

## 37. Cobros: dinero correcto (V43)

ADR [[0104-venta-neta-comision-al-vender-y-credito-de-subida]] (`memory/decisions/0104-venta-neta-comision-al-vender-y-credito-de-subida.md`) · spec `docs/superpowers/specs/2026-11-09-cobros-dinero-correcto-diseno.md`. Backend + los dos Workers. En `main` desde el 2026-11-10; etiqueta `v2.0.0`.

**Qué cambia para el usuario:** cada cobro de membresía se asienta neto (venta, tarifa del procesador y comisión del plan); la comisión se cobra al vender y el retiro ya no cobra comisión; aprobar un retiro con saldo negativo responde 409; los reembolsos pueden ser parciales y múltiples; subir de plan acredita los días ya pagados; el portal puede ajustar el libro mayor a mano.

**Migración `V43__dinero_correcto.sql` (`-- compat: breaking`, no compatible con el backend anterior):** `ledger_entry.external_ref`; tipos `PROCESSOR_FEE`, `SALE_COMMISSION` y `COMMISSION_REFUND`; la unicidad `(pago, tipo)` se limita a los asientos de venta y se añade la de `(tipo, external_ref)`; `billing_payment.fee_cents`, `fee_estimated`, `commission_pct` y `commission_cents`. Las ventas anteriores a V43 no se rellenan (quedan sin `SALE_COMMISSION`).

**Por qué es `breaking`:** el backend anterior asienta las ventas y los reembolsos de membresía con `ON CONFLICT (payment_id, kind)`, y tras V43 sobre esas columnas solo queda un índice único **parcial**: PostgreSQL responde `there is no unique or exclusion constraint matching the ON CONFLICT specification` y el webhook de PayPal responde 500. Consecuencias según `CONTRIBUTING.md`: la etiqueta sube la `X`; `deploy.sh` lista V43 y pide confirmación (`--yes` no la omite); `rollback.sh` se niega a volver a una etiqueta anterior una vez aplicada.

**Sin solapamiento de versiones:** el despliegue normal es seguro porque ninguna `app` anterior atiende contra V43: en el canario, `deploy.sh` hace `docker compose up -d --no-deps --scale app=1 app` con la etiqueta nueva, que retira las réplicas anteriores antes de que la JVM nueva aplique Flyway (§6.5, paso 7: durante el canario la API no responde). `platform-app` sigue con la imagen anterior hasta el escalado, pero no recibe webhooks (Caddy envía `/api/*` de `api.` solo a `app`) y lo que el backend anterior asienta desde el portal (reserva y devolución de retiros) no usa `ON CONFLICT`. No despliegues V43 de otra forma que deje una `app` anterior viva contra la base migrada (réplicas a mano, otra máquina, etc.).

**Bases locales de desarrollo:** V43 no está aplicada en producción, pero su cabecera cambió (`additive` → `breaking`) y con ella el checksum de Flyway. Una base local que ya tenga V43 aplicada falla la validación al arrancar: `flyway repair` (o recrear la base) antes de seguir.

**Variables:** ninguna nueva.

**Paso manual en el portal tras desplegar (no lo hace la migración):**
1. Portal → Cobros → Planes (ajustes de cobros): si `billing.hold_days` está guardado en 7, ponerlo en **14** (el valor por defecto del código es ahora 14, rango 0 a 180, pero un valor guardado lo manda).
2. Revisar `billing.withdrawal_commission_pct`: ahora es la comisión global **por venta** de los planes sin comisión propia (antes era la del retiro). Comprobar que su valor es el que se quiere cobrar por venta.
3. La tarifa estimada del procesador (solo se usa cuando PayPal no trae `transaction_fee`) rige con los valores por defecto del código: `billing.processor_fee_bp` = **540** y `billing.processor_fee_fixed_cents` = **30**. Las claves están registradas (rangos 0 a 2000 y 0 a 500) pero **el portal aún no las muestra** (no están en el formulario de ajustes de cobros; pendiente en el backlog). Cambiarlas exige escribir `platform_setting` directamente y subir `platform_setting_version` para que los nodos recarguen la caché (sin auditoría):

   ```sql
   INSERT INTO platform_setting (key, value_plain) VALUES ('billing.processor_fee_bp', '540')
     ON CONFLICT (key) DO UPDATE SET value_plain = EXCLUDED.value_plain, version = platform_setting.version + 1, updated_at = now();
   UPDATE platform_setting_version SET version = version + 1 WHERE id = 1;
   ```

**Ensayo sobre una copia (obligatorio por ser `breaking`):** restaurar el último respaldo en una base desechable y arrancar contra ella el backend nuevo: Flyway 42 → 43 sin error; en `ledger_entry` ya no existe la restricción `UNIQUE (payment_id, kind)` y sí los índices `ledger_entry_sale_once` y `ledger_entry_external_ref`; el saldo de cada institución (`sum(amount_cents)` por `tenant_id`) es el mismo antes y después.

**Orden:** respaldo previo y ensayo → `deploy.sh <etiqueta>` (confirmar V43; Flyway 42 → 43 al arrancar) → publicar Workers público y admin → paso manual del portal → humo.

**Humo (con sesión; pendiente de hacer):**
1. Portal → Cobros → detalle de una institución: ajuste del libro mayor con importe y nota de una línea; el saldo cambia y queda la auditoría `billing.ledger.adjust`.
2. Institución → Plan y uso: el diálogo de subir de plan muestra el crédito y la fecha del primer cobro (sin crédito si el origen es cupón o manual).
3. (Sandbox de PayPal) Cobro de membresía: el pago muestra bruto, tarifa, comisión y neto; un reembolso parcial devuelve la comisión proporcional; en el retiro, la comisión es 0 y aprobar con saldo negativo responde `WITHDRAWAL_BALANCE_NEGATIVE`.
4. Comprobar en sandbox lo que sigue sin verificar: la forma de `PAYMENT.SALE.REVERSED` y que `next_billing_time` sea igual a `start_time` en una suscripción con inicio futuro.

**Reversión: no hay vuelta atrás de imagen; se corrige hacia adelante.** La imagen anterior no puede procesar los webhooks de membresía sobre V43: las ventas, los reembolsos y las reversiones responden 500; PayPal reintenta durante un tiempo, pero lo que deje de reintentar se pierde (cobros sin asiento en el libro mayor). Tampoco se puede deshacer V43: volver a crear `UNIQUE (payment_id, kind)` falla en cuanto un pago tenga dos reembolsos parciales. `rollback.sh` se niega por la cabecera `breaking`, y `restore.sh` con el respaldo `pre-deploy-<etiqueta>` descarta todo lo escrito desde el despliegue (ventas incluidas): solo en un desastre del propio despliegue, antes de que entren cobros. Ante un fallo, se arregla con una etiqueta nueva sobre V43. Los asientos `PROCESSOR_FEE`, `SALE_COMMISSION` y `COMMISSION_REFUND` ya escritos son definitivos (el libro mayor es de solo añadir).

## 38. Cobros: cancelación de suscripciones (V45)

ADR [[0107-baja-con-intencion-primero-y-sucesora]] (`memory/decisions/0107-baja-con-intencion-primero-y-sucesora.md`) · spec `docs/superpowers/specs/2026-11-10-cobros-cancelacion-de-suscripciones-diseno.md`. Backend + frontend (el Worker admin y el público llevan la interfaz nueva). **Nada de esto está desplegado**: vive en la rama `feat/cobros-cancelacion`, cortada de `main` en `43d6ac97` e integrada con `main` en `97f5a8ed` (commit de fusión en la rama). Producción corre `v2.1.0` (Flyway V44 = `V44__theme_catalog_contrast.sql`, el catálogo de temas).

**Qué cambia para el usuario:**
- Una baja se registra antes de hablar con PayPal y no se pierde: si PayPal falla, queda «pendiente de confirmar», el usuario la ve como hecha y un tic de fondo la reintenta cada 10 minutos. Ya no hay 502 al cancelar.
- Un cobro que PayPal ejecuta después de pedida la baja y antes de confirmarla se reembolsa entero y solo, sin extender el periodo; el saldo de la institución no se toca y la tarifa que PayPal no devuelve la absorbe la plataforma.
- «Mantener mi suscripción» (miembro) y «Mantener mi plan» (institución): crean una suscripción nueva en PayPal que cobra por primera vez el día en que termina lo ya pagado; hay que aprobarla en PayPal.
- Suspender a un usuario corta su cobro en el acto, también por API; suspender una institución cancela su plan y las membresías de todos sus miembros (el periodo pagado se conserva y cada miembro recibe un correo).
- La institución puede cancelar el cobro de un miembro y reembolsarle el último pago (permiso `membership:manage`), con la cifra exacta antes de confirmar.
- Motivo opcional de baja (miembro y plan); el portal tiene una lista «Bajas pendientes» (membresías, planes y cobros tardíos sin reembolsar, destacadas pasadas 24 h).

**Migración `V45__cancelacion.sql` (`-- compat: additive`):** siete columnas `cancel_*` (`cancel_requested_at`, `cancel_origin`, `cancel_reason_code`, `cancel_reason_text`, `cancel_actor`, `cancel_note`, `cancel_confirmed_at`) en `member_subscription` y en `tenant_subscription`; `member_subscription.succeeds_id` (la sucesora) con su índice; `billing_payment.late_charge` y `billing_payment.admin_refund_requested_at`; el índice único `member_sub_one_open` se sustituye por `member_sub_one_renewing`. Sin `GRANT` (privilegios por defecto). Las filas existentes quedan con los campos nulos.

**Por qué es `additive`:** el backend anterior (`v2.1.0`) arranca y atiende contra V45, y el índice nuevo sigue cumpliendo la unicidad que él espera. Pero **no es una garantía de reversión limpia** (ver «Reversión»).

**Numeración y bases locales de desarrollo:** esta migración fue **V44** en la rama y se renumeró a **V45** al integrar `main`, que ya había tomado V44 (`V44__theme_catalog_contrast.sql`, aplicada en producción con `v2.1.0`). **Nunca se ha aplicado en producción**, así que en producción Flyway aplicará V45 sobre V44 sin más. Una base local que aplicó la antigua V44 de la rama (`flyway_schema_history` con `version = '44'` y `script = 'V44__cancelacion.sql'`) no arranca con este código: Flyway ve una V44 con otro nombre y otro checksum y además intentaría aplicar V45 sobre columnas que ya existen. Hay que **recrear esa base**, o bien borrar a mano las columnas e índices de la antigua V44 y su fila de `flyway_schema_history` y ejecutar `flyway repair` antes de arrancar (recrearla es lo sencillo). Por el mismo motivo las pruebas del backend se lanzan con `clean` (`./mvnw -B clean verify`): un `target/classes` viejo conserva `V44__cancelacion.sql` y Flyway falla con «more than one migration with version 44». Antes de la renumeración ya pasaba algo parecido: la tarea 5 editó esa migración (añadió `billing_payment.admin_refund_requested_at`) y cambió su checksum.

**Variables y propiedades nuevas:**
- `app.billing.cancel-retry-delay` (por defecto `PT10M`): cada cuánto reintenta `BillingReconciler` las bajas pendientes de confirmar y los cobros tardíos sin reembolsar. El spec pide 15 minutos como máximo. `app.billing.cancel-retry-initial-delay` (por defecto `PT2M`) es el retraso del primer tic. El barrido de 6 h (`app.billing.reconcile-delay`) no cambia.
- Ninguna variable de entorno nueva.

**Antes de desplegar, en el portal de PayPal:** comprobar que el webhook registrado incluye el evento `PAYMENT.SALE.REFUNDED`. El código lo pide al crear el webhook (`PayPalClient.WEBHOOK_EVENTS`), pero «Registrar webhook» reutiliza uno existente con la misma URL sin actualizar su lista de eventos. Si falta, añadirlo en el panel de PayPal. Sin él, un reembolso hecho a mano en PayPal no llega al libro mayor.

**Instituciones ya suspendidas al desplegar:** la primera pasada del repaso de cobros (`app.billing.reconcile-initial-delay`, 5 minutos tras arrancar) cancela en PayPal el plan **y las membresías** de toda institución que ya esté SUSPENDED y cuyas suscripciones no tengan la baja pedida: registra la misma baja que el oyente de la suspensión (origen TENANT_SUSPENDED, periodo pagado conservado) y cada miembro afectado recibe el aviso y el correo de baja por suspensión de la institución. Es la red de seguridad del oyente (un evento perdido por un fallo entre el commit y el oyente) y, en este despliegue, el relleno de las suspendidas antes de V45. Antes de desplegar, conviene mirar cuántas instituciones están suspendidas con planes o membresías de PayPal abiertos (`SELECT t.slug FROM tenant t WHERE t.status = 'SUSPENDED' AND (EXISTS (SELECT 1 FROM tenant_subscription s WHERE s.tenant_id = t.id AND s.source = 'PAYPAL' AND s.status IN ('PENDING','ACTIVE','PAST_DUE')) OR EXISTS (SELECT 1 FROM member_subscription m WHERE m.tenant_id = t.id AND m.source = 'PAYPAL' AND m.status IN ('PENDING','ACTIVE','PAST_DUE')))`), porque esos miembros recibirán el correo en esa primera pasada.

**Orden:** respaldo previo → `deploy.sh <etiqueta>` (V45 es `additive`: `--yes` basta; Flyway pasa de V44 a V45) → publicar Workers público y admin → comprobar el webhook → humo.

**Humo (con sesión; sin hacer):** no se ha hecho ningún humo en navegador ni con sesión real. Cuando se despliegue:
1. Miembro de prueba: «Mi membresía» → Cancelar suscripción con motivo; aparece «Termina el {fecha}» y el botón «Mantener mi suscripción».
2. Institución → Ingresos → Miembros: el estado de cobro de cada miembro y la acción «Cancelar suscripción» con la casilla de reembolso (la cifra a descontar coincide con el libro mayor).
3. Institución → Usuarios: suspender a un miembro que paga avisa de que se cancela su cobro.
4. Institución → Plan y uso: «Cancelar plan» con motivo y luego «Mantener mi plan».
5. Portal → Cobros → «Bajas pendientes» abre y lista (vacía si todo se confirmó).

**Lo que falta verificar contra el sandbox de PayPal** (todo se probó solo con el doble `FakePayPal`):
1. Reembolso de una venta de suscripción v1 con el encabezado `PayPal-Request-Id` (`POST /v1/payments/sale/{id}/refund`). PayPal marca `/v1/payments` como obsoleto, pero los ids de venta de las suscripciones vienen de v1. El código exige que el estado devuelto sea `completed` o `pending`.
2. Cancelación de una suscripción y la respuesta cuando ya estaba cancelada.
3. Suscripción creada con `start_time` futuro: qué `start_time` y qué `next_billing_time` devuelve PayPal (el código ya no depende de ello, pero «sin hueco de acceso» sí depende de que el primer cobro caiga en el fin del periodo).
4. Forma y momento de `PAYMENT.SALE.REFUNDED` (y `PAYMENT.SALE.REVERSED`, pendiente desde §37).
5. Que el webhook registrado incluye `PAYMENT.SALE.REFUNDED` (comprobación del apartado anterior).

**Límite conocido:** la cola de correo masivo guarda 2000 mensajes. Suspender una institución con más de unos 2000 miembros de pago podría perder algunos correos; los avisos en la aplicación se conservan.

**Reversión (leer antes de desplegar).** V45 es `additive`, así que `rollback.sh` no se negará a volver a `v2.1.0` y un backend anterior arranca. Pero una vez que haya miembros que mantuvieron su suscripción (dos filas abiertas del mismo miembro, la cancelada y su sucesora) o cobros tardíos reembolsados, el backend anterior se comporta mal para esas filas: no conoce las columnas `cancel_*`, no reembolsa cobros tardíos, no reintenta bajas pendientes y espera una sola fila abierta por miembro. Además, si el webhook del reembolso de un cobro tardío de membresía llega después de la reversión, el backend anterior lo trata como el reembolso de un pago normal y **debita el libro mayor de la institución** por un cobro que nunca se le abonó: su manejo de reembolsos no conoce `late_charge`. Tras una reversión, revisar los reembolsos de cobros tardíos recientes (`billing_payment.late_charge`) y corregir con un ajuste si hiciera falta. Volver atrás el esquema también deja de ser posible (no se puede recrear `member_sub_one_open` con dos filas abiertas). Antes de que existan sucesoras o cobros tardíos la reversión es limpia; después, se corrige hacia adelante.

**Etiqueta:** al llevar una migración `additive` y funciones nuevas, el próximo `vX.Y.Z` sube la `Y` (`CONTRIBUTING.md`, «Versiones»); no la `X`, porque V45 no es `breaking`. `v2.1.0` ya la usó `main` (accesibilidad y catálogo de temas), así que esta entrega es **`v2.2.0`**. No hay etiqueta puesta ni entrada fechada en `CHANGELOG.md`.

**Pruebas de la rama (2026-11-10, tras la ronda final de revisión):** backend `./mvnw -B verify`: 3212 pruebas, 0 fallos, 0 errores, 0 omitidas, BUILD SUCCESS (la prueba intermitente `MailDispatcherTest.closeWaitsNoLongerThanShutdownWait` no falló en esta ejecución); frontend `pnpm vitest run`: 329 archivos y 4007 pruebas en verde, `pnpm tsc --noEmit` y `pnpm eslint src` limpios.

**Pruebas tras integrar `main` (`97f5a8ed`, 2026-11-10):** backend `./mvnw -B clean verify`: 3246 pruebas, 0 fallos, 0 errores, BUILD SUCCESS; frontend `pnpm vitest run`: 349 archivos y 4178 pruebas, `tsc` y `eslint` limpios, `pnpm build` con el presupuesto de bundle en verde (límite de `/tenant/admin/site` a 311 KB). La e2e (`make e2e-mobile`) no se ejecutó: hace falta antes de etiquetar `v2.2.0`.

## 39. Paralelos y permiso de calificar (V46, V47, V48)

ADR [[0106-paralelo-como-grupo-del-curso-periodo-y-permiso-de-calificar]] y su ampliación [[0108-paralelos-quien-gestiona-que-ve-un-docente-restringido-y-donde-se-cambia-el-modo]] (`memory/decisions/`) · spec `docs/superpowers/specs/2026-11-10-frente-b-administracion-escolar-diseno.md` (§4, §8–§11) · plan `docs/superpowers/plans/2026-11-10-frente-b-entrega-2-paralelos.md`. Backend + frontend. **Fusionado en `main` local el 2026-11-11 por avance directo (`64359ae6`); ni empujado ni desplegado.**

**Qué es:** un curso puede tener paralelos (grupos del curso). Cada curso elige un modo: «No separar» (`NONE`, el de hoy), «Visibles» (`VISIBLE`, los paralelos existen y se ven, nadie queda restringido) o «Separados» (`SEPARATE`: un docente asignado a paralelos solo ve y califica a los estudiantes de los suyos). La pantalla está en la subruta `/courses/{id}/groups`, a la que se llega desde «Gestionar». El paralelo se puede elegir al matricular, al editar una matrícula, en un método de matrícula (destino) y en el CSV de matrículas (columna `paralelo`|`group`|`grupo`|`seccion`|`section`); los eventos del calendario admiten audiencia «Un paralelo». Además, calificar tareas pasa a tener permiso propio, `assignment:grade`.

**Migraciones (todas `-- compat: additive`):**
- `V46__assignment_grade.sql`: concede `assignment:grade` a las instituciones existentes por arquetipo (ver abajo).
- `V47__course_groups.sql`: `course_group`, `course_group_member`, el modo de paralelos del curso (`course.group_mode`: `NONE` por defecto, `VISIBLE`, `SEPARATE`), `enrol_method.group_id` (solo métodos de autoinscripción y de cohorte) y los permisos `group:manage` y `group:access_all`.
- `V48__event_group.sql`: `event.group_id` y `event_series.group_id` (audiencia por paralelo; cohorte y paralelo a la vez no se admiten).

Eran V45–V47 hasta que `main` trajo `V45__cancelacion.sql`; se renumeraron al integrarla y **ninguna se desplegó nunca con los números viejos**, así que en producción Flyway aplica V46–V48 sobre V45 sin más. **Bases y compilaciones locales:** quien haya compilado la rama antes de la renumeración debe ejecutar `./mvnw clean` (`backend/target/classes` conserva `V45__assignment_grade.sql` y Flyway falla con «Found more than one migration with version 45»; las pruebas se lanzan con `./mvnw -B clean test`). La imagen de despliegue se construye limpia y no le afecta. Una base local que aplicó los números viejos de la rama hay que recrearla.

**Permisos concedidos a las instituciones existentes, por arquetipo:**
- `assignment:grade`: MANAGER, EDITING_TEACHER, TEACHER.
- `group:manage`: MANAGER, EDITING_TEACHER.
- `group:access_all`: MANAGER.
Las instituciones nuevas los reciben por `DefaultRoles`. Los roles personalizados se rellenan por su arquetipo, no por sus permisos (ver el segundo punto siguiente).

**Cambios de comportamiento que hay que avisar al desplegar:**
- **«Profesor sin edición» (arquetipo TEACHER) gana calificar** (antes calificar exigía `course:update`) **y pierde entregar tareas** (antes entregaba por no tener `course:update`; ahora quien puede calificar no entrega). «Profesor» y el administrador no cambian.
- **Roles personalizados:** uno de arquetipo TEACHER cambia igual que «Profesor sin edición» (gana calificar, pierde entregar). Uno con `course:update` y un arquetipo distinto de MANAGER, EDITING_TEACHER o TEACHER **solo pierde calificar**; entregar nunca pudo, porque quien podía editar el curso tampoco entregaba. Revisar los roles personalizados de cada institución antes de avisar.
- **Ningún curso cambia de comportamiento** hasta que alguien le cree paralelos y elija un modo distinto de «No separar» (`NONE`). Los cursos sin paralelos se ven y se califican igual que antes.
- Un docente asignado a paralelos en un curso «Separados» ve solo a sus estudiantes (participantes, entregas, participación, avance, insignias y la lista de asistencia de los eventos, también la de un evento de todo el curso) y **no puede gestionar paralelos ni el modo** (si no, se quitaría su propia restricción). Pueden gestionarlos quienes tienen `group:manage` y no están restringidos: por defecto un «Profesor» sin asignar y el administrador; «Profesor sin edición» no tiene `group:manage`.
- **Un docente restringido tampoco matricula, edita matrículas, da de baja, importa (ni la vista previa) ni busca personas para matricular** (403), aunque tenga `enrol:manage`: con esas escrituras alcanzaría a estudiantes de otros paralelos o se levantaría la restricción matriculando como docente a una segunda cuenta. En la lista de participantes no ve esas acciones y lee el aviso de la restricción. Matricula un «Profesor» sin asignar o el administrador. Fijar o quitar el paralelo de destino de un método exige, además de `enrol:config`, `group:manage` sin restricción. **Tampoco se auto-matricula por un método con paralelo de destino** (403): como docente conservaría sus paralelos y sumaría el del método, y pasaría a ver y calificar a sus estudiantes. Por un método sin destino sí puede.
- **Restaurar un respaldo de la institución hecho antes de este despliegue** (cualquier paquete de un esquema anterior al actual) devuelve a cada rol, en el nodo raíz, los permisos por defecto de su arquetipo que el paquete no traía (MANAGER todos; EDITING_TEACHER los de «Profesor»; TEACHER los de «Profesor sin edición»; STUDENT; AUTHENTICATED), sin tocar los que ya tenía (tampoco una prohibición), y el informe de la restauración lo dice en un aviso con la lista. Sin esto, nadie podría calificar ni gestionar paralelos tras restaurar un paquete viejo, y no hay editor de roles. Un paquete de la versión actual se restaura tal cual, sin concesiones. Un paquete anterior a los paralelos no trae paralelos: el curso vuelve a «No separar» y el informe avisa de las dos tablas ausentes.

**Orden:** respaldo previo → `deploy.sh <etiqueta>` (las tres son `additive`: `--yes` basta; Flyway pasa de V45 a V48) → publicar Workers público y admin → humo. Esta entrega y la cancelación de suscripciones (§38) pueden salir bajo la misma etiqueta; en cualquier caso la etiqueta sube la `Y` (migraciones aditivas, sin `breaking`).

**Comprobaciones tras desplegar (con sesión; sin hacer):**
1. Institución de pruebas → un curso → Gestionar → «Paralelos»: crear un paralelo A y otro B; matricular o mover a un estudiante en cada uno.
2. En esa pantalla, pasar el curso a «Separados».
3. Entrar como docente asignado al paralelo A: en Participantes y en Entregas ve solo a los de A; en Participantes no ve «Matricular», «Importar», «Editar matrícula» ni «Desmatricular» y sí el aviso de la restricción; en la pantalla de paralelos no ve el selector de modo ni las acciones de gestión; califica una entrega de A.
4. Entrar como «Profesor» sin asignar (tiene `group:manage`): ve a todos, puede crear paralelos y cambiar el modo. Un «Profesor sin edición» sin asignar ve a todos pero no gestiona.
5. Entrar como «Profesor sin edición»: califica una entrega y no ve «Entregar» en una tarea.
6. Un curso sin paralelos se comporta como antes (participantes, entregas, calendario).

**Vuelta atrás (`rollback.sh`):** las tres migraciones son aditivas, así que `rollback.sh` no se niega y el backend anterior arranca contra V48. Los paralelos, pertenencias, destinos de método y audiencias por paralelo **quedan en la base sin efecto**: el backend anterior no los lee, ningún docente queda restringido y los eventos con audiencia por paralelo se ven como eventos del curso entero. **Qué hace la versión anterior con `assignment:grade`:** no lo conoce; antes de esta entrega calificar exigía `course:update`, así que tras volver «Profesor sin edición» deja de poder calificar (y vuelve a poder entregar tareas), y los roles personalizados vuelven a lo que tenían. Los permisos ya concedidos en la base no estorban. Conviene avisar a los docentes que hayan estado calificando sin edición. **Dos efectos más:** (a) un backend anterior que ponga una cohorte a un evento que ya tiene paralelo viola el CHECK `event_group_or_cohort` (la edición falla); solo afecta a eventos dirigidos a un paralelo. (b) El backend anterior no mantiene `course_group_member`: las pertenencias pueden quedar desactualizadas hasta que vuelva la versión nueva (la reconciliación periódica repara las que vienen de un método; las manuales quedan como estaban).

**Límites conocidos:**
- **El foro no se separa por paralelo** (decisión del usuario; segunda entrega): temas, mensajes y la cola de moderación son comunes a todos los paralelos. La cola de moderación (`/reports`) muestra a un docente restringido los nombres de autores y denunciantes de otros paralelos: es contenido del foro compartido.
- Un estudiante pertenece como máximo a **un paralelo** por curso (regla del servicio; la base no lo impone ante dos altas concurrentes).
- No hay modo por actividad: el modo es por curso. Tampoco agrupamientos (siguen pendientes).
- **Estudiantes sin paralelo en modo «Separados»:** no los ve ningún docente asignado a un paralelo. Los ven el docente sin paralelo y el administrador, y el filtro «Sin paralelo» los encuentra. Quien llega por la membresía de la institución llega siempre sin paralelo (los métodos de membresía no admiten destino).
- Un «Profesor» restringido **sigue pudiendo editar o borrar eventos de todo el curso**, dirigir uno de ellos a su propio paralelo (lo oculta a los demás) y publicar grabaciones: es contenido, no datos de estudiantes.
- Un evento dirigido a un paralelo sigue limitado a ese paralelo aunque el curso vuelva a «No separar».
- Un docente restringido no puede abrir la entrega de quien fue estudiante de su paralelo y ya no está matriculado (la pertenencia se va con la matrícula); uno sin restricción sí.
- `GET …/enrol-methods` muestra a quien tiene `enrol:view` el id del paralelo de destino de cada método (no su nombre).
- Fijar el destino de un método mueve a las personas ya matriculadas por él (también a una docente restringida que se hubiera auto-matriculado por ese método cuando no tenía destino: es una decisión de quien gestiona).
- **La concesión al restaurar un respaldo anterior es amplia:** da a cada rol todos los permisos por defecto de su arquetipo que le falten, no solo los creados después del paquete. Un rol personalizado de arquetipo MANAGER recibe todos los permisos, y un permiso por defecto que la institución había quitado a mano (por SQL; no hay editor de roles) vuelve. El aviso del informe lista lo concedido; nada sale de su arquetipo (`group:access_all` solo a MANAGER).
- **Un rol personalizado con `enrol:config` y restringido a un paralelo** puede borrar un método de cohorte (da de baja a quienes entraron por él, también de otros paralelos) o crear un método con rol docente. Los roles por defecto no llegan: solo el administrador tiene `enrol:config`. Pendiente: exigir «no restringido» en todas las escrituras de métodos.

**Pruebas de la rama (2026-11-11):** tras la re-revisión final y su arreglo (auto-matrícula), backend `./mvnw -B clean test` **3410 pruebas, 0 fallos** y e2e completa contra ese backend **65 pasan / 10 omitidas / 0 fallan**; el frontend no cambió desde la ronda anterior (4273 pruebas, `typecheck`, `lint`, `build` OK, `/tenant/courses/[id]` 319 de 321 KB). Antes de esa ronda (ver `memory/context/estado-actual.md`): backend completo 3384 pruebas (dos intermitentes ajenas a esta entrega, ver el backlog), frontend 4270 pruebas, e2e 65 pasan / 10 omitidas / 0 fallan, `/tenant/courses/[id]` 319 de 321 KB.

## 40. Periodo académico (V49)

ADR [[0109-periodo-academico-solo-lectura-por-modulo-y-foto-fija]] y la de partida [[0106-paralelo-como-grupo-del-curso-periodo-y-permiso-de-calificar]] (`memory/decisions/`) · spec `docs/superpowers/specs/2026-11-10-frente-b-administracion-escolar-diseno.md` (§5, §7, §8–§11) · plan `docs/superpowers/plans/2026-11-11-frente-b-entrega-3-periodo-academico.md`. Backend + frontend. **Fusionado en `main` local el 2026-11-11 por avance directo; ni empujado ni desplegado.** `main` local lleva también los paralelos (§39), igualmente sin empujar ni desplegar: desplegar esta entrega despliega también §39 (y §38 si sigue sin salir), con todos sus avisos.

**Qué es:** una institución crea periodos académicos (año lectivo, semestre o convocatoria) en «Periodos» (`/admin/periods`, menú de cursos), con nombre, código y fechas opcionales y un estado: `PLANNED` (planificado, al crearse), `ACTIVE` o `CLOSED`. Un curso se asigna a un periodo desde sus Ajustes (`PATCH /courses/{id}` con `{"periodId"}` o `{"clearPeriod":true}`) y una cohorte desde su diálogo (informativo: no restringe nada). **Al cerrar un periodo, sus cursos quedan en solo lectura** hasta que alguien lo reabre: toda escritura del curso responde 409 `COURSE_READ_ONLY` (después del 403/404 de siempre) y las tareas automáticas saltan esos cursos. La lista de cursos gana el filtro por periodo (`GET /courses?period=current|all|none|<uuid>`; por defecto, periodos activos más cursos sin periodo) y «Mis cursos» y el inicio separan los cursos cerrados en «Anteriores». El curso cerrado muestra «Periodo cerrado: este curso es de solo lectura» bajo la cabecera y en tareas, paralelos, foro y comentarios de vídeo.

**Migración:** `V49__academic_period.sql` (`-- compat: additive`): tabla `academic_period` (RLS forzada, política `tenant_isolation`, nombre único por institución sin distinguir mayúsculas), `course.period_id` y `cohort.period_id` (`ON DELETE SET NULL`) y el permiso `period:manage`. `main` sigue en V48, así que el número no cambia al integrar. El respaldo de la institución incluye los periodos y el periodo de cada curso y cohorte; un paquete anterior se restaura con los cursos sin periodo (y el aviso «table academic_period not present in the backup»).

**Permiso concedido a las instituciones existentes, por arquetipo:** `period:manage` solo a MANAGER (bloque `DO` de V49). Las instituciones nuevas lo reciben por `DefaultRoles` (`admin`, por `Capabilities.ALL`); ningún otro rol por defecto lo tiene. Ver la lista de periodos no exige nada nuevo (basta `course:browse`, la necesita el filtro); el número de cursos de cada periodo solo lo recibe quien tiene `period:manage`.

**Cambios de comportamiento que hay que avisar al desplegar** (decisiones ★ del plan y de la ejecución):
- **Nada cambia hasta que alguien cierre un periodo.** Una institución sin periodos y un curso sin periodo se comportan como hoy; un periodo `PLANNED` o `ACTIVE` no restringe nada.
- **Un curso de solo lectura no se saca de su periodo:** editarlo, moverlo de categoría, cambiarle o quitarle el periodo y borrarlo responden 409 mientras el periodo esté cerrado, también para el administrador. La única salida es reabrir el periodo (`period:manage`).
- **No se asigna un curso a un periodo cerrado** (409 `PERIOD_CLOSED`): reabrir, asignar, cerrar.
- **Un periodo con cursos no se borra** (409 `PERIOD_IN_USE`). Las cohortes que apuntaban a un periodo borrado quedan sin periodo.
- **La lista de cursos por defecto esconde los periodos planificados y los cerrados.** Un curso de un periodo planificado se encuentra con el filtro («Todos los periodos» o el periodo) y en «Mis cursos».
- **En un curso cerrado siguen funcionando** las lecturas (también las que escriben por dentro: abrir el foro por primera vez, marcar un tema leído, registrar avance de lectura o de vídeo), responder a la asistencia de un evento, entrar a una reunión y moderar (ocultar, restituir, resolver denuncias, retirar mensajes quien modera).
- **Se bloquean** las matrículas y la gestión de paralelos y métodos (también la autoinscripción y la vista previa del CSV), el material, entregar, calificar, devolver y configurar tareas, escribir en el foro y en los comentarios de vídeo, **fijar y cerrar temas** y crear o editar actividades del foro, crear, editar y borrar eventos del curso y borrar grabaciones. **«Reabrir el foro» no se ofrece ni funciona** en un curso cerrado y el foro contesta `COURSE_READ_ONLY`, no `FORUM_READ_ONLY`.
- **Borrar una cohorte conectada a un curso cerrado se rechaza** (409 `COURSE_READ_ONLY`; la interfaz lo explica): borrarla daría de baja a sus miembros. La salida es reabrir el periodo: con el periodo cerrado, quitar el método de matrícula también da 409 (si una cohorte se va a borrar, se quita su método antes de cerrar).
- **Foto fija de la matrícula:** mientras el periodo está cerrado, quien sale de una cohorte sigue matriculado, quien entra no se matricula, una matrícula vencida no se da de baja y la sincronización de membresía de la institución y la reconciliación de paralelos de destino saltan el curso. **Al reabrir, el primer repaso aplica todo lo pendiente** (también el material programado que venció y los recordatorios cuya ventana siga abierta).
- **La página pública de la membresía no anuncia los cursos cerrados:** la sincronización no matricula en ellos a un miembro nuevo, así que tampoco se ofrecen. Al reabrir el periodo vuelven a la lista.
- **Lo que no se aplica solo al reabrir:** una grabación que llega con el curso cerrado no se publica sola (queda lista y se publica a mano tras reabrir), y un vídeo con «publicar cuando esté listo» que quedó listo durante el cierre sigue en borrador con la marca puesta: no hay repaso que lo recoja, se publica a mano.
- **Quien edita sigue leyendo el curso cerrado aunque no esté matriculado** (p. ej. el administrador): la interfaz decide las lecturas con `CourseAccess.canViewAsEditor` (tiene `course:update`, sin mirar el periodo) y los controles de escritura con `canUpdate`, que el cierre rebaja a `false`. `CourseAccess` lleva además `readOnly`. En los eventos pasa lo mismo: `EventView.canEdit` baja a `false` y `EventView.canViewAsEditor` (el permiso real de editar el evento) decide la lista de asistentes y las grabaciones, que se siguen viendo; en el panel de grabaciones «Publicar» y «Eliminar» no se ofrecen. El enlace al informe de participación de una actividad del foro sigue a `canViewAsEditor` (o a moderar el foro). Las puertas del servidor comprueban el permiso real antes del 409.
- **«Nueva clase» de la vista de editor de una unidad exige poder editar** (`canUpdate`): desaparece en un curso cerrado, como los demás controles de escritura; el resto de la vista de editor se sigue viendo.

**Orden:** respaldo previo → `deploy.sh <etiqueta>` (V49 es `additive`: `--yes` basta; Flyway pasa de V48 a V49, o de V45/V44 a V49 si §39/§38 salen en la misma etiqueta) → publicar Workers público y admin → humo. La etiqueta sube la `Y` (migración aditiva, sin `breaking`).

**Comprobaciones tras desplegar (con sesión; sin hacer):**
1. Institución de pruebas, como administrador → «Periodos» → «Nuevo periodo»; asignarlo a un curso de pruebas desde Ajustes; activarlo. La fila cuenta 1 curso.
2. «Cerrar»: la confirmación dice «1 curso quedará en solo lectura.». El curso muestra el aviso bajo la cabecera.
3. Como estudiante del curso: la tarea muestra el aviso y no ofrece «Entregar» ni «Reemplazar entrega»; el curso aparece en «Anteriores» del inicio y de «Mis cursos». Abrir el foro y un vídeo sigue funcionando.
4. Como docente: el panel de entregas muestra el aviso y la calificación está desactivada.
5. La lista de cursos del administrador ya no muestra el curso; «Todos los periodos» lo trae.
6. «Reabrir»: el estudiante entrega y el docente califica. Un curso sin periodo se comporta como antes.

**Vuelta atrás (`rollback.sh`):** V49 es aditiva, así que `rollback.sh` no se niega y el backend anterior arranca contra V49. **Un backend anterior no conoce el cierre:** los cursos de periodos cerrados vuelven a ser editables (matrículas, material, tareas, foro, calendario) y las tareas automáticas vuelven a tocarlos hasta que regrese la versión nueva; lo que se escriba mientras tanto se queda. `academic_period`, `course.period_id` y `cohort.period_id` quedan en la base sin uso (la lista de cursos del backend anterior no filtra por periodo, así que vuelven a verse los cerrados y los planificados), y `period:manage` queda concedido sin efecto. Al volver la versión nueva, los periodos y sus estados siguen ahí y el cierre vuelve a aplicarse; el primer repaso aplica lo que el backend anterior no hizo. Respaldos en los dos sentidos (ver §7, «Tras un rollback a la versión anterior, no restaurar paquetes creados con esta»):
- **Tras volver al backend anterior, no restaurar paquetes hechos con esta versión.** El paquete trae `course.period_id` y `cohort.period_id`, pero el backend anterior no restaura `academic_period`: si el periodo ya no existe en la base, la restauración falla entera por la clave ajena (es atómica, no deja nada a medias); si existe, el curso vuelve con su periodo y el backend anterior no aplica el cierre. No está probado.
- **Al volver a esta versión, no restaurar paquetes hechos por el backend anterior durante la vuelta atrás.** La base sigue en V49, así que el backend anterior vuelca todas las columnas (`course.period_id` incluida) y marca el paquete con el esquema 49, pero no lleva `academic_period`. Esta versión lo acepta, vacía `academic_period` («not present in the backup») y falla en el primer curso con periodo por la clave ajena, que no es diferible: la restauración entera se rechaza. Qué hacer: restaurar un paquete de antes de la vuelta atrás o uno hecho por esta versión. Si hace falta que un paquete de ese intervalo sea restaurable, hay que quitar antes los periodos de los cursos y cohortes de la institución, y se pierde su asignación: con esta versión, antes de volver atrás (Ajustes del curso o `{"clearPeriod":true}`; un curso de un periodo cerrado exige reabrirlo antes), porque el backend anterior no conoce el periodo y no ofrece cómo quitarlo.

**Límites conocidos:**
- **Material programado en un curso cerrado — decisión pendiente del usuario:** un ítem o una unidad `SCHEDULED` cuya fecha llega con el periodo cerrado **se ve** (la lectura trata lo programado vencido como publicado), aunque el repaso no lo publica: sigue `SCHEDULED` y sin aviso a los estudiantes hasta reabrir. **Esto contradice la letra de la spec** (§5.2: «no se publica material programado») y se aceptó en la ejecución por coste (cambiarlo exige pasar el estado de solo lectura a unas 19 lecturas de material); está por confirmar con el usuario. Si no lo acepta, se corrige haciendo que la lectura de lo publicado (`Publication.live`) consulte si el curso es de solo lectura.
- **Subidas de vídeo abandonadas:** la limpieza sigue borrando, también en cursos cerrados, los borradores de subidas de vídeo nunca completadas (completar da 409, no se completarán) para liberar cuota. Un docente puede ver desaparecer un borrador a medio subir.
- **Aviso de cierre de una actividad del foro:** si el `close_at` de una actividad cae con el curso cerrado, su aviso de «la actividad cerró» se descarta en silencio y no sale al reabrir; el recordatorio previo sí sale si su ventana sigue abierta.
- **Vaciar una sola fecha de un periodo** se hace con dos peticiones seguidas (`clearDates` y volver a poner la otra): si la segunda falla, el periodo queda sin fechas y el formulario lo dice.
- El número de cursos de la confirmación de cierre sale de la lista ya cargada: si alguien asignó cursos entretanto, puede estar desfasado.
- Un enlace `/courses/{id}?item=…` no salta al ítem para un editor no matriculado de un curso cerrado (cae en la vista de editor; el contenido sigue legible). «Anteriores» del inicio muestra como mucho 6 cursos sin «ver todos» cuando también hay cursos actuales.
- Si un periodo se cierra a mitad de una pasada de las tareas automáticas, una tanda ya leída puede escribir una vez en sus cursos (ventana de milisegundos).
- Dos altas simultáneas de un periodo con el mismo nombre dan 500 en vez de 409 `PERIOD_NAME_TAKEN`; `period` de la lista distingue mayúsculas (`ALL` → 422) y un periodo inexistente devuelve la lista vacía.
- En algunas escrituras el 409 `COURSE_READ_ONLY` sale antes del 404 de un objeto inexistente o ajeno (editar mensaje, aceptar respuesta y denunciar en el foro; crear una tarea en una unidad inexistente; crear, renombrar o mover material; darse de baja de un curso cerrado sin estar autoinscrito, que responde 409 en vez de 404); los 403 de permiso sí van siempre primero.
- «Gestionar → Métodos» no se muestra en un curso cerrado, aunque la lista de métodos es una lectura (está en el backlog).
- Un reintento de publicar una grabación ya publicada, tras cerrar, da 409 aunque el ítem exista.

**Pruebas de la rama (2026-11-11, Tarea 16):** backend `./mvnw -B clean test` **3500 pruebas, 0 fallos, 0 errores** (BUILD SUCCESS; sin intermitentes); frontend 4367 pruebas, `typecheck`, `lint` y `build` OK (`/tenant/courses/[id]` 320,82 KB, `/tenant/design` 305,02, `/tenant/admin/site` 310,04, `/tenant/admin/periods` 243,95); e2e completa contra el backend de la rama sobre una base desechable **71 pasan / 10 omitidas / 0 fallan** (eran 65: +4 de `periods.spec.ts` y +2 rutas de 320 px: `/admin/periods` y la ficha de un curso cerrado; las 10 omitidas son las mismas de antes: las que piden S3 externo o credenciales de plataforma, el proyecto `video-service` y la declaración de accesibilidad a 320 px).

**Pesos y presupuesto:** `frontend/scripts/check-bundle.mjs` compara el total redondeado a KB enteros (`Math.round(inicial + lazy) > límite`), así que el techo efectivo de cada ruta es su límite más 0,49 KB: 320,84 KB pasa el límite de 321 y 305,02 pasa el de 305 sin estar por encima. Márgenes reales al cerrar la entrega: **≈0,65 KB** en `/tenant/courses/[id]` (320,84; techo 321,49), **≈0,47 KB** en `/tenant/design` (305,02; techo 305,49), ≈1,45 KB en `/tenant/admin/site` (310,04; límite 311). Cualquier crecimiento del shell compartido o de la página del curso puede romper el build.

**Ronda final de arreglos tras la revisión de la rama (2026-11-11):** `EventView.canViewAsEditor` (asistentes y grabaciones en un curso cerrado; sin «Publicar» ni «Eliminar»), el informe de participación en `canViewAsEditor`, la página pública de la membresía sin cursos cerrados, `readOnlyAmong` sin cargar cursos si no hay periodos cerrados, nombre del periodo limitado a 120 en el formulario, el mensaje al borrar una cohorte conectada y esta sección. Backend `./mvnw -B clean test` **3505 pruebas, 0 fallos, 1 error: la intermitente conocida `MailDispatcherTest.closeWaitsNoLongerThanShutdownWait`** (`ConcurrentModificationException` en el ayudante de la prueba; verde 3/3 aislada, 21/21); frontend **4376 pruebas** (366 archivos), `typecheck`, `lint` y `build` OK (`/tenant/courses/[id]` 320,84, `/tenant/design` 305,02, `/tenant/admin/site` 310,04, `/tenant/admin/periods` 243,94). La e2e de esta ronda la corre aparte quien coordina, tras reiniciar el backend.

## 41. Carga masiva de usuarios (V50)

ADR [[0110-carga-masiva-de-usuarios-trabajo-por-tandas-y-cola-de-bienvenidas]] y la de partida [[0106-paralelo-como-grupo-del-curso-periodo-y-permiso-de-calificar]] (`memory/decisions/`) · spec `docs/superpowers/specs/2026-11-10-frente-b-administracion-escolar-diseno.md` (§6, §7, §8–§11) · plan `docs/superpowers/plans/2026-11-11-frente-b-entrega-4-carga-masiva-usuarios.md`. Backend + frontend. **Implementada y revisada en la rama `claude/platform-requirements-strategy-5d89e4`; ni fusionada en `main`, ni empujada, ni desplegada.** `main` local ya lleva §38 (cancelación), §39 (paralelos) y §40 (periodo académico), también sin empujar: desplegar esta entrega despliega también esas tres secciones, con todos sus avisos.

**Qué es:** en «Usuarios» (`/admin/users`, con `users:manage`) el botón «Importar usuarios» abre un diálogo: elegir un CSV o «Descargar plantilla» (generada en el navegador con las cabeceras del idioma de la interfaz, `;` y BOM), «Vista previa» con contadores (cuentas nuevas, existentes, asignaciones, filas con error, cupos libres) y la tabla de filas filtrable por «Solo errores», la casilla «Enviar correo de bienvenida» e «Importar». La carga corre en segundo plano: el diálogo muestra el avance, las bienvenidas «entregadas al servicio de correo» y «Descargar informe» (CSV `linea;correo;usuario;resultado;motivo`, con BOM y `;`, en el idioma de quien la lanzó; resultados `CREADA`/`EXISTENTE`/`ERROR`). Cada persona queda con su cuenta **sin contraseña** (la elige con el enlace de la bienvenida, válido 7 días desde la entrega), su rol, su cohorte, sus cursos y su paralelo. La lista de usuarios gana el filtro «Nunca han entrado» y, con casillas por fila y «Seleccionar todos», la acción «Enviar bienvenida».
- API (todo con `users:manage`): `POST /api/tenant/user-imports/preview` (cuerpo `text/csv`, no escribe nada), `POST /api/tenant/user-imports?sendWelcome=true|false` (`text/csv`, 202 con el trabajo en `PENDING`), `GET /api/tenant/user-imports` (los de 30 días y el activo), `GET /api/tenant/user-imports/{id}`, `GET /api/tenant/user-imports/{id}/report` (`text/csv`); `GET /api/tenant/users?neverLoggedIn=true` (con `users:view`) y `POST /api/tenant/users/welcome` `{"userIds":[…]}` (hasta 500; responde `{queued, skipped}`). `UserAccount` lleva `lastLoginAt` y `hasPassword`.
- Errores nuevos: 409 `IMPORT_BUSY` (ya hay una carga en curso en la institución), 409 `IMPORT_EXCEEDS_PLAN` (con `newAccounts` y `freeSeats`), 422 `IMPORT_FILE_INVALID` (motivos `too-large`, `too-many-rows`, `not-utf8`, `no-header`, `no-email-column`, `no-valid-rows`).
- Archivo: hasta 2 MB y 5000 filas de datos, cabecera obligatoria (columnas en español o en inglés: `correo`/`email` obligatoria; `nombre`, `usuario`, `rol`, `cohorte`, `curso`, `rol_curso`, `paralelo`, `idioma`), UTF-8 con o sin BOM, `;` o `,`.

**Migración:** `V50__user_import.sql` (`-- compat: additive`): tablas `user_import_job` (un solo trabajo `PENDING` o `RUNNING` por institución, índice único parcial), `user_import_row` (cada línea del archivo con su resultado) y `welcome_queue` (la cola persistida de bienvenidas; una sola pendiente por cuenta), las tres con `tenant_id … ON DELETE CASCADE`, RLS forzada y política `tenant_isolation`; índices en `welcome_queue(job_id)` (el sondeo del diálogo cuenta las bienvenidas de un trabajo cada 3 s), `welcome_queue(user_id)` y `user_import_job(created_by)` (las claves ajenas a `app_user` y a `user_import_job` no recorren la tabla al borrar una cuenta o en la limpieza). **V50 se modificó en sitio en la ronda final de la rama (2026-11-11), antes de fusionarla:** una base local o de pruebas que ya la hubiera aplicado da error de suma de Flyway; se recrea (no hay ninguna desplegada). No cambia `app_user` (`password_hash` admite nulo y `last_login_at` existe desde V2). `main` local sigue en V49, así que el número no cambia al integrar. **Las tres tablas quedan fuera del respaldo de la institución** (`BackupFlowTest`: son datos de operación, no de la institución; spec §7): un respaldo no lleva trabajos ni bienvenidas pendientes, y restaurarlo no los toca. Sin permisos nuevos.

**Propiedades** (`app.user-import.*`, `UserImportProperties`, valores por defecto en `application.yml`; un valor menor que 1 o una duración no positiva impide arrancar):

| Propiedad | Por defecto | Qué hace |
|---|---|---|
| `welcome-per-tick` | `50` | Bienvenidas entregadas como mucho por institución y pasada (el carril masivo garantiza 500 por institución). |
| `welcome-delay` | `PT1M` | Intervalo entre pasadas de entrega de bienvenidas (primera pasada al minuto de arrancar). |
| `welcome-max-attempts` | `5` | Intentos de entrega antes de dar una bienvenida por fallida (`FAILED`). |
| `retention` | `P30D` | La limpieza diaria (cada 24 h, la primera a los 10 min de arrancar) borra los trabajos terminados, sus filas y las bienvenidas no pendientes más antiguos; nunca un trabajo activo ni una bienvenida pendiente. Es también la ventana de la lista de trabajos. |
| `people-per-tick` | `25` | Personas que el trabajo procesa como mucho por pasada. |
| `process-delay` | `PT10S` | Intervalo entre pasadas del trabajo (primera a los 30 s de arrancar). |

Los planificadores solo corren con `app.scheduling.enabled=true` (por defecto). El tope por pasada es **por réplica**: con N réplicas salen hasta 50·N bienvenidas por minuto y por institución (cada entrada se reclama con `SKIP LOCKED`, sin duplicados). A 50 por minuto, una carga de 1500 cuentas tarda unos 30 minutos en entregar todas sus bienvenidas.

**Cambio en el correo (afecta a otros módulos):** `EmailSender.sendBulk` (carril masivo) **lanza `shared.mail.MailRejectedException`** cuando el despachador no admite el correo (`MailDispatcher.submitBulk` devuelve `false`: carril lleno, cupo de la institución agotado mientras otras esperan, o la aplicación apagándose). Antes volvía sin error y el correo se perdía en silencio. La bienvenida rechazada sigue `PENDING` y se reintenta en la pasada siguiente (hasta `welcome-max-attempts`). **Un rechazo termina la pasada de bienvenidas de esa institución:** solo la entrada rechazada gasta un intento; las demás siguen pendientes sin perderlo (el carril no cambia dentro de la misma pasada, y seguir quemaría un intento a cada una: cinco minutos de carril saturado dejarían 50 bienvenidas por minuto en `FAILED`). Otro fallo de envío (p. ej. correo sin configurar) es de esa entrada y la pasada sigue. **Los avisos de notificaciones no cambian para quien publica:** ya capturaban por destinatario y solo registran el rechazo; un aviso descartado deja ahora dos `WARN` (despachador y servicio de avisos) en vez de uno. `send` (carril transaccional) no cambia.

**Cambio en el inicio de sesión:** entrar en una cuenta **sin contraseña** responde 401 `INVALID_CREDENTIALS`, como una contraseña incorrecta, pero **no cuenta para el bloqueo** por intentos fallidos. Las cuentas con contraseña no cambian. Las altas de la carga **no publican `UserCreated`**: no sale la bienvenida inmediata de ADR-0052; la de la carga sale solo por la cola. Crear un usuario a mano (con contraseña y bienvenida inmediata) y la importación de matrículas de un curso no cambian.

**Cambios de comportamiento que hay que avisar al desplegar** (decisiones ★ del plan y de la ejecución):
- **La columna `rol` exige además `roles:manage`.** Quien solo tiene `users:manage` no puede dar roles por CSV: esa fila es un error («No tienes permiso para asignar roles.»). En una cuenta nueva el rol se **añade** (no reemplaza); `rol` admite, como hoy `PUT /users/{id}/roles`, los roles de arquetipo de curso a nivel de institución.
- **En una cuenta que ya existe no se cambian su nombre, usuario, rol ni idioma;** solo se añaden cohorte, cursos y paralelo, y el informe anota que el rol se ignoró. **Una matrícula manual que ya existía no se toca** (ni su rol de curso, ni sus fechas, ni una suspensión): si el CSV pide otro `rol_curso`, no se aplica y el informe no lo dice.
- **Una cohorte por nombre que coincide con varias es un error de esa fila** («Varias cohortes tienen ese nombre: usa su código»); el código (`id_number`) se busca primero. El curso, por código y luego por nombre corto sin distinguir mayúsculas; el paralelo, por código y luego por nombre dentro del curso.
- **El separador se decide en la línea de cabecera** (la que tenga más `;` que `,` fuera de comillas usa `;`). Comillas con el escape `""`; un registro entrecomillado que abarca varias líneas es **una** fila con error en su primera línea; una comilla que no se cierra en 50 líneas o 64 KB se trata como «nunca se cierra» y solo esa línea es error. **Una celda de más de 1000 caracteres** (sin los espacios de los lados) en una columna conocida hace de su fila un error («Una celda de la fila pasa de 1000 caracteres.») y sus celdas no se guardan; las columnas desconocidas se ignoran por largas que sean. **Un correo de más de 254 caracteres no es válido.** Los dos topes acotan el coste de leer y validar un archivo hostil (una celda de correo de 2 MB hecha a propósito tardaba media hora de CPU en la expresión regular; una línea de 2 MB con comillas sueltas, unos 20 s).
- **Las filas de una persona se agrupan por correo** (sin distinguir mayúsculas): los datos de la cuenta salen de la primera; en las demás `nombre`, `usuario`, `rol` e `idioma` se ignoran y el informe lo anota si difieren.
- **El `usuario` del CSV se usa en minúsculas** (el informe lo anota); vacío, se deriva de la parte local del correo (sin tildes, minúsculas, `[a-z0-9._-]`, de 3 a 64) y se añade `2`, `3`… si ya existe en la institución o en una fila anterior del archivo. `idioma` vacío toma el de la institución.
- **Por fila, no todo o nada:** una fila con error se salta y queda en el informe; las demás se aplican. **Dentro de una fila, cohorte y matrícula van juntas:** si la matrícula se rechaza, la cohorte de esa fila tampoco se aplica (una fila en `ERROR` significa «nada de esta fila se aplicó»).
- **La carga actúa con los permisos vivos de quien la lanzó** (`users:manage` para cada alta, `roles:manage`, `cohort:manage`, `enrol:manage`, `group:manage`, solo lectura del periodo): si los pierde a mitad, las filas siguientes que los necesitan fallan con «sin permiso»; **si su cuenta se borra o deja de estar activa (suspendida), el trabajo termina `FAILED`** («launcher-gone»: sus filas pendientes quedan con error y se puede lanzar otra carga).
- **Cupos:** la carga no arranca si las cuentas nuevas no caben en los cupos libres del plan al lanzarla (409 `IMPORT_EXCEEDS_PLAN`). Si mientras corre otro administrador ocupa cupos, las altas que ya no caben fallan con «No quedan cupos en el plan» y la carga sigue con quienes ya tienen cuenta.
- **Una carga a la vez por institución** (409 `IMPORT_BUSY`).
- **Ritmo de bienvenidas:** 50 por minuto por institución (configurable). La pantalla dice «entregadas al servicio de correo», nunca «recibidas», y las bienvenidas siguen saliendo aunque se cierre el diálogo. Si el carril masivo rechaza una, esa pasada termina ahí (ver «Cambio en el correo»).
- **El diálogo muestra la última carga terminada:** sin carga en curso, encima del selector de archivo aparecen la fecha, el estado, creadas/existentes/errores, las bienvenidas entregadas (y las fallidas) y «Descargar informe» de la más reciente de los últimos 30 días. Así el resumen y el informe siguen a mano tras cerrar el diálogo, recargar o desde otra cuenta de administración.
- **«Enviar bienvenida» desde la lista** pone en la cola solo a cuentas activas que nunca han entrado; las demás se saltan y la respuesta dice cuántas. Reenviar invalida el enlace anterior de esa cuenta (como hoy, ADR-0052).
- **Al entregar, una bienvenida se salta** si la cuenta ya no está activa o ya entró alguna vez («saltada», no «entregada»).
- **Una cuenta creada por la carga no tiene contraseña:** hasta que use el enlace (o «¿Olvidaste tu contraseña?»), intentar entrar da «credenciales incorrectas» y no la bloquea.

**Orden:** respaldo previo → `deploy.sh <etiqueta>` (V50 es `additive`: `--yes` basta; Flyway pasa de V49 a V50, o de V44 a V50 si §38–§40 salen en la misma etiqueta) → publicar Workers público y admin → humo. La etiqueta sube la `Y` (migración aditiva, sin `breaking`). Con un proveedor de correo real configurado (`/console/settings/mail`); sin él las bienvenidas solo se registran en el log y cuentan como entregadas.

**Comprobaciones tras desplegar (con sesión; sin hacer):**
1. Institución de pruebas, como administrador → «Usuarios» → «Importar usuarios» → «Descargar plantilla»; rellenarla con 3 filas: una persona nueva con un curso y su paralelo, una cuenta que ya existe con una cohorte y una fila con un curso que no existe. «Vista previa»: 1 cuenta nueva, 1 existente, 1 fila con error; «Solo errores» deja una.
2. «Importar» con la bienvenida marcada: el avance llega a «Terminada» en menos de un minuto; «Descargar informe» abre en Excel en columnas con `CREADA`, `EXISTENTE` y `ERROR`. Cerrar el diálogo y volver a abrirlo: «Última carga» muestra el mismo resumen y vuelve a descargar el informe.
3. En un minuto o dos, «Bienvenidas entregadas al servicio de correo: 1 de 1»; el correo llega con el usuario y el enlace «crear contraseña».
4. Antes de usar el enlace: entrar con esa cuenta y cualquier contraseña da «credenciales incorrectas» varias veces sin bloquear la cuenta. Con el enlace: elegir contraseña y entrar; la persona ve su curso y su paralelo.
5. «Usuarios» → «Nunca han entrado»: ya no sale quien entró. Seleccionar otra cuenta que nunca entró → «Enviar bienvenida» → «1 en cola; 0 ya habían entrado o no están activas».
6. Crear un usuario a mano sigue mandando su bienvenida inmediata; importar matrículas en un curso sigue igual.

**Vuelta atrás (`rollback.sh`):** V50 es aditiva, así que `rollback.sh` no se niega y el backend anterior arranca contra V50. **Un backend anterior no conoce las tablas nuevas:** un trabajo a medias queda parado (sus filas pendientes no se procesan) y las bienvenidas pendientes no salen; ninguna de las dos cosas se pierde: al volver la versión nueva, el trabajo sigue donde quedó y la cola entrega lo pendiente (las entradas de más de 30 días que ya no estén pendientes las borra la limpieza). **Las cuentas creadas siguen sin contraseña** y pueden pedir «¿Olvidaste tu contraseña?» para elegirla. **Un backend anterior vuelve a contar para el bloqueo** los intentos de entrar en cuentas sin contraseña (una persona que lo intenta varias veces antes de usar su enlace puede quedar bloqueada). `UserAccount` del backend anterior no lleva `lastLoginAt` ni `hasPassword`, así que el filtro «Nunca han entrado» y «Enviar bienvenida» de un frontend nuevo no funcionan contra él: volver atrás también los Workers. Los respaldos no cambian (las tablas nuevas no viajan).

**Límites conocidos:**
- **El carril de correo en memoria no confirma la entrega:** «entregada» significa que el despachador admitió el correo en su cola en memoria, no que el proveedor lo aceptara ni que llegara. Si la aplicación se reinicia con bienvenidas ya admitidas y aún en esa cola, se pierden y la cola persistida las da por entregadas (se reenvían con «Enviar bienvenida»: la persona sigue sin haber entrado).
- **Una matrícula manual previa no cambia de rol de curso** y el informe no lo anota (ver arriba).
- **Cohorte y matrícula de una fila van juntas:** quien tenía `cohort:manage` pero no `enrol:manage` en ese curso no consigue tampoco la cohorte de esa fila.
- **El CSV y el alta a mano no aceptan exactamente los mismos correos:** la carga exige `algo@algo.algo` sin espacios (y como mucho 254 caracteres); el formulario de alta usa la validación `@Email`. Hay direcciones raras que una admite y la otra no; con el tope de 254 la diferencia es inocua.
- **La vista previa de 5000 personas nuevas es síncrona y no está medida** (≈15 000 consultas cortas en una transacción de lectura); el diálogo pinta todas las filas con error y las demás de 200 en 200.
- **`rol` admite roles de arquetipo de curso a nivel de institución**, como hoy `PUT /users/{id}/roles`.
- Un intento de entrega fallido ya generó el enlace nuevo, así que invalida el que la persona tenía antes.
- El tope de bienvenidas por pasada es por réplica (ver arriba).
- Si la cuenta desaparece entre los pasos de una persona, el motivo del informe vuelve a ser «No existe ese curso/cohorte».

**Trabajo atascado en `RUNNING` (solo si no avanza):** si una pasada falla siempre fuera de los pasos que anotan su error, el trabajo se queda `RUNNING`, «Avance» no se mueve y la institución recibe `IMPORT_BUSY` al lanzar otra. **Antes de tocar nada**, comprobar en dos lecturas separadas por un par de minutos que `processed_people` no cambia y buscar en el log del backend `Carga masiva <id>`; si sigue avanzando, no hacer nada. Si está atascado, con `aulas_app` (la RLS exige fijar la institución) y en una sola transacción:

```sql
BEGIN;
SELECT set_config('app.tenant_id', '<id-de-la-institución>', true);
WITH failed AS (
  UPDATE user_import_row SET status = 'ERROR', outcome = 'ERROR', reason = 'unexpected-error'
  WHERE job_id = '<id-del-trabajo>' AND status = 'PENDING' RETURNING 1)
UPDATE user_import_job SET status = 'FAILED', error = 'unexpected-error', finished_at = now(),
       error_rows = error_rows + (SELECT count(*) FROM failed)
WHERE id = '<id-del-trabajo>' AND status IN ('PENDING', 'RUNNING');
COMMIT;
```

Debe actualizar exactamente una fila de `user_import_job`; si da 0, el trabajo ya terminó solo. Las cuentas, cohortes y matrículas ya aplicadas se quedan, las bienvenidas ya en cola siguen saliendo y el informe dice «error inesperado» en las filas que no se procesaron: se pueden volver a cargar en un CSV aparte.

**Pruebas de la rama (2026-11-11, Tarea 10):** backend `./mvnw -B clean test` **3583 pruebas, 0 fallos, 0 errores** (BUILD SUCCESS; sin intermitentes); frontend 4442 pruebas (371 archivos), `typecheck`, `lint` y `build` OK; e2e completa contra el backend de la rama (planificación activa) sobre una base desechable **74 pasan / 10 omitidas / 0 fallan** (eran 71: +1 `user-import.spec.ts` y +2 de 320 px: la lista con «Nunca han entrado» y el diálogo con una vista previa cargada; las 10 omitidas son las de siempre). La e2e espera a que la cola entregue las seis bienvenidas al proveedor `log` del perfil dev. La suite de 320 px encontró que un usuario largo de la vista previa no se partía (la tabla se desplazaba en horizontal): corregido con `break-all`.

**Pruebas de la ronda final (2026-11-11, revisión final de la rama):** backend `./mvnw -B clean test` **3591 pruebas, 0 fallos, 0 errores** (BUILD SUCCESS; +8: topes de celda y correo, lectura de comillas, orden de personas, lanzador suspendido, rechazo del carril, índices); frontend 4450 pruebas (371 archivos), `typecheck`, `lint` y `build` OK. Las pruebas de rendimiento con `assertTimeoutPreemptively(2 s)` miden 0,21 s (vista previa con una celda de correo hostil de 2 MB) y 0,11 s (línea de 2 MB de comillas sueltas). La e2e (`user-import.spec.ts` con «cerrar, reabrir y descargar» y la ruta de 320 px con un usuario de 64 caracteres) queda por repetir; la base desechable de la e2e aplicó la V50 anterior y hay que recrearla.

**Pesos:** `/tenant/admin/users` 288,52 KB tras la ronda final (288,50 antes; límite 300; el diálogo se carga con `React.lazy` tras el clic), `/tenant/design` 305,02 (techo efectivo 305,49), `/tenant/admin/site` 310,04 (límite 311), `/tenant/courses/[id]` 320,84 (techo 321,49): ninguno cambia respecto de §40.

## 42. Certificados, entrega 1 (V51)

ADR [[0111-certificados-dos-tipos-plantillas-listas-y-foto-al-emitir]] (`memory/decisions/`) · spec `docs/superpowers/specs/2026-11-11-frente-c-certificados-diseno.md` (§4, §10, §14) · plan `docs/superpowers/plans/2026-11-11-frente-c-entrega-1-criterios-certificado.md`. Backend + frontend. **Implementada y revisada en la rama `claude/platform-requirements-strategy-5d89e4`; ni fusionada en `main`, ni empujada, ni desplegada.**

**Esta entrega NO se despliega sola: sale junto con la entrega 2** (plantillas, emisión, PDF, verificación pública, avisos), que tendrá su propio plan y su propia sección. Sola, la entrega 1 calcula y muestra el estado de cada estudiante pero no emite nada; desplegarla antes solo cambia la vida de las instituciones (todos los ítems pasan a ser obligatorios, ver ★) sin darles el certificado a cambio. Producción ya lleva §38–§41 (`v2.2.0`, Flyway en V50): esta entrega sube Flyway de V50 a V51.

**Qué es:** cada curso puede activar un certificado de **participación** y otro de **aprobación** y fijar sus criterios; la plataforma calcula al vuelo, para cada estudiante, si cumple (ítems obligatorios completados, asistencia mínima a sesiones en vivo, nota mínima, visto bueno del instructor) y se lo enseña a quien corresponde. Pantalla `/courses/{id}/certificates` (desde «Gestionar» → «Certificados»): configuración arriba y tabla de participantes con filtro por paralelo y por estado, visto bueno en bloque y «Exportar CSV» (se genera en el navegador). La estudiante ve un recuadro «Tu certificado» en la columna del curso (carga diferida) con lo que le falta. En el menú de cada ítem, «Obligatorio para el certificado»; en los Ajustes del curso, «Duración (horas)»; en el detalle del usuario, «Cédula o documento» (y el propio usuario la ve, sin editarla, en «Mi perfil»); la carga masiva admite la columna `cedula`/`document`.
- API: `GET`/`PUT /api/tenant/courses/{id}/certificate` (configuración; escribir exige `course:update` y respeta el periodo cerrado), `GET …/certificate/me` (estado de quien llama), `GET …/certificate/participants?group=&state=` (con `certificate:issue`; un docente restringido a paralelos ve solo los suyos), `PUT …/certificate/endorsements` `{userIds (1–500), endorsed}` (visto bueno; **no** se bloquea por periodo cerrado), `PUT /api/tenant/items/{id}/required-for-certificate`, `PATCH /api/tenant/courses/{id}` con `hours`/`clearHours`, `PATCH` de usuario con `nationalId`. `UserAccount` lleva `nationalId`; `GET /api/auth/me` lleva `nationalId` del propio usuario (nulo si no tiene o es de plataforma).
- Errores nuevos: 422 `CERTIFICATE_NO_GRADED_ITEMS` (activar la aprobación sin tareas obligatorias), 422 `CERTIFICATE_INVALID_CONFIG`; las horas y la cédula inválidas dan 422 `VALIDATION` (convención del repositorio).

**Migración:** `V51__certificate_criteria.sql` (`-- compat: additive`): `course_item.required_for_certificate boolean NOT NULL DEFAULT true`, `course.hours numeric(6,1)` (0,5 a 9999), `app_user.national_id text` (1 a 30), `event.meeting_held_at timestamptz` (primer inicio de la reunión; nunca se borra), `event_meeting_join.event_id` (con índice) y las tablas `course_certificate` (criterios por curso) y `certificate_endorsement` (visto bueno por estudiante), ambas con `tenant_id … ON DELETE CASCADE`, RLS forzada y política `tenant_isolation`. **Las dos tablas nuevas viajan en el respaldo de la institución** (`CertificateBackupContributor`). Concede las capacidades a las instituciones existentes con el bloque `DO $$` de V46/V49:

| Capacidad | Riesgo | Quién la recibe | Para qué |
|---|---|---|---|
| `certificate:issue` | 2 | administrador, «Profesor» (`EDITING_TEACHER`) y «Profesor sin edición» (`TEACHER`) | ver la lista de participantes y dar el visto bueno (en la entrega 2, emitir y regenerar) |
| `certificate:manage` | 3 | solo administrador (`MANAGER`) | plantillas, revocar y lista de la institución (entrega 2; hoy sin uso visible) |

Configurar el certificado de un curso exige `course:update` en el curso, no una capacidad nueva. Las instituciones nuevas las reciben por `DefaultRoles`. Un rol personalizado no recibe nada: hay que concederlo a mano.

**★ Qué cambia para las personas** (los editores lo notan al desplegar, aunque nadie active un certificado (las estudiantes no ven nada hasta que un profesor active uno)):
- ★ **Todos los ítems existentes quedan obligatorios** (la columna nace en `true`); las páginas nunca cuentan. Quien no quiera que un ítem cuente lo desmarca en su menú («Obligatorio para el certificado»; sale una insignia «No obligatorio» para los editores). Un curso con 0 ítems obligatorios cumple lo común al instante y la configuración lo avisa.
- ★ **La asistencia solo cuenta sesiones de la plataforma celebradas desde el despliegue:** las entradas anteriores a V51 no tienen evento y no cuentan; una sesión cuenta como celebrada desde que alguien inicia la reunión.
- ★ **Una tarea obligatoria sin entrega cuenta 0 una vez cerrada** (la fecha de corte si la tiene; si no, la de entrega), y en la nota provisional pesa por sus puntos. **Para la aprobación queda resuelta**: no bloquea los criterios comunes, y quien llega a la nota con ese 0 cumple (o queda en «No alcanza la nota mínima» si no llega). **Para la participación sigue pendiente**: quien no entregó no completó lo obligatorio, así que el de participación queda «En curso» y el recuadro de la estudiante sigue nombrando esa tarea en «Te falta completar». Una tarea con entrega sin calificar deja al participante «Pendiente de calificación».
- ★ **Una matrícula vencida o suspendida sigue en la lista** y puede cumplir: la columna «Matrícula» la muestra («Activa», «Suspendida», «No vigente»). «No vigente» incluye también una matrícula que aún no empieza o de un método desactivado (el backend responde `EXPIRED` en los tres casos).
- ★ **El visto bueno funciona con el periodo cerrado**; configurar el certificado, no.
- ★ **La cédula la llena la institución** (en el detalle del usuario o con la columna del CSV) y **no se cambia por CSV en una cuenta existente** (como el nombre y el rol). Quien tiene `users:view` la ve en la lista y el detalle de usuarios, sin capacidad propia. **Cada usuario ve la suya en «Mi perfil» («Cédula o documento», de solo lectura; sin cédula no sale la línea)**, para avisar si está mal antes de que se imprima en un certificado.
- ★ **No se puede activar la aprobación si el curso no tiene tareas obligatorias** (422, sin nota no hay aprobación); si se quitan después, el estado queda «En curso» y la configuración lo avisa.
- Tras desplegar, ningún curso tiene certificado activado: no cambia nada visible para estudiantes hasta que un profesor lo active.

**Orden:** respaldo previo → `deploy.sh <etiqueta>` (V51 es `additive`: `--yes` basta; Flyway pasa de V50 a V51) → publicar Workers público y admin → humo. Como sale con la entrega 2, la etiqueta se decide entonces (sube la `Y`).

**Comprobaciones tras desplegar (con sesión; sin hacer):**
1. Institución de pruebas, como profesor de un curso con un enlace, un vídeo y una tarea → «Gestionar» → «Certificados»: el resumen dice «3 ítems obligatorios · 1 tarea obligatoria». Activar «Certificado de participación» y «Exigir visto bueno del instructor» → «Guardar configuración» → «Configuración guardada.».
2. Como estudiante del curso: en la columna aparece «Tu certificado» con «Te falta completar: …». Completar los ítems: «Cumples los requisitos; falta el visto bueno del instructor.».
3. Como profesor: filtro de estado «Falta visto bueno» → marcar a la estudiante → «Dar visto bueno». Ella ve «Ya cumples los requisitos del certificado de participación.».
4. Con paralelos «Separados» y estudiantes en los paralelos A y B: un profesor sin paralelo asignado abre «Certificados» sin filtros y ve a las de los dos; una docente asignada solo al A abre la misma pantalla y ve «Ves solo a los estudiantes de tus paralelos.» y solo a las del A (la comprobación del profesor evita dar por buena una lista vacía del B).
5. Menú de un ítem → quitar «Obligatorio para el certificado»: el resumen baja en uno (sin recargar la página). «Ajustes» → «Duración (horas)» = 40,5 se guarda; en el detalle de un usuario, «Cédula o documento» se guarda y se ve en la lista, y ese usuario la ve en «Mi perfil».
6. Un curso con el periodo cerrado: el visto bueno se da, «Guardar configuración» no existe (la configuración se lee, no se edita).
7. Curso con aprobación al 70 % y dos tareas obligatorias: una calificada 10/10 y otra de 1 punto con la fecha de entrega vencida y sin entregar. La estudiante ve «Ya cumples los requisitos del certificado de aprobación.» y sigue viendo «Te falta completar: <la tarea>» (el de participación, en curso).

**Vuelta atrás (`rollback.sh`):** V51 es aditiva, así que `rollback.sh` no se niega y el backend anterior arranca contra V51 ignorando las columnas y tablas nuevas. Se pierde de vista, no de base: el visto bueno y la configuración quedan guardados y reaparecen al volver la versión nueva; mientras tanto el recuadro, la pantalla y las casillas no existen. Un backend anterior no escribe `event_id` ni `meeting_held_at`, así que las sesiones celebradas durante la vuelta atrás **no cuentan** para la asistencia al volver. Los Workers también deben volver atrás (un frontend nuevo contra un backend anterior pediría rutas que no existen). Las capacidades concedidas por V51 quedan en `capability` y `role_capability`, inertes.

**Límites conocidos:**
- **`event_meeting_join` no viaja en el respaldo** (ya estaba fuera; también sirve a la facturación de reuniones): **restaurar un respaldo deja la asistencia de todos en 0** con las sesiones aún celebradas (`event.meeting_held_at` sí viaja), así que todo curso con asistencia mínima deja a todos «En curso». **Decidido (2026-11-12): se resuelve en la entrega 2 (§11 de la spec, respaldo), antes del despliegue conjunto** (respaldar `event_meeting_join`, al menos las filas con `event_id`, o dejar `meeting_held_at` fuera de la restauración).
- **La asistencia usa la pertenencia actual** a paralelo o cohorte: quien cambia de paralelo pierde las sesiones pasadas del anterior y gana las del nuevo. Una sesión de todo el curso cuenta para cualquier estudiante elegible, también con matrícula vencida o suspendida (con la regla de visibilidad habitual, al vencer la matrícula la asistencia se daría por cumplida sin haber asistido).
- **Si se pierde el webhook de inicio de la reunión, esa sesión no queda celebrada** (`meeting_held_at` solo lo fija el evento de inicio): no cuenta en el denominador y las entradas de esa sesión tampoco. No hay red de seguridad; pasa si el proveedor de reuniones no entrega el aviso.
- **Una reentrada a una reunión que empezó antes del despliegue no se liga al evento** (`ON CONFLICT DO NOTHING`).
- **«No vigente» agrupa tres casos** (vencida, aún no empieza, método desactivado) porque la API devuelve `EXPIRED` para los tres; la lista no distingue «vencida» de «aún no empieza».
- **Un docente restringido a paralelos puede ver y dar visto bueno a quien tiene a la vez matrícula de estudiante y de personal fuera de sus paralelos** (hueco de «personal» en `visiblePeople`). **Decidido (2026-11-12): se cierra en la entrega 2, antes de emitir**, con una comprobación solo de estudiantes (paralelo compartido, sin excepción de personal).
- **La nota es provisional y ponderada por puntos;** sin tareas calificadas no hay nota. Una tarea devuelta para corregir cuenta como sin calificar.
- El lote de visto bueno es de hasta 500 estudiantes por petición; la pantalla parte lo seleccionado en bloques de 500 y, si un bloque falla, los anteriores ya se aplicaron; la lista se refresca igual (también tras el fallo).
- El CSV exportado lleva los códigos de estado crudos (`QUALIFIED`, `ACTIVE`, …), no las etiquetas de la pantalla.
- El estado se calcula en cada petición, sin tabla de estados (la entrega 2 decidirá qué guarda para emitir). Una lista de cientos de estudiantes hace unas consultas por puerta (acotadas, no una por estudiante), pero no está medida con miles.

**Pruebas de la rama (2026-11-12, Tarea 10):** e2e completa (`pnpm e2e --reporter=list`) contra el backend de la rama (perfil dev, Flyway V51) sobre una base desechable: **77 pasan / 10 omitidas / 0 fallan**. Nuevas: `certificates.spec.ts` (configuración, avance, visto bueno, docente restringida, axe en las dos pantallas) y, en 320 px, `certificados del curso` para el administrador y el profesor y el recuadro «Tu certificado» en la vista de la estudiante. La e2e encontró además que `user-import.spec.ts` esperaba la plantilla sin la columna `cedula`: se actualizó. Las 10 omitidas son las de siempre (S3, Bunny, servicio de vídeo, consola de plataforma, accesibilidad sin credenciales). Backend `./mvnw -B clean test` (coordinador, sobre `9b3e1aac`): 3669 pruebas, 1 fallo, la intermitente `MembershipKeepTest.aLegitimateRenewalArrivingAfterTheSweepExpiredTheCancelledRowReopensIt` (ajena a los certificados; 23/23 en verde al repetir la clase sola). Frontend: `pnpm vitest run` 4508 pruebas (379 archivos), `typecheck`, `lint` y `build` OK (presupuesto OK, `/tenant/courses/[id]` 321/321 KB). La e2e completa repetida tras la corrección del aviso del visto bueno: 77 pasan / 10 omitidas / 0 fallan.

**Ronda final de arreglos (2026-11-12, tras la revisión final de la rama):** tarea obligatoria cerrada sin entrega resuelta para la aprobación y pendiente para la participación ([[0112-tarea-cerrada-sin-entrega-resuelve-la-aprobacion-no-la-participacion]]); la cédula propia en «Mi perfil» (`/api/auth/me`); `/me` del certificado con `isStudentAnyState` y sin reintento del 404; el material que cambia lo obligatorio y el visto bueno fallido refrescan el certificado. Backend `./mvnw -B clean test`: **3680 pruebas, 0 fallos**. Frontend: `pnpm vitest run` 4515 pruebas (379 archivos), `typecheck`, `lint` y `build` OK. La e2e completa tras la ronda la corre el coordinador.

**Pesos:** `/tenant/courses/[id]` 321 KB (264 inicial + 58 en la carga diferida del recuadro), límite 321 sin subir. Medido con decimales: **321,36 KB** contra el límite efectivo de 321,49 (el script redondea): **margen ≈ 0,13 KB** (en `d6481b27` eran 321,30; la ronda final sumó 0,06 KB). Lo nuevo de la entrega 2 en esa ruta va en el chunk diferido del recuadro o sube el límite con su comentario.

## 43. Certificados, entrega 2 (V52, V53)

ADR [[0111-certificados-dos-tipos-plantillas-listas-y-foto-al-emitir]] y [[0112-tarea-cerrada-sin-entrega-resuelve-la-aprobacion-no-la-participacion]] (`memory/decisions/`) · spec `docs/superpowers/specs/2026-11-11-frente-c-certificados-diseno.md` (§5–§8, §10, §11) · plan `docs/superpowers/plans/2026-11-12-frente-c-entrega-2-emision-certificados.md` (decisiones de planificación 1–12). Backend + frontend. **Implementada y revisada en la rama `claude/platform-requirements-strategy-5d89e4`; ni empujada ni desplegada. La entrega 1 (§42) ya está en `main` local, pero `main` no se etiqueta ni se despliega hasta cerrar esta.**

**Qué es:** el certificado se emite de verdad. El administrador diseña plantillas de la institución (`/admin/certificates`: cuatro estilos listos, color de acento, logo, hasta 3 firmas con nombre, cargo e imagen, qué datos se imprimen y un texto al pie), con una **vista previa** que pinta el PDF real con datos de ejemplo. Un curso usa la plantilla que se le elija o la por defecto de la institución. El PDF lleva el nombre, el curso, la fecha, un **código `XXXX-XXXX-XXXX`** y un **QR** que apunta a la verificación. Se emite solo (cuando la persona hace algo y cumple), a mano (con una nota interna), en bloque («Emitir a todos los que cumplen (N)») o se regenera; el administrador puede revocar con motivo. La estudiante ve «Descargar PDF» y «Ver verificación» en «Tu certificado» y todo lo recibido en **«Mis certificados»** (`/profile/certificates`, con «Copiar enlace de verificación» y «Añadir a LinkedIn»). Cualquiera con el código verifica en `/verificar/{código}` (también escaneando el QR). Se avisa en la campana y por correo al emitir.

- API (institución, `certificate:manage`): `GET`/`POST /api/tenant/certificate-templates`, `PUT`/`DELETE …/{id}`, `POST …/preview` (devuelve un PDF; no guarda nada), `GET /api/tenant/certificates` (lista de la institución, con búsqueda por código, nombre o curso, estado y fechas), `GET /api/tenant/certificates/{id}/pdf`, `POST /api/tenant/certificates/{id}/revoke` `{reason}`.
- API (curso, `certificate:issue`): `POST …/courses/{id}/certificate/issue` `{userId, type, note?}` (inmediata), `POST …/certificate/certificates/{id}/regenerate` (mismo código y fecha), `POST …/certificate/orders` `{kind: ISSUE_QUALIFIED|REGENERATE, userIds}` y `GET …/orders/{id}` (avance). `PUT …/certificate` ahora admite `templateId`. «Mis certificados»: `GET /api/tenant/me/certificates`.
- API pública (sin sesión): `GET /api/public/certificates/{code}` y `…/{code}/pdf`; siempre `Cache-Control: no-store`; la ruta desconocida y el código desconocido dan el mismo 404.
- Errores nuevos: 409 `CERTIFICATE_ALREADY_ISSUED` (ya tiene uno vigente de ese tipo), 409 `CERTIFICATE_REVOKED`, 409 `CERTIFICATE_ENDORSEMENT_LOCKED` (no se retira el visto bueno de quien ya tiene certificado), 409 `CERTIFICATE_TEMPLATE_NAME_TAKEN`, 409 `CERTIFICATE_TEMPLATE_IN_USE`, 422 `CERTIFICATE_TEMPLATE_IMAGE_INVALID`.

**Migraciones:** `V52__certificate_issue.sql` (`-- compat: additive`): tablas `certificate_template`, `certificate` (una foto inmutable con su `snapshot` y el PDF en el almacén; el código es único en **toda la instalación**, porque la verificación pública no conoce la institución), `certificate_check` (cola de personas a revisar), `certificate_order` (órdenes en bloque) y `certificate_sweep` (hasta dónde se han barrido las tareas cerradas —por fecha de corte o, sin ella, de entrega— para encolar a quien no entregó), todas con `tenant_id … ON DELETE CASCADE`, RLS forzada y política `tenant_isolation`; `course_certificate.template_id` (`ON DELETE RESTRICT`: una plantilla en uso no se borra) y el propósito de archivo `CERTIFICATE` en `asset`. **Respaldo:** `certificate_template` y `certificate` viajan en el respaldo (con `CertificateBackupContributor`, junto a las dos de §42); `certificate_check`, `certificate_order` y `certificate_sweep` son cola y estado de trabajo y quedan fuera (`BackupFlowTest.excluded`). **`event_meeting_join` (solo las filas con `event_id`) viaja ahora en el respaldo del calendario** (Ruling 13): se cierra el límite de §42 y restaurar ya no deja la asistencia en 0. Las filas de entradas sin `event_id` (anteriores a V51) se siguen perdiendo, y nunca contaron.

`V53__certificate_retry.sql` (`-- compat: additive`, de la ronda final de correcciones): `certificate_check.retry_at` (cuándo reintentar una emisión automática que falló; nula = en la próxima pasada) y el índice `certificate_course_user_idx` sobre `certificate(course_id, user_id)` para las lecturas que cuentan también los revocados. Sin tablas nuevas; nada cambia en el respaldo. Un backend anterior ignora la columna y el índice.

**Dependencias nuevas** (`backend/pom.xml`, versiones en `<properties>`): `org.apache.pdfbox:pdfbox` **3.0.8** (Apache 2.0) y `com.google.zxing:core` **3.5.4** (Apache 2.0; no `javase`). Fuentes TTF estáticas **Noto Sans y Noto Serif** (Regular, Bold, Italic) en `backend/src/main/resources/fonts/` con `OFL.txt` (licencia SIL OFL 1.1: se pueden redistribuir incrustadas, conservando el texto de la licencia). Sin AWT en producción, sin fuentes del sistema y sin navegador: la imagen del backend solo trae `curl` y el PDF sale igual en cualquier máquina (determinista).

**Propiedades:**

| Propiedad | Por defecto | Para qué |
|---|---|---|
| `app.certificate.zone` (`CERTIFICATE_ZONE`) | `America/Guayaquil` | zona en que se calculan **todas** las fechas impresas y mostradas (emisión, inicio y fin del curso); no hay zona por institución |
| `app.certificate.process-delay` / `initial-delay` | `PT30S` / `PT45S` | cadencia del trabajo de emisión (respeta `app.scheduling.enabled`) |
| `app.certificate.checks-per-tick` | `100` | personas de la cola que se re-evalúan por pasada y por institución |
| `app.certificate.order-items-per-tick` | `50` | personas de las órdenes en bloque que avanzan por pasada |
| `app.rate-limit.certificate-verify-per-minute` | `30` | peticiones a `/api/public/certificates/*` por IP y minuto (que nadie recorra códigos) |

El almacenamiento S3 (§7) es **obligatorio** para emitir: el PDF se guarda allí. Sin almacén configurado la emisión falla y el certificado no se crea.

**Orden de despliegue conjunto con §42 (las dos entregas salen juntas; Flyway pasa de V50 a V53):**
1. Antes: `BACKUP_REMOTE` y almacén S3 listos (la emisión guarda PDF); `app.certificate.zone` solo si la plataforma no es de Ecuador; comprobar que no hay `main` etiquetado a medias. Respaldo `pre-deploy` como siempre.
2. Backend: `deploy.sh vX.Y.Z --yes`. Flyway aplica **V51, V52 y V53 en una sola arrancada**, en ese orden (V52 depende de las tablas de V51: `course_certificate`; V53, de las de V52). Las tres son `additive`, así que no hay etiqueta `breaking` (subida menor).
3. Workers (`make deploy-workers YES=1`) **después** del backend y desde el árbol limpio de la etiqueta: el frontend nuevo pide rutas (`/api/tenant/certificate-templates`, `/api/public/certificates/*`) que un backend anterior no tiene.
4. Después: humos con sesión (abajo) y avisar a las instituciones de las decisiones ★ de §42 y de esta sección.

**Comprobaciones con sesión (ninguna hecha en producción):**
- Como administrador: `/admin/certificates` → «Nueva plantilla» → «Actualizar vista previa» pinta un PDF (no un recuadro gris); guardar y marcarla por defecto.
- Como profesor: en un curso con el certificado de participación activo, «Emitir a mano» a una estudiante → aparece «Emitido XXXX-XXXX-XXXX» y el PDF se abre.
- Como estudiante: «Tu certificado» muestra «Descargar PDF»; `/profile/certificates` lista el certificado; «Copiar enlace» copia `https://<institución>/verificar/<código>`.
- Sin sesión: abrir ese enlace dice «Certificado válido»; escanear el QR del PDF lleva al mismo sitio. Revocarlo (administrador) y recargar: «Revocado el …».
- `curl -s -o /dev/null -w '%{http_code}' https://<institución>/api/public/certificates/XXXX-XXXX-XXXX/pdf` → 404 (no existe), y 31 llamadas seguidas desde una IP → 429. Va a `…/pdf`: en el host de la institución Next solo tiene esa ruta (la del JSON no existe ahí y siempre daría el 404 de Next). La página `/verificar/<código>` reenvía la IP del visitante, así que el límite es por visitante, no del frontend; al pasarlo dice «Demasiadas consultas».
- Con una institución suspendida (consola de plataforma): `/verificar/<código>` de uno de sus certificados sigue diciendo «Certificado válido» y su PDF se abre; el resto de la institución da 404. Reactivarla al terminar.
- En el CT: tras un acto de una estudiante que cumple, el certificado aparece en ≤ 30 s (el trabajo corre cada `process-delay`).

**★ Qué cambia para las personas:**
- ★ **La emisión automática solo la provoca un acto de la persona** (completar un ítem, entregar o recibir nota, entrar a una sesión, recibir el visto bueno). Lo que haga el personal (activar el certificado, marcar «obligatorio», publicar, despublicar, borrar o mover material, matricular) **no emite nada por sí solo**.
- ★ **Quien ya cumplía cuando se activó el certificado lo recibe al hacer algo en el curso** (cualquier acto suyo), sin esperar a «Emitir a todos»; quien no vuelve a entrar lo recibe con «Emitir a todos los que cumplen».
- ★ **Un certificado revocado no se reemite solo**, ni siquiera por «Emitir a todos»: solo a mano, con código nuevo. El botón «Emitir a todos los que cumplen (N)» cuenta únicamente lo que se va a emitir.
- ★ **La verificación pública sigue funcionando con la institución suspendida** (el certificado es de la persona, no de la suscripción). Muestra el nombre, el curso, el tipo, la fecha y el estado; el documento de identidad aparece solo si la plantilla lo imprime y, en la página pública, enmascarado.
- ★ **Se avisa al emitir:** campana y correo a la persona. El correo **no adjunta el PDF** (el servicio de correo no admite adjuntos): enlaza a «Mis certificados».
- ★ **Las imágenes de la plantilla (logo y firmas) solo pueden ser PNG o JPEG.** El logo del tema en SVG o WebP se sustituye en el PDF por el nombre de la institución, sin avisar al diseñador de la plantilla.
- ★ **Sin ninguna plantilla guardada existe una por defecto implícita** (clásica, con el logo del tema): una institución puede emitir sin diseñar nada.
- ★ **Un curso borrado conserva los certificados ya emitidos**, que se siguen verificando con los datos de la foto (`course_id` nulo); desaparecen de la lista del curso, no de «Mis certificados» ni de la lista de la institución.
- ★ **Las fechas del certificado son las del día impreso en el PDF** (zona `app.certificate.zone`), en la pantalla, en «Mis certificados», en la verificación y en el año y mes de «Añadir a LinkedIn»; no cambian con la zona de quien mira.
- ★ **El visto bueno no se puede retirar** a quien ya tiene certificado (409): hay que revocar antes.
- `event_meeting_join` entra en el respaldo de la institución (ver Migración). Un docente restringido a paralelos ya **no ve ni actúa sobre quien tiene a la vez matrícula de estudiante y de personal fuera de sus paralelos** (Ruling 14; cierra el límite de §42) en lista, visto bueno y emisión.

**Vuelta atrás:** V52 y V53 son aditivas y no se deshacen. Volver al backend anterior (con V52 y V53 puestas) ignora las tablas y columnas nuevas: no se emite ni se verifica nada, los certificados ya emitidos y sus PDF **quedan intactos en el almacén** y vuelven a verse al regresar la versión nueva; `course_certificate.template_id` queda sin leer. Un backend anterior a §42 tampoco entendería V51 (ver su vuelta atrás). Los Workers deben volver atrás a la vez (un frontend nuevo contra un backend anterior pediría rutas que no existen). La verificación pública y los QR ya impresos darían 404 mientras tanto: **no se debe volver atrás una vez entregados certificados a estudiantes** salvo emergencia. Los permisos `certificate:*` concedidos por V51 quedan.

**Límites conocidos:**
- **La lista de participantes no se pagina** (decisión 12): el frontend pinta todas las filas y «Emitir a todos» envía a las personas de las filas en pantalla (por tandas de 500 hacia órdenes). Con miles de estudiantes la pantalla y la lista se vuelven lentas; no está medida con más de unos cientos. `requiredLiveItems` ya no carga entidades completas. Paginar queda para después.
- **El PDF se genera dentro de la petición al emitir una persona o regenerar** (inmediato) y por el trabajo (cada 30 s) en bloque: una orden de cientos de personas tarda varias pasadas (50 por pasada). Si el almacén falla, la emisión no se crea (se borra el PDF guardado) y el trabajo reintenta con espera creciente (30 s, 1 min, 2 min… hasta una hora entre intentos): un corte de minutos u horas no le cuesta el certificado a nadie. Pasadas **24 h** desde su último acto la persona se descarta de la cola con un `ERROR` en el registro («Emisión automática abandonada…», con institución, curso y persona) y espera a su próximo acto o a «Emitir a todos».
- **Entrar a una sesión no encola la revisión si la cola falla** (el aviso se captura y registra, para no impedir la entrada): la persona recibe el certificado con su siguiente acto o con «Emitir a todos».
- **Un cambio del personal en el último tic (≤ 30 s) antes de procesar una revisión ya encolada puede completar la emisión**; no se declara al usuario, es la ventana de §4.6.
- **Una sola zona horaria para toda la plataforma** (`app.certificate.zone`): una institución de otra zona ve fechas de Ecuador hasta que exista una zona por institución.
- **El correo del aviso no lleva el PDF** (ver ★).
- **Un logo o firma ilegibles se omiten** (se registra un aviso): el certificado se emite sin ellos; se arregla subiendo otra imagen y regenerando.
- **Un JPEG truncado se incrusta** tal cual; el estilo «Banda» con 3 firmas queda ligeramente descentrado (unos 49 pt).
- **La vista previa depende del visor de PDF del navegador.** La CSP mantiene `object-src 'none'` en todo el sitio; el cambio solo para `/admin/certificates` está descrito en «Pruebas». Un navegador sin visor integrado (algunos móviles) ofrece descargar el PDF en lugar de pintarlo.
- **La verificación pública no tiene `X-Robots-Tag: noindex` en el JSON ni el PDF** (la página HTML sí se marca como no indexable).
- Quedan en el backlog (`memory/tasks/backlog.md`) los menores diferidos de las tareas y la revisión final.

**Pruebas de la rama (2026-11-12, Tarea 12):**
- **e2e completa** (`pnpm e2e --reporter=list`, Chromium de Playwright, backend de la rama en el perfil dev con Flyway V52, base Postgres desechable y MinIO local como almacén S3): **88 pasan / 3 fallan / 1 no corre** (92 en total; sin omitidas: con el almacén configurado y las credenciales de plataforma, las 10 omitidas de la entrega 1 corren). Las **3 fallas no son de certificados**: `material-video-s3`, `material-video` (Bunny) y `material-video-service` esperan el botón «Agregar a «Unidad 1»» en la portada del curso, que desde la entrega de unidades solo aparece tras «Editar contenido»; eran las pruebas que se omitían sin almacén y nunca habían corrido desde entonces (la cuarta, la segunda de `material-video-service`, no corre por ser su proyecto `teardown`). Pendiente de arreglar aparte (backlog).
- **Nuevas:** `certificates.spec.ts` (`plantilla, emisión automática, descarga, verificación pública, revocación y «Emitir a todos»`: el administrador crea la plantilla —estilo Moderno, color, firma, por defecto— y mira la vista previa; el profesor activa el certificado; la estudiante A completa lo obligatorio y, sondeando la API (tope 90 s), recibe el certificado; «Descargar PDF» devuelve un `%PDF-`; aparece en «Mis certificados»; un visitante ve «Certificado válido» en `/verificar/<código>`; el administrador revoca con motivo y la verificación dice «Revocado el …»; «Emitir a todos los que cumplen (1)» emite solo a la estudiante B, que ya cumplía y no había hecho nada, sin tocar al revocado; axe en administración, «Mis certificados», verificación y la lista del curso) y, en 320 px, `admin: certificados`, «Mis certificados», `/verificar/<código>` y `/verificar` (visitante) y el editor de plantillas con la pestaña «Emitidos».
- **Vista previa del PDF en Chromium (Ruling 8):** se comprobó en un Chromium completo (Google Chrome for Testing 1243, con visor de PDF) y **no está bloqueada por `object-src 'none'`**: el `<iframe>` `blob:` monta el visor (marco `chrome-extension://…` con el complemento del PDF) y una captura muestra la página del certificado con su QR y la barra del visor. **No hizo falta tocar la CSP** (`object-src` sigue en `'none'` en todo el sitio; solo `frame-src` lleva `blob:` en `/admin/certificates`, con su prueba de `csp`). El «headless shell» que Playwright usa por defecto **no trae visor de PDF**: allí la comprobación se anota y se omite; para correrla, `E2E_CHROMIUM` (véase `frontend/README.md`).
- Frontend: `pnpm vitest run` **4628 pruebas (393 archivos)**, `pnpm typecheck`, `pnpm lint` y `pnpm build` OK; `/tenant/courses/[id]` **322/322 KB** (264 inicial + 58 diferido), sin subir el límite en esta tarea.
Backend `./mvnw -B clean test` (Tarea 12, V52): **3793 pruebas, 0 fallos, 0 errores** (BUILD SUCCESS).

**Ronda final de correcciones (2026-11-12):** backend `./mvnw -B clean test` **3802 pruebas, 0 fallos** (con V53); frontend `pnpm vitest run` **4654 pruebas (394 archivos)**, `typecheck`, `lint` y `build` OK (`/tenant/courses/[id]` 322/322 KB). Las tres e2e de vídeo se actualizaron al flujo «Editar contenido» y `certificates.spec.ts` comprueba la verificación con la institución suspendida (con `E2E_PLATFORM_*`); **e2e completa tras la ronda: 92 pasan / 0 fallan / 0 omitidas** (backend de la rama con V53, base desechable, MinIO local y Bunny simulado con `MEDIA_BUNNY_API_BASE_URL=http://127.0.0.1:18090`). Al correrla salió un fallo real, también en producción (v2.2.0): la CSP no admitía `blob:` en `media-src` fuera de `/meet`, la sonda de códec del diálogo de subida fallaba y **toda subida de vídeo al almacén S3 quedaba bloqueada en Chromium** («códec no soportado»); arreglado (`blob:` en `media-src` solo en páginas de la institución). Tras desplegar, comprobar a mano una subida de vídeo al almacén.

## 44. Inicio de sesión con Google y Microsoft (V54)

ADR [[0114-inicio-de-sesion-con-google-y-microsoft-abierto-por-defecto]] (`memory/decisions/`) · spec `docs/superpowers/specs/2026-11-12-frente-d-inicio-de-sesion-google-microsoft-diseno.md` · plan `docs/superpowers/plans/2026-11-12-frente-d-inicio-de-sesion-google-microsoft.md` (decisiones de planificación 1–5). Backend + frontend. **Implementada y revisada en la rama `claude/platform-requirements-strategy-5d89e4`; ni empujada ni desplegada. Antes de desplegar hace falta que el dueño de la plataforma registre las dos aplicaciones (abajo) y que el usuario revise los borradores de privacidad y términos.**

**Qué es:** en la pantalla de entrada de cada institución aparecen «Entrar con Google» y «Entrar con Microsoft» (solo si la plataforma configuró el proveedor y la institución lo activó). Es **siempre híbrido**: usuario y contraseña siguen en todas las instituciones y nada de esto los apaga. La plataforma tiene **una aplicación de Google y una de Microsoft** con una **dirección de regreso central** en el dominio principal (`https://aulasvirtuales.cloud/sso/callback/{google|microsoft}`); la institución no registra nada en Google ni en Microsoft: activa el proveedor en **Administración → «Inicio de sesión»** (`/admin/sign-in`) y elige quién puede crear cuenta. El backend habla directamente con los proveedores (OIDC, código con PKCE `S256`, `state`, `nonce`, `prompt=select_account`, permisos `openid email profile`) y valida el ID token (RS256, `iss`, `aud` exacto, `exp`/`iat`, `nonce`) con `nimbus-jose-jwt`. El regreso central **no fija ninguna cookie de sesión**: devuelve a la institución un **pase de un solo uso** (60 s) atado a su navegador (cookie `av_sso`) y a su institución, y la institución lo canjea y fija las cookies de siempre. También funciona en el dominio propio verificado de la institución. Además: la persona ve y quita sus **cuentas vinculadas** en «Mi perfil» y el administrador en la ficha de la persona; y la plataforma publica **`/privacidad` y `/terminos`** (borrador, es/en) en el dominio principal, que Google y Microsoft exigen para registrar las aplicaciones.

- API (plataforma, `PLATFORM_ADMIN`): `GET`/`PUT /api/platform/settings/sso` (`{google: {clientId, clientSecret}, microsoft: {clientId, clientSecret, secretExpiresAt}}`; ausente = sin cambio; id en blanco = lo borra; **secreto en blanco = conserva el vigente**; devuelve también `redirectUris` con las direcciones que hay que registrar y `expiresSoon`) y `POST …/sso/test` `{provider}` (comprueba el descubrimiento OIDC y que los campos están completos; **no** puede probar el secreto). Claves de ajuste: `auth.google.client_id`, `auth.google.client_secret` (cifrado), `auth.microsoft.client_id`, `auth.microsoft.client_secret` (cifrado), `auth.microsoft.secret_expires_at` (`YYYY-MM-DD`). Consola: `/console/settings/sso`, que avisa **30 días antes** del vencimiento del secreto de Microsoft.
- API (institución, `tenant:settings:manage`): `GET /api/tenant/sign-in` y `PUT /api/tenant/sign-in/{google|microsoft}` `{enabled, signup: ANYONE|DOMAINS|NONE, domains}`. Errores 422 `VALIDATION` con `errors[{field|domain, reason}]` (`required`, `too_many`, `invalid`, `wildcard`, `public_mail`, `not_available`).
- API (vínculos): `GET`/`DELETE /api/auth/me/identities[/{provider}]` (la propia persona) y `GET`/`DELETE /api/tenant/users/{id}/identities[/{provider}]` (`users:manage`). Nunca devuelven el identificador del proveedor.
- API pública y de ingreso (sin sesión): `GET /api/public/auth-methods` (los métodos activos del host, para pintar la entrada), `POST /api/auth/sso/start`, `POST /api/public/sso/callback` (contexto de plataforma, sin institución) y `POST /api/auth/sso/exchange`. En el frontend: `GET /bff/sso/start/{provider}`, `GET /bff/sso/finish` y, **solo en el dominio principal**, `GET /sso/callback/{provider}` (en una institución da 404).
- Avisos de la entrada (`/login?sso_error=<código>`): `not_registered`, `suspended`, `pending`, `no_seats`, `linked_elsewhere`, `domain_not_allowed`, `cancelled`, `not_enabled`, `failed`.

**Migración:** `V54__sso.sql` (`-- compat: additive`): `user_external_identity` (vínculo cuenta–proveedor–identificador: Google `sub`, Microsoft `tid:oid`; único por (institución, proveedor, identificador) y por (institución, cuenta, proveedor); RLS forzada, política `tenant_isolation`, **entra en el respaldo** de la institución) y dos tablas **globales y temporales, sin RLS a propósito** (el regreso central llega sin institución y el flujo se busca por el hash de `state`, como `tenant_domain`): `sso_flow` (10 min) y `sso_pass` (60 s), con hashes y no valores en claro, fuera del respaldo y purgadas cada 5 minutos por `SsoPurgeJob`. La configuración por institución vive en `tenant_auth_method` (V2): `config = {"signup": "ANYONE"|"DOMAINS"|"NONE", "domains": [...]}`; ausencia de fila = proveedor apagado. Un backend anterior ignora las tablas nuevas.

**Dependencias nuevas:** `com.nimbusds:nimbus-jose-jwt` **10.9.1** declarada explícita en `backend/pom.xml` (Apache 2.0; ya llega con `spring-security-oauth2-jose`, pero el BOM de Spring Boot no la gestiona: se fija a la misma versión que trae Spring Security y se sube con Boot). No se usa `spring-security-oauth2-client`.

**Propiedades:**

| Propiedad | Por defecto | Para qué |
|---|---|---|
| `app.sso.callback-base-url` (`SSO_CALLBACK_BASE_URL`) | `https://aulasvirtuales.cloud` | origen de la dirección de regreso: `<valor>/sso/callback/{proveedor}`. Es exactamente lo que hay que registrar en Google y Microsoft |
| `app.sso.google-issuer` (`SSO_GOOGLE_ISSUER`) | `https://accounts.google.com` | emisor de Google (descubrimiento y `iss`); solo se cambia en pruebas |
| `app.sso.microsoft-authority` (`SSO_MICROSOFT_AUTHORITY`) | `https://login.microsoftonline.com` | autoridad de Microsoft **sin** `/common/v2.0` (el código la añade); solo en pruebas |
| `app.sso.return-scheme` / `app.sso.return-port` (`SSO_RETURN_SCHEME` / `SSO_RETURN_PORT`) | `https` / vacío | cómo se arma la vuelta a la institución: `<esquema>://<host>[:<puerto>]/bff/sso/finish`. **En producción no se tocan**; en desarrollo y e2e `http` y `3000` |
| `app.sso.timeout` / `flow-ttl` / `pass-ttl` | `10s` / `10m` / `60s` | tope de cada llamada al proveedor (cabeceras y cuerpo, sin seguir redirecciones, respuesta ≤ 256 KiB), vida del flujo y vida del pase |
| `app.rate-limit.sso-start-per-minute` / `sso-callback-per-minute` / `sso-exchange-per-minute` | `60` / `60` / `60` | por IP y minuto, en `/api/auth/sso/start`, `/api/public/sso/callback` y `/api/auth/sso/exchange` |

El descubrimiento OIDC y el JWKS de cada proveedor se guardan una hora en memoria. Guardar secretos exige `SETTINGS_MASTER_KEY` (ya configurada para R2, Bunny y PayPal).

**Orden de despliegue:**
1. Antes: que el usuario haya revisado los borradores de `/privacidad` y `/terminos` (ver «Límites»); registrar las aplicaciones (guía siguiente) y tener a mano id y secreto. Respaldo `pre-deploy` como siempre.
2. Backend: `deploy.sh vX.Y.Z --yes`. Flyway aplica **V54** (`additive`: subida menor, sin etiqueta `breaking`). Sin propiedades nuevas obligatorias.
3. Workers (`make deploy-workers YES=1`) **después** del backend y desde el árbol limpio de la etiqueta: el frontend nuevo pide `/api/public/auth-methods` y las rutas `/api/auth/sso/*`, y el Worker del dominio principal sirve `/sso/callback/*`, `/privacidad` y `/terminos`.
4. Después, con sesión de plataforma: `/console/settings/sso` → guardar las credenciales → «Probar» en cada proveedor → comprobaciones de abajo. Mientras no haya credenciales, **los botones no aparecen en ninguna institución** (despliegue seguro).

### 44.1 Guía del dueño de la plataforma (fuera del código)

Publica antes `/privacidad` y `/terminos` en `https://aulasvirtuales.cloud` (los pide el registro). Las direcciones de regreso son `https://aulasvirtuales.cloud/sso/callback/google` y `https://aulasvirtuales.cloud/sso/callback/microsoft` (la consola las muestra, construidas desde `app.sso.callback-base-url`).

**Google**
1. Google Cloud Console → proyecto nuevo (o uno existente de la empresa) → **Google Auth Platform**.
2. *Branding*: nombre «Aulas Virtuales», correo de soporte, logo, dominio de la aplicación `aulasvirtuales.cloud`, enlaces a `/privacidad` y `/terminos`, dominios autorizados `aulasvirtuales.cloud`.
3. *Audience*: tipo **Externo** y estado **En producción** (publicado). En «Pruebas» solo entran los usuarios de prueba y el token caduca a los 7 días.
4. *Data access*: solo los permisos básicos `openid`, `email` y `profile` (no sensibles: no exigen la verificación de seguridad pesada).
5. *Clients* → crear cliente **Aplicación web** → *URI de redireccionamiento autorizados*: `https://aulasvirtuales.cloud/sso/callback/google`. Copiar **ID de cliente** y **secreto**.
6. Pedir la **verificación de marca** (logo, nombre y enlaces) para que no aparezca el aviso de «aplicación no verificada»; con permisos básicos suele tardar días.
7. En la consola de la plataforma: Ajustes → «Inicio de sesión» → Google: id y secreto → guardar → «Probar».

**Microsoft (Entra)**
1. Microsoft Entra → *Registros de aplicaciones* → *Nuevo registro*: nombre «Aulas Virtuales»; tipos de cuenta **«Cuentas en cualquier directorio organizativo y cuentas personales de Microsoft»** (si se elige otro, las cuentas personales —Outlook, Hotmail, Live— no entran y el `tid` cambia); URI de redirección de tipo **Web**: `https://aulasvirtuales.cloud/sso/callback/microsoft`.
2. *Certificados y secretos* → secreto de cliente de **24 meses** (el máximo). Copiar el **valor** al crearlo (no se vuelve a ver) y **anotar la fecha de vencimiento**: se escribe en la consola, que avisa 30 días antes. **Un secreto vencido apaga el botón de Microsoft en todas las instituciones** (falla con «No pudimos completar el ingreso») hasta que se renueve.
3. *Configuración de token* → *Agregar notificación opcional* → tipo **ID** → **`xms_edov`** («el dueño del dominio de correo está verificado»). Sin ese claim el código usa el UPN (`preferred_username`) como correo de las cuentas de organización: sigue funcionando, pero `xms_edov` permite usar el `email` real cuando el UPN difiere.
4. *Permisos de API*: los de Microsoft Graph `openid`, `email`, `profile` (delegados; vienen por defecto).
5. *Personalización de marca*: logo, URL de privacidad y de términos (`/privacidad`, `/terminos`).
6. **Verificación de publicador:** sin ella, los usuarios de organizaciones con la política por defecto más estricta no pueden consentir y ven «necesita permiso de un administrador» aunque su informático sea quien deba aprobarla. Requiere una cuenta del **Programa de socios de Microsoft (MPN)** con identidad verificada y asociarla al registro (*Marca y propiedades → Publisher domain / Add MPN ID*). Tarda días o semanas: empezar pronto.
7. En la consola de la plataforma: Microsoft → id de aplicación (cliente), secreto, **fecha de vencimiento** → guardar → «Probar».

**Cuentas personales:** las de Microsoft tienen `tid` `9188040d-6c67-4c5b-b112-36a304b66dad`; entran como cualquier otra cuando la institución está abierta, pero **nunca cuentan como cuenta administrada de un dominio** declarado.

### 44.2 Guía corta para instituciones

- **Activar:** Administración → «Inicio de sesión» → activar Google y/o Microsoft y elegir quién puede crear cuenta. Si la institución tiene correo propio en Google Workspace o Microsoft 365, **cerrar a sus dominios cada proveedor que active**: la regla es por proveedor, así que un colegio con Workspace que cierra Google a sus dominios pero activa Microsoft con «Cualquiera» sigue abierto a cuentas personales de Microsoft creadas con el correo del colegio (declarar también el **dominio principal** de la organización: `hd` de Google es el dominio principal del Workspace, no el del correo; un alumno `@alumnos.colegio.edu.ec` llega con `hd=colegio.edu.ec`).
- **Si la organización bloquea aplicaciones externas** (la persona ve un bloqueo en la página de Google o de Microsoft, o vuelve con «Cancelaste el ingreso o tu organización aún no aprobó Aulas Virtuales»), el área de informática la aprueba una vez:
  - **Google Workspace:** Consola de administración → Seguridad → Acceso y control de datos → *Controles de la API* → *Gestionar el acceso de aplicaciones de terceros* → añadir por **ID de cliente OAuth** (el de la aplicación de Aulas Virtuales, que la plataforma le facilita) y marcarla «De confianza».
  - **Microsoft Entra:** Aplicaciones empresariales → *Permisos de usuario y de administrador* → conceder el **consentimiento de administrador** a «Aulas Virtuales» para toda la organización (o abrir la URL de consentimiento de administrador del tenant con el id de aplicación).
- Usuario y contraseña siguen funcionando mientras tanto.

**Comprobaciones con sesión (ninguna hecha en producción):**
- Consola de plataforma → Ajustes → «Inicio de sesión»: guardar credenciales; «Probar» da «correcto» en los dos; las direcciones de regreso mostradas son las del dominio principal; con un vencimiento a ≤ 30 días la consola avisa.
- **Prueba real con las aplicaciones de la plataforma** (las e2e usan un proveedor simulado y no prueban nada de lo siguiente): en la institución `testing`, activar Google (Cualquiera) → «Entrar con Google» con una cuenta Gmail **personal** → entra, crea la cuenta y vuelve a la página de donde venía; «Mi perfil» → «Cuentas vinculadas» muestra Google. Repetir con Microsoft: una cuenta de **organización** y una cuenta **personal** (Outlook/Hotmail). Cerrar sesión y volver a entrar por el mismo botón: entra sin crear otra cuenta.
- Cerrar a dominios (Solo correos de estos dominios) y entrar con una cuenta personal con otro correo: vuelve a la entrada con «solo permite entrar con cuentas de su organización». «Nadie nuevo» con una cuenta desconocida: «no está registrada».
- Quitar el vínculo desde «Mi perfil» y desde la ficha de la persona (administrador): la lista queda vacía y el siguiente ingreso con el proveedor vuelve a vincular por correo.
- En un **dominio propio** verificado de una institución: el mismo recorrido completo vuelve al dominio propio, no al subdominio.
- `curl -s -o /dev/null -w '%{http_code}' https://<institución>/sso/callback/google` → 404 (la ruta existe solo en el dominio principal); `https://aulasvirtuales.cloud/privacidad` y `/terminos` → 200.
- Si una persona queda con `av_sso` y reintenta, el nuevo intento sobrescribe la cookie: no hace falta limpiarla.

**★ Qué cambia para las personas:**
- ★ **Al activar un proveedor, el valor por defecto es «Cualquiera»:** cualquier persona con cuenta de Google o de Microsoft (también Gmail, Outlook, Hotmail) puede **crear su cuenta** en la institución al primer ingreso, sin cursos y respetando el tope de cupos del plan. Las instituciones cerradas (un colegio con su Workspace) deben cambiarlo a «Solo correos de estos dominios».
- ★ **Cerrar a dominios también cierra el ingreso de las cuentas que ya existen con otro correo:** una persona con cuenta de la institución y correo de otro dominio ya no entra por Google/Microsoft (sigue entrando con su contraseña). Y un correo del dominio declarado solo entra si la cuenta del proveedor está **administrada por la organización**: no entra una cuenta personal creada con ese correo.
- ★ **Riesgo aceptado en una institución abierta:** si alguien creó una cuenta personal de Google con un correo que ya no gestiona su dueño original (un exalumno con `maria@colegio.edu.ec`), entra a la cuenta de la institución registrada con ese correo. Por eso la pantalla recomienda cerrar a dominios a quien tenga correo propio.
- ★ **Entra con el mismo correo:** quien ya tiene cuenta (hecha a mano, por la carga masiva o por inscripción) entra y queda vinculada sin repetir nada; una cuenta con contraseña conserva las dos formas de entrar. Una cuenta nueva por proveedor **no tiene contraseña** (puede crearla con «¿Olvidaste tu contraseña?») y no recibe correo de bienvenida.
- ★ **Una cuenta suspendida no entra, una pendiente tampoco** («Completa primero tu inscripción desde el correo que te enviamos»: activarla por aquí podría saltarse el pago de la membresía) y el bloqueo por intentos de contraseña no se aplica ni se borra por este camino.
- ★ **Un vínculo por cuenta y proveedor.** Si el correo ya está vinculado a **otra** identidad del mismo proveedor, no entra: «Esta cuenta ya está vinculada a otra cuenta. Pide a tu institución que revise el vínculo.» (el administrador quita el vínculo y la persona vuelve a entrar). **Quitar el único vínculo de una cuenta sin contraseña está permitido** (Ruling 11): el siguiente ingreso con el proveedor vuelve a vincular por correo, y «¿Olvidaste tu contraseña?» crea una contraseña; el diálogo lo dice.
- ★ **Cancelar y un bloqueo de la organización se ven igual** («Cancelaste el ingreso o tu organización aún no aprobó Aulas Virtuales…»): el proveedor devuelve `access_denied` en ambos casos. La guía de 44.2 es el arreglo.
- ★ **No se sincroniza nada** (grupos, roles, matrículas, foto) ni se cierra la sesión en Google/Microsoft al salir de Aulas Virtuales; no hay inicio de sesión único en la consola de plataforma ni en el registro de instituciones.
- ★ **Páginas públicas:** `/privacidad` y `/terminos` en el dominio principal (enlazadas desde el pie del sitio y de la entrada), es/en, **borrador sin revisar**.

**Vuelta atrás:** V54 es aditiva y no se deshace. Volver al backend anterior ignora las tablas nuevas y los avisos/botones dejan de existir (el frontend nuevo contra un backend anterior deja la entrada solo con contraseña: el backend anterior responde `["local"]` en `auth-methods` —no es un fallo— y se pinta solo «Usuario y contraseña»); los Workers deben volver atrás a la vez. **La forma más rápida de apagar el inicio de sesión con proveedor sin desplegar:** quitar el id de cliente de cada proveedor en `/console/settings/sso` (id en blanco = sin configurar): los botones desaparecen en todas las instituciones en unos 30 s (caché de ajustes) y los flujos en curso vuelven a la entrada con «Este método de ingreso no está disponible.» (`not_enabled`); las cuentas, los vínculos y las contraseñas quedan intactos.
- ★ **Pero las cuentas creadas por Google o Microsoft no tienen contraseña:** tras apagar un proveedor (o volver al backend anterior) esas personas **no pueden entrar** hasta que usen «¿Olvidaste tu contraseña?» en la entrada de su institución, que les crea una. Avisar a las instituciones antes de apagarlo (o en cuanto se apague por urgencia) para que se lo digan a su gente.

**Límites conocidos:**
- **El borrador de `/privacidad` y `/terminos` no es asesoría legal y está sin revisar por el dueño.** Nombra a los proveedores de IA (Bedrock, DeepInfra, Anthropic) de forma condicional; el texto de cookies y de retención no está verificado; el correo de contacto es el marcador `[correo de contacto]`; y falta confirmar lo de pagos/PayPal y las grabaciones y asistencia de RealtimeKit. Hay que revisarlo y rellenarlo **antes de registrar las aplicaciones y de desplegar** (Google y Microsoft lo leen).
- **Cambiar el correo de una cuenta no borra sus vínculos** (spec §7): hoy **no existe** ningún camino de cambio de correo (`AppUser.setEmail` no tiene llamadores), así que no hay dónde enganchar la regla. Queda anotado en el backlog para quien añada el cambio de correo; mientras tanto el vínculo único por cuenta y proveedor protege de una reasignación.
- ~~**El ingreso con contraseña tiene 20 intentos por IP y minuto**~~ **resuelto (2026-11-16):** el tope cuenta solo los intentos fallidos por IP y minuto; los correctos no gastan cupo, así que un aula entera puede entrar a la vez tras una sola IP.
- **`av_sso` sin prefijo `__Host-`** (necesita `Path=/bff/sso`): riesgo residual aceptado (Ruling 10, corregido por Ruling 17). **No todos los hosts hermanos son nuestros Workers:** los hermanos de un **dominio propio** (`aulas.colegio.edu.ec` → `www.colegio.edu.ec`…) son de la institución, y `s3.aulasvirtuales.cloud` (dominio público de R2) sirve archivos subidos. Un host hermano que ejecute scripts puede fijar una cookie `av_sso` para el dominio padre con una ruta más larga (`Path=/bff/sso/finish`), que el navegador manda primero y gana (login CSRF: la persona acabaría dentro de la cuenta del atacante). **Es la misma exposición que ya tienen `av_at`/`av_kind`** (tampoco llevan `__Host-`): este frente no abre un hueco nuevo. El arreglo de fondo sería una cookie `__Host-` con `Path=/` y otro esquema de atadura; revisarlo si las instituciones llegan a tener HTML/JS propio o si se cierran `av_at`/`av_kind`. En el camino de error el regreso central redirige a `/login` sin pasar por `/bff/sso/finish`, así que la cookie `av_sso` queda hasta que caduca (10 min) o la sobrescribe el siguiente intento; sin pase no sirve para nada.
- **Un secreto de Microsoft vencido o un identificador mal escrito solo se ve al ingresar:** «Probar» comprueba el descubrimiento y que los campos están llenos, no el secreto.
- **Una caída de Google o Microsoft solo afecta a su botón:** cada llamada al proveedor tiene 10 s como máximo, la descarga del descubrimiento y de las claves va fuera de todo `synchronized` (con hilos virtuales en JDK 21 un bloqueo ahí dentro paraba todo el backend, también el ingreso con contraseña) y, si la renovación horaria falla, se siguen usando el último descubrimiento y las últimas claves buenas hasta 24 h. Aun así, un regreso puede tardar hasta ~30 s (descubrimiento, tokens y claves a 10 s cada uno; en el backlog).
- **Un fallo de descubrimiento al iniciar es un 422 `VALIDATION` con motivo `failed`** (un 502/503 sería más honesto); la persona ve el aviso genérico.
- **Una cuenta de Google Workspace de un dominio secundario necesita el dominio principal declarado** (`hd`); la pantalla lo dice, pero no lo comprueba.
- **La e2e usa un proveedor simulado:** la firma real, los claims reales de Google/Microsoft, la verificación de marca y el consentimiento de las organizaciones solo se prueban a mano con las comprobaciones de arriba.
- Quedan en el backlog (`memory/tasks/backlog.md`) los menores diferidos de las tareas y de la revisión final.

**Pruebas de la rama (2026-11-12, Tarea 12):**
- **e2e** (`pnpm e2e`, Chromium de Playwright, backend de la rama en el perfil dev con Flyway V54, base Postgres desechable y MinIO local, Bunny simulado y proveedor OIDC simulado en :18092 con `SSO_*` apuntando a él y `SSO_RETURN_SCHEME=http`, `SSO_RETURN_PORT=3000`): **103 pasan / 1 falla / 0 omitidas** (104 en total; baseline del frente C: 92/0). Dos corridas completas, cada una con **una prueba ajena distinta que falla bajo carga y pasa sola**: `site-home` «an image uploaded through the editor…» (axe `target-size` en `/admin/site`, 6/6 sola) y `material-video-s3` (el diálogo de subida no mostró el aviso del `.mov` a tiempo, 3/3 sola con su teardown). Ninguna toca el inicio de sesión; `sso.spec.ts` (8/8) y las 4 pruebas SSO de `mobile-reflow` pasaron en las dos
- **Nuevas:** `sso.spec.ts` (8 pruebas: cadena completa proveedor → dominio principal → institución con `SameSite=Lax` y la cookie `av_sso` borrada tras `finish`; cuenta existente que vuelve a `next`; cuenta nueva y vínculo quitado desde el perfil; «Solo dominios» con cuenta personal → `domain_not_allowed` y cuenta administrada con `hd` que entra; «Nadie nuevo» → `not_registered`; cancelación → `cancelled`; Microsoft de organización con `xms_edov` y personal; axe en la entrada con botones y en `/admin/sign-in`) y 4 pruebas en `mobile-reflow.spec.ts` a 320 px (entrada con botones y aviso, `/admin/sign-in` con dominios largos, perfil con «Cuentas vinculadas» y un correo largo, `/privacidad` y `/terminos`).
- **Hallazgo de la e2e (arreglado en `9b0e5054`, antes que esta documentación):** un correo sin puntos de corte desbordaba el perfil a 320 px (la ficha `KeyValue` y la fila de «Cuentas vinculadas»); ahora se parte.
- Frontend: `pnpm vitest run` **4741 pruebas (402 archivos)**, `typecheck`, `lint` y `build` OK (presupuesto: máximo 298 KB; `/tenant/profile` 297/300 KB, sin subir ningún límite).
- Backend `./mvnw -B clean test` tras la ronda final de arreglos (`5f48d634`, `03e9ee1c`): **3916 pruebas, 0 fallos, 0 errores, 0 omitidas**.
- **e2e completa tras la ronda final** (mismo entorno, cabeza `71c14239`): **104 pasan / 0 fallan / 0 omitidas**.

## 45. Calificador (V55)

ADR [[0115-calificador-totales-calculados-dos-metodos-y-foto-al-cerrar]] (`memory/decisions/`) · spec `docs/superpowers/specs/2026-11-12-frente-e-calificador-diseno.md` · plan `docs/superpowers/plans/2026-11-12-frente-e-entrega-1-calificador.md` (decisiones de planificación 1–5; rulings 1–44 del registro de la ejecución, con 8 y 15 revisados en la ronda final). Backend + frontend. Frente E, entrega 1. **Implementada y revisada en la rama `claude/platform-requirements-strategy-5d89e4`; ni fusionada, ni empujada, ni desplegada.** Producción está en `v2.4.0` (Flyway V54): esta entrega sube Flyway de V54 a V55.

**Qué es:** el libro de calificaciones de cada curso. Las celdas se guardan y **los totales se calculan al pedirlos** con una función pura (nunca hay totales desactualizados ni recálculos pendientes). Estructura en árbol: la raíz (el curso) con **bloques de evaluación** (trimestres, parciales; con fechas y porcentaje) o **categorías**, como mucho dos niveles; cada categoría calcula con **«Suma de puntos»** (solo ítems) o **«Porcentajes»** (ítems o categorías; deben sumar exactamente 100,00 %, validado al guardar). Ítems: las **tareas** (aparecen solas, en el bloque cuyas fechas contienen su fecha de entrega; su nota se corrige en la tarea), **manuales** (puntos sobre un máximo, se califican en la cuadrícula) y **cualitativos** (una etiqueta de una lista; no entran en ningún total). Pantallas:
- **Institución → «Calificación»** (`/admin/grading`, en Administración → Cursos; `tenant:settings:manage`): esquema (escala sobre 10 o sobre 100, nota mínima —7 o 70 por defecto—, si cada curso puede cambiarlas y equivalencias cualitativas que cubren toda la escala) y **plantilla de estructura** opcional (bloques y categorías con porcentaje, método y fechas; fija o editable por los docentes). Cada nodo guarda un identificador estable.
- **Curso → «Calificaciones»** (`/courses/{id}/grades`, enlace en la cabecera del curso y en «Gestionar»): cuadrícula con la primera columna fija, filtro por paralelo, búsqueda y páginas de 50; notas manuales con el teclado (flechas, Tab, Intro, Esc), con versión optimista (un conflicto muestra el valor vigente y deja sobrescribir); exonerar con motivo, historial por celda, publicar/ocultar, cerrar y reabrir un bloque o todo el curso con vista previa; total del curso **con lo no publicado** («Total») y **oficial** («Oficial»); exportar CSV (oficial o completo) e importar CSV de notas manuales con vista previa. Con `course:update`, pestaña **«Estructura»** (árbol con menús por nodo, reparto de porcentajes con la suma en vivo, mover, borrar, «Aplicar la plantilla de la institución», escala y nota mínima del curso si la institución lo permite).
- **Estudiante → «Mis notas»** (la misma ruta del curso, y `/profile/grades` desde el menú de usuario con todos sus cursos): la nota oficial (al día o definitiva), la mínima, si la alcanza y la equivalencia; por bloque/categoría los ítems publicados con su estado («Pendiente», «Exonerado — motivo», «Sin entrega»…), el comentario de la tarea y **cómo se compone** («Vale 33,33 % del curso»).
- **Periodos → «Cerrar un bloque»** (`/admin/periods`, en un periodo activo; `period:manage`): cierra en cada curso del periodo el bloque salido de un bloque de la plantilla (se empareja por su identificador, no por nombre) y devuelve un informe: cerrados, ya cerrados, sin ese bloque y los que no se pudieron cerrar (entregas sin calificar, porcentajes incompletos). Cada curso se cierra en su propia transacción.

- API del curso (`/api/tenant/courses/{courseId}/gradebook`): `GET` (cuadrícula, `?group=&q=&page=`), `GET /me` («Mis notas»), `PUT /cells` y `PUT /cells/exempt` (con `version`), `GET /cells/history?ref=&userId=`, `GET`/`PUT /settings` (escala y mínima del curso), `GET /structure` y sus escrituras (`POST /structure/categories`, `PUT|DELETE /structure/categories/{id}`, `PUT …/{id}/move`, `POST /structure/items`, `PUT|DELETE /structure/items/{id}`, `PUT …/items/{id}/move`, `PUT …/items/{id}/publication`, `PUT /structure/weights`, `POST /structure/template/apply`), `GET [/blocks/{id}]/close-preview`, `POST [/blocks/{id}]/close` y `…/reopen` (con motivo), `GET /export.csv?view=official|full&group=`, `POST /import/preview` y `POST /import` (`text/csv`; también `application/vnd.ms-excel` y `application/octet-stream`).
- API de la institución: `GET`/`PUT /api/tenant/grading/scheme`, `GET`/`PUT /api/tenant/grading/template` (leer la plantilla también con `period:manage`), `POST /api/tenant/grading/periods/{periodId}/close-block` `{templateBlockId}`; del estudiante, `GET /api/tenant/me/grades`. `CourseAccess` lleva `canGrade` y `canViewAllGrades`.
- Errores nuevos: 409 `GRADEBOOK_CONFLICT` (versión de celda o de categoría vieja; trae el valor vigente), 409 `GRADEBOOK_BLOCK_CLOSED`, 409 `GRADEBOOK_BLOCK_OPEN`, 409 `GRADEBOOK_UNGRADED_SUBMISSIONS` (con la lista), 409 `GRADEBOOK_WEIGHTS_INCOMPLETE`, 409 `GRADEBOOK_TEMPLATE_LOCKED`, 409 `GRADEBOOK_TEMPLATE_NOT_APPLICABLE`, 409 `GRADEBOOK_CATEGORY_IN_USE`, 409 `GRADEBOOK_OVERRIDE_FORBIDDEN`; toda escritura en un curso de un periodo cerrado da 409 `COURSE_READ_ONLY`; las validaciones, 422 `VALIDATION` con `errors[{field, reason, …}]`; el CSV, 422 `IMPORT_FILE_INVALID` con su motivo (2 MiB, 5000 filas, UTF-8, columna de persona).

**Migración:** `V55__gradebook.sql` (`-- compat: additive`): `gradebook_category` (raíz, bloques y categorías; método, porcentaje, fechas, estado, versión, identificador del bloque de la plantilla, escala y mínima propias en la raíz), `gradebook_item` (tarea con fila solo si se movió o se cerró su bloque, manual, cualitativo; publicado), `gradebook_cell` (manuales, cualitativas y exoneraciones de cualquier ítem, con versión), `gradebook_cell_history` (solo crece: antes, después, motivo, origen `GRID|IMPORT|CLOSE|REOPEN|EXEMPT|ACTIVITY|SYSTEM`), `gradebook_snapshot` (la foto de un bloque o del curso al cerrar, por persona) y `gradebook_template` (una por institución); todas con `tenant_id … ON DELETE CASCADE`, RLS forzada y política `tenant_isolation`. **Las seis viajan en el respaldo de la institución** (`GradebookBackupContributor`). El esquema de la institución vive en `tenant.settings` (sección `grading`), como las políticas de contraseña: no es una tabla. La nota de las tareas sigue en `assignment_submission` (el libro la lee, no la copia). Concede la capacidad nueva a las instituciones existentes con el bloque `DO $$` de V46/V49/V51:

| Capacidad | Riesgo | Quién la recibe | Para qué |
|---|---|---|---|
| `grades:viewall` | 2 | administrador (`MANAGER`) | ver (y exportar, también completo) el libro de cualquier curso sin calificar: dirección académica, coordinación |

Lo demás usa capacidades que ya existen: **calificar** (celdas, exonerar, importar, exportar) = `assignment:grade` limitado a los paralelos que ve (`CourseGroups`; «Profesor» y «Profesor sin edición»); **estructura, publicar, cerrar y reabrir** = `course:update`; **esquema y plantilla** = `tenant:settings:manage`; **cerrar un bloque en todo un periodo** = `period:manage`. Las instituciones nuevas reciben `grades:viewall` por `DefaultRoles`. Un rol personalizado no recibe nada: hay que concederlo a mano.

**Propiedades:** ninguna nueva. La colocación de las tareas por su fecha usa `app.certificate.zone` (`CERTIFICATE_ZONE`, `America/Guayaquil`): una tarea que vence a las 23:00 de Ecuador cae en el día de Ecuador, no en el siguiente de UTC.

**★ Qué cambia para las personas:**
- ★ **La nota de los certificados de aprobación sale del libro y, con el libro por defecto, incluye todas las tareas del curso**, no solo las marcadas «Obligatorio para el certificado». Un curso que nunca tocó su libro se calcula como la raíz con «Suma de puntos» sobre todas sus tareas publicadas (las que aún no ven los estudiantes —borrador o programadas— no cuentan en la nota oficial), **aunque la institución guarde después una plantilla** (ver ★ «La plantilla…»). Si hay tareas no obligatorias calificadas, **el porcentaje de la columna «Nota» de «Certificados» cambia al desplegar** (sube o baja). La nota mínima del certificado sigue siendo su ajuste; cuando aún no hay configuración, se propone la mínima del curso (7/10 → 70 %). La marca «obligatorio» sigue decidiendo la participación y qué tareas deben estar resueltas.
- ★ **Una tarea sin fecha y no obligatoria deja la nota «al día», no definitiva, en los cursos con certificado de aprobación:** una tarea sin fecha de entrega ni de corte nunca se cierra, así que quien no la entregó la tiene pendiente para siempre. **Personas que hoy figuran «Cumple» en la aprobación pueden pasar a «En curso» tras desplegar**, hasta que entreguen esa tarea, se las exonere en el libro o la tarea reciba una fecha. (Antes no contaba por no ser obligatoria; las obligatorias sin fecha ya se comportaban así.) Consulta para saber a quién afecta, abajo en «Orden». Avisar a esas instituciones.
- ★ **Las notas manuales y cualitativas nacen ocultas:** el estudiante no las ve, ni la nota oficial las cuenta, hasta que el docente las publica (el ojo de la columna o «Publicar» en la estructura). Las tareas siempre están publicadas: el estudiante ve su nota al calificarse, como hoy.
- ★ **La nota oficial es la que ve el estudiante** (solo lo publicado); es la de «Mis notas», la de los certificados y la de la exportación «Notas oficiales». La cuadrícula del docente muestra además el total con lo no publicado.
- ★ **Cerrar un bloque (o las notas del curso) guarda una foto que manda desde entonces** en la cuadrícula, «Mis notas», los certificados y la exportación: lo pendiente cuenta 0 (manuales vacías y tareas sin entrega, también las que no tienen fecha) y la vista previa lo lista antes de confirmar. **No se puede cerrar con entregas sin calificar** (se listan). Si alguien califica o devuelve una tarea del bloque después del cierre, la celda sale marcada «Cambió después del cierre» y el cambio **no entra** hasta reabrir (con motivo) y volver a cerrar. Una tarea cuya fecha cae después en un bloque ya cerrado sale marcada «No cuenta hasta reabrir el bloque». Cerrar el curso cierra la raíz; un bloque no se reabre con el curso cerrado.
- ★ **Con las notas del curso cerradas, una tarea obligatoria que la foto del curso dejó «Sin entrega» cuenta como resuelta para la aprobación** (Ruling 43), aunque en la tarea siga abierta (p. ej. sin fecha): el cierre del curso es definitivo. Cerrar solo un bloque no la resuelve (Ruling 34) y reabrir el curso devuelve la regla de la tarea. Para la participación sigue pendiente.
- ★ **Quien se matricula después de cerrarse un bloque no tiene foto de él:** ese bloque se le calcula en vivo (Ruling 44) y sus celdas allí se pueden calificar por la importación de CSV (o la API); **la cuadrícula aún bloquea toda la categoría cerrada**, así que desde la pantalla no se editan ni se exoneran (ver «Límites conocidos»); a quien tiene foto le sigue respondiendo «bloque cerrado». Al reabrir y volver a cerrar (o al cerrar el curso) entra en la foto.
- ★ **Regenerar un certificado ya emitido conserva la nota con la que se emitió** (la de su foto); solo una emisión nueva usa la nota oficial del momento. Uno emitido con la nota oculta en la plantilla se regenera sin nota.
- ★ **El CSV exportado usa «;» y la coma decimal** («8,50», entre comillas), con BOM UTF-8, para que Excel en español lo abra en columnas. La importación acepta «;» o «,» y decimales con coma o punto; **una celda vacía no cambia nada** (importar nunca borra una nota), solo escribe lo que cambia, ignora las columnas de tareas y de totales (las avisa) y salta entera la fila con un problema; el archivo que exporta la cuadrícula se reimporta sin errores (también con bloques cerrados, si no se tocan sus valores). La importación no usa las versiones de las celdas: la última escritura gana. **«Notas oficiales» dentro de un bloque cerrado lista las columnas que veían los estudiantes al cerrar**, como «Mis notas» (Ruling 29): una tarea en borrador al cerrar no aparece aunque se publique después, y una que se oculta después sigue con el valor de la foto.
- ★ **La plantilla de la institución solo llega sola a los cursos creados después de guardarla** (en el mismo alta del curso; Ruling 8 revisado). **Guardar o cambiar la plantilla no toca ningún curso que ya existía**, haya abierto o no su libro: el que nunca lo abrió sigue con la raíz «Suma de puntos» sobre todas sus tareas (spec §5), así que su nota y la de sus certificados no cambian; al abrirlo por primera vez se crea esa raíz (también en un periodo cerrado: es una escritura interna que no cambia notas). Para usar la plantilla en un curso existente, el docente pulsa «Aplicar la plantilla de la institución» en «Estructura» (solo si su libro no tiene ítems manuales, notas ni bloques cerrados). Por eso «Cerrar un bloque» de un periodo informa como «sin ese bloque» a los cursos anteriores a la plantilla que no la aplicaron.
- ★ **Una plantilla no admite un bloque o categoría con «Porcentajes» sin categorías dentro** (422 `percent_without_children`; la pantalla lo avisa antes de guardar): las tareas que cayeran en él quedarían al 0 % sin aviso y el bloque entero «sin nota».
- ★ **Un docente restringido a sus paralelos solo ve y califica a esas personas** (también al exportar e importar). La cuadrícula lista a los estudiantes con matrícula vigente, suspendida o vencida (marcada).
- ★ **Exonerar exige motivo** (1–500 caracteres; queda en el historial) y una celda exonerada no cuenta en los totales; para los certificados cuenta como resuelta (aprobación) y completada (participación).
- ★ **Un ítem nuevo bajo «Porcentajes» entra con 0 % («sin porcentaje»)** y no cuenta hasta asignarle su parte; los porcentajes de los hijos deben sumar exactamente 100,00 % al guardar (mover o borrar un hijo con porcentaje pide el reparto nuevo).
- ★ **Un curso que cambia de escala pierde las equivalencias de la institución** (están definidas en la otra escala) y el cambio solo vale mientras la institución lo permita.
- Recibir una nota (tarea calificada o devuelta, celda manual, exoneración) encola la revisión del certificado de esa persona; las acciones del personal sobre todo el curso (publicar, cerrar, cambiar la estructura) **no emiten nada solas** (ADR-0113): quien ya cumple queda en «Cumple» para «Emitir a todos».

**Orden:**
1. Antes, en producción y **con un rol `SUPERUSER` o con `BYPASSRLS`**: el dueño del esquema (`aulas`) **no basta**, porque `course_certificate` tiene `FORCE ROW LEVEL SECURITY` y el dueño también queda sujeto a la política. Comprobar primero el rol con `SELECT rolsuper, rolbypassrls FROM pg_roles WHERE rolname = current_user;` (al menos uno en `true`; si no, **0 filas no significa nada**). Qué cursos con aprobación activa tienen tareas no obligatorias sin fecha (★ segunda) y cuántas tareas no obligatorias calificadas hay (★ primera), para avisar a sus instituciones. La consulta cruza todas las instituciones a propósito; **con el rol de la aplicación, o con un dueño sin `BYPASSRLS`, la RLS forzada sin `app.tenant_id` devuelve 0 filas** y parecería que no hay nadie afectado. Después de comprobar el rol, una comprobación de que se ve todo (debe dar más de 0 si hay algún certificado configurado; un 0 con un rol sin esa propiedad no prueba nada):
   ```sql
   SELECT count(*) FROM course_certificate;
   ```
   Y la consulta (solo lectura):
   ```sql
   SELECT t.slug, c.short_name,
          count(*) FILTER (WHERE a.due_at IS NULL AND a.cutoff_at IS NULL) AS no_obligatorias_sin_fecha,
          count(*) AS no_obligatorias
   FROM course_certificate cc
   JOIN course c ON c.id = cc.course_id
   JOIN tenant t ON t.id = cc.tenant_id
   JOIN course_item ci ON ci.course_id = cc.course_id AND ci.kind = 'ASSIGNMENT' AND NOT ci.required_for_certificate
   JOIN assignment_activity a ON a.item_id = ci.id
   WHERE cc.approval_enabled
   GROUP BY t.slug, c.short_name ORDER BY 1, 2;
   ```
   (aproximada: cuenta tareas en borrador y no mira quién entregó). Respaldo `pre-deploy` como siempre.
2. Backend: `deploy.sh vX.Y.Z --yes`. Flyway aplica **V55** (`additive`: subida menor, sin etiqueta `breaking`). Sin propiedades nuevas.
3. Workers (`make deploy-workers YES=1`) **después** del backend y desde el árbol limpio de la etiqueta: el frontend nuevo pide `/api/tenant/courses/{id}/gradebook/*` y `/api/tenant/grading/*`, que un backend anterior no tiene.
4. Después: comprobaciones con sesión (abajo) y avisar a las instituciones de las decisiones ★, en especial las dos primeras a las que salgan en la consulta del paso 1.

**Comprobaciones con sesión (ninguna hecha en producción):**
1. Administrador → «Calificación»: escala «Sobre 10», nota mínima 7, dos equivalencias (0–6,99 y 7–10) → «Esquema guardado.»; plantilla con tres bloques «Trimestre 1/2/3» al 33,33 + 33,33 + 33,34 con fechas sin cruzarse → «Plantilla guardada.» y cada bloque muestra «Identificador …».
2. Profesor, en un curso existente con una tarea con fecha dentro del Trimestre 1: cabecera → «Calificaciones» → «Estructura» → «Aplicar la plantilla de la institución»: aparecen los tres trimestres y la tarea dentro del primero. Añadir un ítem manual (sale «Oculto para estudiantes»).
3. Cuadrícula: escribir una nota manual con el teclado (Intro guarda; un valor por encima del máximo da «La nota máxima es …»), publicarla con el ojo, exonerar una celda con motivo (sin motivo no deja) y abrir su «Historial». El total «Oficial» no cambia por una manual oculta y el «Total» sí.
4. Estudiante: «Mis notas» en la cabecera del curso y en el menú de usuario: ve la tarea y lo publicado, no lo oculto; la nota coincide con «Oficial» del docente.
5. «Cerrar «Trimestre 1»»: la vista previa dice cuántas notas guarda y lista «Contarán 0 al cerrar»; con una entrega sin calificar, el botón no deja y la lista la nombra. Tras cerrar, calificar una tarea del bloque en su pantalla: la celda sale con el icono «Cambió después del cierre» y el total no cambia; «Reabrir» exige motivo.
6. «Exportar CSV» → «Notas oficiales» y «Libro completo»: abrir en Excel en español (columnas separadas, decimales con coma). «Importar CSV» con el completo y una nota cambiada en una columna manual de un bloque abierto: la vista previa dice «… 1 con cambios (1 notas)» y avisa de las columnas de tareas y totales; «Importar» la aplica.
7. «Certificados» de un curso con aprobación: la columna «Nota» coincide con la nota oficial del libro (no con la de antes si había tareas no obligatorias). En un curso de la consulta del paso 1 con tareas sin fecha, revisar quién pasó a «En curso».
8. Periodos → un periodo activo con cursos de la plantilla → «Cerrar un bloque» → «Trimestre 1»: el informe nombra los cursos cerrados y los que no se pudieron (con su motivo).
9. «Profesor sin edición» asignado a un paralelo: ve y califica solo a los suyos; no ve «Estructura» ni puede publicar o cerrar. Un curso de un periodo cerrado: la cuadrícula se lee y no deja escribir.

**Vuelta atrás (`rollback.sh`):** V55 es aditiva, así que `rollback.sh` no se niega y el backend anterior arranca contra V55 ignorando las tablas nuevas. **La sección `grading` de `tenant.settings` no se ignora: el backend anterior la rechaza.** Su `validateSettings` solo admite `password` y `lockout`, y el formulario «Ajustes» de la institución devuelve los ajustes que leyó: una institución que guardó su esquema de calificación recibe 422 `VALIDATION` al guardar cualquier cambio de «Ajustes» (nombre, idiomas, contraseñas) mientras dure la vuelta atrás. Dos salidas: aceptarlo (avisar a esas instituciones de que no cambien «Ajustes» hasta que vuelva la versión nueva) o, antes de `rollback.sh`, apartar la sección y quitarla. **Esto es una escritura: solo como dueño del esquema** (salta la RLS y toca todas las instituciones a la vez), **con la aplicación parada** (`app` y `platform-app`, para que nadie guarde «Ajustes» entre el apartado y la quita), dentro de una transacción y **después** de un respaldo a mano (`backup.sh manual`):
   ```sql
   -- ESCRITURA, solo dueño del esquema, con la aplicación parada y tras `backup.sh manual`. Aparta el esquema de calificación de cada institución y lo quita de tenant.settings.
   BEGIN;
   CREATE TABLE rollback_v55_grading AS
     SELECT id AS tenant_id, settings -> 'grading' AS grading, now() AS saved_at FROM tenant WHERE settings ? 'grading';
   UPDATE tenant SET settings = settings - 'grading' WHERE settings ? 'grading';
   SELECT count(*) FROM rollback_v55_grading;   -- tantas como instituciones con esquema guardado
   COMMIT;
   ```
   Al volver a desplegar la versión nueva, **antes** de abrirla a las instituciones (también escritura, dueño del esquema):
   ```sql
   BEGIN;
   -- Instituciones cuya copia apartada se salta porque ya volvieron a guardar un esquema (debe ser 0, o decidir caso a caso):
   SELECT count(*) AS omitidas_ya_con_esquema
     FROM rollback_v55_grading r JOIN tenant t ON t.id = r.tenant_id WHERE t.settings ? 'grading';
   UPDATE tenant t SET settings = t.settings || jsonb_build_object('grading', r.grading)
     FROM rollback_v55_grading r WHERE r.tenant_id = t.id AND NOT (t.settings ? 'grading');
   -- Si el recuento de arriba no es 0, no borrar la tabla todavía: hacer ROLLBACK y revisar esas instituciones.
   DROP TABLE rollback_v55_grading;
   COMMIT;
   ```
   Sin la sección, el backend nuevo usa la escala por defecto (sobre 10, mínima 7) hasta que se restaure. Se pierde de vista, no de base: estructura, notas manuales, exoneraciones, historial, fotos de cierre y plantilla quedan guardados y reaparecen al volver la versión nueva. Mientras tanto **los certificados vuelven a calcular la nota a la manera de §42** (solo tareas obligatorias, sin notas manuales ni exoneraciones ni fotos de cierre), así que la columna «Nota» y el estado de aprobación pueden cambiar durante la vuelta atrás; lo ya emitido no cambia (es una foto). Las notas de las tareas no se tocan (siguen en `assignment_submission`). Los Workers también deben volver atrás (un frontend nuevo contra un backend anterior pediría rutas que no existen). `grades:viewall` queda en `capability` y `role_capability`, inerte.

**Límites conocidos:**
- **Sin examen supletorio/remedial, sin importar el libro desde una copia de Moodle, sin XLSX nativo ni libretas en PDF, y solo dos métodos** (sin mediana, media simple, «descartar las más bajas», fórmulas ni crédito extra); no se sobrescribe un total a mano ni, en el libro, la nota de una tarea. En el [[backlog]].
- **Los totales se calculan en memoria al pedirlos:** la cuadrícula pagina de 50 en 50 y la exportación recorre el curso entero; no está medido con miles de estudiantes (sí hay una prueba que cuenta las consultas de la cuadrícula y de `/me/grades`: `GradebookQueryCountTest`). «Emitir a todos» y la regeneración en bloque leen el libro una vez por persona (constante por llamada; agrupar por curso si hace falta).
- **La importación gana sobre una edición de la cuadrícula hecha después de su vista previa** (no usa versiones; Ruling 32) y una primera escritura simultánea desde la cuadrícula aborta la importación entera con 409 (se repite).
- **Una celda vaciada se conserva como fila vacía** para que su versión siga creciendo (Ruling 21): las filas vacías se acumulan (una por celda vaciada).
- ~~El historial de un ítem borrado ya no se abre~~ — desde 2026-11-16 el diálogo dice que el ítem ya no está en el libro.
- ~~Activar la aprobación exige una tarea obligatoria~~ — desde 2026-11-16 basta con que el libro tenga algo que cuente para la nota (`CERTIFICATE_NO_GRADED_ITEMS` solo si no hay nada).
- **La cuadrícula aún bloquea toda la categoría cerrada**, también las celdas de quien se matriculó después del cierre y no tiene foto: para ellas solo sirve la importación de CSV (o la API); editar y exonerar desde la pantalla esperan a reabrir el bloque.
- **Una sola zona horaria para toda la plataforma** (`app.certificate.zone`) al colocar tareas por fecha.
- **Si la institución cambia de escala y un curso solo había fijado su nota mínima**, una mínima que queda por encima de la escala nueva (un 60 guardado con «sobre 100» cuando la institución pasa a «sobre 10») **deja de regir y rige la de la institución**; no se recorta. El ajuste guardado se sigue viendo en «Escala y nota mínima del curso» para que el docente lo corrija.
- Quedan en el [[backlog]] los menores diferidos de las tareas (`.superpowers/sdd/2026-11-12-frente-e-entrega-1-calificador/progress.md`, líneas «minor (deferred)»).

**Pruebas de la rama (2026-11-13, Tarea 14):**
- **e2e completa** (Chromium de Playwright, backend de la rama en el perfil dev con Flyway V55, base Postgres desechable en :55432, MinIO local como almacén y credenciales de plataforma): proyecto `chromium` **48 pasan / 0 fallan / 0 omitidas** (incluye el `teardown` `material-video-service`) y proyecto `mobile` **61 pasan / 0 fallan / 0 omitidas**.
- **Nuevas:** `gradebook.spec.ts` (todo el flujo por la interfaz: esquema sobre 10 con dos equivalencias y plantilla de tres trimestres; el profesor aplica la plantilla a un curso que ya tenía libro; dos notas manuales en el Trimestre 1 y una en el 2; la tarea se califica en su pantalla y las manuales con el teclado; publicar; exonerar con motivo; «Mis notas» de la estudiante sin lo oculto —8,50 oficial frente a 6,33 con lo oculto—; cerrar el Trimestre 1 con la vista previa de los 0; la tarea calificada después sale marcada y la foto sigue mandando; exportar oficial y completo —BOM, «;», «8,50»— e importar el completo con vista previa y aplicar; el certificado de aprobación muestra la nota oficial, 85 % y 30 %, no el 80 % del cálculo anterior; axe en cada pantalla) y, a 320 px, la cuadrícula y la estructura (profesor), «Mis notas» del curso y `/profile/grades` (estudiante) y «Calificación» (administrador).
- **Hallazgo de la e2e (arreglado en `46be53bc`, antes que esta documentación):** a 320 px la cuadrícula ensanchaba la página (textos `sr-only` de las celdas fuera del contenedor con desplazamiento, que no era `relative`: 1164 px), «Mis notas» (insignia de la equivalencia sin partir: 349 px) y «Calificación» (botón «Añadir categoría en {bloque}» con un nombre largo: 542 px).
- Frontend: `pnpm vitest run` **4920 pruebas (425 archivos)**, `typecheck`, `lint` y `build` OK (presupuesto OK, sin subir ningún límite): `/tenant/courses/[id]/grades` 285 KB (227 + 58), `/tenant/admin/grading` 246 KB, `/tenant/profile/grades` 242 KB, `/tenant/courses/[id]` 321/322 KB.
- Backend `./mvnw -B clean test`: lo corre el coordinador tras la Tarea 14 (necesita el backend de la e2e parado).

## 46. Cuestionarios (V56)

ADR [[0116-cuestionarios-foto-por-intento-y-puerto-comun-de-actividades]] (`memory/decisions/`) · spec `docs/superpowers/specs/2026-11-13-frente-e-entrega-2-cuestionarios-diseno.md` · plan `docs/superpowers/plans/2026-11-13-frente-e-entrega-2-cuestionarios.md` (decisiones de planificación 1–7; rulings del registro `docs/superpowers/plans/2026-11-13-frente-e-entrega-2-cuestionarios-decisiones.md`). Backend + frontend. Frente E, entrega 2. **Implementada y revisada en la rama `claude/platform-requirements-strategy-5d89e4`; ni fusionada, ni empujada, ni desplegada.** Producción está en `v2.5.0` (Flyway V55): esta entrega sube Flyway de V55 a V56.

**Qué es:** cuestionarios con banco de preguntas, al estilo de Moodle. El cuestionario es un ítem `QUIZ` del material (en el apartado «Evaluación de la unidad» por defecto) con tablas propias; su nota entra al calificador por un **puerto común de actividades** (módulo nuevo `grading`, solo API), el mismo que ahora usa la tarea, así que ni `gradebook` ni `certificate` dependen de `assignment` ni de `quiz` para las notas. Pantallas:
- **Curso → «Banco de preguntas»** (`/courses/{id}/questions`; `course:update`): categorías de un nivel («General» nace sola), búsqueda y filtro por tipo, crear (ocho tipos —opción única, opción múltiple, verdadero o falso, respuesta corta, numérica, emparejar, ordenar y ensayo— más «Descripción», texto sin respuesta), **importar Moodle XML o GIFT** (≤ 10 MiB y ≤ 2000 preguntas; vista previa por tipo, categorías que se crean, omitidas con su motivo y «simplificadas»; nada se escribe hasta confirmar, y la vista previa vale 15 minutos) y copiar desde otro curso que se administre.
- **Editor del curso → «Agregar» → «Cuestionario»**, y **«Configurar»** en la fila (o el aula, para el personal): pestañas «Configuración» (apertura, cierre, límite de tiempo, intentos, método de la nota, nota máxima, clave, páginas, barajar y qué ve el estudiante), «Preguntas» (del banco, al azar de una categoría o nuevas; puntos por pregunta; saltos de página; se bloquea con el primer intento real) y «Resultados» (intentos con filtro por estado y paralelo, ver un intento, «Calificar ensayos», «Acierto por pregunta» con «Calificar» y «Recalificar» por pregunta, CSV y **excepciones por estudiante**); «Vista previa» (no cuenta y se borra a las 24 h).
- **Estudiante → el cuestionario en el aula** (datos, «Comenzar» con el aviso del tiempo, «Continuar», sus intentos y revisiones) y **la pantalla del intento** (`/courses/{id}/quizzes/{itemId}/attempt/{attemptId}`): contador con la hora del servidor, autoguardado (800 ms), panel de preguntas con «Marcar para revisar», «Terminar intento» con resumen, y la revisión que permita la configuración.
- **Calificador:** cada cuestionario es una columna «Cuestionario» junto a las tareas, colocada por su fecha de cierre; con «Nota solo después del cierre», sale **«Oculta hasta el cierre»**. «Mis notas» la enlaza al aula. **Calendario:** el cierre de un cuestionario es un vencimiento de tipo `QUIZ`.

- API del banco (`/api/tenant/courses/{courseId}/question-bank`): `GET|POST /categories`, `PATCH|DELETE /categories/{id}`, `GET|POST /questions` (`?category=&type=&q=&cursor=`), `GET|PUT|DELETE /questions/{id}` (`PUT ?asNew=true` guarda como pregunta nueva; `DELETE` archiva si un cuestionario la usa), `POST /images` y `POST /images/{assetId}/complete`, `GET /copy-sources`, `POST /copy`, `POST /import/preview` (`multipart/form-data`, campo `file`) y `POST /import/confirm` `{token, targetCategoryId}`.
- API del cuestionario (`/api/tenant/courses/{courseId}/quizzes`): `POST /sections/{sectionId}` (crea en borrador), `GET|PATCH /{itemId}` (solo personal; lleva la clave), `GET|PUT /{itemId}/structure`, `GET|PUT|DELETE /{itemId}/overrides[/{userId}]`; del estudiante, `GET /{itemId}/me` (también envía un intento vencido), `POST /{itemId}/attempts` (empieza o retoma), `GET /{itemId}/attempts/{id}`, `PUT …/answers/{position}` `{response, seq}`, `PUT …/flags/{position}`, `POST …/submit` (idempotente); del personal, `POST /{itemId}/preview` y `/{itemId}/results/…` (`attempts`, `attempts/{id}`, `to-grade[?questionId=]`, `PUT attempts/{id}/questions/{position}/grade`, `stats`, `export.csv?group=`, `POST regrade/preview` y `POST regrade` `{questionId}`).
- Errores nuevos: 409 `QUIZ_NOT_OPEN`, 409 `QUIZ_NO_ATTEMPTS_LEFT`, 403 `QUIZ_PASSWORD`, 409 `QUIZ_ATTEMPT_CLOSED`, 409 `QUIZ_STALE_ANSWER` (con la respuesta y el `seq` vigentes), 409 `QUIZ_STRUCTURE_LOCKED`, 409 `QUIZ_NOT_ENOUGH_QUESTIONS`, 409 `QUIZ_REGRADE_INCOMPATIBLE` (`typeChanged` u `optionsChanged`) y, en el calificador, 409 `GRADEBOOK_OPEN_ACTIVITIES` (cerrar un bloque con actividades abiertas; trae la lista). Validación: 422 `VALIDATION` con `errors[{field, reason}]`; archivo de importación: 422 `IMPORT_FILE_INVALID` con su motivo; vista previa de importación vencida: 409 `CONFLICT` `reason=expired`.

**Migración:** `V56__quiz.sql` (`-- compat: additive`): `course_item.kind` admite `QUIZ` y `asset.purpose` admite `QUIZ_IMAGE` (restricciones reemplazadas); tablas nuevas `quiz_question_category`, `quiz_question`, `quiz_import` (vistas previas pendientes, 15 minutos), `quiz_activity` (1:1 con el ítem), `quiz_slot`, `quiz_override`, `quiz_attempt`, `quiz_attempt_question` (la foto de cada pregunta del intento, con su clave) y `quiz_grade_history` (solo crece); todas con `tenant_id … ON DELETE CASCADE`, RLS forzada y política `tenant_isolation`. **Ocho viajan en el respaldo de la institución** (`QuizBackupContributor`; `quiz_import` no, es temporal); las imágenes de las preguntas son archivos `QUIZ_IMAGE` (cuentan en la cuota de archivos). Sin capacidades nuevas: banco, cuestionario, excepciones y recalificar = `course:update`; informe, calificar y CSV = `assignment:grade` limitado a los paralelos que ve (una persona no visible da 404); rendir = matrícula de estudiante activa sin `course:update` ni `assignment:grade`. Toda escritura en un curso de un periodo cerrado da 409 `COURSE_READ_ONLY`, **salvo la tarea periódica, que envía igual los intentos en curso**.

**Propiedades:** `app.quiz.tick` (`PT1M`: envío de los intentos vencidos y de los de cursos de solo lectura, recordatorio 24 h antes del cierre, borrado de vistas previas de más de 24 h y de importaciones vencidas), `app.quiz.initial-delay` (`PT1M`), `app.quiz.cleanup-delay` (`PT24H`: imágenes `QUIZ_IMAGE` que ninguna pregunta usa tras 24 h) y `app.quiz.cleanup-initial-delay` (`PT10M`); todas respetan `app.scheduling.enabled`. `server.tomcat.max-swallow-size: 12MB` para que un archivo de más de 10 MiB reciba el 422 y no un corte de conexión. Una variable opcional nueva en el `.env`, `APP_RATE_LIMIT_QUIZ_ATTEMPT_START_PER_MINUTE` (por defecto 2000; ver ★); los demás valores por defecto son los de producción.

**★ Qué cambia para las personas:**
- ★ **No se puede cerrar un bloque (trimestre) mientras un cuestionario siga abierto para alguien**, también por una excepción con cierre posterior, **ni con ensayos por calificar**: la vista previa del cierre lista «Actividades todavía abiertas» con su fecha y el botón no deja. Una excepción de alguien que ya no está matriculado también bloquea (quitarla en «Resultados»).
- ★ **Editar una pregunta a mitad de examen solo afecta a los intentos que empiecen después:** cada intento guarda la foto de sus preguntas al empezar, así que en el mismo examen pueden convivir dos versiones. El editor avisa «Esta pregunta ya tiene intentos» y ofrece «Guardar como pregunta nueva». Para cambiar intentos ya enviados está «Recalificar» (con vista previa); **no toca los intentos en curso ni las respuestas calificadas a mano**, y se niega si la pregunta cambió de tipo o de opciones.
- ★ **«Nota solo después del cierre» oculta la columna entera hasta el cierre general del cuestionario** (necesita fecha de cierre): el estudiante no ve su nota, «Mis notas» no la muestra y **la nota oficial queda «no definitiva» hasta ese cierre**, así que **ningún certificado de aprobación se emite antes**. Al llegar el cierre aparece sola, sin que nadie haga nada. Mientras está oculta, calificar un ensayo no avisa al estudiante.
- ★ **Las respuestas de un intento se guardan también en el navegador (`localStorage`) mientras no hay conexión** y se envían al volver. **Se borran al cerrar sesión, al abrir un intento que ya no está en curso y a las 24 h** (en una computadora compartida no quedan a la vista de la siguiente persona); entrar de nuevo no las borra, para que una sesión caída a mitad de examen no pierda nada. Si el intento venció mientras tanto, lo que no llegó al servidor se descarta y la pantalla lo explica.
- ★ **El tiempo lo controla el servidor:** el contador usa la hora del servidor (un reloj del dispositivo adelantado no cambia nada) y al llegar a 0 el intento se envía solo con lo guardado, aunque el estudiante haya cerrado la ventana (la tarea periódica lo envía en menos de un minuto). **Si el periodo del curso se cierra a mitad de examen, el intento se envía con lo guardado.**
- ★ **El enunciado es Markdown restringido** (negrita, cursiva, listas y enlaces) **más hasta 5 imágenes** tras el enunciado; las opciones son texto plano. Al importar de Moodle, el HTML se simplifica (tablas y estilos pasan a texto) y la vista previa marca esas preguntas como «simplificadas»; GIFT no trae imágenes. Las puntuaciones de las opciones se eligen de la lista de valores de Moodle.
- ★ **Avisos:** `quiz.graded` (calificación manual o recalificación que cambia la nota; nunca por la corrección automática al enviar, porque el estudiante ya la ve) y `quiz.reminder` (24 h antes del cierre a quien no lo ha rendido); ninguno es obligatorio.
- ★ **«Ordenar» se responde con «Subir» y «Bajar»**, no arrastrando (teclado y 320 px). La coma es el separador decimal en las numéricas («1,000» vale 1).
- ★ **Los certificados cuentan los cuestionarios** como actividades calificables (aprobación y participación); un curso solo con cuestionarios ya se acepta en la configuración.
- ★ **Quien deja de estar matriculado desaparece del informe de resultados** (sus intentos siguen en la base).
- ★ **Un cuestionario que se oculta después de empezado no corta el intento:** el estudiante puede terminarlo (no se pierde trabajo).
- El CSV de resultados usa «;», coma decimal y BOM UTF-8, con protección contra fórmulas, como el del calificador. **Cada columna «P1…Pn» es una pregunta del cuestionario** (su casilla), no la posición en que le salió a cada estudiante: con «barajar preguntas», la misma pregunta cae en la misma columna para todos; el título dice cuál (`P3 (Nombre)`) o `P3 (al azar)`. «Acierto por pregunta» numera igual.
- ★ **La clave de acceso se frena por persona y cuestionario:** tras **10 claves equivocadas en un minuto**, esa persona recibe 429 `RATE_LIMITED` en ese cuestionario (también con la clave buena) hasta que se libera la ventana, con `Retry-After` y `retryAfterSeconds`; la pantalla dice «Demasiados intentos; espera N segundos y vuelve a intentarlo.». Un acierto no gasta cupo; otras personas y otros cuestionarios no se ven afectados. La clave se compara en tiempo constante. **El contador está en memoria y es por réplica** (sin escrituras en la base; con N réplicas, hasta N × 10 por minuto; un reinicio lo vacía).
- **Empezar un intento tiene además un techo por IP** (`app.rate-limit.quiz-attempt-start-per-minute`, **2000 por minuto** en todos los cuestionarios; `APP_RATE_LIMIT_QUIZ_ATTEMPT_START_PER_MINUTE`, ya pasada por `infra/compose.prod.yml`): solo contra inundaciones; un colegio entero detrás de una IP queda muy por debajo. Si un script tras la IP del colegio lo agota, nadie de esa IP puede «Comenzar» durante ese minuto (429, con la espera en pantalla).
- **Respuesta corta:** los espacios de Unicode (el no separable que pegan los procesadores de texto, U+00A0, y los demás) cuentan como espacios en la respuesta esperada y en la dada.
- **Un borrador con cierre futuro no frena el cierre de un bloque** (nadie puede rendirlo). **«Ordenar» con 2 elementos se muestra al azar** (con 3 o más, nunca en el orden correcto): sin tocarlo no suma, aunque se vea en el orden bueno.

**Orden:**
1. Respaldo `pre-deploy` como siempre. No hace falta ninguna consulta previa: V56 no toca filas existentes.
2. Backend: `deploy.sh vX.Y.Z --yes`. Flyway aplica **V56** (`additive`: subida menor, sin etiqueta `breaking`). Sin propiedades obligatorias nuevas en el `.env` (la opcional `APP_RATE_LIMIT_QUIZ_ATTEMPT_START_PER_MINUTE` vale 2000 si falta).
3. Workers (`make deploy-workers YES=1`) **después** del backend y desde el árbol limpio de la etiqueta: el frontend nuevo pide `/api/tenant/courses/{id}/question-bank/*` y `/quizzes/*`, que un backend anterior no tiene.
4. Justo después, sin sesión: Flyway llegó a V56 (`SELECT version, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1;` → `56`, `t`; también lo dice el log del arranque, «Successfully applied 1 migration … v56») y el humo público: apex 200, `/api/health` 200, readiness de la API 200, `/login` de una institución 200, y `GET /bff/tenant/courses/<id>/question-bank/categories` y `GET /bff/tenant/courses/<id>/quizzes/<id>` **401** sin sesión, no 5xx (como el humo de `v2.2.0`; un 401 no prueba por sí solo que la ruta exista: eso lo hacen las comprobaciones con sesión). Arranque sin `ERROR` y sin `WARN` nuevos de `QuizJobs`.
5. Después: comprobaciones con sesión (abajo) y avisar a las instituciones de las decisiones ★.

**Comprobaciones con sesión (ninguna hecha en producción):**
1. **Importar un GIFT:** profesor → «Banco de preguntas» → «Importar» con `frontend/e2e/fixtures/quiz/banco.gift`: la vista previa dice «GIFT: se importarán 12 de las 13 preguntas del archivo.», lista las dos categorías, «Se omiten (1)» y «Se importan simplificadas (1)»; «Importar 12 preguntas» → «Se importaron 12 preguntas y 2 categorías nuevas.». Con `banco.xml` (Moodle XML) la pregunta «Mitad de ocho» muestra su imagen en el editor (comprueba el almacenamiento).
2. Editor del curso → «Agregar» de «Evaluación de la unidad» → «Cuestionario» → «Configurar»: cierre en dos días, 2 minutos, 2 intentos, «Nota solo después del cierre» → «Configuración guardada.»; «Preguntas»: tres del banco y dos con «Añadir al azar» → «Guardar preguntas». Publicar. «Vista previa» abre el intento con el contador.
3. **Rendir un examen con tiempo** (estudiante de prueba): «Comenzar» → «Tienes 2 minutos» → «Comenzar ahora»; responder, recargar la página (las respuestas siguen), marcar una pregunta y no terminar: al llegar a 0 sale «Se acabó el tiempo: el intento se envió con lo que estaba guardado.» y la revisión.
4. **Calificar un ensayo:** «Resultados» → «Calificar ensayos» → puntos y comentario → «Calificación guardada.»; el intento pasa a «Calificado».
5. **Ver la nota en el calificador:** columna «Cuestionario» con la nota y «Oculta hasta el cierre»; «Mis notas» del estudiante no la muestra (con el cierre ya pasado, sí).
6. **Recalificar:** editar la clave de una pregunta usada (sale «Esta pregunta ya tiene intentos») → «Guardar»; «Resultados» → «Acierto por pregunta» → «Recalificar «…»»: la vista previa dice cuántos intentos cambian → «Recalificar» → «Recalificado: 1 intento cambió.» y la nota del calificador cambia.
7. **Cerrar un bloque:** con una excepción de cierre futuro, «Cerrar «Trimestre …»» lista «Actividades todavía abiertas» y no deja cerrar; sin ella (y sin ensayos por calificar), cierra.
8. Un curso de un periodo cerrado: el banco y el cuestionario se leen y no dejan escribir; un intento en curso se envía en el siguiente minuto.

**Vuelta atrás (`rollback.sh`):** V56 es aditiva, así que `rollback.sh` no se niega y el backend anterior arranca contra V56 ignorando las tablas `quiz_*`. **Pero la versión anterior no conoce el tipo `QUIZ`:** al leer un `course_item` de tipo `QUIZ` falla, y **la vista del material (ficha del curso, unidades, aula, editor) de todo curso con un cuestionario deja de cargar** mientras dure la vuelta atrás; el calificador anterior tampoco sabe qué es una columna de cuestionario. **Decisión: antes de `rollback.sh` se borran los ítems `QUIZ`** (no se acepta el riesgo: dejaría cursos enteros sin material). Si el recuento da 0 cuestionarios, no hay nada que borrar. Se pierden los cuestionarios, sus intentos, excepciones, notas e historial (en cascada desde `course_item`: `quiz_activity`, `quiz_slot`, `quiz_override`, `quiz_attempt`, `quiz_attempt_question`, `quiz_grade_history`, el avance del ítem y sus filas y celdas del calificador); **el banco de preguntas se conserva** (tablas que la versión anterior ignora) y reaparece al volver la versión nueva, pero los cuestionarios hay que rehacerlos o **restaurar el respaldo hecho justo antes**.

   **Las filas `asset` de propósito `QUIZ_IMAGE` también salen, todas** (listas y a medio subir). En `v2.5.0` el enum `AssetPurpose` no tiene `QUIZ_IMAGE` y `Asset.purpose` es `@Enumerated(STRING)`: cargar una de esas filas como entidad lanza al convertir el valor. Revisado en `v2.5.0` (`git show v2.5.0:…/storage/internal/AssetService.java`): la limpieza periódica `deleteStalePending` carga por `findById` cada asset `PENDING` antiguo de cualquier propósito salvo `COURSE_VIDEO`, así que **una sola imagen de pregunta a medio subir la rompe en cada pasada**; las listas solo se cargan por id (`findById`/`findAllById`) desde quien las referencia, que en esa versión no existe, y el respaldo y la restauración leen `asset` por JDBC (sin el enum). No se probó cada camino, así que no se deja ninguna. **Las filas se apartan y no se pierden**: se copian enteras a `rollback_v56_quiz_image` antes de borrarlas y **sus objetos quedan en el almacén** (la versión anterior solo borra objetos a través de su fila); al volver la versión nueva se reinsertan y las preguntas recuperan sus imágenes. Si se decide no volver, esos objetos quedan huérfanos: se borran con la herramienta del bucket usando las `storage_key` de esa tabla, o se acepta el espacio (su cuota no los cuenta mientras tanto).

   **Es una escritura sobre todas las instituciones a la vez: con un rol `SUPERUSER` o con `BYPASSRLS`** (el dueño del esquema no basta: `course_item`, `asset` y las tablas `quiz_*` tienen `FORCE ROW LEVEL SECURITY` y, sin `app.tenant_id`, el dueño ve 0 filas y el borrado no haría nada; la primera guarda lo comprueba y aborta), **con la aplicación parada** (`app` y `platform-app`), en una sola transacción y **después** de un respaldo a mano (`backup.sh manual`). Las dos guardas `DO` abortan la transacción entera (no se borra nada) si el rol no sirve o si queda algo:
   ```sql
   -- ESCRITURA, con la aplicación parada y tras `backup.sh manual`. Ejecutar entero con psql -v ON_ERROR_STOP=1.
   BEGIN;
   DO $$ BEGIN
     IF NOT (SELECT rolsuper OR rolbypassrls FROM pg_roles WHERE rolname = current_user) THEN
       RAISE EXCEPTION 'rol % sin SUPERUSER ni BYPASSRLS: con FORCE ROW LEVEL SECURITY no vería ninguna fila', current_user;
     END IF;
   END $$;
   -- Qué se va a borrar, por institución (guardar la salida):
   SELECT t.slug, count(DISTINCT ci.id) AS cuestionarios, count(qa.id) AS intentos
     FROM course_item ci JOIN tenant t ON t.id = ci.tenant_id LEFT JOIN quiz_attempt qa ON qa.item_id = ci.id
    WHERE ci.kind = 'QUIZ' GROUP BY t.slug ORDER BY 1;
   SELECT status, count(*) AS imagenes FROM asset WHERE purpose = 'QUIZ_IMAGE' GROUP BY status;
   -- Avisos y preferencias de avisos de cuestionarios (la versión anterior no conoce esos tipos).
   DELETE FROM notification WHERE type LIKE 'quiz.%';
   DELETE FROM notification_preference WHERE type LIKE 'quiz.%';
   -- Las imágenes de preguntas: se apartan enteras (con su storage_key) y se quitan de asset; los objetos siguen en el almacén.
   CREATE TABLE rollback_v56_quiz_image AS SELECT * FROM asset WHERE purpose = 'QUIZ_IMAGE';
   DELETE FROM asset WHERE purpose = 'QUIZ_IMAGE';
   -- Los cuestionarios, en cascada: configuración, casillas, excepciones, intentos, fotos, historial, avance y filas/celdas del calificador.
   DELETE FROM course_item WHERE kind = 'QUIZ';
   DO $$ BEGIN
     IF EXISTS (SELECT 1 FROM course_item WHERE kind = 'QUIZ') OR EXISTS (SELECT 1 FROM asset WHERE purpose = 'QUIZ_IMAGE') THEN
       RAISE EXCEPTION 'quedan ítems QUIZ o archivos QUIZ_IMAGE: no se confirma nada';
     END IF;
   END $$;
   COMMIT;
   ```
   Después, `rollback.sh` y volver atrás también los Workers (un frontend nuevo contra un backend anterior pediría rutas que no existen). **Queda sin verificar** cómo pinta la versión anterior la foto de un bloque cerrado que guardó una columna de cuestionario (el JSON de `gradebook_snapshot` conserva esa celda): se espera que la ignore. Al volver a desplegar la versión nueva, **antes** de abrirla a las instituciones (también escritura, mismo rol), se devuelven las imágenes; el banco de preguntas sigue ahí:
   ```sql
   BEGIN;
   INSERT INTO asset SELECT r.* FROM rollback_v56_quiz_image r WHERE NOT EXISTS (SELECT 1 FROM asset a WHERE a.id = r.id);
   DO $$ BEGIN
     IF EXISTS (SELECT 1 FROM rollback_v56_quiz_image r WHERE NOT EXISTS (SELECT 1 FROM asset a WHERE a.id = r.id)) THEN
       RAISE EXCEPTION 'no se reinsertaron todas las imágenes: no se borra la tabla apartada';
     END IF;
   END $$;
   DROP TABLE rollback_v56_quiz_image;
   COMMIT;
   ```
   (`INSERT … SELECT r.*` sirve porque V56 sigue aplicada durante la vuelta atrás: las columnas de `asset` no cambian.)

**Límites conocidos:**
- **Las respuestas guardadas en el navegador (`quiz:*` de `localStorage`)** se borran al cerrar sesión desde el menú, al abrir un intento ya enviado y a las 24 h (al abrir cualquier intento); **si la sesión solo caduca** (sin «Cerrar sesión») y nadie vuelve a abrir un intento en ese navegador, quedan hasta entonces. Dos pestañas del mismo intento comparten esa copia (gana el `seq` mayor en el servidor y la vieja avisa «Esta respuesta cambió en otra ventana»).
- **Recordatorio de 24 h por excepción (V58, desde 2026-11-16):** quien tiene un cierre propio recibe el mismo aviso 24 h antes de *su* cierre (una vez; matriculado vigente y sin intento enviado). **V58 es aditiva** (`quiz_override.reminder_sent_at`, columna anulable más un índice parcial; sin backfill, sin tablas nuevas, el respaldo ya incluye `quiz_override`): la versión anterior ignora la columna, así que `rollback.sh` no se niega. Cambiar el cierre de la excepción rearma su aviso; quien ya recibió el general por su cierre propio dentro de la ventana no recibe otro.
- **Con «Nota solo después del cierre», la columna se muestra a todos al cierre general:** quien tiene una excepción con cierre posterior ve en «Mis notas» la nota de sus intentos anteriores desde ese momento (aunque aún pueda rendir), y quien tiene una excepción con cierre anterior puede recibir `quiz.graded` antes de que «Mis notas» muestre la columna.
- **El personal con un intento real abierto y sin hora límite no puede usar la vista previa** (409) y nadie puede cerrarle ese intento desde la pantalla (caso raro: quien rindió como estudiante y después pasó a docente).
- **La tarea periódica envía como mucho 500 intentos vencidos por minuto** (los de hora límite más antigua primero; cada uno con su hora límite, así que esperar no cambia la nota). Desde 2026-11-16 cada paso de la pasada va por separado.
- **Importación de `[markdown]`:** se convierte al subconjunto de la plataforma; lo que no tiene (títulos, citas, código, imágenes, tablas) queda como texto y la pregunta se marca simplificada. Un asterisco literal del texto puede leerse como cursiva (el Markdown de la plataforma no tiene escapes).
- **El informe de resultados pagina en memoria** (de 50 en 50 sobre todos los intentos visibles): el orden es por el nombre visible y el filtro por paralelo, que vienen de otros módulos; no está medido con miles de intentos. Los puntos por pregunta se guardan con 4 decimales.
- **Sin cuota dura para las imágenes de las preguntas** (como las portadas de eventos): la comprobación es previa a la subida.
- Quedan en el [[backlog]] (spec §13): IA para generar preguntas, banco de la institución y exportar a Moodle XML, modo práctica, más tipos (calculada, «cloze», arrastrar, con unidades), LaTeX y un editor con tablas, excepciones por paralelo, navegador seguro y restricción por IP, estadísticas avanzadas, aviso al docente de ensayos por calificar y ordenar arrastrando; y los menores diferidos de las tareas (`docs/superpowers/plans/2026-11-13-frente-e-entrega-2-cuestionarios-decisiones.md`, líneas «minor (deferred)»).

**Pruebas de la rama (2026-11-13, Tarea 15):**
- **e2e completa** (Chromium de Playwright, backend de la rama en el perfil dev con Flyway V56, base Postgres desechable en :55432, MinIO local como almacén, credenciales de plataforma y `APP_QUIZ_TICK=PT5S`): **119 pruebas, 118 pasan / 1 falla / 0 omitidas** — proyecto `chromium` 47/1 (incluye las 2 de `quiz.spec.ts`), `mobile` 69/0 y el `teardown` `video-service` 2/0. La falla es ajena: `admin-flows.spec.ts` «theme change is applied as CSS variables» lee `--accent` antes de que cargue la hoja del tema con 7 trabajadores en paralelo; sola pasa 3/3.
- **Nuevas:** `quiz.spec.ts` (todo el flujo por la interfaz: importar `banco.gift` —12 de 13, una omitida y una simplificada—, crear el cuestionario desde «Evaluación de la unidad» con 3 fijas y 2 al azar, 2 minutos, 2 intentos y nota después del cierre, vista previa del personal, intento de la estudiante con una excepción de 1 minuto —responde, recarga sin perder nada, marca una pregunta y el intento se envía al vencer—, calificar el ensayo, columna «Oculta hasta el cierre» en el calificador (4,00) y ausente en «Mis notas», corregir la clave en el banco y recalificar con vista previa (6,00), la nota aparece en «Mis notas» al adelantar el cierre por API, y cerrar el trimestre se rechaza en la pantalla y por API —409 `GRADEBOOK_OPEN_ACTIVITIES`— por la excepción abierta de otra estudiante; axe en cada pantalla) y la importación de `banco.xml` (9 de 10, `calculated` omitida, la imagen incrustada se ve en el editor). A 320 px: el banco, el editor de preguntas, el panel del personal (configuración, preguntas y resultados), la vista de la estudiante, el intento y su revisión.
- **Hallazgo de la e2e de reflow (arreglado en esta tarea):** la lista de una unidad ensanchaba la página a 466 px con títulos largos: el `sr-only` del tipo («. Cuestionario») es absoluto y su bloque contenedor quedaba fuera del `truncate`, así que el recorte no lo alcanzaba (`relative` en el título de `units/[sectionId]/block-card.tsx`). Afectaba a cualquier tipo de ítem; los cuestionarios del fixture de 320 px fueron los primeros con títulos largos en una unidad.
- Backend y frontend completos: los corrieron las Tareas 1–14 (suite del backend 4376 en la Tarea 10, `pnpm vitest run` 5104 en la Tarea 14); el coordinador repite el backend completo y la revisión final de la rama.

## 47. Contenido SCORM (V57)

ADR [[0117-scorm-contenido-en-dominio-aparte-y-nota-calculada]] (`memory/decisions/`) · spec `docs/superpowers/specs/2026-11-14-frente-e-entrega-3-scorm-diseno.md` · plan `docs/superpowers/plans/2026-11-14-frente-e-entrega-3-scorm.md` (decisiones de la ejecución: `docs/superpowers/plans/2026-11-14-frente-e-entrega-3-scorm-decisiones.md`) (decisiones de planificación 1–17) · paquete `scorm-worker/` (su `README.md`). Backend + frontend + un Worker nuevo. Frente E, entrega 3. **Implementada, revisada por tareas y con revisión final de toda la rama `claude/platform-requirements-strategy-5d89e4`; ni fusionada, ni empujada, ni desplegada.** Producción está en `v2.6.0` (Flyway V56): esta entrega sube Flyway de V56 a V57.

**Qué es:** paquetes SCORM 1.2 y 2004 como actividad del curso. La actividad es un ítem `SCORM` del material (en «Recursos de aprendizaje» por defecto) con tablas propias. El `.zip` se sube al almacén, el backend lo valida y lo descomprime en R2 en segundo plano (`t/<tenant>/scorm/<packageId>/…`) y lo sirve un **Worker nuevo, `aulasvirtuales-scorm`, en `aulas-contenido.kiwikoders.com`** (un dominio registrable distinto de `aulasvirtuales.cloud`: el JavaScript del paquete nunca corre en el dominio de la aplicación ni ve su cookie). El aula abre el paquete en un `iframe` de ese dominio: una **contenedora** con `scorm-again` ofrece la API SCORM y manda el avance al aula por `postMessage`; el aula lo guarda por el BFF con la sesión (autoguardado por secuencia, copia en `localStorage` sin conexión). La nota se calcula al pedirla y entra al calificador y a los certificados por el puerto `grading`. Pantallas:
- **Editor del curso → «Agregar» → «Paquete SCORM»** (solo si el backend tiene el contenido configurado): título y `.zip`, con progreso; nace en borrador y se procesa. **«Configurar»** en la fila (o el aula, para el personal): pestañas «Configuración» (apertura, cierre, intentos, nota de un intento, nota entre intentos, nota máxima, cuándo se da por hecha), «Paquete» (versión, estado con su motivo, árbol de módulos, «Reemplazar paquete») y «Resultados» (personas con filtro por estado y paralelo, intentos por módulo, «Borrar intentos» y CSV); «Vista previa» (no guarda nada).
- **Estudiante → la actividad en el aula** (datos, «Comenzar», «Continuar», «Nuevo intento» o «Revisar», sus intentos) y **el reproductor** (`/courses/{id}/scorm/{itemId}`, cargado aparte, a pantalla completa): «Volver al aula», índice plegable de módulos con su estado (a 320 px queda arriba, plegado; con un solo módulo no se muestra), «Pantalla completa» y, por debajo de 768 px, el aviso «Este contenido es de un tercero; si algo no se ve bien, prueba en pantalla completa o en una computadora».
- **Calificador:** columna «Paquete SCORM» colocada por su cierre; «Mis notas» la enlaza al aula. **Calendario:** el cierre es un vencimiento de tipo `SCORM`.

- API (`/api/tenant/courses/{courseId}/scorm`): `POST /sections/{sectionId}` (crea en borrador), `GET|PATCH /{itemId}` (solo personal), `POST /{itemId}/package/upload` (ticket del `.zip`) y `POST /{itemId}/package/{assetId}/complete`; del estudiante, `GET /{itemId}/me`, `POST /{itemId}/launch` (`{newAttempt?}`; el personal, en vista previa) y `PUT /{itemId}/attempts/{attemptId}/scos/{scoId}` (`{seq, changes, terminate}`); del personal, `/{itemId}/results/…` (`people`, `people/{userId}`, `export.csv?group=`, `DELETE people/{userId}/attempts`). `GET /api/tenant/scorm/availability` dice si hay contenido configurado. Solo en el perfil `dev`: `/api/dev/scorm/player/{token}` y `/api/dev/scorm/p/{token}/**` (el espejo local del Worker).
- Errores nuevos (todos 409): `SCORM_UNAVAILABLE` (sin base o sin clave), `SCORM_NOT_READY`, `SCORM_NOT_OPEN`, `SCORM_NO_ATTEMPTS_LEFT`, `SCORM_STALE_COMMIT` (con el `seq` y el `cmi` vigentes) y `SCORM_ATTEMPT_FINISHED`. Validación: 422 `VALIDATION` con `errors[{field, reason}]` (`cmi` de más de 256 KiB, `suspend_data` de más de 64 KiB o un cuerpo del `PUT` de más de 512 KiB, rechazado antes de leerlo: `reason=tooLarge`).

**Migración:** `V57__scorm.sql` (`-- compat: additive`): `course_item.kind` admite `SCORM` y `asset.purpose` admite `SCORM_PACKAGE` (restricciones reemplazadas); tablas nuevas `scorm_activity` (1:1 con el ítem), `scorm_package` (versión y estado: `PROCESSING`, `READY`, `FAILED` con motivo, `UNAVAILABLE`), `scorm_sco` (árbol de módulos), `scorm_attempt` y `scorm_track` (CMI en `jsonb` por intento y módulo); todas con `tenant_id … ON DELETE CASCADE`, RLS forzada y política `tenant_isolation`. **Las cinco viajan en el respaldo de la institución**; el `.zip` es un archivo `SCORM_PACKAGE` (viaja en los respaldos «con archivos»); al restaurar, cada paquete con `.zip` vuelve a procesarse y el que no lo tiene queda «Paquete no disponible: vuelve a subirlo». Dependencia nueva del backend: `commons-compress` 1.28.0. Sin capacidades nuevas: configurar, paquete y borrar intentos = `course:update`; informe y CSV = `assignment:grade` limitado a los paralelos que ve (una persona no visible da 404); jugar = matrícula de estudiante activa sin `course:update` ni `assignment:grade`; el personal juega en vista previa. Toda escritura en un curso de un periodo cerrado da 409 `COURSE_READ_ONLY`.

**Variables y propiedades:**
- Backend (`/opt/aulasvirtuales-env/.env`, ya pasadas por `infra/compose.prod.yml`; plantilla en `infra/.env.example`): **`SCORM_CONTENT_BASE_URL=https://aulas-contenido.kiwikoders.com`** y **`SCORM_SIGNING_KEY=<clave>`** (`openssl rand -hex 32`, el mismo valor que el secreto del Worker; guárdala en el gestor de secretos). Sin las dos el despliegue es seguro: «Agregar → Paquete SCORM» no aparece y una actividad que exista dice «El contenido SCORM no está disponible». `SCORM_TOKEN_TTL` (opcional, `PT6H`): vigencia del token del contenido. **Solo `app` las recibe:** `platform-app` no sirve rutas SCORM ni ejecuta el trabajo de fondo, así que no tiene la clave (mínimo privilegio).
- `app.scorm.process-delay` (`PT5S`, el trabajo que procesa los paquetes, de uno en uno por réplica), `initial-delay` (`PT30S`), `sweep-delay` (`PT6H`, el barrido de R2 de los paquetes que ya no son vigentes ni tienen intentos), `sweep-initial-delay` (`PT15M`) y `sweep-min-age` (`PT24H`); respetan `app.scheduling.enabled`. Los valores por defecto son los de producción.
- Solo desarrollo y e2e: `app.scorm.aula-port` (`SCORM_AULA_PORT`, `3000` en el perfil `dev`; vacío en producción): el BFF reenvía el host sin puerto y el origen firmado del aula local (`http://<slug>.localhost:3000`) lo necesita (hallazgo de la e2e, ver «Pruebas de la rama»).
- Frontend: `SCORM_CONTENT_ORIGIN=https://aulas-contenido.kiwikoders.com` (ya en `frontend/wrangler.jsonc`): `frame-src` de todas las páginas de institución.

**Requisitos de Cloudflare (una vez, a mano):**
- **La zona `kiwikoders.com` en la misma cuenta que los Workers** (`CLOUDFLARE_ACCOUNT_ID` del `Makefile`): el Worker declara el dominio personalizado `aulas-contenido.kiwikoders.com` y la ruta `aulas-contenido.kiwikoders.com/*` (`zone_name: kiwikoders.com`). `kiwikoders.com` ya usa los nameservers de Cloudflare (el mismo par que `aulasvirtuales.cloud`); confirmar en el panel que la zona está en **esta** cuenta (la misma que lista `aulasvirtuales-media` en Workers & Pages).
- **DNS: no crear nada a mano.** El dominio personalizado lo crea el propio despliegue del Worker (`routes` con `custom_domain: true`, certificado incluido). Después Cloudflare muestra en DNS un registro de tipo **«Worker»** (`aulas-contenido` → `aulasvirtuales-scorm`, con proxy), un tipo que no se puede crear desde DNS → «Add record». **No crear antes un registro A, AAAA ni CNAME para `aulas-contenido`**: el despliegue falla por conflicto (si existe alguno, borrarlo primero). Alternativa manual, tras el primer despliegue: Workers & Pages → `aulasvirtuales-scorm` → Settings → Domains & Routes → Add → Custom domain → `aulas-contenido.kiwikoders.com`.
- **El secreto:** `cd scorm-worker && pnpm wrangler secret put SCORM_SIGNING_KEY` (pegar la clave), el mismo valor que `SCORM_SIGNING_KEY` del backend; nunca en `vars` ni en el repositorio. Sin el secreto el Worker responde 503 a todo.
- **El mismo bucket, leído por la API S3:** el Worker ya **no** tiene binding `BUCKET` (ni `r2_buckets`). Lee el bucket donde escribe el backend (el del almacenamiento del portal, §6.8; el mismo que lee `aulasvirtuales-media`) con el secreto **`STORAGE_S3`**: `cd scorm-worker && pnpm wrangler secret put STORAGE_S3` (JSON con endpoint, región, bucket, clave de **solo lectura** y estilo de ruta; ejemplo y pasos en §59.5). Sin el secreto, o con un JSON inválido, responde `503` con `Cache-Control: no-store`, como sin `SCORM_SIGNING_KEY`. Sirve igual con R2 que con OVHcloud.
- **Aviso:** un paquete puede fijar cookies para `.kiwikoders.com` (no leerlas: cada subdominio es otro origen). **Las demás aplicaciones de `kiwikoders.com` no deben fiarse de cookies de dominio** (usar cookies de host, `__Host-`); en `aulasvirtuales.cloud` no cambia nada.

**★ Qué cambia para las personas (decisiones de esta entrega):**
- ★ **Un intento terminado se abre en revisión** (`lesson_mode`/`mode` = `review`): no guarda, como Moodle. Lo que el paquete envíe después de terminar en la **misma** sesión (tiempo, `suspend_data`) sí se guarda. Quien quiera mejorar su nota necesita «Nuevo intento» (si le quedan).
- ★ **Con la actividad cerrada o el periodo cerrado, el paquete se abre en revisión** si hay intentos; si no los hay, no se puede abrir (409). Después del cierre no se puede empezar, solo mirar.
- ★ **Un paquete solo con recursos (sin ningún módulo con seguimiento) termina el intento al abrirlo y vale la nota máxima**, por coherencia con «sin puntaje y todo completado»: abrirlo basta para la nota.
- ★ **«Al empezar el primer módulo» marca el ítem al crear el primer intento**, aunque el módulo no llegue a informar nada.
- ★ **«Borrar intentos» no desmarca el ítem completado ni retira certificados ya emitidos.** El registro es una línea `INFO` en el log de `app` con los ids (el proyecto no tiene bitácora de auditoría); no hay historial en la interfaz.
- ★ **Nota máxima mayor que 0 y de hasta 1000** (como tareas, cuestionarios y el calificador): no hay actividades SCORM de 0 puntos.
- ★ **Aviso de pantalla pequeña:** por debajo de 768 px el reproductor avisa que el contenido es de un tercero y sugiere pantalla completa o una computadora (los paquetes rara vez son adaptables y no los podemos corregir).
- ★ **El `.zip` cuenta dos veces en la cuota:** el archivo subido y lo descomprimido. Antes de descomprimir, si lo declarado no cabe en lo que queda, el paquete falla con «No queda espacio en la cuota de archivos de la institución.». Reemplazar un paquete no libera el anterior mientras tenga intentos (el barrido lo borra cuando ya no los tiene, 24 h después de reemplazado).
- ★ **Reemplazar el paquete no reinicia los intentos en curso:** siguen con su versión; los nuevos usan la vigente.
- ★ **Sin avisos** (`notification`) en esta entrega: ni recordatorio de cierre ni aviso al calificar (el paquete ya muestra su nota).
- **La nota la calcula la plataforma, no el paquete:** cada módulo da un puntaje de 0 a 1 (`score.scaled`, o `(raw − min)/(max − min)`; un `raw` sin rango en 1.2 se toma sobre 100), el intento los combina («El promedio de los módulos» por defecto) y entre intentos vale «El mejor intento» por defecto; un intento termina cuando todos sus módulos con seguimiento están completados o aprobados.
- El CSV de resultados usa «;», coma decimal y BOM UTF-8, con protección contra fórmulas, como el del calificador (un campo con coma va entre comillas).

**Orden:**
1. Respaldo `pre-deploy` como siempre (`deploy.sh` lo hace). V57 no toca filas existentes: no hace falta ninguna consulta previa.
2. Backend con las dos variables (`SCORM_CONTENT_BASE_URL`, `SCORM_SIGNING_KEY`) ya en el `.env`: `deploy.sh vX.Y.Z --yes`. Flyway aplica **V57** (V56 → V57, `additive`: subida menor, sin etiqueta `breaking`). En el log del arranque, «Successfully applied 1 migration … v57» y sin `ERROR` de `ScormJobs`.
3. `make deploy-workers WORKERS=scorm` **después** del backend y desde el árbol limpio de la etiqueta: despliega los Workers del frontend y después `aulasvirtuales-scorm` (que regenera antes su contenedora). La primera vez, justo después: `cd scorm-worker && pnpm wrangler secret put SCORM_SIGNING_KEY` (hasta entonces el Worker responde 503) y comprobar en DNS el registro «Worker» de `aulas-contenido`.
4. Workers del frontend con `SCORM_CONTENT_ORIGIN`: los despliega el paso 3 (`cf:deploy:public` y `cf:deploy:admin` leen `frontend/wrangler.jsonc`). Sin él, la CSP (`frame-src`) bloquea el reproductor.
5. Justo después, sin sesión:
   ```bash
   # La contenedora con un token mal formado: 400. Con GET: el Worker responde 405 a HEAD en /player. Un 503 = falta el secreto.
   curl -s -o /dev/null -w '%{http_code}\n' https://aulas-contenido.kiwikoders.com/player/x
   # Un token firmado con la clave del .env, en el servidor (no la escribas en el historial; se quitan comillas y \r del .env):
   KEY=$(grep '^SCORM_SIGNING_KEY=' /opt/aulasvirtuales-env/.env | cut -d= -f2- | tr -d "\"'\r")
   T=00000000-0000-0000-0000-000000000001 P=00000000-0000-0000-0000-000000000002 U=00000000-0000-0000-0000-000000000003
   O=https://demo.aulasvirtuales.cloud
   B64=$(printf %s "$O" | openssl base64 -A | tr '+/' '-_' | tr -d '=')
   player() {
     SIG=$(printf 'v1\n%s/%s\n%s\n%s\n%s' "$T" "$P" "$U" "$O" "$1" | openssl dgst -sha256 -hmac "$KEY" -r | cut -d' ' -f1)
     curl -s -o /dev/null -w '%{http_code}\n' "https://aulas-contenido.kiwikoders.com/player/v1.$T.$P.$U.$B64.$1.$SIG"
   }
   # Vigente (5 min): 200 — la contenedora no necesita ningún objeto de R2. Un 403 aquí = el secreto del Worker NO es la clave del
   # backend (el reproductor quedaría en blanco en producción): volver a `wrangler secret put SCORM_SIGNING_KEY` con el valor del .env.
   player $(( $(date +%s) + 300 ))
   # El mismo, caducado: 403 (el Worker rechaza la fecha aunque la firma sea buena).
   player 1700000000
   unset KEY SIG; unset -f player
   # La disponibilidad por el BFF de una institución, sin sesión: 401 (no 5xx).
   curl -s -o /dev/null -w '%{http_code}\n' https://<slug>.aulasvirtuales.cloud/bff/tenant/scorm/availability
   ```
   (Los dos tokens se probaron en local contra el espejo de desarrollo, que sigue el mismo contrato: con una fecha futura da 200 y con `1700000000`, 403. Solo el vigente detecta claves distintas: con una firma mala el caducado también da 403.) Y el humo público de siempre: apex 200, `/api/health` 200, readiness de la API 200, `/login` de una institución 200; Flyway en 57 (`SELECT version, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1;` → `57`, `t`).
6. Después: comprobaciones con sesión (abajo) y avisar a las instituciones de las decisiones ★.

**Comprobaciones con sesión (ninguna hecha en producción):** con el paquete de prueba propio de la e2e, comprimido desde su carpeta (`cd frontend/e2e/fixtures/scorm/dos-modulos-2004 && zip -r -X ../dos-modulos-2004.zip .`; dos módulos SCORM 2004 que informan 0,8 y 0,6):
1. **Subir:** profesor → editor del curso → «Agregar» de «Recursos de aprendizaje» → «Paquete SCORM» → título y `dos-modulos-2004.zip` → «Agregar paquete»: aviso «Procesando el paquete…»; «Configurar» → «Paquete»: en segundos «Listo», «SCORM 2004» y los dos módulos. Publicar. «Vista previa» abre el reproductor con «Vista previa: no se guarda nada». En el panel de R2 aparecen los objetos `t/<tenant>/scorm/<paquete>/…`.
2. **Jugar:** estudiante de prueba → «Comenzar»: el índice con los dos módulos y el primero cargado («Página 1»); «Avanzar» (pasa a «Página 2» y guarda) y «Anotar sin guardar». En la pestaña Red, los `PUT …/scos/…` van al BFF y los archivos del paquete a `aulas-contenido.kiwikoders.com` (sin cookies; `frame-ancestors` con el origen de la institución).
3. **Retomar:** «Volver al aula» → «Continuar»: vuelve a «Página 2» con «Datos guardados: pagina=2;nota=sin-commit» (lo que el módulo envió al cerrarse llegó).
4. **Terminar:** «Terminar módulo» en el primero, el segundo desde el índice y «Terminar módulo»: los dos «Completado»; en el aula «Ya usaste todos tus intentos» y «Nota: 7 de 10»; «Revisar» abre en «Modo revisión: no se guarda el avance».
5. **Nota:** calificador del curso → columna «Paquete SCORM» con 7,00; «Mis notas» del estudiante, «7,00 de 10».
6. **Informe y CSV:** «Resultados» → la fila «Terminado» con «7 de 10»; «Ver los intentos de …»: módulo 1 «Completado», 80 %, módulo 2 «Completado», 60 %; «Exportar CSV» → `scorm-<título>-<fecha>.csv` con BOM y `Terminado;1;"7,00";…`.
7. **Borrar intentos:** «Borrar intentos» → confirmar → «Se borró 1 intento.»; la fila vuelve a «Sin empezar», la celda del calificador queda sin nota y el log de `app` tiene la línea `INFO` con los ids. El ítem sigue marcado como completado (★).
8. Un curso de un periodo cerrado: la actividad se lee, el estudiante con intentos solo revisa y nada se escribe (409 `COURSE_READ_ONLY`).

**Vuelta atrás (`rollback.sh`):** V57 es aditiva, así que `rollback.sh` no se niega y el backend anterior arranca contra V57 ignorando las tablas `scorm_*`. **Pero la versión anterior no conoce el tipo `SCORM`:** al leer un `course_item` de tipo `SCORM` falla, y **la vista del material (ficha del curso, unidades, aula, editor) de todo curso con una actividad SCORM deja de cargar** mientras dure la vuelta atrás; el calificador anterior tampoco sabe qué es una columna SCORM. **Decisión: antes de `rollback.sh` se borran los ítems `SCORM`** (como los `QUIZ` en §46). Si el recuento da 0 actividades, no hay nada que borrar. Se pierden las actividades, sus paquetes, módulos, intentos y seguimiento (en cascada desde `course_item`: `scorm_activity`, `scorm_package`, `scorm_sco`, `scorm_attempt`, `scorm_track`, el avance del ítem y sus filas y celdas del calificador); se recuperan **restaurando el respaldo hecho justo antes** o subiendo los paquetes de nuevo.

   **Las filas `asset` de propósito `SCORM_PACKAGE` también salen, todas** (listas y a medio subir): en `v2.6.0` el enum `AssetPurpose` no tiene `SCORM_PACKAGE` y la limpieza periódica `deleteStalePending` carga por `findById` cada asset `PENDING` antiguo; una sola subida a medias la rompería en cada pasada (el mismo razonamiento que las `QUIZ_IMAGE` de §46). **Las filas se apartan y no se pierden**: se copian enteras a `rollback_v57_scorm_package` antes de borrarlas. **Los objetos quedan en R2**: los `.zip` (sus `storage_key` están en esa tabla) y los paquetes descomprimidos `t/*/scorm/` (la versión anterior no los ve ni los borra; su cuota no los cuenta mientras tanto).

   **Es una escritura sobre todas las instituciones a la vez: con un rol `SUPERUSER` o con `BYPASSRLS`** (con `FORCE ROW LEVEL SECURITY` y sin `app.tenant_id`, el dueño del esquema ve 0 filas; la primera guarda lo comprueba y aborta), **con la aplicación parada** (`app` y `platform-app`), en una sola transacción y **después** de un respaldo a mano (`backup.sh manual`). Las dos guardas `DO` abortan la transacción entera (no se borra nada) si el rol no sirve o si queda algo:
   ```sql
   -- ESCRITURA, con la aplicación parada y tras `backup.sh manual`. Ejecutar entero con psql -v ON_ERROR_STOP=1.
   BEGIN;
   DO $$ BEGIN
     IF NOT (SELECT rolsuper OR rolbypassrls FROM pg_roles WHERE rolname = current_user) THEN
       RAISE EXCEPTION 'rol % sin SUPERUSER ni BYPASSRLS: con FORCE ROW LEVEL SECURITY no vería ninguna fila', current_user;
     END IF;
   END $$;
   -- Qué se va a borrar, por institución (guardar la salida):
   SELECT t.slug, count(DISTINCT ci.id) AS actividades, count(DISTINCT sa.id) AS intentos, count(DISTINCT sp.id) AS paquetes
     FROM course_item ci JOIN tenant t ON t.id = ci.tenant_id
     LEFT JOIN scorm_attempt sa ON sa.item_id = ci.id LEFT JOIN scorm_package sp ON sp.item_id = ci.id
    WHERE ci.kind = 'SCORM' GROUP BY t.slug ORDER BY 1;
   SELECT status, count(*) AS zips, coalesce(sum(size_bytes), 0) AS bytes FROM asset WHERE purpose = 'SCORM_PACKAGE' GROUP BY status;
   -- Los .zip: se apartan enteros (con su storage_key) y se quitan de asset; los objetos siguen en R2.
   CREATE TABLE rollback_v57_scorm_package AS SELECT * FROM asset WHERE purpose = 'SCORM_PACKAGE';
   DELETE FROM asset WHERE purpose = 'SCORM_PACKAGE';
   -- Las actividades, en cascada: paquetes, módulos, intentos, seguimiento, avance y filas/celdas del calificador.
   DELETE FROM course_item WHERE kind = 'SCORM';
   DO $$ BEGIN
     IF EXISTS (SELECT 1 FROM course_item WHERE kind = 'SCORM') OR EXISTS (SELECT 1 FROM asset WHERE purpose = 'SCORM_PACKAGE')
        OR EXISTS (SELECT 1 FROM scorm_activity) THEN
       RAISE EXCEPTION 'quedan ítems SCORM, archivos SCORM_PACKAGE o actividades: no se confirma nada';
     END IF;
   END $$;
   COMMIT;
   ```
   Después, `rollback.sh` y **volver atrás también los Workers del frontend** (un frontend nuevo contra un backend anterior pediría rutas que no existen). El Worker `aulasvirtuales-scorm` puede quedarse: sin tokens nuevos no sirve nada. **Queda sin verificar** cómo pinta la versión anterior la foto de un bloque cerrado que guardó una columna SCORM (el JSON de `gradebook_snapshot` conserva esa celda): se espera que la ignore, como con los cuestionarios. Al volver a desplegar la versión nueva, **antes** de abrirla a las instituciones (también escritura, mismo rol), se devuelven las filas apartadas, para que los `.zip` vuelvan a tener su fila (institución, tamaño y `storage_key`):
   ```sql
   BEGIN;
   INSERT INTO asset SELECT r.* FROM rollback_v57_scorm_package r WHERE NOT EXISTS (SELECT 1 FROM asset a WHERE a.id = r.id);
   DO $$ BEGIN
     IF EXISTS (SELECT 1 FROM rollback_v57_scorm_package r WHERE NOT EXISTS (SELECT 1 FROM asset a WHERE a.id = r.id)) THEN
       RAISE EXCEPTION 'no se reinsertaron todas las filas: no se borra la tabla apartada';
     END IF;
   END $$;
   DROP TABLE rollback_v57_scorm_package;
   COMMIT;
   ```
   (`INSERT … SELECT r.*` sirve porque V57 sigue aplicada durante la vuelta atrás: las columnas de `asset` no cambian.) **Las actividades no vuelven con esas filas:** sin actividad que los use, esos `.zip` solo ocupan cuota. Si no se va a restaurar el respaldo, en vez de reinsertarlas se borran sus objetos con la herramienta del bucket (las `storage_key` de la tabla apartada y los prefijos `t/<tenant>/scorm/`) y después la tabla.

**Límites conocidos:**
- **Sin secuenciación ni navegación de SCORM 2004** (`imsss`, reglas, «rollup» por reglas, objetivos compartidos): el índice deja abrir cualquier módulo y **`adl.nav.request` se ignora** (un botón «Siguiente» del propio paquete que dependa de él no hace nada; se cambia de módulo con el índice).
- **La extracción es secuencial:** un trabajo a la vez por réplica; un paquete grande hace esperar a los demás, también a los de otras instituciones. Una entrada enorme se sube sin renovar el reclamo, y un reintento del SDK de S3 con un flujo que no se puede rebobinar falla el paquete con «storage».
- **El token vale 6 h** (`SCORM_TOKEN_TTL`): una sesión más larga deja de cargar archivos y hay que recargar («Reintentar» lanza de nuevo y retoma).
- **Sin informe de interacciones** (`cmi.interactions` se guardan, no se muestran) y sin excepciones por estudiante.
- **La cuota descomprimida se comprueba antes de descomprimir, no se reserva:** dos réplicas a la vez pueden pasarse, como mucho un paquete por réplica. (La del `.zip` sí es dura: se vuelve a comprobar al completar la subida, bajo el bloqueo de la institución, como el material; si no cabe, 409 `QUOTA_EXCEEDED` y el `.zip` se borra.)
- **Un archivo del paquete cuyo nombre lleva `%`** hay que enlazarlo como `%25` (la ruta se decodifica una sola vez, en estricto); un `identifierref` a un recurso que no existe se muestra como carpeta; un ZIP64 con bytes delante da «El archivo no es un .zip válido.»; la carpeta `__MACOSX` dentro de la carpeta envoltorio se descomprime como archivos sueltos.
- **Con un vídeo dentro del paquete**, los saltos (`Range`) se leen del bucket sin la caché del borde.
- **El reproductor:** dos ventanas del mismo intento: la más nueva manda y la otra pasa a solo lectura («Este contenido se abrió en otra ventana…»); entre dos equipos gana el `seq` mayor y el otro recarga con «Este contenido avanzó en otra ventana…» (a veces el aviso sale de más por un envío repetido). **Sin conexión**, dos sesiones del mismo módulo se funden en un envío y se pierde el tiempo de la primera.
- **Guardar o borrar intentos no refresca solo el calificador** abierto en otra pestaña (como el cuestionario); la pestaña «Paquete» y el panel se releen cada 3 s mientras un paquete procesa. Cambiar de pestaña a mitad de un reemplazo ya no cancela la subida (la pestaña «Paquete» sigue montada mientras sube); cerrar el diálogo o la página, sí.
- **El informe recalcula el curso entero en cada página** (como el del cuestionario; no medido con miles de personas). Borrar intentos y guardar a la vez puede publicar un evento de nota de más o de menos.
- **La contenedora envía también las claves `adl.*`** que acepta (el backend las filtra).
- **Cerrar la pestaña entera del navegador** con un módulo abierto: el último `LMSFinish`/`Terminate` del módulo (con `exit`, `session_time` y el último `suspend_data`) lo manda la contenedora por `postMessage` a un aula que también se está cerrando y no llega. Lo ya confirmado y el autoguardado de cada 30 s están a salvo (el aula envía lo que ya tenía con `keepalive`, y la contenedora vacía también al pasar a segundo plano, el caso del móvil que cambia de aplicación); se pierden sobre todo el tiempo de sesión y el punto de retorno de los últimos segundos. Salir por «Volver al aula» o la navegación de la aplicación sí lo entrega.
- **Un paquete `FAILED` vigente** (p. ej. el reproceso tras restaurar falló) **sigue contando su `.zip` en la cuota** hasta que se vuelve a subir o se borra el ítem (su intento en curso pasa al paquete nuevo al volver a subirlo).
- **Los prefijos de R2 de paquetes que existían antes de restaurar un respaldo y no están en él** no los barre nadie: solo cuestan almacenamiento (la cuota cuenta las filas, no los objetos).
- **Los paquetes comparten almacenamiento en el navegador:** todos se sirven desde `aulas-contenido.kiwikoders.com` dentro del aula, así que el `localStorage`/IndexedDB que escribe un paquete lo puede leer otro paquete en el mismo navegador, también de otra institución (el navegador lo separa por el sitio del aula, `aulasvirtuales.cloud`, no por institución). Nada de la plataforma vive ahí; un paquete no debería guardar datos personales en el navegador.
- **El HTML de los paquetes se sirve sin `charset`** en el `Content-Type` (con `nosniff`): decide su `<meta charset>`, así los paquetes antiguos en Latin-1 se ven bien; uno sin `<meta>` lo interpreta el navegador por su cuenta.
- **El espejo de desarrollo** (`/api/dev/scorm`) no admite `Range` y responde 400 a rutas con `%2F`, `%25` o `..` (el cortafuegos de Spring) donde el Worker daría 404.
- Quedan en el [[backlog]] (spec §3): secuenciación y navegación 2004, AICC y paquetes externos por URL, informe de interacciones, abrir el paquete en una ventana aparte, paquetes sin conexión, excepciones por estudiante y ocultar la nota hasta el cierre; y los menores diferidos de las tareas (`.superpowers/sdd/2026-11-14-frente-e-entrega-3-scorm/progress.md`, líneas «minor (deferred)»).

**Pruebas de la rama (2026-11-14, tras la ola de arreglos de la revisión final):** backend `./mvnw -B -q test` **4611 pruebas, 0 fallos** (`scorm` + `ModularityTest` 237/0); Worker `pnpm test` 36/36, `typecheck` y `dry-run` limpios; frontend `pnpm vitest run` 466 archivos / 5273 pruebas, `typecheck`, `lint` y `build` OK (`/tenant/courses/[id]` 323/323 KB, `/learn` 291/300, reproductor < 289). La e2e no se repitió tras esa ola; el resultado de abajo es el de la Tarea 14.

**Pruebas de la rama (2026-11-14, Tarea 14):**
- **e2e completa** (Chromium de Playwright, backend de la rama en el perfil dev con Flyway V57, base Postgres desechable en :55432, MinIO local en :59000 como almacén, credenciales de plataforma, `SETTINGS_MASTER_KEY` y `APP_QUIZ_TICK=PT5S`; contenido por el espejo `SCORM_CONTENT_BASE_URL=http://localhost:8080/api/dev/scorm` con una `SCORM_SIGNING_KEY` de prueba; entorno desmontado al terminar): **126 pruebas, 124 pasan / 2 fallan / 0 omitidas** — `chromium` 49/1 (con las 2 de `scorm.spec.ts`), `mobile` 73/1 (con las 5 nuevas de SCORM) y `video-service` 2/0. Las dos fallas son ajenas y pasan solas: `site-home` «an image uploaded through the editor…» (axe `target-size` con un botón tapado a medias bajo carga; sola 3/3) y la de 320 px «aula: vídeo» (axe `aria-prohibited-attr` **dentro del `iframe` de YouTube**, marcado de un tercero; sola 2/2). Una primera corrida sin `SETTINGS_MASTER_KEY` dio además 500 en los ajustes de plataforma (Bunny, SSO, servicio de vídeo): falta del entorno, no del código.
- **Nuevas:** `scorm.spec.ts` — el profesor sube `dos-modulos-2004` desde el diálogo de «Recursos de aprendizaje», ve «Procesando el paquete…», en «Paquete» «Listo», «SCORM 2004» y los dos módulos, prueba la vista previa y publica; la estudiante avanza (con `Commit`), anota sin `Commit`, sale por «Volver al aula» (la e2e espera el `PUT` con `terminate`, `cmi.exit=suspend` y `session_time` **después** de desmontarse el reproductor) y al entrar de nuevo retoma en «Página 2» con la nota; termina los dos módulos desde el índice (respuesta `attemptFinished`, nota 7), «Revisar» abre en modo revisión; 7,00 en el calificador y «7,00 de 10» en «Mis notas»; «Resultados» con «Terminado», el detalle por módulo (80 %, 1 min; 60 %, 30 s: el tiempo no se cuenta dos veces) y el CSV (BOM, cabecera y `Terminado;1;"7,00";"1,50";…`); `una-12` (1.2, `score.raw` 85 sin rango) termina con 8,5 en el aula y 8,50 en el calificador. axe en cada pantalla propia sin el `iframe` (`expectAccessible(page, {exclude: ['iframe']})`). A 320 px: el panel del personal (configuración, paquete y resultados), el diálogo «Paquete SCORM», la vista de la estudiante y el reproductor (aviso de pantalla pequeña, índice arriba y plegado, y desplegado). Paquetes de prueba propios en `frontend/e2e/fixtures/scorm/`, comprimidos al vuelo por `e2e/support/zip.ts`.
- **Hallazgo de la e2e (arreglado en esta tarea):** el reproductor **no cargaba nunca en desarrollo**: el BFF reenvía el host sin puerto (`normalizeHost`), el backend firmaba el origen `http://<slug>.localhost` y el navegador, en `http://<slug>.localhost:3000`, rechazaba el `frame-ancestors` y el `postMessage` de la contenedora (se quedaba en «Abriendo el contenido…»). En producción no pasa (sin puerto). Arreglo: `app.scorm.aula-port` (`SCORM_AULA_PORT`, `3000` en `application-dev.yml`), que `AulaOrigin.of(host, puerto)` aplica solo a hosts locales sin puerto; prueba `AulaOriginTest.localHostWithoutPortTakesTheConfiguredAulaPort`.
- **Comprobado en el navegador real lo que la Tarea 12 dejó pendiente:** salir por la navegación de la aplicación entrega el último `terminate` del módulo (Chromium).
- **La vuelta atrás de arriba se ejecutó** sobre la base desechable tras la e2e (17 actividades SCORM de 14 instituciones): con un rol sin `BYPASSRLS` aborta en la primera guarda; con el superusuario borra todo, deja 17 filas apartadas y confirma; el SQL de vuelta las reinserta y borra la tabla.
- Backend: `scorm` + `ModularityTest` 228 / 0 tras el arreglo; la suite completa la corre el coordinador con la revisión final de la rama.

## 48. Cobros robustos, ficha del curso más ligera y salidas en cuestionarios (`v2.8.0`, sin migración)

ADR [[0121-relleno-de-ventas-perdidas-de-paypal-en-el-repaso]] y [[0120-respaldo-programado-cae-a-solo-datos-si-los-archivos-no-caben]]. **Sin migración** (Flyway sigue en V57) **ni variables nuevas.**

**Orden:** `deploy.sh v2.8.0 --yes` en `tmux` en el CT 103 (respaldo `pre-deploy-v2.8.0`, ahora antes del checkout y también a R2) → Workers `make deploy-workers YES=1` desde el árbol limpio de la etiqueta (cambian el frontend y el admin; el Worker SCORM no).

**Qué vigilar:**
- **`WARN` «… recuperada por el repaso (no llegó su webhook)»** en los registros de `app`: una venta de PayPal entró por el relleno y no por su webhook. Alguna aislada es normal (PayPal pierde webhooks); muchas seguidas apuntan a que el webhook no llega (revisar «Registrar webhook» en `/console/settings/paypal`, el WAF delante de `api.` y `paypal_event`).
- **`WARN` «Transacción … sin registrar aquí (…): no se recupera, revisar»:** una transacción no `COMPLETED`, en otra moneda o sin hora; revisar a mano en PayPal.
- **`WARN` «Relleno de ventas: 5 caídas seguidas de PayPal, se pausa»:** PayPal no responde; el repaso no vence nada mientras tanto.
- Con el respaldo programado: el aviso de «solo datos» si los archivos superan el tope (ADR-0120).

**Humo sin sesión:** readiness de la API 200; `testing` `/login` 200 con «Entrar con Google» y «Entrar con Microsoft»; `/privacidad` y `/terminos` 200 con la fecha 16 de noviembre de 2026; webhook de PayPal sin firma 401.

**Con sesión (pendiente, junto con §38–§47):** en un curso, «Editar contenido» abre el editor (carga diferida); en un cuestionario, la vista previa de quien tiene un intento real propio en curso muestra «Abrir mi intento»; con la sesión caída a mitad de un intento, «Volver a entrar» devuelve al intento con las respuestas.

**Vuelta atrás:** `rollback.sh` a `v2.7.0` (sin migración: no hace falta restaurar la base).

## 49. Riesgos de producción: topes, pagos tardíos, reuniones e índices en una réplica (`v2.9.0`, sin migración)

**Sin migración** (Flyway sigue en V57) **ni variables nuevas.** `SessionTryLock` usa un candado consultivo de sesión en una conexión propia: exige conexión directa a Postgres (hoy `postgres:5432`, sin pooler); si algún día se pone PgBouncer delante, tiene que ir en modo sesión.

**Orden:** `deploy.sh v2.9.0 --yes` en `tmux` en el CT 103 (respaldo `pre-deploy-v2.9.0`) → Workers `make deploy-workers YES=1` desde el árbol limpio de la etiqueta (cambia el frontend; el admin y el Worker SCORM no, se redespliegan igual).

**Qué vigilar:**
- **429 en `/api/auth/login`:** ahora solo tras 20 fallos por IP y minuto; si aparecen con ingresos correctos, revisar que la IP del cliente llegue bien (cabecera de Cloudflare).
- **`INFO` «… cobrado después del fallo: no se marca el pago atrasado»** en `paypal_event`: un `PAYMENT.FAILED` llegó tras un cobro bueno. **`WARN`** al consultar las transacciones: PayPal no respondió y se aplicó el fallo como antes.
- **Minutos de reunión:** el consumo del mes no debería saltar al doble en reuniones con fin repetido.
- **`INFO` «Candado … no disponible» / «Sin conexión para el candado …»:** la tarea de índice se salta esa vuelta (la siguiente la retoma).

**Humo sin sesión:** readiness de la API 200; `testing` `/login` 200; webhook de PayPal sin firma 401 (y ya no 429 tras una ráfaga de 401 por debajo de 60 por minuto).

**Con sesión (pendiente, junto con §38–§48):** con un intento de cuestionario abierto y respuestas sin enviar, «Cerrar sesión» muestra el aviso; «Cancelar» mantiene la sesión.

**Vuelta atrás:** `rollback.sh` a `v2.8.0` (sin migración: no hace falta restaurar la base).

## 50. Reembolsos perdidos de membresías (`v2.10.0`, sin migración)

ADR [[0122-repaso-de-reembolsos-perdidos-de-membresias]]. **Sin migración** (Flyway sigue en V57) **ni variables nuevas.** Solo cambia el backend: los Workers no se redespliegan.

**Orden:** `deploy.sh v2.10.0 --yes` en `tmux` en el CT 103 (respaldo `pre-deploy-v2.10.0`).

**Qué hace:** a los 30 min del arranque y luego cada 24 h, en una sola réplica (`SessionTryLock` `billing:lost-refunds`), consulta en PayPal (`GET /v1/payments/sale/{id}`) cada cobro de membresía aún `COMPLETED` de los últimos `hold_days` + 7 días.

**Qué vigilar:**
- **`WARN` «Reembolso de la venta … recuperado por el repaso (no llegó su webhook)»:** un reembolso entró por el repaso. Alguno aislado es normal; muchos apuntan a que el webhook no llega (revisar `/console/settings/paypal`).
- **`WARN` «… reembolsada en parte en PayPal sin su webhook …» o «… en estado «…» en PayPal: revisar a mano»:** revisar en PayPal y, si procede, un `ADJUSTMENT` en el libro mayor. Se repite cada día mientras el cobro siga en la ventana.
- **`WARN` «Reembolsos perdidos: N caídas seguidas de PayPal»:** PayPal no responde; la pasada se corta y sigue al día siguiente.

**Humo sin sesión:** readiness de la API 200; webhook de PayPal sin firma 401.

**Vuelta atrás:** `rollback.sh` a `v2.9.0` (sin migración: no hace falta restaurar la base). Un reembolso ya aplicado por el repaso queda aplicado (es el mismo asiento que habría hecho el webhook).

## 51. Cierre de pendientes diferidos (`v2.11.0`, **V58 aditiva**)

**Migración V58** (`-- compat: additive`): columna anulable `quiz_override.reminder_sent_at`, índice parcial `quiz_override_close_idx` y un relleno acotado por institución (marca avisadas las excepciones de cuestionarios ya recordados cuyo cierre cae en las próximas 24 h). `rollback.sh` admitido: el backend anterior ignora la columna.

**Orden:** `deploy.sh v2.11.0 --yes` en `tmux` en el CT 103 (respaldo `pre-deploy-v2.11.0`; Flyway V57 → V58) → Workers desde el árbol limpio de la etiqueta con **`make deploy-workers YES=1 WORKERS=scorm`** (frontend, admin y el Worker SCORM, que ahora sondea con `HEAD` el archivo de inicio).

**Qué vigilar:**
- Recordatorios de cuestionarios: uno por persona y cierre (excepciones incluidas).
- Envío automático: si hubiera más de 500 intentos vencidos en un minuto, el resto sale el minuto siguiente con su hora límite.
- Calificador: un curso puede activar la aprobación sin tarea obligatoria si algo cuenta para la nota.
- SCORM: un 403 al guardar muestra «Ya no tienes acceso…» sin reintentar; un módulo sin archivo de inicio avisa en lugar de quedar en blanco.

**Humo sin sesión:** readiness 200; `testing` `/login` 200; webhook de PayPal sin firma 401; `HEAD` del reproductor SCORM con una ruta sin token válido no da 405.

**Con sesión (pendiente, con §38–§50):** banco de preguntas (importar, plurales, borrar con el foco), calificador (pestaña en la URL, plantilla, historial de un ítem borrado), un paquete SCORM en el aula.

**Vuelta atrás:** `rollback.sh` a `v2.10.0` (V58 aditiva: no hace falta restaurar la base).


## 52. Camino caliente del backend (`v2.12.0`, **V59 aditiva**)

ADR [[0123-lecturas-con-cache-sin-transaccion-y-argon2-con-tope]]. **Solo cambia el backend**: los Workers no se redespliegan. **Sin variables nuevas.**

**Migración V59** (`-- compat: additive`): índice `quiz_attempt_item_user_idx (item_id, user_id)`. Es un `CREATE INDEX` normal dentro de la transacción de Flyway: mientras se crea no se puede escribir en `quiz_attempt` (sí leer). Con la tabla pequeña es instantáneo; si llegara a tener millones de filas, desplegar fuera de horario de exámenes. `rollback.sh` admitido: el backend anterior ignora el índice.

**Orden:** `deploy.sh v2.12.0 --yes` en `tmux` en el CT 103 (respaldo `pre-deploy-v2.12.0`; Flyway V58 → V59).

**Qué cambia:**
- Resolver la institución por el host y comprobar un permiso ya decidido no toman conexión del pool; solo al fallar la caché (60 s).
- `/api/auth/me`: las capacidades se resuelven en lote y quedan en caché por persona.
- Un cambio de rol descarta solo las decisiones de esa persona; la otra réplica lo ve con hasta 60 s de retraso, como antes.
- El ingreso calcula Argon2 sin transacción abierta y hay un tope de cálculos simultáneos (`max(2, núcleos que ve la JVM)`).

**Qué vigilar:**
- Conexiones activas del pool (`hikaricp.connections.active` en `/actuator/metrics`, o `pg_stat_activity`) en hora de clase: deben bajar frente a `v2.11.0`.
- Un permiso recién quitado o dado que tarda más de 60 s en aplicarse apuntaría a un fallo de la invalidación.
- Ingresos lentos con la CPU libre apuntarían al tope de Argon2 (no debería notarse: el tope es el número de núcleos).

**Humo sin sesión:** readiness de la API 200; `testing` `/login` 200; un ingreso con credenciales falsas en una institución responde 401 (no 5xx); webhook de PayPal sin firma 401.

**Con sesión (pendiente, con §38–§51):** entrar con una cuenta real, navegar (carga `/api/auth/me`), matricular a alguien y comprobar que ve el curso al momento.

**Vuelta atrás:** `rollback.sh` a `v2.11.0` (V59 aditiva: no hace falta restaurar la base).

## 53. Hash de contraseñas fuera de la transacción y tope configurable (`v2.12.1`, sin migración)

ADR [[0124-el-hash-se-prepara-antes-de-abrir-la-transaccion]]. **Solo cambia el backend**: los Workers no se redespliegan. **Sin migración.**

**Orden:** `deploy.sh v2.12.1 --yes` en `tmux` en el CT 103 (respaldo `pre-deploy-v2.12.1`; Flyway se queda en V59).

**Variable nueva, opcional:** `APP_SECURITY_PASSWORD_HASH_CONCURRENCY` en el `.env` de `infra/` (ya declarada en `compose.prod.yml` para `app`). Cuántos Argon2 a la vez calcula cada réplica; cada uno ocupa 16 MiB y un núcleo.
- Sin fijar o `0`: automático, los núcleos que ve la JVM, nunca menos de 2 ni más de 8. En el CT 103 (48 núcleos visibles) son **8** por réplica; antes eran 48.
- `platform-app` usa siempre el automático.
- El valor efectivo sale al arrancar: `docker logs <contenedor> 2>&1 | grep "Hash de contraseñas"` → «hasta N cálculos a la vez».

**Qué cambia:**
- El hash de la contraseña se calcula antes de abrir la transacción en: alta de una cuenta desde administración, cambio de contraseña del perfil, enlace de restablecimiento o de bienvenida, alta pública de membresía.
- La clave de la automatrícula se comprueba fuera de la transacción; la matrícula con clave hace dos transacciones cortas en vez de una.
- Al crear una cuenta, una contraseña que no cumple la política se rechaza antes de mirar si el correo ya existe.

**Qué vigilar:**
- Ingresos o matrículas con clave lentos con la CPU libre: el tope se queda corto; subir `APP_SECURITY_PASSWORD_HASH_CONCURRENCY` y recrear `app`.
- CPU de `app` pegada al 100 % en una entrada masiva: bajarlo.
- Conexiones activas del pool durante una matrícula masiva con clave: no deben llegar al máximo.

**Humo sin sesión:** el de §52, y la línea «Hash de contraseñas (Argon2): hasta 8 cálculos a la vez» en el log de las dos `app` y de `platform-app`. Un enlace de restablecimiento inventado, por el BFF de una institución (`POST https://<institución>/bff/auth/password-reset/confirm`), responde 401 `TOKEN_INVALID`; no probarlo contra el dominio de la API con otra cabecera `Host`: ahí contesta Caddy con 200 vacío sin llegar al backend.

**Con sesión:** crear una cuenta desde administración y entrar con ella; cambiar la contraseña desde el perfil; pedir «¿Olvidaste tu contraseña?» y completar el enlace; poner clave a la automatrícula de un curso y matricularse con una clave mala (rechazo) y con la buena.

**Vuelta atrás:** `rollback.sh` a `v2.12.0` (sin migración).

## 54. Cobros con PagoPlux (módulo `pagoplux`, **V60 a V63 aditivas**)

Spec `docs/superpowers/specs/2026-11-18-pagoplux-diseno.md` (autoridad) y plan `docs/superpowers/plans/2026-11-18-pagoplux.md` (Plan 1, tareas 1–16; la 17 es el sandbox). ADR [[0125-pagoplux-procesador-principal-junto-a-paypal]] (**propuesta**: las preguntas P0 a PagoPlux siguen sin respuesta). Rama `claude/pagoplux-integration-3f6602`. **PayPal no cambia.**

**Ola 1 de correcciones** (revisión independiente de `main`, 2026-11-19; rama `claude/pagoplux-ola1-correcciones`, desplegada como `v2.14.0`; plan `docs/superpowers/plans/2026-11-19-pagoplux-ola1.md`; ADR [[0131-pagoplux-cuarentena-y-pago-en-curso]]): datos libres del Paybox saneados, **cuarentena** de los avisos autenticados que no se pueden leer (**V61**, §54.4), cuarta lista de la bandeja (§54.5) y 409 `PAYMENT_IN_PROGRESS` al recargar `/pagar` con un pago en curso (§54.5). Siguen pendientes hasta el sandbox: importe distinto, colisión de `id_transaccion` entre entornos, reembolso manual y fin del acceso, y el script del Paybox en el origen de la institución.

**Ola 2 de correcciones** (2026-11-19; rama `claude/pagoplux-ola2-bandeja`, **fusionada y desplegada en producción el 2026-11-19 como `v2.15.0`** (PagoPlux sigue apagado), Y por funciones nuevas y migración aditiva; plan `docs/superpowers/plans/2026-11-19-pagoplux-ola2.md`; ADR [[0132-pagoplux-reconciliacion-desde-la-bandeja]]): **V62** (§54, abajo), las acciones de la bandeja «**Registrar aviso**» (una fila de cuarentena `PAGADO` pasa a ser un aviso sin casar) y «**Enviar a revisión**» (un pedido `CLAIMED` atascado), los `PAGADO` en cuarentena **fijados arriba** de «Avisos con otro estado» y cuatro menores de los datos del pagador. **El procedimiento del operador paso a paso, el despliegue y los límites están en §54.9.** Siguen esperando al sandbox las mismas cuatro cosas de la ola 1 (I2, I4, I7, I8).

**Ola 3 de correcciones** (2026-11-19; rama `claude/pagoplux-ola3-bandeja`, **desplegada en producción como `v2.16.0` el 2026-11-20 (en `main` desde `ef154325`); PagoPlux sigue apagado**; etiqueta **`v2.16.0`**, Y por funciones nuevas y migración aditiva; plan `docs/superpowers/plans/2026-11-19-pagoplux-ola3.md`; ADR [[0134-pagoplux-anular-registro-y-descartar-cuarentena]]): **V63** (§54, abajo) y las dos acciones de bandeja que la ola 2 dejó mitigadas con documentación: «**Anular registro**» (deshace un aviso registrado con el id o el importe equivocados y reabre su fila de cuarentena para registrarla de nuevo: corregir es anular y registrar otra vez) y «**Descartar**» una fila de cuarentena que no corresponde a un cobro real (con nota, auditado). «Descartar» un aviso registrado a mano pasa a ser 409 y «Vincular» responde 409 si el aviso se anuló mientras tanto. **Los procedimientos del operador (A y C) están en §54.9 y el despliegue, los límites y las comprobaciones en §54.10.** Siguen esperando al sandbox las mismas cosas (I2, I4, I7, I8). El huérfano del cobro tardío de PayPal, que esta ola dejó como la siguiente pieza, está **construido en la rama `claude/paypal-cobro-tardio-huerfano`** (apilada sobre esta, fusionada con ella a `main` el 2026-11-20 y desplegada con ella como `v2.16.0`; ADR [[0135-paypal-cobro-huerfano-sobre-membresia-cerrada]], §56).

**Qué hace:** un segundo procesador, PagoPlux (Ecuador, USD, tarjeta), para **un establecimiento de toda la plataforma**. Cubre paquetes de créditos, planes de la institución y membresías de miembros, los tres como **pago único por periodo prepago**: no se renuevan solos (la renovación automática es el Plan 2, cuando PagoPlux entregue su API); se paga otra vez con «Renovar» o «Elegir» y los avisos de vencimiento llevan al enlace. El flujo: el servidor crea un **pedido** (`payment_intent`, con el importe fijado por él) → `/pagar` carga el Paybox de PagoPlux → el navegador **reclama** el `id_transaccion` que le entrega el Paybox → **liquida únicamente el aviso (webhook) autenticado de PagoPlux**, con el mismo importe y la misma identificación del pagador. El navegador nunca concede nada. Un aviso que no se puede casar con un pedido queda en la bandeja del portal.

**Migración V60** (`-- compat: additive`, `V60__pagoplux.sql`): tablas globales `payment_intent` (pedido; de la identificación solo se guarda un HMAC, nunca nombre, teléfono, dirección ni correo) y `pagoplux_event` (aviso recibido, único por `(transaction_id, state)`); en `billing_payment` las columnas `provider` (`PAYPAL` por defecto) y `external_ref` más el índice único `(provider, external_ref)` (los pagos PagoPlux dejan `paypal_sale_id` en NULL: los repasos de PayPal los saltan solos); el origen `PAGOPLUX` en los `CHECK` de `source` de `tenant_subscription`, `member_subscription` y `tenant_credit`. Nada de PayPal se toca. Con PagoPlux apagado (por defecto) el backend anterior arranca y funciona contra este esquema: **`rollback.sh` está admitido solo mientras no exista ninguna fila `PAGOPLUX`, y eso incluye las de los pagos de prueba del sandbox** (§54.7).

**Migración V61** (`-- compat: additive`, `V61__pagoplux_rejected_notice.sql`, ola 1): una sola tabla global, `pagoplux_rejected_notice`, la **cuarentena** de los avisos autenticados pero ilegibles (§54.4). Sin `tenant_id` ni RLS (como `pagoplux_event`: la lista el portal de plataforma), con un índice por `received_at DESC` y **sin índice único** (un reenvío es otra fila). Guarda solo el motivo (`reason`: `EMPTY_BODY`, `BODY_TOO_LARGE`, `NOT_JSON`, `NOT_AN_OBJECT` o `INVALID_FIELDS`), los **nombres** de los campos que fallan (`failing_fields`, p. ej. `state,amount`), el `id_transaccion` y el `state` **saneados** si se pudieron leer (solo `[A-Za-z0-9_ -]`, hasta 128 y 32 caracteres), el importe en centavos si era un número válido y el tamaño del cuerpo; los `CHECK` de la tabla rechazan texto libre. **Nunca el cuerpo, ni nombre, ni identificación, ni datos de tarjeta, ni el `token`.** **Retroceso (N-1):** el backend anterior no conoce la tabla ni la lee ni la escribe, así que arranca y funciona contra este esquema; la **comprobación previa de §54.7 no cambia** (una fila de cuarentena no es dinero cobrado ni concede nada, y no cuenta entre las cinco cifras). Pero **la tabla y sus filas persisten tras un `rollback.sh`** (el retroceso no borra nada), y con la imagen anterior un aviso ilegible vuelve a ser un 401 que no se guarda: se pierde esa red de seguridad.

**Migración V62** (`-- compat: additive`, `V62__pagoplux_rejected_notice_resolved.sql`, ola 2): una sola columna nueva y nula, `resolved_at timestamptz`, en `pagoplux_rejected_notice` (nula = sin resolver). La fija «Registrar aviso» (§54.9) en la misma transacción que bloquea la fila (`FOR UPDATE`) y crea el aviso; una fila resuelta sale de la lista de la bandeja pero **la tabla la conserva**. Sin índice nuevo (la consulta de la bandeja ordena las `PAGADO` primero y después por fecha, con `LIMIT`: un top-N sobre las filas sin resolver; con el volumen esperado, que solo crece con avisos autenticados ilegibles, un índice no se justifica y, si crece, va con la retención en una migración propia: backlog), sin RLS y sin cambiar privilegios, como V61. **Retroceso (N-1):** el backend anterior no conoce la columna (sigue insertando sin ella, V61 no la pide, y lee por nombre de columna), así que arranca y funciona contra este esquema; lo que cambia en la práctica está en §54.7.

**Migración V63** (`-- compat: additive`, `V63__pagoplux_rejected_notice_links_and_discards.sql`, ola 3): dos columnas nuevas y **nulas** en `pagoplux_rejected_notice`. `registered_event_id uuid REFERENCES pagoplux_event (id) ON DELETE SET NULL`: el aviso que **creó** «Registrar aviso» desde esa fila (solo se escribe cuando crea el aviso, no cuando ya existía uno), que es lo que permite a «Anular registro» reabrir exactamente esa fila; si el aviso se borra queda nulo. `discard_note text` (`CHECK` de 1 a 500 caracteres cuando existe): la nota de quien descartó la fila, texto libre que **solo se lee por SQL** (ni la API ni la bandeja ni la auditoría la exponen). **Cómo se lee una fila resuelta (`resolved_at` no nulo):** con `registered_event_id` ⇒ la registró «Registrar aviso» y ese es su aviso (mientras exista); con `discard_note` ⇒ se descartó desde la bandeja; **sin ninguna de las dos** ⇒ ya existía el aviso de esa transacción (`created=false`) o la cerró a mano el SQL de la ola 2. Sin índice nuevo, sin RLS y sin cambiar privilegios, como V61 y V62. **Retroceso (N-1 = `v2.15.0`):** el backend anterior no conoce las columnas (nombra las que usa en cada consulta, no hay `SELECT *`), así que arranca y funciona contra este esquema; lo que cambia en la práctica está en §54.7.

Comprobación de las migraciones (sobre una copia, o tras desplegar):

```sql
SELECT max(version::int) FROM flyway_schema_history WHERE success;                       -- 63 (62 hasta la ola 2)
SELECT to_regclass('payment_intent'), to_regclass('pagoplux_event'), to_regclass('pagoplux_rejected_notice');   -- las tres existen
SELECT provider, count(*) FROM billing_payment GROUP BY provider;                         -- todo PAYPAL: los anteriores quedan con el valor por defecto
SELECT relname, relrowsecurity FROM pg_class WHERE relname IN ('payment_intent','pagoplux_event','pagoplux_rejected_notice');   -- sin RLS a propósito (registro de dinero y cuarentena que lista el portal)
SELECT column_name, is_nullable FROM information_schema.columns WHERE table_name = 'pagoplux_rejected_notice' AND column_name = 'resolved_at';   -- una fila, nullable (V62)
SELECT count(*) FROM pagoplux_rejected_notice WHERE resolved_at IS NOT NULL;                     -- 0 al desplegar: nada está resuelto hasta que alguien registre un aviso
SELECT column_name, is_nullable FROM information_schema.columns WHERE table_name = 'pagoplux_rejected_notice' AND column_name IN ('registered_event_id', 'discard_note');   -- dos filas, ambas nullable (V63; con solo V62 devuelve 0 filas)
SELECT count(*) FROM pagoplux_rejected_notice WHERE registered_event_id IS NOT NULL OR discard_note IS NOT NULL;   -- necesita V63 (con solo V62 falla con «column … does not exist», sin efecto): 0 al desplegar, nada se registra ni se descarta hasta que alguien lo haga con la ola 3
SELECT confdeltype FROM pg_constraint WHERE conrelid = 'pagoplux_rejected_notice'::regclass AND contype = 'f';   -- una fila: n (ON DELETE SET NULL, V63; con solo V62 devuelve 0 filas)
```

### 54.1 Variables y propiedades

| Variable | Valor por defecto | Uso |
|---|---|---|
| `APP_PAGOPLUX_HASH_PEPPER` | vacía (**obligatoria antes de activar PagoPlux**) | Pimienta del HMAC de la identificación (cédula/RUC) del pagador (`app.pagoplux.hash-pepper`). Declarada en `app` **y** `platform-app` (`infra/compose.prod.yml`; el portal no deja activar si el proceso que atiende `/api/platform/**` no la ve) y en `infra/.env.example`; el valor va solo en `/opt/aulasvirtuales-env/.env`. Generarla **una vez** con `openssl rand -hex 32` y guardar una copia fuera del servidor. **No rotarla a la ligera:** invalida los hashes ya guardados y los pedidos abiertos dejarían de coincidir con su aviso; solo cambiarla sin pedidos abiertos. Sin ella PagoPlux no se ofrece aunque el interruptor esté activado, el portal responde 422 `PAGOPLUX_INCOMPLETE` y un aviso que trae `clientID` recibe 500 (no se puede calcular el hash; PagoPlux debe reintentar). |
| `SETTINGS_MASTER_KEY` | (obligatoria) | Ya existente: cifra el secreto del webhook (`pagoplux.webhook_client_secret`) como el de PayPal. |
| `PUBLIC_API_BASE_URL` | `https://api.${APP_BASE_DOMAIN}` | Ya existente: de ella sale la URL del webhook que muestra el portal (`<base>/api/webhooks/pagoplux`). |
| `PAGOPLUX_ORIGINS` | `https://apipre.pagoplux.com` (API del sandbox; desde `v2.16.1`) | **Variable del Worker** `aulasvirtuales-frontend` (`vars` de `frontend/wrangler.jsonc`), no del backend. Orígenes `https` extra (comas o espacios) de la CSP de `/pagar`, además de los fijos: Paybox de sandbox y producción (`https://sandbox-paybox.pagoplux.com`, `https://paybox.pagoplux.com`) y `https://code.jquery.com`. Se añaden a `script-src`, `style-src`, `font-src`, `img-src`, `connect-src`, `frame-src` y `form-action`, **solo en `/pagar`**; lo que no sea `https` estricto se descarta. **Confirmado en el sandbox (2026-11-20):** el script del Paybox llama desde la página a `https://apipre.pagoplux.com` (`/secv1/session/token` y `/estv1/establishment/…`) y sin ese origen en `connect-src` el botón «Pagar» no hace nada (consola: «violates the following Content Security Policy directive: connect-src»); el iframe del Paybox (`sandbox-paybox.pagoplux.com/paybox.html`) ya estaba permitido. **Segunda violación (mismo día):** el script escribe `<button id="closeBotton" onclick="Data.closeModal()">` y la CSP bloqueaba ese manejador en línea (la «X» no cerraba el modal); desde `v2.16.2` `/pagar` lleva `script-src-attr 'unsafe-hashes' 'sha256-TkxbG2MFB2GW2QBUmlyYvNXBLchfUSJQx/NFyEDeoQc='` (`PAYBOX_INLINE_HANDLER_HASHES` en `frontend/src/lib/security/csp.ts`), sin `'unsafe-inline'`; si PagoPlux cambia el texto del atributo, se añade el hash nuevo. **Tercera violación (mismo día):** con una tarjeta que pide 3DS el iframe del Paybox se navega a sí mismo (`PaymentCard.js`: `<form id="step_up_form" method="POST" target="_self">`) al desafío de Cardinal y la `frame-src` de ESTA página (la del padre) lo bloqueaba: Chrome mostraba «This content is blocked. Contact the site owner to fix the issue.» justo después de «Completar Pago»; desde `v2.16.3` `/pagar` añade `https://*.cardinalcommerce.com` **solo a `frame-src`** (`PAYBOX_FRAME_ORIGINS`). Los marcos anidados de Cardinal (recolección de datos del dispositivo y desafío del banco) cuelgan del Paybox y los gobierna su propia política (PagoPlux la publica en modo solo informe: `*.oppwa.com`, `*.cardinalcommerce.com`, `*.cardinaltrusted.com`, `tst.kaptcha.com`, `lookup.binlist.net`, `*.ipfind.com`). **El host de la API de producción no se conoce** (el script de producción está ofuscado): al pasar a modo `prod` se confirma con la consola y se añade aquí. Se sigue iterando hasta cero violaciones en tarjeta, OTP y 3DS (§54.2, punto 6). |

Propiedades sin variable en el compose (valores por defecto; Spring las lee como variable de entorno por enlace relajado, p. ej. `APP_PAGOPLUX_INTENT_TTL`): `app.pagoplux.require-identification-match=true` (la identificación del aviso debe coincidir con la del pedido), `intent-ttl=PT2H` (vida de un pedido `PENDING`), `settling-retry-after=PT2M` (espera antes de reintentar una liquidación a medias), `intents-per-hour-checkout=10` (planes y paquetes por institución y hora), `intents-per-hour-membership=200`, `intents-per-hour-per-ref=5` (por propósito y referencia de la institución, mirado antes que los otros dos: un anónimo con un solo id de alta no agota el cupo de membresías de la institución; los tres topes deben ser ≥ 1 o la aplicación no arranca), `stuck-claimed-after=PT15M` y `stuck-settling-after=PT30M` (desde cuándo la bandeja lista un pedido `CLAIMED` o `SETTLING` como atascado). `app.pagoplux.expiry-delay=PT5M` es la cadencia del job (`IntentExpiryJob`) que caduca los pedidos `PENDING` vencidos y reintenta las liquidaciones a medias y los avisos sin cerrar: corre solo en las réplicas de `app` (en `platform-app` las tareas periódicas están apagadas), una réplica a la vez con un candado consultivo de sesión de Postgres, así que exige, como el repaso de PayPal (§20.3), una conexión directa o en modo sesión (no PgBouncer en modo transacción; el compose actual conecta directo).

### 54.2 Orden de puesta en marcha

1. **Antes de desplegar:** fijar `APP_PAGOPLUX_HASH_PEPPER` en `/opt/aulasvirtuales-env/.env` (puede ir en la misma entrega: aunque falte, V60 a V63 y el resto arrancan; solo no se podrá activar).
2. **Backend** (`deploy.sh <etiqueta> --yes` en `tmux` en el CT 103; respaldo `pre-deploy-<etiqueta>` automático; Flyway V59 → V60 → V61 → V62 → V63; desde `v2.14.0` solo V61 → V62, §54.9; desde `v2.15.0` solo V62 → V63, §54.10). Comprobar `max(version)` = 63 y 0 `ERROR` en `app` ×2 y `platform-app`.
3. **Workers** después del backend, **los dos**: `make deploy-workers YES=1` (`aulasvirtuales-frontend` lleva `/pagar`, el selector de medio de pago, las altas de `/unirse` y «Renovar»; `aulasvirtuales-admin` lleva los ajustes y la bandeja del portal). No hace falta el Worker de SCORM ni el de vídeo.
4. **Humo sin sesión** (§54.5). PagoPlux sigue apagado: nada cambia para los usuarios.
5. **Dónde certificar: preferiblemente en un entorno de staging con su propia base**, no en producción. **El modo sandbox no es un entorno aparte:** el interruptor y el modo son de **toda la plataforma** y nada registra si un pago fue de sandbox o real, así que en la base de producción **cualquier pago con una tarjeta de prueba concede derechos reales** (el paquete, el plan o la membresía) y suma **saldo real en el libro mayor** de la institución que lo hizo, que luego podría pedir un retiro. No hay lista de instituciones permitidas en el código. Si no queda más remedio que certificar sobre producción: (a) una **institución de pruebas dedicada**, creada para esto y dada de baja al terminar; (b) una **ventana acordada** y anunciada, con PagoPlux encendido solo durante ella y apagado al cerrarla; (c) **nadie más pagando** en esa ventana (con PagoPlux activo todas las instituciones ven «Pagar con PagoPlux» y en sandbox sus pagos serían de prueba pero con efectos reales); (d) al terminar, revisar el saldo y los derechos de la institución de pruebas. Activar en el portal (§54.3) y registrar el webhook de sandbox en PagoPlux (§54.4). **Desde el primer pago de prueba sobre producción ya no se puede retroceder de imagen** (§54.7): crea filas `PAGOPLUX` de verdad.
6. **Certificación en el sandbox de PagoPlux (tarea 17 del plan):** matriz de 25 tarjetas, OTP (Diners) y 3DS (Visa), conciliación con el panel y checklist web de 16 requisitos; confirmar los supuestos de §54.6 y ajustar `PAGOPLUX_ORIGINS`. Si se hace sobre producción, **cada pago de esta matriz deja filas `PAGOPLUX` en la base de producción**: a partir de ahí manda la comprobación previa de §54.7 antes de cualquier `rollback.sh`.
7. **Producción:** modo `Producción` con las credenciales y el correo reales del establecimiento y **credenciales de webhook distintas de las de sandbox** (otro Client ID y otro Client Secret, escritos en el portal al pasar a producción). **Antes del go-live, borrar el webhook de sandbox en el panel de PagoPlux**: si sigue registrado con credenciales que la plataforma acepta, un aviso «PAGADO» del sandbox liquidaría pedidos de producción. Registrar el webhook de producción y hacer una compra real pequeña (paquete) comprobada contra el panel de PagoPlux.

### 54.3 Activar PagoPlux en el portal

`/console/settings/pagoplux` (equivalente por API: `GET/PUT /api/platform/settings/pagoplux` y `POST …/test`). **Activar exige tener todo**; con el interruptor apagado se puede guardar incompleto, y si se enciende sin completar el servidor responde 422 `PAGOPLUX_INCOMPLETE` con la lista `missing` y no guarda nada.

| Dato | Ajuste | Nota |
|---|---|---|
| Modo | `pagoplux.mode` | `sandbox` (pruebas) o `prod`. **Fija los scripts**: sandbox carga `https://sandbox-paybox.pagoplux.com/paybox/index_angular.js` y producción `https://paybox.pagoplux.com/paybox/index_angular.js`; jQuery 3.4.1 siempre de `https://code.jquery.com/jquery-3.4.1.min.js` con SRI. No hay ajuste de URLs: las fija el backend (`PayboxDataBuilder`) y el cargador del navegador solo acepta esos hosts. |
| Correo y nombre del establecimiento | `pagoplux.establishment_email`, `pagoplux.establishment_name` | `PayboxRemail` y `PayboxRename` del Paybox: los del establecimiento registrado en PagoPlux (nombre de hasta 80 caracteres). **Desde la ola 2** el nombre debe llevar al menos una letra o un dígito (si no, el ajuste se rechaza al guardarlo con 422 `VALIDATION`; la respuesta no dice qué ajuste) y, si tras el saneado con que viaja al Paybox se queda vacío (p. ej. `&&&`), la configuración **no está «lista»** y `missing` lo nombra. |
| Webhook: Client ID y Client Secret | `pagoplux.webhook_client_id`, `pagoplux.webhook_client_secret` | El usuario y la clave del Basic Auth con que PagoPlux llamará a la plataforma. Los define quien registra el webhook en el panel de PagoPlux (§54.4) y aquí se escriben **los mismos**. El secreto se guarda cifrado, nunca se devuelve y en blanco conserva el guardado; el ID no admite espacios ni `:` y el secreto tiene de 8 a 256 caracteres. |
| **Tarifas del procesador** | `billing.pagoplux_fee_bp`, `billing.pagoplux_fee_fixed_cents` | **Sin valor por defecto: hay que escribirlas** (puntos básicos 0–2000, 100 = 1 %; centavos fijos por cobro 0–500). Salen del contrato con PagoPlux; el aviso de pago no trae la tarifa, así que la plataforma **siempre la estima** (`fee_estimated`) para calcular la venta neta de las membresías. Una tarifa guardada no se puede vaciar por la API (apagar PagoPlux con el interruptor). |
| Base del impuesto | `billing.pagoplux_tax_mode` | `BASE0` por defecto (todo el importe en base 0 %) o `BASE12` (todo en base 12, IVA incluido en el precio). **Supuesto a confirmar con PagoPlux** (§54.6). El precio de catálogo es siempre el total que ve el pagador. |
| Interruptor | `pagoplux.enabled` | PagoPlux cobra solo con `enabled` **y** la configuración completa **y** la pimienta. |

«Probar configuración» (`POST …/test`) solo revisa lo guardado: **no se conecta con PagoPlux**. Cambios y pruebas quedan en la auditoría del portal (solo claves, nunca valores).

### 54.4 Registrar el webhook en el panel de PagoPlux

- **URL:** la que muestra la pantalla de ajustes (con botón de copiar): `<PUBLIC_API_BASE_URL>/api/webhooks/pagoplux`, p. ej. `https://api.aulasvirtuales.cloud/api/webhooks/pagoplux`. En el panel: **Developers → Web Hook** («Hook para Pago»). Registrarlo solo en la API pública.
- **Autenticación:** usuario y clave = Client ID y Client Secret del §54.3, que se definen en ese mismo formulario del panel. Si no coinciden, la plataforma responde 401 y **ese aviso no se liquida** (y PagoPlux quizá no reintente un 4xx): comprobar con la compra de prueba del sandbox antes de abrir.
- **No pasa por el Worker ni por el BFF:** PagoPlux llama directo a la API pública, así que Caddy debe pasarlo tal cual y, si hay reglas WAF de Cloudflare delante, deben permitir `POST /api/webhooks/pagoplux`. Tope: 60 avisos **rechazados** (4xx) por minuto y por IP (los aceptados no gastan cupo). Desde la ola 1 solo cuentan los **401 por credencial ausente o errónea**: un aviso autenticado pero ilegible responde 200, o 500 si dice `PAGADO` (abajo), y ninguno de los dos gasta cupo (solo cuentan los 4xx), así que una ráfaga de avisos raros ya no deja en 429 a los `PAGADO` legítimos.
- **Respuestas:** 200 aviso aceptado o repetido (idempotente por `(id_transaccion, state)`) **y aviso autenticado pero ilegible, que se guarda en cuarentena** (siguiente punto), **salvo si su `state` legible es `PAGADO`**: entonces se guarda la fila de cuarentena **y se responde 500** (Ruling 6 de la ola 1); 401 **solo** sin credencial válida (falta o es errónea; ese aviso no se guarda); 500 también si falla algo recuperable (base de datos, ajustes no legibles, sin pimienta, **o no se puede guardar la cuarentena**) para que PagoPlux reintente. Topes: cuerpo de 16 KiB, `id_transaccion` de hasta 128 caracteres (se recorta de espacios, igual que el reclamo del navegador) y `state` de hasta 64 (un estado de 33 a 64 caracteres se acepta y se guarda; solo `PAGADO` liquida). El cuerpo no se registra y nunca se guardan nombre, identificación en claro ni datos de tarjeta.
- **Cuarentena (V61).** Un aviso **con la credencial correcta** pero que no se puede aceptar (cuerpo vacío o mayor de 16 KiB, no JSON, no un objeto, un campo obligatorio ausente o de tipo erróneo, `id_transaccion` de más de 128 caracteres o `state` de más de 64) **se guarda como una fila de `pagoplux_rejected_notice` y se responde 200**. Antes era un 401: el aviso se perdía sin rastro y gastaba el cupo por IP; un reintento de PagoPlux no arreglaría un cuerpo ilegible, así que el 200 es lo correcto para todo lo que no es un pago. **Excepción (Ruling 6): si el `state` legible es `PAGADO`** (en cualquier forma de mayúsculas o espacios), el aviso es dinero cobrado: se guarda igual la fila de cuarentena **y se responde 500**, para que PagoPlux **reintente** y, si se corrige el analizador (p. ej. un importe `"7,00"`), el reintento se liquide solo. Cada reintento añade **otra fila** de cuarentena (no hay índice único: aceptado), nunca una liquidación, y un 500 **no gasta el cupo por IP**. Si PagoPlux reintentara sin fin un `PAGADO` que nunca se podrá leer, habría que acotarlo (pregunta del sandbox, §54.5). **Nunca liquida, acredita ni cierra un pedido:** la cuarentena no crea `billing_payment`, ni `tenant_credit`, ni toca `payment_intent` ni `pagoplux_event`. **Qué se guarda:** motivo, nombres de los campos que fallan y, si se pudieron leer, `id_transaccion` y `state` saneados (este cortado a 32 caracteres), el importe en centavos y el tamaño del cuerpo (16385 significa «mayor de 16 KiB»: no se lee más). Un `id_transaccion` que llega como **número JSON** se guarda como texto en la fila (para cotejarlo con el panel), pero la liquidación no lo acepta: el aviso sigue siendo ilegible. **Cómo aparece:** en la lista **«Avisos con otro estado»** de la bandeja del portal (§54.5), con origen «Cuarentena» y el motivo en palabras; un `PAGADO` en cuarentena se resalta como **«Posible pago sin aplicar»**. **Qué hacer:** conciliar contra el panel de PagoPlux por `id_transaccion` e importe; si el cobro existe y el pedido no se liquidó, **desde la ola 2 (`v2.15.0`) se aplica con «Registrar aviso» y «Vincular»** (§54.9, paso a paso: la fila `PAGADO` se convierte en un aviso sin casar y la liquidación deja la traza `billing_payment` y el asiento del libro mayor). Una fila de cuarentena **sigue sin ser un aviso y nada la liquida por sí solo**; antes de la ola 2 había que conceder el paquete, el plan o la membresía por las vías manuales de la plataforma, sin esa traza. Las filas con otro estado que no es `PAGADO` no se registran (no hay dinero que vincular) y, **desde la ola 3**, cualquier fila que no corresponda a un cobro real se **descarta con una nota** («Descartar», §54.9, Procedimiento C). **Un aviso que no es `PAGADO` no se reintenta** (recibió un 200), así que para él **la lista es el único rastro**; un `PAGADO` sí se reintenta (recibió un 500) mientras PagoPlux lo haga, y cada reintento es otra fila con el mismo `id_transaccion`: revisar la lista a diario la primera semana. Una fila de cuarentena **no se puede purgar desde la aplicación** (no hay retención todavía): se resuelve registrándola (una `PAGADO`, con «Registrar aviso», desde la ola 2) o **descartándola con una nota** (cualquiera, desde la ola 3), y en ambos casos sale de la lista y la tabla la conserva (no se pierde la evidencia): la lista muestra como máximo 100 filas de todas las fechas (las `PAGADO` sin resolver primero, §54.5) y lo que no cabe queda solo en la tabla. Si la **base de datos** no puede guardar la fila, el webhook responde **500** y PagoPlux reintenta. **Cada aviso en cuarentena deja un `WARN` en `app`** («Webhook PagoPlux autenticado con un cuerpo inaceptable», con el motivo, los **nombres** de los campos que fallan y el id de la fila, nunca sus valores; si es un `PAGADO`, la frase sigue con «que dice PAGADO … se responde 500 para que PagoPlux reintente»): si aparece, PagoPlux está mandando un formato que no esperamos; el 500 por cuarentena que no se pudo guardar deja otro `WARN` con la misma frase («que no se pudo guardar en cuarentena»).
- **Lo que sabemos del aviso** (manual de PagoPlux): JSON con `amount` (USD, dos decimales), `cardInfo`, `cardIssuer`, `cardType`, `clientID` (la identificación del pagador), `clientName`, `fecha` (`uuuu-MM-dd HH:mm:ss`), `id_transaccion`, `state`, `token` y `tipoPago`. **Sin firma y sin referencia nuestra:** por eso se correlaciona con el reclamo del navegador, o, sin reclamo, con el único pedido candidato por importe e identificación; lo ambiguo va a la bandeja. Solo el estado `PAGADO` liquida (sin distinguir mayúsculas ni espacios alrededor; se guarda como `PAGADO`); cualquier otro se guarda, no liquida y deja un `WARN` («Aviso PagoPlux … con estado «…»: no liquida», el estado saneado a 32 caracteres) para descubrir el vocabulario real en el sandbox y **consta en la lista «Avisos con otro estado» de la bandeja** (§54.5).
- **Lo que NO sabemos** (spec §10; a resolver en el sandbox o con las preguntas P0): la **cabecera real** del Basic Auth (el manual es ambiguo: se acepta `Authorization` y `Authentication`), los **demás valores de `state`** (reversos, anulaciones, fallos), la **zona horaria y el formato de `fecha`** (se asume `America/Guayaquil`; si es ilegible el aviso se guarda sin fecha), si la **identificación del Paybox se puede editar** (con `require-identification-match=true` un pagador que la cambie deja el pedido en revisión), si el webhook puede llevar **una referencia nuestra**, su **política de reintentos** (**qué hace ante un 5xx**: cuántas veces, con qué espera y durante cuánto tiempo; de eso depende el 500 de un `PAGADO` ilegible, y si reintenta sin fin habrá que acotarlo, p. ej. responder 200 a partir de N filas del mismo `id_transaccion`) y el tratamiento del **IVA**, la **tarifa y el plazo de liquidación**.

### 54.5 Humo y vigilancia

**Sin sesión:** `curl -s -o /dev/null -w '%{http_code}\n' -X POST https://api.<dominio>/api/webhooks/pagoplux -H 'content-type: application/json' -d '{}'` → **401**; la página `https://<institución>/pagar?purpose=PACK&ref=AI_1000` exige sesión con el permiso de cobros (sin ella no muestra el formulario de pago); con PagoPlux apagado, `GET /api/tenant/billing` trae `pagoPluxEnabled: false` y el diálogo de planes y paquetes es el de PayPal de siempre.

**Con sesión (pendiente, con el sandbox):** en una institución de pruebas, «Comprar» un paquete → «Pagar con PagoPlux» → datos de facturación (cédula de prueba válida) → «Pagar» → tarjeta de prueba. La página queda en «Procesando…» hasta que llega el aviso; al confirmarse, `/admin/billing` muestra el paquete con origen «PagoPlux» y la bandeja del portal queda vacía.

**Vigilar la primera semana:** la bandeja `/console/billing/pagoplux` (avisos sin casar y pedidos en revisión: **Vincular** a un pedido —el diálogo ofrece los pedidos candidatos del aviso: mismo importe, pendientes, reclamados, caducados o en revisión, sin otra transacción y creados antes del pago—, **Descartar** con nota un aviso real que sigue en la bandeja (uno registrado a mano con «Registrar aviso» no se descarta: desde la ola 3 se **anula** con «Anular registro», §54.9), **Liberar** la transacción de un pedido; la lista **Pedidos atascados**: `CLAIMED` sin aviso desde hace más de 15 min y `SETTLING` sin terminar desde hace más de 30 min, que no caducan solos y se resuelven contra el panel de PagoPlux (desde la ola 2 un `CLAIMED` admite **Enviar a revisión**, §54.9; un `SETTLING` sigue siendo de solo lectura); y, desde la ola 1, la lista **Avisos con otro estado**: un aviso guardado es de solo lectura y una fila de cuarentena admite **Descartar** con nota (cualquier estado, desde la ola 3) y, si es `PAGADO`, **Registrar aviso** (desde la ola 2)) y, para cada pedido, su `note`. **Las cuatro listas de la bandeja y qué significa cada una:**

| Lista | Qué contiene | Acciones | Qué hacer |
|---|---|---|---|
| **Avisos sin casar** | Avisos guardados que no se vincularon a ningún pedido (ambiguos, sin candidato, de otro importe o identificación), y los que creó «Registrar aviso» | Un aviso real: Vincular, Descartar (con nota). Uno registrado a mano (nota `REGISTRADO: …`): Vincular y **Anular registro** (ola 3), nunca Descartar | Conciliar con el panel y vincular al pedido que corresponda, o descartar con nota; un aviso registrado con el id o el importe equivocados se anula y su fila se registra de nuevo (§54.9) |
| **Pedidos en revisión** | `REVIEW`: importe o identificación distintos, transacción tomada por otro pedido, error al liquidar y, desde la ola 2, también un **envío manual** desde «Pedidos atascados» (nota `REVISIÓN MANUAL: …`, §54.9) | Liberar | Liberar la transacción y vincular el aviso, o resolverlo a mano |
| **Pedidos atascados** | `CLAIMED` > 15 min sin aviso y `SETTLING` > 30 min sin terminar | Enviar a revisión (solo un `CLAIMED`; ola 2). Un `SETTLING`: ninguna (solo lectura) | Contrastar con el panel: si no hubo cobro, «Enviar a revisión» para que el usuario pueda pagar otra vez; si lo hubo, esperar su aviso o, si llegó ilegible, aplicar el procedimiento de §54.9 |
| **Avisos con otro estado** (ola 1) | Avisos guardados con `state` distinto de `PAGADO` de los **últimos 14 días** (anulados, rechazados, reversos…) **y las filas de la cuarentena sin resolver** (sin límite de fecha), hasta 100. **Desde la ola 2** van **primero** las de cuarentena `PAGADO` (la más reciente primero) y después el resto, la más reciente primero; el tope recorta por el final | Una fila de cuarentena, de cualquier estado: **Descartar** (con nota; ola 3) y, si es `PAGADO`, **Registrar aviso** (ola 2). Un aviso guardado: ninguna (solo lectura) | Comprobar en el panel; ver los dos resaltes; una `PAGADO` en cuarentena se concilia con el procedimiento A de §54.9 y una fila que no es un cobro real se descarta con nota (procedimiento C) |

Dos resaltes en **Avisos con otro estado**, ambos con texto visible además del color: **«Pedido ya cobrado»** en un aviso guardado cuyo pedido ligado está `PAID` o `SETTLING` (un reverso o una anulación de algo ya acreditado: el dinero se devolvió o se anuló en PagoPlux y la plataforma no lo sabe; revisar el panel y, si procede, el reembolso manual de más abajo), y la insignia **«Sin aplicar»** con el texto **«Posible pago sin aplicar: …»** en una fila de cuarentena cuyo estado es `PAGADO` (un pago legítimo que no se pudo leer y **no se aplicó**). Un aviso no `PAGADO` sin casar aparece a la vez en «Avisos sin casar» (donde se puede descartar) y en «Avisos con otro estado» (solo lectura): es esperado. La lista no muestra identificación, hash, comprobante, tarjeta ni notas, solo transacción, importe, estado, origen, motivo, pedido y fecha. En BD:

```sql
-- Avisos sin cerrar (más de unos minutos = el barrido no los liquida)
SELECT id, transaction_id, state, amount_cents, received_at, note FROM pagoplux_event WHERE processed_at IS NULL ORDER BY received_at;
-- Pedidos abiertos o en revisión
SELECT id, tenant_id, purpose, purpose_ref, amount_cents, status, note, updated_at FROM payment_intent
 WHERE status IN ('CLAIMED','SETTLING','REVIEW') ORDER BY updated_at;
-- Cuarentena: avisos autenticados que no se pudieron leer (no hay cuerpo ni datos personales; PagoPlux reintenta solo los PAGADO, que recibieron 500)
SELECT received_at, reason, failing_fields, transaction_id, state, amount_cents, body_size FROM pagoplux_rejected_notice ORDER BY received_at DESC LIMIT 50;
-- Los que importan: un PAGADO en cuarentena es un pago que no se aplicó (cada reintento de PagoPlux es otra fila: agrupar por transacción)
SELECT transaction_id, count(*) AS entregas, min(received_at), max(received_at), max(amount_cents) FROM pagoplux_rejected_notice
 WHERE upper(state) = 'PAGADO' GROUP BY transaction_id ORDER BY max(received_at) DESC;
```

Un pedido `SETTLING` con más de 2 minutos sin movimiento lo reintenta el job en su siguiente pasada (cada 5 minutos); uno en `REVIEW` es un conflicto de negocio que no se reintenta (importe o identificación distintos, transacción de otro pedido, plan o membresía que ya no admite el pago) y lo resuelve una persona en la bandeja. **Reembolsos:** solo **manuales** y solo de **membresías** desde el portal (**Reembolso manual**, `POST /api/platform/payments/{id}/manual-refund`: asienta el reembolso en el libro mayor de la institución); los de planes y paquetes PagoPlux son un procedimiento manual del superadministrador fuera de la aplicación.

**Pago en curso: 409 `PAYMENT_IN_PROGRESS` (ola 1).** Crear un pedido (`POST /api/tenant/pagoplux/intents` o `/api/public/pagoplux/intents`) responde **409 `PAYMENT_IN_PROGRESS`** con la propiedad `intentId` cuando ya existe un pedido **`CLAIMED` o `SETTLING`** de la misma `(institución, propósito, referencia canónica)` **creado en las últimas 24 h** (la ventana de casado). La comprobación va **después** de canonicalizar la referencia y **antes** de los topes: no gasta cupo. Un pedido `PENDING` **no** bloquea (un Paybox cerrado sin pagar debe poder reintentarse), ni los `PAID`, `REVIEW` o `EXPIRED`. **Qué ve el usuario:** `/pagar` lleva `?intent=<uuid>` en la URL (se pone con `history.replaceState` al crear el pedido) y, al recargar o al recibir el 409, **no muestra el formulario ni el Paybox**: reanuda la consulta del estado del pedido (nunca carga el Paybox; solo **vuelve a reclamar** el `id_transaccion` que la pestaña guardó en `sessionStorage`, si lo hay, más abajo) hasta `PAID`, `REVIEW` o `EXPIRED`, con el aviso «Ya hay un pago en curso para este concepto: te mostramos su estado en lugar de cobrarte otra vez». Si el pedido reanudado sigue `PENDING` o `EXPIRED` sin un `id_transaccion` guardado, se muestra el formulario con la advertencia «Tu pedido anterior no se completó…»; si es un pedido ajeno a la página (otro propósito) se trata como inexistente; si tras 60 s no se resuelve, ofrece «Empezar de nuevo» (solo si la pestaña no pagó: sin `id_transaccion` en juego ni guardado). Si el pedido caduca **después de que el navegador informó un pago** y el servidor nunca aceptó el reclamo, la página dice «Estamos verificando tu pago» y pide **no volver a pagar** (se acredita cuando llegue el aviso; si no aparece en unas horas, soporte lo concilia con el panel). **Límite que hay que conocer:** un pedido `CLAIMED` atascado **bloquea la misma referencia durante 24 h** y «Liberar» solo sirve a un `REVIEW`. **Desde la ola 2** soporte puede, tras **conciliar contra el panel** de PagoPlux, **«Enviar a revisión»** el `CLAIMED` atascado (§54.9): deja de bloquear al momento, conserva su transacción y un aviso `PAGADO` posterior aún lo liquida; sin esa acción habría que **esperar** a que pase la ventana (después deja de bloquear y sigue en «Pedidos atascados»). **El 409 revela el `intentId` del pedido existente** a quien ya puede crear pedidos de esa referencia (los administradores de cobros de la institución, o quien conozca el id de la membresía): aceptado (ADR [[0131-pagoplux-cuarentena-y-pago-en-curso]]). Tras pagar y **antes** de que el reclamo llegue al servidor, el navegador guarda el `id_transaccion` en `sessionStorage` (`pagoplux:claim:<intentId>`, solo esa cadena, nunca datos del pagador) y lo **reclama de nuevo** al recargar; no hay limpieza de las claves de pedidos abandonados (están acotadas a la pestaña).

**Comprobaciones de la ola 1 en el sandbox** (con la matriz de la tarea 17, en staging o con la institución de pruebas de §54.2):

1. **Cuarentena:** con la credencial correcta, enviar al webhook un cuerpo vacío, un `{}`, un `[]`, texto que no sea JSON y un JSON con `state` numérico: cada uno debe dar **200** y una fila en `pagoplux_rejected_notice` (consulta de §54.5), el `WARN` «cuerpo inaceptable» con solo nombres de campo, la fila en «Avisos con otro estado» y **ninguna** fila nueva en `pagoplux_event`, `billing_payment` ni `tenant_credit`. Un `PAGADO` con un importe ilegible (`"7,00"`): **500**, una fila con «Posible pago sin aplicar» y nada liquidado. Sin credencial: **401**. Con 70 avisos ilegibles seguidos desde la misma IP (200 o 500), el siguiente `PAGADO` válido **no** da 429. **Política de reintentos de PagoPlux ante un 5xx** (la pregunta que decide el Ruling 6): provocar un 500 (p. ej. un `PAGADO` real con el analizador roto a propósito en staging, o con la base de staging parada un minuto) y anotar cuántas veces reintenta, con qué espera y si se detiene; si reintenta sin fin, acotarlo antes de producción. Reflejarlo en §54.4.
2. **Otro estado y resalte:** provocar en el sandbox un reverso o una anulación y comprobar que el aviso sale en «Avisos con otro estado»; si su pedido está `PAID`, con «Pedido ya cobrado». Anotar el vocabulario real de `state`.
3. **Pago en curso:** crear un pedido, pagar, y **recargar `/pagar`** (en el formulario, con el Paybox abierto, justo tras pagar y en «Procesando»): nunca debe aparecer un formulario nuevo que invite a pagar de nuevo si hay un `CLAIMED`/`SETTLING`; con el pedido `CLAIMED`, crear otro con la misma referencia desde otra pestaña debe dar **409 `PAYMENT_IN_PROGRESS`** y reanudar el existente. Un Paybox cerrado sin pagar (`PENDING`) sí permite un pedido nuevo.
4. **Navegador real:** comprobar a mano (jsdom no lo cubre) que `history.replaceState` con `?intent=` no rompe el enrutador de Next 16 y que el aviso de salida (`beforeunload`) aparece solo en «Procesando».
5. **Datos del pagador:** pagar con un nombre o dirección con `&`, `=`, `{{7*7}}` o `<script>`: el Paybox debe abrir y el pago casar. **Qué hace el Paybox con los caracteres que el saneador deja pasar** (no verificado), en nombre, dirección, teléfono, correo y `PayboxRename` (nombre del establecimiento): `+` (un correo `juan+pagos@gmail.com` se convertiría en `juan pagos@…` si el Paybox arma una query sin codificar), `%`, `#`, `?`, `;`, comillas `"` y `'`, barra invertida `\`: comprobar que el pago abre, que el correo de confirmación llega a la dirección exacta y que el panel muestra el dato tal cual. Lo que se rompa se añade al saneador (`ParamSanitizer`) o se rechaza con 422. (Desde la ola 2 el saneador ya quita sin dejar hueco los caracteres Unicode de formato —ancho cero U+200B, direccionales U+202E, BOM—, así que no hay que verificarlos en el Paybox, y un correo que el saneado alteraría —`o&brien@x.com`— se rechaza con 422 `payer.email` en vez de llegar cambiado.)

### 54.6 CSP de `/pagar` y lo que falta del sandbox

`/pagar` es una ruta propia a la que se entra con **navegación completa** (la CSP se fija por documento y la navegación suave conserva la del primero): la CSP de pago queda confinada a esa ruta y lleva `Cache-Control: no-store`. Los orígenes por defecto son provisionales: **el Paybox usa AngularJS y puede cargar estilos, fuentes, iframes (3DS, OTP) y llamadas a otros orígenes que aún no conocemos**, y puede exigir `'unsafe-eval'` (no se añadió). Se descubre en el sandbox con la consola del navegador abierta en `/pagar`: cada bloqueo de CSP nombra el origen o la directiva; los orígenes se añaden en `PAGOPLUX_ORIGINS` (variable `vars` del Worker `aulasvirtuales-frontend`, `make deploy-workers YES=1`, sin tocar código) y `'unsafe-eval'`, si hiciera falta, se decide con evidencia y también solo en `/pagar`. Si el cargador no consigue `window.Data`, la página muestra «No se pudo cargar la ventana de pago de PagoPlux».

### 54.7 Vuelta atrás y límites conocidos

- **Primer recurso, siempre: apagar el interruptor en el portal** (`/console/settings/pagoplux`). Los pedidos nuevos responden 503 `PAGOPLUX_NOT_CONFIGURED` y las pantallas vuelven al diálogo de PayPal; **el webhook sigue guardando los avisos y liquidando los pedidos ya creados**, así que no se pierde un pago en vuelo. Los planes y membresías ya pagados siguen vigentes hasta el fin de su periodo. No hace falta tocar la imagen.
- **Qué rompe un retroceso de imagen.** V60 es aditiva: el backend anterior ignora las tablas y columnas nuevas, pero **no sabe leer una fila con origen `PAGOPLUX`** en `tenant_subscription` ni en `member_subscription` (`SubscriptionSource.valueOf` y `MemberSource.valueOf` lanzan) y rompería los cobros y las membresías de las instituciones que la tengan. **Cuentan también los pagos de prueba del sandbox** (la base es la de producción y nada distingue un pago de prueba de uno real) y las membresías `PENDING` con origen `PAGOPLUX` que aún no pagaron.
- **V61 y el retroceso de imagen.** La tabla `pagoplux_rejected_notice` no entra en la comprobación de abajo (no es dinero ni concede nada) y el backend anterior la ignora, pero **persiste** tras el retroceso y con la imagen anterior los avisos ilegibles vuelven a perderse con un 401. Si hay filas con `state = 'PAGADO'`, conciliarlas con el panel **antes** de retroceder.
- **V62 y el retroceso de imagen (ola 2).** `resolved_at` es una columna nula que el backend anterior (N-1 = `v2.14.0`) no conoce ni lee ni escribe: arranca y funciona. **`rollback.sh` sigue admitido solo mientras no exista ninguna fila `PAGOPLUX`** (las cinco cifras de abajo no cambian: registrar un aviso crea un `pagoplux_event`, que no entra en ellas; pero **vincularlo y liquidarlo sí crea las filas `PAGOPLUX`** que cierran el retroceso). Lo que cambia con la imagen anterior:
  - (a) **Los avisos registrados que sigan abiertos pierden su guarda:** N-1 no conoce el prefijo `REGISTRADO:` y su reintento (o un reclamo posterior) los trata como un aviso normal, sin hash de identificación. **Lo que ocurre depende de `app.pagoplux.require-identification-match`:** con `true` (el valor por defecto) el pedido que reclamó la transacción pasa a `REVIEW` (el hash nulo no coincide), el aviso se cierra con esa nota y no se liquida nada; **con `false` N-1 liquida automáticamente al pedido que reclamó la transacción, sin que una persona decida**; y si ningún pedido la reclamó, N-1 deja el aviso sin casar en «Avisos sin casar». Con `false`, no retroceder con avisos registrados abiertos.
  - (b) **`rollback.sh` solo revierte el backend:** el Worker `aulasvirtuales-admin` conserva los botones nuevos («Registrar aviso», «Enviar a revisión») y contra N-1 darían **404**. Hay que redesplegar los Workers desde la etiqueta `v2.14.0` (`make deploy-workers YES=1` desde el árbol de esa etiqueta) o aceptar los 404 mientras dure el retroceso.
  - (c) **No «vincular o descartar antes de retroceder»:** vincular y liquidar crea filas `PAGOPLUX`, que prohíben `rollback.sh`. Con avisos registrados abiertos las salidas son **descartar** (solo si el panel de PagoPlux confirma que **no** hubo cobro; con la imagen de la ola 2, «Descartar» un aviso registrado es **definitivo**, §54.9; desde la ola 3 el backend lo rechaza y la salida equivalente es «Anular registro» y después «Descartar» la fila, aunque N-1 sigue listando esa fila resuelta, punto (d)) o **quedarse en la imagen nueva** con PagoPlux apagado.
  - (d) Las filas de cuarentena **ya resueltas siguen apareciendo** en la lista de N-1 (`v2.14.0`, que no conoce `resolved_at`), resaltadas como «Posible pago sin aplicar», **y N-1 no dice qué se hizo con ellas**: una fila resuelta solo dice que **se registró un aviso** de esa transacción (que puede seguir abierto, estar vinculado y liquidado o haberse descartado) o, desde la ola 3, que **se descartó la fila** (§54.10). **Un operador podría reaplicar a mano un cobro que el registro ya liquidó** (doble concesión). **En N-1, antes de actuar sobre una fila `PAGADO` de cuarentena, comprobar su `resolved_at`; si no es nulo, ya se registró o se descartó: mirar el aviso y el pedido de esa transacción antes de actuar** (consultas de §54.9 **válidas en V62 y en V63**: «¿Ya se resolvió una transacción?» y «El aviso de esa transacción», y las del paso 6 del Procedimiento A para el pedido; no usar aquí las variantes marcadas «necesita V63»).
  - (e) N-1 no tiene los endpoints «Registrar aviso» ni «Enviar a revisión».
- **V63 y el retroceso de imagen (ola 3).** `registered_event_id` y `discard_note` son columnas nulas que el backend anterior (N-1 = `v2.15.0`) no conoce ni lee ni escribe: arranca y funciona. **`rollback.sh` sigue admitido solo mientras no exista ninguna fila `PAGOPLUX`** (las cinco cifras de abajo no cambian: «Anular registro» y «Descartar» una fila no crean filas `PAGOPLUX` ni tocan pedidos). Lo que cambia con la imagen anterior:
  - (a) **Un aviso registrado mientras corre N-1 no guarda el enlace a su fila** (N-1 no escribe `registered_event_id`): al volver a la imagen nueva, «Anular registro» lo rechaza con 409 y se corrige o se anula **por SQL** (recetas de §54.9; consulta «Avisos registrados a mano abiertos sin fila de origen», que necesita V63). Los registrados antes de V63 están igual.
  - (b) **Las filas descartadas con la imagen nueva ya están resueltas**, así que N-1 (`v2.15.0`, que conoce `resolved_at`) no las lista; su `discard_note` queda en la tabla. Las filas reabiertas por «Anular registro» reaparecen en N-1, fijadas arriba como «Posible pago sin aplicar».
  - (c) **`rollback.sh` solo revierte el backend:** el Worker `aulasvirtuales-admin` conserva «Anular registro» y «Descartar» (fila) y contra N-1 darían **404**. Peor: ese Worker decide qué botón ofrece por el campo `registered` del aviso, que N-1 no manda, así que **ofrece «Descartar» sobre un aviso registrado, que N-1 acepta y es definitivo** (envenena la transacción, §54.9). Tras un retroceso hay que devolver los Workers a lo que corría antes de `v2.16.0`: **`wrangler rollback` de `aulasvirtuales-admin` a su versión anterior**, o redesplegarlos (`make deploy-workers YES=1`) **desde la etiqueta `v2.15.1`** (los Workers de producción ya están en `v2.15.1`; **no desde `v2.15.0`: revertiría también la versión de rendimiento del frontend `v2.15.1`**), o **no usar «Descartar» sobre un aviso con la nota `REGISTRADO:`**.
  - (d) N-1 no tiene los endpoints «Anular registro» ni «Descartar» una fila de cuarentena.
- **Comprobar antes de retroceder la imagen** (con PagoPlux ya apagado y con el rol dueño `aulas`, en el CT 103 con `psql`; esas tablas no tienen RLS, así que cualquier rol con `SELECT` las ve enteras):

  ```sql
  SELECT (SELECT count(*) FROM billing_payment     WHERE provider = 'PAGOPLUX') AS pagos,
         (SELECT count(*) FROM tenant_subscription WHERE source   = 'PAGOPLUX') AS planes,
         (SELECT count(*) FROM member_subscription WHERE source   = 'PAGOPLUX') AS membresias,
         (SELECT count(*) FROM tenant_credit       WHERE source   = 'PAGOPLUX') AS creditos,
         (SELECT count(*) FROM payment_intent      WHERE status IN ('PENDING','CLAIMED','SETTLING','REVIEW')) AS pedidos_abiertos;
  ```

  `planes` y `membresias` son las que el backend anterior no puede leer; `pagos` y `creditos` son dinero ya cobrado por PagoPlux (el backend anterior no se rompe con ellos, pero no sabría qué son: también cuentan); `pedidos_abiertos` son pedidos que aún pueden liquidarse y crear filas nuevas. **Solo los `PENDING` caducan solos** (a las 2 h): para ellos basta esperar. Los `CLAIMED`, `REVIEW` y `SETTLING` **no se cierran por sí mismos**, así que esperar no los lleva a 0: se resuelven en la bandeja del portal (`REVIEW` con «Vincular», «Descartar» o «Liberar»; `CLAIMED` y `SETTLING` en «Pedidos atascados»; desde la ola 2 un `CLAIMED` atascado se manda a `REVIEW` con «Enviar a revisión», donde **sigue contando como abierto**) contrastándolos con el panel de PagoPlux (si allí no hubo cobro, el pedido no tiene dinero detrás). Hoy no hay acción para cerrar un `CLAIMED` sin cobro ni un `REVIEW` ya liberado: si queda alguno, la cifra no llega a 0 y no se retrocede de imagen (punto siguiente). Repetir la consulta justo antes de retroceder.
- **`rollback.sh` a la versión anterior solo con las cinco cifras en 0** (p. ej. antes de activar PagoPlux por primera vez). No hace falta restaurar la base.
- **Con alguna cifra distinta de 0 no se retrocede de imagen.** Las opciones son: **quedarse en la imagen nueva con PagoPlux apagado en el portal** (lo normal), o **avanzar** con una corrección (otra etiqueta). No borrar esas filas a mano: son el registro de dinero cobrado y de lo que se concedió por él.
- **Prepago:** nada se renueva solo; un plan o una membresía pagados con PagoPlux terminan al acabar su periodo (con los avisos de vencimiento ya existentes) y se pagan de nuevo. Una membresía `PENDING` de PagoPlux se abandona a las 48 h (24 h las de PayPal) y su plaza queda retenida ese tiempo.
- **Tarifa estimada:** la venta neta de las membresías PagoPlux usa la tarifa que escribió el superadministrador; si el contrato cambia, hay que actualizarla (no se recalculan los asientos ya hechos).
- **Límites conocidos de la ola 1:** la cuarentena no tiene purga ni retención (solo crece con avisos autenticados; desde la ola 2 una fila `PAGADO` se resuelve con «Registrar aviso» y desde la ola 3 cualquier fila se descarta con una nota, §54.9), y `pagoplux_event` no tiene índice por `received_at` (ni parcial por `state <> 'PAGADO'`) para la lista «Avisos con otro estado»: con el volumen esperado es despreciable, y si crece hará falta otra migración; un `CLAIMED` atascado no se podía liberar desde la bandeja (bloquea su referencia 24 h, §54.5; cerrado en la ola 2 con «Enviar a revisión», §54.9); el 409 `PAYMENT_IN_PROGRESS` no cubre dos pestañas que crean a la vez entre la comprobación y el insert (puede salir un segundo pedido, como antes); la comprobación al reanudar compara solo el propósito (un pedido pagado de otra referencia del mismo propósito, p. ej. otro plan, mostraría «Pago confirmado» en un enlace manipulado). Seguimientos: `memory/tasks/backlog.md`, «PagoPlux, ola 1: seguimientos».
- **Límites conocidos de la ola 2:** en §54.9 (un `PAGADO` real posterior a «Registrar aviso» es un repetido, el aviso registrado nunca se auto-liquida, la nota de revisión manual puede reemplazarse, un 422 no relee la bandeja).
- **Límites conocidos de la ola 3:** en §54.10 (un aviso registrado sin fila de origen no se anula en la aplicación, registrar con el id de un aviso ya existente no se deshace en la aplicación, la nota de un descarte solo se ve por SQL, la perdedora de dos anulaciones simultáneas recibe 404).
- **Pendientes del Plan 2:** cobros recurrentes automáticos, consulta de estado por API, reembolsos por API y contracargos, cambio de plan con crédito sobre periodos prepago, factura electrónica del SRI.

### 54.8 e2e con el Paybox simulado

`frontend/e2e/pagoplux-checkout.spec.ts` (con `frontend/e2e/support/fake-paybox.ts`): una institución nueva compra el paquete `AI_1000` por `/admin/billing` → `/pagar` con un **Paybox simulado** (`page.route` sobre `https://sandbox-paybox.pagoplux.com/paybox/index_angular.js` y `https://code.jquery.com/jquery-3.4.1.min.js`; cualquier otro host `*.pagoplux.com` se aborta, así que no sale a internet). El script falso define `window.Data.init/reload`, engancha el botón `#pay` y llama a `onAuthorize({status: 'succeeded', id_transaccion: 'e2e-<uuid>', amount})`; un script de arranque anula el atributo `integrity` de los `<script>` (el jQuery de la prueba no es el real; el SRI lo cubren las pruebas unitarias del cargador). La prueba comprueba que **tras el callback del navegador el pedido queda `CLAIMED` y sin acreditar**, que un aviso con otra credencial da 401 y no cambia nada, que el aviso con Basic Auth correcto (enviado directo al backend) da `PAID`, acredita el paquete una vez y la página muestra «Pago confirmado», y que repetir el aviso da 200 sin acreditar otra vez. Mientras corre, PagoPlux está activo en **toda** la plataforma (los ajustes son globales): una spec que en ese rato abra `/admin/billing` en otro proceso vería el selector de medio de pago.

**Cómo ejecutarla** (solo contra una base **desechable o de desarrollo**: la prueba **sobrescribe los ajustes de plataforma `pagoplux.*`** y al terminar deja PagoPlux apagado y sin credenciales; las dos tarifas no se pueden borrar por la API y se conservan):

```bash
# Postgres desechable (puerto 55432 si el 5432 está ocupado) y backend con la pimienta, la clave maestra y el administrador de plataforma
POSTGRES_PORT=55432 make infra
(cd backend && DB_URL=jdbc:postgresql://localhost:55432/aulas DB_MIGRATION_URL=jdbc:postgresql://localhost:55432/aulas \
   PLATFORM_ADMIN_EMAIL=root@aulasvirtuales.cloud PLATFORM_ADMIN_PASSWORD='RootPassw0rd!' MEDIA_YOUTUBE_OEMBED_ENABLED=false \
   SETTINGS_MASTER_KEY=$(openssl rand -base64 32) APP_PAGOPLUX_HASH_PEPPER=$(openssl rand -hex 32) \
   ./mvnw -q spring-boot:run -Dspring-boot.run.profiles=dev) &
cd frontend && E2E_PLATFORM_EMAIL=root@aulasvirtuales.cloud E2E_PLATFORM_PASSWORD='RootPassw0rd!' pnpm e2e -g pagoplux
```

Sin `E2E_PLATFORM_*` la spec se omite; **sin `APP_PAGOPLUX_HASH_PEPPER` en el backend también se omite**, con un mensaje que nombra la variable (la receta de `frontend/README.md` ya la incluye); sin `SETTINGS_MASTER_KEY` falla al activar con un mensaje que lo dice, y cualquier otro dato que falte para activar (422 `PAGOPLUX_INCOMPLETE`) también es un fallo. La suite fija los puertos 3000 (frontend) y 8080 (backend, o `E2E_API_BASE_URL`): con el 3000 ocupado por otro servicio la suite no arranca. `pnpm e2e -g …` también ejecuta el proyecto `video-service` (es el `teardown` de `chromium`).

### 54.9 Ola 2 (`v2.15.0`, V62): reconciliar desde la bandeja

ADR [[0132-pagoplux-reconciliacion-desde-la-bandeja]]. **Desplegada en producción el 2026-11-19 como `v2.15.0`** (rama `claude/pagoplux-ola2-bandeja`, PagoPlux apagado). **Sin variables nuevas.**

**Qué vale hoy y qué vale desde la ola 3.** Los procedimientos A y C de abajo, y los textos marcados «ola 3», describen las acciones «**Anular registro**» y «**Descartar**» una fila de cuarentena, que **solo existen desde `v2.16.0`** (§54.10, desplegada el 2026-11-20). **Con el backend en `v2.15.0` o anterior (sin V63, p. ej. tras un retroceso) esos botones no existen:** un aviso registrado con datos equivocados se corrige con la receta SQL de abajo (su `id` sale de la consulta «Avisos registrados a mano que siguen abiertos», válida en V62: en V62 **ningún** aviso registrado tiene fila de origen enlazada) y una fila sin cobro real se cierra con `UPDATE pagoplux_rejected_notice SET resolved_at = now() WHERE id = '<id>' AND resolved_at IS NULL;` (sin `discard_note`, columna que no existe antes de V63), anotando quién y por qué. **Cada consulta y receta de abajo dice si corre en V62 (la base de producción hoy, `v2.15.0`) o si «necesita V63»** (las columnas `registered_event_id` y `discard_note`; sobre V62 fallan con «column … does not exist» y no cambian nada).

**Despliegue.**

1. `deploy.sh v2.15.0 --yes` en `tmux` en el CT 103 (respaldo `pre-deploy-v2.15.0`); Flyway **V61 → V62** (una columna nula, sin valor por defecto). Comprobar `max(version)` = 62 (63 desde la ola 3; consultas de la cabecera de §54) y 0 `ERROR` en `app` ×2 y `platform-app`.
2. **Los Workers después del backend:** `make deploy-workers YES=1` (los dos, como siempre; el cambio de pantalla es solo de la bandeja del portal, en `aulasvirtuales-admin`). Con el Worker nuevo y el backend anterior los botones nuevos llamarían a rutas que aún no existen.
3. Humo: el de §54.5. Con una sesión de plataforma, `/console/billing/pagoplux` abre; sin filas de cuarentena `PAGADO` ni pedidos `CLAIMED` atascados no hay botones nuevos que ver. Tras desplegar, ninguna fila de cuarentena existente está resuelta (`count(*) WHERE resolved_at IS NOT NULL` = 0).
4. Qué cuenta como «atascado» lo sigue decidiendo `app.pagoplux.stuck-claimed-after` (`PT15M`, §54.1).

**Qué cambió en la bandeja** (`/console/billing/pagoplux`, solo `PLATFORM_ADMIN`; cada acción queda en la auditoría del portal con **ids y desenlace, nunca la nota ni el importe**):

- **«Registrar aviso»** (botón en una fila de **«Avisos con otro estado»** que sea de cuarentena y tenga estado `PAGADO`; `POST /api/platform/pagoplux/inbox/quarantine/{id}/register`, auditoría `pagoplux.inbox.register` con `quarantine=<id> event=<id> created=<bool>`). El operador escribe el `id_transaccion` y el importe **tal como figuran en el panel de PagoPlux** (el aviso ilegible no pudo darlos; el diálogo se abre con lo que se pudo leer) y una **nota** obligatoria (1 a 500 caracteres, sin saltos de línea). Se crea un aviso **`PAGADO`** abierto en «Avisos sin casar»: con el importe y el id tecleados, la nota `REGISTRADO: <nota>`, `paid_at` igual a la hora en que **llegó la fila de cuarentena**, **sin hash de identificación, tarjeta ni comprobante** y sin pedido; la fila de cuarentena queda resuelta (`resolved_at`) y sale de la lista. **Por sí solo no liquida ni concede nada:** el aviso registrado **nunca se liquida automáticamente** (ni el reintento programado ni un reclamo posterior lo tocan mientras siga abierto); solo «Vincular» lo liquida. **El id y el importe no se corrigen en el sitio:** si se tecleó mal, **desde la ola 3** el aviso se deshace con «Anular registro» y la fila se registra de nuevo (abajo); antes solo por SQL. Errores: 422 con la propiedad `field` (`transactionId`, `amountCents` o `note`; nunca el valor; el id no admite caracteres de control ni invisibles y el importe es un **entero** de 1 centavo a `Integer.MAX_VALUE`: un decimal como `12.9` o uno mayor es 422, no se trunca), 404 si la fila no existe, 409 si ya estaba resuelta (registrada, o descartada con la ola 3) o su estado no es `PAGADO` (dos operadores a la vez, o un doble clic: exactamente un aviso, el segundo recibe 409). Si **ya existía** un aviso `PAGADO` de esa transacción **no se duplica**: la fila se resuelve igualmente y la respuesta es 200 con `created=false` y el id del existente.
- **«Enviar a revisión»** (botón en un `CLAIMED` de **«Pedidos atascados»**; `POST /api/platform/pagoplux/inbox/intents/{intentId}/review`, auditoría `pagoplux.inbox.review` con `intent=<id>`). Nota obligatoria (mismas reglas). Solo vale para un `CLAIMED` **reclamado hace más de `app.pagoplux.stuck-claimed-after`**, con un `UPDATE` condicional: nunca degrada un `SETTLING` ni un `PAID` (409, igual que si ya está en `REVIEW`; 404 si el pedido no existe). El pedido pasa a **«Pedidos en revisión»** con la nota `REVISIÓN MANUAL: <nota>`, **conserva su `id_transaccion`** (un aviso `PAGADO` posterior aún lo liquida) y **deja de dar el 409 `PAYMENT_IN_PROGRESS`**: el usuario puede pagar de nuevo la misma referencia. «Liberar» funciona después.
- **Orden fijado:** en **«Avisos con otro estado»** van primero las filas de cuarentena `PAGADO` sin resolver (con la insignia «Sin aplicar» y el texto «Posible pago sin aplicar: …») y después el resto, la más reciente primero; el tope de 100 recorta por el final, así que una ráfaga de basura autenticada ya no las saca de la lista. Una fila de cuarentena sin estado no se fija. Las filas resueltas salen de la lista y de su conteo; la tabla las conserva.
- **Motivos desconocidos:** una fila con un motivo que esta versión no conoce se muestra como «Motivo no reconocido» (`UNKNOWN`, solo de lectura) en vez de romper toda la lista.
- **Notas libres:** `REGISTRADO:` y `REVISIÓN MANUAL:` son texto de una persona de la plataforma: se ven **solo en el portal** y no llegan al pagador (la vista pública del estado del pedido no lleva `note`), a la institución, a la auditoría ni a los logs.

**Procedimiento A: un `PAGADO` en cuarentena («Posible pago sin aplicar»).** Nada se aplica sin comprobar el cobro en el panel de PagoPlux:

1. En **«Avisos con otro estado»** localizar la fila fijada arriba, con la insignia «Sin aplicar» y el texto «Posible pago sin aplicar: …» (origen «Cuarentena»). Anotar lo que se pudo leer (id, importe) y la hora de recepción.
2. En el **panel de PagoPlux** encontrar ese cobro por `id_transaccion` e importe, y confirmar que está pagado. **Si el panel no muestra el cobro, no registrar nada:** registrar crearía un aviso `PAGADO` sin pago real que «Vincular» podría liquidar. Una fila sin cobro real se descarta con una nota (Procedimiento C, abajo): **no** «registrar y descartar» (con la imagen de la ola 2 descartar un aviso registrado envenenaba la transacción; desde la ola 3 el backend lo rechaza con 409).
3. **«Registrar aviso»** en la fila: corregir el `id_transaccion` y el importe con los **del panel** (en dólares, `12.50` o `12,50`), escribir la nota (cómo se comprobó) y confirmar. **Comprobar dos veces el id y el importe contra el panel antes de confirmar:** no se corrigen en el sitio; si te equivocas, **«Anular registro»** (abajo) y se registra de nuevo. Con la imagen de la ola 2, sin esa acción, solo se corregían por SQL y «Descartar» un aviso registrado era definitivo. Sale «Aviso registrado: ya está en «Avisos sin casar»», o, si ya existía un aviso de esa transacción, «Esa transacción ya tenía un aviso de pago registrado…» (`created=false`; la fila queda resuelta igual).
4. En **«Avisos sin casar»** aparece el aviso (nota `REGISTRADO: …`) con sus **candidatos**: pedidos del **mismo importe exacto**, abiertos (`PENDING`, `CLAIMED`, `EXPIRED` o `REVIEW`), sin otra transacción (o con esta), creados antes de la hora de recepción de la fila y no más de 24 h antes. **El pedido que reclamó esa transacción está entre ellos.** Si no sale ninguno: el importe tecleado difiere del del pedido, el pedido es más antiguo que la ventana, ya está `SETTLING` o `PAID`, o tiene otra transacción.
5. **«Vincular»** (diálogo «Vincular el aviso a un pedido») al pedido correcto (comprobar con quien pagó la institución, el propósito y la referencia). Revalida el importe y liquida, sin exigir la identificación (la decide quien vincula).
6. **Verificar:** el pedido pasó a `PAID`, el aviso salió de «Avisos sin casar» y la institución tiene lo comprado (paquete en `/admin/billing` con origen «PagoPlux», plan o membresía vigentes). En BD:

   ```sql
   -- el pedido y su pago (payment_ref = la fila de billing_payment)
   SELECT id, status, payment_ref FROM payment_intent WHERE transaction_id = '<id_transaccion>';              -- status = PAID, payment_ref no nulo
   SELECT provider, external_ref FROM billing_payment WHERE provider = 'PAGOPLUX' AND external_ref = '<id_transaccion>';   -- una fila
   ```

7. Si la misma transacción tiene **varias filas** de cuarentena (cada reintento de PagoPlux añade una), **registrar cada una**: registrar una no resuelve las demás; las siguientes responden `created=false` y quedan resueltas.

**Corregir un aviso registrado que sigue abierto: «Anular registro» y registrar de nuevo (ola 3).** Si se tecleó mal el `id_transaccion` o el importe de un aviso registrado, **no se corrige en el sitio** (son la clave de idempotencia `(id_transaccion, PAGADO)` y lo que decide los pedidos candidatos): se deshace y la fila se registra otra vez. «Descartar» no vale (el backend lo rechaza con 409 y el aviso queda intacto):

1. En **«Avisos sin casar»**, el aviso registrado (nota `REGISTRADO: …`) ofrece «Vincular» y **«Anular registro»**, pero no «Descartar». Tener a mano los datos correctos del panel de PagoPlux.
2. **Antes de anular, comprobar el id equivocado:** si el `id_transaccion` que se tecleó por error **coincide con un cobro real del panel de PagoPlux** (el de otro pagador), mirar el pedido de esa transacción (consulta «El aviso de esa transacción» de abajo y la del paso 6 del Procedimiento A, válidas en V62 y V63). Mientras el registro equivocado siga en pie, un aviso legible `(id, PAGADO)` de ese otro cobro **se deduplica contra él** (200: no se guarda ni se liquida), y al anular se borra el único aviso de ese id y PagoPlux **no lo reenvía** (ya recibió su 200): el pedido de ese pagador queda en «Pedidos atascados» y solo se liquida por SQL. Si coincide, **no anular a ciegas**: consultar con el responsable de la plataforma (ese aviso registrado puede ser hoy el único aviso de ese cobro).
3. **«Anular registro»** y confirmar (no pide nota): `POST /api/platform/pagoplux/inbox/events/{id}/annul`, auditoría `pagoplux.inbox.annul` con `event=<id> quarantine=<id>` (solo ids). En una sola transacción el aviso se **borra** y su fila de cuarentena se **reabre**. No liquida nada ni toca pedidos. La fila vuelve a **«Avisos con otro estado»**, **fijada arriba** y con su **fecha de recepción original** (no «ahora»), y la clave `(id_transaccion, PAGADO)` equivocada queda libre: un aviso real posterior de esa transacción se guarda y se casa con normalidad.
4. **«Registrar aviso»** otra vez en esa fila, con el id y el importe correctos (Procedimiento A, paso 3). La fila queda resuelta una sola vez.
5. **Cuándo no se puede** (el diálogo lo dice y la bandeja se relee): **404** si el aviso ya no existe (otra persona lo anuló: con dos operadores a la vez o un doble clic, el segundo recibe 404); **409** si el aviso **ya está vinculado** a un pedido (el pedido ya tiene la transacción; si acaba en revisión y se usa «Liberar», **el aviso reabierto pierde la marca `REGISTRADO:`, ya no se puede anular y la interfaz le ofrece «Descartar», que envenena la transacción: tras «Liberar» NO usar «Descartar» sobre ese aviso**, límite 6 del ADR), **ya se cerró**, es un **aviso real del webhook** (no lo creó «Registrar aviso») o **no tiene fila de origen** (se registró con la imagen anterior a V63, que no guarda el enlace: receta de abajo). En todos los 409 el aviso sigue intacto.
6. Solo se reabre **la fila que creó el aviso**: las filas de reintentos de la misma transacción, resueltas con `created=false`, siguen resueltas.

**Receta SQL de respaldo: corregir un aviso registrado sin fila de origen** (se registró con la imagen anterior a V63, p. ej. mientras corría `v2.15.0` tras un retroceso; «Anular registro» responde 409). Mientras el aviso siga abierto (sin cerrar y sin pedido), se corrige a mano en la base con el rol dueño `aulas` (CT 103, `psql`; esas tablas no tienen RLS); los corchetes marcan lo opcional y no van en la sentencia:

```sql
UPDATE pagoplux_event SET amount_cents = <centavos> [, transaction_id = '<id>']
 WHERE id = '<id del aviso>' AND processed_at IS NULL AND intent_id IS NULL AND note LIKE 'REGISTRADO: %';   -- 1 fila
```

El `id` del aviso lo da la consulta «Avisos registrados a mano que siguen abiertos» de «Consultas útiles» (abajo; válida en V62, donde ninguno tiene fila de origen) o, con V63, «…sin fila de origen» (necesita V63; lista solo los que «Anular registro» rechazaría); `<centavos>` va en centavos (12,50 USD = `1250`). Es una **corrección manual fuera de la aplicación**: no deja rastro en la auditoría del portal, así que **anotar quién la hizo y por qué** (una nota operativa con fecha, id del aviso y valores anterior y nuevo). Si el nuevo `transaction_id` ya tiene un aviso `PAGADO`, la sentencia falla por la clave única `(transaction_id, state)`: no se fuerza. Comprobar después que afectó **una** fila y que el aviso sale en «Avisos sin casar» con los datos corregidos **antes** de vincularlo. Si el aviso ya se cerró (vinculado, liquidado o descartado) esta sentencia no lo toca (0 filas) y no hay receta: consultar con el responsable de la plataforma.

**Procedimiento B: un pedido `CLAIMED` atascado** (en **«Pedidos atascados»**, más de 15 min sin aviso; bloquea su referencia con el 409 `PAYMENT_IN_PROGRESS`):

1. En el **panel de PagoPlux**, comprobar el cobro del pedido. La lista muestra referencia, concepto, importe, institución y desde cuándo, **no** el id del pedido ni su `id_transaccion`; este se busca en la base con lo que la lista sí muestra (el navegador ya lo reclamó, por eso está `CLAIMED`). La **institución** es el `slug`; el **concepto** es `PLAN` («Plan de la institución»), `PACK` («Paquete de créditos») o `MEMBERSHIP` («Membresía»); la **referencia** es la columna `purpose_ref`; y el importe de la lista está en **dólares** mientras que `amount_cents` está en **centavos** (12,50 USD = `1250`):

   ```sql
   SELECT p.id, p.transaction_id, p.amount_cents, p.claimed_at, p.created_at
     FROM payment_intent p JOIN tenant t ON t.id = p.tenant_id
    WHERE p.status = 'CLAIMED' AND t.slug = '<institución>' AND p.purpose = '<PLAN|PACK|MEMBERSHIP>'
      AND p.purpose_ref = '<referencia>' AND p.amount_cents = <importe en centavos>;
   ```

   Con el `transaction_id` buscar el cobro en el panel. Si salen varias filas (la misma referencia e importe reclamados más de una vez), la columna «Desde» de la lista es `claimed_at` (o `created_at` si no tiene reclamo): usarla para distinguirlas.
2. **Si no hubo cobro** (rechazada, abandonada): **«Enviar a revisión»** con una nota que diga qué se comprobó. El pedido pasa a «Pedidos en revisión» y el usuario puede **pagar de nuevo**. Opcionalmente, **«Liberar»** después suelta su transacción (y reabre su aviso, si lo había). Enviar a revisión **no cobra ni da acceso**.
3. **Si sí hubo cobro:** esperar su aviso `PAGADO` (aunque el pedido esté en revisión, el aviso aún lo liquida) o, si llegó ilegible, aplicar el procedimiento A (el pedido que reclamó la transacción es candidato del aviso registrado). **Una acción de la bandeja no crea un aviso desde cero:** «Registrar aviso» parte siempre de una fila de cuarentena. Enviar a revisión un pedido cuyo pago llega después no pierde dinero (el aviso lo liquida), pero deja que el usuario pague dos veces: comprobar el panel antes.
4. 409 en el diálogo: el pedido ya no está reclamado y atascado (recibió su aviso, empezó a liquidarse, pasó a revisión o aún no cumple el plazo); la bandeja se relee.

**Procedimiento C: una fila de cuarentena sin cobro real** (por ejemplo, las `PAGADO` de las pruebas del sandbox, que pegan a la base de producción, §54.2, o un aviso ilegible que no era un pago). Desde la ola 3 hay una acción de la bandeja para descartarla; sin ella la fila quedaría **fijada arriba** (si es `PAGADO`) hasta que se cerrara por SQL. Nada se descarta sin comprobar el panel:

1. En el **panel de PagoPlux**, comprobar que **no existe** ese cobro (por `id_transaccion` si se pudo leer, importe y hora de recepción). **Si el cobro existe, no se descarta:** Procedimiento A. Descartar una `PAGADO` cuyo cobro sí existe deja ese dinero sin ninguna traza en el portal.
2. En **«Avisos con otro estado»**, **«Descartar»** en la fila (aparece en **toda** fila de cuarentena, sea cual sea su estado o su motivo; un aviso guardado no la tiene). El diálogo pide una **nota obligatoria** (qué se comprobó en el panel; 1 a 500 caracteres, sin saltos de línea ni caracteres de control) y, si la fila es `PAGADO`, avisa con fuerza: solo si el panel confirma que **no** hubo cobro; si lo hubo, «Registrar aviso».
3. Qué hace: `POST /api/platform/pagoplux/inbox/quarantine/{id}/discard` con `{note}`; **cierra la fila** (`resolved_at = now()`) y guarda la nota en `discard_note`. **No crea ningún aviso ni toca pedidos.** La fila sale de la lista y de su conteo; la tabla la conserva. Auditoría `pagoplux.inbox.discard-quarantine` con `quarantine=<id>`: **solo el id, nunca la nota**; la nota **solo se lee por SQL** (consulta «necesita V63» de abajo).
4. Errores: **422** `note` si está vacía, pasa de 500 caracteres o lleva caracteres de control (se valida **antes** de buscar la fila, también si no existe); **404** si la fila no existe; **409** si ya estaba resuelta (registrada, descartada o cerrada a mano: con dos operadores a la vez o un doble clic, el segundo recibe 409 y no se pisa la nota del primero). Una fila descartada **no se puede registrar** (409) ni descartar otra vez.
5. Cada reintento de PagoPlux es otra fila: descartar cada una.
6. **Si ya se había registrado por error** (se creó un aviso `PAGADO` sin cobro real): **«Anular registro»** (arriba) y después «Descartar» la fila. «Descartar» el aviso registrado no vale: el backend lo rechaza.
7. **Si se descartó por error** una fila cuyo cobro sí existía: la auditoría guarda el id y la nota está en la tabla; **reabrir la fila por SQL** (abajo, **empezando por su paso 1 obligatorio: mirar el aviso de esa transacción**) y aplicar el Procedimiento A.

**Respaldo por SQL** (solo si el portal no está disponible; rol dueño `aulas`, CT 103, `psql`). La bandeja no muestra el id de la fila: se busca así.

```sql
-- [V62 y V63] localizar la fila: las PAGADO sin resolver
SELECT id, received_at, transaction_id, state, amount_cents FROM pagoplux_rejected_notice WHERE upper(state) = 'PAGADO' AND resolved_at IS NULL ORDER BY received_at DESC;
-- [V62 y V63] descartarla sin dejar la nota en la tabla (es la única forma con V62, la base de producción hoy; anotar en la nota operativa la fecha, quién y por qué no hubo cobro)
UPDATE pagoplux_rejected_notice SET resolved_at = now() WHERE id = '<id>' AND resolved_at IS NULL;   -- 1 fila
-- [necesita V63] descartarla dejando la nota en la tabla (de 1 a 500 caracteres: fecha, quién y por qué no hubo cobro); así queda leída como una fila descartada
UPDATE pagoplux_rejected_notice SET resolved_at = now(), discard_note = '<nota>' WHERE id = '<id>' AND resolved_at IS NULL;   -- 1 fila
```

**Reabrir una fila descartada o resuelta sin aviso propio.** A esta receta se llega con una fila **descartada con la ola 3** (`discard_note` no nula), **resuelta con `created=false`** (su transacción ya tenía un aviso: límite 1 de §54.10) o **cerrada a mano por el SQL de la ola 2**; vuelve a la bandeja con su fecha de recepción original, fijada arriba si es `PAGADO`. **Necesita V63** (las sentencias de abajo que nombran `registered_event_id` o `discard_note` fallan sobre V62 con «column … does not exist» y no cambian nada). Con solo V62 no se publica una receta de reapertura: una fila que creó un aviso no se distingue de una cerrada a mano, y reabrirla sin mirar dejaría un aviso vivo con su fila otra vez registrable; consultar con el responsable de la plataforma.

**Paso 1, obligatorio: mirar el aviso de esa transacción antes de reabrir** (la transacción es la del cobro de la fila, tal como figura en el panel de PagoPlux). Una fila resuelta solo dice que se registró un aviso o que se descartó, **no que ese aviso ya no exista**: la que cerró «Registrar aviso» con la imagen anterior a V63 no guarda el enlace (`registered_event_id` nulo, igual que una cerrada a mano) y su aviso puede seguir vivo; reabrirla y registrarla otra vez con un id corregido crearía **un segundo aviso vivo para un solo cobro real**.

```sql
-- [V62 y V63] OBLIGATORIO antes de reabrir: el aviso de esa transacción (con el id del cobro en el panel de PagoPlux)
SELECT id, state, amount_cents, intent_id, processed_at, note FROM pagoplux_event WHERE transaction_id = '<id_transaccion>';
-- [V62 y V63] OBLIGATORIO antes de reabrir: el aviso que ESA fila pudo crear con otro id (un registro nace con paid_at = la hora de recepción de la fila; vale también con la imagen anterior a V63, que no guarda el enlace)
SELECT e.id, e.transaction_id, e.state, e.amount_cents, e.intent_id, e.processed_at, e.note
  FROM pagoplux_event e JOIN pagoplux_rejected_notice q ON q.received_at = e.paid_at WHERE q.id = '<id de la fila>';
```

**Regla: si existe un aviso de esa transacción —con nota `REGISTRADO:`, vinculado a un pedido, abierto o ya cerrado— NO reabrir la fila:** se corrige ese aviso (Procedimiento A: «Anular registro» si lo creó «Registrar aviso» con V63 y tiene fila de origen, o la receta SQL de corrección si no la tiene). Solo si **ninguna de las dos consultas devuelve un aviso** se sigue con el paso 2. Si la fila no trae `transaction_id`, buscar el id del cobro en el panel de PagoPlux (importe y hora de recepción) y usar la primera consulta con ese id.

**Paso 2: reabrir.** Solo vale para una fila **sin enlace** (`registered_event_id` nulo): una fila con aviso se reabre con «Anular registro», no por SQL.

```sql
-- [necesita V63] las filas descartadas con su nota (la única forma de leerla)
SELECT id, received_at, resolved_at, transaction_id, state, amount_cents, discard_note FROM pagoplux_rejected_notice WHERE discard_note IS NOT NULL ORDER BY resolved_at DESC;
-- [necesita V63] reabrir una, SOLO tras el paso 1. El NOT EXISTS repite la primera consulta del paso 1 con el id que la fila llegó a leer: es una red de seguridad y no sustituye al paso 1, que también cubre una fila sin id legible o registrada con otro id
UPDATE pagoplux_rejected_notice SET resolved_at = NULL, discard_note = NULL
 WHERE id = '<id>' AND resolved_at IS NOT NULL AND registered_event_id IS NULL
   AND NOT EXISTS (SELECT 1 FROM pagoplux_event e WHERE e.transaction_id = pagoplux_rejected_notice.transaction_id);   -- 1 fila
```

Ambas son **correcciones manuales fuera de la aplicación** y no dejan rastro en la auditoría del portal: **anotar el motivo** (una nota operativa con fecha, id de la fila y por qué). Reabrir una fila resuelta con `created=false` no toca el aviso que ya existía.

**Consultas útiles** (cada una dice si corre en **V62**, la base de producción hoy, y en V63, o si **necesita V63**: las columnas `registered_event_id` y `discard_note` no existen antes y la consulta falla con «column … does not exist» sin cambiar nada):

```sql
-- [V62 y V63] Filas de cuarentena ya resueltas (salen de la lista; la tabla las conserva)
SELECT received_at, resolved_at, transaction_id, state, amount_cents FROM pagoplux_rejected_notice WHERE resolved_at IS NOT NULL ORDER BY resolved_at DESC;
-- [necesita V63] las mismas, con cómo se resolvió cada una: registered_event_id = la registró «Registrar aviso»; discard_note = se descartó; ninguna = ya existía el aviso de esa transacción o la cerró el SQL de la ola 2
SELECT received_at, resolved_at, transaction_id, state, amount_cents, registered_event_id, discard_note FROM pagoplux_rejected_notice WHERE resolved_at IS NOT NULL ORDER BY resolved_at DESC;
-- [V62 y V63] ¿Ya se resolvió una transacción? (en N-1, antes de actuar sobre una fila PAGADO: una fila con resolved_at no nulo NO dice que el cobro ya se aplicó, solo que se registró un aviso de esa transacción (que puede seguir abierto, vinculado y liquidado o descartado) o, desde la ola 3, que la fila se descartó: ver el aviso y el pedido de abajo antes de actuar)
SELECT id, received_at, resolved_at FROM pagoplux_rejected_notice WHERE transaction_id = '<id_transaccion>' ORDER BY received_at;
-- [necesita V63] lo mismo, con cómo se resolvió cada fila (enlace al aviso que creó, o descartada)
SELECT id, received_at, resolved_at, registered_event_id, discard_note IS NOT NULL AS descartada FROM pagoplux_rejected_notice WHERE transaction_id = '<id_transaccion>' ORDER BY received_at;
-- [V62 y V63] El aviso de esa transacción (abierto, vinculado, cerrado o descartado); su pedido, con la consulta del paso 6 del Procedimiento A
SELECT id, state, amount_cents, intent_id, processed_at, note FROM pagoplux_event WHERE transaction_id = '<id_transaccion>';
-- [V62 y V63] Avisos registrados a mano que siguen abiertos (el prefijo de la nota desaparece al cerrarse el aviso). En V62 ninguno tiene fila de origen: son los que «Anular registro» no podría anular y los que corrige la receta SQL de arriba
SELECT id, transaction_id, amount_cents, paid_at, received_at FROM pagoplux_event WHERE processed_at IS NULL AND intent_id IS NULL AND note LIKE 'REGISTRADO: %' ORDER BY received_at;
-- [necesita V63] Los registrados a mano abiertos SIN fila de origen: «Anular registro» los rechaza con 409; se corrigen con la receta SQL de arriba
SELECT e.id, e.transaction_id, e.amount_cents, e.paid_at, e.received_at FROM pagoplux_event e
 WHERE e.processed_at IS NULL AND e.intent_id IS NULL AND e.note LIKE 'REGISTRADO: %'
   AND NOT EXISTS (SELECT 1 FROM pagoplux_rejected_notice q WHERE q.registered_event_id = e.id) ORDER BY e.received_at;
-- [necesita V63] Las filas descartadas con su nota (la única forma de leerla; ver también el Procedimiento C)
SELECT id, received_at, resolved_at, transaction_id, state, amount_cents, discard_note FROM pagoplux_rejected_notice WHERE discard_note IS NOT NULL ORDER BY resolved_at DESC;
```

**Datos del pagador (menores de la ola 2).** El saneador (`ParamSanitizer`) también quita, sin dejar hueco, los caracteres de formato de Unicode (ancho cero, direccionales, BOM; el unidor de ancho cero deshace los emoji compuestos: aceptado). El **correo no se corrige en silencio:** si el saneado lo altera (`o&brien@x.com`, `a=b@x.com`, uno con un carácter invisible), `/api/tenant/pagoplux/intents` y `/api/public/pagoplux/intents` responden **422 `payer.email`** (la propiedad `field` nombra el campo). El nombre del establecimiento se valida como en §54.3.

**Límites conocidos de la ola 2** (ADR [[0132-pagoplux-reconciliacion-desde-la-bandeja]]; los tres que dicen «superado» los cierra la ola 3, que aún no está desplegada: valen para producción hasta `v2.16.0` y para cualquier retroceso a `v2.15.0`):

- **Un `PAGADO` real que llega DESPUÉS de «Registrar aviso»** para la misma `(id_transaccion, PAGADO)` se trata como un **repetido** (200, ignorado): sus datos (identificación, tarjeta, comprobante) no se mezclan con los del aviso registrado y el operador lo vincula a mano.
- **Los avisos registrados no llevan hash de identificación,** así que nunca se auto-liquidan. Si uno se vincula y el pedido acaba en `REVIEW` por un conflicto del consumidor (p. ej. un plan que ya no admite el pago) y se usa «Liberar», el aviso **se reabre sin la marca `REGISTRADO:`**; con `require-identification-match=true` (el valor por defecto) igualmente no se auto-liquidaría, porque no hay hash que comparar.
- **(Superado en la ola 3) «Descartar» sobre un aviso registrado (`REGISTRADO:`) es definitivo con la imagen de la ola 2:** el aviso queda cerrado con la nota del descarte, la fila de cuarentena ya estaba resuelta y **cualquier entrega posterior de esa transacción se deduplica contra el aviso descartado** (200, sin acceso ni liquidación). No hay forma de reabrirlo desde la aplicación. **Desde la ola 3 el backend lo rechaza con 409** y se usa «Anular registro»; el límite sigue valiendo con la imagen de la ola 2 (p. ej. tras un retroceso, §54.7).
- **(Superado en la ola 3) Un aviso registrado con el id o el importe equivocados solo se corregía por SQL** con la imagen de la ola 2; desde la ola 3 se deshace con «Anular registro» y se registra de nuevo (arriba). La receta SQL queda solo para un aviso sin fila de origen.
- **Retroceso a N-1 (`v2.14.0`):** los avisos registrados abiertos pierden la guarda (con `require-identification-match=false` N-1 los liquida solo), los Workers conservan botones que darían 404 y las filas resueltas siguen apareciendo como «Posible pago sin aplicar» (§54.7).
- **La nota `REVISIÓN MANUAL:` puede ser reemplazada por la del sistema** si el pedido se vuelve a revisar (reclamo ajeno o importe o identificación distintos); el pedido conserva transacción y estado y la auditoría conserva el id.
- **Un 422 en el diálogo de registrar o de enviar a revisión no relee la bandeja** (un dato mal tecleado se corrige en el diálogo); un 404 o un 409 sí.
- **(Superado en la ola 3) No había descarte de una fila de cuarentena en la aplicación** con la imagen de la ola 2: solo una `PAGADO` se resolvía registrándola y una sin cobro real se cerraba por SQL; desde la ola 3 cualquier fila se descarta con una nota (Procedimiento C). La cuarentena sigue sin retención ni purga. Si PagoPlux reintenta sin fin un `PAGADO` ilegible, cada reintento es otra fila fijada (hasta 100 desplazan a lo demás de la lista): se confirma con la política de reintentos del sandbox.
- **Siguen esperando al sandbox** I2 (importe distinto), I4 (colisión de `id_transaccion` entre entornos), I7 (reembolso manual y fin del acceso), I8 (script del Paybox en el origen de la institución) y M5 (caracteres del `id_transaccion` en cuarentena). La lista de comprobaciones del sandbox (§54.5) **no cambia**.

**Vuelta atrás:** §54.7 (`rollback.sh` a `v2.14.0` solo mientras no exista ninguna fila `PAGOPLUX`; lo que pierde N-1 está allí).

### 54.10 Ola 3 (`v2.16.0`, V63): anular un registro y descartar una fila de cuarentena

ADR [[0134-pagoplux-anular-registro-y-descartar-cuarentena]]. **Desplegada el 2026-11-20 como `v2.16.0`:** rama `claude/pagoplux-ola3-bandeja` (desde `main` `55f3c5ef`, tras `v2.15.1`), **fusionada a `main` (`ef154325`, con el arreglo de PayPal de §56) y etiquetada sobre `a2f4d843`**; backend a las 11:42–11:44 UTC con el respaldo `pre-deploy-v2.16.0` (Flyway V62 → V63, `max(version)` 63, 0 `ERROR`), y los Workers `aulasvirtuales-frontend` `9c21a531` y `aulasvirtuales-admin` `8710a110` (anteriores para volver atrás, de `v2.15.1`: `ec9e4fcb` y `f8fd6d1e`). PagoPlux sigue apagado. Etiqueta **`v2.16.0`** (`CONTRIBUTING.md`: funciones nuevas y migración `additive` suben la Y; el `CHANGELOG.md` ya trae su sección). **Sin variables nuevas.** Los procedimientos del operador están en §54.9 (A: corregir un registro con «Anular registro»; C: «Descartar» una fila); aquí, el despliegue, lo que cambia, las comprobaciones y los límites.

**Despliegue (hecho el 2026-11-20 con estos pasos; queda como receta).**

1. `deploy.sh v2.16.0 --yes` en `tmux` en el CT 103 (respaldo `pre-deploy-v2.16.0`); Flyway **V62 → V63** (dos columnas nulas, sin valor por defecto ni índice). Comprobar `max(version)` = 63, las tres consultas nuevas de la cabecera de §54 (columnas de V63, 0 filas con enlace o nota, `confdeltype` = `n`) y 0 `ERROR` en `app` ×2 y `platform-app`.
2. **Los Workers después del backend, los dos:** `make deploy-workers YES=1` (el cambio de pantalla es solo de la bandeja del portal, en `aulasvirtuales-admin`; `aulasvirtuales-frontend` sale con la etiqueta). **El orden importa:** con el Worker nuevo y el backend anterior los botones nuevos darían 404 y el Worker ofrecería «Descartar» sobre un aviso registrado (el backend anterior lo acepta y es definitivo, §54.7).
3. Humo: el de §54.5. Con una sesión de plataforma, `/console/billing/pagoplux` abre. En producción no hay filas de cuarentena ni avisos registrados (PagoPlux está apagado): no hay botones nuevos que ver, y las acciones se comprueban en staging o con la institución de pruebas de §54.2 (abajo).
4. Ninguna fila existente se enlaza ni se reabre: un aviso registrado con la ola 2 (ninguno esperado) no tiene fila de origen y «Anular registro» lo rechaza con 409; se trata con la receta SQL de §54.9.

**Qué cambió en la bandeja** (`/console/billing/pagoplux`, solo `PLATFORM_ADMIN`; cada acción queda en la auditoría del portal con **ids y desenlace, nunca la nota**; un 4xx no se audita):

- **«Anular registro»** (botón en un aviso de **«Avisos sin casar»** que creó «Registrar aviso» y sigue abierto; `POST /api/platform/pagoplux/inbox/events/{id}/annul`, sin cuerpo, auditoría `pagoplux.inbox.annul` con `event=<id> quarantine=<id>`). Un diálogo de confirmación, sin nota. Borra el aviso y **reabre su fila de cuarentena** (`resolved_at` y `registered_event_id` nulos, con su fecha de recepción original: vuelve fijada arriba) en una sola transacción; nunca liquida ni toca un pedido. Solo vale para un aviso **abierto y sin pedido** creado por «Registrar aviso» desde una fila **enlazada** (V63): 404 si el aviso no existe (también el segundo de dos anulaciones simultáneas), 409 si está vinculado, cerrado, es real del webhook o no tiene fila de origen (en todos el aviso queda intacto). Solo se reabre la fila que creó el aviso: las de reintentos resueltas con `created=false` siguen resueltas.
- **«Descartar» una fila de cuarentena** (botón «Descartar» en **toda** fila de cuarentena de **«Avisos con otro estado»**, de cualquier estado o motivo; `POST /api/platform/pagoplux/inbox/quarantine/{id}/discard`, cuerpo `{note}`, auditoría `pagoplux.inbox.discard-quarantine` con `quarantine=<id>`). Nota obligatoria (1 a 500 caracteres, sin saltos de línea ni caracteres de control; 422 `note` **antes** de buscar la fila). Cierra la fila (`resolved_at = now()`, `discard_note`) sin crear aviso ni tocar pedidos; 404 si no existe, 409 si ya estaba resuelta (el segundo de dos operadores). Una fila descartada no se registra (409). La nota **solo se lee por SQL**.
- **«Descartar» un aviso** (`POST …/events/{id}/discard`, la acción de siempre): un aviso registrado a mano y abierto responde **409** y queda intacto; la interfaz ofrece «Anular registro» en su lugar. Cerraba su clave `(id_transaccion, PAGADO)` sin cobro aplicado y la entrega real de esa transacción se deduplicaba contra él.
- **«Vincular»** responde 404 si el aviso ya no existe cuando lo lee y 409 si desaparece (se anuló) entre esa lectura y el vínculo, siempre **antes de liquidar nada**. Residual aceptado: si la anulación gana después de asignar la transacción, el pedido queda `CLAIMED` con su transacción y aparece en «Pedidos atascados» («Enviar a revisión» o «Liberar»).
- **Interfaz:** un aviso registrado muestra «Vincular» y «Anular registro» (no «Descartar»); en «Avisos con otro estado», «Descartar» en cada fila de cuarentena (con un aviso fuerte en una `PAGADO`) y «Registrar aviso» solo en la `PAGADO`; el diálogo de «Registrar aviso» ya no dice que no se corrige, dice que se comprueben el id y el importe dos veces y que se deshace con «Anular registro». El campo `registered` del aviso lo manda el backend (de `Event.registeredManually()`): un backend que no lo manda se trata como «no registrado».

**Comprobaciones de la ola 3** (en staging o con la institución de pruebas de §54.2; **cada comprobación es de la aplicación y de la base**):

1. Con la credencial correcta, enviar al webhook un `PAGADO` con el importe ilegible (`"7,00"`): fila fijada arriba en «Avisos con otro estado» (500 al webhook, §54.5).
2. «Registrar aviso» con un `id_transaccion` y un importe **equivocados**: el aviso sale en «Avisos sin casar» con «Vincular» y «Anular registro» y **sin «Descartar»**; en BD, `registered_event_id` de la fila apunta a ese aviso.
3. «Anular registro»: el aviso desaparece, la fila reaparece **fijada arriba con la misma `received_at`**, con `resolved_at` y `registered_event_id` nulos; en `platform_audit`, `pagoplux.inbox.annul` con `event=… quarantine=…` y **sin** la nota. Volver a registrar con los datos correctos, vincular al pedido y comprobar que pasa a `PAID`.
4. Con otra fila: «Descartar» con una nota: sale de la lista; la nota está en `discard_note` y **no** aparece en `platform_audit`, en la respuesta de `GET /api/platform/pagoplux/inbox` ni en los logs de `app`; «Registrar aviso» sobre esa fila da 409 y volver a descartarla también.
5. `POST …/events/{id}/discard` sobre el aviso registrado: 409 y el aviso sigue abierto.
6. Dos pestañas (o un doble clic) en «Anular registro» sobre el mismo aviso: una anula y la otra recibe 404 y relee la bandeja.

**Límites conocidos de la ola 3** (ADR [[0134-pagoplux-anular-registro-y-descartar-cuarentena]]):

- **Registrar con un `id_transaccion` que ya tiene un aviso `PAGADO` resuelve la fila como `created=false` y no se deshace en la aplicación:** la fila queda resuelta sin enlace ni nota y el cobro de esa fila no tiene aviso propio. El diálogo avisa («Esa transacción ya tenía un aviso de pago registrado…»); se repara reabriendo la fila por SQL (§54.9, «Reabrir una fila descartada o resuelta sin aviso propio», empezando por su paso 1 obligatorio) y registrándola con el id correcto.
- **Un aviso registrado sin fila de origen no se anula en la aplicación** (registrado con la imagen anterior a V63): 409 y receta SQL (§54.9).
- **La nota de un descarte solo se ve por SQL** (consulta «necesita V63» de §54.9): ni la API, ni la bandeja, ni la auditoría, ni los logs.
- **Una fila reabierta conserva su fecha de recepción original:** vuelve arriba con la fecha vieja, no «ahora»; el aviso que se registre de nuevo toma otra vez esa fecha como `paid_at`.
- **La segunda de dos anulaciones simultáneas recibe 404** (el aviso ya no existe), no 409.
- **Descartar una `PAGADO` cuyo cobro sí existe deja ese dinero sin traza en el portal:** el diálogo lo advierte; se recupera reabriendo la fila por SQL y aplicando el Procedimiento A.
- **Un registro con un id equivocado que coincide con OTRO cobro real puede tragarse el aviso de ese cobro:** mientras el registro equivocado siga en pie, un aviso legible `(id, PAGADO)` de ese otro cobro se deduplica contra él (200, sin guardarse ni liquidar), y al anularlo se borra el único aviso de ese id sin que PagoPlux lo reenvíe: el pedido de ese pagador queda en «Pedidos atascados» y solo se liquida por SQL. Raro, pero con dinero: antes de anular, comprobar el pedido de esa transacción (§54.9, Procedimiento A, «Corregir un aviso registrado», paso 2).
- **La marca de «registrado a mano» sigue siendo el prefijo `REGISTRADO: ` de la nota:** un aviso registrado que se vinculó, acabó en `REVIEW` y se reabrió con «Liberar» ya no se reconoce como registrado (no se anula y «Descartar» lo acepta); `M-T1-4` del backlog.
- Sin cambios: un 422 en un diálogo no relee la bandeja (404 y 409 sí); los límites de §54.9 que no dicen «superado»; y siguen esperando al sandbox I2, I4, I7, I8 y M5. **El huérfano del cobro tardío de PayPal**, la pieza que seguía a esta ola, está en la rama `claude/paypal-cobro-tardio-huerfano` (apilada sobre esta; §56).

**Vuelta atrás:** §54.7 («V63 y el retroceso de imagen»: `rollback.sh` a `v2.15.0` solo mientras no exista ninguna fila `PAGOPLUX`; un aviso registrado con la imagen anterior no tiene enlace; el Worker de administración conserva botones que darían 404 y ofrecería «Descartar» sobre un aviso registrado).

## 55. Contrapresión del pool, «Mis cursos» y topes de memoria (sin migración)

ADR [[0129-contrapresion-del-pool-mis-cursos-y-topes-de-memoria]]. Backend e infraestructura (`compose.prod.yml`), más un ajuste menor del frontend (tres pantallas dejan de confundir el 503 `SERVICE_BUSY` con un fallo de PayPal o de la búsqueda en vídeos): `make deploy-workers` antes o después del backend, el orden da igual. **Sin migración propia.** Sale en `v2.13.0`, junto con PagoPlux (§54, V60).

**Memoria real** en el CT 103 (medida el 2026-11-19 con `v2.12.1` y poco tráfico: cada `app` 1,1–1,2 GiB, `platform-app` 1,0 GiB, `postgres` 127 MiB; el CT comparte RAM con los contenedores `tiendita-*`, de 1 GiB cada uno). Para volver a medir:

```bash
docker stats --no-stream --format 'table {{.Name}}\t{{.MemUsage}}\t{{.MemPerc}}'
```

Si una réplica de `app` ya usa más de 4 GB, o `platform-app` más de 2,5 GB, o `postgres` más de 3 GB, subir su tope en el `.env` de `infra/` antes de `deploy.sh`.

**Variables nuevas, opcionales** (`.env` de `infra/`, ya declaradas en `compose.prod.yml`):
- `APP_MEM_LIMIT` (6g, **por réplica**): la JVM toma el 75 % como heap máximo, 4,5 GB. Al subir `APP_REPLICAS`, revisar la suma: con dos réplicas los topes suman 20 GB de los 24 del CT.
- `ADMIN_MEM_LIMIT` (4g): `platform-app`, heap máximo 1,6 GB (40 %).
- `POSTGRES_MEM_LIMIT` (4g).
- `DB_POOL_CONNECTION_TIMEOUT_MS` (10000): cuánto espera una petición por una conexión libre del pool. Antes 30 s.

**Qué cambia:**
- Con el pool agotado, o la base sin responder, la API responde **503 `SERVICE_BUSY`** con `Retry-After: 2` a los 10 s, en vez de un 500 a los 30 s. En el log, una línea `Database unavailable: <causa>` sin traza.
- `GET /api/tenant/me/courses` hace un número fijo de consultas, sea cual sea el número de cursos.
- `app`, `platform-app` y `postgres` tienen tope de memoria; al parar, Docker espera 45 s a las JVM y 60 s a Postgres (antes 10 s).

**Comprobación tras desplegar:**

```bash
docker inspect --format '{{.Name}} mem={{.HostConfig.Memory}} grace={{.Config.StopTimeout}}' $(docker ps -q)
```

`mem` debe ser 6442450944 en las `app` y 4294967296 en `platform-app` y `postgres`; `grace`, 45 y 60. Si `mem` sale 0 y `docker compose up` avisó «Your kernel does not support memory limit capabilities», el CT no delega el controlador de memoria: el límite no se aplica (nada se rompe; revisar la configuración de cgroups del CT).

```bash
docker exec <contenedor de app> java -XX:+PrintFlagsFinal -version | grep MaxHeapSize
```

`MaxHeapSize` ≈ 4831838208 (4,5 GB).

**Qué vigilar:**
- Reinicios de `app` con `OOMKilled` (`docker inspect --format '{{.State.OOMKilled}}' <contenedor>`): el tope se queda corto, subir `APP_MEM_LIMIT`.
- Líneas `Database unavailable` en el log: el pool de 8 se agota. Mirar qué lo retiene antes de subir `DB_POOL_SIZE`.

**Humo:** el de §52. Con sesión, «Inicio» y «Cursos» de una institución cargan como antes.

**Vuelta atrás:** `rollback.sh` a la etiqueta anterior (sin migración). Para quitar solo un tope sin volver atrás: `APP_MEM_LIMIT=0` en el `.env` y recrear `app`.

## 56. PayPal: el primer cobro sobre una membresía ya cerrada se reembolsa (`v2.16.0`, sin migración)

ADR [[0135-paypal-cobro-huerfano-sobre-membresia-cerrada]] · plan `docs/superpowers/plans/2026-11-20-paypal-cobro-tardio-huerfano.md`. **Desplegada el 2026-11-20 como `v2.16.0`:** rama `claude/paypal-cobro-tardio-huerfano`, **apilada sobre la de la ola 3 de PagoPlux** (`claude/pagoplux-ola3-bandeja`, §54.10), fusionada a `main` en `ef154325` junto con la ola 3. Salió con la misma etiqueta que la ola 3 (backend y los dos Workers; el detalle del despliegue está en §54.10). **Sin migración (Flyway sigue en V63) ni variables nuevas.** PagoPlux no cambia: su prepago ya rechaza una fila cerrada antes de escribir.

**Qué pasaba.** Si alguien aprueba en PayPal una membresía cuya fila local ya se cerró (`CANCELLED`, sin baja pedida y sin haber tenido nunca periodo: la `PENDING` que cerró el barrido de 24 h, el alta pública que la retoma pasadas 20 h, el cambio a PagoPlux pasados 15 min, suspender al usuario o a la institución…), PayPal cobra el primer ciclo (no deja invalidar una suscripción sin aprobar) y el backend lo registraba como una venta normal: **acreditaba a la institución** (asientos `SALE`, `PROCESSOR_FEE` y `SALE_COMMISSION`), no reembolsaba al pagador, la cuenta de un alta pública ya estaba borrada y la página de retorno decía «no se completó». **No existe ningún cierre de las `PENDING` de PayPal a los 15 minutos:** los 15 min son la guarda `PAYPAL_SWITCH_MIN_AGE`, que impide cambiar a PagoPlux una `PENDING` joven.

**Qué hace ahora** (`MemberSubscriptionService`):

- **Cobro huérfano** (`isOrphanCharge`: fila cerrada **y** sin baja pedida **y** sin periodo, decidido por el estado de la fila y no por la fecha del cobro): la venta se registra como **cobro tardío** (`billing_payment.late_charge = true`, **ningún asiento** en el libro mayor), se **reembolsa entera** por la tubería que ya existía (clave `late-<saleId>`; si PayPal falla, el tic de billing lo reintenta cada 10 min, `app.billing.cancel-retry-delay`) y se vuelve a pedir la baja de la suscripción en PayPal con el motivo «Membresía no vigente». La fila sigue `CANCELLED`, la cuenta borrada no se recrea y **nunca se reabre la fila**. Repetir el mismo evento no duplica el pago ni el reembolso, y una segunda venta del mismo huérfano (la baja falló y PayPal cobra otro ciclo) también se reembolsa, con su propia clave.
- **No cambia** un cobro legítimo: la primera venta de una `PENDING` abierta acredita y activa, una renovación de una `ACTIVE` acredita, y una fila cerrada **con** periodo conserva las reglas de siempre (cobro posterior a una baja pedida = tardío, con la nota `LATE_CHARGE` y «Baja pedida»; una renovación legítima reabre una `EXPIRED`).
- **Guarda de cierre:** `closeNow` ya no cierra una `PENDING` que tiene una venta registrada (el cobro legítimo ganó la carrera con el barrido, el alta que retoma o el cambio a PagoPlux): la fila sigue `PENDING`, con su cuenta, y la conciliación que sigue a esa venta la activa. En el alta que retoma eso es un 409 `MEMBERSHIP_EXISTS`, en el cambio con sesión a PagoPlux y en «mantener» un 409 `BILLING_STATE`. `remoteEnded` (PayPal ya dice `CANCELLED` o `EXPIRED`) cierra como siempre.
- **Página de retorno** (`/unirse/retorno`, mensaje `membership.return.failed`, es/en, en `aulasvirtuales-frontend`): dice que si PayPal llegó a cobrar algo se reembolsa automáticamente y que se revise el estado en PayPal antes de reintentar. No promete plazo.

**Cómo se ve** (solo ids, nunca correo, nombre ni importe):

- Log de `app`, un huérfano nuevo deja **dos `WARN`**: «Cobro huérfano: la venta <id> llegó a la membresía <id> de la institución <id>, cerrada y sin haber tenido periodo; se reembolsa entero» y «Cobro tardío <pago> de la membresía <id>: se reembolsa entero». Si PayPal acepta el reembolso, un `INFO` «Cobro tardío <pago> reembolsado en PayPal (<reembolso>); lo absorbe la plataforma»; si no, un `WARN` «Cobro tardío <pago>: reembolso en PayPal no hecho (<clase>, PayPal no disponible o rechazado para esta venta); lo reintenta el tic». La guarda de cierre deja un `WARN` «La membresía <id> de la institución <id> ya tiene una venta registrada: no se cierra, la concilia PayPal». Y una `PENDING` con una venta acreditada que PayPal cancela o vence deja un `WARN` «La membresía <id> de la institución <id> tiene una venta acreditada y PayPal terminó su suscripción: se cierra sin periodo y sin reembolso, revisar y reembolsar a mano (docs/deploy.md §56)»: es un huérfano ya acreditado que nada reembolsa, y se trata con la consulta de abajo.
- **Nota del evento `ORPHAN_CHARGE`** («cobro huérfano (membresía cerrada sin periodo): se reembolsa entero») en `paypal_event.error` (la columna guarda también las notas de los eventos procesados). Cuando llega el `PAYMENT.SALE.REFUNDED` de ese reembolso, la nota es `LATE_CHARGE_ABSORBED` y el libro mayor no se toca. La nota también queda en un evento que **no reembolsó nada** cuando su venta ya estaba registrada en esa misma fila (por ejemplo, el reintento del aviso de un huérfano que el comportamiento anterior ya acreditó): esa venta es de las que busca la consulta de abajo.

  ```sql
  -- Esquema: paypal_event (V27, tabla global sin RLS). Solo lectura. Cobros huérfanos tratados por este cambio.
  SELECT id, event_type, resource_id, received_at, processed_at, error FROM paypal_event
   WHERE error LIKE 'cobro huérfano%' ORDER BY received_at DESC LIMIT 50;
  ```

- **«Bajas pendientes»** (portal → Cobros): si el reembolso no se pudo hacer, el cobro aparece como **`LATE_CHARGE`** (destacado pasadas 24 h) hasta que el tic lo reembolse. Es lo mismo que ya veía un cobro tardío por baja pedida.

  ```sql
  -- Esquema: billing_payment (V27, V30, V45; tabla global sin RLS). Solo lectura. Los cobros tardíos (por baja pedida o huérfanos) aún sin
  -- reembolsar, que es lo que «Bajas pendientes» lista como LATE_CHARGE. Ninguno debería durar más de unos minutos (el tic reintenta cada 10).
  SELECT p.id, p.tenant_id, p.member_subscription_id, p.paypal_sale_id, p.paid_at FROM billing_payment p
   WHERE p.late_charge AND p.status = 'COMPLETED' AND p.paypal_sale_id IS NOT NULL ORDER BY p.paid_at;
  ```

**Huérfanos que el comportamiento anterior ya acreditó (detección y remedio; no hay código).** El cambio no repara lo ya acreditado. **El 2026-11-20, justo tras desplegar `v2.16.0`, se ejecutó contra producción una versión de solo recuentos de esta consulta** (sin ids ni importes): 0 huérfanos posibles, 0 cobros tardíos sin reembolsar, 0 membresías `PENDING` con venta, 0 eventos con la nota `ORPHAN_CHARGE` y **0 ventas de PayPal de membresías en total**, así que no había nada que reembolsar. **El dueño ejecuta la consulta completa** (la de abajo, con ids) cuando haya ventas, y reembolsa lo que salga. **Y la repite periódicamente, no solo tras un retroceso:** **cada semana durante el primer mes** después del despliegue, y **después de cualquier incidente de PayPal o caída del webhook** (de PayPal hacia el backend) y de cualquier retroceso de imagen. La razón: aunque ya no se acrediten huérfanos nuevos, hay un camino que sigue dejando uno **sin reembolso y sin ninguna pantalla**: una `PENDING` cuya primera venta ya se acreditó y que PayPal cancela o vence (`remoteEnded`) se cierra con la venta acreditada, sin periodo y sin reembolso (comportamiento anterior, intacto a propósito). Ese camino deja un `WARN` con ids en el log de `app` («tiene una venta acreditada y PayPal terminó su suscripción: se cierra sin periodo y sin reembolso»), pero nadie más lo ve: **esta consulta es la forma de encontrarlo**.

```sql
-- Esquema: billing_payment (V27, V30, V43, V45, V60), member_subscription (V30, V45) y ledger_entry (V30, V43); tablas globales sin RLS, así
-- que vale con el rol dueño o con el de la aplicación. Solo lectura. Probada sobre el DDL real de V1 a V63 en un Postgres 17 desechable.
-- Cada fila es un cobro de PayPal, acreditado a la institución, de una membresía cerrada que nunca fue miembro (sin periodo ni baja):
-- los huérfanos del comportamiento anterior y, además, la venta de una PENDING que PayPal canceló tras cobrar (límite 5 del ADR 0135).
-- acreditado_cents es lo que el libro mayor dejó a la institución por ese cobro (venta menos tarifa y comisión).
SELECT p.id AS payment_id, p.tenant_id, m.id AS member_subscription_id, m.paypal_subscription_id, p.paypal_sale_id, p.amount_cents, p.paid_at,
       m.status AS member_status,
       (SELECT sum(e.amount_cents) FROM ledger_entry e WHERE e.payment_id = p.id) AS acreditado_cents
  FROM billing_payment p
  JOIN member_subscription m ON m.id = p.member_subscription_id
 WHERE p.kind = 'MEMBERSHIP' AND NOT p.late_charge AND p.paypal_sale_id IS NOT NULL AND p.status = 'COMPLETED'
   AND m.status IN ('CANCELLED', 'EXPIRED') AND m.current_period_end IS NULL AND m.cancel_requested_at IS NULL
 ORDER BY p.paid_at;
```

Sin filas: no hay nada que hacer. Con filas, para cada una:

1. **Cancelar su suscripción en PayPal es obligatorio** (`paypal_subscription_id`; comprobar en el panel que queda `CANCELLED`) y se hace **antes** de reembolsar: mientras siga activa, PayPal cobra el ciclo siguiente. **Antes del despliegue, la imagen vieja volvería a acreditar ese ciclo** (es justo el defecto que arregla este cambio); después, el código nuevo lo reembolsaría por su cuenta, pero el pagador volvería a pagar sin necesidad, esperaría otro reembolso y la plataforma absorbería otra tarifa de PayPal. Después, en el panel de PayPal, buscar la venta por `paypal_sale_id` y **reembolsarla entera**.
2. **No hay nada más que hacer en la aplicación:** el aviso `PAYMENT.SALE.REFUNDED` se concilia solo (`PayPalWebhookService.saleReversed` → `MemberSubscriptionService.recordReversal`: asiento `REFUND` por el bruto, devolución proporcional de la comisión como `COMMISSION_REFUND`, idempotente por `ledger_entry_external_ref`, y el pago pasa a `REFUNDED`). Si el aviso se pierde, el repaso diario de reembolsos perdidos (`LostRefundRecovery`, §50) lo recupera para ventas de los últimos `billing.hold_days` + 7 días (7 + 7 por defecto).
3. Volver a ejecutar la consulta: la fila sale cuando el pago pasa a `REFUNDED`. Si sigue pasado un día, buscar en `paypal_event` el evento de esa venta (`resource_id`) y revisar el log de `app`.
4. **La tarifa de PayPal queda a cargo de la institución en estos:** `recordReversal` devuelve el bruto y la comisión, no el `PROCESSOR_FEE`, así que a la institución le quedan esos pocos centavos debitados. Si la plataforma quiere absorberlos como en los cobros huérfanos nuevos, es un `ADJUSTMENT` con nota desde el portal. Si la institución ya retiró ese saldo, el reembolso puede dejarlo negativo (§24.8).

**Despliegue.** Sin migración ni variable: va con el de la ola 3 (§54.10) o detrás de ella. Si sale **junto** con la ola 3, una sola pasada: `deploy.sh v2.16.0 --yes` y después `make deploy-workers YES=1`; sin comprobación de esquema nueva (Flyway sigue en V63). El texto de la página de retorno viaja en el frontend de las instituciones; `make deploy-workers` los despliega los dos igual.

**Qué falta verificar contra el sandbox de PayPal** (todo se probó solo con el doble `FakePayPal`):

1. Aprobar una suscripción cuya fila ya se cerró (en staging, por ejemplo: alta pública de prueba sin aprobar, adelantar `created_at` de su `PENDING` más de 20 h con SQL y repetir el alta con el mismo correo y la misma contraseña, que la cierra; después aprobar la pestaña antigua). Esperado: PayPal cobra el primer ciclo, `late_charge = true` en `billing_payment`, **ningún asiento** en `ledger_entry` para ese pago, la nota `ORPHAN_CHARGE`, el reembolso con la clave `late-<saleId>` y la suscripción cancelada con el motivo «Membresía no vigente»; la fila sigue `CANCELLED`.
2. Que la baja de una suscripción ya cancelada se acepta (el código lo da por bueno) y que el `PAYMENT.SALE.REFUNDED` de ese reembolso llega con la nota `LATE_CHARGE_ABSORBED` (ya pendiente en §38, punto 4).

**Vuelta atrás.** Este cambio no añade migración, pero **sale dentro de `v2.16.0` y el retroceso de imagen sigue sujeto a la condición de §54.7 (ninguna fila `PAGOPLUX`: las cinco cifras de «Comprobar antes de retroceder la imagen» en 0)**; `rollback.sh` no comprueba esa condición (solo mira la compatibilidad del esquema), así que esa consulta se ejecuta **antes**. Cumplida la condición, `rollback.sh` a la etiqueta anterior (`v2.15.0`) devuelve el comportamiento previo de este cambio. El efecto es solo sobre los huérfanos **nuevos**: la imagen anterior vuelve a acreditarlos (y a cerrar una `PENDING` que ya cobró), así que tras un retroceso hay que ejecutar la consulta de arriba cada semana mientras la imagen anterior siga en marcha; los cobros que el código nuevo ya registró como tardíos (`late_charge`) los conoce la imagen anterior desde V45. **El texto de la página de retorno es cosmético, pero la imagen anterior no reembolsa lo que el texto promete:** si se retrocede el backend, devolver también `aulasvirtuales-frontend` a `v2.15.1` (`wrangler rollback` o redesplegarlo desde esa etiqueta).

**Límites conocidos** (ADR [[0135-paypal-cobro-huerfano-sobre-membresia-cerrada]]): la tarifa de PayPal de cada huérfano nuevo la absorbe la plataforma; PayPal no deja invalidar una suscripción sin aprobar, así que detectar y reembolsar es la única defensa completa; si la baja en PayPal sigue fallando nada la reintenta por calendario y cada ciclo se reembolsa; una `PENDING` con venta acreditada que PayPal cancela se sigue cerrando con la venta acreditada y sin reembolso (deja un `WARN` con ids y entra en la consulta de arriba, que por eso se repite cada semana el primer mes); la baja de la institución de una sucesora `PENDING` ya cobrada no queda aplicada hasta repetirla; el estado «no se completó» de la página de retorno se deriva solo del estado de la fila.

## 57. Checkout único y perfiles de facturación (**V64 aditiva**, sin variables nuevas)

ADR [[0136-checkout-unico-en-pagar]] y [[0137-perfiles-de-facturacion-guardados-con-consentimiento]] · spec `docs/superpowers/specs/2026-11-21-checkout-unico-y-perfiles-de-facturacion-diseno.md` · plan `docs/superpowers/plans/2026-11-21-checkout-unico-y-perfiles-de-facturacion.md`. Rama `claude/checkout-unico-perfiles-facturacion` (desde `main` `ed384286`, `v2.16.3`). **Sin empujar, fusionar, etiquetar ni desplegar**; la etiqueta la fija quien publique (`CONTRIBUTING.md`).

**Qué cambia:** «Comprar» y «Elegir plan» de `/admin/billing` llevan directo a `/pagar`, que pasa a ser el único checkout de PayPal y PagoPlux (resumen, medio, facturación y un botón; el Paybox se abre en el mismo clic). Perfiles de facturación guardados con consentimiento (institución y personales), cifrados. `EcuadorId` admite el RUC de sociedades y de entidades públicas. Sin cambios en liquidación, webhooks, PayPal, tarifas ni planes.

**Migración V64** (`V64__billing_profile.sql`, `-- compat: additive`): tabla nueva `billing_profile` (datos del pagador en `data_enc`, cifrados con `SecretBox` y la clave maestra; `consent_at`, `consent_by`; un predeterminado por ámbito con dos índices únicos parciales), **con RLS forzada** (a diferencia de las demás tablas de cobros) y **fuera del respaldo nativo**. El backend anterior no la conoce ni la lee.

**Variables:** ninguna nueva. Los perfiles usan `SETTINGS_MASTER_KEY`, ya obligatoria; sin ella guardar y editar responden 503 `BILLING_PROFILE_UNAVAILABLE` y **la lista vuelve vacía** con `canSave: false`: los perfiles existentes **no se muestran, pero no se borran** (reaparecen al volver la clave), así que una lista vacía no significa que no haya perfiles. Se compra igual, sin la casilla.

**Endpoints nuevos** (instituciones): `GET /api/tenant/billing/checkout/options?purpose=PLAN|PACK&ref=` (`billing:manage`, solo lectura) y `GET|POST /api/tenant/billing-profiles`, `PUT|DELETE /api/tenant/billing-profiles/{id}`.

### 57.1 Orden de despliegue: backend ANTES que frontend

1. **Backend** (`deploy.sh <etiqueta> --yes`): Flyway V63 → V64; trae `checkout/options` y la API de perfiles.
2. **Después, los Workers** (`make deploy-workers YES=1`).

**Por qué:** la página `/pagar` nueva pide `checkout/options` en el servidor y trata cualquier 4xx como «no encontrado». Un frontend nuevo contra un backend viejo manda **cada «Comprar» a una página no encontrada (404)**. En el orden correcto no hay ventana rota: el frontend viejo no llama a nada nuevo.

### 57.2 Humo

1. `SELECT max(version::int) FROM flyway_schema_history WHERE success;` devuelve 64; y `SELECT relrowsecurity, relforcerowsecurity FROM pg_class WHERE relname = 'billing_profile';` devuelve una fila con **las dos a `true`**.
2. En una institución de pruebas, `/admin/billing` → «Comprar» un paquete: va directo a `/pagar?purpose=PACK&ref=…&return=%2Fadmin%2Fbilling`, sin diálogo, con el nombre, lo que incluye y el total del paquete.
3. Los logotipos de los medios cargan (`/payments/pagoplux.svg` y `/payments/paypal.svg` responden 200 `image/svg+xml` en el host de la institución, no 404).
4. La casilla «Guardar estos datos para futuras compras» llega **sin marcar**.
5. «Datos de facturación guardados: N · Gestionar» aparece en «Plan y pagos» y el gestor abre.
6. Con PayPal configurado, elegir PayPal y «Continuar con PayPal» lleva a PayPal; cancelar allí vuelve a `/admin/billing` con «Volver al checkout».
7. Logs de `app` sin `ERROR`; ningún log con datos del pagador (solo ids y nombres de campo).

### 57.3 Vuelta atrás

- **Migración aditiva:** la imagen anterior del backend arranca con V64 y no toca `billing_profile`; no hay nada que deshacer. El retroceso de imagen sigue sujeto a la condición de §54.7.
- **Si hay que volver atrás el backend**, como en las demás secciones: `rollback.sh` y **volver atrás también los Workers del frontend** (un frontend nuevo contra un backend anterior pediría rutas que no existen: cada «Comprar» acabaría en una página no encontrada por `checkout/options`). El frontend viejo sí funciona contra el backend nuevo (usa los endpoints de siempre; el contrato de creación del pedido no cambió), así que se puede volver atrás solo los Workers sin tocar el backend.
- Los perfiles guardados mientras tanto siguen en la tabla, cifrados; vuelven a verse al redesplegar.

### 57.4 Rotar `SETTINGS_MASTER_KEY` con perfiles guardados

Rotar la clave (§6.10; §25.3 para los retiros) deja **ilegibles** los perfiles de facturación guardados: no hay re-cifrado. No se pierden en silencio: aparecen en el gestor como **«No se pueden leer»**, solo con «Borrar», y siguen contando para el tope de 5; el checkout no los ofrece. Editar uno lo reescribe con la clave nueva. Alternativa como parte de la rotación: borrar las filas de `billing_profile` (cada institución o persona puede volver a guardarlos al pagar) y avisar a las instituciones.

### 57.5 Pendiente antes de activar PagoPlux en producción (sandbox)

El sandbox de PagoPlux rechaza hoy las transacciones (§54, caso abierto con su soporte). Cuando cobre, comprobar:

1. **Apertura del Paybox:** que tras `Data.init` el clic programado en `#pay` abre la ventana, que `#modalPaybox` está vacío hasta abrir y se vacía al cerrar (la página lo usa para saber si abrió), que el segundo clic automático a los 300 ms no abre dos ventanas y que, si no abre en 2 s, el botón pasa a «Abrir la ventana de pago». Hoy solo está probado con el Paybox falso del e2e.
2. **Coincidencia de identificación en la liquidación** (`require-identification-match`): pagar con cédula y con **RUC de sociedad** y comprobar que el aviso devuelve una identificación que coincide con la del pedido; si no, el pago cae en «en revisión» (no se pierde, se concilia en la bandeja).
3. Si aparece un RUC real que no cumple el dígito verificador (aviso del SRI), la validación de sociedades se relaja con un cambio de código.

Tampoco probados: el sandbox de PayPal desde el checkout nuevo y el checkout de membresía con perfiles personales en un navegador.

## 58. Reuniones con Nexora como segundo proveedor (**V66 aditiva**, sin etiqueta ni despliegue)

Spec `docs/superpowers/specs/2026-12-06-reuniones-con-nexora-diseno.md` · plan `docs/superpowers/plans/2026-12-06-reuniones-con-nexora.md` · decisiones y desviaciones: ADR [[0149-reuniones-con-nexora-como-segundo-proveedor]] (`memory/decisions/0149-reuniones-con-nexora-como-segundo-proveedor.md`). Implementado en `main` (commits `91b3a631..d8f43732`: V66, cliente, ajustes, proveedor por institución, entrada, webhook, sala y consola); **sin empujar, sin etiquetar, sin desplegar y sin probar nunca contra un Nexora real**: las pruebas usan un servidor falso (`FakeNexora`) y el navegador solo se simuló en pruebas de componentes. Requiere V65 ya aplicada: Flyway 65 → 66.

> **Corregido (2026-12-06, `da6c53df`):** `V66__nexora_meetings.sql` ya lleva `-- compat: additive` en su primera línea y `MigrationHeaderTest.everyMigrationFromV40CarriesACompatHeader` pasa; de paso la restricción `event_meeting_ref_ck` rechaza también una `meeting_ref` con proveedor `NULL` (`IS NOT DISTINCT FROM 'NEXORA'`). `./mvnw verify` completo: 5480 pruebas, 0 fallos, 0 errores, BUILD SUCCESS (21 min). La migración sigue siendo aditiva y no se ha aplicado en ningún entorno real.

> **Ola de correcciones de la revisión final (2026-12-06, commits a partir de `00b77a8f`):** Nexora debe estar **conectado** (clave **y** «Conectar») para crear o entrar a reuniones, adoptar Nexora en un evento o asignarlo a una institución; la conciliación ya **no depende del webhook** (`event.meeting_reconciled_at`); el cobro de una sesión va **en la misma transacción** que su registro; las filas de `event_meeting_session` **sobreviven** al evento (`ON DELETE SET NULL`); nombres y títulos se recortan a los límites de Nexora; un `NEXORA` explícito solo se acepta si la institución o el evento ya están en Nexora; una reunión descartada se **borra** en Nexora. V66 se editó en su sitio (nunca se aplicó en un entorno real). Detalle en 58.1 y 58.8.

> **Nada de esto lo ejecuta un agente.** Cada paso de 58.2 a 58.7 que crea, cambia o gasta algo (Cloudflare, ComputeHub, Nexora, la base, secretos, despliegues, activar una institución, la reunión de prueba) lo aprueba el usuario, uno por uno, y lo ejecuta él o lo hace con su aprobación expresa. La clave `nx_` la crea el usuario en la consola de ComputeHub y la pega él en la consola de AulasVirtuales: **nunca pasa por un chat, el repositorio ni un `.env`** (los secretos viven en `~/.config/computehub/`).

**Qué hace:** las reuniones en la plataforma (§34) admiten un segundo proveedor, **Nexora** (servicio «Reuniones» de ComputeHub, sobre el SFU de Cloudflare, 0,001 USD por minuto-participante). El proveedor se guarda **por evento** (`event.meeting_provider` = `REALTIMEKIT` o `NEXORA`) y se decide al crear la reunión: anulador por institución (`tenant_quota.meetings_provider`), si no, el predeterminado de la plataforma (ajuste `meetings.provider`), si no, `REALTIMEKIT`. Los eventos ya creados **conservan** su proveedor aunque cambie el valor vigente. **Nexora no graba**: la grabación llega con otro diseño de Nexora; mientras tanto, lo que deba grabarse sigue con RealtimeKit (que permanece completo, §34). Con Nexora la sala muestra el aviso «Esta reunión no se graba» y `recordingAllowed` es siempre falso.

**Migración `V66__nexora_meetings.sql` (aditiva):**

- `event.meeting_provider` admite también `NEXORA` (se recrea el CHECK `event_meeting_provider_check`); `event.meeting_ref text` (id `mtg_…` de Nexora; `NULL` salvo en eventos Nexora; CHECK `event_meeting_ref_ck` e índice único parcial `event_meeting_ref_uq`). Para un evento Nexora, **`event.meeting_id` = `event.id`** (no es uuid de Nexora; es la clave de «en curso» y de las entradas).
- `event.meeting_reconciled_at timestamptz` (`NULL` = aún no conciliada): cuándo el barrido preguntó a Nexora por las sesiones de la reunión actual del evento tras cerrarse su ventana. Se vuelve a `NULL` al descartar la reunión.
- `tenant_quota.meetings_provider text` (`NULL`, `REALTIMEKIT` o `NEXORA`; `NULL` = el predeterminado de la plataforma).
- Tabla nueva `event_meeting_session` (PK `session_id` de Nexora, `tenant_id`, `event_id` **opcional con `ON DELETE SET NULL`**, `minutes`, `created_at`) con **RLS forzada** y política `tenant_isolation`. La fila **sobrevive al evento**: borrar un evento deja sus sesiones con `event_id NULL`, y un aviso tardío de esa sesión sigue viéndose ya cobrado. Es el registro de idempotencia del cobro: **queda FUERA de los respaldos por institución** (se añadió a la lista de exclusión de `BackupFlowTest`). `event.meeting_ref` sí se respalda; tras restaurar, un evento puede conservar un `meeting_ref` de una reunión que ya no exista en Nexora (no probado: la entrada fallaría; cambiar la hora del evento descarta la reunión y la próxima entrada crea otra).
- Un backend anterior ignora las columnas y la tabla nuevas.

**Ajustes de plataforma** (cifrados con `SETTINGS_MASTER_KEY`; se editan en `https://admin.<dominio>/console/settings/nexora`, «Reuniones (Nexora)»): `meetings.nexora.api_key` (secreto, `nx_…`), `meetings.nexora.base_url` (no secreto; «Avanzado»), `meetings.nexora.webhook_secret` (secreto; **lo escribe «Conectar», no se pega a mano**) y `meetings.provider` (predeterminado de la plataforma). Se aplican en menos de un minuto, sin reiniciar. API: `GET|PUT /api/platform/settings/nexora`, `POST …/test` y `POST …/connect`.

**Variables.** Backend, opcionales y **sin pasar por `infra/compose.prod.yml`** (como las de RealtimeKit y vídeo: solo hace falta añadirlas al entorno del contenedor `app` si se usan):

- `CALENDAR_NEXORA_BASE_URL`: base de Nexora cuando el ajuste `meetings.nexora.base_url` está vacío. **Por defecto es vacía**: sin ella y sin el ajuste, Nexora cuenta como «no configurado» aunque haya clave. Lo normal es poner la URL en la consola (campo «Avanzado») en vez de usar esta variable. Solo `https`, o `http` a `localhost`/`127.0.0.1`.
- `CALENDAR_NEXORA_WEBHOOK_BASE_URL`: base pública del API con la que «Conectar» compone la URL del webhook que registra en Nexora (`<base>/api/webhooks/nexora`). Por defecto `https://api.${APP_BASE_DOMAIN}`; solo hace falta si el API público no está en `api.<dominio>`.
- `CALENDAR_NEXORA_MEDIA_PROFILE`: perfil de medios de Nexora con el que se crea cada reunión nueva (`legacy`, `eco`, `standard`, `premium` o `classroom`). **Por defecto `classroom`**: cada persona recibe como mucho 2 cámaras y 800 kbps de video, y la sala abre en vista de orador; es lo que decide el costo de la reunión en Nexora. Vacía = no se envía perfil y Nexora aplica `legacy` (cuadrícula de 9, el más caro). Un valor desconocido impide arrancar el backend. El perfil se fija al crear la reunión: las que ya existen conservan el suyo. Si el entorno de Nexora no tiene el flag `media_profiles`, rechaza el perfil; el backend crea entonces la reunión sin perfil y deja un aviso en el registro («Nexora no aceptó el perfil de medios»). Para cambiarla hay que añadirla al entorno del contenedor `app`. ADR-0152.

Frontend (Worker **público**, `frontend/wrangler.jsonc`): **`NEXORA_ORIGINS`**, hoy `""`. Es el origen `https` de Nexora (p. ej. el de staging, `https://nexora-staging.kiwikoders.com`); la CSP de **`/meet/*`** lo suma a `connect-src` con su gemela `wss://` (más `worker-src` y `media-src blob:`, como con RealtimeKit) y **nunca** a `script-src`. Mientras esté vacío, la sala de Nexora no puede conectar. Los orígenes que no sean `https://` o `wss://` válidos se descartan sin aviso. El Worker de administración no la usa.

### 58.1 Qué hay en el código (resumen operativo)

- **Cliente** (`calendar.internal.nexora`): llama a Nexora con `Bearer nx_…`, sin seguir redirecciones, con plazo total de 15 s y respuestas de hasta 256 KiB; solo conserva el `error.code` de Nexora (nunca cuerpos ni la clave) en excepciones y registros. Un 404 solo significa «reunión inexistente» si trae el código `NOT_FOUND`.
- **Conectado = clave + «Conectar».** Nexora cuenta como **conectado** solo con la clave, una URL base válida **y** el secreto del webhook que guarda «Conectar» (`NexoraConfig.isConnected`). Lo exigen: crear o entrar a una reunión Nexora (409 `MEETINGS_NOT_CONFIGURED`), adoptar Nexora en un evento (nuevo o con `meetingProvider` explícito; 409) y **empezar** a usarlo en una institución (58.5). Terminar, borrar y conciliar reuniones existentes solo necesitan la clave.
- **Entrar** (`POST /api/tenant/events/{id}/meeting/join`): el proveedor del evento elige el `MeetingBackend`. Orden de comprobaciones: interruptor de la institución (`meetings_enabled`), cupo de minutos del plan, proveedor configurado (con Nexora: **conectado**; 409 `MEETINGS_NOT_CONFIGURED`), ventana (409 `MEETING_CLOSED`). La reunión de Nexora se crea en la primera entrada (un solo creador; los demás esperan); el token se emite con rol `host` o `participant`, `externalId` = id del usuario y caducidad = cierre de la ventana. El título de la reunión se recorta a 200 y el nombre del participante a 100 (unidades UTF-16, como cuenta Nexora, sin partir un carácter; «Participante» si está vacío). La respuesta lleva `provider` y `serverUrl`; la sala (`<nexora-meeting>`) carga el script `…/ui/v1/nexora-meeting.js` desde `serverUrl`.
- **Proveedor explícito en el evento:** `meetingProvider: "NEXORA"` solo se acepta si el proveedor efectivo de la institución es Nexora o el evento ya es Nexora (422 `VALIDATION` si no): un docente de una institución en RealtimeKit no puede pasarse a Nexora. `REALTIMEKIT` explícito se acepta siempre (las clases que deban grabarse).
- **Errores de ComputeHub** (409): `MEETING_SERVICE_SUSPENDED` (402 `TENANT_SUSPENDED`), `MEETING_SERVICE_DISABLED` (403 `SERVICE_DISABLED` o `KEY_SERVICE_MISMATCH`), `MEETING_SERVICE_BUDGET_EXCEEDED` (402 `BUDGET_EXCEEDED`); cualquier otro fallo, 502 `MEETING_PROVIDER_ERROR`. Cada uno con su texto en la sala.
- **Webhook** `POST /api/webhooks/nexora` (público, 300 por minuto e IP, cuerpo máximo 256 KB): cabecera `Nexora-Signature: t=<epoch>,v1=<hex>` (HMAC-SHA256 de `t.cuerpo` con el secreto del webhook; tolerancia de 300 s; 400 solo con firma ausente o inválida, cuerpo demasiado grande o no JSON; 200 con todo lo demás, incluso lo ignorado). Atiende `meeting.started` y `meeting.ended`; la institución y el evento salen de `data.metadata` (`<tenantId>/<eventId>`) **solo después de verificar la firma**.
- **Cobro de minutos** (`tenant_usage_month.meeting_minutes`): `meeting.ended` registra la sesión en `event_meeting_session` y, solo si esa fila se insertó nueva, suma `ceil(participantMinutes)` minutos de participante al uso de la institución **en la misma transacción** (`UsageMeter.addMeetingMinutesInTransaction`, propagación `MANDATORY`; la fila de uso se bloquea la última). Si la suma falla, la sesión tampoco queda registrada, el webhook responde 5xx y el reintento de Nexora cobra una sola vez. Una entrega repetida o fuera de orden cuenta una sola vez. `meeting.started` solo enciende el punto «En curso» y `meeting_held_at`.
- **Aviso de un evento que ya no existe:** un `meeting.ended` cuyo `metadata` (firmado, así que de confianza) nombra una institución existente pero un evento que en ella no existe (lo normal: se borró) **se cobra a esa institución** y la sesión se guarda con `event_id NULL`: esos minutos se gastaron en Nexora y ComputeHub los cobra. Una institución desconocida o un `metadata` mal formado se ignoran con 200.
- **Conciliación, independiente del webhook**: el barrido de grabaciones (`RecordingService.sweep`, cada 15 min, por institución) pregunta a Nexora (`GET /v1/meetings/{id}/sessions`) por **toda reunión Nexora cuya ventana cerró** (inicio + duración + 2 h) y que aún no tiene `meeting_reconciled_at`, y además por las que sigan «en curso» pasadas de duración + 2 h (estén selladas o no); 50 como máximo por pasada e institución, las más antiguas primero. Registra y cobra, una vez y en una transacción por sesión, cada sesión cerrada que el webhook no entregó (con `ceil(participantSeconds / 60)`). Solo si Nexora respondió y **no queda ninguna sesión abierta** apaga «En curso» y sella `meeting_reconciled_at`: una llamada a Nexora por reunión. Con Nexora caído, sin clave o con un fallo del cobro no sella nada y lo reintenta en la pasada siguiente. Basta la clave: funciona aunque nunca se pulsara «Conectar». El barrido de RealtimeKit **no** toca eventos Nexora (no se cobra dos veces).
- **Recogida del secreto**: cada 10 min como máximo (en memoria, por JVM) `NexoraSecretRefresher` vuelve a pedir el secreto del webhook **solo si ya hay uno guardado** y lo reemplaza si Nexora lo rotó. Si no hay secreto guardado, no hace nada: el primer secreto solo lo guarda «Conectar».
- **Asistencia** (certificados): sigue contando la entrada del usuario a la sala, como con RealtimeKit; `meeting.ended` y la conciliación también marcan el evento como celebrado (`meeting_held_at`).
- **Al cambiar la hora, la duración o el proveedor, o borrar un evento Nexora**, la reunión se descarta (`meeting_id`/`meeting_ref`/`meeting_reconciled_at` a `NULL`) y, **después del commit**, se **borra** en Nexora (también la de las ocurrencias de una serie): los tokens viejos dejan de servir y la clase no se parte en dos salas. Borrarla cierra la sesión en curso, cuyo `meeting.ended` llega y se cobra igual (no necesita la referencia). Si Nexora falla o no tiene clave, el evento se guarda igual y queda solo un aviso en el registro.

### 58.2 Prerrequisitos fuera de este repositorio (los pone el usuario)

1. **Hub de ComputeHub y entorno de Nexora arriba.** Hoy **solo existe staging** (`nexora-staging.kiwikoders.com`); **producción no existe** (ni el hub ni Nexora). Staging de Nexora usa las llaves de Cloudflare del spike; producción tendrá llaves nuevas. Por eso, hasta que exista producción, lo único que se puede ensayar con AulasVirtuales es contra staging, **desde local o desde `testing`** de un entorno que el usuario decida; no se activa en instituciones reales.
2. **Proyecto de AulasVirtuales en ComputeHub** con el servicio **«Reuniones»** activado, precio y saldo (sin saldo, Nexora responde 402 `BUDGET_EXCEEDED` y la sala muestra «presupuesto agotado»).
3. **Clave `nx_`:** la crea el usuario en la consola de ComputeHub (en el proyecto, servicio «Reuniones») y la guarda en `~/.config/computehub/`. Se pega después en AulasVirtuales (58.4). No se escribe en este documento, en un chat ni en el entorno.

### 58.3 Desplegar el backend y los Workers (aprobación del usuario; flujo por etiqueta)

Se sigue el flujo de [[como-desplegar]] (§6.5.6 y §6.5.7): fusionar y empujar a `main`, esperar la CI verde de ese commit, el `approve` del usuario en el host y la etiqueta `vX.Y.Z` (una etiqueta nueva menor, porque V66 es aditiva). **Nada de esto sin la orden del usuario; `main` no despliega.** Orden: **backend antes que frontend** (el frontend nuevo lee `provider` y `serverUrl` de `join` y envía `meetingProvider: "PLATFORM"`; contra un backend anterior, `PLATFORM` sería rechazado).

1. **Respaldo previo** y ensayo de V66 sobre una copia, como en §34.4 pasos 1 y 2 (versión esperada 65). Comprobar tras la migración: `event_meeting_session` con `relrowsecurity` y `relforcerowsecurity` en `true` y política `tenant_isolation`; `event.meeting_ref`, `event.meeting_reconciled_at` y `tenant_quota.meetings_provider` existen; `event_meeting_session.event_id` admite `NULL` con `ON DELETE SET NULL`; los conteos de `event` y `tenant_quota` no cambian; `aulas_app` sigue sin superusuario ni `bypassrls`.
2. **Backend** (`deploy.sh <etiqueta>`): Flyway 65 → 66. Si el API público no es `api.<dominio>`, añadir `CALENDAR_NEXORA_WEBHOOK_BASE_URL` al entorno del contenedor `app`.
3. **Workers** (`make deploy-workers`, los cuatro): **antes**, poner en `frontend/wrangler.jsonc` `NEXORA_ORIGINS` con el origen de Nexora (staging o, cuando exista, producción) en un commit aparte. `pnpm build` debe terminar con «✔ Presupuesto OK» (`/tenant/meet/[eventId]` 768 de 840 KB medidos el 2026-12-06). El Worker de administración hace falta por la página de ajustes y la ficha de la institución.

### 58.4 Conectar en la consola de plataforma (aprobación del usuario)

En `https://admin.<dominio>/console/settings/nexora`:

1. Pegar la clave `nx_` (el campo no la vuelve a mostrar; en blanco al guardar la conserva). En «Avanzado», escribir la URL base de Nexora (obligatoria mientras `CALENDAR_NEXORA_BASE_URL` esté vacía) y **Guardar**. Cambiar de clave borra el secreto de webhook guardado: hay que volver a «Conectar».
2. **«Probar conexión»**: llama a `GET /v1/key` de Nexora y exige `service = meetings`. No guarda nada. Resultados con nombre propio: `not-configured`, `INVALID_KEY`, `KEY_SERVICE_MISMATCH` (la clave es de otro servicio), `TENANT_SUSPENDED`, `SERVICE_DISABLED`, `BUDGET_EXCEEDED`, `RATE_LIMITED`, `timeout`, `unreachable`; cualquier otro, «Nexora respondió con el código X».
3. **«Conectar»** (usa la clave **guardada**, no la que se esté escribiendo): registra en Nexora la URL del webhook (`<API público>/api/webhooks/nexora`) y guarda el secreto de firma que Nexora devuelve. La consola muestra la URL y un botón «Copiar». Nexora limita «Conectar» a 10 por minuto. **Sin «Conectar» Nexora no cuenta como conectado:** no se crean ni se abren reuniones Nexora, no se adopta Nexora en eventos ni se asigna a instituciones (409 `MEETINGS_NOT_CONFIGURED`). Si el secreto se pierde después, la conciliación (58.1) sigue cobrando los minutos de las reuniones ya creadas, aunque sin «En curso» en vivo.
   - **Antes de pulsar «Conectar», mirar la URL que muestra la consola.** La URL sale de `CALENDAR_NEXORA_WEBHOOK_BASE_URL`, que por defecto es `https://api.${APP_BASE_DOMAIN:aulasvirtuales.cloud}`: **desde un backend LOCAL registraría en Nexora la URL del API de PRODUCCIÓN**, y los avisos de esas reuniones irían a producción (que no los reconoce: otro secreto) y nunca al backend local. Para la primera prueba desde local (58.6), arrancar el backend con `CALENDAR_NEXORA_WEBHOOK_BASE_URL` apuntando a un **túnel `https` público** hacia el backend local (p. ej. `https://<túnel>`, que la consola mostrará como `https://<túnel>/api/webhooks/nexora`), comprobar en la consola que la URL mostrada es esa y solo entonces pulsar «Conectar». Al terminar, desde el entorno real, volver a pulsar «Conectar» para registrar su URL (registrar otra URL reemplaza la anterior).
4. Dejar el **predeterminado de la plataforma en RealtimeKit** por ahora: pasar a Nexora todo lo nuevo de golpe no es el plan (58.5). La consola avisa si se elige Nexora sin estar conectado, pero **la API no lo impide** (los eventos nuevos fallarían con 409 `MEETINGS_NOT_CONFIGURED`).

### 58.5 Activar por institución, empezando por `testing` (aprobación del usuario)

En la ficha de la institución (consola de plataforma), tarjeta «Reuniones en la plataforma»: el interruptor (`meetings_enabled`, §34.3) y un selector «Proveedor» (por defecto de la plataforma / RealtimeKit / Nexora). **Cada guardado envía el interruptor y el proveedor juntos** (el `PUT` reemplaza todo el estado: un cuerpo sin `provider` borra el anulador). **Empezar a usar Nexora** (el resultado queda encendido con proveedor efectivo Nexora, propio o el de la plataforma, y antes estaba apagado o en otro proveedor) exige Nexora **conectado**: clave y secreto del webhook guardados (409 `MEETINGS_NOT_CONFIGURED` si falta cualquiera; la URL base no se comprueba aquí porque `material` no puede depender de `calendar`). **Apagar una institución o guardarla sin cambios nunca falla** aunque Nexora se haya desconectado. La tarjeta bloquea el interruptor según `connected` (no solo `configured`) de `GET /api/platform/settings/nexora`. La tarjeta muestra el «Proveedor efectivo». Auditoría: `calendar.meetings.update` con `provider=<X|default>`. Empezar por `testing`; hasta que se asigne, nada cambia para nadie. Un evento nuevo con «Reunión en la plataforma» toma el proveedor efectivo **en ese momento**; la interfaz del evento no deja elegir proveedor.

### 58.6 Primera prueba real (aprobación expresa del usuario: gasta SFU y saldo)

**Pendiente, no hecha.** Con 58.2 a 58.5 listos y `testing` en Nexora. **Si se hace desde un backend local**, «Conectar» debe haberse hecho con `CALENDAR_NEXORA_WEBHOOK_BASE_URL` en un túnel `https` público y la URL comprobada en la consola (58.4 paso 3); si no, no llegará ningún aviso (solo cobrará la conciliación, sin «En curso»).

1. Crear un evento ONLINE con «Reunión en la plataforma», que empiece en menos de 15 min.
2. **Dos personas** (docente y alumno, dos navegadores; Nexora solo se ha probado hasta ahora en Chrome de macOS) entran, se ven y se oyen un par de minutos, y salen. Vigilar la consola del navegador (CSP) y el punto «En curso» del evento.
3. Comparar los minutos: en AulasVirtuales, `tenant_usage_month.meeting_minutes` de `testing` (rol dueño) y `event_meeting_session.minutes` del evento, contra «Uso y cobro» del proyecto en la consola de ComputeHub. **Es el coste real del SFU y lo único que valida el cobro de punta a punta.** Esperar una diferencia pequeña por el redondeo (ver 58.8).
4. Mirar el registro del backend: ninguna línea debe llevar tokens, la clave ni el secreto del webhook; solo ids y nombres de excepción.

### 58.7 Reversión

- **La normal, sin tocar el esquema:** volver el proveedor de la institución (o el predeterminado de la plataforma) a `REALTIMEKIT` en la consola: los eventos **nuevos** salen en RealtimeKit. Los eventos Nexora ya creados **conservan** su proveedor y siguen entrando por Nexora mientras Nexora esté configurado; si Nexora se desconecta, `join` responde 409 `MEETINGS_NOT_CONFIGURED` para ellos. No hay pantalla para mover un evento existente de proveedor: solo por API, con `meetingProvider` explícito en el `PATCH` del evento (descarta su reunión actual). Apagar `meetings_enabled` de la institución corta todas las entradas de los dos proveedores (409 `MEETINGS_NOT_ENABLED`).
- **V66 es aditiva**: un backend anterior ignora las columnas y la tabla nuevas. **No hace falta restaurar el respaldo.** Un frontend anterior no usa Nexora (si encuentra un evento Nexora abre la sala de RealtimeKit y falla): si se vuelve atrás el backend o el frontend, primero poner todas las instituciones en RealtimeKit y esperar a que terminen las reuniones en curso. No hay migración inversa y no se recomienda quitar el esquema.
- **Ningún evento Nexora «en curso» al volver a un backend anterior.** Un backend anterior a V66 no conoce Nexora: su barrido de RealtimeKit **estimaría y cobraría** (duración × entradas) los eventos Nexora marcados «en curso», porque tienen `meeting_id` puesto (= su propio id), y su `clearMeeting` no borra `meeting_ref`, así que quitarles el proveedor a esos eventos chocaría con el CHECK `event_meeting_ref_ck`. Antes de volver atrás: todas las instituciones en RealtimeKit, ninguna reunión Nexora en curso (comprobar `SELECT count(*) FROM event WHERE meeting_provider = 'NEXORA' AND meeting_live_since IS NOT NULL` = 0 con el rol dueño) y, si hay eventos Nexora futuros, dejarlos así (entrar daría error) o pasarlos a RealtimeKit **con el backend nuevo** antes de volver.

### 58.8 Límites conocidos y lo que NO está verificado

**Límites de producto**

- **Sin grabación** con Nexora. Una clase que deba grabarse sigue en RealtimeKit.
- **100 personas por sala** por defecto (límite de Nexora). AulasVirtuales no envía `maxParticipants`; subirlo lo hace el operador en Nexora (tarea `0017` de Nexora, **aún no construida**).
- **Nada medido por encima de 3 personas en vivo**; en Nexora faltan además la prueba de corte, ~100 personas, cámara real, Safari y móviles (solo Chrome de macOS).
- Elegir Nexora en un evento nuevo no tiene control propio: lo decide la institución (58.5).

**Sin verificar en navegador real (hacerlo en la primera prueba, 58.6)**

- Que el script del elemento se inserte desde `serverUrl` con `script-src` en `strict-dynamic` **sin nonce** (el código que lo inserta es de confianza, pero solo se simuló en pruebas).
- La **altura real** de `<nexora-meeting>` dentro del contenedor flex de `/meet/*`.
- El **origen de Nexora en la CSP**: abrir `/meet/<id>` con la consola y la pestaña Red abiertas y anotar todo origen bloqueado, como en §34.3.
- En desarrollo local con Nexora en `http://localhost`: la CSP solo admite `https`/`wss`, así que la sala no conectaría contra un Nexora local sin `https`.

**Hallazgos de la revisión que importan al operar (aplazados, no corregidos)**

- **Redondeo distinto:** el webhook cobra `ceil(participantMinutes)` (con dos decimales) y la conciliación `ceil(participantSeconds / 60)`; la misma sesión puede dar 1 minuto de diferencia según el camino.
- **Sin límite de espera al cargar la sala:** si el script carga pero el elemento no se registra, la sala se queda en «cargando» sin error.
- **Series:** una edición de toda la serie que **regenera** las ocurrencias futuras (cambio de regla, día o zona) les da a todas el proveedor de la fila editada, aunque se pidiera el de la plataforma (solo importa en series con proveedores mezclados, que nacen de ediciones por ocurrencia).
- **Llamadas a Nexora en el hilo de la petición:** borrar una reunión tras guardar o borrar un evento espera hasta 15 s si Nexora está caído; la conexión de base de datos sigue ocupada en ese tiempo.
- **Evento «en curso» eterno y reuniones sin sellar:** si Nexora queda sin clave o inalcanzable, la conciliación no corre: un evento Nexora «en curso» no se apaga solo y las reuniones cerradas quedan sin sellar hasta que vuelva (a propósito, para no perder minutos cobrables; Nexora borra las sesiones a los 90 días).
- **Lote de conciliación:** 50 reuniones por pasada e institución, las más antiguas primero; una reunión que falle siempre (no un 404, que cuenta como «sin sesiones») se reintenta en cada pasada, y 50 así bloquearían las siguientes. Vigilar el aviso «No se pudo conciliar la reunión de Nexora».
- **Minutos que solo la conciliación vería:** si nunca llega el `meeting.ended` y la reunión se descarta (cambio de hora o proveedor) o el evento se borra antes de conciliarla, su referencia se pierde y esos minutos no se cobran (borrarla en Nexora cierra la sesión y emite el aviso, así que solo pasa si además falla el webhook).
- **El predeterminado de la plataforma** (`meetings.provider = NEXORA`) se puede guardar sin Nexora conectado (la consola avisa; la API no lo impide): los eventos nuevos fallarán con 409 `MEETINGS_NOT_CONFIGURED` y las instituciones que dependan de él no podrán encenderse (58.5).
- **Comprobación de conexión por institución:** exige clave y secreto del webhook, pero no valida la URL base (`material` no puede depender de `calendar`); con una URL inválida el error llega como 409 al crear eventos o entrar. Un 409 de la tarjeta se interpreta por el estado HTTP, no por el código.
- Entrar justo en el segundo de cierre da 502 y no `MEETING_CLOSED`.

**Corregidos en la ola final (2026-12-06), ya no aplican:** la pérdida silenciosa de minutos si el cobro fallaba tras registrar la sesión (ahora van en una transacción); la conciliación que solo veía eventos marcados «en curso» por un webhook (ahora concilia toda reunión cerrada); entrar o asignar Nexora con solo la clave, sin «Conectar» (ahora exige conectado); no poder apagar una institución asignada a Nexora con Nexora desconectado; el texto «se graba automáticamente» del formulario (ahora neutro: «Se graba solo si el servicio de reuniones de la institución lo permite»); un nombre de más de 100 caracteres que impedía entrar; las sesiones que se borraban con el evento; un `NEXORA` explícito en instituciones en RealtimeKit; y las reuniones descartadas que solo se terminaban (ahora se borran).

**Observaciones**

- Los comentarios nuevos van en inglés (Natural Docs); queda por traducir lo que el cambio no tocó.
- El texto de errores de Nexora que ve el usuario sale de las claves `error.meeting.service-suspended|service-disabled|budget-exceeded` (es/en).

## 59. Cambiar de proveedor de almacenamiento (OVHcloud como destino; **sin migración**, sin variables nuevas)

Spec `docs/superpowers/specs/2026-12-07-almacenamiento-independiente-del-proveedor-diseno.md` · plan `docs/superpowers/plans/2026-12-07-almacenamiento-independiente-del-proveedor.md` · decisiones: ADR [[0150-almacenamiento-independiente-del-proveedor]] (`memory/decisions/0150-almacenamiento-independiente-del-proveedor.md`). Implementado en `main` (commits `bd4a757c..9975494e` más el de documentación): **la fase 1 (59.9) se desplegó como `v2.23.0` el 2026-12-08**; la fase 2 (59.10) no se ha hecho y **nada se ha probado nunca contra un OVHcloud real**. El almacén real es siempre el servicio S3 de un proveedor; MinIO solo hace de doble de pruebas (imagen fijada por resumen en la CI y en Testcontainers). Los pasos 59.9 y 59.10 los ejecuta el usuario, uno por uno; nada de esto lo hace un agente (ni `wrangler secret put`, ni `rclone`, ni `wrangler deploy`, ni etiquetas).

**Qué cambió en el código** (no hay migración Flyway y las claves de ajuste `storage.r2.*` **conservan su nombre**: `SettingsCipher` ata cada secreto al nombre de su clave y renombrarlas dejaría ilegibles las claves de acceso):

- **Los dos Workers de borde leen por la API S3**, no por binding: `aulasvirtuales-media` (`media-worker/`) y `aulasvirtuales-scorm` (`scorm-worker/`) firman con SigV4 (`aws4fetch` 1.0.20) con el secreto **`STORAGE_S3`** y ya no declaran `r2_buckets`. Sin el secreto, o con un JSON inválido, responden `503` con `Cache-Control: no-store` y no llaman al almacén.
- **Lo público sale por el borde:** `media-worker` sirve `s3.aulasvirtuales.cloud` (var `PUBLIC_HOST`) con `GET|HEAD /<clave>` sin token, **solo** para claves `t/<uuid>/pub/<año>/<uuid>`; todo lo demás es `404`. El objeto entero (hasta 32 MiB) se guarda en la Cache API (1 día en el borde, 1 hora en el navegador). La forma de la URL pública no cambia.
- **Sondeo de capacidades** (`StorageProbe`): ocho pasos contra la configuración del formulario. **Obligatorios:** `roundtrip` (escribir, leer cabecera, leer, borrar), `range` (`206` con los bytes pedidos), `list-delete` (`ListObjectsV2` y `DeleteObjects`), `multipart` (dos partes, la primera de 5 MiB) y `presigned` (PUT y GET prefirmados por HTTP; el GET con `response-content-disposition`). **Opcionales:** `conditional-put` (`If-None-Match: *` da `412`), `copy` (`CopyObject` dentro del bucket) y `cors` (solo `GetBucketCors`; el sondeo nunca escribe CORS, política ni ciclo de vida). Los objetos de prueba viven en `_platform_healthcheck/<uuid>/` y se borran al terminar.
- **Dos ajustes nuevos** en el portal: **estilo de ruta** (`storage.r2.path_style`) y **escritura condicional** (`storage.r2.conditional_put`, que guarda el sondeo, no se escribe a mano). Las variables `S3_PATH_STYLE` y `S3_CONDITIONAL_PUT` siguen valiendo como respaldo mientras el portal no tenga valor.
- **La bandeja de RealtimeKit es opcional** (§34): con el nombre del bucket de la bandeja vacío no hay bandeja.

### 59.1 Qué es un cambio de proveedor

Cambiar de proveedor es **configuración, no código**: (1) la conexión del portal (`/console/settings/storage`) y (2) el secreto `STORAGE_S3` en **cada uno de los dos Workers** (`aulasvirtuales-media` y `aulasvirtuales-scorm`). **No hay versión de backend, ni etiqueta, ni redespliegue**: el backend recarga la conexión en caliente (caché de ajustes de hasta 30 s) y los Workers toman el secreto nuevo en la siguiente petición. Tampoco cambian las filas de la base (guardan la clave del objeto, `t/<tenant>/<pub|prv>/<año>/<id>`, nunca bucket ni endpoint) ni la forma de las URL públicas.

- **Un solo almacén activo a la vez.** No hay convivencia de dos almacenes ni columna que diga en cuál vive cada archivo: con claves idénticas entre proveedores, un cambio con datos es `rclone sync` al bucket nuevo y vacío + cambio de configuración + `rclone copy` de lo escrito entre medias (59.7; la segunda pasada nunca es `sync`, que borraría lo ya escrito en el almacén nuevo).
- **Hay una ventana entre el paso del portal (59.4) y el secreto de los Workers (59.5):** en ella el backend ya escribe y firma contra el almacén nuevo, pero los Workers siguen leyendo el viejo, así que los vídeos MP4 directos y los paquetes SCORM nuevos dan `404` o `502` hasta el secreto. Haz los dos pasos seguidos y fuera de horas de clase.
- **Las cachés del borde no van atadas al almacén:** tras un cambio, los Workers siguen sirviendo durante un tiempo lo que guardaron del almacén viejo (metadatos de vídeo hasta 30 días, trozos de vídeo y objetos públicos hasta un día). Si los datos se copiaron es inocuo (mismas claves y bytes); si no, un objeto que no existe en el almacén nuevo puede seguir viéndose un tiempo y fallar después.
- **Fuera de alcance:** el bucket de respaldos de la base (`aulasvirtuales-backups`, §6.5.4) es otro bucket y se queda en R2; el servicio de vídeo ya guarda en OVHcloud por su cuenta.

### 59.2 Requisitos

1. **Un bucket privado y que ya exista.** Nada lo crea en un proveedor real: ni el portal, ni el contrato del backend, ni las pruebas de los Workers (estas solo crean su bucket contra un MinIO local en `localhost`/`127.0.0.1`, como en la CI). Nada de lectura pública del bucket ni ACL públicas: lo público sale por `aulasvirtuales-media`.
2. **Dos claves, separadas:**
   - **Lectura y escritura** (backend): la que se pega en el portal. Debe poder escribir, leer, listar, borrar, subir por partes y copiar.
   - **Solo lectura** (Workers): la que va en `STORAGE_S3`. Los Workers solo hacen `HEAD` y `GET`; una clave con escritura ahí es un riesgo innecesario. Debe poder **leer objetos y listar el bucket** (en una política S3, `GetObject` y `ListBucket`): sin permiso de listado, el almacén responde `403` y no `404` a una clave que no existe, y los Workers convierten ese `403` en `502` (59.6 paso 2 lo comprueba).
3. **El endpoint en `STORAGE_ORIGINS`** de `frontend/wrangler.jsonc` y `frontend/wrangler.admin.jsonc` (la CSP deja subir desde el navegador solo a los orígenes listados). Hoy lista el endpoint de R2, `https://s3.bhs.io.cloud.ovh.net`, `https://s3.aulasvirtuales.cloud` y `https://media.aulasvirtuales.cloud`: el de OVH BHS ya está, y el de R2 se conserva a propósito para volver atrás sin versión (59.8). **Con otro proveedor hay que añadir su origen y redesplegar los Workers del frontend:** una etiqueta ya despliega los Workers (§6.5.6, trabajo `workers` del `Release`); `make deploy-workers` es la alternativa manual.
4. **Datos del proveedor.** Para OVHcloud en BHS: endpoint `https://s3.bhs.io.cloud.ovh.net`, región `bhs`, **estilo de ruta activado**. Para R2: endpoint `https://<account-id>.r2.cloudflarestorage.com`, región `auto`.
5. **Límites de OVHcloud, según su documentación y por verificar:** una subida por PUT único admite hasta 5 GiB, y 300 PUT/s y 900 GET/s por bucket. No tiene políticas de bucket (`GetBucketPolicy`/`PutBucketPolicy`): la app lo registra una vez y sigue (59.4).
6. **La zona de Cloudflare** de `aulasvirtuales.cloud` en la misma cuenta que los Workers (como hasta ahora; ya no hace falta que el bucket esté en esa cuenta).

### 59.3 Pruebas de contrato contra el bucket nuevo (`make storage-contract`)

Antes de tocar nada en producción, contra un **bucket de prueba** (el contrato escribe y borra objetos de prueba en él: nunca el bucket de producción con datos). Las seis variables son obligatorias; el bucket debe existir:

```bash
export STORAGE_CONTRACT_ENDPOINT='https://s3.bhs.io.cloud.ovh.net'
export STORAGE_CONTRACT_REGION='bhs'
export STORAGE_CONTRACT_BUCKET='aulasvirtuales-contrato'
export STORAGE_CONTRACT_ACCESS_KEY='AKIAEJEMPLOFICTICIO'
export STORAGE_CONTRACT_SECRET_KEY='clave-secreta-ficticia-no-usar'
export STORAGE_CONTRACT_PATH_STYLE='true'
# Opcional: STORAGE_CONTRACT_CONDITIONAL_PUT=false si el proveedor no hace el PUT condicional (por omisión true)
make storage-contract
```

(Los valores del ejemplo son ficticios. Las claves reales no se escriben en un chat, en el repositorio ni en la historia del shell compartida.)

Qué ejecuta, **en este orden** (si un bloque falla, `make` se detiene y los siguientes no corren):

1. `media-worker`: `test/s3-bucket.integration.test.ts` (el adaptador `s3Bucket` contra el bucket: `HEAD`, `GET` con `Range`, claves con espacios, `+`, paréntesis y Unicode). Las pruebas de los Workers miran el bucket con un `HEAD` y solo lo crean si falta **contra un MinIO local** (`localhost`/`127.0.0.1`); contra cualquier otro endpoint, un bucket inexistente detiene la prueba con «The bucket "…" must exist» y no se crea nada.
2. `scorm-worker`: la misma prueba con su copia del adaptador.
3. Backend: `./mvnw -B test -Dtest='External*Storage*Test'`, es decir `ExternalObjectStorageContractTest` (todos los métodos de `ObjectStorage` sobre `S3ObjectStorage` real, URL prefirmadas por HTTP incluidas) y `ExternalStorageProbeTest` (el sondeo del portal).

**Cómo leer el resultado:** correcto = Vitest termina con todas las pruebas en `passed` (dos veces) y Maven con `Tests run: N, Failures: 0, Errors: 0` y `BUILD SUCCESS`. Si falla:

- El **nombre de la prueba** dice qué capacidad falla (`range`, `multipart`, firma prefirmada…): corresponde a un paso obligatorio del sondeo (lista en la introducción de §59). Un paso obligatorio que falla (los pasos del sondeo están en la introducción de §59) significa que **ese proveedor no sirve tal cual**; no sigas con 59.4.
- **`403` en todo:** clave sin permisos sobre el bucket o región equivocada. **`404` en todo:** el bucket no existe o el estilo de ruta está al revés.
- **Solo falla el PUT condicional** y es la única diferencia: repite con `STORAGE_CONTRACT_CONDITIONAL_PUT=false`. El PUT condicional es opcional (sin él, una URL de subida puede reutilizarse 10 minutos para sobrescribir el objeto; es un aviso, no un error).
- Si el fallo es del adaptador de los Workers y no del backend, **es código**: la fase 1 no cumplió su objetivo y hace falta una versión.

Anota los resultados (qué pasó y qué no) en 59.10 paso 10.

### 59.4 Portal: rellenar, «Probar conexión», «Guardar» y «Preparar bucket (CORS)»

En `https://admin.<dominio>/console/settings/storage` (consola de plataforma, «Almacenamiento S3»):

1. **Rellenar** endpoint, región, bucket, URL pública (`https://s3.aulasvirtuales.cloud`, **no cambia**: ese host lo sirve `aulasvirtuales-media`), clave de acceso y clave secreta (la de lectura y escritura), y **estilo de ruta**. Un secreto en blanco conserva el guardado.
2. **«Probar conexión»**: ejecuta el sondeo sobre lo escrito en el formulario **sin guardarlo** y muestra la lista de pasos con correcto, falló o no soportado y su tiempo. Éxito: los cinco pasos obligatorios en «correcto». `conditional-put`, `copy` y `cors` pueden salir «no soportado» sin impedir nada (`conditional-put` muestra el aviso de las URL de subida reutilizables durante 10 minutos).
3. **«Guardar»**: vuelve a ejecutar el sondeo, ahora sobre la configuración que el guardado dejaría en vigor, y **solo guarda si pasan todos los pasos obligatorios**. Si falla uno, responde `422` con la propiedad `step`, la pantalla dice «No se guardó: el almacén no pasó «<paso>»» y **nada se guarda**; el mensaje detallado del paso está en «Probar conexión». El valor de `conditional_put` se guarda con lo que el sondeo detectó. Guardar con el **endpoint en blanco** borra la conexión sin sondear (y borra también la marca de PUT condicional): vuelve «sin almacenamiento configurado».
4. **«Preparar bucket (CORS)»**: aplica la regla CORS (orígenes de los tenants y de sus dominios propios verificados) y, al arrancar, la app intenta además la política de lectura pública. Si el proveedor no admite los patrones con comodín en el origen, aplica `*` y la pantalla lo dice («CORS aplicado con el origen «*»»). En el log de `app`:
   - «Bucket … preparado» = bien.
   - «El proveedor rechazó las políticas de bucket: los archivos públicos se sirven por el dominio público configurado» = **esperado en OVHcloud y en R2**: una sola línea INFO y deja de reintentar. Las respuestas transitorias del proveedor (429, 500, 502, 503, 504) sí se reintentan.
5. **Copia el valor** de «Configuración del Worker público» (`STORAGE_ORIGINS`) y comprueba que es el que ya está en los dos `wrangler*.jsonc` (§6.8); si difiere, añade lo que falte y redespliega los Workers del frontend.

Si «Guardar» falla en un paso obligatorio, **no sigas**: vuelve a 59.3 con la causa.

### 59.5 Secreto `STORAGE_S3` en los dos Workers

Desde tu máquina, con Node 24 (`source ~/.nvm/nvm.sh && nvm use 24`) y `CLOUDFLARE_ACCOUNT_ID` exportado como en `make deploy-workers`. El JSON es **una sola línea** con **los seis campos**, con la clave de **solo lectura** (los valores del ejemplo son ficticios):

```json
{"endpoint":"https://s3.bhs.io.cloud.ovh.net","region":"bhs","bucket":"aulasvirtuales","accessKeyId":"AKIAEJEMPLOFICTICIO","secretAccessKey":"clave-secreta-ficticia-no-usar","pathStyle":true}
```

`endpoint` es solo el origen (`https://host[:puerto]`, sin ruta ni barra final; `http://` únicamente para `localhost`/`127.0.0.1`). `pathStyle: true` usa `https://host/<bucket>/<clave>`; `false`, `https://<bucket>.host/<clave>`. Cualquier campo ausente o mal formado invalida todo el secreto (el Worker responde `503` sin decir qué campo).

```bash
cd media-worker && pnpm wrangler secret put STORAGE_S3
cd ../scorm-worker && pnpm wrangler secret put STORAGE_S3
```

Pega el JSON cuando Wrangler lo pida (no lo pases por la línea de órdenes). Éxito: `Success! Uploaded secret STORAGE_S3` en cada uno. **Es el mismo valor en los dos Workers** (`src/storage-config.ts` es idéntico en ambos). El Worker lo usa desde la petición siguiente, sin `deploy`. Comprobación rápida: la URL pública de un logo (59.6 paso 2) responde `200`; un `503` con `Cache-Control: no-store` significa secreto ausente o inválido (revisa que sea JSON de una línea y los seis campos). Un `502` con `no-store` es que el almacén respondió algo inesperado (clave sin permiso de lectura, endpoint o estilo de ruta equivocados).

### 59.6 Humo manual tras cada cambio de proveedor

Con una institución de pruebas, en este orden:

1. **Subir y bajar un documento:** profesor → un curso → subir un PDF a una lección → como alumno, descargarlo. Esperado: el archivo descargado es idéntico (compara su suma de verificación) y en la pestaña Red la subida va por `PUT` al endpoint del almacén sin errores de CSP ni CORS.
2. **Ver un logo público:** subir un logo en los ajustes de la institución; el logo se ve y su URL es `https://s3.aulasvirtuales.cloud/t/<tenant>/pub/<año>/<id>`:

   ```bash
   curl -sI "https://s3.aulasvirtuales.cloud/t/<tenant>/pub/<año>/<id>" | grep -iE '^HTTP|content-type|x-content-type-options|access-control-allow-origin'   # 200, imagen, nosniff, *
   curl -sI "https://s3.aulasvirtuales.cloud/t/<tenant>/pub/<año>/00000000-0000-0000-0000-000000000000" | head -1                                         # 404
   curl -sI "https://s3.aulasvirtuales.cloud/t/<tenant>/scorm/x" | head -1                                                                                 # 404
   curl -sI "https://s3.aulasvirtuales.cloud/t/<tenant>/prv/<año>/<id>" | head -1                                                                           # 403 con la regla WAF; 404 sin ella
   ```

   (`<tenant>` y `<id>` son UUID y `<año>` tiene cuatro cifras, como en la URL del logo.)

   - **Una clave `pub/` bien formada que no existe da `404`.** Si da `502`, la clave de solo lectura de `STORAGE_S3` no puede listar el bucket (59.2).
   - **La ruta `scorm/` da `404`:** la rechaza el propio Worker (solo sirve `t/<uuid>/pub/<año>/<uuid>`), sin regla WAF de por medio. Es la prueba de que el Worker por sí solo no sirve lo que no es `pub/`, con cualquier proveedor.
   - **La ruta `prv/` da `403` mientras exista la regla WAF «Bloquear objetos privados de R2»** (va por host y ruta, no por bucket, y se evalúa antes que el Worker); **`404` una vez borrada** (59.10 paso 9). Cualquiera de los dos es correcto según la fase; un `200` no lo es nunca.
3. **Reproducir un paquete SCORM:** abrir uno ya procesado como alumno: carga el contenido, avanza y el avance se guarda (§47). En `aulasvirtuales-scorm` (Workers & Pages → Logs) no hay `502`; ver también un recurso con `Range` (un vídeo dentro del paquete).
4. **Reproducir un MP4 directo:** con la sesión de un alumno, `GET /bff/tenant/items/<itemId>/playback` de un vídeo S3 y las comprobaciones de §22.5 (200 con `accept-ranges: bytes`; `206` con `Range`; `400` sin firma).
5. **Respaldo de institución:** «Respaldos» de la institución de pruebas → crear un respaldo → estado listo y descargarlo (el respaldo se escribe y se lee por el almacén).

Un fallo en 1 o 5 es del backend y del portal (59.4); en 2, 3 o 4, de `STORAGE_S3` (59.5). Si no se arregla en pocos minutos, vuelta atrás (59.8).

### 59.7 Con datos que conservar: `rclone sync` antes y `rclone copy` después

Las claves de objeto son idénticas entre proveedores, así que las filas siguen apuntando a objetos que existen. En el **primer corte se hace como ensayo del runbook aunque los datos sean prescindibles**; si el ensayo falla, no bloquea el corte, pero se anota.

Configura dos remotos en `~/.config/rclone/rclone.conf` (claves ficticias; la de R2 puede ser la de solo lectura de los Workers y la de OVH la de escritura del backend):

```ini
[r2viejo]
type = s3
provider = Cloudflare
access_key_id = AKIAEJEMPLOFICTICIO
secret_access_key = clave-secreta-ficticia-no-usar
endpoint = https://<account-id>.r2.cloudflarestorage.com
acl = private

[ovhnuevo]
type = s3
provider = Other
access_key_id = AKIAEJEMPLOFICTICIO2
secret_access_key = otra-clave-ficticia-no-usar
endpoint = https://s3.bhs.io.cloud.ovh.net
region = bhs
force_path_style = true
no_check_bucket = true
```

El remoto de destino **no lleva `acl`** y sí `no_check_bucket = true` (visto en el corte del 2026-12-08): con `acl = private`, `rclone` manda la cabecera `x-amz-acl` en cada `PutObject` y una política de OVH limitada a leer y escribir objetos responde `403 AccessDenied` a los 76 objetos; sin `no_check_bucket`, `rclone copyto` intenta `CreateBucket` antes de subir y también da `403`. El bucket ya es privado: la ACL no aporta nada. Con esa misma política `rclone lsd ovhnuevo:` (`ListBuckets`) da `403` aunque la clave sea buena: se comprueba con `rclone lsf ovhnuevo:<bucket>`.

1. **Antes del paso 59.4** (con la plataforma sirviendo desde el almacén viejo), `rclone sync` **a un bucket nuevo y vacío** (`sync` borra en el destino lo que no esté en el origen: aquí no hay nada que borrar). Primero en seco y, si la lista es la esperada, de verdad:

   ```bash
   rclone sync r2viejo:aulasvirtualescloud ovhnuevo:aulasvirtuales --exclude '_platform_healthcheck/**' --exclude '_contract/**' --dry-run
   rclone sync r2viejo:aulasvirtualescloud ovhnuevo:aulasvirtuales --exclude '_platform_healthcheck/**' --exclude '_contract/**' --transfers 16 --progress
   ```

2. **Justo después del paso 59.5** (cuando ya nada escribe en el almacén viejo), **`rclone copy`, nunca `sync`**, con las mismas exclusiones: copia lo escrito en el almacén viejo entre la primera pasada y el cambio, y no borra nada. Desde 59.4 el backend ya escribe en el almacén nuevo, y un `sync` borraría del destino todo lo subido desde entonces (las filas de la base seguirían apuntando a esas claves). Primero en seco: **la salida del `--dry-run` no debe listar ningún borrado** (ninguna línea `Skipped delete`); si lista alguno, la orden es un `sync`: no la ejecutes.

   ```bash
   rclone copy r2viejo:aulasvirtualescloud ovhnuevo:aulasvirtuales --exclude '_platform_healthcheck/**' --exclude '_contract/**' --dry-run
   rclone copy r2viejo:aulasvirtualescloud ovhnuevo:aulasvirtuales --exclude '_platform_healthcheck/**' --exclude '_contract/**' --transfers 16 --progress
   ```

3. Comprobar que todo lo del almacén viejo está en el nuevo (el tamaño; los ETag de multiparte difieren entre proveedores y no sirven). `--one-way` porque el nuevo tiene además lo escrito desde el cambio, que no es una diferencia:

   ```bash
   rclone check r2viejo:aulasvirtualescloud ovhnuevo:aulasvirtuales --one-way --size-only --exclude '_platform_healthcheck/**' --exclude '_contract/**'
   ```

   Éxito: `0 differences found`.

### 59.8 Vuelta atrás

**Los mismos pasos con los valores anteriores** (los que había antes del cambio: guárdalos antes de empezar, en el gestor de contraseñas):

1. Portal (59.4) con el endpoint, región, bucket, claves y estilo de ruta anteriores → «Probar conexión» → «Guardar».
2. `pnpm wrangler secret put STORAGE_S3` en los dos Workers (59.5) con el JSON anterior.
3. Humo (59.6).

No hace falta versión: `STORAGE_ORIGINS` conserva el origen del almacén viejo a propósito. Lo escrito en el almacén nuevo mientras estuvo activo **no vuelve solo**: con datos que conservar, `rclone copy` en sentido contrario (59.7 paso 2 con los remotos intercambiados, también primero en seco y sin ningún borrado). **Nunca `rclone sync` en sentido contrario:** borraría del almacén viejo todo lo que el nuevo no tenga (por ejemplo, si la copia de ida fue parcial o se omitió). Después de la fase 1 de 59.9 **no se vuelve a la lectura por binding**: el binding ya no existe en el código; volver atrás a R2 es volver a R2 por la API S3.

### 59.9 Primer despliegue (fase 1: R2 por la API S3, sin cambiar de proveedor)

Despliega todo lo de §59 con **R2 como almacén**, leído por su API S3: demuestra que nada depende ya del binding ni del dominio del bucket. Sigue [[como-desplegar]] (§6.5.6 y §6.5.7): fusionado y empujado a `main`, CI verde de ese commit, el `approve` del usuario en el host y la etiqueta `vX.Y.Z` (no hay migración, pero cambian el backend y los Workers; el número lo fija quien publique). **`main` no despliega; solo la etiqueta.** Los pasos, **en este orden exacto**:

1. **Crear en R2 un token de solo lectura del bucket.** Cloudflare → R2 → *Manage API tokens* → token *Object Read only* **limitado al bucket `aulasvirtualescloud`** (un token genérico `cfut_` no sirve como credencial S3). Su *Access Key ID* y *Secret Access Key* se muestran **una sola vez**: guárdalos en el gestor de contraseñas; nunca en un chat.
2. **`secret put STORAGE_S3` en los dos Workers, antes de etiquetar** (59.5), con el JSON de R2: endpoint `https://<account-id>.r2.cloudflarestorage.com`, región `auto`, bucket `aulasvirtualescloud`, el token del paso 1 y `pathStyle: true`. **Debe ir antes del despliegue:** un Worker nuevo sin binding y sin secreto responde `503` a todo. Es seguro hacerlo ya: los Workers desplegados todavía (código anterior, con binding) ignoran el secreto.
3. **Quitar el dominio `s3.aulasvirtuales.cloud` del bucket R2, su registro DNS y la ruta sin Worker `s3.aulasvirtuales.cloud/*`**, las tres cosas en el mismo momento. R2 → bucket → Settings → Custom domains → quitar `s3.aulasvirtuales.cloud`, y borrar en DNS el registro que creó. **Si no, `wrangler deploy` no puede crear el dominio personalizado del Worker `aulasvirtuales-media`** (`s3.aulasvirtuales.cloud` con `custom_domain: true`). Además, la zona tiene una **ruta sin Worker** con el patrón exacto `s3.aulasvirtuales.cloud/*` (§6.2: `s3` está en la lista de rutas sin Worker), y `media-worker/wrangler.jsonc` declara esa misma ruta para `aulasvirtuales-media`. Bórrala: zona `aulasvirtuales.cloud` → Workers Routes → la ruta `s3.aulasvirtuales.cloud/*` sin Worker → Delete (o con la API, `GET /zones/<zone>/workers/routes` para hallar su `id` y `DELETE /zones/<zone>/workers/routes/<id>`). Desde la fase 1, `s3` deja de estar en la lista de rutas sin Worker de §6.2. En el panel no hay «Delete» en el menú de la fila: es «Editar» → «Quitar» → confirmar. **Comprobado el 2026-12-08 (`v2.23.0`):** con esa ruta presente, `wrangler deploy` sube el código y después falla (ver el paso 4), y mientras tanto `s3.` no responde (tiempo agotado): hay que borrarla antes.
   **Cuánto dura el corte de lo público (logos, avatares, portadas, temas):** desde que quitas el dominio hasta que termina el trabajo `workers` del `Release`. Si lo haces antes de empujar la etiqueta, el corte incluye la construcción de la imagen (`image`), la espera del `approve` y el despliegue del backend. **El momento recomendado es el más tardío posible:** en `release.yml` el trabajo `workers` depende de `backend` (`needs: [meta, backend]`) y `backend` solo arranca tras tu `approve` en el host, así que puedes quitar el dominio **después del `approve`, mientras corre `backend` y antes de que arranque `workers`**. Sigue el trabajo `backend` en Actions y quita el dominio cuando esté a punto de terminar. Si `workers` arranca antes de quitarlo, su `wrangler deploy` falla por el dominio: quítalo y relanza solo ese trabajo (Re-run). Hazlo siempre fuera de horas de clase.
4. **Etiquetar y desplegar.** Empuja la etiqueta `vX.Y.Z`, da el `approve` en el host (`av-deploy-ci.sh approve <etiqueta>`) y **mira la ejecución `Release` en Actions** (trabajos `meta`, `image`, `backend` y `workers`): una etiqueta ya despliega todo, el backend y después los Workers (los dos frontales, `aulasvirtuales-media` y `aulasvirtuales-scorm`), con la misma secuencia que `make deploy-workers`; **no ejecutes `deploy.sh` ni `make deploy-workers` a mano a la vez** (sería un despliegue duplicado y con carrera). Éxito: el trabajo `workers` en verde y el humo del paso 5; `aulasvirtuales-media` muestra los dominios `media.aulasvirtuales.cloud` y `s3.aulasvirtuales.cloud`, y `aulasvirtuales-scorm` su dominio. Si `workers` falla con «el dominio ya existe», el paso 3 no se terminó (el registro DNS sigue ahí). Si falla con un error de **ruta duplicada o en conflicto** para `s3.aulasvirtuales.cloud/*` (que el patrón ya existe o ya está asignado), es la ruta sin Worker del paso 3 que sigue ahí: bórrala y relanza solo el trabajo `workers` (Re-run). El texto exacto, visto el 2026-12-08, es `Can't deploy routes that are assigned to another worker. "null" is already assigned to routes: - s3.aulasvirtuales.cloud/*`. **Solo si el trabajo `workers` falla y no se puede relanzar**, y con el backend ya desplegado, el respaldo manual desde tu máquina y el árbol limpio de la etiqueta es:

   ```bash
   make deploy-workers WORKERS="media scorm"
   ```
5. **Humo** (59.6). Con R2 los pasos 2 a 4 son nuevos respecto a lo que ya funcionaba: confirma sobre todo que `https://s3.aulasvirtuales.cloud/t/<tenant>/pub/<año>/<id>` da `200`, que una clave `pub/` inexistente da `404` y que el mismo host con `scorm/` da `404` (lo rechaza el propio Worker). **Con `prv/` sigue dando `403`** en esta fase: la regla WAF «Bloquear objetos privados de R2» va por host y ruta, no por bucket, se evalúa antes que el Worker y no se borra hasta 59.10 paso 9; un `403` aquí es lo esperado y **no** es motivo de vuelta atrás.

Si algo falla y no se arregla enseguida: `rollback.sh` + `wrangler rollback` de los Workers a la versión anterior; el dominio de `s3.` hay que volver a conectarlo al bucket R2 (y quitarlo del Worker) a mano.

### 59.10 Corte a OVHcloud (fase 2: solo configuración)

Con la fase 1 estable. Si hiciera falta código en este punto, la fase 1 no cumplió su objetivo. **Se repiten 59.2 a 59.8 con OVHcloud como destino** (la numeración de esta lista es propia; cada referencia cita su sección 59.x):

1. **Bucket y claves** (59.2): bucket privado en OVH BHS y dos claves, lectura y escritura (backend) y solo lectura (Workers).
2. **`make storage-contract`** contra un bucket de prueba de OVH BHS (59.3), **incluidos los cinco pendientes de §6 del diseño**, que solo se resuelven aquí.
3. **Portal** (59.4) con endpoint `https://s3.bhs.io.cloud.ovh.net`, región `bhs`, estilo de ruta activado, URL pública `https://s3.aulasvirtuales.cloud`, y «Preparar bucket (CORS)».
4. **`STORAGE_S3` en los dos Workers** (59.5) con el JSON de OVH y la clave de solo lectura.
5. **Humo** (59.6).
6. **Con datos** (59.7), como ensayo: `rclone sync` al bucket vacío antes del paso 3 de esta lista (portal, 59.4) y **`rclone copy` (nunca `sync`) justo después del paso 4** de esta lista (`STORAGE_S3`, 59.5), antes de que el humo del paso 5 suba nada; su `--dry-run` no debe listar ningún borrado, y el `rclone check` final va con `--one-way`.
7. **Vuelta atrás** preparada (59.8): anota los valores de R2 vigentes antes de empezar.

Pasos únicos del primer corte, **después** de que el humo (paso 5 de esta lista, 59.6) pase:

8. **Vaciar el nombre del bucket de la bandeja de RealtimeKit** (`/console/settings/realtimekit`, §34): la bandeja es un bucket R2 y el backend ya no la alcanza con las credenciales de OVH. Guardar y «Probar conexión»: `apiOk: true` y **`inboxOk: null`** (sin bandeja no se comprueba). Las dos claves de la bandeja se quedan guardadas y se ignoran (no se pueden vaciar desde la consola). Las grabaciones nuevas se quedan 7 días en RealtimeKit y se importan por la URL de la API; las filas que ya llevan clave de bandeja también (el importador ignora la clave sin bandeja).
9. **Borrar la regla WAF «Bloquear objetos privados de R2»** (Cloudflare → zona `aulasvirtuales.cloud` → Security → WAF → Custom rules): `(http.host eq "s3.aulasvirtuales.cloud" and http.request.uri.path contains "/prv/")`. Ya no protege nada que no proteja el Worker. Comprobación: `curl -sI https://s3.aulasvirtuales.cloud/t/<tenant>/prv/<año>/<id>` pasa a dar `404` (hasta ahora daba `403` por la regla): lo rechaza el Worker.
10. **Anotar el resultado de §6 del diseño** (lo que OVHcloud hace de verdad) en `memory/knowledge/aprendizajes.md` y al final de la spec, con esta tabla:

    | Pendiente de §6 | Resultado en OVH BHS |
    |---|---|
    | Escritura condicional (`If-None-Match: *`) → `412` | (pendiente) |
    | `CopyObject` dentro del bucket | (pendiente) |
    | `PutBucketCors` con origen comodín `https://*.<dominio>` (si da `400`, el código cae a `*`) | (pendiente) |
    | Estado de `GetBucketPolicy`/`PutBucketPolicy` | (pendiente) |
    | `Range` → `206`, `HEAD` con `Content-Type`, `response-content-disposition` en GET prefirmado | (pendiente) |

    Si la escritura condicional no está soportada, la conexión queda con `conditional_put` apagado y el aviso de 10 minutos en la pantalla: es aceptable, no un fallo.

**Decisión de operación abierta (no cambia el código):** OVH Standard en BHS vive en un solo centro de datos y los objetos no tienen copia en otro sitio. Antes del primer cliente de pago hay que decidir entre replicar a una segunda región (duplica el coste de almacenamiento), activar solo versionado (protege de borrados, no de perder el centro) o aceptar el riesgo.

### 59.11 Pendiente

La **tarea 11 del plan** se ejecutó el 2026-12-08: fase 1 desplegada como `v2.23.0`, contrato en verde contra un bucket de prueba de OVH y corte de la fase 2 hecho (producción usa el bucket `aulasvirtuales` de OVH BHS). Los dos remates de 59.10 también: bandeja de RealtimeKit vaciada (paso 8) y regla WAF de `prv/` borrada (paso 9; `prv/` por el host público da `404`).

**Lo que enseñó el corte real (2026-12-08):**

- **Saber de qué almacén lee un Worker.** Con claves idénticas en los dos almacenes, un `200` no dice nada. Sube una marca **solo al almacén nuevo** y pídela por el Worker: `rclone copyto marca.txt ovhnuevo:<bucket>/t/<tenant>/pub/2026/<uuid>` y `curl https://s3.aulasvirtuales.cloud/t/<tenant>/pub/2026/<uuid>`; `404` es que `STORAGE_S3` sigue apuntando al viejo, `200` con el contenido de la marca es que ya lee del nuevo. Para el de SCORM, la marca va dentro de un paquete (`t/<tenant>/scorm/<paquete>/_probe-<id>.txt`) y se pide con el token de una vista previa abierta (`/p/<token>/_probe-<id>.txt`). Borra las marcas después.
- **Entre «Guardar» en el portal y `STORAGE_S3` en los Workers** lo que se sube nuevo va al almacén nuevo y los Workers lo buscan en el viejo: no se ve. Haz los dos pasos seguidos.
- **CORS en OVH:** «Preparar bucket (CORS)» necesita `s3:PutBucketCORS` en el `Allow` de la política del usuario **y que no esté en ningún `Deny`**; la política importada en la consola sustituye a la anterior y tarda cerca de un minuto en aplicarse. OVH acepta el origen comodín (`https://*.dominio`): el resultado es `specific`. El botón reemplaza cualquier CORS que el bucket ya tuviera.


## 60. Sin Workers: lo público y el SCORM por el backend (**sin migración**; variables nuevas opcionales)

Spec `docs/superpowers/specs/2026-12-08-workers-opcionales-diseno.md` · plan `docs/superpowers/plans/2026-12-08-workers-opcionales.md` · ADR [[0151-workers-opcionales]] (`memory/decisions/0151-workers-opcionales.md`). Implementado en `main`, **sin desplegar**. Producción **no cambia**: sigue con los dos Workers (§22, §59).

**Qué añade el backend:**

- **`GET|HEAD /api/public/files/<clave>`**: sirve los archivos públicos (logos, portadas, avatares) con las mismas reglas que `aulasvirtuales-media` en `s3.aulasvirtuales.cloud`: solo claves `t/<uuid>/pub/<año>/<uuid>` (minúsculas, leídas sin decodificar, comprobadas **antes** de tocar el almacén; todo lo demás es `404`), tope de 32 MiB (`404` por encima), cabeceras `Cache-Control: public, max-age=3600`, `nosniff`, `Access-Control-Allow-Origin: *` y `Content-Security-Policy: default-src 'none'; sandbox`; almacén caído `502` y sin almacén `503`, ambos `no-store`. Límite de 600 peticiones por IP y minuto (`app.rate-limit.public-files-per-minute`).
- **`publicUrl` cae a esa ruta** cuando el portal no tiene «URL pública» (`/console/settings/storage`): la URL es `app.storage.public-files-base-url` + `/` + clave. Variable `PUBLIC_FILES_BASE_URL`; por defecto `<PUBLIC_API_BASE_URL>/api/public/files`, así que casi nunca hace falta ponerla. Antes caía a la dirección propia del bucket, que nunca funciona con un bucket privado.
- **El SCORM por el backend se enciende con una propiedad**, no con el perfil: `app.scorm.backend-delivery` (`SCORM_BACKEND_DELIVERY`, `false` por defecto; `true` en `dev` y `test`). La ruta sigue siendo `/api/dev/scorm` (cambiarla movería el `SCORM_CONTENT_BASE_URL` de quien ya lo tenga). Solo responde en el **host** de `app.scorm.content-base-url` (cabecera `Host`; `X-Forwarded-Host` no cuenta): cualquier otro host es `404`. Fuera de `dev` y `test`, el backend **no arranca** si ese host falta, es el de `app.billing.public-api-base-url`, es `app.tenancy.base-domain` o cuelga de él, o es uno de `app.tenancy.platform-hosts`: el paquete ejecuta su HTML en ese origen y, como pide la spec del SCORM (§6, 2026-11-14), debe estar en **otro dominio registrable** (las cookies de sesión no llevan `__Host-`; desde `contenido.<dominio>` un paquete podría plantarlas para todas las instituciones).
- **El filtro de institución deja pasar** `/api/public/files/` y `/api/dev/scorm/` (salvo rutas trucadas): el navegador las pide en el host de la API y en el de contenido, que no son de ninguna institución; la clave o el token firmado ya dicen cuál es.

### 60.1 Los dos modos

| | Con Workers (producción hoy) | Sin Workers (desarrollo, instalación propia pequeña) |
|---|---|---|
| «URL pública» del portal | `https://s3.aulasvirtuales.cloud` (`aulasvirtuales-media`) | vacía (o `https://api.<dominio>/api/public/files`) |
| `STORAGE_ORIGINS` del frontend | origen del Worker público | origen de la API (`https://api.<dominio>`; en local `http://localhost:8080`, ya por defecto en `infra/compose.dev.yml`) |
| `SCORM_BACKEND_DELIVERY` | `false` | `true` (ya lo pasa `infra/compose.prod.yml`) |
| `SCORM_CONTENT_BASE_URL` | `https://aulas-contenido.kiwikoders.com` (`aulasvirtuales-scorm`) | `https://contenido.<otro-dominio>/api/dev/scorm` (host propio en **otro dominio registrable**) |
| Vídeo | por el borde si hay `MEDIA_EDGE_*`; si no, GET prefirmado | GET prefirmado (ya funcionaba sin Worker) |

En local (`make up`) no hay que poner nada: con un bucket de desarrollo en el portal y la «URL pública» vacía, los logos salen de `http://localhost:8080/api/public/files/...` y el SCORM de `http://localhost:8080/api/dev/scorm`.

**Coste del modo sin Workers:** cada logo y cada archivo de un paquete SCORM pasa por el backend (no hay caché del borde salvo la regla de 60.3) y el ancho de banda sale del servidor.

### 60.2 Host de contenido para el SCORM (solo instalación propia; **no** se añade al `Caddyfile.api` de producción)

El host de contenido va en un dominio registrable **distinto** del de la plataforma (por ejemplo `contenido.<otro-dominio>`; nunca `contenido.<APP_BASE_DOMAIN>`, que el backend rechaza al arrancar). Necesita su propio registro DNS hacia el servidor y un bloque de Caddy que solo deje pasar `/api/dev/scorm/*` (aquí `SCORM_CONTENT_HOST` es ese host):

```caddy
{$SCORM_CONTENT_HOST} {
	@scorm path /api/dev/scorm/*
	handle @scorm {
		reverse_proxy {
			import app_upstream
		}
	}

	handle {
		respond 404
	}
}
```

Caddy conserva la cabecera `Host`, que es lo que comprueba el backend. Lo que queda, como con el Worker: un paquete puede **fijar** cookies para el dominio registrable del host de contenido, así que ninguna otra aplicación de ese dominio debe fiarse de cookies de dominio.

### 60.3 Si lo público sale del backend detrás de Cloudflare

Cloudflare no guarda en caché `/api/*` por defecto. Para que los logos no lleguen al servidor en cada visita, crea una regla de caché (zona → Caching → Cache Rules): `http.host eq "api.<dominio>" and starts_with(http.request.uri.path, "/api/public/files/")` → **Eligible for cache**, respetando las cabeceras del origen (1 hora). Nada privado pasa por esa ruta: solo responde a claves `pub/`.

### 60.4 Volver a los Workers

1. Pon de nuevo la «URL pública» del Worker en el portal (`https://s3.aulasvirtuales.cloud`) y su origen en `STORAGE_ORIGINS`. Las filas guardan la clave, no la URL: no hay que tocar datos.
2. `SCORM_CONTENT_BASE_URL` de vuelta al Worker de contenido y `SCORM_BACKEND_DELIVERY=false`; reinicia el backend.
3. El host de contenido de 60.2 se puede quitar después.

## 61. App móvil, etapa 1: ruta `/bff/app` y regreso del ingreso a la app (**V67 aditiva**, sin etiqueta ni despliegue)

Spec `docs/superpowers/specs/2026-12-11-app-movil-conexion-e-ingreso-diseno.md` · plan `docs/superpowers/plans/2026-12-11-app-movil-conexion-e-ingreso.md` · ADR [[0153-app-movil-flutter-una-app-muchas-instituciones]] (`memory/decisions/0153-app-movil-flutter-una-app-muchas-instituciones.md`). Implementado en `main`, **sin desplegar**. Esta sección es la parte del servidor; la app (`mobile/`) no la publica el despliegue.

**Migración `V67__sso_flow_client.sql` (aditiva):** columna `sso_flow.client` (`web` por defecto, o `app`): quién empezó el ingreso con Google o Microsoft, para devolver a la persona a la web o a la app. Un backend anterior no la escribe y recibe `web`. Flyway 66 → 67.

**Qué cambia en el frontend (Worker público):**

- **Ruta nueva `/bff/app/*` en el host de cada institución**, por donde la app llega al backend. Gemela de `/bff/*` con `Authorization: Bearer`: no lee ni escribe cookies y no comprueba el origen. Solo reenvía `public/`, `auth/` y `tenant/`; `platform/`, y cualquier ruta en un host de plataforma, es `404`. Las rutas del Worker en Cloudflare no cambian.
- **El regreso central de Google y Microsoft (`/sso/callback/{provider}`) rechaza cualquier dirección que no esté en la lista de permitidas:** `<esquema de la app>://sso…`, o `https` con la ruta `/bff/sso/finish` o `/login` (`http` solo con `COOKIE_SECURE=false`; el host no se comprueba, por los dominios propios). Lo demás acaba en `/?sso_error=failed`. **Afecta también al ingreso web**, así que hay que probarlo (paso 3 de 61.2).

**Variables.** `SSO_APP_RETURN_SCHEME`, el esquema por el que se vuelve a la app. **Por defecto `aulasvirtuales` en los dos lados: no hay que poner nada.** Si se cambia, tiene que ser **idéntico** en:

- el **backend**: añadirlo al entorno del contenedor `app` (`infra/compose.prod.yml` no lo pasa; ponerlo solo en el `.env` no hace nada);
- el **Worker público**: en `vars` de `frontend/wrangler.jsonc`;
- y la app, que lo lleva compilado (`mobile/lib/core/config/app_config.dart` y `mobile/android/app/src/main/AndroidManifest.xml`).

Si el backend y el Worker no coinciden, el Worker rechaza el regreso y el ingreso con Google o Microsoft desde la app acaba en la portada con `sso_error=failed`. Ni `http` ni `https` ni un valor que no sea un esquema en minúsculas valen: el backend no arranca y el Worker falla al leer su configuración.

### 61.1 Orden de despliegue: backend ANTES que frontend

Se sigue el flujo de [[como-desplegar]] (§6.5.6 y §6.5.7), con una etiqueta nueva menor: primero el backend (Flyway 66 → 67) y después los Workers. Un backend anterior ignora el `client: "app"` de la app y la devolvería a la web.

### 61.2 Cómo verificar después de desplegar

1. `SELECT max(version::int) FROM flyway_schema_history WHERE success;` devuelve 67.
2. La ruta de la app (cambia `<institución>` por una real, p. ej. `testing`):

   ```bash
   # 200 con los datos de la institución
   curl -s -w '\n%{http_code}\n' https://<institución>.aulasvirtuales.cloud/bff/app/public/tenant
   # 401: llega al backend, que pide sesión
   curl -s -o /dev/null -w '%{http_code}\n' https://<institución>.aulasvirtuales.cloud/bff/app/auth/me
   # 404 los dos: host de plataforma, y prefijo `platform/`
   curl -s -o /dev/null -w '%{http_code}\n' https://aulasvirtuales.cloud/bff/app/public/tenant
   curl -s -o /dev/null -w '%{http_code}\n' https://<institución>.aulasvirtuales.cloud/bff/app/platform/tenants
   ```

3. **Ingreso web con Google o Microsoft** en una institución que lo tenga activo: tiene que terminar dentro de la institución, **no** en `/?sso_error=failed`. Si cae ahí, la lista de permitidos está rechazando la dirección que devuelve el backend (revisar `SSO_RETURN_SCHEME`, que en producción es `https`).
4. El inicio del ingreso desde la app, en esa misma institución: responde `200` con `authorizationUrl` y `binding` (cambia `google` por `microsoft` si es el que tiene; un `422` es que ese proveedor no está activo). El flujo que crea caduca solo a los 10 minutos.

   ```bash
   curl -s -X POST -H 'content-type: application/json' -d '{"provider":"google","client":"app"}' \
     https://<institución>.aulasvirtuales.cloud/bff/app/auth/sso/start
   ```

El regreso completo a la app (cuentas reales de Google y Microsoft, en un teléfono) **no se ha probado nunca**.

### 61.3 Vuelta atrás

- **V67 es aditiva:** la imagen anterior del backend arranca con ella; no hay nada que deshacer.
- Volver atrás los Workers quita `/bff/app`: la app deja de funcionar y la web sigue igual.
- Volver atrás solo el backend: la web y el ingreso con contraseña de la app siguen; el ingreso con Google o Microsoft desde la app deja de volver a ella.

## 62. Retirada de Bunny Stream (**V68 `breaking`**, `v3.0.0`)

`V68__remove_bunny.sql` borra los videos de Bunny con sus lecciones, la tabla `media_collection` y los ajustes `media.bunny.*`. Las instituciones asignadas a Bunny pasan al destino por defecto. Los archivos de la cuenta de Bunny no se tocan.

### 62.1 Antes

En el CT 117, contar lo que se va a borrar (solo lectura; como superusuario, que no filtra por institución):

```bash
ssh root@51.222.109.228 'pct exec 117 -- su - postgres -c "psql -d aulas -Atc \"select count(*) from media_video where provider = '\''BUNNY'\''\""'
```

### 62.2 Despliegue

Por ser `breaking`, el despliegue por GitHub Actions no sirve (el job `backend` aborta en la confirmación). Etiquetar y empujar para que `Release` publique la imagen; después, en el CT 103, dentro de `tmux`:

```bash
/opt/aulasvirtuales/infra/bin/deploy.sh v3.0.0 --dry-run
/opt/aulasvirtuales/infra/bin/deploy.sh v3.0.0
```

Responder `si` a la confirmación de V68. Luego, desde la máquina local, `make deploy-workers` (§6.6).

### 62.3 Vuelta atrás

No hay vuelta atrás de imagen: `rollback.sh` se niega. Solo `restore.sh` con el respaldo `pre-deploy-v3.0.0`, que descarta todo lo escrito después.
