# Frontend base multi-tenant (Next.js) — Diseño

Fecha: 2026-10-06 · Estado: aprobado en conversación · Spec previo: `2026-10-06-base-plataforma-multitenant-diseno.md` (backend)

## 1. Objetivo y alcance

Frontend Next.js que cubre toda la superficie actual del backend (registro de instituciones, autenticación, administración de tenant y de plataforma, temas) y entrega **la librería de componentes completa del design system AulasVirtuales** para que las interfaces siguientes (cursos, actividades, IA) se construyan sobre ella.

**Entra:** app Next.js en `frontend/`; BFF con cookies httpOnly; resolución de tenant por host; tokens de tema v2 (cambio de esquema en backend) con tema de referencia `aulas` por defecto; librería `ui/` tokenizada; pantallas listadas en §8; i18n es/en; CSP con nonce; Docker + Caddy; build compatible con Cloudflare Workers/Pages; pruebas unitarias, de BFF y E2E; documentación y memoria.

**No entra:** cursos y contenido, IA real (solo `AIPanel` presentacional), dark mode automático (`colorScheme: auto`), breakpoints móviles finos (solo colapso del sidebar y formularios fluidos), Storybook, pipeline CI/CD, Cloudflare for SaaS para dominios propios, OIDC/MFA, notificaciones, búsqueda real en ⌘K, optimizador de imágenes.

**Fuente visual:** design system en `~/Downloads/AulasVirtuales_Design_System` (`README.md`, `colors_and_type.css`, `preview/*.html`, `ui_kits/web_app/*`). Se copian al repo los tokens primitivos, los dos logos SVG y las reglas de voz; el JSX del kit es referencia, no producción.

## 2. Decisiones de arquitectura

| Decisión | Elección | Alternativas descartadas |
|---|---|---|
| Tokens de tema | **A:** esquema backend ampliado a la capa semántica del design system (~45 roles) | derivar escalas en cliente; bloque `advanced` opcional |
| Sesión | **A:** BFF en Next con cookies httpOnly; el navegador nunca llama a la API | SPA directa con cookie cross-site; híbrido |
| Librería UI | **A:** Tailwind v4 + Radix Primitives + componentes propios (`cva`) | CSS Modules; Mantine/MUI |
| Despliegue | un build, dos salidas: Docker `standalone` (Caddy/Cloud Run) y `@opennextjs/cloudflare` (Workers/Pages) | solo Docker |
| Runtime servidor | **solo Web APIs** (fetch, `crypto.subtle`, Request/Response); lint prohíbe módulos Node | — |

Principios heredados: stateless, mismo origen tras Caddy, i18n es/en, CSP con `nonce` para el CSS del tenant (ADR-0016), ≤170 KB JS inicial por ruta y WCAG 2.2 AA (ADR-0010).

## 3. Estructura y toolchain

```
frontend/
  package.json  pnpm-lock.yaml  .nvmrc (24)  next.config.ts  tsconfig.json  eslint.config.mjs
  postcss.config.mjs  vitest.config.ts  playwright.config.ts  wrangler.jsonc  open-next.config.ts
  Dockerfile  README.md
  messages/es.json  messages/en.json
  public/brand/logo-mark.svg  public/brand/logo-lockup.svg
  scripts/check-bundle.mjs
  src/
    middleware.ts
    styles/tailwind.css       @theme con primitivas fijas + variables del tema
    app/                      (ver §8)
    components/ui/            librería (§7)
    components/app/           AppShell, Sidebar, TopBar, UserMenu, LocaleSwitcher, Brand, PageHeader
    components/forms/         Field + integración react-hook-form/zod
    lib/tenant/               host.ts (normalización), server.ts (getTenant/getTheme con caché)
    lib/theme/                schema.ts (zod del esquema v2), css.ts (tokens→CSS), fonts.ts (lista cerrada → next/font)
    lib/auth/                 cookies.ts, jwt.ts (decode exp), session.ts (server), client.ts (single-flight refresh)
    lib/api/                  client.ts (fetch + TanStack Query), problem.ts (RFC 9457 → errores de campo), types.ts
    lib/security/             csp.ts (cabecera por nonce), csrf.ts
    lib/i18n/                 request.ts (next-intl), locale.ts
    design/                   registro de componentes para /design
  e2e/                        Playwright
```

