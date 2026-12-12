---
tipo: conocimiento
estado: vigente
fecha: 2026-11-23
tags: [conocimiento, despliegue, flujo-de-trabajo, ci, main, agentes, runbook]
---

# Cómo trabajar y desplegar (para agentes)

Decisión: [[0143-flujo-por-defecto-directo-a-main-y-despliegue-por-etiqueta]]. Mecanismo: [[0141-despliegue-con-github-actions]]. CI y compuerta: [[0142-ci-de-pruebas-en-github-actions]]. Runbook largo: `docs/deploy.md` §6.5.6 y §6.5.7.

## Servidor de producción (desde 2026-12-09)
- **OVH `pve-bhs`, `ssh root@51.222.109.228`** (skill `proxmox-ovh`). El Hetzner `94.130.223.29` ya **no** es producción de AulasVirtuales: no despliegues ni consultes datos allí.
- Mismos contenedores: **CT 103** backend (`pct enter 103`; clon en `/opt/aulasvirtuales`, `.env` en `/opt/aulasvirtuales-env`), **CT 117** Postgres 17 (`pct exec 117 -- su - postgres -c "psql -d aulas"`).
- El `approve` se ejecuta en ese host. Los secretos `DEPLOY_SSH_*` del Environment `production` apuntan a OVH **desde el 2026-12-12** (hasta entonces seguían en el Hetzner: v3.0.0 y el primer intento de v3.1.0 fallaron con `Permission denied (publickey)`; el sshd de OVH no registraba nada, el del Hetzner sí). **Comprueba antes de etiquetar:** `DEPLOY_SSH_HOST=51.222.109.228`, `DEPLOY_SSH_KNOWN_HOSTS` = `ssh-keyscan -t ed25519 51.222.109.228`, `DEPLOY_SSH_KEY` = llave privada con huella `SHA256:ieXJR9vCkEkkS2N4BgkzWRseEhVtQBR18NDN3cow+qE` (copia local en `~/av-deploy-key/deploy_key`; `pbcopy < ~/av-deploy-key/deploy_key`). Si el job `backend` falla por SSH, **busca el intento en el sshd de los dos servidores** (`journalctl -u ssh`; el Hetzner usa hora de Guayaquil) antes de culpar a `authorized_keys`. Con `approve` vigente basta «Re-run failed jobs» del mismo `Release`; no hace falta otra etiqueta. El host está en UTC.
- Con una migración `breaking` el job `backend` de `Release` aborta: se despliega a mano en el CT 103 y luego `make deploy-workers` (`docs/deploy.md` §6.5).

### Receta probada el 2026-12-11 para una migración `breaking` (v3.0.0)
1. Empuja la etiqueta: `Release` publica la imagen (~2 min); su job `backend` falla en 8 s sin tocar nada (esperado) y `workers` no corre.
2. Ensayo: `ssh root@51.222.109.228 'pct exec 103 -- bash -lc "/opt/aulasvirtuales/infra/bin/deploy.sh vX.Y.Z --dry-run"'`.
3. Despliegue real **dentro de `tmux`**: `deploy.sh` lee el `si/no` del terminal, **no** de la entrada estándar (`echo si | deploy.sh` cancela y revierte el árbol). Lanzar `tmux new -d -s deploy '... deploy.sh vX.Y.Z | tee /root/deploy.log'`, esperar el aviso y enviar `tmux send-keys -t deploy si Enter`. Tarda ~2 min en total.
4. Workers desde esta máquina (hay sesión de `wrangler`): `make deploy-workers YES=1 WORKERS="media scorm"` desde un árbol en la etiqueta (despliega también público y admin).
5. Verificar: readiness, portada 200, admin 302, Flyway en el CT 117.

## Reglas cortas
- **Por defecto se trabaja directo a `main`, sin *pull request*,** salvo que el usuario pida otra cosa. Cuando el trabajo está terminado y pasó en local lo que tocaste, **fusionas y empujas a `main` sin preguntar**.
- **Empujar `main` NO despliega.** Solo despliega una **etiqueta `vX.Y.Z`** empujada. Nunca empujes una etiqueta si el usuario no te ordenó desplegar.
- **Una sola espera:** la CI corre sobre `main` (~30 a 40 min si tocas `backend/`), en segundo plano. **Agrupa los commits y empuja una vez**: cada *push* a `main` que toque backend lanza una suite completa y gasta ~40 de los 3000 minutos al mes.
- **Nunca** `--force`, ni saltar o apagar la compuerta de `release.yml`, ni etiquetar con la CI en rojo.
- En esta máquina **no hay `gh`**: GitHub se opera por Chrome (`https://github.com/jpparedesm9/aulasvirtualesv2/actions/workflows/ci.yml?query=branch%3Amain`).

