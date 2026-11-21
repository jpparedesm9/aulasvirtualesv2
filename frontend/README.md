# Frontend — Aulas Virtuales v2

Next.js 16 (App Router, React 19, Turbopack) · Tailwind v4 · next-intl · TanStack Query. Es un **BFF**: el navegador solo habla con este
servidor; `src/app/bff/**` reenvía a la API del backend y mantiene la sesión en cookies httpOnly. Un solo build sirve para Docker
(`output: 'standalone'`) y para Cloudflare Workers (`@opennextjs/cloudflare`). Decisiones: ADR-0018 y ADR-0019 en `memory/decisions/`.

## Arranque

Requiere **Node 24** (`.nvmrc`; `engine-strict`) y pnpm vía corepack.

```bash
cd frontend
nvm use                 # Node 24
corepack enable         # pnpm 9.15 (campo packageManager)
pnpm i
cp .env.example .env
pnpm dev                # http://localhost:3000
```

El backend debe estar en marcha (`API_BASE_URL`, por defecto `http://localhost:8080`) con **`PROXY_TOKEN` igual a `BFF_PROXY_TOKEN`**
(`dev-proxy-token` en `.env.example`): sin él el backend ignora `X-Forwarded-Host` y no resuelve el tenant (el frontend responde 500).

```bash
docker compose -f ../infra/compose.dev.yml up -d      # o `make infra` desde la raíz: solo Postgres
cd ../backend && PROXY_TOKEN=dev-proxy-token ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

Sin JDK ni Node, `make up` (desde la raíz) levanta todo en Docker, frontend incluido (perfil `full`, `http://localhost:3000`); ese perfil
**compite por 8080 y 3000** con un backend o frontend que corras tú. Si los puertos de tu máquina están ocupados, cambia los que publica Docker con
`POSTGRES_PORT`, `BACKEND_PORT` y `FRONTEND_PORT` (p. ej. `POSTGRES_PORT=55432 make infra`; el backend local usará entonces
`DB_URL=jdbc:postgresql://localhost:55432/aulas`) y arranca el backend local en otro puerto con `PORT=8082`; luego apunta `API_BASE_URL` a él.
`FRONTEND_PORT` también mueve los hosts de las instituciones (`<slug>.localhost:<puerto>`). Detalle en `../infra/README.md`.

El almacenamiento es siempre un S3 externo (R2): sin configurarlo, el backend responde
`STORAGE_NOT_CONFIGURED` solo al subir o ver archivos. Para probar subidas arranca el backend con `S3_ENDPOINT`, `S3_BUCKET`, `S3_ACCESS_KEY`, `S3_SECRET_KEY` y
`S3_PUBLIC_BASE_URL` de un bucket de desarrollo, y pon en `STORAGE_ORIGINS` el endpoint y el dominio público de ese bucket.

`next dev` escribe un `AGENTS.md` (función de Next 16) que está en `.gitignore`.

### Hosts de desarrollo

- `http://localhost:3000` — plataforma (landing, registro de instituciones, consola `/console`).
- `http://<slug>.localhost:3000` — tenant `<slug>` (los navegadores resuelven `*.localhost` a 127.0.0.1).
- El mismo `proxy.ts` decide el tipo de host por `APP_BASE_DOMAIN` (`localhost` en dev) y reescribe a `src/app/platform/**` o `src/app/tenant/**`.

## Variables de entorno

Solo de servidor (nunca `NEXT_PUBLIC_*`); se validan con zod en `src/lib/env.ts`.

