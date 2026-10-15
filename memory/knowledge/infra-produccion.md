---
tipo: conocimiento
estado: vigente
fecha: 2026-10-07
tags: [infraestructura, produccion, proxmox, cloudflare, dns, portal-superadmin]
---

# Infraestructura de producción

Decisión: [[0021-produccion-ct103-aulasvirtualescloud]]. Despliegue general: `docs/deploy.md`.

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
| `s3` | custom domain del bucket **R2** `aulasvirtualescloud` (no apunta al servidor) | **hecho** (2026-10-07) |
| `@` y `*` | ficticio proxied (A `192.0.2.1`) para que actúe el Worker | **hecho** |
| `admin-api` | A `188.40.169.110` (proxied tras emitir el certificado con nube gris) | **hecho** (portal) |
| `admin` | dominio personalizado del Worker `aulasvirtuales-admin` | **hecho** (portal) |
| `proxmox` | túnel existente | no tocar |

## Cloudflare
- Worker `aulasvirtuales-frontend` desplegado (2026-10-07), rutas `aulasvirtuales.cloud/*` y `*.aulasvirtuales.cloud/*`. Rutas **sin Worker**: lista final en la línea siguiente y en «Portal superadmin» (incluye `admin-api`).
- Secretos del Worker: `API_BASE_URL=https://api.aulasvirtuales.cloud`, `BFF_PROXY_TOKEN` (igual a `PROXY_TOKEN` del backend; no se guarda en el vault).
- Rutas **sin Worker** (excluidas del wildcard): `api`, `s3`, `proxmox`, `gesadei`, `www`, `assets`, `adminriobamba`, `istriobamba`. Cualquier subdominio proxied nuevo con otro origen debe añadirse aquí (ver [[aprendizajes]], incidente 2026-10-07). `admin-api` se añadió con el portal. `www` queda excluido hasta que la plataforma esté en marcha (su origen anterior devuelve 502).
- El token OAuth de wrangler no tiene permiso de DNS: los registros se crean desde el dashboard.

## Backend desplegado (2026-10-07)
- Ruta en el CT: `/opt/aulasvirtuales` (`backend/` + `infra/`). Compose: `infra/docker-compose.api.yml` + `infra/caddy/Caddyfile.api` (topología Cloudflare: Caddy solo para `api.aulasvirtuales.cloud` con HTTP-01, 2 réplicas de `app` (más `platform-app` ×1 desde el portal, ver «Portal superadmin»), `postgres:17`; sin MinIO ni frontend). `.env` en `/opt/aulasvirtuales/infra/.env` (600, root; contiene `PROXY_TOKEN` = secreto `BFF_PROXY_TOKEN` del Worker, JWT RSA, contraseñas de BD y admin de plataforma `admin@aulasvirtuales.cloud`).
- Comando: `cd /opt/aulasvirtuales && docker compose -f infra/docker-compose.api.yml --env-file infra/.env up -d --build`. Actualizar código: re-subir `backend/` e `infra/` por `tar | ssh root@94.130.223.29 'pct exec 103 -- tar xzf - -C /opt/aulasvirtuales'` y repetir el comando.
- Docker: paquete `docker.io` de Ubuntu con **runc 1.1.15** fijado a mano (`apt-mark hold runc`; original en `/sbin/runc.orig-1.3.4`). Con runc 1.3.x los contenedores no arrancan en este kernel (`ip_unprivileged_port_start permission denied`).
- Seguridad del CT: `ufw` (22, 80, 443), fail2ban (jail sshd), SSH con los valores por defecto de Ubuntu.
- Verificado: `https://api.aulasvirtuales.cloud/actuator/health/readiness` 200; `/internal/*` y `/` dan 404.
- R2 ya no se configura por `.env`: se hace desde el portal (ver «Portal superadmin»). Siguen siendo necesarios en `STORAGE_ORIGINS` de los Workers (CSP) el endpoint R2 y el dominio público; R2 necesita CORS en el bucket para el PUT prefirmado (botón «Preparar bucket»).

