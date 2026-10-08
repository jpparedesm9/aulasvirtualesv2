# Despliegue

## 0. Requisitos de producción (léelos antes de desplegar)

1. **Dos roles de base de datos.** La aplicación DEBE conectarse con un rol `NOSUPERUSER NOBYPASSRLS` (los
   superusuarios y los roles con `BYPASSRLS` se saltan la Row Level Security y rompen el aislamiento entre tenants).
   - Runtime (`DB_URL` / `DB_USER` / `DB_PASSWORD`): `aulas_app`, sin privilegios de DDL.
   - Migraciones (`DB_MIGRATION_URL` / `DB_MIGRATION_USER` / `DB_MIGRATION_PASSWORD`): `aulas`, dueño del esquema; solo lo usa Flyway.
   - `RlsRoleGuard` aborta el arranque si el rol de runtime es superuser o `BYPASSRLS`. `APP_RLS_GUARD=false` lo desactiva:
     **nunca en producción** (el compose productivo ni siquiera lo expone).
2. **`INTERNAL_TOKEN` es OBLIGATORIO.** `GET /internal/tls/allow` queda abierto si el token está en blanco y
   `application-prod.yml` no puede forzarlo. El compose falla al interpolar si falta. Además `/internal/*` **no se publica**:
   la plantilla `routes` del `Caddyfile` responde 404 y solo Caddy llama al endpoint (ver §1, "Dominios propios").
3. **Correo: solo registro en el log hasta que aportes un `EmailSender` real.** `LoggingEmailSender` es el `EmailSender` por defecto y
   siempre está activo: el perfil `prod` arranca, pero **no envía correo**; solo registra `to` y `subject` en el log y emite un WARN al
   iniciar ("No hay proveedor de correo real configurado..."). En `prod` el cuerpo (que incluye los enlaces de restablecimiento de
   contraseña) **no** se escribe en el log (`app.mail.log-body=false`, variable `MAIL_LOG_BODY`; ponla en `true` solo para depurar).
   Mientras tanto no funcionan los flujos que dependen del correo (restablecer contraseña, avisos). Para enviar correo real, añade un
   `@Component` que implemente `cloud.aulasvirtuales.lms.shared.mail.EmailSender` (SMTP con `spring-boot-starter-mail`, o la API de tu
   proveedor) anotado `@Primary`: al haber otro bean marcado `@Primary`, es el que se inyecta y `LoggingEmailSender` queda como respaldo inerte.
4. **El puerto de la app no se publica y la IP del cliente solo se confía tras proxies conocidos.**
   `server.forward-headers-strategy=none`: Spring no interpreta `X-Forwarded-*`; solo lo hace la propia app, en `TrustedProxyResolver`,
   y únicamente con `PROXY_TOKEN` válido (BFF) o según `PROXY_TRUSTED_HOPS` (Caddy/Load Balancer). Caddy conserva el `Host` original
   en `reverse_proxy`, así que `getServerName()` es correcto en la ruta directa `/api/*`. Aun así, la app debe ser alcanzable
   únicamente a través del proxy (Caddy, Cloud Run/Load Balancer). El compose productivo no declara `ports` en `app` (ni en
   `postgres` ni `minio`); no los añadas. En Cloud Run restringe el ingreso (`--ingress internal-and-cloud-load-balancing`) si hay
   Load Balancer delante.
   - **`PROXY_TRUSTED_HOPS`** (`app.proxy.trusted-hops`, por defecto `0`) indica cuántos proxies de confianza hay delante. El límite de
     tasa y la IP guardada en `refresh_token` usan la entrada `size - hops` de `X-Forwarded-For` (o la IP del socket con `0` o si la
     cadena es más corta). Cada proxy **añade** a la derecha, así que las entradas de la izquierda las controla el cliente y se ignoran.
     - Docker Compose con Caddy: `PROXY_TRUSTED_HOPS=1` (ya fijado en `infra/docker-compose.prod.yml`).
     - Cloud Run detrás del Global External HTTPS Load Balancer de Google: `PROXY_TRUSTED_HOPS=2` (cliente, LB). El LB añade
       `<IP del cliente>, <IP del LB>` al final de la cabecera; con `0` todos los clientes compartirían la IP del frontend de Google y
       con un valor menor el atacante podría falsificar su IP. Si pones Cloudflare delante del LB, suma un salto más.
     - Sin proxy (ejecución directa): `0`.
   - **`PROXY_TOKEN`**: el frontend (BFF) se identifica con `X-Proxy-Token`; con token válido el backend toma la IP del cliente de `X-Forwarded-For` y el tenant de `X-Forwarded-Host` tal como los envía el BFF. Sin token válido se aplica `PROXY_TRUSTED_HOPS`.