| Variable | Defecto | Uso |
|---|---|---|
| `API_BASE_URL` | `http://localhost:8080` | URL de la API (interna en compose/Cloud Run; secreto en Cloudflare) |
| `BFF_PROXY_TOKEN` | — | `X-Proxy-Token` hacia el backend; igual a `PROXY_TOKEN` del backend |
| `APP_BASE_DOMAIN` | `localhost` | Dominio base: distingue plataforma / subdominio de tenant / dominio propio |
| `CLIENT_IP_HEADER` | `x-forwarded-for` | Cabecera con la IP real (`cf-connecting-ip` en Cloudflare) |
| `COOKIE_SECURE` | `true` | `false` solo en dev por HTTP |
| `STORAGE_ORIGINS` | vacío | Orígenes S3 admitidos en `img-src`/`connect-src`/`media-src` de la CSP; **deben ser los orígenes que emite el backend** (en prod el endpoint R2, `https://s3.<dominio-base>` y, con la entrega de vídeo por el borde, `https://media.<dominio-base>`; `docs/deploy.md` §22) |
| `MEDIA_CDN_ORIGINS` | vacío | Origen del CDN de Bunny (`https://vz-….b-cdn.net`) en `img-src` para las miniaturas de vídeo; solo https; lo muestra el portal |
| `PAGOPLUX_ORIGINS` | vacío | Orígenes https extra (comas o espacios) de la CSP de la página de pago `/pagar` (y solo de ella, solo en una institución), además de los fijos de `src/lib/pagoplux/origins.ts`: Paybox de sandbox y producción y `https://code.jquery.com`. Se añaden a `script-src`, `style-src`, `font-src`, `img-src`, `connect-src`, `frame-src` y `form-action`. Los que el Paybox necesite de verdad se confirman en el sandbox |
| `SCORM_CONTENT_ORIGIN` | vacío | Origen del Worker de contenido SCORM (`https://aulas-contenido.kiwikoders.com` en producción) en `frame-src` de las páginas de la institución: el reproductor incrusta su contenedora. En desarrollo y en la e2e, el del backend (`http://localhost:8080`, que sirve el espejo `/api/dev/scorm/…`) |

## Scripts

| Script | Qué hace |
|---|---|
| `pnpm dev` / `pnpm start` | Servidor de desarrollo / de producción (puerto 3000) |
| `pnpm lint` | ESLint (Web APIs solo en servidor; sin hex/px literales en `className`/`style`) |
| `pnpm typecheck` | `tsc --noEmit` |
| `pnpm test` | Vitest (jsdom, msw, axe) |
| `pnpm check:fixtures` | Falla si los fixtures de la portada de `backend/src/test/resources/site` y `src/lib/site/fixtures` difieren byte a byte |
| `pnpm build` | `next build` + `scripts/check-bundle.mjs` (falla por encima de **300 KB gzip real** por ruta, contando el JS inicial más los chunks `next/dynamic`; `BUNDLE_LIMIT_KB`) |
| `pnpm e2e` | Playwright + axe contra el backend real (ver «E2E») |
| `pnpm cf:build` / `cf:preview` / `cf:deploy` | OpenNext para Cloudflare (`.open-next/worker.js`); ver `docs/deploy.md` |

## Convenciones

- **Tokens → utilidades Tailwind.** El tema del tenant inyecta variables CSS en `:root` (`--accent`, `--bg-app`…; ver `lib/theme/css.ts`) y `src/styles/tailwind.css` las expone con `@theme inline`: usa `bg-accent`, `text-fg-muted`, etc. Nada de hex ni `px` en `className`/`style` (lo impone ESLint).
- **Escala de espaciado propia (no es la de Tailwind).** Claves enteras 0–13 en px (`2`=4 px, `4`=8 px, `6`=16 px, `8`=24 px, `9`=32 px, `10`=40 px…); las fraccionarias y ≥ 14 son múltiplos de 4 px. Tamaños semánticos: `size-icon-sm|icon|icon-lg`, `h-control-sm|control|control-lg`, `size-avatar-sm|md|lg|xl`, `text-2xs`, `text-stat`, `text-display`. Mapa completo en la cabecera de `src/styles/tailwind.css`; `cn()` (`lib/utils/cn.ts`) conoce estos tokens (si no, `tailwind-merge` los descarta).
- **Componentes en `src/components/ui/`** con `cva` y Radix; barrel `@/components/ui` (el `package.json` declara `sideEffects: ["*.css"]` para que se tree-shakee). En Server Components importa del fichero concreto, no del barrel.
- **Textos en `messages/{es,en}.json`** (next-intl). Mismas claves en ambos idiomas (lo comprueba un test); sentence case. Idioma: cookie `av_locale` → idioma por defecto del tenant → `es`.
- **Solo Web APIs en servidor** (`fetch`, `Request`, `crypto.subtle`…): nada de `node:*` en `src/**` (compatibilidad Cloudflare; lo impone ESLint).
- **Tests con axe** (`vitest-axe`, helper `src/test/a11y.ts`) en cada componente nuevo; foco visible y `prefers-reduced-motion` respetados.
- **Presupuesto de bundle**: 300 KB gzip real por ruta, **inicial + chunks lazy** (suelo Next 16 + React 19 ≈ 132 KB; con next-intl + react-query ≈ 153 KB). Medido (con cursos/cohortes/respaldos): `/design` 276 KB, `/courses/[id]` 241 KB. Antes: `/design` 275 KB (209 inicial + 66 lazy), `/admin/theme` 263, `/admin/users` 262, `/profile` 257, `/admin/settings` 256, `/platform/register` 241. Formularios pesados (react-hook-form + zod + Select) se cargan con `next/dynamic` (`lazy-*.tsx`); formularios con `zod/mini`.
- **CSP** (`src/lib/security/csp.ts`, aplicada en `src/proxy.ts`): scripts por nonce + `strict-dynamic`; el CSS del tema es una hoja externa del mismo origen (`GET /theme.css?v=<versión>`), no `<style>` en línea; `style-src-attr 'unsafe-inline'`; `frame-ancestors 'self'` solo en `/design?preview=1`.

