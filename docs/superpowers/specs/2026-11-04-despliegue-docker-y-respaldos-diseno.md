# Docker para programadores, despliegue por `git` y respaldos de la base de datos — diseño

Fecha: 2026-11-04 (revisado el mismo día tras dos decisiones del usuario: **no usar GitHub Actions por ahora** y **eliminar MinIO: el almacenamiento es siempre S3 externo**, también en desarrollo) · Estado: **decisiones aceptadas el 2026-11-04; plan en `docs/superpowers/plans/2026-11-04-docker-dev-despliegue-y-respaldos.md`; implementado el 2026-11-04 en la rama `claude/docker-deployment-planning-65aa72` (Tareas 1-10), sin probar contra el servidor real; ver las enmiendas marcadas «Implementación» en §5.3 y §6** · ADR previsto: [[0096-despliegue-por-imagenes-y-respaldos-automaticos]] · Sustituye como procedimiento de despliegue a los pasos repartidos por `docs/deploy.md` §6.5, §33.2 y §34.4 (esas secciones siguen valiendo para lo específico de cada módulo).

Base de código: `main` tras `03438ea6` (Flyway 39). Infraestructura descrita en `memory/knowledge/infra-produccion.md` y ADR [[0021-produccion-ct103-aulasvirtualescloud]].

> Regla para quien implemente: nada de este documento se ha probado aún. Las cifras de tamaño y tiempo se miden en el CT 103 antes de fijar retenciones y horarios. Todo lo marcado **DECISIÓN DEL USUARIO** se resuelve antes de escribir el plan; todo lo marcado **mi criterio** lo decidió quien escribió este documento y el usuario puede cambiarlo.

## 1. Problema y objetivo

Hoy un programador nuevo necesita JDK 21, Maven, Node 24, pnpm y Docker, tres terminales y el `README` para ver la plataforma funcionando; no hay datos de ejemplo. Desplegar exige diez pasos manuales desde la Mac del operador, sube el código con `tar` (que no borra archivos retirados; dos incidentes) y no deja ninguna imagen anterior a la que volver. El único respaldo de la base de datos es un `pg_dump` manual previo a cada migración, en el mismo disco de 20 GB que la base. No hay respaldo programado, ni copia fuera del servidor, ni prueba de restauración, ni aviso si algo falla.

**Objetivo:**

1. **Probar es un comando.** Cualquier programador clona el repositorio, ejecuta `docker compose up` (o `make up`) y tiene la plataforma completa en `http://localhost:3000` con una institución de ejemplo, **sin instalar JDK ni Node**. Quien desarrolla activamente levanta solo la infraestructura en Docker y corre backend o frontend en su máquina con recarga.
2. **`git` es el canal.** Los cambios se suben al repositorio; otro programador hace `pull` y levanta lo mismo; el servidor de producción es un «puller» más: `deploy.sh <etiqueta>` hace `git checkout` de esa etiqueta y reconstruye. Reversible con `rollback.sh`.
3. **La base de datos se respalda sola**, cada día, fuera del servidor y cifrada, con prueba de restauración periódica; y el operador se entera cuando algo falla.

**No objetivos** (seguimientos, §10): CI/CD (GitHub Actions, registro de imágenes): el usuario lo deja para después; el diseño no lo impide. Kubernetes; alta disponibilidad; Cloud Run (sigue documentado en `docs/deploy.md` §2); observabilidad completa.

**Anti-objetivos** (sería un fracaso aunque funcione): que probar el proyecto exija instalar algo más que Docker y `git`; que vuelva a instalarse MinIO (ni en desarrollo ni en producción: decisión del usuario, 2026-11-04); que el despliegue siga dependiendo de subir archivos con `tar`; que un secreto (`.env`, `SETTINGS_MASTER_KEY`, clave JWT) acabe en el repositorio, en un log o en un chat; que el respaldo viva solo en el disco de la base; que un entorno de desarrollo tenga credenciales reales de producción (R2, PayPal, RealtimeKit).

## 2. Estado actual (diagnóstico, 2026-11-04)

### 2.1 Desarrollo local hoy

- `infra/docker-compose.dev.yml` levanta **solo** Postgres 17 y MinIO (con bucket y política). Backend y frontend corren en la máquina: `./mvnw spring-boot:run` (perfil `dev`) y `pnpm dev`. Requisitos: Docker, JDK 21, Node 24 (`nvm`), pnpm (`corepack`).
- El perfil `dev` del backend (`application-dev.yml`) **fija** `localhost:9000` como endpoint de MinIO con credenciales `minio`/`minio12345`, y `localhost` como dominio base: funciona en la máquina, no dentro de un contenedor.
- **MinIO solo vive en desarrollo y en el compose de servidor único que no se usa.** Producción usa R2 desde el 2026-10-07. Los tests de integración del backend **no** lo necesitan (`AbstractIntegrationTest`: «el almacenamiento es externo (R2/S3): los tests no levantan ningún S3», `InMemoryObjectStorage`). Sí lo usaban tres pruebas E2E del frontend que suben archivos (`material-flows`, `material-video-s3`, `site-home`) a través de `E2E_STORAGE_ORIGINS` (`http://localhost:9000` por defecto). Inventario completo en §4.5.
- Hosts de desarrollo: `http://localhost:3000` (plataforma) y `http://<slug>.localhost:3000` (institución); el navegador resuelve `*.localhost` a `127.0.0.1` sin configurar nada.
- **No hay datos de ejemplo:** cada programador registra una institución a mano en `/register`. Los `infra/smoke-*.sh` ya saben registrar una institución y entrar.
- Pruebas: backend `./mvnw verify` (Testcontainers: necesita Docker en la máquina; ~3 000 tests); frontend `pnpm test` (Vitest), `pnpm e2e` (Playwright), `pnpm build` con presupuesto de bundle. **Nadie las ejecuta salvo que se acuerde**: no hay CI ni hook.
- Sin `Makefile` ni script de ayuda; cada comando vive en un `README` distinto (`README.md`, `backend/README.md`, `frontend/README.md`).

### 2.2 Topología de producción