5. **S3 accesible desde los navegadores.** Las URLs prefirmadas incrustan `S3_ENDPOINT`; el navegador sube/baja directamente.
   - En el compose, MinIO se expone solo a través de Caddy en `s3.<dominio-base>` (`reverse_proxy minio:9000`) y
     `S3_ENDPOINT=https://s3.<dominio-base>` (nunca `http://minio:9000`). `S3_PUBLIC_BASE_URL=https://s3.<dominio-base>/<bucket>`.
   - `S3_PUBLIC_BASE_URL` debe ser un **origen distinto** al de la app: los assets públicos (incluido SVG) no deben
     compartir origen con la aplicación. El slug `s3` está reservado para que ninguna institución colisione con ese host.
   - Subidas desde el navegador son cross-origin hacia `s3.<dominio-base>`: MinIO permite CORS por defecto; si lo restringes
     (`MINIO_API_CORS_ALLOW_ORIGIN`), incluye los orígenes de los tenants.
   - El servicio `minio-init` del compose crea el bucket y aplica una política anónima **solo de lectura** sobre `t/*/pub/*`
     (JSON con `arn:aws:s3:::<bucket>/t/*/pub/*`, `mc anonymous set-json`) en cuanto MinIO está arriba, sin pasar por Caddy. Además, la
     aplicación hace lo mismo al arrancar y, si falla (p. ej. Caddy aún obtiene certificados y `https://s3.<dominio>` no responde),
     reintenta en segundo plano (10 s, 30 s, 60 s y luego cada 5 min, hasta 24 reintentos). Los objetos `prv` solo se sirven con URL prefirmada.
   - **Buckets antiguos:** los buckets de dev/test creados antes de la separación de prefijos `pub/prv` pueden tener una política anónima
     más amplia (p.ej. `mc anonymous set download` sobre todo el bucket). La app no pisa una política existente: elimínala a mano
     (`mc anonymous set none local/aulas`, o `mc anonymous links`/`mc anonymous list` para inspeccionar) y reinicia la app para que
     aplique la acotada.
6. **Documentación de la API:** `/v3/api-docs` y `/swagger-ui.html` están desactivadas en `prod`
   (`SPRINGDOC_ENABLED=false` por defecto). Actívalas solo temporalmente con `SPRINGDOC_ENABLED=true`.

## 1. Servidor único (Docker Compose)

Servicios: `caddy` (único con puertos publicados: 80/443), `frontend` (Next.js/BFF, N réplicas; ver §3), `app` (N réplicas), `postgres`, `minio` y `minio-init` (job de un solo uso que prepara el bucket).
Caddy envía `/api/*`, `/.well-known/*` y `/actuator/health/*` a `app` y todo lo demás a `frontend`.

1. DNS: `A aulasvirtuales.cloud → IP`, `A *.aulasvirtuales.cloud → IP` (cubre `s3.`). Token de API de Cloudflare con permiso
   `Zone:DNS:Edit` para el wildcard.
2. `cp infra/.env.example infra/.env` y rellena todo lo marcado: `DB_PASSWORD`, `DB_MIGRATION_PASSWORD`,
   `AUTH_JWT_PRIVATE_KEY_PEM`, `INTERNAL_TOKEN` y `PROXY_TOKEN` (**obligatorios**, p.ej. `openssl rand -hex 32`), `PLATFORM_ADMIN_*`, `S3_*`,
   `STORAGE_ORIGINS`, `ACME_EMAIL`, `CLOUDFLARE_API_TOKEN`. La clave JWT es obligatoria en `prod` (fuera de los perfiles `dev`/`test` la app no arranca sin ella).
   Clave JWT en una línea: `openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 | awk 'NF {sub(/\r/, ""); printf "%s\\n",$0;}'`.
