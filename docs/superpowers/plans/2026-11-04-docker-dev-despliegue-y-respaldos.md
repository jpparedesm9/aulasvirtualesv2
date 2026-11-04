# Docker para programadores, despliegue por git y respaldos — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Que cualquier programador levante la plataforma con solo Docker y `git`, que producción se despliegue con `deploy.sh <etiqueta>` (y se revierta con `rollback.sh`), y que la base de datos se respalde sola, cifrada y fuera del servidor, con prueba de restauración.

**Architecture:** Scripts de shell versionados en `infra/bin/` (probados con un arnés que levanta un Postgres desechable), un compose de desarrollo con perfil `full` y modo híbrido, un `Makefile` fino y un compose de producción por etiqueta de imagen. El servidor es un «puller»: clon de solo lectura del repositorio y `git checkout -f <etiqueta>`. Sin CI y sin registro de imágenes (se construye en el servidor).

**Tech Stack:** Bash, Docker Compose, PostgreSQL 17 (`pg_dump`/`pg_restore`), `age`, `rclone` (Cloudflare R2), Spring Boot 4 (solo `MigrationHeaderTest`), Make.

**Spec:** `docs/superpowers/specs/2026-11-04-despliegue-docker-y-respaldos-diseno.md` (ADR [[0096-despliegue-por-imagenes-y-respaldos-automaticos]]).

## Desviaciones de la spec (decididas al planificar)

1. **Sin contenedor `db-backup`:** `backup.sh` ejecuta `pg_dump` dentro del contenedor `postgres` con `docker compose exec -T postgres pg_dump -U aulas` (socket local, rol `aulas` = superusuario del contenedor, sin contraseña). Una pieza menos y la misma versión de `pg_dump` que la base.
2. **Cabecera `-- compat:` solo desde V40** y la ausencia cuenta como `breaking` (falla seguro). No se clasifican las 38 migraciones existentes: producción ya está en V39.
3. **El proyecto de Compose se fija con `name: infra`** en `compose.prod.yml`: así el volumen `infra_pgdata` y los nombres `infra-app-1` no cambian al renombrar el archivo.
4. **D7 (avisos):** destinatario inicial `jparedes@kiwikoders.com`; el segundo contacto queda abierto y no bloquea.

## Desviaciones del plan (decididas al implementar, 2026-11-04)

5. **Dos destinatarios `age`.** El dump se cifra a `AGE_RECIPIENT` (clave del usuario, privada solo en el gestor de contraseñas) y, si `AGE_RECIPIENT_CHECK` está definido, también a una clave de verificación cuya mitad privada vive en el servidor (`/etc/aulasvirtuales/age-check.key`, 600) y usa solo `restore-check.sh` (semanal, sin atender). El tar de secretos (con el `.env` y `SETTINGS_MASTER_KEY`) va solo a la clave del usuario. Corrige la restricción «la clave privada de `age` nunca vive en el servidor»: es la clave **del usuario** la que nunca vive ahí. Compromiso: un servidor comprometido puede descifrar los dumps de fuera, pero ya tiene la base y el token de R2.
6. **`restore.sh` restaura en `aulas_restoring` y después intercambia nombres en una sola transacción** (`ALLOW_CONNECTIONS false` durante el cambio), en vez de renombrar primero; un fallo antes del cambio no toca producción.
7. **El humo de `deploy.sh` es de solo lectura** (no ejecuta `infra/smoke.sh`, que registra una institución).
8. **`rollback.sh` decide con el árbol de la etiqueta destino**, no con el manifest de `pre-deploy-<destino>`; necesita ambas etiquetas en el clon (`git fetch --tags`). Las migraciones de número no entero o anidadas no están soportadas y cuentan como `breaking`.
9. **Arnés en contenedor:** `infra/bin/test/in-docker.sh` ejecuta `run.sh` en un alpine desechable (el anfitrión no tiene `age` ni `rclone`); los scripts y las pruebas son portables entre Linux y macOS.
10. **`Makefile`:** el nombre del proyecto de dev se fija (`name: aulasvirtuales-dev`) para no chocar con otros `infra/`; las variables de acotado son `BACKEND_ARGS`/`FRONTEND_ARGS`; `deploy-workers` no ejecuta `pnpm build` (lo hace `cf:build`), el Worker de vídeo usa `pnpm run deploy` y se añade `pnpm install --frozen-lockfile`.

## Global Constraints

