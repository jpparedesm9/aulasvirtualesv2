# Despliegue con GitHub Actions — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Que empujar una etiqueta `vX.Y.Z` publique la imagen en GHCR, y tras la aprobación del operador despliegue el backend en el CT 103 y los Workers de Cloudflare.

**Architecture:** Un workflow de tres jobs (`image` → `backend` → `workers`) más un job `meta` de validación, que orquesta los scripts existentes (`release.sh`, `deploy.sh`, `pnpm cf:*`). El job `backend` entra al host Proxmox por SSH con una llave limitada por `command=` a un script (`av-deploy-ci.sh`) instalado a mano en el host; ese script lanza `deploy.sh` en `tmux` y el runner sigue su registro con `poll`.

**Tech Stack:** GitHub Actions, bash (3.2 en Mac y 5 en el host Debian), tmux, OpenSSH, `pnpm@9.15.0`, Node 24.

**Spec:** `docs/superpowers/specs/2026-11-22-despliegue-con-github-actions-diseno.md`

## Global Constraints

- No se modifican `deploy.sh`, `release.sh`, `rollback.sh` ni `backend/Dockerfile`.
- Comentarios de código en inglés (formato Natural Docs); mensajes de error y de usuario, documentación y bóveda Obsidian en español.
- Scripts de shell portables a bash 3.2 (sin `mapfile`, sin `${var,,}`); validadores con `LC_ALL=C`; las pruebas corren con un locale UTF-8 (copiar el bloque `TEST_LOCALE` de `infra/bin/test/release_test.sh`).
- Pruebas al estilo de `infra/bin/test/release_test.sh`: función `t "descripción" comando…`, línea final `Resultado (<nombre>): N PASS, M FAIL`, salida distinta de cero si hay un FAIL, `pct`/`tmux`/`ssh` falsos.
- Etiqueta válida: `^v[0-9]+\.[0-9]+\.[0-9]+$` (regex exacta del diseño).
- Imagen: `IMAGE_REGISTRY_REPO=ghcr.io/jpparedesm9/aulasvirtualesv2-backend`. Cuenta Cloudflare: `CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83`. Host: usuario `root`; ruta de `deploy.sh` en el CT: `/opt/aulasvirtuales/infra/bin/deploy.sh`; CT `103`.
- Acciones de terceros fijadas por SHA de commit (con un comentario `# vX.Y.Z`). Secretos solo vía `env:`, nunca interpolados en `run:`.
- Nada empuja etiquetas, hace `git push` ni toca producción durante la ejecución del plan.

## Review Focus

1. **Etiqueta o comando hostil** en `SSH_ORIGINAL_COMMAND` (`v1.2.3; reboot`, salto de línea, `v1.2`, `v1.2.3 extra`, `V1.2.3`): se rechaza con exit 2 sin ejecutar nada.
2. **`poll` con desplazamiento inválido** (`-1`, `abc`, vacío) o mayor que el tamaño del registro: error claro (exit 2) o salida vacía con el estado correcto, nunca un volcado del archivo completo ni un fallo opaco.
3. **`start` con un despliegue en marcha:** se niega (exit 3) y **no** trunca el registro del que sigue corriendo.
4. **La sesión `tmux` murió sin escribir `EXIT=`:** `poll` devuelve 12 y el job falla, en vez de esperar para siempre; el cliente tiene además un tope de espera.
5. **Migración `breaking` pendiente:** `deploy.sh` pregunta y, con la entrada cerrada, aborta; el registro termina con `EXIT=` distinto de cero y el job falla con un mensaje que manda a desplegar a mano.

---

## File Structure

| Archivo | Responsabilidad |
| --- | --- |
| `infra/ci/av-deploy-ci.sh` | **Host.** Orden forzada de la llave SSH: valida `start`/`poll` y gestiona la sesión `tmux` y el registro. |
| `infra/ci/deploy-remote.sh` | **Runner.** `start` + bucle `poll` por SSH; traduce los códigos de salida a éxito/fallo del job. |
| `infra/ci/test/av-deploy-ci_test.sh` | Pruebas de ambos scripts con `pct`, `tmux` y `ssh` falsos. |
| `.github/workflows/release.yml` | Los cuatro jobs: `meta`, `image`, `backend`, `workers`. |
| `docs/deploy.md`, `CHANGELOG.md`, `memory/…` | Runbook de instalación en el host, entrada de versión, ADR, estado y aprendizajes. |