3. `docker compose -f infra/docker-compose.prod.yml --env-file infra/.env up -d --build`.
   - `postgres` crea el rol dueño `aulas` (`POSTGRES_USER`) y, con `infra/postgres/init-prod/01-app-role.sh`, el rol de runtime
     `aulas_app` (`NOSUPERUSER NOBYPASSRLS`, contraseña `DB_PASSWORD`) con `USAGE` sobre `public` y privilegios por defecto sobre
     las tablas/secuencias que cree `aulas`. Ese script **solo corre al crear el volumen**; con un volumen previo crea el rol a mano
     (§2, "Roles").
   - La app corre las migraciones con `aulas` y atiende con `aulas_app`.
   - `V6__hardening.sql` revoca `INSERT/UPDATE/DELETE` sobre `flyway_schema_history` a `PUBLIC` y a `aulas_app`. Si tu rol de runtime
     no se llama `aulas_app`, ejecuta además `REVOKE INSERT, UPDATE, DELETE ON flyway_schema_history FROM <rol>;` tras la primera migración.
4. `./infra/smoke.sh https://aulasvirtuales.cloud` (registra una institución `smoke-<epoch>`, bórrala desde el panel de plataforma; y comprueba que `GET /` responde 200 desde el frontend).
5. Escalar: `APP_REPLICAS=4 FRONTEND_REPLICAS=3 docker compose -f infra/docker-compose.prod.yml --env-file infra/.env up -d --scale app=4 --scale frontend=3`.
   Caddy balancea (`dynamic a`, refresco 5 s) entre todas las réplicas de los servicios `app` y `frontend`.

La app llama a S3 con `S3_ENDPOINT` (público); dentro de la red compose, el alias `s3.<dominio-base>` de Caddy hace que ese nombre
resuelva a Caddy sin salir a Internet.

### Dominios propios

La institución apunta `CNAME <dominio> → <slug>.aulasvirtuales.cloud` (o `A → IP`) y publica el `TXT _aulasvirtuales-verify.<dominio>`
que le entrega la API; tras `POST /api/tenant/domains/{id}/verify`, Caddy emite el certificado en la primera visita.

`on_demand_tls { ask ... }` no admite cabeceras personalizadas, por lo que Caddy no puede enviar `X-Internal-Token` directamente.
Solución aplicada: el `ask` apunta a un listener interno de Caddy (`http://127.0.0.1:8081`, solo loopback, no publicado) que expone
únicamente `/internal/tls/allow`, añade `X-Internal-Token: $INTERNAL_TOKEN` y reenvía al backend. En los sitios públicos `/internal/*`
devuelve 404. Resultado: el endpoint está protegido por token **y** no es alcanzable desde Internet.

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
  (a) **AWS S3 o MinIO** (APIs con política de bucket): funciona tal cual (`S3_ENDPOINT` público, `S3_PUBLIC_BASE_URL=https://<host>/<bucket>`).
  (b) **GCS con interoperabilidad S3** (claves HMAC; `S3_ENDPOINT=https://storage.googleapis.com`, `S3_PATH_STYLE=true`): no hay API de política S3 y dar
  `allUsers: objectViewer` al bucket expondría también `prv`. Deja el bucket privado y publica solo `pub` por delante con Cloud CDN: *backend bucket* + URL map con
  regla de ruta `/t/*/pub/*` (el resto responde 404) y fija `S3_PUBLIC_BASE_URL` al host del CDN. Configura también el CORS del bucket para las subidas prefirmadas.
  (c) **Cloudflare R2** (`S3_ENDPOINT=https://<account>.r2.cloudflarestorage.com`): la lectura pública es todo-o-nada por bucket y no hay política por prefijo. Sirve el
  bucket privado y expón solo `pub/` con un Worker (o dominio propio con regla) que limite las rutas a `/t/*/pub/*`, y apunta `S3_PUBLIC_BASE_URL` a ese host.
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
- **`STORAGE_ORIGINS` = origen S3 que emite el backend** (`https://s3.<dominio-base>` con este compose; el origen de `S3_PUBLIC_BASE_URL`/`S3_ENDPOINT`). La CSP del
  frontend lo añade a `img-src` y `connect-src`; si no coincide, la subida de logo/favicon y las imágenes de marca quedan bloqueadas por el navegador.
- La CSP (nonce por petición) la genera el propio frontend; el CSS del tema se sirve como hoja del mismo origen (`/theme.css?v=<versión>`). No hay que configurar nada en el proxy.
- El backend sigue siendo la fuente de verdad del tenant: el frontend consulta `GET /api/public/tenant` y `GET /api/public/theme` con el host recibido.

