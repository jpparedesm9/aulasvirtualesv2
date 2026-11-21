# Imagen del backend en un registro (GHCR): plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `make release TAG=vX.Y.Z` publica la imagen del backend en GHCR y `deploy.sh <etiqueta>` la descarga y la comprueba en vez de compilar en el servidor.

**Architecture:** El registro es solo transporte: el servidor descarga `<IMAGE_REGISTRY_REPO>:<etiqueta>`, la comprueba (arquitectura y commit) y la reetiqueta como `aulasvirtuales/backend:<etiqueta>`, el nombre que ya usan el compose, `rollback.sh` y la limpieza semanal. Las funciones de imagen viven en `infra/bin/lib/deploy-lib.sh` y las comparten `deploy.sh` y `rollback.sh`; `release.sh` corre en la máquina del operador y solo depende de `lib/common.sh`.

**Tech Stack:** bash (portable a 3.2), Docker y buildx, git, GNU make. Pruebas con el arnés de `infra/bin/test/` (un `docker` falso que anota llamadas).

**Spec:** `docs/superpowers/specs/2026-11-21-registro-de-imagenes-diseno.md` (léela entera antes de empezar).

## Global Constraints

- Se trabaja en una rama creada desde **`origin/main`** (el `main` local puede estar atrasado). Commits locales; **sin `push`**.
- Bash portable a 3.2 y a macOS: sin `mapfile`, sin `${var,,}`, sin arrays asociativos, sin opciones exclusivas de GNU.
- Mensajes y comentarios en español, con el tono de los existentes (`log`, `die` de `lib/common.sh`).
- `infra/compose.prod.yml` **no se modifica**. El nombre local sigue siendo `aulasvirtuales/backend` (`IMAGE_REPO`).
- Variable nueva: `IMAGE_REGISTRY_REPO` (sin etiqueta), por ejemplo `ghcr.io/jpparedesm9/aulasvirtualesv2-backend`.
- Marcas de la imagen, nombres exactos: `org.opencontainers.image.revision`, `org.opencontainers.image.version`, `org.opencontainers.image.source`.
- La publicación construye con `--platform linux/amd64 --provenance=false --sbom=false`.
- Todo fallo relacionado con la imagen ocurre **antes** de escribir `APP_VERSION` (punto de no retorno).
- Ningún script crea tokens, ejecuta `docker login` ni imprime credenciales.
- Los scripts de producción no llevan código solo para pruebas: lo que haya que simular se simula con falsos en `PATH`.
- Cada tarea termina con `bash infra/bin/test/deploy_test.sh` y `bash infra/bin/test/migrations_test.sh` en verde (`0 FAIL`).

## Review Focus

Condiciones que la spec implica y que deben quedar cubiertas por una prueba en la tarea indicada:

1. `origin` con credenciales en la URL (`https://usuario:token@github.com/...`): la marca `source` no debe llevarlas (Tarea 4).
2. `IMAGE_REGISTRY_REPO` mal escrita (mayúsculas, espacios, con `:etiqueta` al final, barra final): error claro antes de cualquier llamada a Docker (Tareas 1 y 4).
3. Redesplegar la etiqueta que ya está en marcha con una imagen del registro que no pasa la comprobación: la imagen local de ese nombre no se toca (Tarea 1).
4. `docker rmi` del alias del registro falla (imagen en uso): el despliegue sigue y solo avisa (Tarea 1).
5. Etiqueta anotada frente a etiqueta ligera: la comparación local/`origin` y la marca `revision` usan siempre el commit (Tarea 4).

---

## Estructura de archivos

| Archivo | Cambio | Responsabilidad |
| --- | --- | --- |
| `infra/bin/lib/common.sh` | modificar | recibe `valid_tag` (movida) y la nueva `valid_registry_repo` |
| `infra/bin/lib/deploy-lib.sh` | modificar | funciones de imagen compartidas (5 nuevas) |
| `infra/bin/deploy.sh` | modificar | modo registro por defecto, `--build`, `--image` endurecido |
| `infra/bin/rollback.sh` | modificar | descarga si falta; comprueba la imagen local |
| `infra/bin/release.sh` | crear | publicar desde la máquina del operador |
| `infra/bin/test/deploy_test.sh` | modificar | falsos ampliados y escenarios nuevos |
| `infra/bin/test/release_test.sh` | crear | pruebas de `release.sh` |
| `infra/bin/test/in-docker.sh` | modificar | ejecuta también `release_test.sh` |
| `backend/Dockerfile` | modificar | etapa de compilación en la plataforma nativa |
| `Makefile` | modificar | objetivo `release` |
| `infra/.env.example`, `docs/deploy.md`, `infra/README.md`, `CONTRIBUTING.md`, `CHANGELOG.md`, `memory/` | modificar | documentación, ADR-0139 y memoria |

---