## Estructura

```
src/proxy.ts            host → tipo (plataforma/tenant), reescritura, CSP, redirección a refresh/login
src/app/bff/**          BFF: proxy a la API, auth (login/refresh/logout/session), locale, revalidate
src/app/platform/**     páginas del host de plataforma (landing, registro, consola)
src/app/tenant/**       páginas de un tenant ((app) = zona autenticada con shell: inicio, perfil, admin, design)
src/app/theme.css/      GET /theme.css (variables del tema + CSS avanzado del tenant)
src/components/ui/      librería del design system        src/components/app/   shells, nav, layouts
src/design/             galería /design (registry.tsx)    src/lib/{api,auth,theme,tenant,security}/
```

Las páginas viven en segmentos reales `platform/` y `tenant/` (los route groups no sirven: dos `page.tsx` resolverían a `/`); las URLs del navegador no cambian.

## Cómo añadir un componente a `/design`

1. Crea el componente en `src/components/ui/<nombre>.tsx` y expórtalo en `ui/index.ts`.
2. Añade una entrada a `GALLERY` en `src/design/registry.tsx` (`{ group, name, render }`) con variantes, `disabled`, carga, error y vacío. Un test falla si algún componente exportado no tiene entrada.
3. Añade su test con axe en `src/components/ui/__tests__/`.
4. Comprueba `/design` (shell completo) y `/design?preview=1` (sin shell; es el iframe del editor de tema).

## Cómo añadir una página protegida

En un Server Component bajo `src/app/tenant/(app)/…` (o `platform/console/…`):

```tsx
const { me, access } = await requireCapability('/admin/ejemplo', 'users:view'); // redirige a /forbidden si falta
const data = await serverApi<Tipo>('/api/tenant/…', access);
```

`requireCapability(nextPath, capability)` (`lib/auth/server.ts`) exige sesión (redirige a `/bff/auth/refresh?next=` o `/login`) y la capability de `GET /api/auth/me`; la sesión de plataforma tiene `platform:*`. Las mutaciones desde el cliente usan `apiFetch`/`useApiQuery` (`lib/api`) contra `/bff/...`, con refresh en single-flight. Añade el enlace en `components/app/nav-config.ts` condicionado por capability.

## Cobros (planes de plataforma y PayPal)

Spec: `docs/superpowers/specs/2026-10-14-cobros-a-planes-de-plataforma-diseno.md`; despliegue y comprobación: `docs/deploy.md` §20.