| Pieza | Dónde | Cómo se despliega hoy |
|---|---|---|
| Backend API `app` ×2 y portal `platform-app` ×1 (mismo jar, Spring Boot) | CT 103 del Proxmox Hetzner, Docker Compose `infra/docker-compose.api.yml` | `tar` del código fuente por SSH al CT y `docker compose up -d --build` (compila con Maven en el servidor, varios minutos) |
| PostgreSQL 17 | Mismo compose, volumen `pgdata` | — |
| Caddy (TLS HTTP-01 para `api.` y `admin-api.`) | Mismo compose | Bind mount del `Caddyfile.api`; requiere `--force-recreate` al cambiarlo |
| Frontend público y portal admin (Next.js 16 + OpenNext) | Cloudflare Workers `aulasvirtuales-frontend` y `aulasvirtuales-admin` | `pnpm cf:build` + `wrangler deploy` desde la Mac (Node 24, `CLOUDFLARE_ACCOUNT_ID`) |
| Entrega de vídeo S3 | Worker `aulasvirtuales-media` (`media-worker/`) | `wrangler deploy` desde la Mac |
| Archivos y vídeos | Cloudflare R2 `aulasvirtualescloud` (+ bandeja `aulasvirtuales-rtk-inbox`) | Configurado desde el portal; credenciales cifradas en `platform_setting` |
| Servicios externos | Servicio de vídeo Kiwikoders, RealtimeKit, PayPal, Cloudflare Email, proveedores de IA, Cloudflare Access | Configuración en el portal superadmin |

El compose `infra/docker-compose.prod.yml` (servidor único con frontend y MinIO) **no es el que corre en producción**; existe como alternativa y ya diverge del `api.yml`. No hay carpeta `.github/`: **no existe CI/CD**. `APP_VERSION` siempre es `latest`: no hay imagen etiquetada anterior a la que volver.

### 2.3 Cómo se despliega una versión hoy (reconstruido de `docs/deploy.md` §6.5, §33.2, §34.4 y de `memory/knowledge/aprendizajes.md`)

1. `pg_dump -Fc` manual a `/root/backups/pre-vNN-<fecha>.dump` **dentro del CT**.
2. Ensayar la migración sobre una copia (`createdb` + `pg_restore` + `psql -f VNN.sql` + comprobaciones + `dropdb`).
3. Subir código: `COPYFILE_DISABLE=1 tar czf - backend infra/... | ssh root@94.130.223.29 'pct exec 103 -- tar xzf - -C /opt/aulasvirtuales'`. **`tar` no borra archivos retirados**: dos incidentes (bean duplicado `LoggingEmailSender`, 502 de 3 min el 2026-10-12; `ArtifactUrlPolicy.java` obsoleto el 2026-11-04). Mitigación actual: vaciar `backend/src` a mano antes.
4. `docker compose ... up -d --build` con `nohup`, esperar con un bucle `pgrep` (que se autodetecta si no se escribe `[c]ompose`), comprobar `docker ps`, `tail /root/deploy.log` y la **fecha** de los logs.
5. En la Mac: `nvm use 24`, `pnpm build`, `pnpm cf:build`, `CLOUDFLARE_ACCOUNT_ID=… pnpm cf:deploy:public` y `…:admin`.
6. Humo: `infra/smoke-*.sh` y comprobaciones por el BFF del tenant `testing`.
7. Configuración en el portal (claves, webhooks) e interruptores por institución.

Tiempo: 30 a 60 minutos de atención del operador. Riesgos: desincronización entre `main` y lo subido; ningún punto de retorno salvo recompilar la versión anterior; compilación en producción (CPU, disco de 20 GB, red de Maven Central).

### 2.4 Respaldos y recuperación hoy

- **Base de datos:** solo los `pg_dump` manuales previos a migraciones, en `/root/backups` del CT (mismo disco; sin cifrado; sin retención definida). Ninguno programado. Ninguna copia fuera del CT. **Nunca se ha hecho una restauración completa** (solo a copias de ensayo, que sí funcionan: aprendizaje del 2026-10-10).
- **El CT 103 no está en los jobs `vzdump`** del host Proxmox (sí otros CT, al Storage Box `u612059` sábados y domingos). Pendiente en el backlog desde el 2026-10-07.
- **Secretos:** `/opt/aulasvirtuales/infra/.env` (600, root) contiene la clave JWT, `PROXY_TOKEN`, `ADMIN_PROXY_TOKEN`, contraseñas de BD y **`SETTINGS_MASTER_KEY`**, de la que **no hay copia fuera del servidor**. Sin esa clave los secretos cifrados de `platform_setting` (R2, RealtimeKit, servicio de vídeo, IA, correo, PayPal) son irrecuperables.
- **Certificados Caddy:** volumen `caddy_data`; se reemiten si se pierden.
- **Objetos en R2:** sin versionado ni segunda copia. Los **respaldos por institución** ([[0024-respaldo-nativo-institucion]]) son objetos del **mismo** bucket: protegen frente a errores de la institución, no frente a la pérdida del bucket o de la cuenta.
- **Workers y configuración de Cloudflare:** reproducibles desde el repositorio salvo los secretos (`wrangler secret put`) y lo creado en el panel (DNS, rutas sin Worker, Access, regla WAF, buckets, tokens), documentado en `infra-produccion.md` y `docs/deploy.md` §6.

### 2.5 Otras deudas operativas detectadas

- Disco raíz del CT de **20 GB** para dos JVM, Postgres, imágenes y capas de compilación.
- `runc` fijado a mano en 1.1.15 (`apt-mark hold`) porque 1.3.x no arranca en este kernel.
- Tareas programadas (`@Scheduled`) **corren en cada réplica sin candado distribuido** (backlog: ShedLock).
- Sin límite de tamaño de logs de Docker (`json-file` sin tope).
- Sin alertas: nadie se entera si `app` cae, si el disco se llena o si un respaldo falla.
- `docs/deploy.md` tiene 2 420 líneas y 34 secciones por módulo; el procedimiento genérico está disperso.
- No hay entorno de **staging**; las pruebas se hacen en la institución `testing` **de producción**.

## 3. Principios del diseño

