---
tipo: conocimiento
estado: vigente
fecha: 2026-10-07
actualizado: 2026-12-07
tags: [infraestructura, produccion, proxmox, cloudflare, dns, portal-superadmin, respaldos, despliegue, age, restauracion]
---

# Infraestructura de producción

Decisión: [[0021-produccion-ct103-aulasvirtualescloud]]. Despliegue general: `docs/deploy.md`. Despliegue por etiqueta y respaldos: [[0096-despliegue-por-imagenes-y-respaldos-automaticos]] y la sección «Respaldos y despliegue por etiqueta» al final.


## Almacenamiento y Workers sin binding (2026-12-07, en `main`, sin desplegar)

Decisión: [[0150-almacenamiento-independiente-del-proveedor]]; operación: `docs/deploy.md` §59. **Producción sigue hoy con R2 y los Workers desplegados con binding** hasta la fase 1 (tarea 11, manual).

- **Los Workers `aulasvirtuales-media` y `aulasvirtuales-scorm` ya no usan binding R2**: leen el bucket por la API S3 (SigV4, `aws4fetch`) con el secreto **`STORAGE_S3`** (JSON de una línea: endpoint, región, bucket, clave de **solo lectura**, secreta y `pathStyle`), puesto con `pnpm wrangler secret put STORAGE_S3` en cada uno. Sin él responden `503` con `no-store`. Ya no hace falta la misma cuenta de Cloudflare que el bucket.
- **`s3.aulasvirtuales.cloud` pasa a ser un dominio del Worker `aulasvirtuales-media`** (var `PUBLIC_HOST`), no del bucket R2: solo sirve `t/<uuid>/pub/<año>/<uuid>`. Antes de desplegar hay que quitar el dominio del bucket R2 y su registro DNS.
- **La regla WAF «Bloquear objetos privados de R2» se borra en el corte a OVH** (ya no protege nada que no proteja el Worker).
- **Destino:** OVHcloud Object Storage BHS, endpoint `https://s3.bhs.io.cloud.ovh.net`, región `bhs`, estilo de ruta. No tiene políticas de bucket; un solo centro de datos y sin copia en otro sitio (decisión de operación abierta en [[0150-almacenamiento-independiente-del-proveedor]]).
- El bucket de respaldos de la base (`aulasvirtuales-backups`) se queda en R2.

## Servidor
- Host Proxmox Hetzner `94.130.223.29` (`ssh root@94.130.223.29`, solo llave). Acceso al panel por Cloudflare Tunnel en `proxmox.aulasvirtuales.cloud` (no tocar).
- **CT 103 `AulasVirtualesCloud`** (creado por el usuario, 2026-10-07): Ubuntu 22.04, 64 cores, 24 GB RAM, swap 512 MB, **disco 20 GB** (`local:103/vm-103-disk-0.raw`), sin privilegios, `nesting=1` (permite Docker).
- Red: bridge `vmbr2`, **IP pública 188.40.169.110/29**, gateway 188.40.169.104 (el host; NAT de salida). Subred libre restante: .105–.109.
- Estado al recibirlo: instalación limpia, sin Docker ni Caddy, `ufw` inactivo, solo SSH (22) y el listener del módulo kernel `rds_tcp` en 16385 (ver aviso de la skill de Proxmox).
- Los IDs de CT de la skill `proxmox-aulasvirtuales` están desfasados (p. ej. 103 era `Conduccion`, hoy es `conduccion2026` = 115): verificar siempre con `pct list`.

## DNS (zona `aulasvirtuales.cloud`, cuenta Cloudflare Jpparedesm@gmail.com, zone id `7993e2fb60a67bbf7e80386afcdb8d5c`)
| Registro | Destino | Estado |
|---|---|---|
| `api` | A `188.40.169.110` (DNS only) | **hecho**, sirve el backend |
| `s3` | custom domain del bucket **R2** `aulasvirtualescloud` (no apunta al servidor); **tras la fase 1 de [[0150-almacenamiento-independiente-del-proveedor]] será dominio del Worker `aulasvirtuales-media`** | **hecho** (2026-10-07) |
| `@` y `*` | ficticio proxied (A `192.0.2.1`) para que actúe el Worker | **hecho** |
| `admin-api` | A `188.40.169.110` (proxied tras emitir el certificado con nube gris) | **hecho** (portal) |
| `admin` | dominio personalizado del Worker `aulasvirtuales-admin` | **hecho** (portal) |
| `proxmox` | túnel existente | no tocar |