- RPO objetivo 6 h (respaldo cada 6 h); RTO < 1 h con el servidor sano.
- `pg_dump -Fc` como rol `aulas` (superusuario): con `FORCE ROW LEVEL SECURITY` un rol sin `BYPASSRLS` vuelca cero filas. Nunca `aulas_app`.
- Cifrado con `age` **antes** de salir del servidor; la clave privada de `age` **del usuario** y una copia de `SETTINGS_MASTER_KEY` viven en el gestor de contraseñas del usuario; la clave privada del usuario nunca está en el servidor ni en el repositorio (`SETTINGS_MASTER_KEY` vive además en el `.env` del servidor). La clave de verificación (`age-check.key`) sí vive en el servidor y solo descifra dumps (ver «Desviaciones del plan», punto 5).
- Bucket R2 `aulasvirtuales-backups` con Bucket Lock de 35 días y ciclo de vida; el servidor no borra nada remoto.
- Retención local: 1 copia hasta ampliar el disco del CT 103 a 60 GB, luego 48 h. Remota: 14 diarios + 8 semanales + 6 mensuales. `pre-deploy-*`: hasta el siguiente despliegue correcto + 30 días. Secretos cifrados: 6 meses.
  **Implementación:** la retención remota es **por antigüedad** (regla de ciclo de vida de R2, N ≥ 35 días = Bucket Lock, prefijo `20` para dumps, manifests y `pre-deploy-*`; prefijo `secrets-` a 180 días): GFS 14/8/6 es un objetivo no implementado y `pre-deploy-*` no tiene regla propia (la etiqueta no es prefijo). `pg_dumpall --globals-only` (spec §6.1) tampoco se implementó: los roles los recrea `infra/postgres/init-prod/01-app-role.sh` desde el `.env` y el dump se restaura con `--no-owner --role=aulas`.
- `manifest.json` por respaldo: `file`, `sha256`, `bytes`, `started_at`, `finished_at` (ISO-8601 UTC), `app_version`, `git_describe`, `flyway_version`.
- Servidor: clon en `/opt/aulasvirtuales` con deploy key de solo lectura; `.env` fuera del clon en `/opt/aulasvirtuales-env/.env` (600, root); imagen `aulasvirtuales/backend:<etiqueta>`; se conservan las tres últimas imágenes.
- Alertas: `df /` > 75 % o más de 5 GB recuperables en `docker system df`; latido y comprobación externa en Healthchecks.io.
- Desarrollo: puertos 3000 (frontend), 8080 (backend) y 5432; `BFF_PROXY_TOKEN=dev-proxy-token`; sin MinIO ni ningún S3 local; sin `S3_*` la plataforma responde `STORAGE_NOT_CONFIGURED` al subir.
- Ningún secreto real en el repositorio; `.env.example` solo con valores ficticios o vacíos.
- Orden de despliegue de módulos sin cambios: backend primero, Workers después.

## Review Focus

1. **Volcado truncado o fallido:** si `pg_dump` falla a mitad, `backup.sh` sale distinto de cero, no sube nada, no envía el latido y no deja un `.dump.age` como si fuera bueno.
2. **Volcado vacío por RLS:** un volcado hecho sin saltarse la RLS «funciona» pero restaura tablas sin filas; la prueba restaura y exige recuentos > 0.
3. **Restauración destructiva:** `restore.sh` sin confirmación exacta del nombre de la base no hace nada, y si la base existe la renombra, nunca la borra.
4. **Migración sin cabecera:** `deploy.sh` la trata como `breaking` (pide confirmación) y `rollback.sh` se niega si hay alguna aplicada desde la versión destino.
5. **Perfil `full` y el anfitrión del backend:** el frontend en contenedor llama a `http://backend:8080`; ese anfitrión no es de plataforma y no debe romper registro ni inicio de sesión.

---

## Fase A — Respaldos (valor inmediato, no depende del resto)

### Task 1: `backup.sh` con arnés de prueba

**Files:**
- Create: `infra/bin/lib/common.sh`, `infra/bin/backup.sh`, `infra/bin/test/run.sh`, `infra/bin/test/fixture.sql`
- Test: `infra/bin/test/run.sh` (arnés)

