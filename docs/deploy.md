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
(secreto), `APP_BASE_DOMAIN`, `CLIENT_IP_HEADER`, `COOKIE_SECURE`, `STORAGE_ORIGINS`.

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
Frontend (§3): `BFF_PROXY_TOKEN` (= `PROXY_TOKEN`), `API_BASE_URL`, `APP_BASE_DOMAIN`, `STORAGE_ORIGINS` (= origen S3 que emite el backend).
Opcionales: `DB_POOL_SIZE` (8), `SPRINGDOC_ENABLED` (false), `MAIL_LOG_BODY` (false en prod), `APP_REPLICAS`, `FRONTEND_REPLICAS`, `APP_VERSION`. Nunca en producción: `APP_RLS_GUARD=false`.

## 5. Logs y observabilidad

En `prod` los logs salen en JSON por stdout (`logstash-logback-encoder`) con los campos `app` y `tenant` (MDC). Probes: `/actuator/health/liveness`
y `/actuator/health/readiness`; solo `health` e `info` están expuestos por actuator (`prometheus` no se expone aún: requeriría JWT y Caddy no lo publica).