## Cloudflare
- Worker `aulasvirtuales-frontend` desplegado (2026-10-07), rutas `aulasvirtuales.cloud/*` y `*.aulasvirtuales.cloud/*`. Rutas **sin Worker**: lista final en la línea siguiente y en «Portal superadmin» (incluye `admin-api`).
- Secretos del Worker: `API_BASE_URL=https://api.aulasvirtuales.cloud`, `BFF_PROXY_TOKEN` (igual a `PROXY_TOKEN` del backend; no se guarda en el vault).
- Rutas **sin Worker** (excluidas del wildcard): `api`, `s3` (**tras la fase 1 de [[0150-almacenamiento-independiente-del-proveedor]] (`docs/deploy.md` §59), `s3` deja de estar en esta lista**: lo sirve la ruta del Worker `aulasvirtuales-media`, más específica que el wildcard), `proxmox`, `gesadei`, `www`, `assets`, `adminriobamba`, `istriobamba`. Cualquier subdominio proxied nuevo con otro origen debe añadirse aquí (ver [[aprendizajes]], incidente 2026-10-07). `admin-api` se añadió con el portal. `www` queda excluido hasta que la plataforma esté en marcha (su origen anterior devuelve 502).
- El token OAuth de wrangler no tiene permiso de DNS: los registros se crean desde el dashboard.

## Backend desplegado (2026-10-07; el procedimiento cambió el 2026-11-04, ver «Respaldos y despliegue por etiqueta»)
- Ruta en el CT: `/opt/aulasvirtuales` (`backend/` + `infra/`). Compose: `infra/compose.prod.yml` (antes `docker-compose.api.yml`; mismo nombre de proyecto `infra`) + `infra/caddy/Caddyfile.api` (topología Cloudflare: Caddy solo para `api.aulasvirtuales.cloud` con HTTP-01, 2 réplicas de `app` (más `platform-app` ×1 desde el portal, ver «Portal superadmin»), `postgres:17`; sin MinIO ni frontend). `.env` en `/opt/aulasvirtuales/infra/.env` hasta la transición y en `/opt/aulasvirtuales-env/.env` después (600, root; contiene `PROXY_TOKEN` = secreto `BFF_PROXY_TOKEN` del Worker, JWT RSA, contraseñas de BD y admin de plataforma `admin@aulasvirtuales.cloud`).
- Comando (retirado el 2026-11-04): `up -d --build` con el compose de la API y el código subido por `tar | ssh`. Hoy: `infra/bin/deploy.sh <etiqueta>` sobre un clon de solo lectura (`docs/deploy.md` §6.5). **Hasta que el operador haga la transición (`docs/deploy.md` §6.12), el servidor sigue con el procedimiento antiguo.**
- Docker: paquete `docker.io` de Ubuntu con **runc 1.1.15** fijado a mano (`apt-mark hold runc`; original en `/sbin/runc.orig-1.3.4`). Con runc 1.3.x los contenedores no arrancan en este kernel (`ip_unprivileged_port_start permission denied`).
- Seguridad del CT: `ufw` (22, 80, 443), fail2ban (jail sshd), SSH con los valores por defecto de Ubuntu.
- Verificado: `https://api.aulasvirtuales.cloud/actuator/health/readiness` 200; `/internal/*` y `/` dan 404.
- R2 ya no se configura por `.env`: se hace desde el portal (ver «Portal superadmin»). Siguen siendo necesarios en `STORAGE_ORIGINS` de los Workers (CSP) el endpoint R2 y el dominio público; R2 necesita CORS en el bucket para el PUT prefirmado (botón «Preparar bucket»).

## Portal superadmin (2026-10-07)
Decisión: [[0022-portal-superadmin-separado]]. Procedimiento completo: `docs/deploy.md` §6.