### Task 1: `deploy.sh` descarga del registro por defecto; `--build` conserva la compilación

**Files:**
- Modify: `infra/bin/lib/common.sh`, `infra/bin/lib/deploy-lib.sh`, `infra/bin/deploy.sh`
- Test: `infra/bin/test/deploy_test.sh`

**Interfaces:**
- Produces, en `lib/common.sh`:
  - `valid_tag <etiqueta>` (movida tal cual desde `deploy-lib.sh`).
  - `valid_registry_repo <repo>`: 0 si no está vacía, es toda minúsculas/dígitos/`.`/`_`/`-`/`/`/`:` (el `:` solo como puerto del host), no acaba en `/` y **no** lleva `:etiqueta` tras la última `/`; 1 en otro caso.
- Produces, en `lib/deploy-lib.sh`:
  - `registry_repo`: imprime `IMAGE_REGISTRY_REPO` del entorno del proceso o, si no, del `.env` (`env_value`); vacío si no hay.
  - `server_arch`: imprime `amd64` (`uname -m` = `x86_64`|`amd64`) o `arm64` (`aarch64`|`arm64`); otra cosa: `die`.
  - `image_id <ref>`, `image_arch <ref>`, `image_revision <ref>`: `docker image inspect --format …` de `{{.Id}}`, `{{.Architecture}}` y `{{index .Config.Labels "org.opencontainers.image.revision"}}`; vacío si la imagen no existe o no hay valor (`<no value>` cuenta como vacío).
  - `verify_image <ref> <etiqueta> <strict|lenient|arch>`: devuelve 0/1 y **no** llama a `die`; el motivo va por `log`. Arquitectura siempre igual a `server_arch` (el texto contiene «arquitectura»). Commit contra `git -C "$APP_DIR" rev-parse "<etiqueta>^{commit}"`: `strict` exige la marca e igualdad; `lenient` falla solo si la marca existe y difiere, y si falta avisa; `arch` no mira el commit. El texto de un fallo de commit contiene «commit».
  - `registry_has <etiqueta>`: `docker manifest inspect "$(registry_repo):<etiqueta>"`, sin salida; devuelve su código.
  - `fetch_image <etiqueta>`: `docker pull` de `<registro>:<etiqueta>` → `verify_image … strict` → `docker tag <registro>:<etiqueta> "$IMAGE_REPO:<etiqueta>"` → `docker rmi <registro>:<etiqueta>` (si falla, solo `log` de aviso). Devuelve 1 (con `log`) si falla la descarga, la comprobación o el `tag`; si falla la comprobación quita el alias descargado y **no** toca `$IMAGE_REPO:<etiqueta>`.
- Consumes: nada de otras tareas.

- [ ] **Step 1: Ampliar los falsos del arnés**

En `infra/bin/test/deploy_test.sh`:
- `scenario()`: el `.env` gana la línea `IMAGE_REGISTRY_REPO=ghcr.io/test/backend`.
- `run()`: pasa además `REAL_GIT="$REAL_GIT"` en el entorno.
- Falso `uname` nuevo en `$FAKE` (como el de `mv`): con `-m` imprime `${FAKE_UNAME_M:-x86_64}`; el resto delega en el real.
- Falso `docker`: reconoce además los subcomandos `pull`, `push`, `manifest` y `rmi`, y cambia así:

| Llamada | Comportamiento |
| --- | --- |
| `manifest inspect …` | sale con 1 si `FAKE_MANIFEST_MISSING` |
| `pull …` | sale con 1 si `FAKE_PULL_FAIL` |
| `rmi …` | sale con `${FAKE_RMI_RC:-0}` |
| `image inspect` con `Architecture` en los argumentos | imprime `${FAKE_ARCH:-amd64}` |
| `image inspect` con `image.revision` | imprime `$FAKE_REVISION` si la variable **está definida** (aunque vacía); si no, el commit real de la etiqueta de la referencia: `"$REAL_GIT" -C "$APP_DIR" rev-parse "<etiqueta>^{commit}"` |
| `image inspect` con `.Id` | imprime `${FAKE_IMAGE_ID:-sha256:fake}` |
| `image inspect aulasvirtuales/backend:…` con `FAKE_IMAGE_MISSING` | sale con 1 **mientras** `$CALLS_LOG` no tenga una línea `docker tag … aulasvirtuales/backend:` (tras reetiquetar, existe) |
| `load` | imprime `Loaded image: ${FAKE_LOADED_REF:-aulasvirtuales/backend:fake-loaded}` |

- [ ] **Step 2: Escribir las pruebas que fallan**

Sustituye en el bloque `[ok]` las cinco aserciones de `build` (las que casan con `docker compose .* build` y `#state build`) por estas, con `REG='ghcr\.io/test/backend'`:

```bash
t "[ok] comprueba el registro ANTES del respaldo" before "docker manifest inspect $REG:v0\\.0\\.2" '^backup\.sh'
t "[ok] respaldo ANTES de descargar" before '^backup\.sh' "docker pull $REG:v0\\.0\\.2"
t "[ok] descarga ANTES del primer up" before "docker pull $REG:v0\\.0\\.2" 'docker compose .* up '
t "[ok] reetiqueta con el nombre local" has "docker tag $REG:v0\\.0\\.2 aulasvirtuales/backend:v0\\.0\\.2$"
t "[ok] al reetiquetar el .env sigue en la versión anterior" before "docker tag $REG" '^#state up: env=v0\.0\.2'
t "[ok] quita el alias del registro" has "docker rmi $REG:v0\\.0\\.2$"
t "[ok] no compila en el servidor" nolines 'docker compose .* build'
```

Escenarios nuevos (cada uno: `scenario <nombre>`, lo indicado, `run deploy.sh v0.0.2 --yes` salvo que se diga otra cosa):

| Escenario | Preparación | Aserciones |
| --- | --- | --- |
| `sin-registro` | quitar `IMAGE_REGISTRY_REPO` del `.env` | `rc_not0`; `out_has 'IMAGE_REGISTRY_REPO'`; `out_has -- '--build'`; `nolines '^backup|checkout|docker (pull|manifest)'`; `env_is v0.0.1` |
| `registro-mal-escrito` | valor `ghcr.io/Test/Backend`, luego `ghcr.io/test/backend:v1`, luego `ghcr.io/test/backend/` | en los tres: `rc_not0`; `nolines '^backup|^docker'` |
| `sin-publicar` | `FAKE_MANIFEST_MISSING=1` | `rc_not0`; `out_has 'make release TAG=v0\.0\.2'`; `nolines '^backup|checkout|docker pull'`; `head_is v0.0.1` |
| `descarga-falla` | `FAKE_PULL_FAIL=1` | `rc_not0`; `env_is v0.0.1`; `head_is v0.0.1`; `nolines 'docker compose .* up '`; `nolines 'docker tag'` |
| `commit-distinto` | `FAKE_REVISION=deadbeef` | `rc_not0`; `out_has 'commit'`; `env_is v0.0.1`; `head_is v0.0.1`; `nolines 'docker tag'`; `has "docker rmi $REG:v0\\.0\\.2"` |
| `sin-marca` | `FAKE_REVISION=` (definida y vacía) | `rc_not0`; `out_has 'commit'`; `env_is v0.0.1` |
| `arquitectura` | `FAKE_ARCH=arm64` | `rc_not0`; `out_has 'arquitectura'`; `env_is v0.0.1`; `nolines 'docker compose .* up '` |
| `servidor-raro` | `FAKE_UNAME_M=riscv64` | `rc_not0`; `nolines '^backup'` |
| `rmi-falla` | `FAKE_RMI_RC=1` | `rc_is 0`; `env_is v0.0.2`; `out_has -i 'aviso'` |
| `misma-etiqueta` | `scenario misma-etiqueta v0.0.2`, `with_tags`, `FLYWAY=40`, `FAKE_REVISION=deadbeef` | `rc_not0`; `nolines 'docker tag'`; `nolines 'docker rmi aulasvirtuales/backend'` |
| `build` | `run deploy.sh v0.0.2 --yes --build` | `rc_is 0`; las cinco aserciones de `build` que se quitaron del bloque `[ok]`, con prefijo `[--build]`; `nolines 'docker (pull|manifest)'`; `has 'docker image inspect .*Architecture'` |
| `build-e-image` | `run deploy.sh v0.0.2 --yes --build --image "$S/x.tar"` | `rc_not0`; `out_has 'uso:'`; `empty_log` |
| `dry-registro` | `run deploy.sh v0.0.2 --dry-run` | `rc_is 0`; `out_has 'docker pull'`; `out_hasnt 'build app'`; `empty_log` |
| `dry-build` | `run deploy.sh v0.0.2 --dry-run --build` | `out_has 'build app'`; `out_hasnt 'docker pull'` |

Adapta los escenarios existentes sin perder comprobaciones:
- cada `nolines 'docker compose .* build'` de un escenario que aborta antes de obtener la imagen pasa a `nolines 'docker (compose .* build|pull)'`;
- la aserción `[dry-run] imprime build` pasa a `out_has 'docker pull'`;
- en el bucle que usa `FAKE_BUILD_FAIL`, ese caso se ejecuta con `--build`, y se añade el caso gemelo `pull-fail` con `FAKE_PULL_FAIL=1`;
- el escenario `--image` gana `nolines 'docker (pull|manifest)'`.

- [ ] **Step 3: Ejecutar y ver que falla**

Run: `bash infra/bin/test/deploy_test.sh`
Expected: `FAIL` en las aserciones nuevas (por ejemplo «comprueba el registro ANTES del respaldo»); las no tocadas siguen en `PASS`.