| Ruta | Quién | Qué muestra |
|---|---|---|
| `/admin/billing` (`tenant/(app)/admin/billing`) | administrador de la institución (`billing:manage`) | «Plan y pagos»: plan actual y uso, cuadrícula de planes mensual/anual, checkout con PayPal, retorno `?paypal=return`, canje de cupón y cancelación |
| `/console/settings/paypal` | superadmin | credenciales de PayPal (modo, Client ID, Secret), «Probar» y «Registrar webhook»; cambiar modo o Client ID reinicia el entorno |
| `/console/billing/plans` | superadmin | catálogo de planes (precio, tope, activo) y descuento anual |
| `/console/billing/subscriptions` | superadmin | suscripciones por institución, filtradas por estado |
| `/console/billing/subscriptions/[id]` | superadmin | detalle de cobros de una institución; concesión y revocación de planes manuales |
| `/console/billing/payments` | superadmin | «Pagos» unificado (`GET /api/platform/payments`): cobros de planes y de membresías, reembolsos y retiros pagados, con totales y filtros por tipo, institución y fechas; el reembolso manual de A solo en filas de plan completadas (sin código de plan ni fecha de reembolso: ver `docs/deploy.md` §22) |
| `/console/billing/withdrawals` | superadmin | «Retiros»: cola por estado con contador, institución y marca de saldo negativo |
| `/console/billing/withdrawals/[id]` | superadmin | detalle con datos para pagar (descifrados y auditados al abrir), línea de tiempo y acciones aprobar, rechazar con motivo y marcar pagada con referencia |
| `/console/billing/ledger/[tenantId]` | superadmin | libro mayor de una institución (asientos, saldo disponible y retenido) |
| `/console/billing/coupons` | superadmin | alta y activación de cupones |
| `/unirse` (`tenant/unirse`) | público | alta en la membresía de la institución: formulario de cuenta (o confirmación con sesión) y paso a PayPal; solo con la venta abierta |
| `/unirse/retorno` | público | retorno de PayPal: sondeo hasta 30 s de la aprobación y entrada a la sesión |
| `/unirse/confirmar` | público | confirmación del correo de una membresía gratuita (token del enlace) |
| `/admin/membership` | administrador (`membership:manage`) | «Membresía»: precio, título, beneficios y apertura de la venta; aviso si la institución no tiene el plan Comunidad |
| `/admin/income` | administrador (`membership:manage`) | «Ingresos»: saldo disponible y retenido, barras mensuales accesibles (neto por mes de la venta), miembros y pagos |
| `/profile/membership` | cualquier usuario con sesión | «Mi membresía»: estado, próximo cobro y cancelación al fin del periodo |
| `/admin/withdrawals` | administrador (`withdrawal:manage`) | «Retiros»: saldo, formulario PayPal o banco con vista previa de comisión y neto, aviso de hasta 24 h, solicitud, cancelación e historial (el destino solo se ve enmascarado) |

Módulos:

- `src/lib/billing/` — lado institución: `api.ts` (cliente de `tenant/billing`), `hooks.ts` (`useBillingOverview`, `useCheckout`, `useAfterReturn`, `useCancelPlan`, `useRedeemCoupon`; toda mutación invalida también `['me']`), `keys.ts`, `types.ts` y `money.ts` (`formatUsd`, `monthlyEquivalent`).
- `src/lib/platform-billing/` — lado portal: `api.ts`, `hooks.ts` (planes, ajustes, suscripciones, pagos, cupones; datos precargados por la página de servidor con `staleTime`), `keys.ts`, `query.ts` (`qs`, `pageOf`, `PAGE_SIZE`; módulo puro que usan también las páginas de servidor) y `format.ts` (dólares ↔ centavos).
- `src/lib/membership/` — membresías (cobros B): `api.ts` (cliente de `public/membership` y `tenant/membership`), `hooks.ts` (React Query), `keys.ts`, `types.ts`, `money.ts` (centavos ↔ dólares) y `server.ts` (lecturas desde servidor); `approval.ts` valida la URL de aprobación de PayPal antes de redirigir.
- `src/lib/withdrawals/` — retiros de la institución (cobros C): `api.ts`, `hooks.ts`, `keys.ts`, `types.ts` y `math.ts` (vista previa de comisión, mismo redondeo que el backend).
- `src/lib/platform-withdrawals/` — lado portal de retiros, «Pagos» unificado y libro mayor: `api.ts` (tamaño de página acotado a 100), `hooks.ts`, `keys.ts` (fuera de la raíz `['platform','billing','payments']` que reescribe `useMarkRefunded`) y `validate.ts` (referencia y motivo). El detalle descifrado se carga en el servidor y no se prefetchea ni se refresca solo: cada lectura queda auditada.
- `src/lib/landing/plans.ts` — `parsePublicPlans` valida `GET /api/public/plans` con zod, descarta los planes defectuosos y nunca lanza; alimenta los precios reales de la landing.