- **Hosts:** `admin.aulasvirtuales.cloud` (Worker `aulasvirtuales-admin`, `APP_MODE=admin`; dominio personalizado + ruta específica `admin.aulasvirtuales.cloud/*`) y `admin-api.aulasvirtuales.cloud` (origen `platform-app`, Caddy HTTP-01).
- **Servicios del compose** (`infra/compose.prod.yml`): `app` ×2, `platform-app` ×1 (perfil `prod,platform`), `postgres:17`, `caddy:2`. Disco del CT 103 sigue en 20 GB con dos JVM + Postgres: vigilar ([[backlog]]).
- **`.env` del servidor:** `ADMIN_PROXY_TOKEN` (= secreto `BFF_PROXY_TOKEN` del Worker admin), `SETTINGS_MASTER_KEY`, `PLATFORM_ADMIN_API_ENABLED_APP=false` (cerrado el 2026-10-07).
- **`SETTINGS_MASTER_KEY`:** vive solo en el `.env` del servidor (600, root). **Se debe guardar una copia FUERA del servidor** (gestor de contraseñas): sin ella los secretos de `platform_setting` son irrecuperables. Acción del usuario, PENDIENTE.
- **Cloudflare Access (team `kiwikoders`), 3 apps:** «Portal superadmin» (`admin.`, Allow por correo), «API portal superadmin» (`admin-api.`, política **Service Auth** con el service token `aulasvirtuales-admin-worker` + Allow por correo) y «ACME admin-api» (`admin-api.` ruta `/.well-known/acme-challenge/*`, Bypass Everyone).
- **Workers:** `aulasvirtuales-frontend` (`APP_MODE=public`, `ADMIN_URL`) y `aulasvirtuales-admin` (`APP_MODE=admin`); mismo bundle (`pnpm cf:build`), `pnpm cf:deploy:public` / `pnpm cf:deploy:admin`. Secretos del admin: `API_BASE_URL`, `BFF_PROXY_TOKEN`, `CF_ACCESS_CLIENT_ID`, `CF_ACCESS_CLIENT_SECRET`. `STORAGE_ORIGINS` en ambos = endpoint R2 + `https://s3.aulasvirtuales.cloud`.
- **R2:** bucket `aulasvirtualescloud`, región `auto`, dominio público `https://s3.aulasvirtuales.cloud` (URL de objeto `<base>/<key>`), endpoint `https://9f2195939eccc3a8be1a44f6f3427f83.r2.cloudflarestorage.com`. Configurado desde el portal; claves cifradas en `platform_setting`; la recarga en caliente en `app` funcionó sin reiniciar.
- **Regla WAF personalizada «Bloquear objetos privados de R2» (2026-10-14):** `(http.host eq "s3.aulasvirtuales.cloud" and http.request.uri.path contains "/prv/")` → Bloquear. El dominio público de R2 es todo-o-nada por bucket y servía `t/*/prv/*` sin firma (verificado con un vídeo: 200 antes, 403 después). Solo `pub/` (logos, imágenes de portada) debe leerse por ese host; los GET prefirmados van por el endpoint `r2.cloudflarestorage.com` y no se ven afectados. Ver [[aprendizajes]] (2026-10-14, vídeo S3).
- **Operar:** alta/cambio de ajustes en el portal (Almacenamiento: probar, guardar, preparar bucket) y recarga en `app` en ≤ 30 s. **Rotar la clave maestra:** cambiar `SETTINGS_MASTER_KEY`, recrear `app` y `platform-app` y re-introducir `access_key` y `secret_key` en el portal; mientras tanto se usa el entorno y los tenants no caen.
- **Verificado:** `infra/smoke-admin.sh` con `EXPECT_PLATFORM_CLOSED=1` OK; `/console/tenants` y `/login` del apex dan 404; `gesadei`, `istriobamba`, `www`, `proxmox` sin cambios.

## Respaldos y despliegue por etiqueta (2026-11-04)
Decisión: [[0096-despliegue-por-imagenes-y-respaldos-automaticos]]. Operación: `docs/deploy.md` §6.5 y §6.12, `infra/README.md`, `infra/bin/README.md`. **Escrito y probado con un arnés (Postgres, age y rclone desechables); NADA se ha ejecutado aún en el CT 103, contra el R2 real ni contra Healthchecks:** los campos «última prueba» y «RTO medido» de abajo se rellenan al hacer la puesta en marcha (plan, Tarea 11).

