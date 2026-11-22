# Aprobación del despliegue en el host — diseño

Fecha: 2026-11-22 · Estado: **aprobado (2026-11-22)** · Complementa y corrige a `2026-11-22-despliegue-con-github-actions-diseno.md`.

## Por qué

El diseño original suponía que el Environment `production` de GitHub exigiría la aprobación del operador (*Required reviewers*) antes de `backend` y `workers`. Comprobado en la cuenta real (repositorio privado en una cuenta personal con GitHub Pro): esa sección **no existe**; por lo que se recuerda de la documentación de GitHub, la aprobación por Environment en repositorios privados exige GitHub Enterprise (sin verificar en la documentación). La tarjeta del plan Pro dice «Required reviewers in private repos» y se refiere a las revisiones de pull requests, no a los Environments. Sin la aprobación, empujar una etiqueta `v*` desplegaría sin freno, y eso rompe el anti-objetivo (c) del diseño original. **Alcance (corrección posterior a la revisión final):** la aprobación del host protege **solo el arranque del backend** (`deploy.sh`); no impide que quien tenga escritura empuje una etiqueta `v*` sobre un commit con el workflow editado (corre el `release.yml` de ese commit) o empuje a una `main` sin proteger y obtenga los secretos del Environment (`CLOUDFLARE_API_TOKEN`, `DEPLOY_SSH_KEY`). El anti-objetivo (c) **no** queda restaurado del todo solo con ella: un ruleset de etiquetas `v*` y la protección de `main` son requisitos previos a guardar los secretos.

## Decisión

La aprobación pasa a ser **del host**, independiente del plan de GitHub. Elegida por el operador entre: A) aprobación en el host, B) solo disparo manual, C) GitHub Enterprise. Efecto añadido: cubre también el caso de una llave SSH filtrada, que la aprobación de GitHub nunca cubría.

## Objetivos

- **Alcance:** solo el arranque del backend; no cubre secretos del Environment expuestos por un workflow editado (ver «Por qué»).
- Un `start` real (no ensayo) solo arranca si el operador creó antes una aprobación vigente para esa etiqueta, desde una sesión suya en el host.
- La llave de Actions no puede crear ni leer aprobaciones.
- El flujo sigue siendo semiautomático: el operador ejecuta un comando de aprobación; lo demás corre solo.

## No objetivos

- Botón de aprobación en GitHub, notificaciones, ni aprobación desde el móvil.
- Cambiar `deploy.sh`, `release.sh`, `rollback.sh` ni el Dockerfile.
- Aprobación para el job `image` (publicar una imagen no despliega nada; riesgo residual ya documentado).

## Diseño

**Host (`infra/ci/av-deploy-ci.sh`).**
- Modo administración: si `SSH_ORIGINAL_COMMAND` **no está definida** y hay argumentos, el script acepta únicamente `approve <etiqueta> [minutos]`. Con `SSH_ORIGINAL_COMMAND` definida (cualquier valor) los argumentos se ignoran: la llave de CI no puede aportar argumentos, porque su `command=` es fijo. Sin orden y sin argumentos sigue saliendo con 2.
- `approve vX.Y.Z [minutos]`: valida la etiqueta (misma regex) y los minutos (entero de 1 a 240; por defecto 60); crea `$STATE_DIR/approvals/<etiqueta>` (directorio modo 700, archivo modo 600, escritura atómica) con una sola línea: el instante de caducidad en segundos Unix. Imprime `aprobada <etiqueta> hasta <fecha UTC>` y sale 0; argumentos no válidos, 2.
- `start` real: tras validar y antes de la guarda de degradación y de tocar el registro o `tmux`, exige una aprobación vigente (archivo existe, contenido numérico, caducidad futura). Si no: código **6** y un mensaje en español que incluye el comando exacto `av-deploy-ci.sh approve <etiqueta>`. La aprobación se **consume** (se borra) solo después de que `new-session` tenga éxito; un rechazo por degradación (5), por despliegue en marcha (3) o un fallo (1) no la consume. `start … dry-run` no la exige ni la consume.
- Una aprobación caducada se trata como ausente.

**Cliente (`infra/ci/deploy-remote.sh`).** Ante el código 6 de `start` no falla: muestra el mensaje del servidor (la primera vez y cada 60 s) y reintenta `start` cada `POLL_SECONDS` hasta `APPROVAL_WAIT_SECONDS` (por defecto 1200, entero positivo). Si se agota: salida 1 con un mensaje que dice que el despliegue **no se inició** y que hay que aprobar y usar «Re-run failed jobs». Los demás códigos de `start` se tratan como hasta ahora.

**Workflow.** `backend` sube `timeout-minutes` de 60 a 90 (20 min de espera + 45 min de despliegue + margen). Se corrigen los comentarios que hablan de aprobación del Environment: el Environment `production` se mantiene para los secretos y la restricción de ramas y etiquetas (`main`, `v*`); no hay revisores.

**Documentación.** Runbook §6.5.6, ADR 0141 (enmienda), CHANGELOG, estado-actual y aprendizajes: la aprobación es del host, tabla de códigos con el 6, nuevos pasos de operación (reinstalar el script en el host, `approve` antes o después de empujar la etiqueta), se retira «dos aprobaciones» y «Required reviewers», y se anota el hallazgo sobre el plan de GitHub.

## Valores por defecto (decididos con el operador)

Aprobación de 60 minutos, uso único; espera del cliente de 20 minutos; cada «Re-run failed jobs» de `backend` pide una aprobación nueva.

## Verificación

Pruebas de shell con `pct`, `tmux` y `ssh` falsos (host y cliente) y `actionlint`. Nada se prueba contra el host real hasta el primer ensayo del operador. Los avisos «Sin verificar» se mantienen.

## Queda para el implementador

Nombres internos de funciones, redacción exacta de los mensajes (en español), y cómo simular el reloj en las pruebas (las pruebas pueden redefinir la función que lee la hora, porque el script se carga con `source`).