1. **Solo Docker y `git` para probar.** Todo lo que un programador necesita está en el repositorio y se levanta con Compose. El mismo compose, con otro `.env`, es el de producción.
2. **`git` es el canal de distribución.** Nadie copia archivos a mano: ni entre programadores ni al servidor. Lo que corre en producción es una **etiqueta** del repositorio, siempre identificable.
3. **Un comando para desplegar, otro para volver.** Lo que un humano hacía a mano y podía olvidar (respaldo previo, espera de salud, humo) lo hace el script.
4. **El respaldo es automático, está fuera y se prueba.**
5. **Mínimo de piezas.** Docker Compose, scripts de shell, un `Makefile` fino, `pg_dump`, `rclone`, `age`. Nada que exija operar un servicio más (MinIO era uno); CI y registro de imágenes quedan como seguimiento.
6. **Secretos fuera del repositorio y con copia fuera del servidor.** Desarrollo usa valores ficticios versionados en `.env.example`; la única credencial real que un programador puede necesitar es la del bucket S3 de desarrollo, y llega por el gestor de contraseñas, nunca por `git`.
7. **Almacenamiento siempre S3 externo.** Ningún entorno levanta un S3 propio (decisión del usuario, 2026-11-04). Sin credenciales, la plataforma arranca «sin almacenamiento configurado» y lo dice.

## 4. Entorno de los programadores

### 4.1 Un compose, dos modos

`infra/compose.dev.yml` (evolución del actual `docker-compose.dev.yml`) con **perfiles** de Compose:

- **Modo completo** (`docker compose --profile full up`, o `make up`): `postgres`, **`backend`** (construido con `backend/Dockerfile`) y **`frontend`** (construido con `frontend/Dockerfile`, `next build` + `next start`). Para probar, revisar un *pull request*, demostrar, o para QA. Sin JDK ni Node en la máquina. Primer arranque: 5–10 min de compilación (Maven y pnpm con caché de BuildKit); siguientes, lo que tarde en reconstruirse lo que cambió.
- **Modo híbrido** (`docker compose up`, sin perfil, o `make infra`): solo `postgres`; backend y frontend se corren en la máquina con recarga (`./mvnw spring-boot:run`, `pnpm dev`). Para quien desarrolla a diario.

Los dos modos comparten la base de datos (mismo volumen), así que se puede pasar de uno a otro sin perder datos. **No hay MinIO ni ningún otro S3 local** (§4.5).

**Red y nombres (lo que hace que el modo completo funcione):**

- El navegador habla con `http://localhost:3000` y `http://<slug>.localhost:3000` (frontend). El frontend llama al backend por la red interna (`API_BASE_URL=http://backend:8080`) con `BFF_PROXY_TOKEN=dev-proxy-token` (valor ficticio ya usado por el perfil `dev`).
- Backend con `SPRING_PROFILES_ACTIVE=dev` dentro del contenedor (el `Dockerfile` fija `prod` por defecto; el compose lo sobrescribe). El perfil `dev` ya tiene límites de tasa holgados, correo en log y `localhost` como dominio base.
- Puertos publicados: 3000 (frontend), 8080 (backend, para Swagger y las pruebas de API) y 5432. Si alguno está ocupado, variables `*_PORT` en `.env`.

**Almacenamiento en desarrollo: S3 externo o ninguno.** Por defecto la plataforma arranca **sin almacenamiento configurado** (`S3_ENDPOINT` vacío): todo funciona salvo subir o ver archivos, que responden `STORAGE_NOT_CONFIGURED`, exactamente como hoy en producción antes de configurar R2 en el portal. Quien necesite archivos (material, logos, vídeo S3) apunta su entorno a un **bucket R2 de desarrollo** `aulasvirtuales-dev` (cuenta de Cloudflare del proyecto, dominio público propio, CORS para `http://localhost:3000` y `http://*.localhost:3000`), con credenciales que **se reparten fuera del repositorio** (gestor de contraseñas del equipo) y van en el `.env` local (`S3_*`) o se pegan en la consola del portal (`/console/settings/storage`, que en desarrollo sirve el mismo proceso). `STORAGE_ORIGINS` del frontend recibe el endpoint R2 y el dominio público del bucket. Un bucket por programador o uno compartido con prefijo por persona: **DECISIÓN DEL USUARIO** (§9, D9). **POR VERIFICAR:** que la regla CORS de R2 acepte el comodín `http://*.localhost:3000` (`BucketCorsPreparer` ya escribe `https://*.<base>` para producción; si R2 no admite comodines con puerto, se listan los `<slug>.localhost:3000` que cada programador use).

**Datos de ejemplo** (`make seed`, script `infra/dev/seed.sh`): usa la API pública igual que `infra/smoke.sh` para crear la institución `demo` (`http://demo.localhost:3000`), un administrador, un docente, dos estudiantes, un curso con una sección y un ítem, y un evento de calendario. Idempotente (si `demo` existe, no hace nada). Credenciales ficticias impresas al final y documentadas en `infra/README.md`. **mi criterio:** por API y no por SQL, porque así respeta RLS, Flyway y las reglas de negocio, y sobrevive a los cambios de esquema.

**Reinicio limpio:** `make reset` = `docker compose --profile full down -v` (borra la base) y `make up`. Los objetos del bucket de desarrollo no se tocan (quedan huérfanos; el bucket `aulasvirtuales-dev` lleva una regla de ciclo de vida de 30 días que los limpia).

### 4.5 Eliminación de MinIO — **EJECUTADA el 2026-11-04** (sin commitear)

Hecho en esta rama a petición del usuario («eliminar MinIO de una vez»). `grep -rniw minio` fuera de `memory/` y de los specs/planes históricos de `docs/superpowers/` devuelve cero líneas; `docker-compose.dev.yml` ya solo define `postgres`; pruebas tocadas del backend en verde (`S3ClientsTest`, `S3ObjectStorageTest`, `SettingRegistryTest`, `ApplicationYmlBindingTest`) y 951 pruebas de Vitest de `src/lib/site` y `src/components/ui` en verde. **Quedan:** `.env.example` conserva variables solo del frontend que servía el compose retirado (`STORAGE_ORIGINS`, `MEDIA_CDN_ORIGINS`, `VIDEO_SERVICE_ORIGINS`, `REALTIMEKIT_ORIGINS`; los Workers las toman de `wrangler.jsonc`) y deben limpiarse en el plan; `docs/deploy.md` §3 «Docker Compose (servidor único)» y menciones sueltas a `docker-compose.prod.yml` siguen como históricas (§1 lo avisa). Decisión del usuario (2026-11-04): el almacenamiento es **siempre S3 externo**; MinIO no se instala en ningún entorno y desaparece del repositorio. Inventario de lo que hay que tocar (hecho con `grep -rniw minio`; ojo: `grep -i minio` sin `-w` da cientos de falsos positivos por «do**minio**» y «subdo**minio**»):

