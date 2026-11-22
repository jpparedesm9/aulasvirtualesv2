---
tipo: adr
estado: aceptada
fecha: 2026-11-22
tags: [decision, infraestructura, despliegue, github-actions, ssh, tmux, seguridad]
---

# ADR-0141: Despliegue con GitHub Actions por SSH con llave restringida

## Contexto
Hoy un despliegue son tres pasos manuales: `make release` en la Mac del operador, `deploy.sh <etiqueta>` dentro de `tmux` en el CT 103 y `make deploy-workers` ([[0139-imagen-del-backend-en-un-registro]] dejó la imagen en un registro y anotó que una integración continua sustituiría a `make release` sin tocar el servidor). Se quiere que empujar `vX.Y.Z` dispare todo, con una aprobación humana antes de tocar producción y sin depender de la Mac ni de su token `write:packages`. Diseño: `docs/superpowers/specs/2026-11-22-despliegue-con-github-actions-diseno.md`; plan: `docs/superpowers/plans/2026-11-22-despliegue-con-github-actions.md`. Esto sustituye a la decisión del 2026-11-04 de no usar GitHub Actions.

## Decisión
- **Ruta A: SSH directo con llave restringida.** El runner entra al puerto 22 del host; `authorized_keys` ata la llave a `command="/usr/local/sbin/av-deploy-ci.sh",restrict`. El script solo acepta `start vX.Y.Z [dry-run]` y `poll vX.Y.Z <desplazamiento>`, valida todo y nunca pasa texto del cliente a una shell.
- **`tmux` en el host, que llama a `pct exec 103 -- deploy.sh`** (el diseño decía «dentro del CT»). El registro queda en `/var/lib/av-deploy-ci/<etiqueta>.log`, donde `poll` lo lee sin otro `pct exec`, y el despliegue sigue sin depender de la conexión SSH (`deploy.sh` exige `tmux` por el `SIGHUP` posterior al punto de no retorno). El `tmux` corre en su propio servidor (`-L av-deploy-ci -f /dev/null`, destino exacto `=av-deploy`) y la última línea es el marcador único `AV_DEPLOY_CI_EXIT=<código>` (una línea `EXIT=` de la salida del deploy no cuenta).
- **`from=` en `authorized_keys` descartado:** los rangos de IP de GitHub son amplios y cambian, y mantener la lista daría falsa seguridad o cortes. El control real es la orden forzada más la aprobación del host (ver la enmienda del 2026-11-22; la aprobación del Environment `production` original no fue posible).
- **Aprobación antes del backend** ~~(Environment `production` con revisor)~~: sustituida por la aprobación del host, ver la enmienda; los **Workers solo corren si el backend terminó sano** (ya no piden su propia aprobación); despliegan siempre los cuatro (equivale a `make deploy-workers WORKERS="media scorm"`). `meta` valida la etiqueta y que esté en `main`.
- **Guarda contra degradaciones (exit 5):** un `start` real lee `APP_VERSION` del `.env` del CT y rechaza una etiqueta anterior a la versión en marcha (se omite si es `latest`, ilegible o ensayo; la misma etiqueta se permite). Volver atrás sigue siendo `rollback.sh`, manual. No se añadió un chequeo de «etiqueta más nueva» en `meta`: un parche de una rama antigua puede ser numéricamente anterior y legítimo; la autoridad es el host.
- **El ensayo compila los Workers:** en `dry_run`, `workers` corre sin el token de Cloudflare y ejecuta `wrangler deploy --dry-run` tras compilar. Aun así, `deploy.sh --dry-run` sale antes del bloqueo y de las comprobaciones previas: el ensayo no cubre el entorno de `pct exec`, `git fetch`, `docker manifest inspect`, `backup.sh`, la entrada cerrada ni que `tmux` sobreviva al SSH; el runbook lista esas comprobaciones del host para la primera ejecución.
- **El camino manual se conserva** como emergencia; las migraciones `breaking` (`deploy.sh` aborta en la pregunta, entrada cerrada) y `rollback.sh` siguen siendo manuales.
- Actions solo orquesta: `release.sh`, `deploy.sh` y los `pnpm cf:*` no cambian.

### Enfoques descartados
- **B. SSH por Cloudflare Tunnel + Access:** más piezas y el puerto 22 sigue abierto igual.
- **C. Runner autoalojado en el CT 103:** el servidor ejecutaría código del repositorio y habría que mantener el runner.

