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
3. **Un `EmailSender` real.** `LoggingEmailSender` solo existe fuera de `prod` (vuelca los correos, con enlaces de
   restablecimiento, al log). En `prod` hay que aportar un bean `EmailSender` (SMTP/API); sin él **el contexto no arranca, y es lo
   previsto**: así nunca se envían correos "al log" por error. Hasta que exista, el perfil `prod` no inicia.
4. **El puerto de la app no se publica.** `server.forward-headers-strategy=framework` confía en `X-Forwarded-*` de cualquiera;
   solo es seguro si la app es alcanzable únicamente a través del proxy (Caddy, Cloud Run/Load Balancer). El compose productivo
   no declara `ports` en `app` (ni en `postgres` ni `minio`); no los añadas. En Cloud Run restringe el ingreso
   (`--ingress internal-and-cloud-load-balancing`) si hay Load Balancer delante.
5. **S3 accesible desde los navegadores.** Las URLs prefirmadas incrustan `S3_ENDPOINT`; el navegador sube/baja directamente.
   - En el compose, MinIO se expone solo a través de Caddy en `s3.<dominio-base>` (`reverse_proxy minio:9000`) y
     `S3_ENDPOINT=https://s3.<dominio-base>` (nunca `http://minio:9000`). `S3_PUBLIC_BASE_URL=https://s3.<dominio-base>/<bucket>`.
   - `S3_PUBLIC_BASE_URL` debe ser un **origen distinto** al de la app: los assets públicos (incluido SVG) no deben
     compartir origen con la aplicación. El slug `s3` está reservado para que ninguna institución colisione con ese host.
   - Subidas desde el navegador son cross-origin hacia `s3.<dominio-base>`: MinIO permite CORS por defecto; si lo restringes
     (`MINIO_API_CORS_ALLOW_ORIGIN`), incluye los orígenes de los tenants.
   - La aplicación crea el bucket (si no existe y las credenciales lo permiten) y aplica una política anónima **solo de
     lectura** sobre `t/*/pub/*`; los objetos `prv` solo se sirven con URL prefirmada.
   - **Buckets antiguos:** los buckets de dev/test creados antes de la separación de prefijos `pub/prv` pueden tener una política anónima
     más amplia (p.ej. `mc anonymous set download` sobre todo el bucket). La app no pisa una política existente: elimínala a mano
     (`mc anonymous set none local/aulas`, o `mc anonymous links`/`mc anonymous list` para inspeccionar) y reinicia la app para que
     aplique la acotada.
6. **Documentación de la API:** `/v3/api-docs` y `/swagger-ui.html` están desactivadas en `prod`
   (`SPRINGDOC_ENABLED=false` por defecto). Actívalas solo temporalmente con `SPRINGDOC_ENABLED=true`.

## 1. Servidor único (Docker Compose)

Servicios: `caddy` (único con puertos publicados: 80/443), `app` (N réplicas), `postgres`, `minio`.

1. DNS: `A aulasvirtuales.cloud → IP`, `A *.aulasvirtuales.cloud → IP` (cubre `s3.`). Token de API de Cloudflare con permiso
   `Zone:DNS:Edit` para el wildcard.
2. `cp infra/.env.example infra/.env` y rellena todo lo marcado: `DB_PASSWORD`, `DB_MIGRATION_PASSWORD`,
   `AUTH_JWT_PRIVATE_KEY_PEM`, `INTERNAL_TOKEN` (**obligatorio**, p.ej. `openssl rand -hex 32`), `PLATFORM_ADMIN_*`, `S3_*`,
   `ACME_EMAIL`, `CLOUDFLARE_API_TOKEN`.
   Clave JWT en una línea: `openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 | awk 'NF {sub(/\r/, ""); printf "%s\\n",$0;}'`.
3. `docker compose -f infra/docker-compose.prod.yml --env-file infra/.env up -d --build`.
   - `postgres` crea el rol dueño `aulas` (`POSTGRES_USER`) y, con `infra/postgres/init-prod/01-app-role.sh`, el rol de runtime
     `aulas_app` (`NOSUPERUSER NOBYPASSRLS`, contraseña `DB_PASSWORD`) con `USAGE` sobre `public` y privilegios por defecto sobre
     las tablas/secuencias que cree `aulas`. Ese script **solo corre al crear el volumen**; con un volumen previo crea el rol a mano
     (§2, "Roles").
   - La app corre las migraciones con `aulas` y atiende con `aulas_app`.