- Next.js 15 (App Router, React 19), TypeScript `strict`, pnpm 9 vía corepack, Node 24 (`.nvmrc`).
- Dependencias: `tailwindcss@4`, `@radix-ui/react-*`, `class-variance-authority`, `clsx`, `tailwind-merge`, `lucide-react`, `next-intl`, `react-hook-form`, `@hookform/resolvers`, `zod`, `@tanstack/react-query`, `@opennextjs/cloudflare`, `wrangler`. Dev: `vitest`, `@testing-library/react`, `@testing-library/user-event`, `vitest-axe`, `msw`, `@edge-runtime/vm`, `@playwright/test`, `@axe-core/playwright`, `eslint-plugin-n`.
- Fuentes: Geist, Geist Mono, Fraunces con `next/font/google` (autoalojadas en build). Las demás familias de la lista cerrada (§4.2) se cargan igual, solo si el tema las usa (`fonts.ts` mapea nombre → loader; un tema con fuente no listada no pasa la validación del backend).
- `images.unoptimized = true` (sin `sharp`; apto para edge).
- ESLint: `eslint-plugin-n` con `n/no-restricted-import` para `fs`, `path`, `crypto`, `os`, `child_process`, `stream`, `node:*` en `src/**` (incluidos `middleware.ts` y `app/**/route.ts`). Regla adicional (del design system): prohibidos literales `#rrggbb` y `Npx` en `className`/`style` fuera de `styles/tailwind.css` y `lib/theme`.

### 3.1 Variables de entorno (servidor; sin `NEXT_PUBLIC_` para secretos)

| Variable | Uso | Ejemplo |
|---|---|---|
| `API_BASE_URL` | base del backend para el BFF | `http://app:8080` (compose), `https://api.aulasvirtuales.cloud` (Cloudflare) |
| `BFF_PROXY_TOKEN` | cabecera `X-Proxy-Token` (igual a `PROXY_TOKEN` del backend) | `openssl rand -hex 32` |
| `APP_BASE_DOMAIN` | construir `<slug>.<base>` y detectar hosts de plataforma | `aulasvirtuales.cloud` |
| `CLIENT_IP_HEADER` | de dónde leer la IP real del cliente | `x-forwarded-for` (tras Caddy), `cf-connecting-ip` (Cloudflare) |
| `COOKIE_SECURE` | `false` solo en dev http | `true` |

En desarrollo: `http://localhost:3000` = plataforma; `http://<slug>.localhost:3000` = tenant; backend en `:8080`. El BFF reenvía el host al backend, así que **no hay CORS** y `DevCorsConfig` se elimina del backend.

## 4. Tokens de tema v2 (contrato backend ↔ frontend)

### 4.1 Esquema

`theme.tokens` y `tenant_theme.overrides` (fusión profunda, igual que hoy) siguen este esquema. Todas las claves son opcionales en `overrides`; el catálogo las define todas.

```json
{
  "color": {
    "bg":     { "app": "#fbfbfa", "surface": "#ffffff", "sunken": "#f7f7f5", "elevated": "#ffffff", "sidebar": "#f7f7f5", "inverse": "#1f1f1d" },
    "fg":     { "primary": "#1f1f1d", "default": "#2f2f2c", "muted": "#6b6b64", "subtle": "#8c8c84", "disabled": "#b4b4ac",
                "onBrand": "#ffffff", "onStrong": "#ffffff", "link": "#4b41d4", "linkHover": "#3d36ad" },
    "border": { "subtle": "#e3e3df", "default": "#d3d3cd", "strong": "#b4b4ac", "focus": "#5d54e8" },
    "fill":   { "subtle": "#f1f1ef", "subtleHover": "#ebebe8", "strong": "#2f2f2c", "strongHover": "#1f1f1d" },
    "accent": { "default": "#5d54e8", "hover": "#4b41d4", "soft": "#f0effe", "softHover": "#e1dffd" },
    "status": { "success": "#12b76a", "successSoft": "#ecfdf3", "info": "#2e90fa", "infoSoft": "#eff8ff",
                "warning": "#f79009", "warningSoft": "#fffaeb", "danger": "#f04438", "dangerSoft": "#fef3f2",
                "xp": "#e8a300", "xpSoft": "#fff8e1" }
  },
  "font":   { "sans": "Geist", "display": "Geist", "serif": "Fraunces", "mono": "Geist Mono", "baseSizePx": 15 },
  "radius": { "sm": 6, "md": 10, "lg": 14, "xl": 20, "2xl": 24 },
  "shadow": { "focusRing": "rgba(93,84,232,0.18)" },
  "layout": { "navStyle": "sidebar", "density": "comfortable", "sidebarWidthPx": 248 },
  "colorScheme": "light"
}
```

### 4.2 Validación (`ThemeOverridesValidator`, reescrito)