---

### Task 1: Script del host `av-deploy-ci.sh`

**Files:**
- Create: `infra/ci/av-deploy-ci.sh`
- Test: `infra/ci/test/av-deploy-ci_test.sh`

**Interfaces:**
- Produces (protocolo que consume la Tarea 2): el script lee `SSH_ORIGINAL_COMMAND`.
  - `start vX.Y.Z [dry-run]` → exit 0 e imprime `iniciado <tag>`; lanza en una sesión `tmux` desatendida `"$PCT" exec "$CT_ID" -- "$DEPLOY_SH" <tag> --yes` (con `dry-run`: `--dry-run` en lugar de `--yes`), con la entrada cerrada (`</dev/null`), añadiendo al registro la salida y al final la línea `EXIT=<código>`.
  - `poll vX.Y.Z <desplazamiento>` → imprime los bytes del registro desde ese desplazamiento (base 0) y sale con 0 (en marcha), 10 (terminó con `EXIT=0`), 11 (terminó con otro código) o 12 (sin `EXIT=` y la sesión ya no existe).
  - Exit 2 = orden o argumentos no válidos; 3 = ya hay un despliegue en marcha; 4 = no hay registro de esa etiqueta.
- Entorno para pruebas, con estos valores por defecto: `PCT=pct`, `TMUX=tmux`, `CT_ID=103`, `DEPLOY_SH=/opt/aulasvirtuales/infra/bin/deploy.sh`, `STATE_DIR=/var/lib/av-deploy-ci` (registro `<STATE_DIR>/<tag>.log`), `SESSION=av-deploy`.
- Se puede cargar con `source` (las pruebas lo hacen): solo ejecuta `main` si es el script principal.

- [ ] **Step 1: Escribir las pruebas que fallan** en `infra/ci/test/av-deploy-ci_test.sh`. Arnés: directorio temporal; `pct` falso que ejecuta lo que sigue a `--` y anota la llamada; `tmux` falso (`has-session` según un archivo de marca; `new-session -d -s <n> <cmd>` crea la marca, ejecuta `<cmd>` con `sh -c` de forma síncrona y la borra, salvo con `FAKE_TMUX_HANG=1`, que solo crea la marca); `deploy.sh` falso configurable (`FAKE_DEPLOY_EXIT`; `FAKE_DEPLOY_ASK=1` lee una línea de la entrada). Escenarios, cada uno con su `t`:
  - `valid_tag` acepta `v1.2.3` y `v10.0.12`; rechaza `v1.2`, `1.2.3`, `V1.2.3`, `v1.2.3;id`, `v1.2.3 x`, `v1.2.3` seguido de salto de línea y otra línea.
  - `start v2.19.0` con deploy falso exit 0: exit 0, stdout `iniciado v2.19.0`, el registro termina con `EXIT=0`, la llamada anotada es `exec 103 -- <DEPLOY_SH> v2.19.0 --yes`.
  - `start v2.19.0 dry-run`: la llamada lleva `--dry-run` y no `--yes`.
  - `start` con `FAKE_DEPLOY_EXIT=7`: el registro termina con `EXIT=7`.
  - `start` con `FAKE_DEPLOY_ASK=1`: el deploy falso lee la entrada cerrada, falla y el registro termina con `EXIT=` distinto de 0 (Review Focus 5).
  - `start` con la marca de sesión presente: exit 3 y el registro anterior queda byte a byte igual (Review Focus 3).
  - `poll v2.19.0 0` tras un deploy exitoso: exit 10 y la salida contiene el texto del deploy; tras `EXIT=7`: exit 11.
  - `poll` con `FAKE_TMUX_HANG=1` y registro sin `EXIT=`: exit 0 (en marcha); sin la marca de sesión y sin `EXIT=`: exit 12 (Review Focus 4).
  - `poll v2.19.0 <N>` devuelve solo los bytes posteriores a N: `wc -c` de la salida = tamaño − N; con N mayor que el tamaño: salida vacía y el estado que corresponda.
  - `poll` sin registro: exit 4. `poll v2.19.0 -1`, `abc` y vacío: exit 2 (Review Focus 2).
  - Orden desconocida (`ls`, `start` sin etiqueta, `poll` sin desplazamiento, vacía) y `SSH_ORIGINAL_COMMAND` ausente: exit 2 y el `pct`/`tmux` falsos **no** se invocan (Review Focus 1).
  - `bash -n` del script.