**Interfaces:**
- Produces `common.sh`: `log <msg>`, `die <msg>` (stderr, exit 1), `pg <cmd...>` (ejecuta `${PG_EXEC}` + `cmd`; `PG_EXEC` por defecto `docker compose -f ${COMPOSE_FILE:-/opt/aulasvirtuales/infra/compose.prod.yml} --env-file ${ENV_FILE:-/opt/aulasvirtuales-env/.env} exec -T postgres`), `ping_hc <url> [fail]` (curl silencioso; no hace nada si la URL está vacía).
- Produces `backup.sh <label>`: env `BACKUP_DIR` (defecto `/var/backups/aulasvirtuales`), `BACKUP_REMOTE` (ej. `r2:aulasvirtuales-backups`; vacío = solo local), `AGE_RECIPIENT` (obligatoria), `SECRETS_FILES` (lista separada por espacios), `KEEP_LOCAL` (defecto 1), `HC_BACKUP_URL`. Escribe `<BACKUP_DIR>/<yyyymmddThhmmssZ>-<label>.dump.age`, su `.manifest.json` y `secrets-<yyyymmdd>.tar.age`; sube los tres con `rclone copyto`; imprime la ruta del dump.

- [ ] **Step 1: Arnés y fixture.** `fixture.sql` crea `flyway_schema_history(version text, success bool)` con versión `39`, las tablas `tenant`, `course`, `asset`, `event` (columnas `id int`, `tenant_id int`) con `ENABLE` y `FORCE ROW LEVEL SECURITY` y política `USING (tenant_id = current_setting('app.tenant', true)::int)`, el rol `aulas_app` `NOSUPERUSER NOBYPASSRLS` con `SELECT`, y 3 filas por tabla. `run.sh` levanta `postgres:17` como `av-bkp-test` (`POSTGRES_USER=aulas`), carga el fixture, exporta `PG_EXEC="docker exec -i av-bkp-test"`, genera una clave con `age-keygen` en un directorio temporal, usa un directorio local como `BACKUP_REMOTE`, y limpia con `trap`. Si faltan `age`, `rclone` o `docker`, imprime cómo instalarlos y sale con 1.
- [ ] **Step 2: Escribir las aserciones de `backup.sh` y ver que fallan.** En `run.sh`: tras `backup.sh test`, existen dump, manifest y secrets en local **y** en el remoto; el manifest tiene los 8 campos y `sha256` coincide con el archivo; `age -d` del dump produce un archivo para el que `pg_restore --list` lista `tenant`, `course`, `asset` y `event`. Ejecutar `bash infra/bin/test/run.sh`; esperado: FAIL porque `backup.sh` no existe.
- [ ] **Step 3: Implementar `common.sh` y `backup.sh`.** Orden: `pg_dump -U aulas -Fc aulas` a un archivo `.tmp` en `BACKUP_DIR`; si el código de salida no es 0 o `pg_restore --list` falla, borrar el `.tmp`, `ping_hc … fail` y `die`; cifrar con `age -r "$AGE_RECIPIENT"`; escribir el manifest (`app_version` de `APP_VERSION` en el `.env`, `git_describe` de `git -C /opt/aulasvirtuales describe --tags --always`, `flyway_version` de `SELECT max(version::int) FROM flyway_schema_history WHERE success`); `tar` de `SECRETS_FILES` cifrado; subir con `rclone copyto`; rotar locales conservando `KEEP_LOCAL` (los `pre-deploy-*` no se rotan aquí); `ping_hc "$HC_BACKUP_URL"`.
- [ ] **Step 4: Aserción de volcado vacío (Review Focus 2).** Añadir a `run.sh`: restaurar el dump descifrado en una base temporal y comprobar `count(*) > 0` en las cuatro tablas; comprobar además que `pg_dump -U aulas_app` produce tablas sin filas o falla (documenta por qué se usa `aulas`).
- [ ] **Step 5: Aserción de fallo (Review Focus 1).** Con `PG_EXEC` apuntando a un contenedor inexistente, `backup.sh` sale ≠ 0, no deja `.dump.age` ni sube nada al remoto.
- [ ] **Step 6: Ejecutar `bash infra/bin/test/run.sh`; esperado: todas las aserciones PASS.**
- [ ] **Step 7: Commit** `feat(infra): backup.sh con arnés de prueba y volcado como superusuario`.

### Task 2: `restore.sh` y `restore-check.sh`

**Files:**
- Create: `infra/bin/restore.sh`, `infra/bin/restore-check.sh`
- Modify: `infra/bin/test/run.sh`