### Docker Compose (servidor único)

El servicio `frontend` de `infra/docker-compose.prod.yml` construye `frontend/Dockerfile` (`node:24-alpine`, salida `standalone`, usuario sin privilegios, healthcheck
`GET /api/health`). No publica puertos: solo Caddy lo alcanza, con `reverse_proxy` balanceado entre réplicas (`frontend_upstream` en el `Caddyfile`, health check activo a
`/api/health` de cada réplica). Recibe `API_BASE_URL=http://app:8080`, `BFF_PROXY_TOKEN=${PROXY_TOKEN}`, `CLIENT_IP_HEADER=x-forwarded-for` (Caddy añade la IP real al final),
`COOKIE_SECURE=true` y `STORAGE_ORIGINS` (por defecto `https://s3.<dominio-base>`). `FRONTEND_REPLICAS` (por defecto 2) fija las réplicas.
Ojo: `/api/*` del dominio público va al backend, así que el `/api/health` del frontend solo existe dentro de la red (healthchecks), no desde Internet.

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
- Sin R2/KV como caché incremental (`open-next.config.ts` usa la configuración por defecto) la revalidación del tema es por isolate: tras guardar un tema, otros isolates
  pueden servir la versión anterior hasta 60 s (`revalidate: 60`).
- `pnpm cf:build` avisa de que el middleware Node de Next 16 (`proxy.ts`) es «experimental» en OpenNext/Cloudflare: valida con `pnpm cf:preview` antes del primer despliegue.
- `initOpenNextCloudflareForDev()` solo se llama en `next dev`: en `next build` arrancaría `workerd` (binario glibc), que no existe en Alpine y rompe el build de la imagen.

## 4. Variables de entorno

Ver `infra/.env.example`. Obligatorias en producción: `DB_URL`, `DB_USER`, `DB_PASSWORD`, `DB_MIGRATION_URL`, `DB_MIGRATION_USER`, `DB_MIGRATION_PASSWORD`,
`APP_BASE_DOMAIN`, `APP_PLATFORM_HOSTS`, `AUTH_ISSUER`, `AUTH_JWT_PRIVATE_KEY_PEM`, **`INTERNAL_TOKEN`**, `S3_ENDPOINT` (URL pública), `S3_BUCKET`, `S3_ACCESS_KEY`,
`S3_SECRET_KEY`, `S3_PUBLIC_BASE_URL`, `PLATFORM_ADMIN_EMAIL`, `PLATFORM_ADMIN_PASSWORD` (solo primer arranque; después se cambia con `POST /api/auth/password/change`), `PROXY_TRUSTED_HOPS` (compose: 1; Cloud Run tras LB de Google: 2), `PROXY_TOKEN` (obligatoria en el compose; mismo valor que `BFF_PROXY_TOKEN` del frontend).
Portal superadmin (§6): `SETTINGS_MASTER_KEY` (clave maestra AES-GCM de los ajustes cifrados; guardar una copia fuera del servidor), `ADMIN_PROXY_TOKEN` (token del proceso `platform-app`; = `BFF_PROXY_TOKEN` del Worker del portal) y `PLATFORM_ADMIN_API_ENABLED_APP` (`false` cierra `/api/platform/**` en la app pública).
Frontend (§3): `BFF_PROXY_TOKEN` (= `PROXY_TOKEN`), `API_BASE_URL`, `APP_BASE_DOMAIN`, `STORAGE_ORIGINS` (= origen S3 que emite el backend).
Opcionales: `APP_SCHEDULING_ENABLED` (true; el perfil `platform` lo apaga), `BACKUP_TEMP_DIR` (espacio efímero de los respaldos, §7), `DB_POOL_SIZE` (8), `SPRINGDOC_ENABLED` (false), `MAIL_LOG_BODY` (false en prod), `APP_REPLICAS`, `FRONTEND_REPLICAS`, `APP_VERSION`. Nunca en producción: `APP_RLS_GUARD=false`.

## 5. Logs y observabilidad

En `prod` los logs salen en JSON por stdout (`logstash-logback-encoder`) con los campos `app` y `tenant` (MDC). Probes: `/actuator/health/liveness`
y `/actuator/health/readiness`; solo `health` e `info` están expuestos por actuator (`prometheus` no se expone aún: requeriría JWT y Caddy no lo publica).