- [ ] **Step 4: Implementar**

- `lib/common.sh`: mover `valid_tag` y añadir `valid_registry_repo`.
- `lib/deploy-lib.sh`: las funciones del bloque **Interfaces** y la constante `REVISION_LABEL="org.opencontainers.image.revision"`. Actualiza la cabecera de variables (`IMAGE_REGISTRY_REPO`).
- `deploy.sh`:
  - variable `IMAGE_MODE` con valores `registry` (defecto), `build` (`--build`) y `tar` (`--image <tar>`); `--build` con `--image` es error de uso; `usage` y la cabecera del archivo pasan a `deploy.sh <etiqueta> [--build | --image <archivo.tar>] [--yes] [--dry-run]`;
  - `preflight`, **al final** (después de leer Flyway, para no adelantarse a las comprobaciones que ya existen): `server_arch` y, solo en modo `registry`, valor presente (`die "falta IMAGE_REGISTRY_REPO en $ENV_FILE: defínela (p. ej. ghcr.io/<cuenta>/<nombre>) o usa --build / --image <tar>"`), `valid_registry_repo`, y `registry_has "$TAG"` (`die "la imagen <registro>:$TAG no está en el registro o este servidor no tiene sesión (docker login): publícala con 'make release TAG=$TAG' en tu máquina, o usa --build / --image <tar>"`);
  - `build_image` pasa a llamarse `obtain_image`: `registry` → `fetch_image "$TAG" || die …`; `build` → lo de hoy más `verify_image "$IMAGE_REPO:$TAG" "$TAG" arch || die …`; `tar` → lo de hoy (la Tarea 2 lo endurece). La comprobación final de existencia de `$IMAGE_REPO:$TAG` se conserva;
  - `print_plan` describe el modo elegido (texto con `docker pull <registro>:<etiqueta>` en modo registro).

- [ ] **Step 5: Ejecutar y ver que pasa**

Run: `bash infra/bin/test/deploy_test.sh && bash infra/bin/test/migrations_test.sh`
Expected: ambas terminan con `0 FAIL`.

- [ ] **Step 6: Commit**

```bash
git add infra/bin/lib/common.sh infra/bin/lib/deploy-lib.sh infra/bin/deploy.sh infra/bin/test/deploy_test.sh
git commit -m "feat(infra): deploy.sh descarga la imagen del registro y la comprueba antes de activar"
```

---

### Task 2: `--image` no deja una imagen mala con el nombre bueno

**Files:**
- Modify: `infra/bin/deploy.sh` (rama `tar` de `obtain_image`)
- Test: `infra/bin/test/deploy_test.sh`

**Interfaces:**
- Consumes: `image_id`, `verify_image … lenient` (Tarea 1).
- Produces: nada que usen otras tareas.

- [ ] **Step 1: Escribir las pruebas que fallan**

Todas con `: > "$S/imagen.tar"` y `run deploy.sh v0.0.2 --yes --image "$S/imagen.tar"`:

| Escenario | Preparación | Aserciones |
| --- | --- | --- |
| `tar-arquitectura` | `FAKE_ARCH=arm64` | `rc_not0`; `out_has 'arquitectura'`; `env_is v0.0.1`; `nolines 'docker tag aulasvirtuales/backend:fake-loaded'`; `has 'docker rmi aulasvirtuales/backend:fake-loaded$'` |
| `tar-commit` | `FAKE_REVISION=deadbeef` | `rc_not0`; `out_has 'commit'`; `env_is v0.0.1` |
| `tar-sin-marca` | `FAKE_REVISION=` | `rc_is 0`; `out_has -i 'aviso'`; `env_is v0.0.2` |
| `tar-pisa-restaura` | `FAKE_LOADED_REF=aulasvirtuales/backend:v0.0.2`, `FAKE_ARCH=arm64`, `FAKE_IMAGE_ID=sha256:antes` | `rc_not0`; `before 'docker image inspect .*\.Id.* aulasvirtuales/backend:v0\.0\.2' 'docker load'`; `has 'docker tag sha256:antes aulasvirtuales/backend:v0\.0\.2$'` |
| `tar-pisa-sin-previa` | como la anterior y `FAKE_IMAGE_MISSING=1` | `rc_not0`; `has 'docker rmi aulasvirtuales/backend:v0\.0\.2$'`; `nolines 'docker tag sha256'` |

Para `tar-pisa-sin-previa`: con `FAKE_IMAGE_MISSING` el falso responde vacío y sale con 1 también al pedir `.Id` de `aulasvirtuales/backend:…` (no hay imagen previa).

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `bash infra/bin/test/deploy_test.sh`
Expected: `FAIL` en los cinco escenarios `tar-*`.

- [ ] **Step 3: Implementar la rama `tar` de `obtain_image`**