- [ ] **Step 2: Ejecutar y ver que falla** — `bash infra/ci/test/av-deploy-ci_test.sh`; esperado: FAIL por `av-deploy-ci.sh` inexistente.

- [ ] **Step 3: Implementar `infra/ci/av-deploy-ci.sh`** con las funciones `valid_tag <texto>` (0/1; regex exacta con `LC_ALL=C` y rechazo de cualquier salto de línea), `cmd_start <tag> [dry-run]`, `cmd_poll <tag> <desplazamiento>` y `main` (parte `SSH_ORIGINAL_COMMAND` por espacios y exige el número exacto de argumentos). Valida **todo** antes de ejecutar nada. `start`: comprueba `has-session`, crea `STATE_DIR` (modo 700), trunca el registro con una línea `INICIO <tag> <fecha UTC>` y compone la orden de `tmux` solo con valores ya validados (etiqueta por regex; el resto, constantes). `poll`: `tail -c +$((N+1))` del registro; el estado sale de la última línea que empiece por `EXIT=`. Mensajes de error en español, a stderr.

- [ ] **Step 4: Ejecutar y ver que pasa** — `bash infra/ci/test/av-deploy-ci_test.sh`; esperado: `Resultado (av-deploy-ci_test): N PASS, 0 FAIL`.

- [ ] **Step 5: Commit** — `git add infra/ci && git commit` con el mensaje `feat(infra): orden forzada para desplegar desde GitHub Actions` y el trailer `Co-Authored-By`.

---

### Task 2: Cliente del runner `deploy-remote.sh`

**Files:**
- Create: `infra/ci/deploy-remote.sh`
- Modify: `infra/ci/test/av-deploy-ci_test.sh` (nuevos escenarios, mismo archivo)

**Interfaces:**
- Consumes: el protocolo de la Tarea 1.
- Produces: `infra/ci/deploy-remote.sh <etiqueta> [dry-run]`. Entorno: `DEPLOY_SSH` (obligatoria; prefijo del comando SSH, p. ej. `ssh -i … root@host`), `POLL_SECONDS` (defecto 10), `MAX_WAIT_SECONDS` (defecto 2700), `SSH_FAILURES_MAX` (defecto 5). Exit 0 solo si el despliegue terminó con `EXIT=0`; 1 en cualquier otro caso; 2 si la etiqueta o `DEPLOY_SSH` no son válidas. Imprime el registro del servidor a medida que llega.

- [ ] **Step 1: Añadir las pruebas que fallan.** Un `ssh` falso (usado como `DEPLOY_SSH="$TMP/fake-ssh"`) que ejecuta `SSH_ORIGINAL_COMMAND="$*" bash av-deploy-ci.sh` contra el `pct`/`tmux` falsos de la Tarea 1, con `POLL_SECONDS=0`. Escenarios:
  - Despliegue exitoso: exit 0 y la salida contiene el texto del deploy falso.
  - `EXIT=7`: exit 1 y el mensaje menciona `docs/deploy.md §6.5` y «a mano».
  - Sesión desaparecida sin `EXIT=` (código 12): exit 1.
  - `FAKE_TMUX_HANG=1` con `MAX_WAIT_SECONDS=1`: exit 1 con el aviso de que el despliegue **puede seguir en marcha** en el servidor.
  - `start` rechazado (exit 3): exit 1 sin entrar en el bucle.
  - `ssh` falso que falla (255) más de `SSH_FAILURES_MAX` veces seguidas: exit 1; si falla solo 2 veces y luego responde: exit 0 (los cortes transitorios no matan el job).
  - Etiqueta no válida o `DEPLOY_SSH` vacía: exit 2 sin llamar a `ssh`.
  - El desplazamiento avanza: ningún byte del registro se imprime dos veces (comparar la salida con el registro).

- [ ] **Step 2: Ejecutar y ver que falla** — mismo comando que la Tarea 1; esperado: FAIL por `deploy-remote.sh` inexistente.