## 6. Portal superadmin separado

Decisión: ADR 0022 (`memory/decisions/0022-portal-superadmin-separado.md`). Spec: `docs/superpowers/specs/2026-10-07-portal-superadmin-diseno.md`; plan: `docs/superpowers/plans/2026-10-07-portal-superadmin.md`.

### 6.1 Estado final (desplegado el 2026-10-07)

- **Backend (CT 103, `/opt/aulasvirtuales`):** `infra/docker-compose.api.yml` levanta `app` ×2 (`api.aulasvirtuales.cloud`, público), `platform-app` ×1 (mismo jar, perfil `prod,platform`, `admin-api.aulasvirtuales.cloud`), `postgres:17` y `caddy:2` (HTTP-01). `app` tiene `/api/platform/**` y el login de plataforma desactivados con `PLATFORM_ADMIN_API_ENABLED_APP=false`.
- **Frontend:** un único bundle OpenNext (`pnpm cf:build`) con dos Workers que se distinguen por la variable de runtime `APP_MODE`: `aulasvirtuales-frontend` (`APP_MODE=public`, `ADMIN_URL=https://admin.aulasvirtuales.cloud`) y `aulasvirtuales-admin` (`APP_MODE=admin`, dominio personalizado `admin.aulasvirtuales.cloud` más la ruta específica `admin.aulasvirtuales.cloud/*`). Despliegue: `pnpm cf:deploy:public` y `pnpm cf:deploy:admin`.
- **Secretos del Worker admin** (`wrangler secret put ... -c wrangler.admin.jsonc`): `API_BASE_URL=https://admin-api.aulasvirtuales.cloud`, `BFF_PROXY_TOKEN` (= `ADMIN_PROXY_TOKEN` del servidor), `CF_ACCESS_CLIENT_ID` y `CF_ACCESS_CLIENT_SECRET` (service token `aulasvirtuales-admin-worker`).
- **`.env` del servidor** (`/opt/aulasvirtuales/infra/.env`, modo 600, root): además de las variables de §4 contiene `ADMIN_PROXY_TOKEN`, `SETTINGS_MASTER_KEY` y `PLATFORM_ADMIN_API_ENABLED_APP`.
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

### 6.5 Desplegar o actualizar el backend

Los secretos nuevos se generan una sola vez en el servidor (no se muestran; `grep -q` evita pisar los existentes):

```bash
ssh root@94.130.223.29 'pct exec 103 -- bash -c "cd /opt/aulasvirtuales/infra && umask 077 && grep -q ^ADMIN_PROXY_TOKEN= .env || printf \"ADMIN_PROXY_TOKEN=%s\n\" \"\$(openssl rand -hex 32)\" >> .env"'
```

Lo mismo para `SETTINGS_MASTER_KEY` (generador `openssl rand -base64 32`; sustituir en el comando anterior el nombre y el generador). La bandera es un literal, no un secreto:

```bash
ssh root@94.130.223.29 'pct exec 103 -- bash -c "cd /opt/aulasvirtuales/infra && grep -q ^PLATFORM_ADMIN_API_ENABLED_APP= .env || echo PLATFORM_ADMIN_API_ENABLED_APP=true >> .env"'
```

Ningún comando imprime los valores. Guardar una copia de `SETTINGS_MASTER_KEY` **fuera del servidor**: sin ella los secretos guardados no se pueden descifrar.

Subir el código (`COPYFILE_DISABLE=1` evita los archivos `._*` de macOS):

```bash
COPYFILE_DISABLE=1 tar czf - --exclude=target --exclude=.idea --exclude='*.iml' backend infra/docker-compose.api.yml infra/caddy/Caddyfile.api infra/postgres infra/smoke-admin.sh | ssh root@94.130.223.29 'pct exec 103 -- tar xzf - -C /opt/aulasvirtuales'
```

Construir y levantar (la compilación tarda minutos; se lanza con `nohup` y se espera):

```bash
ssh root@94.130.223.29 'pct exec 103 -- bash -c "cd /opt/aulasvirtuales && export DOCKER_BUILDKIT=1 && docker compose -f infra/docker-compose.api.yml --env-file infra/.env config -q && (nohup docker compose -f infra/docker-compose.api.yml --env-file infra/.env up -d --build > /root/deploy.log 2>&1 &)"'
```