4. `./infra/smoke.sh https://aulasvirtuales.cloud` (registra una institución `smoke-<epoch>`; bórrala desde el panel de plataforma).
5. Escalar: `APP_REPLICAS=4 docker compose -f infra/docker-compose.prod.yml --env-file infra/.env up -d --scale app=4`.
   Caddy balancea (`dynamic a`, refresco 5 s) entre todas las réplicas del servicio `app`.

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
  -- como cloudsqlsuperuser (usuario postgres), conectado a la base `postgres`
  CREATE ROLE aulas LOGIN PASSWORD '<migraciones>';
  CREATE DATABASE aulas OWNER aulas;
  CREATE ROLE aulas_app LOGIN PASSWORD '<runtime>' NOSUPERUSER NOBYPASSRLS;
  -- conectado a la base `aulas`
  GRANT USAGE ON SCHEMA public TO aulas_app;
  ALTER DEFAULT PRIVILEGES FOR ROLE aulas IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO aulas_app;
  ALTER DEFAULT PRIVILEGES FOR ROLE aulas IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO aulas_app;
  ```

  `DB_USER/DB_PASSWORD` = `aulas_app`; `DB_MIGRATION_USER/DB_MIGRATION_PASSWORD` = `aulas`. Los privilegios por defecto aplican a lo que
  cree `aulas` (Flyway) después; si ya hay tablas, concede también `GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public` y
  `GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public` a `aulas_app`. Verifica con `SELECT rolsuper, rolbypassrls FROM pg_roles WHERE rolname = 'aulas_app'` (ambos `false`).
- Almacenamiento: bucket GCS con **interoperabilidad S3** (claves HMAC): `S3_ENDPOINT=https://storage.googleapis.com`, `S3_PATH_STYLE=true`,
  `S3_PUBLIC_BASE_URL=https://storage.googleapis.com/<bucket>`; o Cloudflare R2 (`S3_ENDPOINT=https://<account>.r2.cloudflarestorage.com`).
  El endpoint ya es público; recuerda el requisito de origen distinto para `S3_PUBLIC_BASE_URL` y configura CORS del bucket para los orígenes de los tenants.
- Despliegue:

  ```bash
  gcloud run deploy aulas-backend --image ... --region REGION --min-instances 1 --max-instances 20 --concurrency 80 --cpu 2 --memory 1Gi \
    --ingress internal-and-cloud-load-balancing \
    --set-env-vars SPRING_PROFILES_ACTIVE=prod,APP_BASE_DOMAIN=aulasvirtuales.cloud,APP_PLATFORM_HOSTS=aulasvirtuales.cloud,www.aulasvirtuales.cloud \
    --set-secrets AUTH_JWT_PRIVATE_KEY_PEM=jwt-key:latest,DB_PASSWORD=db-app-pass:latest,DB_MIGRATION_PASSWORD=db-mig-pass:latest,S3_SECRET_KEY=s3-secret:latest,INTERNAL_TOKEN=internal-token:latest
  ```

  (más `DB_URL`, `DB_USER=aulas_app`, `DB_MIGRATION_URL`, `DB_MIGRATION_USER=aulas`, `S3_*` y `AUTH_ISSUER` en `--set-env-vars`; la lista con `,` dentro de un valor requiere
  el delimitador alternativo de gcloud, p.ej. `--set-env-vars '^@^K=V@K2=a,b'`). Recuerda el `EmailSender` real (§0.3).
- `INTERNAL_TOKEN`: obligatorio también aquí. Si la verificación de certificados la hace Cloudflare for SaaS o Certificate Manager, el componente que llama a
  `/internal/tls/allow` debe enviar `X-Internal-Token`; no lo expongas sin él.
- Probes: startup/liveness `GET /actuator/health/liveness`, readiness `GET /actuator/health/readiness`.
- Dominios: wildcard `*.aulasvirtuales.cloud` con **Global External HTTPS Load Balancer + Certificate Manager** (autorización DNS) delante del servicio, o Cloudflare
  (proxy) con origen Cloud Run. Dominios propios: Cloudflare for SaaS (custom hostnames) o Certificate Manager por dominio.
- Estado: nada en disco; caches locales con TTL 60 s. Con más de ~5 instancias, mover `RateLimitFilter` y las caches de host/permisos a Redis (Memorystore).

## 3. Variables de entorno

Ver `infra/.env.example`. Obligatorias en producción: `DB_URL`, `DB_USER`, `DB_PASSWORD`, `DB_MIGRATION_URL`, `DB_MIGRATION_USER`, `DB_MIGRATION_PASSWORD`,
`APP_BASE_DOMAIN`, `APP_PLATFORM_HOSTS`, `AUTH_ISSUER`, `AUTH_JWT_PRIVATE_KEY_PEM`, **`INTERNAL_TOKEN`**, `S3_ENDPOINT` (URL pública), `S3_BUCKET`, `S3_ACCESS_KEY`,
`S3_SECRET_KEY`, `S3_PUBLIC_BASE_URL`, `PLATFORM_ADMIN_EMAIL`, `PLATFORM_ADMIN_PASSWORD` (solo primer arranque).
Opcionales: `DB_POOL_SIZE` (8), `SPRINGDOC_ENABLED` (false), `APP_REPLICAS`, `APP_VERSION`. Nunca en producción: `APP_RLS_GUARD=false`.

## 4. Logs y observabilidad

En `prod` los logs salen en JSON por stdout (`logstash-logback-encoder`) con los campos `app` y `tenant` (MDC). Probes: `/actuator/health/liveness`
y `/actuator/health/readiness`; solo `health`, `info` y `prometheus` están expuestos por actuator.