El derecho del plan llega en `GET /api/auth/me` (`entitlement`, nulo si no aplica): de él salen el aviso al acercarse al tope de usuarios y el aviso de IA fuera de plan (`NOT_IN_PLAN`).

## Sesión (resumen)

Cookies: `av_at` (access, `Path=/`), `av_rt` (refresh, `Path=/bff/auth`), `av_kind` (`USER`|`PLATFORM`, `Path=/`; señal para que el proxy decida refresh vs login), `av_locale`. El proxy no refresca: si falta/caduca `av_at` y hay `av_kind=USER` redirige a `GET /bff/auth/refresh?next=` (los prefetch reciben 401 sin refrescar; el éxito vuelve a `next` limpio; un TOKEN_INVALID vuelve con `r=1` sin limpiar cookies y, si aun así no hay sesión, `/bff/auth/logout`; sin `av_rt` —enlace externo, cookie Strict— rebota una vez a `?b=1` y luego va a `/login`); el cliente refresca en single-flight con `navigator.locks` entre pestañas y de forma proactiva (`useSessionKeepAlive`). `GET /bff/auth/logout` limpia las cookies locales. Marcas en `next` (`lib/auth/retry-mark.ts`): `r=1` = ya se intentó un refresh (lo pone `requireSession` al ir a refresh y el BFF ante TOKEN_INVALID): con `r=1`, `/me` 401 con sesión o sin `av_at` válido en el proxy → `/bff/auth/logout`, y un TOKEN_INVALID → `/login` limpiando cookies; `b=1` = rebote same-site cuando `av_rt` (Strict) no llegó desde un enlace externo: con `b=1` y aún sin `av_rt` → `/login`; el éxito del refresh quita `b` y conserva `r`.

## E2E

`pnpm e2e` ejecuta Playwright (Chromium) contra el **backend real** (perfil `dev`) y comprueba cada página visitada con axe (`wcag2a`, `wcag2aa`, `wcag22aa`). Playwright arranca `pnpm dev` por su cuenta (o reutiliza el que ya corra en `:3000`); no forma parte de `pnpm build`.

```bash
pnpm exec playwright install chromium          # una vez
docker compose -f ../infra/compose.dev.yml up -d
(cd ../backend && PLATFORM_ADMIN_EMAIL=root@aulasvirtuales.cloud PLATFORM_ADMIN_PASSWORD='RootPassw0rd!' MEDIA_YOUTUBE_OEMBED_ENABLED=false \
   MEDIA_BUNNY_API_BASE_URL=http://127.0.0.1:18090 SETTINGS_MASTER_KEY=$(openssl rand -base64 32) APP_PAGOPLUX_HASH_PEPPER=$(openssl rand -hex 32) \
   ./mvnw -q spring-boot:run -Dspring-boot.run.profiles=dev) &
E2E_PLATFORM_EMAIL=root@aulasvirtuales.cloud E2E_PLATFORM_PASSWORD='RootPassw0rd!' pnpm e2e
```