## Consecuencias
- Una llave filtrada **puede lanzar el despliegue de cualquier etiqueta `vX.Y.Z` existente (con imagen publicada) que no sea más antigua que la versión en marcha, solo si el operador creó antes una aprobación del host para esa etiqueta** (enmienda 2026-11-22; el diseño original la dejaba desplegar sin aprobación), y leer los registros; no da una shell ni permite otra orden. La guarda del exit 5 evita volver atrás, no desplegar hacia delante: es un riesgo residual aceptado.
- **Riesgo residual de GHCR:** con *Manage Actions access* en Write, cualquier workflow del repositorio con `packages: write` puede sobrescribir una imagen de release. Se recomienda un ruleset de repositorio de **etiquetas** (*Tag*, no de rama) que restrinja la creación de `v*`, y protección de `main`; la alternativa es un PAT *fine-grained* como secreto del Environment `production` (solo accesible desde `main` y `v*`). Lo decide el operador.
- `PCT`, `DEPLOY_SH`, `STATE_DIR` y `TMUX_BIN` se leen del entorno: son seguras solo si `sshd` no acepta variables de la llave (`AcceptEnv LANG LC_*`, `PermitUserEnvironment no`); el runbook manda comprobarlo.
- `av-deploy-ci.sh` se instala a mano en el host y no se actualiza solo con los despliegues.
- El `deploy.sh` que corre es el del clon en la etiqueta en marcha (mismo aviso que en 0139).
- Hay que restringir el Environment a `main` y `v*`; un `workflow_dispatch` desde otra rama usaría el workflow de esa rama con los secretos. Detalles y límites en `docs/deploy.md` §6.5.6.
- Un tope de espera del cliente no detiene el despliegue del servidor: se mira el registro del host.

## No verificado
Probado solo con dobles: 54 escenarios de `infra/ci/test/av-deploy-ci_test.sh` con `pct`, `tmux` y `ssh` falsos y `actionlint` 1.7.12. **No se ha ejecutado contra GitHub, el host real, `tmux`/`pct` reales ni Cloudflare.** Falta el ensayo (`workflow_dispatch` con `dry_run=true`, una etiqueta existente ≥ v2.18.0 en `main` que no sea la desplegada, desde una rama que contenga `infra/ci/`; el job `backend` usa el commit del workflow y no el de la etiqueta). Las comprobaciones del host de `docs/deploy.md` §6.5.6 paso 6 son de primera ejecución. Empujar una etiqueta nueva no es un ensayo ([[estado-actual]]).

## Enmienda 2026-11-22: la aprobación pasa al host
**Qué cambió.** El diseño original apoyaba la aprobación humana en *Required reviewers* del Environment `production`. Al configurarlo en la cuenta real (cuenta personal con GitHub Pro, repositorio privado) esa sección **no existe** en la página del Environment. La tarjeta del plan Pro dice «Required reviewers in private repos», pero se refiere a las revisiones de *pull requests*, no a los Environments. Por lo que se recuerda de la documentación de GitHub, la aprobación por Environment en repositorios privados exige GitHub Enterprise (**sin verificar** contra la documentación). Sin aprobación, empujar una etiqueta `v*` habría desplegado sin freno.

**Decisión** (elegida por el operador entre A: aprobación en el host, B: solo disparo manual, C: GitHub Enterprise): la aprobación es del **host**. Un `start` real exige una aprobación vigente creada a mano con `av-deploy-ci.sh approve vX.Y.Z [minutos]` en una sesión del host: archivo `/var/lib/av-deploy-ci/approvals/<etiqueta>` (directorio 700, archivo 600), 60 min por defecto (1 a 240), **un solo uso** (se borra al crearse la sesión `tmux`; los rechazos 5, 3 y 1 no la consumen); sin ella, el código 6. El modo `approve` solo existe con `SSH_ORIGINAL_COMMAND` sin definir y con argumentos: la llave de Actions, con `command=` fijo, no puede crearla. El ensayo no la necesita. El cliente espera (reintenta `start` ante el 6) hasta `APPROVAL_WAIT_SECONDS` = 1200 s y, si se agota, sale con 1 diciendo que el despliegue no se inició; `backend` sube a `timeout-minutes: 90`. El Environment `production` se conserva para los secretos y la restricción a `main` y `v*`, **sin revisores**; ya no hay «dos aprobaciones»: hay una, la del host.

**Qué cubre de más.** Una **llave SSH filtrada** ya no puede desplegar por sí sola una etiqueta existente: necesita además una aprobación que solo crea el operador en el host. La aprobación de GitHub nunca habría cubierto ese caso (protegía al workflow, no a la llave suelta).

**Riesgo residual.** `image` sigue publicando en GHCR sin aprobación (puede quedar una imagen que nadie despliega). Sigue vigente el riesgo de GHCR descrito arriba.

Diseño: `docs/superpowers/specs/2026-11-22-aprobacion-en-el-host-diseno.md`; plan: `docs/superpowers/plans/2026-11-22-aprobacion-en-el-host.md` (como el resto de documentos de `docs/`, no son notas del vault; el estado vigente está en [[estado-actual]]). Runbook: `docs/deploy.md` §6.5.6.
