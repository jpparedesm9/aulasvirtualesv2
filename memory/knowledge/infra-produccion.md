---
tipo: conocimiento
estado: vigente
fecha: 2026-10-07
tags: [infraestructura, produccion, proxmox, cloudflare, dns]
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
| `s3` | custom domain del bucket **R2** (no apunta al servidor) | pendiente (al crear el bucket) |
| `@` y `*` | ficticio proxied (A `192.0.2.1`) para que actúe el Worker | pendiente |
| `proxmox` | túnel existente | no tocar |

## Cloudflare
- Worker `aulasvirtuales-frontend` desplegado (2026-10-07), rutas `aulasvirtuales.cloud/*` y `*.aulasvirtuales.cloud/*`. Rutas **sin Worker** para `proxmox.`, `api.` y `s3.`.
- Secretos del Worker: `API_BASE_URL=https://api.aulasvirtuales.cloud`, `BFF_PROXY_TOKEN` (igual a `PROXY_TOKEN` del backend; no se guarda en el vault).
- Rutas **sin Worker** (excluidas del wildcard): `api`, `s3`, `proxmox`, `gesadei`, `www`, `assets`, `adminriobamba`, `istriobamba`. Cualquier subdominio proxied nuevo con otro origen debe añadirse aquí (ver [[aprendizajes]], incidente 2026-10-07). `www` queda excluido hasta que la plataforma esté en marcha (su origen anterior devuelve 502).
- El token OAuth de wrangler no tiene permiso de DNS: los registros se crean desde el dashboard.

## Backend desplegado (2026-10-07)
- Ruta en el CT: `/opt/aulasvirtuales` (`backend/` + `infra/`). Compose: `infra/docker-compose.api.yml` + `infra/caddy/Caddyfile.api` (topología Cloudflare: Caddy solo para `api.aulasvirtuales.cloud` con HTTP-01, 2 réplicas de `app`, `postgres:17`; sin MinIO ni frontend). `.env` en `/opt/aulasvirtuales/infra/.env` (600, root; contiene `PROXY_TOKEN` = secreto `BFF_PROXY_TOKEN` del Worker, JWT RSA, contraseñas de BD y admin de plataforma `admin@aulasvirtuales.cloud`).
- Comando: `cd /opt/aulasvirtuales && docker compose -f infra/docker-compose.api.yml --env-file infra/.env up -d --build`. Actualizar código: re-subir `backend/` e `infra/` por `tar | ssh root@94.130.223.29 'pct exec 103 -- tar xzf - -C /opt/aulasvirtuales'` y repetir el comando.
- Docker: paquete `docker.io` de Ubuntu con **runc 1.1.15** fijado a mano (`apt-mark hold runc`; original en `/sbin/runc.orig-1.3.4`). Con runc 1.3.x los contenedores no arrancan en este kernel (`ip_unprivileged_port_start permission denied`).
- Seguridad del CT: `ufw` (22, 80, 443), fail2ban (jail sshd), SSH con los valores por defecto de Ubuntu.
- Verificado: `https://api.aulasvirtuales.cloud/actuator/health/readiness` 200; `/internal/*` y `/` dan 404.
- Sin R2 configurado, `BucketInitializer` registra errores de credenciales cada pocos minutos (esperado). Para R2: `S3_ENDPOINT=https://<account>.r2.cloudflarestorage.com`, `S3_REGION=auto`, `S3_ACCESS_KEY/SECRET`, `S3_BUCKET`, `S3_PUBLIC_BASE_URL` (dominio personalizado del bucket) y añadir ese origen **y** el endpoint R2 a `STORAGE_ORIGINS` del Worker (la CSP); R2 necesita CORS en el bucket para el PUT prefirmado.

Volver a [[00-index]] · [[estado-actual]]
