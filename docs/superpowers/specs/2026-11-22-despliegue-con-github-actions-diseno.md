# Despliegue con GitHub Actions — diseño

Fecha: 2026-11-22 · Estado: **aprobado (2026-11-22)** · Rama: `claude/github-actions-deploy-1f9cf9`

> **Corrección (2026-11-22):** la parte de aprobación (Environment con *Required reviewers*, «dos aprobaciones») quedó superada por `2026-11-22-aprobacion-en-el-host-diseno.md`: en un repositorio privado con GitHub Pro el Environment no ofrece revisores, y la aprobación pasa a ser del host (`av-deploy-ci.sh approve`). El resto de este diseño sigue vigente.

## Intención

Hoy un despliegue son tres pasos manuales: `make release TAG=…` en la Mac, `deploy.sh <tag>` dentro de `tmux` en el CT 103 y `make deploy-workers`. Se quiere que **empujar una etiqueta `vX.Y.Z`** dispare todo, con una aprobación humana antes de tocar producción. Motivos: no depender de la Mac del operador (ni de su token clásico `write:packages`), y que el orden «imagen → backend → Workers» sea siempre el mismo.

## Objetivos

- Etiqueta `vX.Y.Z` → imagen en GHCR → (aprobación) → backend en el CT 103 → Workers de Cloudflare.
- Reutilizar `infra/bin/release.sh`, `deploy.sh` y los comandos `pnpm cf:*` tal como están: Actions solo los orquesta.
- Un fallo en cualquier paso detiene los siguientes. Los Workers nunca salen si el backend no quedó sano.

## No objetivos

- Entornos de pruebas/staging, despliegue por rama, ni despliegue automático sin aprobación.
- Cambiar `deploy.sh`, `release.sh` ni el Dockerfile.
- Automatizar las migraciones `breaking`: esas se despliegan a mano, como hoy.
- Sustituir `rollback.sh`; la vuelta atrás sigue siendo manual.

## Anti-objetivos (fracaso aunque «funcione»)

- Una llave SSH de despliegue que, si se filtra, dé una shell root en el host Proxmox.
- Un despliegue a medias por una conexión caída tras el punto de no retorno de `deploy.sh`.
- Que cualquiera con acceso de escritura al repo despliegue sin que el operador apruebe.

## Restricciones

- Host Proxmox `94.130.223.29`, SSH solo con llave en el puerto 22; el backend vive en el CT 103 (`pct exec 103`).
- `deploy.sh` exige `tmux` (un SIGHUP tras el punto de no retorno no se revierte) y pregunta ante migraciones `breaking`.
- `release.sh` compara la etiqueta local con la remota y se niega si la imagen ya existe en el registro.
- `make deploy-workers` usa Node 24 y la cuenta de Cloudflare `9f2195939eccc3a8be1a44f6f3427f83`.
- El paquete GHCR existente se creó con un token personal: para escribir con `GITHUB_TOKEN` hay que darle acceso al repositorio.

## Enfoques considerados

| Enfoque | Resumen | Veredicto |
| --- | --- | --- |
| **A. SSH directo con llave restringida** | El runner entra al puerto 22; `authorized_keys` limita la llave a un script de despliegue. | **Elegido** por el operador. |
| B. SSH por Cloudflare Tunnel + Access | `cloudflared` en el runner, service token. | Más piezas y el puerto 22 sigue abierto igual. |
| C. Runner autoalojado en el CT 103 | El servidor sale a GitHub. | El servidor ejecuta código del repo; hay que mantener el runner. |

## Diseño

### Workflow `.github/workflows/release.yml`

Disparador: `push` de etiquetas `v*.*.*`. Permisos mínimos por job; acciones fijadas por SHA; `concurrency: deploy` sin cancelación en curso.