Orden fijo: anotar `image_id "$IMAGE_REPO:$TAG"` **antes** de `docker load`; cargar; `verify_image <ref cargada> "$TAG" lenient`; si falla: cuando la referencia cargada **es** `$IMAGE_REPO:$TAG`, restaurar con `docker tag <id anotado> "$IMAGE_REPO:$TAG"` o, si no había id, `docker rmi "$IMAGE_REPO:$TAG"`; cuando es otra, `docker rmi <ref cargada>`; después `die`. Solo si pasa se reetiqueta al nombre local, como hoy.

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `bash infra/bin/test/deploy_test.sh`
Expected: `0 FAIL`.

- [ ] **Step 5: Commit**

```bash
git add infra/bin/deploy.sh infra/bin/test/deploy_test.sh
git commit -m "fix(infra): --image comprueba la imagen cargada y restaura la etiqueta local si no sirve"
```

---

### Task 3: `rollback.sh` descarga la imagen si falta y comprueba la local

**Files:**
- Modify: `infra/bin/rollback.sh`
- Test: `infra/bin/test/deploy_test.sh`

**Interfaces:**
- Consumes: `registry_repo`, `fetch_image`, `verify_image … lenient`, `server_arch` (Tarea 1).

- [ ] **Step 1: Escribir las pruebas que fallan**

Base de todos: `scenario <nombre> v0.0.2`, `with_tags`, `FLYWAY=40`, `run rollback.sh v0.0.1` (V40 es aditiva: el esquema permite volver).

| Escenario | Preparación | Aserciones |
| --- | --- | --- |
| `rb-descarga` | `FAKE_IMAGE_MISSING=1` | `rc_is 0`; `before "docker pull $REG:v0\\.0\\.1" 'git .*checkout .*v0\.0\.1'`; `has "docker tag $REG:v0\\.0\\.1 aulasvirtuales/backend:v0\\.0\\.1$"`; `env_is v0.0.1` |
| `rb-descarga-falla` | `FAKE_IMAGE_MISSING=1 FAKE_PULL_FAIL=1` | `rc_not0`; `env_is v0.0.2`; `head_is v0.0.2`; `nolines 'docker compose .* up '`; `out_has -- '--build'` |
| `rb-sin-registro` | `FAKE_IMAGE_MISSING=1` y sin `IMAGE_REGISTRY_REPO` en el `.env` | `rc_not0`; `nolines 'docker pull'`; `out_has 'no existe la imagen local'`; `env_is v0.0.2` |
| `rb-local-arquitectura` | `FAKE_ARCH=arm64` | `rc_not0`; `out_has 'arquitectura'`; `env_is v0.0.2`; `head_is v0.0.2`; `nolines 'docker pull'` |
| `rb-local-sin-marca` | `FAKE_REVISION=` | `rc_is 0`; `nolines 'docker pull'`; `env_is v0.0.1` |
| `rb-local-commit` | `FAKE_REVISION=deadbeef` | `rc_not0`; `out_has 'commit'`; `env_is v0.0.2` |

El escenario existente de imagen ausente (`FAKE_IMAGE_MISSING=1` cerca del final del archivo) cambia de significado: ahora descarga. Conviértelo en `rb-sin-registro` o ajústalo; no lo borres sin sustituirlo.

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `bash infra/bin/test/deploy_test.sh`
Expected: `FAIL` en los escenarios `rb-*`.

- [ ] **Step 3: Implementar en `main` de `rollback.sh`**

Donde hoy está `docker image inspect "$IMAGE_REPO:$TARGET" … || die`, y siempre **antes** del `git checkout` y de `set_env_var`:
- imagen local presente → `verify_image "$IMAGE_REPO:$TARGET" "$TARGET" lenient || die …`;
- ausente y `registry_repo` con valor → `fetch_image "$TARGET" || die "no se pudo descargar … usa 'bash $BIN_DIR/deploy.sh $TARGET --build' o --image <tar>"`;
- ausente y sin registro → el `die` de hoy, cambiando «(reconstruye)» por `--build`.

Actualiza la cabecera del archivo: ya no es cierto que nunca use la red.

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `bash infra/bin/test/deploy_test.sh`
Expected: `0 FAIL`.

- [ ] **Step 5: Commit**

```bash
git add infra/bin/rollback.sh infra/bin/test/deploy_test.sh
git commit -m "feat(infra): rollback.sh descarga la imagen si falta y comprueba la local antes de activar"
```

---

### Task 4: `release.sh`, `make release` y compilación nativa en el Dockerfile

**Files:**
- Create: `infra/bin/release.sh` (ejecutable), `infra/bin/test/release_test.sh`
- Modify: `Makefile`, `backend/Dockerfile:2`, `infra/bin/test/in-docker.sh`, `infra/bin/test/deploy_test.sh` (lista de `bash -n`)