- `color.<grupo>.<clave>`: grupos y claves exactamente los de arriba; valor `^#[0-9a-fA-F]{6}$`.
- `font.sans|display|serif|mono`: uno de la **lista cerrada** `Geist`, `Geist Mono`, `Fraunces`, `Inter`, `Source Sans 3`, `Merriweather`, `IBM Plex Sans`, `Nunito`, `system-ui`. `font.baseSizePx`: entero 12–20.
- `radius.sm|md|lg|xl|2xl`: entero 0–32.
- `shadow.focusRing`: `^rgba\(\d{1,3},\d{1,3},\d{1,3},(0|0?\.\d{1,3}|1)\)$` (sin espacios; el frontend lo emite tal cual).
- `layout.navStyle`: `sidebar|topbar`; `layout.density`: `comfortable|compact`; `layout.sidebarWidthPx`: entero 200–320.
- `colorScheme`: `light|dark`.
- Cualquier otra clave → `THEME_INVALID` con la ruta (`color.bg.foo: clave desconocida`), como hoy. Las comprobaciones numéricas conservan la comparación en `double` actual (sin truncar ni envolver).
- Espaciado, sombras base y escalas primitivas **no** son tokens de tema: viven en `styles/tailwind.css` del frontend.

### 4.3 Catálogo (`V7__theme_tokens_v2.sql`)

| code | nombre | carácter | sort |
|---|---|---|---|
| `aulas` | AulasVirtuales | referencia (valores de §4.1), `DEFAULT_THEME` | 0 |
| `aurora` | Aurora | azul institucional (`accent.default #2563eb`, neutros fríos slate) | 10 |
| `campus` | Campus | verde académico (`accent.default #15803d`), `font.display Merriweather`, `layout.navStyle topbar` | 20 |
| `slate` | Slate | oscuro (`colorScheme dark`, `bg.app #0f172a`, `accent.default #38bdf8`), `layout.density compact` | 30 |
| `sunset` | Sunset | cálido (`accent.default #db2777`, `bg.app #fffbf5`), `Nunito`, radios +4 | 40 |

La migración reemplaza `tokens` de los cuatro temas existentes, inserta `aulas`, pone `tenant_theme.overrides = '{}'` (no hay tenants en producción) e incrementa `theme.version`. `ThemeService.DEFAULT_THEME = "aulas"`. Tests existentes del validador y de `/api/public/theme` se actualizan al esquema nuevo.

### 4.4 Aplicación en el frontend

- `lib/theme/schema.ts`: zod del esquema (misma fuente de verdad que el validador Java; test con los 5 temas del catálogo).
- `lib/theme/css.ts` → `themeToCss(tokens): string` produce exactamente las variables del design system:
  `--bg-app`, `--bg-surface`, `--bg-sunken`, `--bg-elevated`, `--bg-sidebar`, `--bg-inverse`, `--fg-primary`, `--fg-default`, `--fg-muted`, `--fg-subtle`, `--fg-disabled`, `--fg-on-brand`, `--fg-on-strong`, `--fg-link`, `--fg-link-hover`, `--border-subtle`, `--border-default`, `--border-strong`, `--border-focus`, `--fill-subtle`, `--fill-subtle-hover`, `--fill-strong`, `--fill-strong-hover`, `--accent`, `--accent-hover`, `--accent-soft`, `--accent-soft-hover`, `--status-success`, `--status-success-soft`, `--status-info`, `--status-info-soft`, `--status-warning`, `--status-warning-soft`, `--status-danger`, `--status-danger-soft`, `--status-xp`, `--status-xp-soft`, `--font-sans`, `--font-display`, `--font-serif`, `--font-mono` (con fallbacks del design system), `--font-base-size`, `--radius-sm|md|lg|xl|2xl`, `--shadow-focus` (`0 0 0 4px <focusRing>`), `--sidebar-width`.
- El layout raíz inyecta **una sola** `<style nonce={nonce}>` con `:root{…}` + `customCss` del tenant; `<html data-theme={colorScheme} data-density={density} lang>` y `color-scheme`.
- `styles/tailwind.css`: `@theme { --color-bg-app: var(--bg-app); … --radius-xl: var(--radius-xl); --font-sans: var(--font-sans); }` más primitivas fijas (`--color-iris-50…900`, `--color-citrus-*`, `--color-leaf-*`, `--color-coral-*`, `--color-sky-*`, `--color-neutral-0…1000`, `--spacing-*` 2–96 px, `--shadow-xs…xl`). Utilidades: `bg-bg-app`, `text-fg-muted`, `border-border-subtle`, `bg-accent`, `rounded-xl`, `shadow-md`, `bg-iris-500`.
- Logo/favicon: `ResolvedTheme.logoUrl|faviconUrl` → `<Brand/>` y `<link rel="icon">`; sin ellos, `public/brand/*`.
- Caché: `getTheme(host)` usa `fetch` con `next: { revalidate: 60, tags: ['theme:' + host] }`; la respuesta 304 del backend se respeta. Tras `PUT /api/tenant/theme` el BFF llama `revalidateTag('theme:' + host)`.