### Qué se respalda, dónde y cuándo
| Qué | Cuándo | Destino | Retención |
|---|---|---|---|
| Base `aulas` (`pg_dump -Fc` como `aulas`, cifrado con `age`) | cada 6 h (minuto 17) y antes de cada despliegue (`pre-deploy-<etiqueta>`) | `/var/backups/aulasvirtuales` (CT) y bucket R2 `aulasvirtuales-backups` (Bucket Lock 35 días, **por verificar** que la cuenta lo ofrece) | local: 1 copia (`KEEP_LOCAL`; 48 h cuando el disco pase a 60 GB); los `pre-deploy-*` no rotan; remoto: **por antigüedad**, no 14/8/6 (el ciclo de vida de R2 no puede hacerlo con nombres planos): regla con prefijo `20` (volcados, manifiestos y `pre-deploy-*`) a N ≥ 35 días (el Bucket Lock) y regla con prefijo `secrets-` a 180 días; las reglas las crea el usuario (`infra/bin/README.md` paso 8). Retención por tipo = objetivo futuro con prefijos `scheduled/`, `pre-deploy/`, `secrets/` |
| Secretos (`.env` con `SETTINGS_MASTER_KEY`, deploy key) en `secrets-<fecha>.tar.age` | con cada respaldo, uno por día | R2 (cifrado solo a la clave del usuario) | 6 meses |
| CT 103 completo | semanal (`vzdump` en modo `suspend`) | Storage Box `u612059` | `keep-last=4` — **pendiente: añadir el CT 103 al job (usuario)** |
| Objetos de R2 | — | — | sin copia por ahora (D4, riesgo documentado) |

- **Objetivos:** RPO 6 h; RTO < 1 h con el servidor sano (medio día si hay que recrear el CT). Alertas: `status.sh` diario 07:00 (disco > 75 %, > 5 GB recuperables, último respaldo > 8 h) y latidos a Healthchecks.io (`jparedes@kiwikoders.com`; segundo contacto abierto).
- **Tareas programadas** (`/etc/cron.d/aulasvirtuales`, `infra/bin/install-cron.sh`): `backup.sh scheduled` cada 6 h; `restore-check.sh` domingos 03:30; `status.sh` diario 07:00; limpieza de imágenes los domingos 04:15 (conserva las 3 últimas `aulasvirtuales/backend`).
- **`restore.sh`:** restaura en `aulas_restoring` y solo si sale bien cambia los nombres en **una transacción** (`aulas` → `aulas_old_<fecha>`), con `ALLOW_CONNECTIONS false` durante el cambio; con fallo conserva `aulas_restoring` e imprime los comandos manuales; usar `STOP_SERVICES=1` en una restauración real; si lo matan en pleno cambio: `ALTER DATABASE aulas WITH ALLOW_CONNECTIONS true;`.

### Cómo se despliega el backend desde `v2.18.0` (registro GHCR)
Orden fijo para cada versión nueva:
1. En la máquina del operador: etiqueta anotada `vX.Y.Z` sobre `main` y `git push origin vX.Y.Z`.
2. En la máquina del operador, desde la raíz del repositorio: `make release TAG=vX.Y.Z`. Publica `ghcr.io/jpparedesm9/aulasvirtualesv2-backend:vX.Y.Z` en capas (dependencias ~104 MB, se suben una vez; código ~5,6 MB por versión). Necesita la sesión `docker login ghcr.io` con el token clásico `write:packages` y Docker Desktop alcanzando Docker Hub.
3. En el CT 103, dentro de `tmux`: `deploy.sh vX.Y.Z --dry-run` y `deploy.sh vX.Y.Z`. Descarga y comprueba la imagen; ya **no compila**. Si se salta el paso 2, aborta antes del respaldo y lo dice.
4. Workers, si cambiaron: `make deploy-workers` desde la máquina del operador, después del backend.