## Trabajo normal (sin desplegar)
1. Termina el cambio y corre en local las pruebas del módulo que tocaste (`make check` para todo; el backend se prueba con `./mvnw -B test -Dtest=…`, con `LC_ALL` en UTF-8; el frontend necesita Node 24).
2. Actualiza con `main` y empuja:
   ```bash
   git fetch origin
   git merge origin/main          # si hay cambios; resuelve conflictos y vuelve a probar lo tocado
   git push origin HEAD:main      # avance rápido; no uses el `main` local (suele ir atrasado)
   ```
3. La CI de ese commit corre sola. Si sale en rojo, **arréglalo hacia delante** (otro commit a `main`) y espera de nuevo. No etiquetes.

## Cuando el usuario dice «despliega» (o «sube a producción», «saca una versión»)
1. **Haz el trabajo normal de arriba** (fusionar y empujar a `main`) si queda algo sin subir. Si había una rama de trabajo, fusiónala a `main` como arriba.
2. **Decide la versión** (`git tag --sort=-v:refname | head -1` da la última; reglas en `CONTRIBUTING.md`): `X` si hay una migración `breaking` o API incompatible; `Y` para funciones nuevas y migraciones `additive`; `Z` para correcciones sin esquema. Una migración `breaking` exige su runbook en `docs/deploy.md`: avisa al usuario antes de seguir.
3. **CHANGELOG:** pasa las líneas de «Sin publicar» a una sección `## vX.Y.Z (YYYY-MM-DD)` y empuja ese commit a `main`. *Truco:* si el commit anterior ya tiene la CI verde, este commit solo toca `CHANGELOG.md` y su CI termina en segundos (los jobs pesados se omiten); es el commit que se etiqueta. **Ojo con la cola:** las ejecuciones de `main` no se cancelan y se encolan por orden (`concurrency`), así que si hay otra en curso la tuya espera a que termine antes de empezar (visto el 2026-11-23: una CI de solo documentación tardó 31 min en total por esperar a otra de 41 min). Empuja el commit del CHANGELOG cuando no haya otra ejecución de `main` en curso.
4. **Espera la CI verde de ese commit exacto** (job `CI en verde`). La compuerta de `release.yml` la exige. Si tarda, dile al usuario cuánto falta y qué commit espera; no puedes dormir largo, así que revisa cuando él te avise.
5. **Pide al usuario el `approve`.** Solo él lo ejecuta, en el host, porque protege el arranque del backend: `/usr/local/sbin/av-deploy-ci.sh approve vX.Y.Z 120` (120 minutos; un solo uso). Detalle en `docs/deploy.md` §6.5.6. **Espera su confirmación.**
6. **Etiqueta y empuja, una etiqueta cada vez** (GitHub no dispara los workflows si empujas más de tres a la vez):
   ```bash
   git tag -a vX.Y.Z -m "vX.Y.Z: resumen" <sha-del-commit-en-main>
   git push origin vX.Y.Z
   ```
7. **Vigila `Actions > Release`:** `meta` (valida la etiqueta y la CI verde) → `image` (~2,5 min) → `backend` (~1,5 min; espera la aprobación hasta 20 min) → `workers` (~3 min; redespliega los cuatro). Si solo falla `workers` (por ejemplo, el token de Cloudflare), «Re-run failed jobs» repite solo ese. Después comprueba la API (*readiness* 200), `https://aulasvirtuales.cloud/` 200 y admin 302.
8. **Memoria:** actualiza `memory/context/estado-actual.md` con la versión desplegada y el commit, y crea un ADR si hubo una decisión nueva.

## Si algo falla
- **`meta` dice que la CI no está en verde** (en curso, en rojo, ausente o la API falló): espera o arregla, y vuelve a lanzar con *Re-run*. No hay atajo para saltarla.
- **CI roja en `main`:** abre el job de backend, mira «Failures» y el artefacto `backend-surefire-reports` (7 días). Si es una prueba inestable, **diagnostícala** (reloj, orden, estado compartido, hilos de fondo); no la reintentes a ciegas ni la desactives. Lecciones en [[aprendizajes]].
- **Etiqueta equivocada o despliegue a medias:** no la borres sin hablar con el usuario; la reversión es `rollback.sh` con la copia `pre-deploy-<etiqueta>` (`docs/deploy.md`).
- **Ensayo:** *Actions > Release > Run workflow* con `dry_run` activado y una etiqueta ya existente (≥ v2.18.0) que no sea la desplegada; no necesita `approve` y la compuerta solo avisa.
