# Aprobación del despliegue en el host — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Que un `start` real del despliegue por Actions exija una aprobación creada por el operador en el host, y que el cliente espere esa aprobación.

**Architecture:** El script del host gana un modo de administración (`approve`) alcanzable solo con argumentos de línea de comandos (la llave de CI no los puede aportar) y una comprobación de aprobación vigente, de un solo uso, en `start` real (código 6). El cliente del runner reintenta `start` ante el 6 hasta un tope de espera.

**Tech Stack:** bash 3.2 (Mac y host Debian), GitHub Actions, OpenSSH, tmux.

**Spec:** `docs/superpowers/specs/2026-11-22-aprobacion-en-el-host-diseno.md` (complementa `2026-11-22-despliegue-con-github-actions-diseno.md`).

## Global Constraints

- No se modifican `deploy.sh`, `release.sh`, `rollback.sh`, `backend/Dockerfile` ni nada en `infra/bin/`.
- Comentarios de código en inglés (formato Natural Docs); mensajes de usuario, documentación y bóveda Obsidian en español.
- bash 3.2 (sin `mapfile`, sin `${var,,}`); validadores con `LC_ALL=C`; pruebas con locale UTF-8 y el estilo de `infra/ci/test/av-deploy-ci_test.sh` (función `t`, línea final `Resultado (av-deploy-ci_test): N PASS, M FAIL`). Línea base: 37 PASS, 0 FAIL.
- Etiqueta válida: `^v[0-9]+\.[0-9]+\.[0-9]+$`. Códigos del host ya existentes: 0, 1, 2, 3, 4, 5, 10, 11, 12; el nuevo es **6**.
- Marcador de fin del registro: `AV_DEPLOY_CI_EXIT=`. Servidor tmux propio: `tmux -L av-deploy-ci -f /dev/null`, sesión `av-deploy`, variable `TMUX_BIN`.
- Valores por defecto: aprobación 60 minutos (rango 1 a 240), uso único; espera del cliente `APPROVAL_WAIT_SECONDS=1200`; `timeout-minutes` de `backend`: 90.
- Nada empuja etiquetas, hace `git push` ni toca producción durante la ejecución del plan.

## Review Focus

1. **Argumentos con `SSH_ORIGINAL_COMMAND` definida:** `approve` jamás debe ejecutarse (ni siquiera con `SSH_ORIGINAL_COMMAND` vacía pero definida); la llave de CI no puede crear aprobaciones.
2. **Aprobación caducada, malformada o de otra etiqueta:** se trata como ausente (6), sin crear sesión, registro ni consumir nada.
3. **Consumo:** una aprobación se borra solo tras un `new-session` exitoso; los rechazos 3, 5 y 1 no la consumen; un segundo `start` con la misma aprobación vuelve a dar 6.
4. **Etiqueta o minutos hostiles en `approve`** (`v1.2.3;id`, `0`, `241`, `-5`, `abc`, `99999999999999`, salto de línea): salida 2 sin crear archivo.
5. **El cliente no entra en bucle infinito ni mata el despliegue:** ante 6 espera hasta `APPROVAL_WAIT_SECONDS` y sale 1 diciendo que **no** se inició; cuando aparece la aprobación continúa con el seguimiento normal sin imprimir bytes repetidos.

---

### Task 1: Aprobación en el script del host

**Files:**
- Modify: `infra/ci/av-deploy-ci.sh`
- Test: `infra/ci/test/av-deploy-ci_test.sh`

**Interfaces:**
- Produces: `approve <etiqueta> [minutos]` (solo por argumentos y con `SSH_ORIGINAL_COMMAND` sin definir); `start` real exige aprobación y sale con **6** si falta; archivo `<STATE_DIR>/approvals/<etiqueta>` con una línea (instante de caducidad, segundos Unix); variable de entorno `APPROVALS_DIR` (defecto `$STATE_DIR/approvals`); función de reloj sustituible en pruebas.
- Consumes: la estructura existente (`valid_tag`, `cmd_start`, `main`, códigos y marcador).