**Interfaces:**
- Consumes: `common.sh` y los archivos que escribe `backup.sh` (Task 1).
- Produces `restore.sh <ruta-o-nombre-remoto> [--yes-database aulas]`: identidad de `age` en `AGE_IDENTITY_FILE` o, si no está definida, leída de stdin a un archivo 0600 temporal que se borra al salir; pide escribir el nombre de la base salvo `--yes-database aulas`. Deja `aulas_old_<yyyymmdd>` si existía `aulas`.
- Produces `restore-check.sh`: restaura el último dump en `aulas_restorecheck`, la borra al terminar; env `HC_RESTORECHECK_URL`. Pasa si `max(version)` restaurado ≤ el de producción y toda tabla de `tenant, course, asset, event` con filas en producción tiene filas restauradas.

- [ ] **Step 1: Escribir aserciones y ver que fallan.** En `run.sh`: (a) `restore.sh` con confirmación incorrecta sale ≠ 0 y no cambia nada (Review Focus 3); (b) con `--yes-database aulas` sobre el contenedor de prueba: `aulas_old_*` existe y `aulas` tiene los recuentos del fixture; (c) `restore-check.sh` sale 0 y no deja `aulas_restorecheck`; (d) con un dump tomado de un fixture sin filas de `event`, `restore-check.sh` sale ≠ 0. Esperado: FAIL.
- [ ] **Step 2: Implementar `restore.sh`.** Parar `app` y `platform-app` solo si `STOP_SERVICES=1` (el arnés no los tiene); `pg_terminate_backend` de las conexiones y `ALTER DATABASE aulas RENAME TO aulas_old_<fecha>`; `CREATE DATABASE aulas OWNER aulas`; `pg_restore -j 4 --no-owner --role=aulas -d aulas`; imprimir `app_version` y `flyway_version` del manifest para que el operador arranque esa etiqueta.
- [ ] **Step 3: Implementar `restore-check.sh`** con los criterios de la interfaz y `ping_hc "$HC_RESTORECHECK_URL"`.
- [ ] **Step 4: `bash infra/bin/test/run.sh`; esperado: PASS.**
- [ ] **Step 5: Commit** `feat(infra): restore.sh y restore-check.sh`.

### Task 3: `status.sh`, tareas programadas y puesta en marcha de los respaldos

**Files:**
- Create: `infra/bin/status.sh`, `infra/bin/install-cron.sh`, `infra/bin/README.md`
- Modify: `infra/bin/test/run.sh`

**Interfaces:**
- Produces `status.sh`: imprime `APP_VERSION`, `git describe`, imágenes en ejecución, versión de Flyway, estado de salud, `df /`, `docker system df`, edad del último respaldo correcto y `runc --version`; sale 1 y avisa por `ping_hc "$HC_STATUS_URL" fail` si `df /` > 75 % o el último respaldo tiene más de 8 h.
- Produces `install-cron.sh`: escribe `/etc/cron.d/aulasvirtuales` con `backup.sh scheduled` cada 6 h (minuto 17), `restore-check.sh` domingos 03:30, `status.sh` diario 07:00 y `docker image prune` semanal conservando las tres últimas imágenes `aulasvirtuales/backend`.

- [ ] **Step 1: Aserción de `status.sh`** en el arnés: con un respaldo reciente sale 0; con el manifest envejecido (`touch -d '10 hours ago'`) sale 1. Ver que falla, implementar, ver que pasa.
- [ ] **Step 2: Implementar `install-cron.sh`** idempotente (sobrescribe el mismo archivo) y `infra/bin/README.md` con la puesta en marcha para el operador: `apt install age rclone`, `rclone config` del remoto `r2`, variables de `/etc/default/aulasvirtuales-backup` (`AGE_RECIPIENT`, `BACKUP_REMOTE`, `SECRETS_FILES`, `HC_*`), primer `backup.sh manual` y comprobación en el bucket.
- [ ] **Step 3: Commit** `feat(infra): status.sh y tareas programadas de respaldo`.

---

## Fase B — Entorno de los programadores

### Task 4: compose de desarrollo con perfil `full`, sin Node ni JDK

**Files:**
- Rename: `infra/docker-compose.dev.yml` → `infra/compose.dev.yml`
- Modify: `infra/compose.dev.yml`, `README.md:18,32`, `frontend/README.md:24,29,157`, `backend/README.md:5`, `docs/deploy.md:54`

**Interfaces:**
- Produces servicios: `postgres` (siempre), `backend` y `frontend` (perfil `full`). `docker compose -f infra/compose.dev.yml up -d` = modo híbrido; `--profile full up -d --build` = completo.