1. **`image`** (sin aprobación): checkout con `fetch-depth: 0`, comprueba que la etiqueta es `vX.Y.Z` y que su commit está en `main`, `docker/login-action` en `ghcr.io` con `GITHUB_TOKEN` (`packages: write`), buildx y `infra/bin/release.sh <tag>` con `IMAGE_REGISTRY_REPO=ghcr.io/jpparedesm9/aulasvirtualesv2-backend`.
2. **`backend`** (Environment `production`, aprobación obligatoria): instala la llave y el `known_hosts` fijado desde secretos, pide al host `start <tag>`, sigue el registro con `poll` hasta ver la marca final y falla si el código de salida no es 0.
3. **`workers`** (needs `backend`, mismo Environment): Node 24 y pnpm, `pnpm install --frozen-lockfile`, `cf:build`, `cf:deploy:public`, `cf:deploy:admin`, y los Workers `media` y `scorm` desde sus carpetas, con `CLOUDFLARE_API_TOKEN`. Misma secuencia que `make deploy-workers`.

### Entrada restringida al host (`infra/ci/`)

- `infra/ci/av-deploy-ci.sh`: se instala **una vez, a mano, en el host** (p. ej. `/usr/local/sbin/`), fuera del clon del repo para que un commit no pueda alterarlo. Es la única orden que permite la llave.
- En `authorized_keys`: `command="/usr/local/sbin/av-deploy-ci.sh",restrict ssh-ed25519 …`. `restrict` desactiva shell, reenvíos y PTY. No se usa `from=`: el rango de GitHub es amplio y cambia; el control real es la orden forzada y la aprobación del Environment.
- El script lee `SSH_ORIGINAL_COMMAND` y solo acepta `start vX.Y.Z` y `poll vX.Y.Z <desplazamiento>`. La etiqueta se valida con `^v[0-9]+\.[0-9]+\.[0-9]+$` antes de usarla en ningún comando. Cualquier otra cosa sale con error.
- `start`: ejecuta en el CT 103, dentro de una sesión `tmux` desatendida, `deploy.sh <tag> --yes` con la entrada cerrada (`</dev/null`), de modo que una migración `breaking` aborte en la pregunta en lugar de colgarse. Redirige a un registro por etiqueta y escribe `EXIT=<código>` al terminar. Se niega si ya hay un despliegue en marcha.
- `poll`: devuelve los bytes del registro desde el desplazamiento y la marca final si existe. Así una conexión caída no afecta al despliegue, que sigue en `tmux`.
- Aviso: el primer despliegue de la versión que trae este cambio sigue corriendo el `deploy.sh` de la versión anterior (mecánica ya documentada en `docs/deploy.md` §6.5).

### Secretos y ajustes del repositorio (los pone el operador)

- Environment `production` con revisor obligatorio (el operador).
- Secretos: `DEPLOY_SSH_KEY`, `DEPLOY_SSH_KNOWN_HOSTS` (huella del host), `DEPLOY_SSH_HOST`, `CLOUDFLARE_API_TOKEN` (permiso de Workers). Los secretos de los Workers (`BFF_PROXY_TOKEN`, etc.) ya viven en Cloudflare y no pasan por Actions.
- Paquete GHCR: `Manage Actions access` → repositorio con rol de escritura.

### Documentación

`docs/deploy.md` gana una sección «Despliegue con Actions» (instalación del script en el host, secretos, cómo aprobar, cómo seguir un fallo) y `CHANGELOG.md` una entrada. El camino manual (`make release` + `deploy.sh`) se conserva como emergencia.

## Verificación

- `release.sh --dry-run` y `deploy.sh --dry-run` dentro de Actions antes de cualquier ejecución real.
- Pruebas de shell del script del host (etiqueta inválida, orden desconocida, despliegue concurrente, `poll` con y sin marca final) con un `pct`/`tmux` falsos, al estilo de `infra/bin/test/`.
- `actionlint` sobre el workflow.
- **No se empuja ninguna etiqueta ni se toca producción sin un «sí» expreso del operador.** El primer ensayo real es a decisión suya.

## Decisiones del operador

- Alcance: imagen + Workers + SSH al servidor.
- Acceso al servidor: SSH directo con llave restringida (ruta A).

## Queda para quien lo construya

Nombres de los jobs, versiones exactas de las acciones (fijadas por SHA), ubicación y rotación del registro de despliegue en el host, y cuántos segundos espera `poll` entre consultas.