- [ ] **Step 1: Escribir las pruebas que fallan.** Todas las pruebas existentes que hacen un `start` real deben crear antes una aprobación vigente (añade un ayudante del arnés para eso) para seguir pasando. Escenarios nuevos:
  - `start` real sin aprobación: exit 6, mensaje en stderr con `approve <etiqueta>`, `pct`/`tmux` y el registro **no** tocados.
  - `approve v2.19.0` por argumentos: exit 0, stdout `aprobada v2.19.0 hasta …`, archivo creado con modo 600 en un directorio 700, contenido = una línea numérica futura (minutos por defecto 60; con `5` ≈ 5 min).
  - `approve` luego `start`: arranca, el archivo desaparece; un segundo `start` (con la sesión terminada) vuelve a dar 6.
  - Aprobación caducada (redefine la función de reloj), malformada (texto, vacío) y de otra etiqueta: 6.
  - No se consume en rechazos: con aprobación vigente, `start` con degradación (5), con sesión en marcha (3) y con fallo de `new-session` (1) deja el archivo.
  - `start … dry-run` sin aprobación: no pide ni consume nada (comportamiento previo intacto).
  - Hostiles: `approve v1.2.3;id`, `v1.2`, minutos `0`, `241`, `-5`, `abc`, `99999999999999`, y un argumento con salto de línea: exit 2 y ningún archivo en `approvals/`.
  - Con `SSH_ORIGINAL_COMMAND` definida (incluso vacía) y argumentos `approve v2.19.0`: exit 2 y **ningún** archivo creado (Review Focus 1). Sin `SSH_ORIGINAL_COMMAND` y sin argumentos: exit 2 (como hoy).
  - Un solo argumento no reconocido (p. ej. `ls`) en modo administración: exit 2.
  - `bash -n`.

- [ ] **Step 2: Ejecutar y ver que falla** — `bash infra/ci/test/av-deploy-ci_test.sh`; esperado: FAIL en los escenarios nuevos.

- [ ] **Step 3: Implementar en `infra/ci/av-deploy-ci.sh`:** `now_epoch` (envuelve `date +%s`, sustituible), `approval_file <etiqueta>`, `approval_valid <etiqueta>` (0/1), `cmd_approve <etiqueta> [minutos]`, el modo de administración en `main` (solo si `SSH_ORIGINAL_COMMAND` está sin definir —usa `${SSH_ORIGINAL_COMMAND+x}`— y hay argumentos), la comprobación en `cmd_start` (real; después de validar y **antes** de la guarda de degradación, el registro y `tmux`; mensaje con el comando exacto; código 6) y el consumo tras `new-session` exitoso. Actualiza la lista de códigos del comentario de cabecera y la ruta de instalación en comentarios si hace falta. Mensajes en español, comentarios en inglés.

- [ ] **Step 4: Ejecutar y ver que pasa** — misma orden; esperado 0 FAIL y salida limpia.

- [ ] **Step 5: Commit** — `feat(infra): el script del host exige una aprobación del operador para desplegar` con el trailer `Co-Authored-By`.

---

### Task 2: El cliente espera la aprobación; workflow

**Files:**
- Modify: `infra/ci/deploy-remote.sh`, `infra/ci/test/av-deploy-ci_test.sh`, `.github/workflows/release.yml`

**Interfaces:**
- Consumes: el código 6 de `start` (Tarea 1).
- Produces: variable `APPROVAL_WAIT_SECONDS` (defecto 1200, entero positivo; inválida → exit 2); comportamiento: ante 6 reintenta `start` cada `POLL_SECONDS`; muestra el mensaje del servidor la primera vez y cada 60 s; al agotarse sale 1 con «no se inició».

- [ ] **Step 1: Escribir las pruebas que fallan** (el `ssh` falso del arnés ejecuta el script del host real con `pct`/`tmux` falsos; añade a su configuración un modo que aprueba tras N intentos de `start`):
  - Sin aprobación y `APPROVAL_WAIT_SECONDS=1` con `POLL_SECONDS=0`: exit 1, el mensaje contiene `approve` y «no se inició», el registro del host no existe y `pct`/`tmux` no se invocaron.
  - Aprobación que aparece en el 3.er intento: exit 0, el log completo se imprime una vez, sin bytes repetidos (`cmp` con el registro del host).
  - El mensaje del servidor se muestra al menos una vez (stderr) y no se repite en cada reintento (con `POLL_SECONDS=0` el control de 60 s se prueba reduciendo el intervalo por variable, o verificando que el contador de mensajes es menor que el de reintentos).
  - `APPROVAL_WAIT_SECONDS` inválido (`abc`, `0`, negativo): exit 2 sin llamar a `ssh`.
  - Los demás códigos de `start` (3, 5, 1, 255) se comportan como antes (pruebas existentes siguen pasando; adapta las que hacían `start` real para que el arnés apruebe antes).