## Portal superadmin (2026-10-07)
Decisión: [[0022-portal-superadmin-separado]]. Procedimiento completo: `docs/deploy.md` §6.

- **Hosts:** `admin.aulasvirtuales.cloud` (Worker `aulasvirtuales-admin`, `APP_MODE=admin`; dominio personalizado + ruta específica `admin.aulasvirtuales.cloud/*`) y `admin-api.aulasvirtuales.cloud` (origen `platform-app`, Caddy HTTP-01).
- **Servicios del compose** (`infra/docker-compose.api.yml`): `app` ×2, `platform-app` ×1 (perfil `prod,platform`), `postgres:17`, `caddy:2`. Disco del CT 103 sigue en 20 GB con dos JVM + Postgres: vigilar ([[backlog]]).
- **`.env` del servidor:** `ADMIN_PROXY_TOKEN` (= secreto `BFF_PROXY_TOKEN` del Worker admin), `SETTINGS_MASTER_KEY`, `PLATFORM_ADMIN_API_ENABLED_APP=false` (cerrado el 2026-10-07).
- **`SETTINGS_MASTER_KEY`:** vive solo en el `.env` del servidor (600, root). **Se debe guardar una copia FUERA del servidor** (gestor de contraseñas): sin ella los secretos de `platform_setting` son irrecuperables. Acción del usuario, PENDIENTE.
- **Cloudflare Access (team `kiwikoders`), 3 apps:** «Portal superadmin» (`admin.`, Allow por correo), «API portal superadmin» (`admin-api.`, política **Service Auth** con el service token `aulasvirtuales-admin-worker` + Allow por correo) y «ACME admin-api» (`admin-api.` ruta `/.well-known/acme-challenge/*`, Bypass Everyone).
- **Workers:** `aulasvirtuales-frontend` (`APP_MODE=public`, `ADMIN_URL`) y `aulasvirtuales-admin` (`APP_MODE=admin`); mismo bundle (`pnpm cf:build`), `pnpm cf:deploy:public` / `pnpm cf:deploy:admin`. Secretos del admin: `API_BASE_URL`, `BFF_PROXY_TOKEN`, `CF_ACCESS_CLIENT_ID`, `CF_ACCESS_CLIENT_SECRET`. `STORAGE_ORIGINS` en ambos = endpoint R2 + `https://s3.aulasvirtuales.cloud`.
- **R2:** bucket `aulasvirtualescloud`, región `auto`, dominio público `https://s3.aulasvirtuales.cloud` (URL de objeto `<base>/<key>`), endpoint `https://9f2195939eccc3a8be1a44f6f3427f83.r2.cloudflarestorage.com`. Configurado desde el portal; claves cifradas en `platform_setting`; la recarga en caliente en `app` funcionó sin reiniciar.
- **Regla WAF personalizada «Bloquear objetos privados de R2» (2026-10-14):** `(http.host eq "s3.aulasvirtuales.cloud" and http.request.uri.path contains "/prv/")` → Bloquear. El dominio público de R2 es todo-o-nada por bucket y servía `t/*/prv/*` sin firma (verificado con un vídeo: 200 antes, 403 después). Solo `pub/` (logos, imágenes de portada) debe leerse por ese host; los GET prefirmados van por el endpoint `r2.cloudflarestorage.com` y no se ven afectados. Ver [[aprendizajes]] (2026-10-14, vídeo S3).
- **Operar:** alta/cambio de ajustes en el portal (Almacenamiento: probar, guardar, preparar bucket) y recarga en `app` en ≤ 30 s. **Rotar la clave maestra:** cambiar `SETTINGS_MASTER_KEY`, recrear `app` y `platform-app` y re-introducir `access_key` y `secret_key` en el portal; mientras tanto se usa el entorno y los tenants no caen.
- **Verificado:** `infra/smoke-admin.sh` con `EXPECT_PLATFORM_CLOSED=1` OK; `/console/tenants` y `/login` del apex dan 404; `gesadei`, `istriobamba`, `www`, `proxmox` sin cambios.

Volver a [[00-index]] · [[estado-actual]]
