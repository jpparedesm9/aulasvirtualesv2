# infra: desarrollo local y operación del servidor

Dos mundos en una carpeta. **Desarrollo** (`compose.dev.yml`, `dev/seed.sh`, el `Makefile` de la raíz) para
cualquier programador con solo Docker. **Producción** (`compose.prod.yml`, `bin/`, `caddy/`, `postgres/init-prod`)
para el CT 103; ahí manda `docs/deploy.md` y, para respaldos, `infra/bin/README.md`.

## Empezar (5 líneas, solo Docker y git)

```bash
git clone <url-del-repositorio> aulasvirtuales && cd aulasvirtuales
make up          # Postgres + backend + frontend construidos con Docker, y datos de ejemplo
# la primera construcción tarda varios minutos; al final imprime la URL y las credenciales de la institución «demo»
make help        # el resto de objetivos
```

Abre `http://demo.localhost:3000` (los navegadores resuelven `*.localhost` a 127.0.0.1). `make down` detiene todo y
**conserva** la base; `make reset` la borra (pide confirmación; `YES=1` la omite).

## Los dos modos

| Modo | Comando | Qué corre en Docker | Qué corre en tu máquina |
| --- | --- | --- | --- |
| **Completo** (perfil `full`) | `make up` | Postgres, backend (`:8080`) y frontend (`:3000`) | nada: sin JDK ni Node |
| **Híbrido** | `make infra` | solo Postgres (`:5432`) | `./mvnw spring-boot:run` y `pnpm dev`, con recarga en caliente |

El perfil `full` **compite por 8080 y 3000** con un backend o frontend que corras tú: elige un modo o cambia los
puertos. En modo híbrido el backend y el frontend se arrancan como dicen `backend/README.md` y `frontend/README.md`,
y después `make seed` (o `infra/dev/seed.sh`) carga los datos de ejemplo en el backend en marcha.

### Puertos

Si los tuyos están ocupados, cambia el puerto publicado con variables de entorno (valores por defecto entre paréntesis):

| Variable | Puerto | Ejemplo |
| --- | --- | --- |
| `POSTGRES_PORT` (5432) | Postgres | `POSTGRES_PORT=55432 make infra` |
| `BACKEND_PORT` (8080) | backend (perfil `full`) | `BACKEND_PORT=8082 make up` |
| `FRONTEND_PORT` (3000) | frontend (perfil `full`) | `FRONTEND_PORT=3001 make up` |

`FRONTEND_PORT` mueve también los hosts de las instituciones: con `FRONTEND_PORT=3001` la institución de ejemplo
queda en `http://demo.localhost:3001`. Con `POSTGRES_PORT` distinto, un backend local debe apuntar ahí
(`DB_URL=jdbc:postgresql://localhost:55432/aulas`). El nombre del proyecto de Compose está fijado
(`aulasvirtuales-dev`), así que `make` y `docker compose -f infra/compose.dev.yml ...` ven los mismos contenedores y
volúmenes y no chocan con otros proyectos cuyo compose también esté en una carpeta `infra/`.

> [!warning] Compose lee `infra/.env` por sí solo
> Compose carga automáticamente el `.env` de la carpeta del proyecto (`infra/.env`) para resolver los `${...}` de
> **cualquier** archivo de `infra/`. En un servidor antiguo ese archivo es el `.env` de **producción**. En tu máquina no
> lo crees: `infra/.env.example` es la plantilla de producción, no de desarrollo. Los scripts de producción pasan
> `--env-file /opt/aulasvirtuales-env/.env` de forma explícita, y eso sustituye a ese archivo.

### Datos de ejemplo (`infra/dev/seed.sh`)

`make up` y `make seed` ejecutan `infra/dev/seed.sh [API_BASE] [--check]`: crea (si no existen) la institución `demo`, un
docente, dos estudiantes y un «Curso de ejemplo», todo por la API pública. Es idempotente; `--check` lo ejecuta dos
veces y comprueba que no duplica nada y que las credenciales impresas inician sesión. **Las credenciales salen en la
salida del propio script**: no se repiten aquí. Son datos ficticios y el script es solo para desarrollo (nunca contra
una instalación real).

### Pruebas y comprobaciones

| Objetivo | Qué hace |
| --- | --- |
| `make test` | backend (`./mvnw -B verify`, usa Testcontainers) y frontend (`pnpm test`) en tu máquina (JDK 21 y Node 24) |
| `make test-docker` | las mismas pruebas dentro de contenedores, sin JDK ni Node (necesita Docker) |
| `make check` | lo que debe pasar antes de integrar: `test` + `lint` + `typecheck` + `build` del frontend |
| `BACKEND_ARGS=-Dtest=S3ClientsTest make test` | acota el backend (`-Dtest=…`); `FRONTEND_ARGS=src/lib/site` acota el frontend |

`make test-docker` guarda las cachés de Maven y pnpm en volúmenes de Docker (`aulasvirtuales-cache*`); bórralos con
`docker volume rm` si quieres empezar de cero. `YES=1` omite las confirmaciones de `reset` y `deploy-workers`
(pásalo en la línea de comandos, no lo exportes).

### Almacenamiento

No hay almacenamiento en desarrollo por defecto: **ningún S3 local**. Sin almacén configurado el backend arranca
«sin almacenamiento configurado» y solo las **subidas** y la lectura de archivos responden `STORAGE_NOT_CONFIGURED`;
todo lo demás funciona. Para probar subidas, pon en el portal (`/console/settings/storage`) un bucket de desarrollo del
servicio S3 de un proveedor (las credenciales se reparten fuera del repositorio) y deja la **«URL pública» vacía**.