## 5. Resolución de tenant y CSP (`middleware.ts`)

1. `host = normalize(request.headers.get('host'))` (minúsculas, sin puerto, sin punto final; IPv6 entre corchetes).
2. Si `host ∈ {APP_BASE_DOMAIN, www.APP_BASE_DOMAIN, localhost, 127.0.0.1}` → reescribe a `/(platform)/…`; si no → `/(tenant)/…`. Cabecera interna `x-tenant-host` para Server Components y BFF.
3. Genera `nonce` (16 bytes base64 de `crypto.getRandomValues`) y fija `Content-Security-Policy`:
   `default-src 'self'; script-src 'self' 'nonce-<n>' 'strict-dynamic'; style-src 'self' 'nonce-<n>'; img-src 'self' data: <publicBaseUrl>; font-src 'self'; connect-src 'self' <uploadOrigin>; frame-src 'self'; frame-ancestors 'none'; base-uri 'self'; form-action 'self'; object-src 'none'`.
   Los orígenes vienen de `GET /api/public/tenant → storage` (caché 60 s). Además `X-Content-Type-Options: nosniff`, `Referrer-Policy: strict-origin-when-cross-origin`, `Permissions-Policy: camera=(), microphone=(), geolocation=()`.
4. Autenticación: si la ruta está bajo `(app)` o `console` y no hay `av_at` → `/login?next=`. Si `av_at` existe pero `exp` (payload decodificado, sin verificar firma) ya pasó y hay `av_rt` → `/bff/auth/refresh?next=`. `av_kind` decide plataforma/tenant.
5. `GET /api/public/tenant` 404 → `not-found.tsx` ("Esta dirección no corresponde a ninguna institución"); `status != ACTIVE` → `/unavailable`.

El middleware no verifica firmas JWT: la autoridad es el backend; el middleware solo decide redirecciones.

## 6. Sesión BFF

### 6.1 Proxy `app/bff/[...path]/route.ts`

- Acepta `GET|POST|PUT|PATCH|DELETE`. Destino `${API_BASE_URL}/api/${path}${search}`.
- Lista blanca de prefijos: `public/`, `auth/`, `tenant/`, `platform/`. Cualquier otro → 404. Nunca `/internal/**`, `/actuator/**`, `/.well-known/**`.
- Cabeceras hacia el backend: `X-Forwarded-Host: <x-tenant-host>`, `X-Forwarded-For: <ip>` (de `CLIENT_IP_HEADER`; si la cabecera trae lista, la **última** entrada tras Caddy / el valor único de `cf-connecting-ip`), `X-Proxy-Token`, `Authorization: Bearer <av_at>` si existe, `Accept-Language`, `Content-Type`, `If-None-Match`, `User-Agent`.
- Cuerpo reenviado en streaming; respuesta devuelta con status, cuerpo y cabeceras `Content-Type`, `ETag`, `Cache-Control`, `Location`. Nunca reenvía `Set-Cookie` del backend (no emite ninguna).
- CSRF para métodos mutantes: `Sec-Fetch-Site` debe ser `same-origin` (o ausente **y** `Origin` igual a `https?://<host>`); si falla → 403 `problem+json` con `code: CSRF`.
- `export const dynamic = 'force-dynamic'`.

### 6.2 Backend: proxy de confianza por token

- `ProxyProperties(int trustedHops, String token)`; `app.proxy.token = ${PROXY_TOKEN:}`.
- Nuevo `shared.web.TrustedProxyResolver` (`@Component`): `clientIp(req)` y `host(req)`.
  - Si `token` no está en blanco y `X-Proxy-Token` coincide (`MessageDigest.isEqual`): IP = valor de `X-Forwarded-For` (si trae lista, la **primera** entrada: el BFF envía una sola), host = `X-Forwarded-Host`.
  - Si no: IP = lógica actual de `trustedHops`; host = `request.getServerName()` (que con `forward-headers-strategy=framework` ya honra `X-Forwarded-Host`).
- `RateLimitFilter`, `AuthController` (IP del refresh token) y `TenantContextFilter` usan el resolver. `clientIp(req, hops)` estático se mantiene como implementación interna.
- Tests: con token válido, `X-Forwarded-For: 203.0.113.9` → bucket distinto de `203.0.113.10`; sin token, dos peticiones con XFF distintas y `trusted-hops=0` comparten bucket (la IP del socket); token incorrecto → se ignora la cabecera.
- Compose prod: `PROXY_TOKEN` obligatorio (`:?`), igual a `BFF_PROXY_TOKEN` del frontend. El `/api/*` publicado por Caddy sigue usando `PROXY_TRUSTED_HOPS=1`.