- [ ] **Step 2: Ejecutar y ver que falla** — `bash infra/ci/test/av-deploy-ci_test.sh`.

- [ ] **Step 3: Implementar `deploy-remote.sh`** (bucle de reintento solo para el 6; tope en segundos por `APPROVAL_WAIT_SECONDS`, contados con el tiempo transcurrido real o por iteraciones × `POLL_SECONDS`, de forma que `POLL_SECONDS=0` no cuelgue: usa un tope de iteraciones razonable además del tiempo). Comentarios en inglés, mensajes en español.
  **Workflow:** en `.github/workflows/release.yml` sube `timeout-minutes` de `backend` a 90 y corrige los comentarios que atribuyen una aprobación al Environment (los jobs `backend` y `workers` siguen con `environment: production` para secretos y restricción de ramas/etiquetas); no cambies nada más.

- [ ] **Step 4: Validar** — `bash infra/ci/test/av-deploy-ci_test.sh` (0 FAIL, salida limpia) y `docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:latest` (sin salida, exit 0; si Docker no responde, dilo explícitamente); repite `grep -n 'secrets\.' .github/workflows/release.yml` (solo bajo `env:`/`with:`).

- [ ] **Step 5: Commit** — `feat(ci): el cliente espera la aprobación del operador en el host`.

---

### Task 3: Documentación y memoria

**Files:**
- Modify: `docs/deploy.md` (§6.5.6), `CHANGELOG.md`, `memory/decisions/0141-despliegue-con-github-actions.md`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `docs/superpowers/specs/2026-11-22-despliegue-con-github-actions-diseno.md` (una nota al inicio que apunte a la corrección)

**Interfaces:**
- Consumes: el comportamiento real de las Tareas 1 y 2 (léelos antes de escribir; nada de memoria).

- [ ] **Step 1: Runbook §6.5.6.** Cambios: la aprobación es del **host** (no hay *Required reviewers* en repos privados con Pro: explica el hallazgo y que no se pudo verificar en la documentación de GitHub); retira «dos aprobaciones» y «espera tu aprobación» de los jobs; añade el paso «reinstalar el script en el host» (la copia anterior no tiene `approve`: repite el `scp` y comprueba el hash), la operación (`ssh root@host '/usr/local/sbin/av-deploy-ci.sh approve vX.Y.Z [min]'` antes o después de empujar la etiqueta; caduca en 60 min por defecto; uso único; la espera del cliente es de 20 min), el código 6 en la tabla, un ensayo sin aprobación y qué pasa si se agota la espera («Re-run failed jobs» y aprobar de nuevo), y que `image` sigue publicando sin aprobación (riesgo residual). Corrige los pasos del Environment: solo ramas/etiquetas y secretos.
- [ ] **Step 2: CHANGELOG, ADR 0141 (enmienda con fecha: la aprobación pasa al host y por qué; cubre una llave filtrada), estado-actual (qué cambió, estado honesto, pasos del operador) y aprendizajes (el plan Pro no da revisores de Environment en repos privados; el texto de la tarjeta se refiere a PRs; patrón de aprobación en el host con argumentos que la llave no controla).** Mantén «Sin verificar».
- [ ] **Step 3: Verificar** — `grep -rn "Required reviewers\|dos aprobaciones\|segunda aprobación" docs/deploy.md CHANGELOG.md memory/decisions/0141* memory/context/estado-actual.md` solo debe aparecer en contexto histórico o explicativo; `grep -oh 'DEPLOY_SSH_[A-Z_]*\|CLOUDFLARE_API_TOKEN' docs/deploy.md .github/workflows/release.yml | sort -u` igual en ambos; `bash infra/ci/test/av-deploy-ci_test.sh` 0 FAIL.
- [ ] **Step 4: Commit** — `docs(despliegue): la aprobación del despliegue es del host`.

---

## Autorrevisión

- **Cobertura del diseño:** modo `approve` y código 6 (T1), uso único y consumo tras `new-session` (T1), exención del ensayo (T1), espera del cliente (T2), `timeout-minutes` 90 y comentarios (T2), documentación completa (T3).
- **Consistencia:** código 6, `APPROVAL_WAIT_SECONDS`, `APPROVALS_DIR` y `approve <etiqueta> [minutos]` iguales en las tres tareas.
- **Riesgo:** el script del host es el único con permisos; las pruebas fijan que la llave de CI no puede crear aprobaciones (Review Focus 1).