| Dónde | Qué | Acción |
|---|---|---|
| `infra/docker-compose.dev.yml` | servicios `minio`, `minio-init`, volumen `miniodata`, puertos 9000/9001 | quitar (queda `postgres`; evoluciona a `compose.dev.yml`, §4.1) |
| `infra/docker-compose.prod.yml` | servicios `minio`, `minio-init`, alias `s3.<dominio>`, `S3_*` obligatorias | **retirar el archivo** (D5 queda resuelto: era la razón de ser de la topología de servidor único) |
| `infra/caddy/Caddyfile` | bloque `s3.<dominio>` → `reverse_proxy minio:9000` | retirar con el compose anterior (`Caddyfile.api` no lo tiene) |
| `infra/caddy/Dockerfile` | imagen de Caddy con módulo DNS de Cloudflare, solo para el servidor único | retirar con el compose anterior |
| `infra/.env.example` | sección «S3 (MinIO detrás de Caddy)», `S3_ACCESS_KEY=minio`, comentarios sobre la contraseña root | reescribir: `S3_*` vacías por defecto («sin configurar; se rellena en el portal o aquí con un bucket externo») |
| `backend/src/main/resources/application-dev.yml` | `storage.endpoint: http://localhost:9000`, `access-key: minio`, `secret-key: minio12345`, `public-base-url` | pasar a `${S3_ENDPOINT:}`, `${S3_ACCESS_KEY:}`, `${S3_SECRET_KEY:}`, `${S3_PUBLIC_BASE_URL:}` (vacío = sin configurar) |
| `backend/src/main/java/.../storage/internal/S3Clients.java:98` | comentario «interoperabilidad MinIO/R2/GCS» | comentario → «R2/S3/GCS» |
| `backend/src/test/java/.../S3ClientsTest.java` | literales `"minio"`, `"minio12345"`, `localhost:9000` como credenciales de prueba | literales neutros (`"test-key"`, `https://example.invalid`); sin cambio de comportamiento |
| `backend/src/test/java/.../support/InMemoryObjectStorage.java` | dos comentarios que mencionan MinIO | reescribir comentarios |
| `frontend/.env.example`, `frontend/src/lib/env.ts`, `frontend/src/lib/site/safe-url.ts`, `frontend/src/components/ui/native-video.tsx` | `STORAGE_ORIGINS=http://localhost:9000` y comentarios «S3/MinIO», «MinIO sirve por http» | `STORAGE_ORIGINS=` vacío por defecto; comentarios → «S3 externo (R2) de desarrollo». **Mantener** la excepción de `safe-url.ts` que admite `http://localhost` y `*.localhost` (sirve para un emulador futuro y para el propio frontend); solo cambia el texto |
| `frontend/playwright.config.ts`, `frontend/e2e/material-video-s3.spec.ts` | `E2E_STORAGE_ORIGINS ?? 'http://localhost:9000'` | sin valor por defecto; las tres pruebas E2E que suben archivos (`material-flows` «the teacher builds the content…», `material-video-s3` y la subida de imagen de `site-home`) se **saltan** (`test.skip` con `hasStorage` de `e2e/fixtures.ts`) si `E2E_STORAGE_ORIGINS` no está definida, y corren contra el bucket de desarrollo cuando lo está |
| `README.md`, `frontend/README.md`, `backend/README.md` | «Postgres y MinIO», «sube archivos al MinIO de infra/…» | reescribir con §4.1 y el bucket de desarrollo |
| `docs/deploy.md` (§0.5, §1, §2 b/c, §3 y 9 menciones más), 13 specs y planes anteriores en `docs/superpowers/` | descripciones de la topología con MinIO | `docs/deploy.md`: reescribir §0–§3 (ya previsto en §7); specs y planes anteriores **no se editan** (son históricos; una nota al inicio de `docs/deploy.md` lo aclara) |
| `media-worker/README.md`, `media-worker/wrangler.jsonc`, `frontend/wrangler.admin.jsonc`, `docs/integration/video-service/videos.md`, `PRODUCT.md` | menciones de paso | revisar una a una (`grep -rniw minio`); la mayoría son «S3/MinIO/R2» en una lista |
| `memory/` | ADR [[0017-almacenamiento-s3]] y notas que nombran MinIO como opción | ADR 0096 registra la decisión; no se reescribe la historia |

Comprobación final del plan: `grep -rniw minio --exclude-dir=node_modules --exclude-dir=target --exclude-dir=.git --exclude-dir=memory --exclude-dir=docs .` debe devolver **cero** líneas, y `docker compose --profile full config` no debe nombrar ninguna imagen `minio`.

### 4.2 Pruebas

- `make test` = `./mvnw verify` en `backend/` y `pnpm test` en `frontend/`. Requiere Docker (Testcontainers) **y** JDK/Node en la máquina: es el modo híbrido. Para quien no los tiene, `make test-docker` ejecuta las mismas suites **dentro** de contenedores (`eclipse-temurin:21-jdk` y `node:24`) con el socket de Docker montado para Testcontainers; más lento, pero sin instalar nada. **mi criterio:** ofrecer los dos; el segundo es también lo que un CI haría el día que se añada.
- `make check` = `test` + `pnpm lint` + `pnpm typecheck` + `pnpm build` (presupuesto de bundle). Es la **puerta antes de un pull request**: el `CONTRIBUTING.md` lo pide y la plantilla de PR tiene la casilla «`make check` en verde». Sin CI la disciplina es humana; se compensa con que el comando sea uno solo. Alternativa que se descarta por ahora: hook de `pre-push` (castiga cada `push` con 15 min de suite).

### 4.3 Flujo con `git`