### 6.3 Cookies

| Cookie | Valor | Atributos |
|---|---|---|
| `av_at` | access JWT | `HttpOnly; Secure*; SameSite=Lax; Path=/; Max-Age=<expiresIn>` |
| `av_rt` | refresh token | `HttpOnly; Secure*; SameSite=Strict; Path=/bff/auth; Max-Age=30d` |
| `av_kind` | `USER` \| `PLATFORM` | `HttpOnly; Secure*; SameSite=Lax; Path=/; Max-Age=<expiresIn>` |
| `av_locale` | `es` \| `en` | `Secure*; SameSite=Lax; Path=/; Max-Age=1y` (legible por JS, no sensible) |

`*Secure` salvo `COOKIE_SECURE=false`. Sin atributo `Domain`: cada host (tenant) tiene su propia sesión. Cuentas de plataforma no reciben `av_rt` (el backend no emite refresh). `/auth/refresh` (ruta de página) también necesita `av_rt`: su `Path` real es `/bff/auth`, por lo que `/auth/refresh` redirige internamente a `/bff/auth/refresh?next=` (handler que fija cookies y redirige a `next`).

### 6.4 Endpoints propios

- `POST /bff/auth/login {login, password}` → `POST /api/auth/login` → set-cookies → `200 {kind}`; errores del backend se devuelven tal cual (401/423/403/429).
- `POST /bff/auth/refresh` → `POST /api/auth/refresh {refreshToken: av_rt}` → rota cookies → `204`. Si el backend responde 401 → borra las tres cookies → `401`. Con `?next=` (GET) → refresca y redirige a `next` (solo rutas relativas que empiezan por `/` y no por `//`); si falla, borra cookies y redirige a `/login?next=`.
- `POST /bff/auth/logout` → `POST /api/auth/logout {refreshToken}` (best-effort) → borra cookies → `204`.
- `GET /bff/auth/session` → `{authenticated, kind, exp}` (sin tokens).
- `GET /api/health` (frontend) → `200 {status:'ok'}` sin tocar el backend.

### 6.5 Refresco sin carreras

El backend revoca la **familia** de refresh tokens ante reutilización; dos refrescos simultáneos la dispararían. Por eso:
- El proxy **nunca** refresca; devuelve el 401 del backend.
- `lib/auth/client.ts`: `refreshOnce()` single-flight (una promesa compartida); el `fetcher` reintenta **una vez** tras 401 `TOKEN_INVALID`. Refresco proactivo cuando `exp - now < 60 s` (timer a partir de `/bff/auth/session`).
- SSR: solo la redirección secuencial a `/bff/auth/refresh?next=` (§5.4).
- Server Components que reciban 401 del backend lanzan `redirect('/bff/auth/refresh?next=…')`.

## 7. Librería de componentes

Base: `cva` para variantes, `forwardRef`, `data-state`/`data-variant`, Radix para accesibilidad, iconos Lucide (`strokeWidth 1.75`, tamaños 14/16/20/24/32), solo tokens semánticos (sin hex en línea).

| Grupo | Componentes y variantes |
|---|---|
| Acciones | `Button` (`variant: primary\|secondary\|ghost\|strong\|danger`, `size: sm\|md\|lg`, `loading`, `iconOnly`), `IconButton`, `Link` (`fg-link`, subrayado al hover) |
| Formularios | `Input` (`leadingIcon`, `trailing`, `invalid`), `PasswordInput` (mostrar/ocultar), `Textarea`, `Select` (Radix), `Checkbox`, `Switch`, `RadioGroup`, `Field` (label + help + error; `aria-describedby`), `ColorField` (hex + swatch + validación), `FormMessage` |
| Datos | `Badge` (`tone: neutral\|accent\|success\|info\|warning\|danger\|xp`, `dot`), `Avatar` (iniciales con gradiente determinista por id, imagen, `AvatarGroup`), `ProgressBar` (`tone`), `Stat` (numeral Fraunces, delta), `Table` (cabecera pegajosa, `EmptyRow`, fila clicable), `Pagination`, `KeyValue` |
| Superficies | `Card`, `CourseCard` (cover gradiente, tag, meta, progreso, streak opcional), `Widget`, `Hero`, `EmptyState` (ilustración SVG inline, una frase, una acción), `Skeleton` (`text\|rect\|circle`), `Divider` |
| Overlay | `Dialog`, `AlertDialog` (confirmación destructiva, botón `danger`), `Sheet`, `DropdownMenu`, `Popover`, `Tooltip`, `Toast` (Radix Toast, 200 ms, auto-cierre 4 s), `CommandPalette` (⌘K: navegación por páginas, sin búsqueda de datos) |
| Navegación | `Sidebar` (`WorkspaceSwitcher`, `NavSection`, `NavItem` con `pill`/`dot`/`active`, footer), `TopBar` (búsqueda, acciones, usuario), `Tabs`, `Breadcrumbs`, `UserMenu`, `LocaleSwitcher` |
| IA | `AIPanel` (cabecera "Lumen", `Bubble user\|assistant`, `SuggestionChips`, `Composer` con Enter) presentacional, props `messages`, `suggestions`, `onSend` |
| Feedback | `Alert` (`tone`, título, acción), `InlineError`, `Spinner` (solo dentro de botones) |
| Layout | `AppShell` (sidebar `--sidebar-width` fijo ≥1024 px, `Sheet` por debajo; topbar 60 px; contenido `max-w-[1180px]`; `RightRail` 320 px opcional), `AuthLayout` (tarjeta centrada con `Brand`), `PageHeader` (título, descripción, acciones) |

