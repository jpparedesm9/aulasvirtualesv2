---
tipo: adr
estado: propuesta
fecha: 2026-10-07
tags: [decision, plataforma, seguridad, infraestructura, cloudflare]
---

# ADR-0022: Portal superadmin separado (segundo proceso + Worker propio) con ajustes en caliente

## Contexto
La consola de plataforma vive en el mismo frontend y backend públicos (`/api/platform/**` en `api.`), y las claves (R2, etc.) son variables de entorno fijas: cambiarlas exige SSH y reinicio. Spec: `docs/superpowers/specs/2026-10-07-portal-superadmin-diseno.md`.

## Decisión
- **Backend:** segundo proceso del mismo jar (perfil `platform`, misma BD) en `admin-api.aulasvirtuales.cloud`; `app` público desactiva `/api/platform/**` y el login de plataforma (`app.platform.admin-api-enabled=false`).
- **Frontend:** mismo código con segundo build `APP_MODE=admin` → Worker `aulasvirtuales-admin` en `admin.aulasvirtuales.cloud`; la consola actual se mueve allí.
- **Ajustes:** tabla `platform_setting` con secretos cifrados (AES-GCM, clave maestra en el `.env` del servidor), auditoría sin valores, recarga en caliente en `app` (caché ≤30 s y cliente S3 reconstruible). v1 solo R2.
- **Acceso:** Cloudflare Access (team kiwikoders) delante de ambos hosts + login de plataforma; el Worker admin usa un service token.

## Consecuencias
- Superficie pública mínima: ninguna ruta de plataforma en `api.`.
- Dos procesos Java en un CT de 20 GB de disco: vigilar memoria y ampliar disco ([[backlog]]).
- `STORAGE_ORIGINS` de la CSP del Worker público sigue siendo estático (se muestra en el portal; dinamizarlo queda fuera de v1).
- Complementa [[0017-almacenamiento-s3]], [[0018-frontend-bff-cloudflare]] y [[0021-produccion-ct103-aulasvirtualescloud]].