- `main` siempre desplegable; ramas `feat/*`, `fix/*`; *pull request* a `main`; fusión `--no-ff` como hasta ahora.
- Lo que va a producción se marca con una **etiqueta anotada** `vX.Y.Z` sobre `main` (`git tag -a v1.4.0 -m "…"` + `git push --tags`). `X` sube cuando hay una migración `breaking` (§5.3).
- Un `CHANGELOG.md` corto, una línea por módulo que entra en la etiqueta, apuntando a su sección de `docs/deploy.md`.
- **Secretos:** `.env.example` versionado con valores ficticios de desarrollo; `.env` en `.gitignore` (ya lo está). Un programador **nunca** necesita una credencial real para trabajar: los proveedores externos se dejan sin configurar (el portal lo tolera: `STORAGE_NOT_CONFIGURED`, `MEETINGS_NOT_CONFIGURED`, correo en log) o se apuntan a sus modos de prueba con cuentas propias.

### 4.4 `Makefile` y documentación

`Makefile` en la raíz, fino (cada receta es una línea de `docker compose` o `pnpm`/`mvnw`, para que quien no tenga `make` pueda copiarla): `up`, `infra`, `down`, `reset`, `logs`, `seed`, `test`, `test-docker`, `check`, `deploy-workers` (§5.4) y `ps`. Windows: Git Bash o WSL, o los comandos de `docker compose` directos, que también se documentan.

`infra/README.md` (nuevo, corto) reemplaza al «Arranque rápido» del `README.md` raíz: cinco líneas para empezar, los dos modos, los puertos, el seed y sus credenciales, cómo correr las pruebas, y un enlace al procedimiento de producción (§5). `backend/README.md` y `frontend/README.md` conservan lo específico.

## 5. Despliegue a producción

### 5.1 El servidor es un «puller»

- El CT 103 tiene un **clon del repositorio** en `/opt/aulasvirtuales` con una **deploy key de GitHub de solo lectura** (una clave SSH por servidor, sin permiso de escritura). El `.env` vive **fuera del clon** (`/opt/aulasvirtuales-env/.env`, 600, root) y se pasa con `--env-file`.
- `deploy.sh <etiqueta>` hace `git fetch --tags` y `git checkout -f <etiqueta>`: compose, `Caddyfile.api`, `infra/postgres/init-prod`, `infra/bin/*` y los `smoke-*.sh` son **exactamente** los de la etiqueta, y los archivos retirados desaparecen (lo que `tar` no hacía). Se acaba la deriva entre `main` y lo subido.
- **La imagen se construye en el servidor**, como hoy, con `docker compose build` y caché de BuildKit; el resultado se etiqueta `aulasvirtuales/backend:<etiqueta>` (además de `latest`). **Aceptado como deuda** (anti-objetivo en la primera versión de este documento, relajado al dejar la CI para después): se mitiga ampliando el disco (§7), conservando las tres últimas imágenes y, si el servidor sufre al compilar, con la alternativa de construir en la máquina del operador y copiar la imagen (`docker save | ssh … docker load`), que `deploy.sh --image <archivo>` admite. El día que exista CI, `deploy.sh` cambia `build` por `pull` y nada más.

### 5.2 Compose de producción

- `infra/compose.prod.yml` (evolución de `docker-compose.api.yml`): `image: aulasvirtuales/backend:${APP_VERSION}` con `APP_VERSION` **obligatoria** (`:?`), sin `latest` por defecto; `build: ../backend` se conserva (el servidor construye). Se **quita `deploy.replicas`** de `app`: el número de réplicas lo fija `deploy.sh` con `--scale app=${APP_REPLICAS}` (mezclar `deploy.replicas` con `--scale` deja estados inconsistentes). **mi criterio.**
- Servicios: `caddy`, `app` ×N, `platform-app`, `postgres` y el nuevo `db-backup` (§6). `logging: { driver: json-file, options: { max-size: 50m, max-file: "5" } }` en todos.
- `docker-compose.prod.yml` (servidor único con frontend y MinIO) **se retira** junto con `infra/caddy/Caddyfile` y `infra/caddy/Dockerfile` (D5, resuelto por la eliminación de MinIO, §4.5). La única topología soportada es Cloudflare (Workers + R2) + CT con `compose.prod.yml`; `docs/deploy.md` §1 lo dice y §2 (Cloud Run) se conserva como alternativa documentada.
- `Caddyfile.api` sigue como bind mount; `deploy.sh` guarda su `sha256sum` y hace `up -d --force-recreate caddy` cuando cambió. **mi criterio.**

### 5.3 Scripts (`infra/bin/`, versionados; en el CT están en el propio clon)

`deploy.sh <etiqueta>`:

1. `git fetch --tags`, comprueba que la etiqueta existe, guarda `APP_VERSION` actual como `PREVIOUS_VERSION` en `/opt/aulasvirtuales-env/.previous`, `git checkout -f <etiqueta>`.
2. **Respaldo previo automático** (`backup.sh pre-deploy-<etiqueta>`, §6): sin respaldo correcto no sigue.
3. Lista las migraciones nuevas (`V*.sql` del árbol frente a `flyway_schema_history`) y pide confirmación explícita si alguna es **`breaking`**. **Convención nueva, obligatoria desde V40:** la primera línea de cada migración es `-- compat: additive` o `-- compat: breaking` (`breaking` = un backend N-1 no arranca o falla contra el esquema N). Un test del backend (`MigrationHeaderTest`, corre en `make check`) falla si una migración nueva no la lleva; las 39 existentes se clasifican una vez a partir de `docs/deploy.md` (hoy: V13, V28/V29 y V37 son `breaking`; el resto, `additive`). Para las `additive` esto sustituye al ensayo manual sobre una copia; para las `breaking`, el ensayo sigue siendo un paso del runbook del módulo. **mi criterio.**
4. `docker compose build` (o `docker load` con `--image`), etiqueta la imagen con la versión, escribe `APP_VERSION=<etiqueta>` en el `.env`.
5. `up -d --no-deps --scale app=1 app` (una réplica aplica Flyway; preferencia para leer un solo log, no requisito: Flyway tiene su propio candado), espera `readiness`; después `up -d --scale app=${APP_REPLICAS}` completo (resto de réplicas y `platform-app`) y espera a que todo esté `healthy` con tope de tiempo.
6. Humo sin sesión (`infra/smoke.sh` y las comprobaciones 200/302/400 que hoy se hacen a mano) y resumen: versión anterior, nueva, Flyway antes y después, estado de contenedores, fecha y hora.
   > **Implementación:** el humo de `deploy.sh` es **de solo lectura** (readiness de `app` y `platform-app`, `jwks.json` y la readiness pública por Caddy); **no** ejecuta `infra/smoke.sh`, que registra una institución `smoke-<epoch>` y dejaría datos de prueba en producción. El humo por módulo lo lanza el operador.