- [ ] **Step 3: Implementar `infra/ci/deploy-remote.sh`.** Valida la etiqueta con la misma regex; ejecuta `start`; bucle `poll` que captura la salida en un archivo temporal, cuenta bytes con `wc -c` y avanza el desplazamiento; mapea 10 → 0, 11 y 12 → 1 con mensaje en español, 255 → reintento hasta `SSH_FAILURES_MAX`, cualquier otro → 1. Respeta `MAX_WAIT_SECONDS` sin intentar parar el despliegue remoto.

- [ ] **Step 4: Ejecutar y ver que pasa** — `bash infra/ci/test/av-deploy-ci_test.sh`; esperado: 0 FAIL.

- [ ] **Step 5: Commit** — `feat(infra): cliente del runner que sigue el despliegue por SSH`.

---

### Task 3: Workflow `release.yml`

**Files:**
- Create: `.github/workflows/release.yml`

**Interfaces:**
- Consumes: `infra/ci/deploy-remote.sh <tag> [dry-run]`, `infra/bin/release.sh <tag> [--dry-run]` y los scripts `pnpm` de `frontend`, `media-worker` y `scorm-worker`.
- Secretos que espera (los crea el operador): `DEPLOY_SSH_KEY`, `DEPLOY_SSH_KNOWN_HOSTS`, `DEPLOY_SSH_HOST` (solo nombre o IP; el usuario `root` va fijo en el workflow), `CLOUDFLARE_API_TOKEN`; Environment `production` con revisor obligatorio.

- [ ] **Step 1: Escribir el workflow.**
  - Disparadores: `push` de etiquetas `v*.*.*` y `workflow_dispatch` con `tag` (obligatoria) y `dry_run` (booleana, defecto `true`). `permissions: {}` global; `concurrency: { group: deploy, cancel-in-progress: false }`.
  - **`meta`** (sin Environment): resuelve `tag` (`inputs.tag` o `github.ref_name`) y `dry_run` (la del `workflow_dispatch`; siempre `false` en un `push` de etiqueta) y los expone como salidas. Falla si la etiqueta no cumple la regex o si su commit no es ancestro de `origin/main` (`fetch-depth: 0`, `git merge-base --is-ancestor`). Los valores de entrada van por `env:`, no interpolados.
  - **`image`** (needs `meta`; permisos `contents: read`, `packages: write`): `actions/checkout` de `refs/tags/<tag>` con `fetch-depth: 0`, `docker/setup-buildx-action`, `docker/login-action` en `ghcr.io` con `github.actor` y `GITHUB_TOKEN`, y `infra/bin/release.sh <tag>` (con `--dry-run` si `dry_run`) con `IMAGE_REGISTRY_REPO`.
  - **`backend`** (needs `image`; `environment: production`; `contents: read`): checkout de la etiqueta; escribe la llave en `~/.ssh/deploy_key` (modo 600) y `known_hosts` desde los secretos; define `DEPLOY_SSH="ssh -i ~/.ssh/deploy_key -o IdentitiesOnly=yes -o StrictHostKeyChecking=yes -o BatchMode=yes -o ServerAliveInterval=30 root@$DEPLOY_SSH_HOST"`; ejecuta `infra/ci/deploy-remote.sh <tag>` (con `dry-run` si `dry_run`); un paso final `if: always()` borra la llave.
  - **`workers`** (needs `backend`; `if: needs.meta.outputs.dry_run != 'true'`; `environment: production`; `contents: read`): `pnpm/action-setup` (versión desde `packageManager`), `actions/setup-node` con Node `24` y caché de pnpm; con `CLOUDFLARE_ACCOUNT_ID` y `CLOUDFLARE_API_TOKEN` en `env:`, en `frontend`: `pnpm install --frozen-lockfile`, `pnpm cf:build`, `pnpm cf:deploy:public`, `pnpm cf:deploy:admin`; luego en `media-worker` y `scorm-worker`: `pnpm install --frozen-lockfile && pnpm run deploy` (misma secuencia que `make deploy-workers`).
  - Fijar cada acción por SHA: `gh api repos/<dueño>/<repo>/commits/<etiqueta> --jq .sha`, con el comentario `# <etiqueta>`.

- [ ] **Step 2: Validar.** `docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:latest` (o `brew install actionlint && actionlint`); esperado: sin salida y exit 0. Además `grep -n 'secrets\.' .github/workflows/release.yml` debe listar solo líneas bajo `env:` o `with:`, ninguna dentro de un `run:`.