**Interfaces:**
- Consumes: `valid_tag`, `valid_registry_repo`, `log`, `die` de `lib/common.sh` (Tarea 1). **No** carga `deploy-lib.sh`.
- Produces:
  - `infra/bin/release.sh <etiqueta> [--force] [--dry-run]`. Entorno: `IMAGE_REGISTRY_REPO` (obligatoria), `REPO_DIR` (defecto: raíz git del propio script), `RELEASE_REMOTE` (defecto `origin`), `RELEASE_PLATFORM` (defecto `linux/amd64`).
  - `repo_https_url <url-de-remoto>`: imprime `https://github.com/<cuenta>/<repo>` para `git@github.com:c/r.git`, `ssh://git@github.com/c/r(.git)` y `https://[usuario[:clave]@]github.com/c/r(.git)`; vacío para cualquier otra cosa. Nunca imprime credenciales.
  - El archivo se puede cargar con `source` sin ejecutar nada: `main "$@"` solo corre si `"${BASH_SOURCE[0]}" = "$0"`.
  - `make release TAG=vX.Y.Z [FORCE=1] [REGISTRY_IMAGE=…]`.

- [ ] **Step 1: Escribir `release_test.sh` (falla: `release.sh` no existe)**

Mismo estilo que `deploy_test.sh` (función `t`, `$CALLS_LOG`, falsos en `PATH`, `git` real). Origen de prueba: un repositorio con `backend/Dockerfile`, etiqueta ligera `v1.0.0` y etiqueta **anotada** `v1.1.0` sobre un commit posterior; `REPO_DIR` es un clon con etiquetas. Falso `docker`: anota la llamada; `manifest` sale con 1 si `FAKE_MANIFEST_MISSING`; `buildx build` sale con 1 si `FAKE_BUILD_FAIL`; `image inspect` con `Architecture` imprime `${FAKE_ARCH:-amd64}`; `push` sale con 1 si `FAKE_PUSH_FAIL`. Falso `uname` como en la Tarea 1. Todas las ejecuciones llevan `IMAGE_REGISTRY_REPO=ghcr.io/test/backend` salvo que se diga otra cosa; `SHA` es el commit real de la etiqueta.

| Escenario | Preparación / comando | Aserciones |
| --- | --- | --- |
| feliz | `FAKE_MANIFEST_MISSING=1`, `release.sh v1.0.0` | sale con 0; `manifest inspect ghcr.io/test/backend:v1.0.0` antes de `buildx build`; la línea de `buildx build` contiene `--platform linux/amd64`, `--provenance=false`, `--sbom=false`, `--label org.opencontainers.image.revision=$SHA`, `--label org.opencontainers.image.version=v1.0.0`, `-t ghcr.io/test/backend:v1.0.0` y acaba en `/backend`; **no** contiene `image.source` (el origen es una ruta local); `image inspect` (arquitectura) antes de `push`; `docker push ghcr.io/test/backend:v1.0.0`; `git -C "$REPO_DIR" worktree list` tiene una sola línea; la salida nombra `deploy.sh v1.0.0` |
| etiqueta anotada | `release.sh v1.1.0` | sale con 0; la marca `revision` es el **commit** (no el objeto de la etiqueta) |
| etiqueta distinta en origen | mover `v1.0.0` en el clon a otro commit | sale distinto de 0; sin `buildx` ni `push`; la salida nombra `origin` |
| etiqueta solo local | crear `v9.9.9` solo en el clon | sale distinto de 0; sin `buildx` |
| ya publicada | sin `FAKE_MANIFEST_MISSING` | sale distinto de 0; sin `buildx` ni `push`; la salida nombra `--force` |
| ya publicada con `--force` | `release.sh v1.0.0 --force` | sale con 0; hay `push` |
| arquitectura | `FAKE_ARCH=arm64` | sale distinto de 0; sin `push`; un solo árbol de trabajo |
| falla la compilación | `FAKE_BUILD_FAIL=1` | sale distinto de 0; sin `push`; un solo árbol de trabajo |
| falla la subida | `FAKE_PUSH_FAIL=1` | sale distinto de 0; la salida nombra `docker login` |
| sin registro | sin `IMAGE_REGISTRY_REPO` | sale distinto de 0; `$CALLS_LOG` vacío |
| registro mal escrito | `ghcr.io/Test/Backend`, `ghcr.io/test/backend:v1` | sale distinto de 0; `$CALLS_LOG` vacío |
| etiqueta inválida | `release.sh '../x'` | sale distinto de 0; `$CALLS_LOG` vacío |
| `--dry-run` | `release.sh v1.0.0 --dry-run` | sale con 0; `$CALLS_LOG` vacío; imprime `docker push` |
| `repo_https_url` | cargar `release.sh` con `source` | `git@github.com:c/r.git`, `ssh://git@github.com/c/r`, `https://github.com/c/r.git` y `https://u:secreto@github.com/c/r.git` dan `https://github.com/c/r`; ninguna salida contiene `secreto`; `/ruta/local` da vacío |
| sintaxis | `bash -n infra/bin/release.sh` | sale con 0 |