- El perfil `dev` fija `app.proxy.token` (`dev-proxy-token`, el mismo que `BFF_PROXY_TOKEN`), `base-domain: localhost` (los tenants viven en `<slug>.localhost:3000`) y límites de login/registro holgados para que se pueda repetir la suite.
- `e2e/global-setup.ts` calienta el servidor de desarrollo antes de los tests (registra una institución desechable y visita las pantallas principales); es de mejor esfuerzo. `E2E_CHROMIUM` apunta a un Chromium ya instalado si el de Playwright no está disponible. El «headless shell» de Playwright no trae visor de PDF: la comprobación de que la vista previa de las plantillas de certificado se pinta (`certificates.spec.ts`) solo corre con un Chromium completo (`E2E_CHROMIUM="$HOME/Library/Caches/ms-playwright/chromium-<n>/chrome-mac-arm64/Google Chrome for Testing.app/Contents/MacOS/Google Chrome for Testing"`) y, sin él, queda anotada y se omite.
- Variables: `E2E_API_BASE_URL` (por defecto `http://localhost:8080`; puerto del backend), `E2E_FRONTEND_PORT` (por defecto `3000`; puerto del servidor de desarrollo que arranca o reutiliza Playwright y de los tenants `<slug>.localhost:<puerto>`; `sso.spec.ts` y `register-and-login.spec.ts` siguen suponiendo el 3000), `E2E_STORAGE_ORIGINS` (orígenes del S3 externo de desarrollo que emite el backend, sin valor por defecto; va a `STORAGE_ORIGINS` del servidor de pruebas; sin ella se omiten las pruebas que suben archivos: `material-flows`, `material-video-s3`, la subida de imagen de `site-home` y la importación de Moodle XML de `quiz`), `E2E_PLATFORM_EMAIL` / `E2E_PLATFORM_PASSWORD` (administrador de plataforma de `PLATFORM_ADMIN_*` del backend; sin ellas se omite `platform-console.spec.ts`).
- Con los puertos 8080/5432 ocupados: `POSTGRES_PORT=55432 make infra` (o `docker compose -f ../infra/compose.dev.yml up -d` con esa variable), arranca el backend con `PORT=8082 DB_URL=jdbc:postgresql://localhost:55432/aulas` (más `S3_*` si vas a probar subidas) y ejecuta `E2E_API_BASE_URL=http://localhost:8082 pnpm e2e`.
- `quiz.spec.ts` deja vencer un intento con una excepción de 1 minuto: lo envía el contador del navegador al llegar a 0 (la tarea periódica del backend, `app.quiz.tick`, también lo haría; con `APP_QUIZ_TICK=PT5S` en el backend de e2e lo hace en segundos). Sus bancos de ejemplo están en `e2e/fixtures/quiz/` (`banco.gift` y `banco.xml`, este con una imagen incrustada).
- `MEDIA_YOUTUBE_OEMBED_ENABLED=false` evita las llamadas a YouTube (oEmbed) del backend. El material de curso (`material-flows.spec.ts`) sube archivos al S3 externo de desarrollo (necesita `S3_*` en el backend y `E2E_STORAGE_ORIGINS`); el reproductor de YouTube se simula con `page.route`.
- `material-video.spec.ts` levanta en :18090 (`E2E_BUNNY_PORT`) una API de Bunny simulada (`e2e/support/fake-bunny-api.ts`), configura Bunny con claves de prueba por la API de plataforma (necesita `E2E_PLATFORM_*` y un `SETTINGS_MASTER_KEY` en el backend para cifrarlas; cualquier clave aleatoria de 32 bytes en base64 sirve) y lo deja «sin configurar» al terminar; la subida TUS, el reproductor y el CDN se simulan con `page.route` y el webhook se firma con la clave de solo lectura de prueba. Nunca usa la biblioteca real ni sale a internet. Si cambias `E2E_BUNNY_PORT`, cambia también `MEDIA_BUNNY_API_BASE_URL` del backend.
- `material-video-s3.spec.ts` sube al S3 externo de desarrollo un WebM grabado en el propio navegador (Chromium de Playwright no trae H.264) y lo reproduce como estudiante; no necesita credenciales de plataforma. `material-video.spec.ts` activa antes el permiso de Bunny de su institución (`PUT /api/platform/tenants/{id}/video-provider`).
- `pagoplux-checkout.spec.ts` compra un paquete en `/pagar` con un Paybox simulado (`e2e/support/fake-paybox.ts`, `page.route` sobre los dos scripts; ningún otro host de PagoPlux sale a la red) y envía el aviso con Basic Auth directo al backend. Activa PagoPlux por la API de plataforma (necesita `E2E_PLATFORM_*`, `SETTINGS_MASTER_KEY` y **`APP_PAGOPLUX_HASH_PEPPER`** en el backend; sin la pimienta se omite con un mensaje que la nombra), **sobrescribe los ajustes `pagoplux.*`** (solo contra una base desechable o de desarrollo) y al terminar los deja apagados y sin credenciales. Ver `docs/deploy.md` §54.8.
- `sso.spec.ts` (y las pruebas «inicio de sesión con Google y Microsoft» de `mobile-reflow.spec.ts`) levantan en :18092 (`E2E_OIDC_PORT`) un proveedor OIDC simulado (`e2e/support/fake-oidc.ts`: descubrimiento de Google y de Microsoft, autorización que redirige al instante con la persona que elige la prueba, token con ID token RS256 y JWKS), guardan sus credenciales de prueba por la API de plataforma (necesita `E2E_PLATFORM_*` y `SETTINGS_MASTER_KEY`) y las dejan en blanco al terminar. El backend de e2e tiene que arrancar con `SSO_GOOGLE_ISSUER=http://127.0.0.1:18092/google`, `SSO_MICROSOFT_AUTHORITY=http://127.0.0.1:18092/microsoft` (el código añade `/common/v2.0`), `SSO_CALLBACK_BASE_URL=http://localhost:3000` y `SSO_RETURN_SCHEME=http` con `SSO_RETURN_PORT=3000` (la vuelta del regreso central a la institución se arma como `<esquema>://<host>[:<puerto>]`; sin los dos últimos intentaría `https://<host>` sin puerto). Si cambias `E2E_OIDC_PORT`, cambia también las dos URL del backend. El puerto hace de cerrojo entre los dos specs (corren en proyectos distintos a la vez y los ajustes de plataforma son globales): el segundo espera a que el primero lo suelte. Nunca sale a internet.
- `material-video-service.spec.ts` levanta en :18091 (`E2E_VIDEO_SERVICE_PORT`) el servicio de vídeo simulado (`e2e/support/fake-video-service-api.ts`), lo configura por la API de plataforma (necesita `E2E_PLATFORM_*` y `SETTINGS_MASTER_KEY`), sube un WebM al «bucket» del fake, marca el vídeo listo con un webhook firmado y reproduce como estudiante el reproductor simulado (`e2e/support/fake-embed.html`, servido con `page.route` en la entrega https `https://vp-delivery.e2e.test`). Ambos orígenes van a `VIDEO_SERVICE_ORIGINS` del servidor de pruebas (`E2E_VIDEO_SERVICE_ORIGINS`; con un `pnpm dev` ya arrancado, pásaselos tú). Con el servicio configurado es el destino por defecto de todas las instituciones, así que corre en el proyecto `video-service` (teardown de `chromium`: después del resto y nunca a la vez) y al terminar lo deja «sin configurar» (URLs en blanco; `project_id` y secretos se conservan).
- Los tenants de prueba (`e2e-*`, `ui-*`) se crean por el registro público y quedan en la base de datos de desarrollo; `docker compose down -v` la limpia.
- Dev server **frío**: Playwright arranca `pnpm dev` y Turbopack compila cada ruta en la primera visita; eso puede recargar la página durante el análisis de axe (`Execution context was destroyed`) o colgar el login hasta el timeout. Si pasa, arranca `pnpm dev` aparte, visita `/`, `/login`, `/register` y un tenant, y vuelve a lanzar `pnpm e2e` (`reuseExistingServer` lo reutiliza).
- Si axe falla, el mensaje lista regla, selector y HTML de cada nodo. Se corrige el componente (no se desactiva la regla).
- Informe HTML en `playwright-report/` y trazas en `test-results/` (ambos ignorados por git).

## Despliegue

Docker (`Dockerfile`, imagen `standalone` con healthcheck en `/api/health`; la usa el perfil `full` del compose de desarrollo), Cloud Run y Cloudflare Workers (producción): ver `../docs/deploy.md` §3. Workers: `make deploy-workers` desde la raíz.