7. Si algo falla antes del paso 5, no toca nada. Si falla en 5 o 6, **se detiene y muestra el comando de vuelta atrás**; no revierte solo (una migración aplicada no se deshace sola).

`rollback.sh [etiqueta]`: vuelve a `PREVIOUS_VERSION` (o la indicada) con la imagen local ya etiquetada (sin reconstruir) y `git checkout -f` de esa etiqueta para que `infra/` acompañe. **Se niega** si alguna migración aplicada desde esa versión es `breaking` y remite a `restore.sh`.

> **Implementación:** `rollback.sh` no lee el manifest de un respaldo (el de `pre-deploy-<destino>` registra el esquema *antes* de aquel despliegue, no el que necesita el destino): decide con el **árbol de la etiqueta destino** (su migración más alta) frente a las migraciones de la versión actual por encima de ella que ya estén aplicadas y sean `breaking`, sin cabecera o de número no entero. Necesita ambas etiquetas en el clon local (`git fetch --tags`) y no usa la red. Las migraciones de número no entero (`V41_1__x.sql`) o en subcarpetas no están soportadas y cuentan siempre como `breaking`. Un solo despliegue a la vez (bloqueo `/var/lock/aulasvirtuales-deploy.lock`) y se ejecuta dentro de `tmux`.

`status.sh`: versiones (`.env`, imágenes en ejecución, `git describe`, Flyway), salud de contenedores, disco (`df`, `docker system df`), último respaldo correcto y su edad, `runc --version`.

`restore.sh <archivo>`: restauración completa (§6.4). Pide confirmación escribiendo el nombre de la base.

**Desde la máquina del operador**, un solo comando: `ssh root@94.130.223.29 'pct exec 103 -- /opt/aulasvirtuales/infra/bin/deploy.sh v1.4.0'`. El despliegue lo **dispara una persona**; nada externo tiene acceso al host Proxmox (decisión del usuario, 2026-11-04, al descartar la CI por ahora).

**Transición:** la imagen actual es `aulasvirtuales/backend:latest` construida en el CT. El primer `deploy.sh` reemplaza el directorio `/opt/aulasvirtuales` (hoy copia por `tar`) por el clon, mueve el `.env` fuera y recrea `app` y `platform-app` uno a uno: **corte de unos segundos por réplica**, aceptable en horario de poco uso. Se hace con una etiqueta **sin migración** para probar solo la mecánica. **mi criterio.**

> [!note] Implementación (corrige lo anterior)
> El corte real es mayor: (1) `--scale app=1` retira la segunda réplica al instante, así que la **API está caída durante todo el canario** (≈ 1 a 2 minutos de arranque de la JVM), no unos segundos; (2) `compose.prod.yml` añade `logging:` a todos los servicios, de modo que el **primer despliegue recrea también `postgres` y `caddy`** (reinicio breve de la base; los datos y certificados persisten en sus volúmenes) y Caddy una segunda vez al no haber `sha256` guardado. Debe hacerse fuera de horario y sin interrumpir el script. Además, `APP_VERSION=latest` no es una etiqueta git: `deploy.sh` no la guarda en `.previous` y la vuelta atrás del primer despliegue es manual (`docs/deploy.md` §6.12, paso 5).

### 5.4 Workers de Cloudflare

Desde la máquina del operador, `make deploy-workers` (receta que fija Node 24 vía `nvm`, `CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83`, `pnpm build`, `pnpm cf:build`, `pnpm cf:deploy:public`, `pnpm cf:deploy:admin` y, con `WORKERS=media`, el Worker de media). Los secretos de los Workers ya viven en Cloudflare y no se tocan. El orden «backend primero, Workers después» se mantiene y la receta lo imprime antes de empezar. Sin CI, es la vía (decisión del usuario, 2026-11-04).

## 6. Diseño de los respaldos

### 6.1 Qué se respalda y dónde

| Qué | Cómo | Frecuencia | Destino | Retención |
|---|---|---|---|---|
| Base `aulas` completa | `pg_dump -Fc` desde un contenedor `db-backup` (imagen `postgres:17`, misma versión que la base, por la red de Compose, con el rol `aulas`, que en la imagen oficial es el **superusuario** `POSTGRES_USER`; contraseña `DB_MIGRATION_PASSWORD` del mismo `.env`) | **cada 6 h** (medir tamaño; hoy son MB) | 1) `/var/backups/aulasvirtuales/` en el CT (disco local); 2) **fuera del servidor** cifrado (§6.2) | local: 1 copia hasta ampliar el disco, luego 48 h; remoto 14 diarios + 8 semanales + 6 mensuales (**objetivo; ver la nota «Implementación» bajo la tabla**) |
| Respaldo previo a despliegue | el mismo `backup.sh` con nombre `pre-deploy-<etiqueta>` | en cada `deploy.sh` | los dos | hasta el siguiente despliegue correcto + 30 días |
| Secretos: `.env` y la deploy key (`/opt/aulasvirtuales-env/deploy_key`; `Caddyfile.api` va en el repositorio) | `secrets-<fecha>.tar` **cifrado con `age` solo a la clave del usuario** (clave pública en el servidor; la privada **solo** en el gestor de contraseñas del usuario) | cuando cambian y con cada respaldo diario | remoto | 6 meses |
| Globales de Postgres (roles `aulas`, `aulas_app`) | `pg_dumpall --globals-only` (**no implementado**; ver la nota «Implementación») | diario | junto al dump | igual que el dump |
| CT 103 completo | `vzdump` modo `suspend` al Storage Box `u612059` (job existente del host; añadir el 103) | **semanal** (fin de semana, 02:00 Ecuador) | Storage Box Hetzner | `keep-last=4` |
| Objetos R2 (`aulasvirtualescloud`) | `rclone sync` R2 → segundo destino, **solo si el usuario lo decide** (§9, D4) | diario, incremental | Storage Box o segundo bucket R2 en otra cuenta | sin borrado durante 30 días (`--backup-dir`) |