Última línea del archivo: `Resultado (release_test): N PASS, M FAIL` y sale con 1 si `M` > 0.

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `bash infra/bin/test/release_test.sh`
Expected: `FAIL` en todos los escenarios (no existe `infra/bin/release.sh`).

- [ ] **Step 3: Implementar `infra/bin/release.sh`**

Pasos, en este orden y abortando en el primero que falle (spec §5.2):
1. argumentos, `valid_tag`, `git`, `docker` y `docker buildx version`; `IMAGE_REGISTRY_REPO` presente y `valid_registry_repo`;
2. `git -C "$REPO_DIR" fetch --tags "$RELEASE_REMOTE"`; commit local (`rev-parse --verify "<etiqueta>^{commit}"`) igual al de `git ls-remote "$RELEASE_REMOTE" "refs/tags/<etiqueta>" "refs/tags/<etiqueta>^{}"` (se prefiere la línea `^{}` si existe);
3. si `docker manifest inspect <registro>:<etiqueta>` responde y no hay `--force` → `die` nombrando `--force`; si falla, `log` de «no publicada, se continúa»;
4. árbol desechable: `git worktree add --detach <tmp>/src <etiqueta>`; un `trap` en `EXIT`, `INT` y `TERM` lo quita (`git worktree remove --force`) y borra `<tmp>`;
5. `docker buildx build --platform "$RELEASE_PLATFORM" --provenance=false --sbom=false --label …revision=<commit> --label …version=<etiqueta> [--label …source=<url>] --load -t <registro>:<etiqueta> <tmp>/src/backend` (la marca `source` solo si `repo_https_url` devuelve algo);
6. arquitectura de la imagen igual a la de `RELEASE_PLATFORM` (`linux/amd64` → `amd64`);
7. `docker push <registro>:<etiqueta>`; si falla, `die` que mencione `docker login ghcr.io`; al terminar imprime el resumen (*digest*) si se puede leer y la línea `En el servidor: infra/bin/deploy.sh <etiqueta>`.

`--dry-run` imprime los siete pasos y no ejecuta ninguno (ni `git fetch`).

- [ ] **Step 4: `Makefile`, `Dockerfile` e `in-docker.sh`**

- `Makefile`: variable `REGISTRY_IMAGE ?= ghcr.io/jpparedesm9/aulasvirtualesv2-backend`; objetivo `release` con comentario `##` para `make help`; sin `TAG` imprime `Uso: make release TAG=vX.Y.Z` y sale con 1; ejecuta `IMAGE_REGISTRY_REPO=$(REGISTRY_IMAGE) infra/bin/release.sh $(TAG)` añadiendo `--force` si `FORCE=1`; `release` entra en `.PHONY` y en la línea de uso de `help`.
- `backend/Dockerfile`, línea 2: `FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk AS build`. Nada más cambia.
- `infra/bin/test/in-docker.sh`: añade `release_test.sh` a la lista que ejecuta.
- `infra/bin/test/deploy_test.sh`: añade `release.sh` a la lista de `bash -n`.

- [ ] **Step 5: Ejecutar las pruebas**

Run: `bash infra/bin/test/release_test.sh && bash infra/bin/test/deploy_test.sh && make help | grep release`
Expected: ambas con `0 FAIL`; `make help` muestra el objetivo `release`.

- [ ] **Step 6: Ensayo real de la compilación, sin subir nada**

Comprueba el cambio del Dockerfile con Docker de verdad (tarda varios minutos la primera vez). **No se ejecuta `docker push`.**

```bash
docker buildx build --platform linux/amd64 --provenance=false --sbom=false --load -t av-release-ensayo:local backend
docker image inspect --format '{{.Architecture}}' av-release-ensayo:local
docker run --rm --platform linux/amd64 --entrypoint java av-release-ensayo:local -version
docker rmi av-release-ensayo:local
```

Expected: la compilación termina, la arquitectura es `amd64` y `java -version` imprime la versión 21. Si alguna de las banderas no existe en esta versión de buildx, detente y dilo: es una decisión de la spec (§5.2), no se cambia por cuenta propia.

- [ ] **Step 7: Commit**

```bash
git add infra/bin/release.sh infra/bin/test/release_test.sh infra/bin/test/in-docker.sh infra/bin/test/deploy_test.sh Makefile backend/Dockerfile
git commit -m "feat(infra): make release publica la imagen de una etiqueta en el registro"
```

---

### Task 5: Runbook, ADR-0139 y memoria