```bash
ssh root@94.130.223.29 'pct exec 103 -- bash -c "until ! pgrep -f \"docker compose\" >/dev/null; do sleep 5; done; tail -n 15 /root/deploy.log; docker ps --format \"{{.Names}} {{.Status}}\""'
```

Esperado: `infra-app-1`, `infra-app-2`, `infra-platform-app-1`, `infra-postgres-1`, `infra-caddy-1` sanos. Flyway (`V8`) lo aplica `app`. Si `platform-app` queda `unhealthy`: `docker logs infra-platform-app-1 | tail -50`.

**Bind mount de un archivo:** reemplazar `Caddyfile.api` con `tar` cambia el inodo y el contenedor sigue viendo el archivo viejo; tras tocar el Caddyfile hay que recrear el servicio:

```bash
ssh root@94.130.223.29 'pct exec 103 -- bash -c "cd /opt/aulasvirtuales && docker compose -f infra/docker-compose.api.yml --env-file infra/.env up -d --force-recreate caddy"'
```

**Caddy y `X-Forwarded-*`:** `Caddyfile.api` declara `servers { trusted_proxies static 0.0.0.0/0 ::/0 }`. Sin ello Caddy sobrescribe `X-Forwarded-Host/For/Proto` con los datos de la petición y el backend nunca ve el host real del tenant (síntoma: `There is no institution for host <host-de-la-api>`). Es seguro porque el backend solo acepta esas cabeceras con el `X-Proxy-Token` correcto (`TrustedProxyResolver`). Para probar el origen: `curl --resolve <host>:443:188.40.169.110` con el token.

### 6.6 Desplegar los Workers

```bash
cd frontend && pnpm cf:build
printf 'https://admin-api.aulasvirtuales.cloud' | npx wrangler secret put API_BASE_URL -c wrangler.admin.jsonc
```

`BFF_PROXY_TOKEN` se toma del `.env` del servidor (`ADMIN_PROXY_TOKEN`) por tubería, sin mostrarlo (desde `frontend/`, con Node 24 y `CLOUDFLARE_ACCOUNT_ID` exportado):

```bash
ssh root@94.130.223.29 "pct exec 103 -- grep '^ADMIN_PROXY_TOKEN=' /opt/aulasvirtuales/infra/.env" | cut -d= -f2- | tr -d '\r\n' | npx wrangler secret put BFF_PROXY_TOKEN -c wrangler.admin.jsonc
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

1. En Cloudflare → R2: bucket `aulasvirtualescloud`, región `auto`, y dominio personalizado `s3.aulasvirtuales.cloud` conectado al bucket (la URL pública de objetos es `<base>/<clave>`, sin prefijo de bucket).
2. R2 → *Manage API tokens* → token *Object Read & Write* limitado al bucket; da *Access Key ID* y *Secret Access Key*. Un token genérico de «Mi perfil → API Tokens» (prefijo `cfut_`) **no** sirve como credencial S3. Nunca pegar tokens en un chat; si ocurre, revocarlos.
3. Portal → Almacenamiento: endpoint `https://<account-id>.r2.cloudflarestorage.com`, región, bucket, URL pública, access key y secret key → **Probar conexión** → **Guardar** → **Preparar bucket (CORS)**. Las claves quedan cifradas en `platform_setting` (AES-GCM con `SETTINGS_MASTER_KEY`).
4. `app` recarga el cliente S3 en caliente (caché de ajustes de hasta 30 s) sin reiniciar; en el log aparece «Bucket aulasvirtualescloud preparado».

Notas:

- R2 no implementa `GetBucketPolicy`/`PutBucketPolicy` (501): `BucketInitializer` lo trata como «sin políticas»; las lecturas públicas van por el dominio personalizado.
- **Limitación:** `STORAGE_ORIGINS` (CSP de los Workers) sigue siendo estático. Si el portal cambia el endpoint o el dominio público, hay que copiar el valor de «Configuración del Worker público», actualizar `wrangler.jsonc` / `wrangler.admin.jsonc` y redesplegar ambos Workers. Lo dinámico está en el backlog.
- `S3_ENDPOINT` y `S3_ACCESS_KEY` vacíos en el entorno significan «almacenamiento sin configurar» (los ajustes del portal mandan; sin ellos `STORAGE_NOT_CONFIGURED`). Para S3 de AWS con IAM hay que fijar `S3_ENDPOINT=https://s3.<región>.amazonaws.com`.
- `BucketInitializer` no se reinicia al cambiar de bucket desde el portal: tras cambiar de bucket, reiniciar `app` (o prepararlo desde el portal).