Con eso, logos, SCORM y vídeo funcionan **sin Workers** (`docs/deploy.md` §60): lo público sale del backend en
`http://localhost:8080/api/public/files/...`, el SCORM en `http://localhost:8080/api/dev/scorm` y el vídeo por URL
prefirmada. `STORAGE_ORIGINS` del frontend ya incluye `http://localhost:8080` en `infra/compose.dev.yml`.

### Sesiones en el perfil `full`

El backend del perfil `full` genera una **clave JWT efímera** en cada arranque: al reiniciarlo (o reconstruirlo) las
sesiones abiertas dejan de valer y hay que volver a iniciar sesión.

## Producción (CT 103)

Todo se ejecuta **como root en el servidor**, dentro de `tmux` o `screen` (`apt install tmux`): si el SSH se cae
llega un `SIGHUP`; antes del cambio de versión el script deshace lo que puede, pero **después del punto de no retorno
nada se revierte solo ni se imprime ayuda**.

| Comando | Qué hace |
| --- | --- |
| `infra/bin/deploy.sh <etiqueta> [--build \| --image FILE] [--yes] [--dry-run]` | `git fetch --tags` + `git checkout -f <etiqueta>`, respaldo `pre-deploy-<etiqueta>`, aviso de migraciones *breaking*, descarga y comprobación de la imagen `<IMAGE_REGISTRY_REPO>:<etiqueta>` (publicada antes con `make release`) y reetiquetado como `aulasvirtuales/backend:<etiqueta>`; en emergencia `--build` compila en el servidor y `--image FILE` hace `docker load -i`; una réplica para migrar, escalado a `APP_REPLICAS`, humo de **solo lectura** y Caddy si cambió. `--dry-run` imprime los pasos sin tocar nada |
| `infra/bin/release.sh <etiqueta> [--force] [--dry-run]` (`make release TAG=vX.Y.Z`) | **en tu máquina, no en el servidor**: comprueba que la etiqueta es el mismo commit en el clon y en `origin`, construye el backend para `linux/amd64` desde una copia limpia de la etiqueta y lo sube a `IMAGE_REGISTRY_REPO:<etiqueta>`; no pisa una etiqueta ya publicada salvo `--force` (`FORCE=1`). No ejecuta `docker login` ni crea credenciales. `docs/deploy.md` §6.5.1 y §6.5.5 |
| `infra/bin/rollback.sh [etiqueta]` | vuelve a la etiqueta indicada o a la de `/opt/aulasvirtuales-env/.previous`, **sin reconstruir**: usa la imagen local (la comprueba) o, si falta y hay `IMAGE_REGISTRY_REPO`, la descarga del registro; se niega si el esquema ya aplicado no es compatible |
| `infra/bin/status.sh` | versiones, salud, disco, edad del último respaldo; sale con 1 y avisa a Healthchecks si algo está mal |
| `infra/bin/backup.sh <etiqueta>` · `restore.sh` · `restore-check.sh` · `install-cron.sh` | respaldos y restauración: ver `infra/bin/README.md` |

Las rutas por defecto son las del servidor (`/opt/aulasvirtuales` es el clon, `/opt/aulasvirtuales-env/.env` el
entorno); se pueden cambiar con `APP_DIR`, `ENV_DIR`/`ENV_FILE`, `COMPOSE_FILE`, `LOCK_DIR`, `APP_REPLICAS`,
`WAIT_TIMEOUT`, `BACKUP_DIR`, etc. (cabecera de cada script y `infra/bin/lib/*.sh`).

```bash
# desde tu máquina (ver docs/deploy.md §6.5 para el procedimiento completo)
ssh -t root@94.130.223.29 pct enter 103
tmux new -A -s deploy
/opt/aulasvirtuales/infra/bin/deploy.sh v1.4.0 --dry-run     # lee los pasos
/opt/aulasvirtuales/infra/bin/deploy.sh v1.4.0
```

- **Bloqueo:** un despliegue o rollback a la vez (`/var/lock/aulasvirtuales-deploy.lock`). Tras un `kill -9` el
  bloqueo queda: el mensaje de error dice cómo quitarlo (`rm -rf` de esa carpeta) una vez que sepas que no corre
  ninguno.
- **Migraciones:** desde V40 la primera línea de cada `V<n>__*.sql` es `-- compat: additive` o `-- compat: breaking`
  (lo exige `MigrationHeaderTest` en `make check`; sin cabecera cuenta como *breaking*). Una *breaking* pide
  confirmación al desplegar y, una vez aplicada, `rollback.sh` se niega y remite a `restore.sh`. Los números no
  enteros (`V41_1__…`) o en subcarpetas **no están soportados**: cuentan siempre como *breaking* y mientras exista una
  cada despliegue pedirá confirmación. Ver `CONTRIBUTING.md`.
- **Restaurar** reemplaza la base `aulas` (la anterior queda como `aulas_old_<fecha>`): `infra/bin/README.md`.
- **Los Workers de Cloudflare** no pasan por estos scripts: `make deploy-workers` desde tu máquina, después del backend.
- **Primera vez** (transición del servidor actual a este esquema): `docs/deploy.md` §6.12.

## Pruebas de los scripts

```bash
bash infra/bin/test/in-docker.sh        # todo, en un alpine desechable con age, rclone y psql (necesita Docker)
bash infra/bin/test/migrations_test.sh  # solo detección de migraciones (bash + git)
bash infra/bin/test/deploy_test.sh      # solo deploy.sh y rollback.sh con docker falso (bash + git)
bash infra/bin/test/release_test.sh     # solo release.sh con docker y git falsos (bash + git)
```