Datos de la puesta en marcha (2026-11-21/22): `IMAGE_REGISTRY_REPO=ghcr.io/jpparedesm9/aulasvirtualesv2-backend` en `/opt/aulasvirtuales-env/.env`; sesión de lectura (token clásico `read:packages`) en `/root/.docker/config.json` del CT 103, fuera del respaldo de secretos; Docker del CT 29.1.3. Publicadas `v2.16.0`, `v2.17.0` y `v2.18.0`. Primer despliegue con los scripts nuevos: `v2.17.0` → `v2.18.0` el 2026-11-22 02:13–02:15 UTC, compilado todavía en el CT (corría el `deploy.sh` de v2.17.0), Flyway V64 sin cambios, API sin servicio ~22 s. Los tokens caducan: al renovarlos, repetir `docker login ghcr.io` en la Mac y en el CT. Paquete privado.

### `deploy.sh <etiqueta>` en una línea por paso
`git fetch --tags` y etiqueta existe → `git checkout -f` (con `umask 022`) → respaldo `pre-deploy-<etiqueta>` (si falla, nada más) → migraciones `breaking`/sin cabecera/no enteras pendientes y confirmación → obtiene la imagen `aulasvirtuales/backend:<etiqueta>`: la **descarga** de `IMAGE_REGISTRY_REPO:<etiqueta>` (publicada antes con `make release TAG=<etiqueta>` en la máquina del operador), comprueba arquitectura y commit y la reetiqueta; `--build` (compila en el servidor) e `--image <tar>` son salidas de emergencia ([[0139-imagen-del-backend-en-un-registro]]; **en marcha desde `v2.18.0`, 2026-11-22 02:15 UTC**, puesta en marcha en `docs/deploy.md` §6.5.5) → `APP_VERSION` en el `.env` (atómico, **punto de no retorno**: sin rollback automático) y recién entonces `.previous` (solo si la versión anterior es una etiqueta git; en el primer despliegue es `latest` y `rollback.sh` no puede deshacerlo: vuelta manual en `docs/deploy.md` §6.12 paso 5) → una réplica de `app` migra y pasa `readiness` → escala a `APP_REPLICAS` → humo **de solo lectura** (no `infra/smoke.sh`, que registra una institución) → Caddy solo si `Caddyfile.api` cambió. Bloqueo `/var/lock/aulasvirtuales-deploy.lock`; ejecutarlo en `tmux`. **El primer despliegue** recrea `postgres` y `caddy` (cambia `logging:`) y la API queda caída durante el canario (~1-2 min): fuera de horario y sin interrumpir. `rollback.sh` decide con el árbol de la etiqueta **destino** y necesita ambas etiquetas en el clon (`git fetch --tags`) y la imagen (local, o descargada del registro si falta).

### Custodia de claves
| Clave | Dónde vive | Qué descifra / protege | Notas |
|---|---|---|---|
| **Clave `age` del usuario** (privada) | **solo** en el gestor de contraseñas; nunca en el servidor | todo: dumps y secretos; la usa `restore.sh` (por stdin) | la pública es `AGE_RECIPIENT` en `/etc/default/aulasvirtuales-backup`. Sin ella no hay restauración real |
| **Clave `age` de verificación** (privada) | servidor, `/etc/aulasvirtuales/age-check.key` (600) | **solo los dumps** (no los secretos); la usa **únicamente** `restore-check.sh` (domingos, sin atender) | la pública es `AGE_RECIPIENT_CHECK`; hay que definirla **antes del primer respaldo**: un dump anterior no lo descifra la verificación |
| **`SETTINGS_MASTER_KEY`** | `.env` del servidor y gestor de contraseñas (copia **pendiente, acción del usuario**) | cifra `platform_setting` y los destinos de retiros dentro de la base; el dump los lleva cifrados | va también en `secrets-<fecha>.tar.age` (solo clave del usuario). Sin ella los ajustes cifrados no se recuperan |

**Compromiso aceptado:** un servidor comprometido puede descifrar los dumps que hay fuera (tiene la clave de verificación), pero ya tiene acceso a la base y al token de R2; la clave privada del *usuario* es la que nunca vive en el servidor, y los secretos solo se cifran a ella.