### 6.9 Orden de corte y rollback

Orden (solo con el portal verificado):

1. Backend nuevo (`app`, `platform-app`) levantado y migrado (V8), con `PLATFORM_ADMIN_API_ENABLED_APP=true`.
2. DNS, certificado y ruta sin Worker de `admin-api`; apps de Access; Worker `aulasvirtuales-admin` desplegado; `smoke-admin.sh` en OK; acceso al portal y configuración de R2 comprobados.
3. `STORAGE_ORIGINS` actualizado en ambos `wrangler*.jsonc`.
4. Cerrar la app pública:

```bash
ssh root@94.130.223.29 "pct exec 103 -- bash -c \"cd /opt/aulasvirtuales/infra && sed -i 's/^PLATFORM_ADMIN_API_ENABLED_APP=.*/PLATFORM_ADMIN_API_ENABLED_APP=false/' .env && cd .. && docker compose -f infra/docker-compose.api.yml --env-file infra/.env up -d app\""
```

5. Redesplegar el Worker público (`pnpm cf:build && pnpm cf:deploy:public`) y ejecutar el smoke con `EXPECT_PLATFORM_CLOSED=1`.

Rollback: poner `PLATFORM_ADMIN_API_ENABLED_APP=true` en el `.env` y recrear `app`:

```bash
ssh root@94.130.223.29 "pct exec 103 -- bash -c \"cd /opt/aulasvirtuales/infra && sed -i 's/^PLATFORM_ADMIN_API_ENABLED_APP=.*/PLATFORM_ADMIN_API_ENABLED_APP=true/' .env && cd .. && docker compose -f infra/docker-compose.api.yml --env-file infra/.env up -d app\""
```

Después redesplegar el Worker público con `APP_MODE` quitado de `vars` (modo `all`).

### 6.10 Rotación de la clave maestra

Cambiar `SETTINGS_MASTER_KEY` en el `.env`, recrear `app` y `platform-app` y **re-introducir `access_key` y `secret_key` en el portal** (Almacenamiento). Mientras no se reintroduzcan, los secretos indescifrables se omiten (se usa el entorno) y las páginas de los tenants no se caen. No hay re-cifrado automático ni UI de rotación todavía.

### 6.11 Recursos del CT 103

Dos procesos Java más Postgres e imágenes en un disco de 20 GB: vigilar disco y memoria (`docker system df`). Ampliar el disco y añadir el CT 103 a los respaldos `vzdump` está pendiente en el backlog del proyecto.

## 7. Matrícula y respaldos (V9)

- La migración `V9` añade catálogo, matrícula, cohortes y respaldos, y **da a las instituciones existentes** los roles `teacher`, `assistant` y
  `student` y las capabilities nuevas (el rol `admin` recibe todas). Corre con el rol dueño; las políticas RLS se respetan fijando el tenant por vuelta.
- **Archivos solo en S3.** El backend no guarda nada en disco: los respaldos son objetos `t/<tenant>/prv/backups/<id>.zip` del mismo bucket
  (R2/MinIO). Para armar un paquete usa un **directorio temporal efímero** que se borra al terminar (`BACKUP_TEMP_DIR`, por defecto el temporal del
  sistema). En Cloud Run ese disco es memoria: dimensiona la instancia según el tamaño de las instituciones que respaldes.
- **Tareas periódicas** (reconciliación de matrículas cada minuto, respaldos programados cada 5 min): `APP_SCHEDULING_ENABLED=false` las apaga en
  una instancia concreta. Son seguras con varias instancias (bloqueo asesor / reclamo atómico en SQL).
- **Restaurar**: `POST /api/tenant/backups/{id}/restore` con `{"confirm":"<slug de la institución>"}`; hace antes un respaldo `PRE_RESTORE`. Para
  mover una institución a otra instalación: descargar el paquete (`/download`), registrar la institución en el destino, `POST /backups/uploads`,
  subir con la URL prefirmada, `POST /backups/{id}/complete` y restaurar.
- Los respaldos de seguridad previos y los programados ocupan espacio en el bucket: ajusta `keepLast` en la política de cada institución.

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