- [ ] **Step 3: Commit** — `feat(ci): workflow de despliegue por etiqueta (imagen, backend y Workers)`.

---

### Task 4: Documentación, registro de cambios y memoria

**Files:**
- Modify: `docs/deploy.md` (nueva subsección §6.5.6), `CHANGELOG.md` («Sin publicar»), `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/decisions/README.md`
- Create: `memory/decisions/0141-despliegue-con-github-actions.md` (siguiente número libre; comprobar con `ls memory/decisions`)

**Interfaces:**
- Consumes: todo lo anterior; el runbook cita los nombres exactos de secretos, rutas y códigos de salida.

- [ ] **Step 1: `docs/deploy.md` §6.5.6 «Despliegue con GitHub Actions».** Contenido: (a) instalar en el host, una vez, `av-deploy-ci.sh` en `/usr/local/sbin/` (modo 755, dueño root), `apt install tmux` y `install -d -m 700 /var/lib/av-deploy-ci`; (b) generar la llave (`ssh-keygen -t ed25519 -N '' -C aulasvirtuales-actions`), añadir la pública a `/root/.ssh/authorized_keys` con el prefijo `command="/usr/local/sbin/av-deploy-ci.sh",restrict` y probar que `ssh … ls` es rechazado; (c) secretos, Environment `production` con revisor y acceso del paquete GHCR (`Manage Actions access`); (d) obtener `DEPLOY_SSH_KNOWN_HOSTS` con `ssh-keyscan` y **verificar la huella** contra la del host antes de guardarlo; (e) cómo aprobar, seguir un fallo y desplegar a mano si hay migraciones `breaking` (`EXIT≠0` tras la pregunta); (f) el ensayo con `workflow_dispatch` y `dry_run=true` antes de la primera etiqueta real; (g) el aviso de que el primer despliegue de la versión que trae esto corre el `deploy.sh` anterior; (h) el camino manual sigue valiendo como emergencia.

- [ ] **Step 2: `CHANGELOG.md`**, bajo «Sin publicar»: una línea `infra:` que describa el workflow y el script del host, y que no hay migración ni variables nuevas en el servidor. Debe incluir la frase «Sin verificar» mientras no se haya corrido contra GitHub y el servidor reales.

- [ ] **Step 3: Memoria** (skill `obsidian:obsidian-markdown`; wikilinks y properties `tipo`, `estado`, `fecha`, `tags`): ADR 0141 con la decisión (ruta A, `tmux` en el host, `from=` descartado y por qué), su fila en `decisions/README.md`, el cambio en `estado-actual.md` (campo `actualizado: 2026-11-22`) y una entrada en `aprendizajes.md`.

- [ ] **Step 4: Verificar.** `grep -n "6.5.6" docs/deploy.md`, y que los nombres de secretos del runbook coinciden con los del workflow: `grep -oh 'DEPLOY_SSH[A-Z_]*\|CLOUDFLARE_API_TOKEN' docs/deploy.md .github/workflows/release.yml | sort -u`; esperado: el mismo conjunto en ambos archivos.

- [ ] **Step 5: Commit** — `docs(despliegue): runbook y ADR del despliegue con GitHub Actions`.

---

## Autorrevisión

- **Cobertura del diseño:** workflow de tres jobs más `meta` (T3), orden forzada y protocolo (T1), cliente (T2), secretos, Environment, GHCR y `known_hosts` (T3, T4), `--dry-run` en Actions (T3 con `workflow_dispatch`), documentación y CHANGELOG (T4), migraciones `breaking` (T1 y T2). `from=` sigue descartado.
- **Desviación del diseño, decisión mía:** `tmux` corre en el host y llama a `pct exec`; el diseño decía «en el CT 103, dentro de `tmux`». Deja el registro donde `poll` lo lee sin otro `pct exec`, y el despliegue sigue sin depender de la conexión SSH.
- **Añadido sobre el diseño:** el job `meta` (valida la etiqueta y que esté en `main`) y `workflow_dispatch` con `dry_run`, necesarios para el ensayo que el diseño pide.
- **Consistencia de nombres:** códigos de salida 0/10/11/12/2/3/4, `DEPLOY_SSH`, `deploy-remote.sh` y `av-deploy-ci.sh` iguales en las cuatro tareas.