Reglas codificadas: hover = un paso más oscuro (`accent → accent-hover`, `fill-subtle → fill-subtle-hover`), sin escala al pulsar, transiciones 150 ms ease, foco `--shadow-focus`, objetivos ≥44 px cuando `pointer: coarse`, `prefers-reduced-motion`, sentence case vía mensajes i18n. `navStyle: topbar` convierte `AppShell` en barra superior con menú horizontal (misma `NavItem`).

**Ruta `/design`** (tenant: capability `tenant:theme:manage`; plataforma: `PLATFORM_ADMIN`): galería por grupos con estados (default/hover/focus/disabled/loading/error/vacío), tema activo. Con `?preview=1` escucha `postMessage({type:'theme-preview', tokens})` de `window.parent` (mismo origen) y repinta (`themeToCss` en cliente → `<style id="preview">`); el editor de temas la embebe en `<iframe src="/design?preview=1">` (`frame-src 'self'`).

## 8. Rutas y pantallas

```
app/
  layout.tsx                     <html lang data-theme> + <style nonce> + providers (QueryClient, next-intl, Toast)
  not-found.tsx · error.tsx · forbidden/page.tsx · api/health/route.ts
  (platform)/
    page.tsx                     landing: marca, una frase, CTA "Crear institución", enlace "Acceso de plataforma"
    register/page.tsx            asistente 3 pasos (institución · acceso · administrador) con resumen y envío
    register/done/page.tsx       éxito: URL de acceso; si dominio propio: TXT (nombre/valor, copiar) + estado PENDING
    login/page.tsx               login de plataforma (sin "olvidé")
    console/layout.tsx           AppShell (Instituciones, Temas) · exige av_kind=PLATFORM
    console/tenants/page.tsx     tabla paginada (nombre, slug, host primario, estado, creado) · suspender/activar (AlertDialog)
    console/tenants/[id]/page.tsx ficha (TenantInfo: nombre, slug, estado, locales, host primario)
    console/themes/page.tsx      catálogo (`GET /api/platform/themes`) con muestra (swatches + fuente) y Switch habilitado (`PATCH`)
  (tenant)/
    login/page.tsx · forgot-password/page.tsx · reset-password/page.tsx (?token=) · unavailable/page.tsx
    (app)/layout.tsx             AppShell; nav según `me.capabilities`; `Brand` del tema
    (app)/page.tsx               inicio: "Hola, <nombre>", accesos rápidos por capability, tarjeta "Primeros pasos" (admin sin dominio verificado o con 1 usuario)
    (app)/profile/page.tsx       nombre, idioma, zona horaria (PATCH /api/tenant/users/{me}) · cambiar contraseña (POST /api/auth/password/change)
    (app)/admin/settings/page.tsx   nombre, idioma por defecto, idiomas soportados (PUT /api/tenant/settings)
    (app)/admin/domains/page.tsx    lista + añadir + verificar + primario + eliminar
    (app)/admin/users/page.tsx      tabla paginada + Dialog crear (username, email, nombre, contraseña temporal, roles)
    (app)/admin/users/[id]/page.tsx ficha: estado, locale, zona; roles (checkboxes) → PUT roles
    (app)/admin/roles/page.tsx      catálogo de roles (solo lectura)
    (app)/admin/theme/page.tsx      editor (§8.1)
    (app)/design/page.tsx           galería (§7)
  bff/[...path]/route.ts · bff/auth/{login,refresh,logout,session}/route.ts
```

