---
tipo: adr
estado: aceptada
fecha: 2026-10-06
tags: [decision, frontend, bff, cloudflare, nextjs]
---

# ADR-0018: Frontend Next.js con BFF, cookies httpOnly y un solo build para Docker y Cloudflare

## Contexto
El frontend debe desplegarse tras Caddy (servidor único), en Cloud Run y en Cloudflare Workers/Pages; los tenants viven en subdominios y dominios propios, y el backend emite JWT + refresh rotatorio que revoca la familia ante reutilización ([[0015-auth-jwt-stateless]]).

## Decisión
- **Next.js 16** (App Router, Turbopack) en `frontend/`. El host decide el tipo de sitio en `src/proxy.ts` (el `middleware.ts` de Next ≤ 15): plataforma o tenant ([[0014-resolucion-host-dominios]]). Las páginas viven en segmentos reales `src/app/platform/**` y `src/app/tenant/**` y el proxy reescribe `/x` → `/<kind>/x`; los route groups no sirven (dos `page.tsx` resolverían a `/`). Las URLs del navegador no cambian y `/tenant/x` directo da 404.
- **BFF.** El navegador solo habla con el frontend; `app/bff/[...path]` reenvía a la API (lista blanca `public/ auth/ tenant/ platform/`) con `X-Forwarded-Host`, `X-Forwarded-For` y `X-Proxy-Token`. Sin CORS.
- **Sesión en cookies httpOnly:** `av_at` (access), `av_rt` (refresh, `Path=/bff/auth`), `av_kind` (`USER`/`PLATFORM`, `Path=/`, solo señal) y `av_locale`. El proxy no ve `av_rt`: con `av_at` ausente o caducada y `av_kind=USER` redirige a `GET /bff/auth/refresh?next=`; sin `av_kind`, a `/login?next=`. Los prefetch sin sesión reciben 401 (no rotan el refresh en paralelo). El éxito vuelve a `next` limpio; un TOKEN_INVALID con `av_rt` presente vuelve a `next?r=1` sin limpiar cookies (puede haber ganado un refresh paralelo) y con `r=1` y sin `av_at` válido el proxy cierra la sesión (`/bff/auth/logout`); sin `av_rt` (enlace externo: la cookie es Strict y la cadena de redirecciones sigue siendo cross-site) se rebota una vez con una página `meta refresh` a `next?b=1` (navegación same-site que sí lleva la cookie) antes de ir a `/login`. El backend tolera la reutilización de un refresh recién rotado durante `app.auth.refresh-reuse-grace` (30 s: 401 sin revocar la familia). El cliente refresca en single-flight, con `navigator.locks` entre pestañas (fetch con timeout de 10 s dentro del lock) y de forma proactiva (`useSessionKeepAlive`). Con el backend caído `GET /bff/auth/refresh` responde 503 (redirigir formaría un bucle).
- **Confianza en proxies (backend).** `server.forward-headers-strategy=none`: Spring no interpreta `X-Forwarded-*`; el único intérprete es `TrustedProxyResolver`: con `PROXY_TOKEN` válido (BFF) toma IP y host reenviados; si no, `PROXY_TRUSTED_HOPS` (Caddy/Load Balancer). `PROXY_TOKEN` (backend) == `BFF_PROXY_TOKEN` (frontend). Esto cierra el hallazgo de la IP de cliente en Cloud Run ([[backlog]]).
- **CSP por petición** (`src/lib/security/csp.ts`): scripts por nonce + `strict-dynamic` (la CSP también va como cabecera de petición para que Next selle sus scripts); `img-src`/`connect-src` incluyen `STORAGE_ORIGINS` (debe ser el origen S3 que emite el backend, p.ej. `https://s3.<dominio-base>`); `style-src-attr 'unsafe-inline'`; `frame-ancestors 'self'` solo en `/design?preview=1` (iframe del editor de tema), `'none'` en el resto; en desarrollo se añade `'unsafe-eval'`. El CSS del tema es una hoja externa del mismo origen, `GET /theme.css?v=<versión>` ([[0019-tokens-tema-v2]]).
- **Un solo build, tres destinos.** Todo el código de servidor usa solo Web APIs (ESLint prohíbe `node:*` en `src/**`): la imagen `standalone` (`frontend/Dockerfile`, Caddy y Cloud Run) y el Worker de `@opennextjs/cloudflare` salen del mismo `next build`.
- **Presupuesto de bundle** de [[0010-frontend-accesibilidad-presupuesto]]: 300 KB gzip real por ruta (JS inicial + chunks lazy), medido en `scripts/check-bundle.mjs`.

## Consecuencias
Sin CORS, sin tokens en JS, misma experiencia en los tres destinos. Costes: el backend necesita `PROXY_TOKEN` para confiar en la IP real; `GET /bff/auth/logout` limpia cookies por navegación (un enlace malicioso podría cerrar la sesión local: riesgo aceptado, sin exposición de datos); en Cloudflare sin caché incremental la revalidación del tema es por isolate (≤ 60 s de desfase); los dominios propios en Cloudflare requieren Cloudflare for SaaS; el middleware Node de Next 16 es «experimental» en OpenNext/Cloudflare; el BFF toma la última entrada de `X-Forwarded-For` (correcto tras Caddy o directo en Cloud Run, no tras el LB de Google).

Relacionado: [[0014-resolucion-host-dominios]] · [[0015-auth-jwt-stateless]] · [[0019-tokens-tema-v2]] · [[0010-frontend-accesibilidad-presupuesto]] · [[decisions/README|ADR]]
