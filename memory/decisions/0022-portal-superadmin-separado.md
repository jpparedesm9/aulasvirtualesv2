---
tipo: adr
estado: aceptada
fecha: 2026-10-07
tags: [decision, plataforma, seguridad, infraestructura, cloudflare]
---

# ADR-0022: Portal superadmin separado (segundo proceso + Worker propio) con ajustes en caliente

## Contexto
La consola de plataforma vive en el mismo frontend y backend públicos (`/api/platform/**` en `api.`), y las claves (R2, etc.) son variables de entorno fijas: cambiarlas exige SSH y reinicio. Spec: `docs/superpowers/specs/2026-10-07-portal-superadmin-diseno.md`.

## Decisión
- **Backend:** segundo proceso del mismo jar (perfil `platform`, misma BD) en `admin-api.aulasvirtuales.cloud`; `app` público desactiva `/api/platform/**` y el login de plataforma (`app.platform.admin-api-enabled=false`).
- **Frontend:** mismo código con segundo Worker con `APP_MODE=admin` (ver Desviaciones: variable de runtime, mismo build) → Worker `aulasvirtuales-admin` en `admin.aulasvirtuales.cloud`; la consola actual se mueve allí.
- **Ajustes:** tabla `platform_setting` con secretos cifrados (AES-GCM, clave maestra en el `.env` del servidor), auditoría sin valores, recarga en caliente en `app` (caché ≤30 s y cliente S3 reconstruible). v1 solo R2.
- **Acceso:** Cloudflare Access (team kiwikoders) delante de ambos hosts + login de plataforma; el Worker admin usa un service token.

## Consecuencias
- Superficie pública mínima: ninguna ruta de plataforma en `api.`.
- Dos procesos Java en un CT de 20 GB de disco: vigilar memoria y ampliar disco ([[backlog]]).
- `STORAGE_ORIGINS` de la CSP del Worker público sigue siendo estático (se muestra en el portal; dinamizarlo queda fuera de v1).
- Complementa [[0017-almacenamiento-s3]], [[0018-frontend-bff-cloudflare]] y [[0021-produccion-ct103-aulasvirtualescloud]].

## Implementación
Implementado el 2026-10-07; plan `docs/superpowers/plans/2026-10-07-portal-superadmin.md`; desviaciones: `APP_MODE` de runtime y `platform_audit.detail` como `text` (ver abajo). Desplegado y cortado el mismo día: procedimiento y estado final en `docs/deploy.md` §6 y [[infra-produccion]]; lecciones en [[aprendizajes]].

## Desviaciones respecto a la spec
- `APP_MODE` es variable de **runtime** (no de build): un solo bundle OpenNext sirve a los dos Workers.
- `platform_audit.detail` es `text` (no `jsonb`).
- Los límites de 10/min de `test` y `prepare` son constantes, no configuración.
- Ruta específica `admin.aulasvirtuales.cloud/*` además del dominio personalizado: la ruta comodín del Worker público ganaba al dominio del portal.
- `trusted_proxies` en `Caddyfile.api`: Caddy sobrescribía `X-Forwarded-*` y el backend no veía el host real del tenant (afectaba también a la API pública).

## Brechas conocidas aceptadas (revisión final)
- `BucketInitializer` no se re-dispara al cambiar de bucket desde el portal (`done` no se reinicia): reiniciar `app` o añadir el reset.
- El rol de runtime conserva UPDATE/DELETE sobre `platform_audit` (la spec pedía solo INSERT/SELECT): pendiente un V10 con REVOKE (V9 ya es catálogo/matrícula/respaldos, ADR [[0023-matricula-metodos-roles-con-origen]]) parametrizado por rol.
- La rotación de la clave maestra es manual (sin UI ni re-cifrado automático).
- El origen `admin-api` valida solo la **presencia** de `Cf-Access-Jwt-Assertion`, no el JWT: la protección real es Access + `ADMIN_PROXY_TOKEN`.
- `platform-access.ts` acepta `http://localhost*` sin tope (`ADMIN_URL` lo fija el operador).

Todo ello está en el [[backlog]].