> [!note] Implementación (desviaciones respecto de la tabla)
> - **Retención remota por antigüedad, no GFS.** El servidor no borra nada remoto; la retención es la regla de ciclo de vida que crea el operador. Las reglas de R2 son por antigüedad y, como mucho, por prefijo, y los objetos se llaman `<fecha>-<etiqueta>.dump.age`, `<fecha>-<etiqueta>.manifest.json` y `secrets-<fecha>.tar.age`: «14 diarios + 8 semanales + 6 mensuales» es un **objetivo no implementado**, y `pre-deploy-*` no puede tener regla propia (la etiqueta no es prefijo). Lo implementado: borrar a los N días con **N ≥ 35 (el Bucket Lock)** los objetos con prefijo `20` (dumps, manifests, `pre-deploy-*`) y a los 180 días los de prefijo `secrets-` (`infra/bin/README.md`, paso 8). Una retención por tipo exige prefijos por directorio (`scheduled/`, `pre-deploy/`, `secrets/`): pendiente.
> - **`pg_dumpall --globals-only` no se implementó.** Los roles se recrean con `infra/postgres/init-prod/01-app-role.sh` a partir del `.env`, y el dump se restaura con `--no-owner --role=aulas`.

> [!warning] El volcado debe hacerlo un rol con `SUPERUSER` o `BYPASSRLS`
> Casi todas las tablas tienen `FORCE ROW LEVEL SECURITY`: `pg_dump` arranca con `row_security = off` y **falla** si el rol no puede saltarse la RLS; con `--enable-row-security` no fallaría pero volcaría **solo las filas visibles** (ninguna, sin tenant en sesión). Por eso el respaldo usa `aulas` (superusuario del contenedor) y **nunca** `aulas_app`. No se crea un rol de solo lectura para respaldos: tendría que llevar `BYPASSRLS`, que es justo el privilegio que se quiere acotar; `db-backup` vive en la misma red interna que la base y es el único cliente adicional de ese secreto.

`caddy_data` **no** se respalda (los certificados se reemiten). `pgdata` **no** se copia en bruto (inconsistente con Postgres en marcha); el `vzdump` en modo `suspend` sí es consistente y es la última red.

### 6.2 Destino fuera del servidor

**mi criterio, pendiente de D3:** dumps cifrados a un **bucket R2 propio `aulasvirtuales-backups`**, misma cuenta de Cloudflare, con un token R2 **`Object Read & Write` limitado a ese bucket** (R2 no tiene «solo escribir»: sus niveles son *Object Read only*, *Object Read & Write*, *Admin Read only*, *Admin Read & Write*). La protección frente a un CT comprometido la da un **Bucket Lock** del bucket (retención de R2: los objetos no se pueden borrar ni sobrescribir durante, p. ej., 35 días; **POR VERIFICAR** en el panel que la cuenta lo ofrece; si no, segundo bucket en **otra cuenta** de Cloudflare al que el CT solo copia). La **regla de ciclo de vida** del bucket borra lo que supera la retención; el servidor no borra nada remoto. Bucket, *lock*, ciclo de vida y token los crea **el usuario en el panel**, como el resto de recursos de R2.

Por qué R2 y no solo el Storage Box: salida gratuita, `rclone` ya conocido; el Storage Box queda como **segundo destino** vía `vzdump` (proveedor distinto). Alternativa: todo al Storage Box por SFTP con `rclone` (un solo destino; el borrado lo controla el servidor salvo *snapshots* del Storage Box). **DECISIÓN DEL USUARIO** (§9, D3).

Cifrado: `age` con la clave pública del usuario, **antes** de subir. La **clave privada *del usuario* no existe en el servidor**; vive en el gestor de contraseñas **junto con `SETTINGS_MASTER_KEY`**; `restore.sh` la pide por `stdin`.

> [!note] Implementación (2026-11-04): dos destinatarios `age`
> `restore-check.sh` corre sin atender cada domingo y necesita descifrar el último dump, así que «la clave privada no vive en el servidor» no podía cumplirse para él. Resolución: el **dump** se cifra a `AGE_RECIPIENT` (clave del usuario) **y**, si `AGE_RECIPIENT_CHECK` está definido, a una **clave de verificación** cuya mitad privada vive en el servidor (`/etc/aulasvirtuales/age-check.key`, modo 600) y la usa **solo** `restore-check.sh`. El **tar de secretos** (con el `.env` y `SETTINGS_MASTER_KEY`) se cifra **solo** a la clave del usuario. Compromiso: un servidor comprometido puede descifrar los dumps de fuera, pero ya tiene acceso a la base y al token de R2; lo que nunca está en el servidor es la clave privada del usuario ni nada que abra los secretos.

### 6.3 Verificación

- Cada respaldo termina con `pg_restore --list` (archivo no truncado) y escribe `manifest.json` (`file`, `sha256`, `bytes`, `started_at`/`finished_at` ISO-8601 UTC, `app_version`, `git_describe`, `flyway_version`).
- **Prueba de restauración semanal automática** (`restore-check.sh`, domingo de madrugada): restaura el último dump en `aulas_restorecheck`, comprueba `max(version)` de `flyway_schema_history` y recuentos de `tenant`, `course`, `asset`, `event` dentro de un margen, y la borra. Es lo que hoy se hace a mano antes de cada migración, convertido en rutina.
- **Restauración completa manual** al terminar la implementación y después **trimestral**: en un CT desechable (o en local con el compose de desarrollo), levantar con el dump y el `secrets.tar` descifrado y abrir el portal. Se anota fecha y duración (el **RTO** real) en `memory/knowledge/infra-produccion.md`.

### 6.4 Restauración (`restore.sh`)

1. Descarga (o toma del disco) el dump, verifica la suma, descifra.
2. Para `app` y `platform-app`; deja `postgres`.
3. Renombra la base actual a `aulas_old_<fecha>`, crea `aulas` con dueño `aulas`, `pg_restore -j 4`.
   > **Implementación (orden distinto, más seguro):** restaura primero en una base temporal `aulas_restoring` y, solo si sale bien, intercambia los nombres **dentro de una transacción** (`aulas` → `aulas_old_<fecha>`, `aulas_restoring` → `aulas`) con `ALLOW_CONNECTIONS false` durante el cambio; un fallo de descifrado o de `pg_restore` no toca producción. Con fallo en el cambio conserva `aulas_restoring` e imprime los comandos manuales; si lo matan a mitad se reabren las conexiones a mano (`ALTER DATABASE aulas WITH ALLOW_CONNECTIONS true;`). Se recomienda `STOP_SERVICES=1` en una restauración real.