- [ ] **Step 1: `git mv` y actualizar todas las referencias** al nombre antiguo (lista arriba); buscar `docker-compose.dev` fuera de `memory/` y `docs/superpowers/` debe quedar vacío.
- [ ] **Step 2: Servicio `backend`** (perfil `full`): `build: ../backend`, `SPRING_PROFILES_ACTIVE=dev`, `DB_URL=jdbc:postgresql://postgres:5432/aulas`, `DB_USER=aulas_app`, `DB_PASSWORD=aulas_app`, `DB_MIGRATION_URL` igual, `DB_MIGRATION_USER=aulas`, `DB_MIGRATION_PASSWORD=aulas`, `PROXY_TOKEN=dev-proxy-token`, `APP_PLATFORM_HOSTS=localhost,127.0.0.1,backend`, puerto `${BACKEND_PORT:-8080}:8080`, `depends_on: postgres (service_healthy)`, healthcheck sobre `/actuator/health/readiness`. Si el arranque exige `AUTH_JWT_PRIVATE_KEY_PEM` fuera de un caso ya cubierto por `dev`, leer cómo lo resuelve la configuración JWT en `backend/src/main/java` y replicar solo lo necesario.
- [ ] **Step 3: Servicio `frontend`** (perfil `full`): `build: ../frontend`, `API_BASE_URL=http://backend:8080`, `BFF_PROXY_TOKEN=dev-proxy-token`, `APP_BASE_DOMAIN=localhost`, `CLIENT_IP_HEADER=x-forwarded-for`, `COOKIE_SECURE=false`, `STORAGE_ORIGINS=${STORAGE_ORIGINS:-}`, puerto `${FRONTEND_PORT:-3000}:3000`, `depends_on: backend (service_healthy)`.
- [ ] **Step 4: Verificar el perfil completo** (Review Focus 5): levantar con `--profile full up -d --build` (5–10 min la primera vez); esperar `healthy`; `curl -s -o /dev/null -w '%{http_code}' http://localhost:3000/` = 200; `./infra/smoke.sh http://localhost:8080 localhost` termina en `OK`; registrar una institución en `http://localhost:3000/register` y entrar en `http://<slug>.localhost:3000/login`. Si registro o inicio de sesión por el BFF fallan con «no hay institución para el host backend», ajustar `APP_PLATFORM_HOSTS` según el mensaje y anotarlo en `infra/README.md` (Task 10).
- [ ] **Step 5: Verificar el modo híbrido sigue igual:** bajar con volúmenes y levantar sin perfil: solo `postgres`.
- [ ] **Step 6: Commit** `feat(infra): compose de desarrollo con perfil full sin JDK ni Node`.

### Task 5: `infra/dev/seed.sh`

**Files:**
- Create: `infra/dev/seed.sh`

**Interfaces:**
- Produces `seed.sh [API_BASE] [--check]` (defecto `http://localhost:8080`, `Host: localhost`): crea, si no existe, la institución `demo` (`admin@demo.test` / `AdminClave123!`), un docente `docente` y los estudiantes `est1`, `est2` (contraseña `UserClave123!`), un curso «Curso de ejemplo» con una sección, un ítem y un evento de calendario; imprime URL y credenciales. Idempotente. Sale 1 con mensaje si el backend no responde en 60 s.

- [ ] **Step 1: Escribir `--check` y ver que falla** sin seed: tras ejecutar el seed dos veces seguidas, `GET /api/tenant/courses` con el token del admin devuelve exactamente un «Curso de ejemplo» y la segunda ejecución termina con «ya existe» sin errores.
- [ ] **Step 2: Implementar con `curl`** (y `python3 -c` para leer JSON; sin `jq`). Registro: `POST /api/public/registrations` con `institutionName`, `slug`, `adminEmail`, `adminPassword`, `adminDisplayName`, `locale`, como `infra/smoke.sh`. Login: `POST /api/auth/login {"login","password"}` con `Host: demo.localhost`. Usuarios: `POST /api/tenant/users`. Curso, sección, ítem y evento: copiar los cuerpos de las llamadas de `frontend/e2e/courses-flows.spec.ts` y `frontend/e2e/admin-flows.spec.ts`.
- [ ] **Step 3: Ejecutar dos veces con el perfil `full` arriba; `--check` PASS.**
- [ ] **Step 4: Commit** `feat(infra): datos de ejemplo para desarrollo (seed.sh)`.

### Task 6: `Makefile`

**Files:**
- Create: `Makefile`