**Files:**
- Modify: `docs/deploy.md` (§6.5 y subsecciones), `infra/README.md`, `CONTRIBUTING.md`, `infra/.env.example`, `CHANGELOG.md`, `memory/00-index.md`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/knowledge/infra-produccion.md`, `memory/decisions/README.md`
- Create: `memory/decisions/0139-imagen-del-backend-en-un-registro.md`

**Interfaces:**
- Consumes: los nombres y banderas reales de las Tareas 1 a 4. Antes de escribir, léelos del código; no copies de este plan si difieren.

- [ ] **Step 1: `docs/deploy.md`**

- §6.5: el paso «Etiquetar» gana `make release TAG=vX.Y.Z` después del `git push` de la etiqueta; la línea de uso de `deploy.sh` y el paso 5 de la lista describen los tres orígenes de la imagen (spec §5.3) y dónde ocurre cada comprobación; el paso 1 menciona la comprobación previa del registro.
- §6.5.1 pasa a titularse «Publicar la imagen (`make release`)»: qué hace, requisitos (`docker login ghcr.io` con token de escritura), `FORCE=1`. El procedimiento manual del `.tar` se conserva debajo, marcado como salida de emergencia sin registro.
- §6.5.3: `rollback.sh` descarga la imagen si falta y comprueba la local (spec §5.5); se corrige la frase que dice que no usa la red.
- Subsección nueva al final de §6.5, «Puesta en marcha del registro (una vez)»: spec §5.6 y §5.7 completas, incluidos el ensayo sin riesgo, la publicación de las versiones ya desplegadas y el aviso de que el primer despliegue con este cambio (y el siguiente a un rollback a una versión anterior) todavía compila en el servidor. Los comandos de `docker login` se escriben con `--password-stdin` y sin ningún valor.
- Los comandos que ejecuta el operador van cada uno en su bloque `bash`.

- [ ] **Step 2: Resto de documentación**

- `infra/README.md`: fila de `deploy.sh` con `[--build | --image FILE]`, fila nueva de `release.sh`, y `release_test.sh` en «Pruebas de los scripts».
- `CONTRIBUTING.md`: en el flujo de etiquetas, publicar la imagen antes de desplegar.
- `infra/.env.example`, bloque «Despliegue»: `IMAGE_REGISTRY_REPO=` con dos líneas de comentario (qué es; vacía obliga a `--build` o `--image`).
- `CHANGELOG.md`: entrada en la sección de la próxima versión, con el formato de las existentes.

- [ ] **Step 3: ADR y memoria** (con la skill `obsidian-markdown`; propiedades `tipo`, `estado`, `fecha`, `tags`)

- `memory/decisions/0139-imagen-del-backend-en-un-registro.md`: contexto, decisión (los tres enfoques de la spec §4 y por qué A), consecuencias, y lo **no verificado** (nada se ha ejecutado contra GHCR ni contra el servidor). Enlaza `[[0096-despliegue-por-imagenes-y-respaldos-automaticos]]`.
- `memory/decisions/README.md` y `memory/00-index.md`: una línea cada uno.
- `memory/context/estado-actual.md`: sección nueva arriba (rama, qué está hecho, qué falta del usuario: tokens, `docker login`, `IMAGE_REGISTRY_REPO`, ensayo); campo `actualizado`. Incluye la revisión de despliegue del 2026-11-21 (veredicto y orden de pasos), que quedó sin confirmar en otra copia del repositorio.
- `memory/knowledge/aprendizajes.md`: los hallazgos de esa revisión (pooler en modo transacción, techo de conexiones, límites por réplica, archivos con el dominio escrito) y lo aprendido aquí; campo `actualizado`.
- `memory/knowledge/infra-produccion.md`: el flujo de despliegue pasa a «publicar y descargar».

- [ ] **Step 4: Verificar**

Run: `grep -n "make release" docs/deploy.md CONTRIBUTING.md infra/README.md | head && grep -n "IMAGE_REGISTRY_REPO" infra/.env.example && bash infra/bin/test/deploy_test.sh && bash infra/bin/test/release_test.sh`
Expected: los tres documentos nombran `make release`; `.env.example` tiene la variable; ambas pruebas con `0 FAIL`.

- [ ] **Step 5: Commit**

```bash
git add docs/deploy.md infra/README.md CONTRIBUTING.md infra/.env.example CHANGELOG.md memory/ docs/superpowers/specs/2026-11-21-registro-de-imagenes-diseno.md docs/superpowers/plans/2026-11-21-registro-de-imagenes.md
git commit -m "docs(infra): runbook y ADR-0139 de la imagen del backend en un registro"
```

---

## Fuera de este plan (lo hace el usuario; ver la subsección nueva del runbook)

Crear los dos tokens de GitHub, `docker login ghcr.io` en su máquina y en el servidor, añadir `IMAGE_REGISTRY_REPO` al `.env` de producción, el ensayo sin riesgo y el primer `make release` real.