4. Arranca con **la etiqueta que corresponde al dump** (`manifest.json`) y ejecuta el humo.
5. `aulas_old_*` se borra a mano días después.

Objetivos a aceptar (§9, D3): **RPO** hasta 6 h; **RTO** menos de 1 h con el servidor sano, medio día si hay que recrear el CT. RPO de minutos exige archivo continuo de WAL (pgBackRest/`wal-g`): seguimiento (§10).

## 7. Avisos y mantenimiento

- **Latido de los respaldos:** `backup.sh` y `restore-check.sh` avisan a un servicio de latidos (Healthchecks.io, gratuito; alternativa Cloudflare Health Checks) al terminar bien; si no llega en plazo, avisa a los destinatarios de D7.
- **Servicio caído:** comprobación externa cada minuto de `api.…/actuator/health/readiness`, `testing.…/` y `admin.…/` (302).
- **Disco y memoria:** `status.sh` en `cron` diario que avisa si `df /` supera el 75 % o `docker system df` muestra más de 5 GB recuperables; `docker image prune` semanal conservando las **tres últimas** imágenes etiquetadas (son el `rollback` sin reconstruir).
- **Rotación de logs** por el `logging:` del compose.
- **Ampliar el disco del CT 103** a 60 GB (el usuario, desde Proxmox: `pct resize 103 rootfs +40G`, en caliente para `raw` en `dir`): compilar en el servidor y guardar tres imágenes y 48 h de dumps no caben en 20 GB.
- **`runc` fijado** documentado en `infra/README.md` y comprobado en `status.sh`.
- **`SETTINGS_MASTER_KEY` y la clave privada de `age` en el gestor de contraseñas** (acción del usuario, previa a todo).

## 8. Orden de implementación sugerido (para el plan)

1. **Respaldo diario fuera del servidor** (§6.1–6.3) y copia de secretos en el gestor de contraseñas. Arranca sin ampliar el disco (1 copia local). Primer subpaso: medir `pg_database_size('aulas')` y el tiempo de un `pg_dump -Fc`.
2. **CT 103 al `vzdump`** y ampliar el disco (Proxmox, usuario).
3. **Eliminar MinIO** (§4.5) y crear el bucket R2 de desarrollo con su CORS y ciclo de vida (el usuario, en el panel). Cambio pequeño y aislado; puede ir antes que todo lo demás.
4. **Entorno de los programadores** (§4): `compose.dev.yml` con perfiles, perfil `dev` parametrizado por `S3_*`, `seed.sh`, `Makefile`, `infra/README.md`, `CONTRIBUTING.md`. Verificable en cualquier máquina con solo Docker.
5. **Servidor como puller** (§5): clon con deploy key, `compose.prod.yml`, `deploy.sh`/`rollback.sh`/`status.sh`, cabecera `compat:` y `MigrationHeaderTest`; primer despliegue con una etiqueta sin migración.
6. **Latidos y comprobación externa** (§7).
7. `make deploy-workers` (§5.4), documentación (§4.4, §7 de `docs/deploy.md`) y **restauración completa con cronómetro** (§6.3).
8. Seguimientos (§10).

## 9. Decisiones del usuario

**Todas resueltas el 2026-11-04.** D1 el despliegue lo dispara una persona por SSH. D2 los Workers se despliegan desde la máquina del operador con `make deploy-workers`. Sin CI por ahora. D3 (a): dumps cifrados con `age` a un bucket R2 `aulasvirtuales-backups` con Bucket Lock y ciclo de vida, `vzdump` semanal al Storage Box como segunda copia, RPO 6 h, RTO < 1 h. D4 (a): sin copia de los objetos de R2 por ahora (riesgo documentado; revisar con las primeras instituciones de pago). D5: `docker-compose.prod.yml` retirado (MinIO desaparece de todos los entornos, §4.5). D6 (a): sin staging por ahora. D7: destinatario inicial `jparedes@kiwikoders.com`; segundo contacto abierto, no bloquea. D8 (a): `make seed` crea la institución `demo` por API. D9 (a): un bucket R2 compartido `aulasvirtuales-dev` con token limitado y ciclo de vida de 30 días.

El plan introduce cuatro desviaciones menores de esta spec (sin contenedor `db-backup`; cabecera `compat:` solo desde V40; `name: infra` fijado en el compose; D7 inicial): ver la cabecera del plan.

### 9.1 Revisión independiente («builder check», 2026-11-04)

Un revisor que solo leyó la primera versión planteó nueve preguntas. Ocho están resueltas en el texto (compatibilidad de migraciones y cuándo es seguro `rollback.sh`, §5.3; `--scale` frente a `deploy.replicas` y cómo llega `infra/` al CT, §5.1–5.2; permisos reales de los tokens R2 y Bucket Lock, §6.2; rol del volcado con RLS forzada, §6.1; arranque sin ampliar el disco y medición previa, §8; Testcontainers, `libs-repo` versionado, arquitectura `amd64` y corte en la transición, §4.2 y §5.3). La novena es D7. La revisión se hizo antes de retirar la CI; las respuestas siguen valiendo.

## 10. Seguimientos (fuera de este diseño)

- **CI/CD** (GitHub Actions: suites en cada PR, imágenes en GHCR, `deploy.sh` pasa de `build` a `pull`). El diseño lo deja preparado: `make check` y `make test-docker` son lo que el workflow ejecutaría.
- Archivo continuo de WAL (pgBackRest/`wal-g`) para RPO de minutos.
- Recarga en caliente **dentro** de Docker (bind mounts con `spring-boot-devtools` y `next dev`): hoy el modo híbrido lo cubre.
- Candado distribuido para las tareas programadas (ShedLock), ya en el backlog.
- Métricas (`prometheus` del actuator tras JWT) y panel.
- Renovación automática de dependencias con la suite como red.
- Upgrade de Proxmox VE 7.4 (EOL) en el host, ya en la skill del servidor.