### Registro (se rellena en la puesta en marcha, plan Tarea 11)
| Dato | Valor |
|---|---|
| Primer `backup.sh manual` correcto y comprobado en el bucket | 2026-11-05 00:31 UTC: correcto en local, sin bucket. **2026-11-15 13:56 UTC: correcto en R2** (`BACKUP_REMOTE=r2:aulasvirtuales-backups`): dump 8,5 MB, manifiesto y `secrets-20261115.tar.age` en el bucket; ambos descifrados en el Mac del usuario con su clave nueva (dump `PGDMP`; tar con `.env` y `deploy_key`) |
| Tamaño de `aulas` y duración del volcado (confirmar o ajustar las 6 h) | volcado cifrado 8,3 MB en 2 s; las 6 h sobran |
| Última prueba de restauración (fecha, quién, desde qué dump) | **2026-11-15 13:57 UTC**, `restore-check.sh` sobre `20261115T135628Z-manual`: Flyway 57 y mismas filas (tenant 2, course 2, asset 10, event 5). Antes: 2026-11-05 00:32 UTC, `restore-check.sh` en producción con la clave de verificación: Flyway 39 y mismas filas (tenant 2, course 2, asset 4, event 4); **no** es la restauración completa cronometrada |
| RTO medido (restauración completa cronometrada; repetir cada trimestre) | _por rellenar_ |
| Primer despliegue con `deploy.sh` (etiqueta, fecha, resultado) | `v1.0.0`, 2026-11-05 00:33–00:41 UTC: imagen construida en el CT, Flyway 39 sin cambios, `app` ×2 + `platform-app` + `postgres` + `caddy` sanos y URLs públicas bien; **el script terminó con error en el humo** (defecto: `jwks.json` sin `Host` de plataforma da 404), corregido en `v1.0.1`; sin rollback automático ni necesidad de él. **Segundo despliegue `v1.0.1`**, 2026-11-05 01:04–01:06 UTC: código 0, humo correcto, `.previous=v1.0.0`, Flyway 39; sin recrear `postgres` (solo `app`, `platform-app` y `caddy` por no haber `sha` guardado). `rollback.sh` real **sin probar** (no tiene `--dry-run`; probarlo cuesta otra caída de 1-2 min). **Tercer despliegue `v1.1.0`** (curso por unidades, primera migración real por `deploy.sh`), 2026-11-05 11:04–11:06 UTC, lanzado con `tmux new -d` y `--yes` (V40 aditiva con cabecera: sin confirmación pendiente): código 0, respaldo `pre-deploy-v1.1.0`, Flyway **V39 → V40**, canario ~22 s, todo sano a los ~70 s, `.previous=v1.0.1`; Workers `510fbf06` (público) y `d289440c` (admin). **`v1.1.1`** (navegación del curso, solo frontend), 2026-11-05 ~16:45 UTC: **sin `deploy.sh`** (el backend no cambió), solo `pnpm cf:build && pnpm cf:deploy:public && pnpm cf:deploy:admin` desde el Mac; humo público correcto (apex 200, `testing` login 200, `/courses` 307 a autenticación, API readiness 200, admin 302). **`v1.2.0`** (precios v2 + cupones por correo, V41 y V42 aditivas), 2026-11-06 14:41–14:43 UTC, `tmux new -d` y `--yes`: código 0, respaldo `pre-deploy-v1.2.0` (local), imagen en 36 s, Flyway **V40 → V42**, canario ~23 s, todo sano a los ~60 s, `.previous=v1.1.5`; Workers `c3737b58` (público) y `02280da1` (admin); humo público correcto. Pendiente del operador: registrar de nuevo el webhook de PayPal (§36) |
| Bucket Lock disponible en la cuenta de Cloudflare (sí/no; si no, segundo bucket en otra cuenta) | **sí** (2026-11-15): regla de 35 días en `aulasvirtuales-backups`, misma cuenta |
| Clave `age` del usuario | **rotada el 2026-11-15**: la anterior (`age1na3u…`) se perdió; nueva creada en el Mac del usuario y guardada en su gestor. Los dumps locales anteriores solo los abre la clave de verificación; los tar de secretos anteriores (solo locales) ya no se pueden abrir |
| rclone en el CT 103 | 1.53.3 de apt, `provider=Other` por variables `RCLONE_CONFIG_R2_*` en `/etc/default/aulasvirtuales-backup` (cargadas con `/root/av-r2-keys.sh`); `/root/.config/rclone/rclone.conf` vacío para silenciar el aviso «Config file not found» |

Volver a [[00-index]] · [[estado-actual]] · [[backlog]]