Guardias por página: `requireCapability('tenant:theme:manage')` en servidor → `forbidden` si falta. Los menús se ocultan con la misma lista. `PATCH /api/tenant/users/{me}` exige `users:manage`; si el usuario no la tiene, el perfil muestra los datos en solo lectura y solo permite cambiar contraseña (ampliar el backend con un `PATCH /api/auth/me` queda fuera de alcance y anotado en backlog).

### 8.1 Editor de tema

Layout de dos columnas (apilado < 1024 px). Izquierda: (a) **Catálogo**: tarjetas `GET /api/tenant/themes` con swatches (`bg.app`, `accent.default`, `fg.primary`) y nombre de fuente; la seleccionada marcada; cambiar de tema **vacía** los overrides (confirmación). (b) **Tokens**: acordeón por grupo (`color.bg`, `color.fg`, `color.border`, `color.fill`, `color.accent`, `color.status`, `font`, `radius`, `layout`, `colorScheme`); `ColorField`/`Select`/`Input` por token con botón "restablecer" (quita el override). (c) **Marca**: logo y favicon → `POST /api/tenant/assets/uploads {filename, contentType, sizeBytes, visibility: "PUBLIC"}` → `PUT` directo a `uploadUrl` con `headers` del ticket (progreso con `XMLHttpRequest`) → `POST /api/tenant/assets/{id}/complete` → id al formulario. Tipos permitidos: `image/png`, `image/svg+xml`, `image/jpeg`, `image/webp`, `image/x-icon`; ≤ 1 MB. (d) **CSS avanzado**: `Textarea` con contador (20 000) y aviso de riesgo.
Derecha: `<iframe src="/design?preview=1">` que recibe los tokens fusionados por `postMessage` en cada cambio (debounce 150 ms). Guardar → `PUT /api/tenant/theme {themeCode, overrides, logoAssetId, faviconAssetId, customCss}`; `THEME_INVALID` → se resalta el campo cuya ruta coincide con el `detail`; éxito → toast + `revalidateTag`.

### 8.2 Registro de institución

Paso 1: nombre. Paso 2: `slug` (debounce 400 ms → `GET /api/public/slugs/{slug}/availability`; muestra `hostname`), toggle "Usar mi propio dominio" → `customDomain` validado RFC-1123 en cliente. Paso 3: email, nombre y contraseña del administrador (medidor local orientativo: longitud ≥ 10, mayúscula, dígito, símbolo; la política real la aplica el backend), idioma. Envío `POST /api/public/registrations` → `/register/done` con `TenantRegistrationResult` (en `sessionStorage`, no en la URL). Errores 422/409 → campos (`SLUG_TAKEN`, `DOMAIN_TAKEN`, `PASSWORD_POLICY`) o `Alert`.

### 8.3 Cambios backend adicionales

- `AuthDtos.MeResponse` añade `List<String> capabilities` (efectivas en el nodo raíz del tenant; para plataforma, `["platform:*"]`). `Permissions` expone `capabilitiesOf(userId)`.
- `GET /api/public/tenant` añade `"storage": {"publicBaseUrl": <app.storage.public-base-url>, "uploadOrigin": <origen de app.storage.endpoint>}`.
- Se elimina `DevCorsConfig`.

## 9. i18n

- `next-intl` sin prefijo de locale en la URL. Orden de resolución: cookie `av_locale` → `me.locale` (si hay sesión y difiere, se sincroniza la cookie) → `tenant.defaultLocale` → `es`. Solo locales en `tenant.supportedLocales` (plataforma: `es`, `en`).
- `messages/es.json` y `messages/en.json` con claves espejo; test que compara los conjuntos de claves. Namespaces: `common`, `auth`, `register`, `nav`, `admin.settings`, `admin.domains`, `admin.users`, `admin.theme`, `platform`, `errors`, `design`.
- Textos del backend (`problem.detail`, `errors[].message`) se muestran tal cual: ya llegan localizados por `Accept-Language`, que el BFF reenvía.
- Fechas y números con `Intl` del locale activo; `lang` del `<html>`.

## 10. Errores y estados

- `lib/api/problem.ts`: parsea `application/problem+json` (`status`, `code`, `detail`, `errors[] {field, message}`) → `ApiError` con `fieldErrors`. `react-hook-form` recibe `setError(field, …)`; el resto va a `Alert` en el formulario.
- Códigos con tratamiento especial: `TOKEN_INVALID` (refresco), `RATE_LIMITED` (alert con "inténtalo en unos minutos", botón deshabilitado 30 s), `ACCOUNT_LOCKED`, `DOMAIN_VERIFICATION_FAILED` (callout con el TXT esperado), `THEME_INVALID` (campo por ruta).
- Cada página con `loading.tsx` (skeleton con la forma real), `EmptyState` y `error.tsx` con reintentar.