**Interfaces:**
- Produces objetivos: `up` (perfil `full` + `seed`), `infra` (solo Postgres), `down`, `reset` (bajar con volúmenes y `up`), `logs`, `ps`, `seed`, `test` (`./mvnw verify` en `backend/` y `pnpm test` en `frontend/`), `test-docker` (las mismas suites dentro de `eclipse-temurin:21-jdk` y `node:24` con `/var/run/docker.sock` montado), `check` (`test` + `pnpm lint` + `pnpm typecheck` + `pnpm build`), `deploy-workers` (Node 24 vía `nvm`, `CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83`, `pnpm build`, `pnpm cf:build`, `pnpm cf:deploy:public`, `pnpm cf:deploy:admin`; `WORKERS=media` añade el Worker de `media-worker/`; imprime «backend primero, Workers después» y pide confirmación).

- [ ] **Step 1: Escribir el `Makefile`** con cada receta en una línea de `docker compose`/`pnpm`/`mvnw` (copiable sin `make`); `.PHONY` completo; `help` por defecto.
- [ ] **Step 2: Verificar:** `make -n up reset test check deploy-workers` imprime los comandos esperados; `make infra && make ps` muestra solo Postgres; `make down`.
- [ ] **Step 3: Verificar `make test-docker`** con una ejecución acotada (`-Dtest=S3ClientsTest` para el backend y `pnpm test src/lib/site` para el frontend).
- [ ] **Step 4: Commit** `feat: Makefile con up, test, check y deploy-workers`.

### Task 7: `MigrationHeaderTest` (convención `-- compat:`)