## 11. Pruebas y calidad

- **Unitarias/componentes** (Vitest + Testing Library + axe): todos los componentes de §7 (render, interacción con teclado, `axe` sin violaciones); `themeToCss` (snapshot con el tema `aulas`), `schema.ts` (5 temas válidos, 6 inválidos), `problem.ts`, `jwt.ts`, `csp.ts`, `host.ts`.
- **BFF** (Vitest, entorno `edge-runtime`, backend simulado con `msw`): proxy (método, cabeceras, lista blanca, 304), CSRF, login (cookies y atributos), refresh (rotación, 401 → borrado), logout, `session`, refresh con `next` (redirección y validación de `next`).
- **E2E** (Playwright contra backend real en dev: compose dev + `mvnw spring-boot:run -Dspring-boot.run.profiles=dev` + `pnpm dev`): registro → login en `<slug>.localhost:3000` → tema (cambiar `accent.default`, comprobar `getComputedStyle(document.documentElement).getPropertyValue('--accent')`) → dominio (añadir, intentar verificar → callout) → usuarios (crear, asignar rol) → logout. `@axe-core/playwright` en cada página; teclado en `Dialog`. Comando `pnpm e2e`; no forma parte de `./mvnw verify`.
- **Presupuesto**: `scripts/check-bundle.mjs` tras `next build` lee `.next/app-build-manifest.json`, suma los chunks JS de cada ruta y falla si alguna supera 170 KB (tamaño en disco sin comprimir × 0,33 como estimación gzip; se documenta la aproximación).
- **Cloudflare**: `pnpm cf:build` (`opennextjs-cloudflare build`) debe terminar sin errores; `pnpm cf:preview` arranca `wrangler dev` localmente.
- **Lint/tipos**: `pnpm lint && pnpm typecheck` sin avisos.

## 12. Operación y despliegue

- `frontend/Dockerfile`: multi-stage (`node:24-alpine` build con corepack/pnpm → runner non-root con `.next/standalone`), `PORT=3000`, `HEALTHCHECK` a `/api/health`.
- `infra/docker-compose.prod.yml`: servicio `frontend` (`build: ../frontend`, réplicas `FRONTEND_REPLICAS`, env `API_BASE_URL=http://app:8080`, `BFF_PROXY_TOKEN=${PROXY_TOKEN:?}`, `APP_BASE_DOMAIN`, `CLIENT_IP_HEADER=x-forwarded-for`), `app` recibe `PROXY_TOKEN`. Caddy `routes`: el `handle` final pasa a `reverse_proxy` dinámico sobre `frontend:3000` (misma plantilla que `app_upstream`), `health_uri /api/health`.
- `infra/docker-compose.dev.yml`: sin cambios (frontend con `pnpm dev`).
- `docs/deploy.md` §Frontend: compose; Cloud Run (servicio `frontend` con `API_BASE_URL` = URL interna del servicio backend, `CLIENT_IP_HEADER=x-forwarded-for` con el LB delante); Cloudflare Workers/Pages (`pnpm cf:build && wrangler deploy`, rutas `aulasvirtuales.cloud/*` y `*.aulasvirtuales.cloud/*`, `CLIENT_IP_HEADER=cf-connecting-ip`, secretos con `wrangler secret put`; **dominios propios de tenants requieren Cloudflare for SaaS** — fuera de alcance).
- `frontend/README.md`: arranque, variables, convenciones (tokens, componentes, i18n, tests). `README.md` raíz y `.gitignore` actualizados.
- Memoria: ADR-0018 (frontend BFF, Web APIs, Docker + Cloudflare), ADR-0019 (tokens v2 y tema de referencia `aulas`); ADR-0010 → `aceptada`; `estado-actual`, `backlog`, `aprendizajes`, `00-index`.

## 13. Riesgos y mitigaciones

| Riesgo | Mitigación |
|---|---|
| Refresco paralelo revoca la familia | proxy nunca refresca; single-flight en cliente; redirección secuencial en SSR |
| Rate limit ciego tras el BFF | `X-Proxy-Token` + `X-Forwarded-For` de confianza en backend |
| CSS extra del tenant exfiltra datos | CSP con `img-src`/`font-src`/`connect-src` cerrados a `'self'` + orígenes S3 |
| APIs de Node colándose en el bundle servidor | ESLint `n/no-restricted-import` + `pnpm cf:build` como verificación |
| Tema con fuente no cargable | lista cerrada en backend; `fonts.ts` solo conoce esa lista |
| Bundle crece con Radix/Query | code-splitting por ruta, `check-bundle.mjs` bloquea > 170 KB |