**Files:**
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/shared/MigrationHeaders.java`, `backend/src/test/java/cloud/aulasvirtuales/lms/shared/MigrationHeaderTest.java`

**Interfaces:**
- Produces `MigrationHeaders.violations(Map<String,String> firstLineByFileName, int minVersion) -> List<String>`: nombres de migración con versión ≥ `minVersion` cuya primera línea no sea `-- compat: additive` ni `-- compat: breaking`.

- [ ] **Step 1: Pruebas unitarias del verificador (fallan):** `v40WithoutHeaderIsReported`, `v40AdditiveIsAccepted`, `v41BreakingIsAccepted`, `v39WithoutHeaderIsIgnored`, `typoInHeaderIsReported` (`-- compat: aditive`).
- [ ] **Step 2: Implementar `MigrationHeaders.violations`** (versión = dígitos tras `V` hasta `__`).
- [ ] **Step 3: Prueba real `everyMigrationFromV40CarriesACompatHeader`:** escanea `classpath:db/migration/V*.sql` y exige lista vacía; el mensaje de fallo explica la convención.
- [ ] **Step 4: `cd backend && ./mvnw -q -B test -Dtest='MigrationHeader*'`; esperado: PASS.**
- [ ] **Step 5: Commit** `test(backend): convención de cabecera compat en migraciones desde V40`.

---

## Fase C — Servidor como «puller»

### Task 8: `compose.prod.yml`

**Files:**
- Rename: `infra/docker-compose.api.yml` → `infra/compose.prod.yml`
- Modify: `infra/compose.prod.yml`, referencias en `docs/deploy.md` e `infra/smoke-*.sh` al nombre antiguo

**Interfaces:**
- Produces: compose con `name: infra`, `image: aulasvirtuales/backend:${APP_VERSION:?APP_VERSION es obligatoria}` en `app` y `platform-app`, `build: ../backend` solo en `app`, sin `deploy.replicas` (las réplicas las fija `deploy.sh` con `--scale app=${APP_REPLICAS:-2}`), `logging: {driver: json-file, options: {max-size: 50m, max-file: "5"}}` en todos los servicios.

- [ ] **Step 1:** guardar `docker compose -f infra/docker-compose.api.yml --env-file <env de prueba> config` como referencia; hacer `git mv` y los cambios.
- [ ] **Step 2: Verificar equivalencia:** con un `.env` de prueba con valores ficticios, `docker compose -f infra/compose.prod.yml --env-file … config` es igual a la referencia salvo `name`, `image`, `logging` y `deploy.replicas` (`diff` revisado). Sin `APP_VERSION` falla con el mensaje.
- [ ] **Step 3: Actualizar referencias** al nombre antiguo `docker-compose.api` fuera de `memory/` y `docs/superpowers/`, y las menciones en `docs/deploy.md` §6.
- [ ] **Step 4: Commit** `refactor(infra): compose de producción por etiqueta de imagen`.

### Task 9: `lib/migrations.sh`, `deploy.sh` y `rollback.sh`

**Files:**
- Create: `infra/bin/lib/migrations.sh`, `infra/bin/deploy.sh`, `infra/bin/rollback.sh`, `infra/bin/test/migrations_test.sh`
- Test: `infra/bin/test/migrations_test.sh`

**Interfaces:**
- Produces `migrations.sh`: `breaking_pending <dir> <applied_version:int>` imprime, una por línea, las migraciones con versión > `applied_version` cuya primera línea no es `-- compat: additive` (cabecera `breaking` o ausente).
- Produces `deploy.sh <etiqueta> [--image <archivo.tar>] [--yes] [--dry-run]` y `rollback.sh [etiqueta]` con el comportamiento de la spec §5.3; estado en `/opt/aulasvirtuales-env/.previous` (una línea: etiqueta anterior).

- [ ] **Step 1: Pruebas de `breaking_pending`** con un directorio de fixtures: `V40` aditiva → vacío; `V41` sin cabecera → la lista; `V42` `breaking` → la lista; `V39` sin cabecera con `applied=39` → vacío (Review Focus 4). Ejecutar, ver FAIL, implementar, ver PASS.
- [ ] **Step 2: `deploy.sh`** en este orden (cada paso aborta con mensaje y no toca lo siguiente): `git fetch --tags` y existencia de la etiqueta; guardar `.previous`; `git checkout -f <etiqueta>`; `backup.sh pre-deploy-<etiqueta>` (sin éxito no sigue); listar `breaking_pending` y pedir confirmación (`--yes` la omite solo si la lista está vacía); `docker compose build` (o `docker load -i` con `--image`) y etiquetar `aulasvirtuales/backend:<etiqueta>`; escribir `APP_VERSION=<etiqueta>` en el `.env`; `up -d --no-deps --scale app=1 app`, esperar readiness (tope 5 min); `up -d --scale app=${APP_REPLICAS:-2}`, esperar `healthy` de todos; humo equivalente a `infra/smoke.sh` contra el origen; si `Caddyfile.api` cambió (sha256 guardado) `up -d --force-recreate caddy`; resumen con versión anterior, nueva y Flyway antes/después. `--dry-run` imprime los pasos sin ejecutarlos.
- [ ] **Step 3: `rollback.sh`:** lee la etiqueta destino (argumento o `.previous`), obtiene `flyway_version` del manifest del respaldo `pre-deploy-<destino>` o, si falta, de `SELECT max(version::int)`, y se niega con el comando de `restore.sh` si `breaking_pending` da algo; si no, `git checkout -f <destino>`, `APP_VERSION=<destino>`, `up -d` con la imagen local ya etiquetada (sin reconstruir).
- [ ] **Step 4: Verificar en seco:** `bash infra/bin/deploy.sh v0.0.0-test --dry-run` imprime los pasos sin ejecutar nada ni exigir red; `bash infra/bin/test/migrations_test.sh` PASS.
- [ ] **Step 5: Commit** `feat(infra): deploy.sh y rollback.sh con detección de migraciones breaking`.

---

## Fase D — Documentación y puesta en marcha

### Task 10: documentación y limpieza

**Files:**
- Create: `infra/README.md`, `CONTRIBUTING.md`, `CHANGELOG.md`
- Modify: `README.md`, `infra/.env.example`, `docs/deploy.md` (§0–§6 y §3 «Docker Compose (servidor único)»), `memory/knowledge/infra-produccion.md`, `memory/decisions/0096-despliegue-por-imagenes-y-respaldos-automaticos.md`, `memory/context/estado-actual.md`, `memory/00-index.md`

**Interfaces:** ninguna; la documentación consume los nombres de las Tasks 1–9.

- [ ] **Step 1: `infra/README.md` (corto):** cinco líneas para empezar (`git clone`, `make up`), los dos modos, puertos, el seed y sus credenciales, almacenamiento (sin `S3_*` o bucket R2 de desarrollo `aulasvirtuales-dev`) y los comandos de producción (`deploy.sh`, `rollback.sh`, `restore.sh`, `status.sh`).
- [ ] **Step 2: `CONTRIBUTING.md`:** flujo (`feat/*`, `make check` antes del PR, fusión `--no-ff`), etiquetas `vX.Y.Z`, cabecera `-- compat:` y que una migración `breaking` sube `X`. `CHANGELOG.md`: una línea por módulo por etiqueta.
- [ ] **Step 3: Quitar de `infra/.env.example` las variables muertas** del frontend (`STORAGE_ORIGINS`, `MEDIA_CDN_ORIGINS`, `VIDEO_SERVICE_ORIGINS`, `REALTIMEKIT_ORIGINS`); añadir `AGE_RECIPIENT`, `BACKUP_REMOTE` y `HC_*` como comentario que remite a `infra/bin/README.md`.
- [ ] **Step 4: `docs/deploy.md`:** reescribir §0–§6 para apuntar al procedimiento nuevo (§6.5 se sustituye por «`deploy.sh vX.Y.Z`»); marcar §3 «servidor único» como retirado; añadir arriba una nota de que los runbooks por módulo conservan lo específico (migración, configuración, humo).
- [ ] **Step 5: Memoria:** `infra-produccion.md` con sección «Respaldos» (destino, retención, última prueba, RTO); ADR 0096 → `aceptada` con las desviaciones de este plan; `estado-actual.md` y `00-index.md` con el estado.
- [ ] **Step 6: Verificación:** `grep -rniw minio` fuera de `memory/` y `docs/superpowers/` = 0; ninguna referencia a archivos de compose que ya no existen.
- [ ] **Step 7: Commit** `docs: guía de infra, contribución y despliegue por etiqueta`.

### Task 11: puesta en marcha en el servidor (la hace el operador)

**Files:** ninguno; es un runbook que el operador ejecuta y anota en `memory/knowledge/infra-produccion.md`.

**Antes (acciones del usuario):** copiar `SETTINGS_MASTER_KEY` y la clave privada de `age` al gestor de contraseñas; ampliar el disco (`pct resize 103 rootfs +40G`); añadir el CT 103 al job `vzdump` del host; crear en Cloudflare el bucket `aulasvirtuales-backups` con Bucket Lock de 35 días, ciclo de vida y un token R2 `Object Read & Write` limitado a ese bucket (**POR VERIFICAR** que la cuenta ofrece Bucket Lock; si no, segundo bucket en otra cuenta); crear el bucket `aulasvirtuales-dev` con CORS y ciclo de vida de 30 días; alta en Healthchecks.io con `jparedes@kiwikoders.com`.

- [ ] **Step 1: Respaldos (valor inmediato; el orden real está en `docs/deploy.md` §6.12: primero directorio de entorno, deploy key y clon definitivo, luego respaldos).** En el CT: `apt install age rclone`, configurar `/etc/default/aulasvirtuales-backup`, ejecutar `backup.sh manual`, comprobar los tres objetos en el bucket y `restore-check.sh` en verde; `install-cron.sh`. Anotar tamaño de la base y duración del volcado y confirmar o ajustar las 6 h.
- [ ] **Step 2: Transición a puller.** Mover el `.env` a `/opt/aulasvirtuales-env/.env`, sustituir `/opt/aulasvirtuales` por el clon, `deploy.sh <etiqueta-sin-migración> --dry-run` y luego real (corte de segundos por réplica); `status.sh` limpio; humo de `docs/deploy.md` §6.7.
- [ ] **Step 3: Restauración completa cronometrada** en un CT desechable o en local con `compose.dev.yml`: descargar el último dump del bucket, `restore.sh`, abrir el portal. Anotar la duración (RTO real) y repetir cada trimestre.
- [ ] **Step 4: Comprobación externa** de `api.`, `testing.` y `admin.` en Healthchecks.io y prueba de alerta (parar un servicio 2 min).
- [ ] **Step 5: Anotar resultados** en `memory/knowledge/infra-produccion.md` y cerrar los pendientes del backlog («ampliar disco», «CT 103 a vzdump», copia de `SETTINGS_MASTER_KEY`).

---

## Self-review

- **Cobertura de la spec:** §4.1–4.4 → Tasks 4–6 y 10; §4.5 (MinIO) ya ejecutado; §5.1–5.3 → Tasks 8–9; §5.4 → Task 6; §6.1–6.4 → Tasks 1–2 y 11; §7 → Tasks 3 y 11; migraciones `compat:` → Tasks 7 y 9; D3–D9 → Global Constraints y Task 11.
- **Consistencia de nombres:** `PG_EXEC`, `BACKUP_DIR`, `BACKUP_REMOTE`, `AGE_RECIPIENT`, `HC_BACKUP_URL`, `HC_RESTORECHECK_URL`, `HC_STATUS_URL`, `breaking_pending` y `.previous` se usan igual en todas las tareas.
- **Proporción:** plan más corto que la spec; los cuerpos de los scripts los escribe quien implementa a partir de las interfaces y aserciones.
