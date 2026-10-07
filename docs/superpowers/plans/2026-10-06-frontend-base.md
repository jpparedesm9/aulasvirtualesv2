# Frontend base multi-tenant (Next.js) — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Entregar el frontend Next.js de Aulas Virtuales: registro de instituciones, login, administración de tenant y plataforma, editor de temas con vista previa, y la librería de componentes completa del design system AulasVirtuales, servido por un BFF con cookies httpOnly y desplegable en Docker (Caddy/Cloud Run) y en Cloudflare Workers/Pages.

**Architecture:** Monorepo: `backend/` (Spring Boot, ya existente) + `frontend/` (Next.js 16 App Router). El navegador solo habla con el frontend; `app/bff/[...path]/route.ts` reenvía al backend con `X-Forwarded-Host`, `X-Forwarded-For` y `X-Proxy-Token`, y guarda access/refresh en cookies httpOnly. `src/proxy.ts` resuelve el tenant por `Host`, reescribe a los route groups `(platform)`/`(tenant)`, fija la CSP con nonce y decide redirecciones de sesión. El tema llega de `GET /api/public/theme` (tokens v2, esquema nuevo en backend) y se convierte en variables CSS que Tailwind v4 consume vía `@theme inline`.

**Tech Stack:** Next.js 16.4 (App Router, `proxy.ts`, React 19.3), TypeScript ~5.9, pnpm 9 (corepack), Node 24, Tailwind CSS 4.3 (`@tailwindcss/postcss`), `radix-ui` 1.7 (paquete unificado), `class-variance-authority`, `clsx`, `tailwind-merge`, `lucide-react`, `next-intl` 4, `react-hook-form` 7 + `@hookform/resolvers` + `zod` 4, `@tanstack/react-query` 5, `@opennextjs/cloudflare` 1.x + `wrangler` 4, Vitest 5 + Testing Library 16 + `vitest-axe` + `msw` 3 + `@edge-runtime/vm`, Playwright 1.63 + `@axe-core/playwright`, ESLint 10 (`eslint-config-next`, `eslint-plugin-n`). Backend: Spring Boot 4.1.1, Flyway, Testcontainers (ya configurados).

**Spec:** `docs/superpowers/specs/2026-10-06-frontend-base-diseno.md`

## Global Constraints

- Rama de trabajo: `feature/frontend-base` (creada sobre `feature/base-backend`). Commits pequeños por tarea; nunca `push`.
- Backend: cada cambio pasa `cd backend && ./mvnw -q verify` (Testcontainers; Docker debe estar arriba). Convenciones del backend existente (Spring Modulith: API pública en la raíz del módulo, implementación en `internal`; `DomainException`/`ErrorCode`; mensajes en `messages.properties` y `messages_en.properties` con el mismo conjunto de claves).
- Frontend: Node 24 (`source ~/.nvm/nvm.sh && nvm use 24`), pnpm vía `corepack enable`. Versiones a fijar (verificadas en npm el 2026-10-06): `next@16.4.0`, `react@19.3.0`, `react-dom@19.3.0`, `typescript@~5.9` (NO 7.x), `tailwindcss@4.3.3`, `@tailwindcss/postcss@4.3.3`, `radix-ui@1.7.0`, `lucide-react@1.52.0`, `next-intl@4.14.9`, `@tanstack/react-query@5.104.1`, `react-hook-form@7.89.0`, `@hookform/resolvers@5.9.1`, `zod@4.6.5`, `class-variance-authority@0.7.1`, `clsx@2.1.1`, `tailwind-merge@3.7.0`, `@opennextjs/cloudflare@1.20.9`, `wrangler@4.148.0`, `vitest@5.0.3`, `@vitejs/plugin-react@6.1.2`, `jsdom@30.1.2`, `@testing-library/react@16.3.3`, `@testing-library/user-event@14.6.7`, `@testing-library/jest-dom@7.0.1`, `vitest-axe@0.1.0`, `msw@3.0.2`, `@edge-runtime/vm@5.0.0`, `@playwright/test@1.63.0`, `@axe-core/playwright@4.13.0`, `eslint@10.12.0`, `eslint-config-next@16.4.0`, `eslint-plugin-n@18.4.1`. Si una versión exacta no instala, usar la última del mismo major y anotarlo en el reporte.
- **Solo Web APIs en código servidor del frontend** (`src/proxy.ts`, `app/**/route.ts`, Server Components, `lib/**`): `fetch`, `crypto.getRandomValues`, `crypto.subtle`, `Request`/`Response`/`Headers`, `atob`/`btoa`, `TextEncoder`. Prohibidos `fs`, `path`, `crypto` (Node), `os`, `child_process`, `stream`, `node:*` (ESLint lo impone). `scripts/*.mjs` (herramientas de build) sí pueden usar Node.
- **Tokens, no valores:** en `src/**` (salvo `src/styles/tailwind.css` y `src/lib/theme/**`) no hay colores hex ni `px` literales en `className`/`style`; se usan utilidades Tailwind derivadas de tokens (`bg-bg-app`, `text-fg-muted`, `rounded-xl`, `bg-iris-500`).
- Variables de entorno del frontend (servidor): `API_BASE_URL`, `BFF_PROXY_TOKEN`, `APP_BASE_DOMAIN`, `CLIENT_IP_HEADER`, `COOKIE_SECURE`. Ninguna `NEXT_PUBLIC_*` con secretos.
- Cookies: `av_at` (access, `HttpOnly; SameSite=Lax; Path=/`), `av_rt` (refresh, `HttpOnly; SameSite=Strict; Path=/bff/auth`), `av_kind` (`USER|PLATFORM`, `HttpOnly; SameSite=Lax; Path=/`), `av_locale` (`es|en`, sin HttpOnly). `Secure` salvo `COOKIE_SECURE=false`. Nunca atributo `Domain`.
- Copy: sentence case; nunca "empoderar", "desbloquear", "de clase mundial", "viaje de aprendizaje"; todos los textos visibles vienen de `messages/es.json` y `messages/en.json` (mismo conjunto de claves, test lo verifica).
- Accesibilidad: cada componente `ui/` pasa `axe` sin violaciones y es operable con teclado; foco visible con `--shadow-focus`; `prefers-reduced-motion` respetado.
- Presupuesto: JS inicial por ruta ≤ 170 KB (estimación gzip = bytes/3), comprobado por `scripts/check-bundle.mjs` tras `next build`.
- Comandos frontend: `pnpm lint`, `pnpm typecheck`, `pnpm test` (Vitest), `pnpm build` (incluye `check-bundle`), `pnpm e2e` (Playwright), `pnpm cf:build` (OpenNext). Todos deben terminar en 0 al cerrar cada tarea que los toque.
- Lista cerrada de fuentes de tema: `Geist`, `Geist Mono`, `Fraunces`, `Inter`, `Source Sans 3`, `Merriweather`, `IBM Plex Sans`, `Nunito`, `system-ui`.

## Review Focus

1. **Host con puerto, mayúsculas o punto final** (`Instituto1.AulasVirtuales.cloud:3000.`) debe resolver el mismo tenant que `instituto1.aulasvirtuales.cloud`. Test en Task 4 (`host.test.ts`).
2. **`next=` abierto** en `/bff/auth/refresh?next=https://evil.example` o `//evil.example` debe redirigir a `/` y nunca fuera del host. Test en Task 6 (`auth.test.ts`, "GET never redirects off-host").
3. **Dos refrescos simultáneos en el cliente** (dos consultas 401 a la vez) deben producir **una** llamada a `/bff/auth/refresh`. Test en Task 10 (`client.test.ts`).
4. **Overrides con clave desconocida o color inválido** (`color.bg.foo`, `#ggg`) deben devolver 422 `THEME_INVALID` con la ruta exacta y el editor debe resaltar ese campo. Test backend en Task 1 (`ThemeOverridesValidatorTest`) y frontend en Task 13 (`theme-errors.test.ts`).
5. **CSS extra con `url(https://evil)`** no puede exfiltrar: la CSP generada no incluye orígenes externos salvo los de S3 del tenant. Test en Task 5 (`csp.test.ts`).

---

## Mapa de archivos

Backend (modificar/crear):
- `backend/src/main/resources/db/migration/V7__theme_tokens_v2.sql` (crear)
- `backend/src/main/java/cloud/aulasvirtuales/lms/theming/internal/ThemeOverridesValidator.java` (reescribir)
- `backend/src/main/java/cloud/aulasvirtuales/lms/theming/internal/ThemeService.java` (`DEFAULT_THEME`)
- `backend/src/test/java/cloud/aulasvirtuales/lms/theming/internal/ThemeOverridesValidatorTest.java` (crear), `ThemeFlowTest.java` (adaptar)
- `backend/src/main/java/cloud/aulasvirtuales/lms/shared/web/ProxyProperties.java`, `TrustedProxyResolver.java` (crear)
- `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/security/RateLimitFilter.java`, `auth/internal/web/AuthController.java`, `AuthDtos.java`, `tenancy/internal/resolve/TenantContextFilter.java`, `tenancy/internal/web/PublicTenantController.java`, `access/Permissions.java`, `access/internal/PermissionService.java`, `storage/Assets.java`, `storage/StorageEndpoints.java` (crear), `storage/internal/AssetService.java`
- `backend/src/main/java/cloud/aulasvirtuales/lms/platform/internal/DevCorsConfig.java` (eliminar)
- `backend/src/main/resources/application.yml`, `infra/docker-compose.prod.yml`, `infra/.env.example`, `docs/deploy.md`

Frontend (crear todo bajo `frontend/`): ver §3 del spec. Cada tarea lista sus archivos.

---

### Task 1: Backend — tokens de tema v2 (`V7`, validador, tema `aulas` por defecto)

**Files:**
- Create: `backend/src/main/resources/db/migration/V7__theme_tokens_v2.sql`
- Rewrite: `backend/src/main/java/cloud/aulasvirtuales/lms/theming/internal/ThemeOverridesValidator.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/theming/internal/ThemeService.java` (línea `public static final String DEFAULT_THEME = "aurora";` → `"aulas"`)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/theming/internal/ThemeOverridesValidatorTest.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/theming/internal/ThemeFlowTest.java` (sustituir cualquier override del esquema antiguo, p. ej. `{"colors":{"primary":"#112233"}}`, por el nuevo `{"color":{"accent":{"default":"#112233"}}}` y las aserciones `$.tokens.colors.primary` por `$.tokens.color.accent.default`; `$.themeCode` por defecto pasa a ser `aulas`)

**Interfaces:**
- Produces: contrato JSON de `GET /api/public/theme` → `{ themeCode, tokens: <esquema v2>, logoUrl, faviconUrl, customCss, version }` donde `tokens` sigue §4.1 del spec. Consumido por Task 4 (`schema.ts`) y Task 13.

- [ ] **Step 1: Escribir la migración V7**

```sql
-- V7: tokens de tema v2 (capa semántica del design system AulasVirtuales) y tema de referencia `aulas`.
-- Reemplaza los tokens de los 4 temas existentes y vacía overrides (no hay tenants en producción).

INSERT INTO theme(code, name, description, tokens, sort_order) VALUES
('aulas', 'AulasVirtuales', 'Tema de referencia de la plataforma: iris, neutros cálidos, Geist y Fraunces.', '{
  "color": {
    "bg":     {"app":"#fbfbfa","surface":"#ffffff","sunken":"#f7f7f5","elevated":"#ffffff","sidebar":"#f7f7f5","inverse":"#1f1f1d"},
    "fg":     {"primary":"#1f1f1d","default":"#2f2f2c","muted":"#6b6b64","subtle":"#8c8c84","disabled":"#b4b4ac","onBrand":"#ffffff","onStrong":"#ffffff","link":"#4b41d4","linkHover":"#3d36ad"},
    "border": {"subtle":"#e3e3df","default":"#d3d3cd","strong":"#b4b4ac","focus":"#5d54e8"},
    "fill":   {"subtle":"#f1f1ef","subtleHover":"#ebebe8","strong":"#2f2f2c","strongHover":"#1f1f1d"},
    "accent": {"default":"#5d54e8","hover":"#4b41d4","soft":"#f0effe","softHover":"#e1dffd"},
    "status": {"success":"#12b76a","successSoft":"#ecfdf3","info":"#2e90fa","infoSoft":"#eff8ff","warning":"#f79009","warningSoft":"#fffaeb","danger":"#f04438","dangerSoft":"#fef3f2","xp":"#e8a300","xpSoft":"#fff8e1"}
  },
  "font":   {"sans":"Geist","display":"Geist","serif":"Fraunces","mono":"Geist Mono","baseSizePx":15},
  "radius": {"sm":6,"md":10,"lg":14,"xl":20,"2xl":24},
  "shadow": {"focusRing":"rgba(93,84,232,0.18)"},
  "layout": {"navStyle":"sidebar","density":"comfortable","sidebarWidthPx":248},
  "colorScheme": "light"}'::jsonb, 0);

UPDATE theme SET version = version + 1, name = 'Aurora', description = 'Azul institucional, limpio y luminoso.', tokens = '{
  "color": {
    "bg":     {"app":"#f8fafc","surface":"#ffffff","sunken":"#f1f5f9","elevated":"#ffffff","sidebar":"#f1f5f9","inverse":"#0f172a"},
    "fg":     {"primary":"#0f172a","default":"#1e293b","muted":"#64748b","subtle":"#94a3b8","disabled":"#cbd5e1","onBrand":"#ffffff","onStrong":"#ffffff","link":"#1d4ed8","linkHover":"#1e40af"},
    "border": {"subtle":"#e2e8f0","default":"#cbd5e1","strong":"#94a3b8","focus":"#2563eb"},
    "fill":   {"subtle":"#f1f5f9","subtleHover":"#e2e8f0","strong":"#1e293b","strongHover":"#0f172a"},
    "accent": {"default":"#2563eb","hover":"#1d4ed8","soft":"#eff6ff","softHover":"#dbeafe"},
    "status": {"success":"#16a34a","successSoft":"#f0fdf4","info":"#0284c7","infoSoft":"#f0f9ff","warning":"#f59e0b","warningSoft":"#fffbeb","danger":"#dc2626","dangerSoft":"#fef2f2","xp":"#d97706","xpSoft":"#fffbeb"}
  },
  "font":   {"sans":"Inter","display":"Inter","serif":"Fraunces","mono":"Geist Mono","baseSizePx":15},
  "radius": {"sm":4,"md":8,"lg":12,"xl":16,"2xl":20},
  "shadow": {"focusRing":"rgba(37,99,235,0.2)"},
  "layout": {"navStyle":"sidebar","density":"comfortable","sidebarWidthPx":248},
  "colorScheme": "light"}'::jsonb WHERE code = 'aurora';

UPDATE theme SET version = version + 1, name = 'Campus', description = 'Verde académico con acentos cálidos.', tokens = '{
  "color": {
    "bg":     {"app":"#ffffff","surface":"#ffffff","sunken":"#f0fdf4","elevated":"#ffffff","sidebar":"#f0fdf4","inverse":"#052e16"},
    "fg":     {"primary":"#052e16","default":"#1f2937","muted":"#4b5563","subtle":"#6b7280","disabled":"#9ca3af","onBrand":"#ffffff","onStrong":"#ffffff","link":"#15803d","linkHover":"#166534"},
    "border": {"subtle":"#e5e7eb","default":"#d1d5db","strong":"#9ca3af","focus":"#15803d"},
    "fill":   {"subtle":"#f3f4f6","subtleHover":"#e5e7eb","strong":"#1f2937","strongHover":"#052e16"},
    "accent": {"default":"#15803d","hover":"#166534","soft":"#f0fdf4","softHover":"#dcfce7"},
    "status": {"success":"#15803d","successSoft":"#f0fdf4","info":"#0369a1","infoSoft":"#f0f9ff","warning":"#ea580c","warningSoft":"#fff7ed","danger":"#b91c1c","dangerSoft":"#fef2f2","xp":"#ea580c","xpSoft":"#fff7ed"}
  },
  "font":   {"sans":"Source Sans 3","display":"Merriweather","serif":"Merriweather","mono":"Geist Mono","baseSizePx":16},
  "radius": {"sm":4,"md":6,"lg":10,"xl":14,"2xl":18},
  "shadow": {"focusRing":"rgba(21,128,61,0.2)"},
  "layout": {"navStyle":"topbar","density":"comfortable","sidebarWidthPx":248},
  "colorScheme": "light"}'::jsonb WHERE code = 'campus';

UPDATE theme SET version = version + 1, name = 'Slate', description = 'Neutro oscuro, alto contraste, pensado para pantallas largas.', tokens = '{
  "color": {
    "bg":     {"app":"#0f172a","surface":"#1e293b","sunken":"#0b1220","elevated":"#243247","sidebar":"#111a2e","inverse":"#e2e8f0"},
    "fg":     {"primary":"#f1f5f9","default":"#e2e8f0","muted":"#94a3b8","subtle":"#64748b","disabled":"#475569","onBrand":"#0b1220","onStrong":"#0b1220","link":"#7dd3fc","linkHover":"#bae6fd"},
    "border": {"subtle":"#243247","default":"#334155","strong":"#475569","focus":"#38bdf8"},
    "fill":   {"subtle":"#243247","subtleHover":"#2e3d57","strong":"#e2e8f0","strongHover":"#f1f5f9"},
    "accent": {"default":"#38bdf8","hover":"#7dd3fc","soft":"#0c2a3d","softHover":"#113a52"},
    "status": {"success":"#4ade80","successSoft":"#052e16","info":"#38bdf8","infoSoft":"#0c2a3d","warning":"#fbbf24","warningSoft":"#3b2a05","danger":"#f87171","dangerSoft":"#3f0d0d","xp":"#fbbf24","xpSoft":"#3b2a05"}
  },
  "font":   {"sans":"IBM Plex Sans","display":"IBM Plex Sans","serif":"Fraunces","mono":"Geist Mono","baseSizePx":15},
  "radius": {"sm":6,"md":10,"lg":12,"xl":16,"2xl":20},
  "shadow": {"focusRing":"rgba(56,189,248,0.25)"},
  "layout": {"navStyle":"sidebar","density":"compact","sidebarWidthPx":240},
  "colorScheme": "dark"}'::jsonb WHERE code = 'slate';

UPDATE theme SET version = version + 1, name = 'Sunset', description = 'Cálido y cercano, para educación básica.', tokens = '{
  "color": {
    "bg":     {"app":"#fffbf5","surface":"#ffffff","sunken":"#fff1e6","elevated":"#ffffff","sidebar":"#fff1e6","inverse":"#3b0a2a"},
    "fg":     {"primary":"#3b0a2a","default":"#4a1a3a","muted":"#7c5b6a","subtle":"#9a7f8b","disabled":"#c4b0b9","onBrand":"#ffffff","onStrong":"#ffffff","link":"#be185d","linkHover":"#9d174d"},
    "border": {"subtle":"#f3dfd3","default":"#e8c9b8","strong":"#c9a28e","focus":"#db2777"},
    "fill":   {"subtle":"#fff1e6","subtleHover":"#fde6d6","strong":"#4a1a3a","strongHover":"#3b0a2a"},
    "accent": {"default":"#db2777","hover":"#be185d","soft":"#fdf2f8","softHover":"#fce7f3"},
    "status": {"success":"#059669","successSoft":"#ecfdf5","info":"#0284c7","infoSoft":"#f0f9ff","warning":"#f59e0b","warningSoft":"#fffbeb","danger":"#b91c1c","dangerSoft":"#fef2f2","xp":"#f59e0b","xpSoft":"#fffbeb"}
  },
  "font":   {"sans":"Nunito","display":"Nunito","serif":"Fraunces","mono":"Geist Mono","baseSizePx":16},
  "radius": {"sm":8,"md":14,"lg":18,"xl":24,"2xl":28},
  "shadow": {"focusRing":"rgba(219,39,119,0.2)"},
  "layout": {"navStyle":"topbar","density":"comfortable","sidebarWidthPx":248},
  "colorScheme": "light"}'::jsonb WHERE code = 'sunset';

-- Overrides del esquema antiguo ya no validan: se vacían (sin tenants en producción).
UPDATE tenant_theme SET overrides = '{}'::jsonb, version = version + 1, updated_at = now();
```

- [ ] **Step 2: Escribir el test unitario del validador (falla: claves nuevas no existen)**

`backend/src/test/java/cloud/aulasvirtuales/lms/theming/internal/ThemeOverridesValidatorTest.java`:

```java
package cloud.aulasvirtuales.lms.theming.internal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ThemeOverridesValidatorTest {

    private final ThemeOverridesValidator v = new ThemeOverridesValidator();

    @Test
    void acceptsSemanticColorOverride() {
        assertThatCode(() -> v.validate(Map.of("color", Map.of("accent", Map.of("default", "#112233", "hover", "#001122")))))
                .doesNotThrowAnyException();
    }

    @Test
    void acceptsFontsFromClosedListAndNumericRanges() {
        assertThatCode(() -> v.validate(Map.of(
                "font", Map.of("sans", "IBM Plex Sans", "display", "Merriweather", "baseSizePx", 16),
                "radius", Map.of("xl", 24, "2xl", 32),
                "shadow", Map.of("focusRing", "rgba(93,84,232,0.18)"),
                "layout", Map.of("navStyle", "topbar", "density", "compact", "sidebarWidthPx", 240),
                "colorScheme", "dark"))).doesNotThrowAnyException();
    }

    @Test
    void rejectsUnknownColorGroupWithPath() {
        assertThatThrownBy(() -> v.validate(Map.of("color", Map.of("brand", Map.of("default", "#112233")))))
                .isInstanceOf(DomainException.class).hasMessageContaining("color.brand");
    }

    @Test
    void rejectsUnknownColorKeyWithFullPath() {
        assertThatThrownBy(() -> v.validate(Map.of("color", Map.of("bg", Map.of("foo", "#112233")))))
                .isInstanceOf(DomainException.class).hasMessageContaining("color.bg.foo");
    }

    @Test
    void rejectsNonHexColor() {
        assertThatThrownBy(() -> v.validate(Map.of("color", Map.of("bg", Map.of("app", "#ggg")))))
                .isInstanceOf(DomainException.class).hasMessageContaining("color.bg.app");
    }

    @Test
    void rejectsFontOutsideClosedList() {
        assertThatThrownBy(() -> v.validate(Map.of("font", Map.of("sans", "Comic Sans MS"))))
                .isInstanceOf(DomainException.class).hasMessageContaining("font.sans");
    }

    @Test
    void rejectsLegacySchemaKeys() {
        assertThatThrownBy(() -> v.validate(Map.of("colors", Map.of("primary", "#112233"))))
                .isInstanceOf(DomainException.class).hasMessageContaining("colors");
        assertThatThrownBy(() -> v.validate(Map.of("colorScheme", "auto")))
                .isInstanceOf(DomainException.class).hasMessageContaining("colorScheme");
    }

    @Test
    void rejectsOutOfRangeAndFractionalNumbers() {
        assertThatThrownBy(() -> v.validate(Map.of("radius", Map.of("xl", 33)))).hasMessageContaining("radius.xl");
        assertThatThrownBy(() -> v.validate(Map.of("font", Map.of("baseSizePx", 15.5)))).hasMessageContaining("font.baseSizePx");
        assertThatThrownBy(() -> v.validate(Map.of("layout", Map.of("sidebarWidthPx", 199)))).hasMessageContaining("layout.sidebarWidthPx");
        assertThatThrownBy(() -> v.validate(Map.of("radius", Map.of("md", 4294967296L)))).hasMessageContaining("radius.md");
    }

    @Test
    void rejectsFocusRingWithSpacesOrNonRgba() {
        assertThatThrownBy(() -> v.validate(Map.of("shadow", Map.of("focusRing", "rgba(93, 84, 232, 0.18)")))).hasMessageContaining("shadow.focusRing");
        assertThatThrownBy(() -> v.validate(Map.of("shadow", Map.of("focusRing", "#5d54e8")))).hasMessageContaining("shadow.focusRing");
    }
}
```

- [ ] **Step 3: Ejecutar el test para verlo fallar**

Run: `cd backend && ./mvnw -q test -Dtest=ThemeOverridesValidatorTest -Dsurefire.failIfNoSpecifiedTests=false`
Expected: FAIL (`acceptsSemanticColorOverride` lanza `THEME_INVALID` porque `color` es clave desconocida en el validador actual).

- [ ] **Step 4: Reescribir el validador**

`backend/src/main/java/cloud/aulasvirtuales/lms/theming/internal/ThemeOverridesValidator.java`:

```java
package cloud.aulasvirtuales.lms.theming.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Valida overrides del esquema de tokens v2 (ver docs/superpowers/specs/2026-10-06-frontend-base-diseno.md §4). */
@Component
public class ThemeOverridesValidator {

    private static final Pattern HEX = Pattern.compile("^#[0-9a-fA-F]{6}$");
    private static final Pattern RGBA = Pattern.compile("^rgba\\(\\d{1,3},\\d{1,3},\\d{1,3},(0|0?\\.\\d{1,3}|1)\\)$");

    static final Map<String, Set<String>> COLOR_GROUPS = Map.of(
            "bg", Set.of("app", "surface", "sunken", "elevated", "sidebar", "inverse"),
            "fg", Set.of("primary", "default", "muted", "subtle", "disabled", "onBrand", "onStrong", "link", "linkHover"),
            "border", Set.of("subtle", "default", "strong", "focus"),
            "fill", Set.of("subtle", "subtleHover", "strong", "strongHover"),
            "accent", Set.of("default", "hover", "soft", "softHover"),
            "status", Set.of("success", "successSoft", "info", "infoSoft", "warning", "warningSoft",
                    "danger", "dangerSoft", "xp", "xpSoft"));
    static final Set<String> FONT_KEYS = Set.of("sans", "display", "serif", "mono");
    static final Set<String> FONTS = Set.of("Geist", "Geist Mono", "Fraunces", "Inter", "Source Sans 3",
            "Merriweather", "IBM Plex Sans", "Nunito", "system-ui");
    static final Set<String> RADIUS_KEYS = Set.of("sm", "md", "lg", "xl", "2xl");
    private static final Set<String> NAV = Set.of("sidebar", "topbar");
    private static final Set<String> DENSITY = Set.of("comfortable", "compact");
    private static final Set<String> SCHEME = Set.of("light", "dark");

    public void validate(Map<String, Object> o) {
        if (o == null) return;
        for (Map.Entry<String, Object> e : o.entrySet()) {
            switch (e.getKey()) {
                case "color" -> section(e.getValue(), "color").forEach((group, v) -> {
                    Set<String> keys = COLOR_GROUPS.get(group);
                    if (keys == null) fail("color." + group, "clave desconocida");
                    section(v, "color." + group).forEach((k, c) -> {
                        String path = "color." + group + "." + k;
                        if (!keys.contains(k)) fail(path, "clave desconocida");
                        if (!(c instanceof String s) || !HEX.matcher(s).matches()) fail(path, "color hex #RRGGBB");
                    });
                });
                case "font" -> section(e.getValue(), "font").forEach((k, v) -> {
                    if (k.equals("baseSizePx")) range(v, 12, 20, "font.baseSizePx");
                    else if (FONT_KEYS.contains(k)) {
                        if (!(v instanceof String s) || !FONTS.contains(s)) fail("font." + k, "fuente fuera de la lista permitida " + FONTS);
                    } else fail("font." + k, "clave desconocida");
                });
                case "radius" -> section(e.getValue(), "radius").forEach((k, v) -> {
                    if (!RADIUS_KEYS.contains(k)) fail("radius." + k, "clave desconocida");
                    range(v, 0, 32, "radius." + k);
                });
                case "shadow" -> section(e.getValue(), "shadow").forEach((k, v) -> {
                    if (!k.equals("focusRing")) fail("shadow." + k, "clave desconocida");
                    if (!(v instanceof String s) || !RGBA.matcher(s).matches()) fail("shadow.focusRing", "rgba(r,g,b,a) sin espacios");
                });
                case "layout" -> section(e.getValue(), "layout").forEach((k, v) -> {
                    switch (k) {
                        case "navStyle" -> enumValue(v, NAV, "layout.navStyle");
                        case "density" -> enumValue(v, DENSITY, "layout.density");
                        case "sidebarWidthPx" -> range(v, 200, 320, "layout.sidebarWidthPx");
                        default -> fail("layout." + k, "clave desconocida");
                    }
                });
                case "colorScheme" -> enumValue(e.getValue(), SCHEME, "colorScheme");
                default -> fail(e.getKey(), "clave desconocida");
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Object v, String path) {
        if (!(v instanceof Map<?, ?>)) fail(path, "debe ser un objeto");
        return (Map<String, Object>) v;
    }

    private static void range(Object v, int min, int max, String path) {
        // Comparación en double: intValue() envolvería (4294967296 -> 0) y truncaría fracciones (20.9 -> 20)
        if (!(v instanceof Number n)) { fail(path, "entero entre " + min + " y " + max); return; }
        double d = n.doubleValue();
        if (!Double.isFinite(d) || d != Math.rint(d) || d < min || d > max) fail(path, "entero entre " + min + " y " + max);
    }

    private static void enumValue(Object v, Set<String> allowed, String path) {
        if (!(v instanceof String s) || !allowed.contains(s)) fail(path, "uno de " + allowed);
    }

    private static void fail(String path, String why) {
        throw new DomainException(ErrorCode.THEME_INVALID, path + ": " + why);
    }
}
```

- [ ] **Step 5: `DEFAULT_THEME = "aulas"` en `ThemeService` y adaptar `ThemeFlowTest`**

En `ThemeService.java` cambiar la constante. En `ThemeFlowTest.java` buscar `"colors"` / `colors.primary` / `"aurora"` y sustituir por el esquema v2 (`{"color":{"accent":{"default":"#112233"}}}`, `$.tokens.color.accent.default`, `aulas` como tema por defecto). Cualquier aserción sobre un `THEME_INVALID` con `colors.` pasa a `color.`.

- [ ] **Step 6: Ejecutar validador + flujo de temas**

Run: `cd backend && ./mvnw -q test -Dtest='ThemeOverridesValidatorTest,ThemeFlowTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: PASS.

- [ ] **Step 7: Suite completa**

Run: `cd backend && ./mvnw -q verify`
Expected: EXIT 0, 0 failures.

- [ ] **Step 8: Commit**

```bash
git add backend/src/main/resources/db/migration/V7__theme_tokens_v2.sql backend/src/main/java/cloud/aulasvirtuales/lms/theming backend/src/test/java/cloud/aulasvirtuales/lms/theming
git commit -m "feat(theming): tokens de tema v2 con capa semántica del design system y tema aulas por defecto

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 2: Backend — proxy de confianza por token, `capabilities` en `/me`, `storage` en `/public/tenant`, sin CORS dev

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/web/ProxyProperties.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/web/TrustedProxyResolver.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/security/RateLimitFilter.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/web/AuthController.java`, `AuthDtos.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/resolve/TenantContextFilter.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/tenancy/internal/web/PublicTenantController.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/access/Permissions.java`, `access/internal/PermissionService.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/StorageEndpoints.java`; Modify: `storage/Assets.java`, `storage/internal/AssetService.java`
- Delete: `backend/src/main/java/cloud/aulasvirtuales/lms/platform/internal/DevCorsConfig.java`
- Modify: `backend/src/main/resources/application.yml` (`app.proxy.token: ${PROXY_TOKEN:}`), `backend/src/test/resources/application-test.yml` (`app.proxy.token: test-proxy-token`)
- Create: `backend/src/test/java/cloud/aulasvirtuales/lms/shared/web/TrustedProxyResolverTest.java`, `backend/src/test/java/cloud/aulasvirtuales/lms/auth/internal/security/ProxyTokenFlowTest.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/auth/internal/security/RateLimitFilterTest.java` (constructor nuevo)
- Modify: `infra/docker-compose.prod.yml`, `infra/.env.example`, `docs/deploy.md`

**Interfaces:**
- Produces: `GET /api/auth/me` → `{ id, kind: "USER"|"PLATFORM", email, displayName, locale, roles: string[], capabilities: string[] }`. `GET /api/public/tenant` → `{ id, slug, name, status, defaultLocale, supportedLocales, primaryHostname, storage: { publicBaseUrl, uploadOrigin } }`. Cabeceras aceptadas desde el BFF: `X-Proxy-Token`, `X-Forwarded-Host`, `X-Forwarded-For` (una IP). Consumido por Tasks 5, 6, 9, 10.

- [ ] **Step 1: Test unitario del resolver (falla: clase no existe)**

```java
package cloud.aulasvirtuales.lms.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class TrustedProxyResolverTest {

    private static MockHttpServletRequest req(String remote, String token, String xff, String xfh) {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/api/auth/login");
        r.setRemoteAddr(remote);
        r.setServerName("backend.internal");
        if (token != null) r.addHeader("X-Proxy-Token", token);
        if (xff != null) r.addHeader("X-Forwarded-For", xff);
        if (xfh != null) r.addHeader("X-Forwarded-Host", xfh);
        return r;
    }

    @Test
    void validTokenTrustsForwardedHeaders() {
        TrustedProxyResolver res = new TrustedProxyResolver(new ProxyProperties(0, "s3cret"));
        MockHttpServletRequest r = req("10.0.0.5", "s3cret", "203.0.113.9", "inst.aulasvirtuales.cloud");
        assertThat(res.clientIp(r)).isEqualTo("203.0.113.9");
        assertThat(res.host(r)).isEqualTo("inst.aulasvirtuales.cloud");
    }

    @Test
    void validTokenWithListTakesFirstEntry() {
        TrustedProxyResolver res = new TrustedProxyResolver(new ProxyProperties(0, "s3cret"));
        assertThat(res.clientIp(req("10.0.0.5", "s3cret", "203.0.113.9, 10.0.0.5", null))).isEqualTo("203.0.113.9");
    }

    @Test
    void wrongTokenFallsBackToHopLogic() {
        TrustedProxyResolver res = new TrustedProxyResolver(new ProxyProperties(0, "s3cret"));
        MockHttpServletRequest r = req("10.0.0.5", "nope", "203.0.113.9", "inst.aulasvirtuales.cloud");
        assertThat(res.clientIp(r)).isEqualTo("10.0.0.5");
        assertThat(res.host(r)).isEqualTo("backend.internal");
    }

    @Test
    void blankConfiguredTokenNeverTrustsHeader() {
        TrustedProxyResolver res = new TrustedProxyResolver(new ProxyProperties(1, ""));
        assertThat(res.clientIp(req("10.0.0.5", "", "a, b", null))).isEqualTo("b");   // lógica de saltos
        assertThat(res.host(req("10.0.0.5", "", null, "x"))).isEqualTo("backend.internal");
    }

    @Test
    void validTokenWithoutForwardedHostUsesServerName() {
        TrustedProxyResolver res = new TrustedProxyResolver(new ProxyProperties(0, "s3cret"));
        assertThat(res.host(req("10.0.0.5", "s3cret", null, null))).isEqualTo("backend.internal");
    }
}
```

- [ ] **Step 2: Ejecutar para verlo fallar**

Run: `cd backend && ./mvnw -q test -Dtest=TrustedProxyResolverTest -Dsurefire.failIfNoSpecifiedTests=false`
Expected: FAIL de compilación (`TrustedProxyResolver` y constructor de 2 argumentos no existen).

- [ ] **Step 3: `ProxyProperties` con `token` y el resolver**

`ProxyProperties.java`:

```java
package cloud.aulasvirtuales.lms.shared.web;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code trustedHops}: proxies de confianza delante de la aplicación (cada uno añade una entrada a X-Forwarded-For);
 * 0 = la IP del cliente es la del socket. {@code token}: secreto compartido con el BFF; si la petición trae
 * X-Proxy-Token igual, X-Forwarded-For (una IP) y X-Forwarded-Host se aceptan tal cual. Ver docs/deploy.md §0.4.
 */
@ConfigurationProperties("app.proxy")
public record ProxyProperties(int trustedHops, String token) {
    public ProxyProperties {
        if (trustedHops < 0) throw new IllegalArgumentException("app.proxy.trusted-hops no puede ser negativo");
        token = token == null ? "" : token.trim();
    }
    public boolean hasToken() { return !token.isEmpty(); }
}
```

`TrustedProxyResolver.java`:

```java
package cloud.aulasvirtuales.lms.shared.web;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import org.springframework.stereotype.Component;

/** IP y host del cliente real: por token del BFF (X-Proxy-Token) o, si no, por número de saltos de confianza. */
@Component
public class TrustedProxyResolver {

    public static final String TOKEN_HEADER = "X-Proxy-Token";

    private final ProxyProperties props;

    public TrustedProxyResolver(ProxyProperties props) {
        this.props = props;
    }

    public boolean isTrustedProxy(HttpServletRequest req) {
        if (!props.hasToken()) return false;
        String presented = req.getHeader(TOKEN_HEADER);
        if (presented == null) return false;
        return MessageDigest.isEqual(presented.getBytes(StandardCharsets.UTF_8), props.token().getBytes(StandardCharsets.UTF_8));
    }

    public String clientIp(HttpServletRequest req) {
        if (isTrustedProxy(req)) {
            List<String> chain = forwardedFor(req);
            if (!chain.isEmpty()) return chain.get(0);   // el BFF envía una sola IP; con lista, la primera es la suya
        }
        return clientIpByHops(req, props.trustedHops());
    }

    public String host(HttpServletRequest req) {
        if (isTrustedProxy(req)) {
            String h = req.getHeader("X-Forwarded-Host");
            if (h != null && !h.isBlank()) return h.split(",")[0].trim();
        }
        return req.getServerName();
    }

    /**
     * IP del cliente tras {@code trustedHops} proxies de confianza. Cada proxy añade (a la derecha) la IP de quien le
     * habló, así que solo las últimas {@code trustedHops} entradas son fiables: se toma la de índice {@code size - hops}.
     * Con 0 saltos, o si la cadena es más corta de lo esperado, se usa la IP del socket.
     */
    public static String clientIpByHops(HttpServletRequest req, int trustedHops) {
        if (trustedHops <= 0) return req.getRemoteAddr();
        List<String> chain = forwardedFor(req);
        int idx = chain.size() - trustedHops;
        return idx >= 0 ? chain.get(idx) : req.getRemoteAddr();
    }

    private static List<String> forwardedFor(HttpServletRequest req) {
        Enumeration<String> headers = req.getHeaders("X-Forwarded-For");
        List<String> chain = new ArrayList<>();
        while (headers != null && headers.hasMoreElements()) {
            for (String part : headers.nextElement().split(",")) {
                String ip = part.trim();
                if (!ip.isEmpty()) chain.add(ip);
            }
        }
        return chain;
    }
}
```

- [ ] **Step 4: Usar el resolver en `RateLimitFilter`, `AuthController`, `TenantContextFilter`**

`RateLimitFilter`: constructor `RateLimitFilter(ProblemAdvice problems, RateLimitProperties props, TrustedProxyResolver proxy)`; campo `private final TrustedProxyResolver proxy;`; en `doFilterInternal` → `String key = path + "|" + proxy.clientIp(req);`. Sustituir el cuerpo del método estático `clientIp(HttpServletRequest, int)` por `return TrustedProxyResolver.clientIpByHops(req, trustedHops);` (mantiene los tests existentes). Eliminar el campo `trustedHops` y los imports sin uso (`ArrayList`, `Enumeration`, `List`, `ProxyProperties`).

`RateLimitFilterTest`: construir con `new RateLimitFilter(new ProblemAdvice(messages), new RateLimitProperties(1, 1, 1, 1), new TrustedProxyResolver(new ProxyProperties(1, "")))`.

`AuthController`: sustituir el campo `ProxyProperties proxy` por `TrustedProxyResolver proxy` (constructor) y las dos llamadas `RateLimitFilter.clientIp(req, proxy.trustedHops())` por `proxy.clientIp(req)`.

`TenantContextFilter`: añadir `TrustedProxyResolver proxy` al constructor y usar `String host = HostNormalizer.normalize(proxy.host(request));`.

- [ ] **Step 5: `capabilities` en `/me`**

`Permissions.java`: añadir `/** Capabilities efectivas del usuario en el nodo raíz del tenant (nearest-wins, PROHIBIT absoluto). */ List<String> capabilitiesOf(UUID userId);`.

`PermissionService.java`: inyectar `org.springframework.jdbc.core.JdbcTemplate jdbc` (ya hay `spring-boot-starter-data-jpa`, que trae `spring-jdbc`) e implementar

```java
    @Override
    @Transactional(readOnly = true)
    public List<String> capabilitiesOf(UUID userId) {
        List<String> all = jdbc.queryForList("SELECT code FROM capability ORDER BY code", String.class);
        return all.stream().filter(code -> has(userId, code)).toList();
    }
```

`AuthDtos.MeResponse`: `public record MeResponse(String id, String kind, String email, String displayName, String locale, List<String> roles, List<String> capabilities) { }`.

`AuthController.me()`: plataforma → `List.of("PLATFORM_ADMIN")`, `List.of("platform:*")`; usuario → `permissions.rolesOf(u.id())`, `permissions.capabilitiesOf(u.id())`.

- [ ] **Step 6: `storage` en `/api/public/tenant` y borrar `DevCorsConfig`**

`PublicTenantController` no puede inyectar `storage.internal.StorageProperties` (Modulith prohíbe `internal` de otro módulo). Añadir al módulo `storage` la API pública:

```java
package cloud.aulasvirtuales.lms.storage;

/** Orígenes que el frontend necesita en su CSP: base pública de assets y origen de las subidas prefirmadas. */
public record StorageEndpoints(String publicBaseUrl, String uploadOrigin) { }
```

En `storage/Assets.java` añadir `StorageEndpoints endpoints();`. En `AssetService` implementar con `StorageProperties props`:

```java
    @Override
    public StorageEndpoints endpoints() {
        java.net.URI u = java.net.URI.create(props.endpoint());
        String origin = u.getScheme() + "://" + u.getHost() + (u.getPort() == -1 ? "" : ":" + u.getPort());
        return new StorageEndpoints(props.publicBaseUrl(), origin);
    }
```

`PublicTenantController.tenant()`: inyectar `Assets assets`; construir `new LinkedHashMap<String, Object>()` con las 7 claves actuales y `put("storage", Map.of("publicBaseUrl", ep.publicBaseUrl(), "uploadOrigin", ep.uploadOrigin()))`.

Eliminar `platform/internal/DevCorsConfig.java`. Comprobar `grep -rn "cors" backend/src/main/java`: si `SecurityConfig` tiene `.cors(Customizer.withDefaults())`, quitarlo.

- [ ] **Step 7: Test de integración del token de proxy**

`backend/src/test/java/cloud/aulasvirtuales/lms/auth/internal/security/ProxyTokenFlowTest.java`:

```java
package cloud.aulasvirtuales.lms.auth.internal.security;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class ProxyTokenFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    TestFixtures.ProvisionedTenant t;

    @BeforeEach
    void seed() { t = fixtures.provision("pxy"); }

    /** Login sin cabecera Host del tenant: solo X-Forwarded-Host + token válido deben resolver el tenant. */
    private MvcTestResult loginVia(String token, String forwardedHost, String forwardedFor) {
        var req = mvc.post().uri("/api/auth/login").header("Host", "backend.internal")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(t.adminEmail(), t.adminPassword()));
        if (token != null) req = req.header("X-Proxy-Token", token);
        if (forwardedHost != null) req = req.header("X-Forwarded-Host", forwardedHost);
        if (forwardedFor != null) req = req.header("X-Forwarded-For", forwardedFor);
        return req.exchange();
    }

    @Test
    void validTokenResolvesTenantFromForwardedHost() {
        assertThat(loginVia("test-proxy-token", t.host(), "203.0.113.9")).hasStatusOk();
    }

    @Test
    void wrongTokenDoesNotResolveTenantFromForwardedHost() {
        // Sin token válido, X-Forwarded-Host se ignora: backend.internal no es un tenant → 404 TENANT_NOT_FOUND
        assertThat(loginVia("wrong", t.host(), "203.0.113.9")).hasStatus(404);
    }

    @Test
    void meExposesCapabilitiesAndPublicTenantExposesStorage() throws Exception {
        String body = loginVia("test-proxy-token", t.host(), "203.0.113.9").getResponse().getContentAsString();
        String token = JsonPath.read(body, "$.accessToken");
        assertThat(mvc.get().uri("/api/auth/me").header("Host", t.host()).header("Authorization", "Bearer " + token).exchange())
                .hasStatusOk().bodyJson().extractingPath("$.capabilities").asArray().contains("tenant:theme:manage", "users:manage");
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", t.host()).exchange())
                .hasStatusOk().bodyJson().extractingPath("$.storage.uploadOrigin").asString().startsWith("http");
    }
}
```

Añadir a `backend/src/test/resources/application-test.yml` (fusionar bajo la clave `app:` si ya existe):

```yaml
app:
  proxy:
    token: test-proxy-token
```

Nota: con `forward-headers-strategy=framework`, `ForwardedHeaderFilter` ya aplica `X-Forwarded-Host` a `getServerName()` en MockMvc solo si el filtro está registrado en el contexto de test; el test `wrongTokenDoesNotResolveTenantFromForwardedHost` asume que con token incorrecto el host efectivo es `backend.internal`. Si el test falla porque `ForwardedHeaderFilter` honra la cabecera sin token, es un hallazgo real (ya documentado en `memory/tasks/backlog.md`): cambiar la aserción a "con token incorrecto Y sin `X-Forwarded-Host`" y anotar en el reporte que el host sigue dependiendo de `framework`.

- [ ] **Step 8: Configuración, compose y docs**

`application.yml` bajo `app.proxy`: `token: ${PROXY_TOKEN:}` con comentario `# Secreto compartido con el BFF del frontend (X-Proxy-Token). Vacío = desactivado.`
`infra/docker-compose.prod.yml` servicio `app`: `PROXY_TOKEN: ${PROXY_TOKEN:?PROXY_TOKEN es obligatoria}`. `infra/.env.example`: línea `PROXY_TOKEN=` con comentario `# openssl rand -hex 32; mismo valor que BFF_PROXY_TOKEN del frontend`.
`docs/deploy.md` §0.4: párrafo "**`PROXY_TOKEN`**: el frontend (BFF) se identifica con `X-Proxy-Token`; con token válido el backend toma la IP del cliente de `X-Forwarded-For` y el tenant de `X-Forwarded-Host` tal como los envía el BFF. Sin token válido se aplica `PROXY_TRUSTED_HOPS`."

- [ ] **Step 9: Suite completa**

Run: `cd backend && ./mvnw -q verify`
Expected: EXIT 0.

- [ ] **Step 10: Commit**

```bash
git add backend infra/docker-compose.prod.yml infra/.env.example docs/deploy.md
git commit -m "feat(api): proxy de confianza por X-Proxy-Token, capabilities en /me, storage en /public/tenant y sin CORS dev

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---
### Task 3: Frontend — scaffold Next.js 16, Tailwind v4 con tokens, ESLint, Vitest, fuentes, marca y `check-bundle`

**Files:**
- Create: `frontend/package.json`, `frontend/.nvmrc`, `frontend/.npmrc`, `frontend/tsconfig.json`, `frontend/next.config.ts`, `frontend/postcss.config.mjs`, `frontend/eslint.config.mjs`, `frontend/vitest.config.ts`, `frontend/vitest.setup.ts`, `frontend/.gitignore`, `frontend/.env.example`
- Create: `frontend/src/styles/tailwind.css`, `frontend/src/app/layout.tsx` (mínimo, se completa en Task 5), `frontend/src/app/page.tsx` (placeholder, se sustituye en Task 11), `frontend/src/app/api/health/route.ts`, `frontend/src/i18n/request.ts` (stub, se completa en Task 9)
- Create: `frontend/src/lib/fonts.ts`, `frontend/public/brand/logo-mark.svg`, `frontend/public/brand/logo-lockup.svg`
- Create: `frontend/scripts/check-bundle.mjs`
- Create: `frontend/src/lib/utils/cn.ts`, `frontend/src/lib/utils/cn.test.ts`
- Modify: `.gitignore` (raíz; ya tiene `frontend/node_modules/` y `frontend/.next/`; añadir `frontend/.open-next/`, `frontend/playwright-report/`, `frontend/test-results/`, `frontend/.env`)

**Interfaces:**
- Produces: `cn(...inputs: ClassValue[]): string` (clsx + tailwind-merge); utilidades Tailwind `bg-bg-*`, `text-fg-*`, `border-border-*`, `bg-fill-*`, `bg-accent`, `bg-accent-soft`, `text-status-*`, `bg-status-*-soft`, `rounded-sm|md|lg|xl|2xl`, `shadow-xs|sm|md|lg|xl|focus`, `font-sans|display|serif|mono`, primitivas `bg-iris-500`, `bg-neutral-150`, etc.; variables de fuente `--font-geist`, `--font-geist-mono`, `--font-fraunces` (de `next/font`); utilidades `ds-overline`, `ds-numeral`, `focus-ring`. Consumido por todas las tareas frontend.

- [ ] **Step 1: Crear el proyecto**

```bash
source ~/.nvm/nvm.sh && nvm use 24 && corepack enable
cd /Users/juanpabloparedesmunoz/Documents/LocalDevelopment/aulasvirtualesv2
pnpm dlx create-next-app@16.4.0 frontend --ts --app --src-dir --tailwind --eslint --import-alias "@/*" --use-pnpm --skip-install
cd frontend && echo 24 > .nvmrc && printf 'engine-strict=true\n' > .npmrc
```

Si `create-next-app` pregunta por React Compiler, responder **no**. Sustituir el `package.json` generado por este (ajustar versiones a Global Constraints):

```json
{
  "name": "aulasvirtuales-frontend",
  "private": true,
  "version": "0.1.0",
  "packageManager": "pnpm@9.15.0",
  "engines": { "node": ">=24" },
  "scripts": {
    "dev": "next dev --port 3000",
    "build": "next build && node scripts/check-bundle.mjs",
    "start": "next start --port 3000",
    "lint": "eslint .",
    "typecheck": "tsc --noEmit",
    "test": "vitest run",
    "test:watch": "vitest",
    "e2e": "playwright test",
    "cf:build": "opennextjs-cloudflare build",
    "cf:preview": "opennextjs-cloudflare build && opennextjs-cloudflare preview",
    "cf:deploy": "opennextjs-cloudflare build && opennextjs-cloudflare deploy"
  },
  "dependencies": {
    "@hookform/resolvers": "5.9.1",
    "@opennextjs/cloudflare": "1.20.9",
    "@tanstack/react-query": "5.104.1",
    "class-variance-authority": "0.7.1",
    "clsx": "2.1.1",
    "lucide-react": "1.52.0",
    "next": "16.4.0",
    "next-intl": "4.14.9",
    "radix-ui": "1.7.0",
    "react": "19.3.0",
    "react-dom": "19.3.0",
    "react-hook-form": "7.89.0",
    "server-only": "0.0.1",
    "tailwind-merge": "3.7.0",
    "zod": "4.6.5"
  },
  "devDependencies": {
    "@axe-core/playwright": "4.13.0",
    "@edge-runtime/vm": "5.0.0",
    "@playwright/test": "1.63.0",
    "@tailwindcss/postcss": "4.3.3",
    "@testing-library/jest-dom": "7.0.1",
    "@testing-library/react": "16.3.3",
    "@testing-library/user-event": "14.6.7",
    "@types/node": "^24",
    "@types/react": "^19",
    "@types/react-dom": "^19",
    "@vitejs/plugin-react": "6.1.2",
    "eslint": "10.12.0",
    "eslint-config-next": "16.4.0",
    "eslint-plugin-n": "18.4.1",
    "jsdom": "30.1.2",
    "msw": "3.0.2",
    "tailwindcss": "4.3.3",
    "typescript": "~5.9.0",
    "vitest": "5.0.3",
    "vitest-axe": "0.1.0",
    "wrangler": "4.148.0"
  }
}
```

Luego `pnpm install`. Si alguna versión exacta no existe, usar la última del mismo major y anotarlo en el reporte.

- [ ] **Step 2: `tsconfig.json`, `next.config.ts`, `postcss.config.mjs`, stub i18n**

`tsconfig.json`:

```json
{
  "compilerOptions": {
    "target": "ES2022",
    "lib": ["dom", "dom.iterable", "esnext"],
    "allowJs": false,
    "skipLibCheck": true,
    "strict": true,
    "noUncheckedIndexedAccess": true,
    "noImplicitOverride": true,
    "noEmit": true,
    "esModuleInterop": true,
    "module": "esnext",
    "moduleResolution": "bundler",
    "resolveJsonModule": true,
    "isolatedModules": true,
    "jsx": "preserve",
    "incremental": true,
    "types": ["vitest/globals", "@testing-library/jest-dom"],
    "plugins": [{ "name": "next" }],
    "paths": { "@/*": ["./src/*"] }
  },
  "include": ["next-env.d.ts", "**/*.ts", "**/*.tsx", ".next/types/**/*.ts", "vitest.setup.ts"],
  "exclude": ["node_modules", ".open-next", "e2e"]
}
```

`next.config.ts`:

```ts
import type { NextConfig } from 'next';
import createNextIntlPlugin from 'next-intl/plugin';
import { initOpenNextCloudflareForDev } from '@opennextjs/cloudflare';

initOpenNextCloudflareForDev();

const withNextIntl = createNextIntlPlugin('./src/i18n/request.ts');

const nextConfig: NextConfig = {
  output: 'standalone',
  reactStrictMode: true,
  poweredByHeader: false,
  images: { unoptimized: true },
};

export default withNextIntl(nextConfig);
```

`src/i18n/request.ts` (stub hasta Task 9):

```ts
import { getRequestConfig } from 'next-intl/server';
export default getRequestConfig(async () => ({ locale: 'es', messages: {} }));
```

`postcss.config.mjs`:

```js
export default { plugins: { '@tailwindcss/postcss': {} } };
```

- [ ] **Step 3: Tailwind con tokens (`src/styles/tailwind.css`)**

```css
@import 'tailwindcss';

/* AulasVirtuales — primitivas fijas (no editables por tema) + puente a los tokens semánticos
   que el tema inyecta en :root (ver lib/theme/css.ts). */

@theme {
  --color-*: initial;

  --color-neutral-0: #ffffff; --color-neutral-25: #fbfbfa; --color-neutral-50: #f7f7f5; --color-neutral-100: #f1f1ef;
  --color-neutral-150: #ebebe8; --color-neutral-200: #e3e3df; --color-neutral-300: #d3d3cd; --color-neutral-400: #b4b4ac;
  --color-neutral-500: #8c8c84; --color-neutral-600: #6b6b64; --color-neutral-700: #4a4a45; --color-neutral-800: #2f2f2c;
  --color-neutral-900: #1f1f1d; --color-neutral-1000: #0d0d0c;

  --color-iris-50: #f0effe; --color-iris-100: #e1dffd; --color-iris-200: #c4c0fa; --color-iris-300: #a59ef6;
  --color-iris-400: #837bf0; --color-iris-500: #5d54e8; --color-iris-600: #4b41d4; --color-iris-700: #3d36ad;
  --color-iris-800: #322c87; --color-iris-900: #28235e;

  --color-citrus-50: #fff8e1; --color-citrus-100: #ffefb8; --color-citrus-200: #ffe384; --color-citrus-300: #ffd342;
  --color-citrus-400: #f9bf16; --color-citrus-500: #e8a300; --color-citrus-600: #c08400; --color-citrus-700: #8f6300;

  --color-leaf-50: #ecfdf3; --color-leaf-100: #d1fadf; --color-leaf-200: #a6f4c5; --color-leaf-300: #6ce9a6;
  --color-leaf-400: #32d583; --color-leaf-500: #12b76a; --color-leaf-600: #039855; --color-leaf-700: #027a48; --color-leaf-800: #05603a;

  --color-coral-50: #fff2ef; --color-coral-100: #ffe2db; --color-coral-200: #ffc4b6; --color-coral-300: #ffa088;
  --color-coral-400: #ff7a5b; --color-coral-500: #f55a3a; --color-coral-600: #d63b1f;

  --color-sky-50: #eff8ff; --color-sky-100: #d1e9ff; --color-sky-200: #b2ddff; --color-sky-300: #84caff;
  --color-sky-400: #53b1fd; --color-sky-500: #2e90fa; --color-sky-600: #1570ef; --color-sky-700: #175cd3;

  --color-danger-50: #fef3f2; --color-danger-100: #fee4e2; --color-danger-300: #fda29b; --color-danger-500: #f04438;
  --color-danger-600: #d92d20; --color-danger-700: #b42318;
  --color-warning-50: #fffaeb; --color-warning-100: #fef0c7; --color-warning-300: #fec84b; --color-warning-500: #f79009;
  --color-warning-600: #dc6803; --color-warning-700: #b54708;

  --color-white: #ffffff; --color-black: #0d0d0c; --color-transparent: transparent; --color-current: currentColor;

  --spacing-0: 0; --spacing-1: 2px; --spacing-2: 4px; --spacing-3: 6px; --spacing-4: 8px; --spacing-5: 12px;
  --spacing-6: 16px; --spacing-7: 20px; --spacing-8: 24px; --spacing-9: 32px; --spacing-10: 40px;
  --spacing-11: 56px; --spacing-12: 72px; --spacing-13: 96px;

  --shadow-xs: 0 1px 2px rgba(15, 15, 12, 0.04);
  --shadow-sm: 0 2px 6px rgba(15, 15, 12, 0.05), 0 1px 2px rgba(15, 15, 12, 0.04);
  --shadow-md: 0 6px 16px rgba(15, 15, 12, 0.06), 0 2px 4px rgba(15, 15, 12, 0.04);
  --shadow-lg: 0 16px 40px rgba(15, 15, 12, 0.08), 0 4px 10px rgba(15, 15, 12, 0.04);
  --shadow-xl: 0 28px 64px rgba(15, 15, 12, 0.12), 0 8px 20px rgba(15, 15, 12, 0.05);

  --tracking-tight: -0.02em; --tracking-tighter: -0.035em; --tracking-caps: 0.08em;

  --breakpoint-sidebar: 64rem; /* 1024px: el sidebar se oculta por debajo */
}

/* Tokens semánticos: referencian variables que el tema define en :root → requieren `inline`. */
@theme inline {
  --color-bg-app: var(--bg-app); --color-bg-surface: var(--bg-surface); --color-bg-sunken: var(--bg-sunken);
  --color-bg-elevated: var(--bg-elevated); --color-bg-sidebar: var(--bg-sidebar); --color-bg-inverse: var(--bg-inverse);

  --color-fg-primary: var(--fg-primary); --color-fg-default: var(--fg-default); --color-fg-muted: var(--fg-muted);
  --color-fg-subtle: var(--fg-subtle); --color-fg-disabled: var(--fg-disabled); --color-fg-on-brand: var(--fg-on-brand);
  --color-fg-on-strong: var(--fg-on-strong); --color-fg-link: var(--fg-link); --color-fg-link-hover: var(--fg-link-hover);

  --color-border-subtle: var(--border-subtle); --color-border-default: var(--border-default);
  --color-border-strong: var(--border-strong); --color-border-focus: var(--border-focus);

  --color-fill-subtle: var(--fill-subtle); --color-fill-subtle-hover: var(--fill-subtle-hover);
  --color-fill-strong: var(--fill-strong); --color-fill-strong-hover: var(--fill-strong-hover);

  --color-accent: var(--accent); --color-accent-hover: var(--accent-hover);
  --color-accent-soft: var(--accent-soft); --color-accent-soft-hover: var(--accent-soft-hover);

  --color-status-success: var(--status-success); --color-status-success-soft: var(--status-success-soft);
  --color-status-info: var(--status-info); --color-status-info-soft: var(--status-info-soft);
  --color-status-warning: var(--status-warning); --color-status-warning-soft: var(--status-warning-soft);
  --color-status-danger: var(--status-danger); --color-status-danger-soft: var(--status-danger-soft);
  --color-status-xp: var(--status-xp); --color-status-xp-soft: var(--status-xp-soft);

  --radius-sm: var(--radius-sm); --radius-md: var(--radius-md); --radius-lg: var(--radius-lg);
  --radius-xl: var(--radius-xl); --radius-2xl: var(--radius-2xl); --radius-full: 9999px;

  --shadow-focus: var(--shadow-focus);

  --font-sans: var(--font-sans); --font-display: var(--font-display); --font-serif: var(--font-serif); --font-mono: var(--font-mono);
}

/* Valores por defecto (tema `aulas`) por si la hoja del tema no llega: la app nunca queda sin color. */
:root {
  --bg-app: #fbfbfa; --bg-surface: #ffffff; --bg-sunken: #f7f7f5; --bg-elevated: #ffffff; --bg-sidebar: #f7f7f5; --bg-inverse: #1f1f1d;
  --fg-primary: #1f1f1d; --fg-default: #2f2f2c; --fg-muted: #6b6b64; --fg-subtle: #8c8c84; --fg-disabled: #b4b4ac;
  --fg-on-brand: #ffffff; --fg-on-strong: #ffffff; --fg-link: #4b41d4; --fg-link-hover: #3d36ad;
  --border-subtle: #e3e3df; --border-default: #d3d3cd; --border-strong: #b4b4ac; --border-focus: #5d54e8;
  --fill-subtle: #f1f1ef; --fill-subtle-hover: #ebebe8; --fill-strong: #2f2f2c; --fill-strong-hover: #1f1f1d;
  --accent: #5d54e8; --accent-hover: #4b41d4; --accent-soft: #f0effe; --accent-soft-hover: #e1dffd;
  --status-success: #12b76a; --status-success-soft: #ecfdf3; --status-info: #2e90fa; --status-info-soft: #eff8ff;
  --status-warning: #f79009; --status-warning-soft: #fffaeb; --status-danger: #f04438; --status-danger-soft: #fef3f2;
  --status-xp: #e8a300; --status-xp-soft: #fff8e1;
  --font-sans: var(--font-geist), 'Geist', ui-sans-serif, system-ui, sans-serif;
  --font-display: var(--font-geist), 'Geist', ui-sans-serif, system-ui, sans-serif;
  --font-serif: var(--font-fraunces), 'Fraunces', Georgia, serif;
  --font-mono: var(--font-geist-mono), 'Geist Mono', ui-monospace, Menlo, monospace;
  --font-base-size: 15px;
  --radius-sm: 6px; --radius-md: 10px; --radius-lg: 14px; --radius-xl: 20px; --radius-2xl: 24px;
  --shadow-focus: 0 0 0 4px rgba(93, 84, 232, 0.18);
  --sidebar-width: 248px; --topbar-height: 60px; --content-max: 1180px; --rail-width: 320px;
}

html { font-size: var(--font-base-size); }
body { background: var(--bg-app); color: var(--fg-default); font-family: var(--font-sans); -webkit-font-smoothing: antialiased; text-rendering: optimizeLegibility; }
:root[data-theme='dark'] { color-scheme: dark; }
:root[data-density='compact'] { --topbar-height: 52px; }

@media (prefers-reduced-motion: reduce) {
  *, *::before, *::after { animation-duration: 0.01ms !important; transition-duration: 0.01ms !important; }
}

@utility ds-overline { font-size: 11px; line-height: 1.2; letter-spacing: var(--tracking-caps); font-weight: 600; text-transform: uppercase; color: var(--fg-muted); }
@utility ds-numeral { font-family: var(--font-serif); font-feature-settings: 'ss01', 'tnum'; font-weight: 500; letter-spacing: var(--tracking-tight); }
@utility focus-ring { outline: none; box-shadow: var(--shadow-focus); border-color: var(--border-focus); }
```

- [ ] **Step 4: Fuentes y marca**

`src/lib/fonts.ts`:

```ts
import { Fraunces, Geist, Geist_Mono } from 'next/font/google';

export const geist = Geist({ subsets: ['latin'], variable: '--font-geist', display: 'swap' });
export const geistMono = Geist_Mono({ subsets: ['latin'], variable: '--font-geist-mono', display: 'swap' });
export const fraunces = Fraunces({ subsets: ['latin'], variable: '--font-fraunces', display: 'swap', axes: ['opsz'] });

/** Clases para <html>: exponen las variables de fuente de marca. Las fuentes alternativas se añaden en Task 9. */
export const fontClassNames = `${geist.variable} ${geistMono.variable} ${fraunces.variable}`;
```

Copiar los SVG del design system:

```bash
mkdir -p frontend/public/brand
cp "/Users/juanpabloparedesmunoz/Downloads/AulasVirtuales_Design_System/assets/logo-mark.svg" frontend/public/brand/logo-mark.svg
cp "/Users/juanpabloparedesmunoz/Downloads/AulasVirtuales_Design_System/assets/logo-lockup.svg" frontend/public/brand/logo-lockup.svg
```

Si la carpeta no existe, crear `logo-mark.svg` con este contenido y `logo-lockup.svg` igual pero con `width="200" viewBox="0 0 200 40"` y, tras el último `<rect>`, `<text x="52" y="27" font-family="Geist, ui-sans-serif, system-ui, sans-serif" font-size="18" font-weight="600" letter-spacing="-0.4" fill="#1F1F1D">Aulas<tspan font-weight="500" fill="#6B6B64">Virtuales</tspan></text>`:

```xml
<svg width="40" height="40" viewBox="0 0 40 40" fill="none" xmlns="http://www.w3.org/2000/svg" role="img" aria-label="AulasVirtuales">
  <defs><linearGradient id="av-grad" x1="0" y1="0" x2="40" y2="40" gradientUnits="userSpaceOnUse"><stop offset="0" stop-color="#7770F2"/><stop offset="1" stop-color="#4B41D4"/></linearGradient></defs>
  <rect width="40" height="40" rx="10" fill="url(#av-grad)"/>
  <rect x="9" y="22" width="5" height="9" rx="1.5" fill="#fff" fill-opacity="0.55"/>
  <rect x="17.5" y="16" width="5" height="15" rx="1.5" fill="#fff" fill-opacity="0.78"/>
  <rect x="26" y="9" width="5" height="22" rx="1.5" fill="#fff"/>
</svg>
```

- [ ] **Step 5: Layout y página mínimos, health**

`src/app/layout.tsx` (temporal; Task 5 lo sustituye):

```tsx
import type { ReactNode } from 'react';
import '@/styles/tailwind.css';
import { fontClassNames } from '@/lib/fonts';

export default function RootLayout({ children }: { children: ReactNode }) {
  return (
    <html lang="es" className={fontClassNames}>
      <body>{children}</body>
    </html>
  );
}
```

`src/app/page.tsx`:

```tsx
export default function Page() {
  return <main className="p-8 text-fg-primary">Aulas Virtuales</main>;
}
```

`src/app/api/health/route.ts`:

```ts
export const dynamic = 'force-dynamic';
export function GET() {
  return Response.json({ status: 'ok' }, { headers: { 'Cache-Control': 'no-store' } });
}
```

- [ ] **Step 6: ESLint (Web APIs only + sin hex/px)**

`eslint.config.mjs`:

```js
import nextConfig from 'eslint-config-next';
import nodePlugin from 'eslint-plugin-n';

const NODE_BUILTINS = ['fs', 'fs/promises', 'path', 'crypto', 'os', 'child_process', 'stream', 'net', 'tls', 'http', 'https', 'zlib', 'worker_threads'];
const restricted = NODE_BUILTINS.flatMap((m) => [
  { name: m, message: 'Solo Web APIs en el servidor del frontend (compatibilidad Cloudflare).' },
  { name: `node:${m}`, message: 'Solo Web APIs en el servidor del frontend (compatibilidad Cloudflare).' },
]);

export default [
  ...nextConfig,
  {
    files: ['src/**/*.{ts,tsx}'],
    plugins: { n: nodePlugin },
    rules: {
      'no-restricted-imports': ['error', { paths: restricted }],
      'no-restricted-syntax': [
        'error',
        { selector: "JSXAttribute[name.name='className'] Literal[value=/#[0-9a-fA-F]{3,8}\\b/]", message: 'Color hex literal: usa un token (bg-accent, text-fg-muted…).' },
        { selector: "JSXAttribute[name.name='className'] Literal[value=/\\b\\d+px\\b/]", message: 'px literal: usa la escala (p-6, gap-4, w-[var(--sidebar-width)]…).' },
      ],
    },
  },
  { files: ['src/lib/theme/**', 'src/styles/**'], rules: { 'no-restricted-syntax': 'off' } },
  { ignores: ['.next/**', '.open-next/**', 'node_modules/**', 'playwright-report/**', 'test-results/**'] },
];
```

Si `eslint-config-next@16` exporta una función o un objeto `{ coreWebVitals, typescript }` en vez de un array, adaptar el spread a lo que documente el paquete y anotarlo en el reporte.

- [ ] **Step 7: Vitest**

`vitest.config.ts`:

```ts
import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';
import path from 'node:path';

export default defineConfig({
  plugins: [react()],
  resolve: { alias: { '@': path.resolve(__dirname, 'src') } },
  test: {
    globals: true,
    environment: 'jsdom',
    setupFiles: ['./vitest.setup.ts'],
    include: ['src/**/*.test.{ts,tsx}'],
    css: false,
  },
});
```

`vitest.setup.ts`:

```ts
import '@testing-library/jest-dom/vitest';
import * as matchers from 'vitest-axe/matchers';
import { expect } from 'vitest';

expect.extend(matchers);
```

- [ ] **Step 8: `cn` con test (primer test del proyecto)**

`src/lib/utils/cn.test.ts`:

```ts
import { cn } from './cn';

describe('cn', () => {
  it('merges conflicting tailwind classes keeping the last one', () => {
    expect(cn('p-4', 'p-6')).toBe('p-6');
  });
  it('drops falsy values', () => {
    expect(cn('a', false && 'b', undefined, 'c')).toBe('a c');
  });
});
```

Run: `pnpm test` → Expected: FAIL (`./cn` no existe).

`src/lib/utils/cn.ts`:

```ts
import { clsx, type ClassValue } from 'clsx';
import { twMerge } from 'tailwind-merge';

export function cn(...inputs: ClassValue[]): string {
  return twMerge(clsx(inputs));
}
```

Run: `pnpm test` → Expected: PASS (2 tests).

- [ ] **Step 9: `scripts/check-bundle.mjs`**

```js
#!/usr/bin/env node
// Falla si el JS inicial estimado (gzip ≈ bytes/3) de alguna ruta supera el presupuesto (ADR-0010: 170 KB).
import { readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';

const LIMIT_KB = Number(process.env.BUNDLE_LIMIT_KB ?? 170);
const root = join(process.cwd(), '.next');
const manifest = JSON.parse(readFileSync(join(root, 'app-build-manifest.json'), 'utf8'));
const rows = [];
for (const [route, files] of Object.entries(manifest.pages)) {
  const bytes = files.filter((f) => f.endsWith('.js')).reduce((sum, f) => {
    try { return sum + statSync(join(root, f)).size; } catch { return sum; }
  }, 0);
  rows.push({ route, kb: Math.round(bytes / 3 / 1024) });
}
rows.sort((a, b) => b.kb - a.kb);
for (const r of rows.slice(0, 10)) console.log(`${String(r.kb).padStart(5)} KB  ${r.route}`);
const worst = rows[0] ?? { route: '-', kb: 0 };
if (worst.kb > LIMIT_KB) {
  console.error(`\n✖ Presupuesto superado: ${worst.route} ≈ ${worst.kb} KB gzip (límite ${LIMIT_KB} KB)`);
  process.exit(1);
}
console.log(`\n✔ Presupuesto OK (máximo ${worst.kb} KB en ${worst.route}, límite ${LIMIT_KB} KB)`);
```

- [ ] **Step 10: `.env.example`, `.gitignore`, verificación**

`frontend/.env.example`:

```
API_BASE_URL=http://localhost:8080
BFF_PROXY_TOKEN=dev-proxy-token
APP_BASE_DOMAIN=localhost
CLIENT_IP_HEADER=x-forwarded-for
COOKIE_SECURE=false
```

`frontend/.gitignore`: `node_modules/`, `.next/`, `.open-next/`, `.env`, `.env.local`, `playwright-report/`, `test-results/`, `*.tsbuildinfo`, `next-env.d.ts`. Raíz `.gitignore`: añadir `frontend/.open-next/`, `frontend/playwright-report/`, `frontend/test-results/`, `frontend/.env`.

Run: `pnpm lint && pnpm typecheck && pnpm test && pnpm build`
Expected: todo en 0; `check-bundle` imprime la tabla y "Presupuesto OK".

- [ ] **Step 11: Commit**

```bash
git add frontend .gitignore
git commit -m "feat(frontend): scaffold Next.js 16 con Tailwind v4 tokenizado, ESLint Web-APIs-only, Vitest y presupuesto de bundle

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 4: Frontend — `lib/theme` (schema, css, fonts) y `lib/tenant` (host, server, types), `lib/env`

**Files:**
- Create: `frontend/src/lib/theme/schema.ts`, `frontend/src/lib/theme/schema.test.ts`, `frontend/src/lib/theme/css.ts`, `frontend/src/lib/theme/css.test.ts`, `frontend/src/lib/theme/fonts.ts`, `frontend/src/lib/theme/fixtures/aulas.json`
- Create: `frontend/src/lib/tenant/host.ts`, `frontend/src/lib/tenant/host.test.ts`, `frontend/src/lib/tenant/server.ts`, `frontend/src/lib/tenant/types.ts`
- Create: `frontend/src/lib/env.ts`

**Interfaces:**
- Produces:
  - `ThemeTokens`, `ThemeOverrides`, `themeTokensSchema`, `partialThemeTokensSchema`, `mergeTokens(base, overrides)`, `COLOR_GROUPS`.
  - `themeToCss(tokens): string` → `:root{--bg-app:#…;…}` (una línea); `themeAttributes(tokens)` → `{ 'data-theme', 'data-density', 'data-nav' }`.
  - `FONT_STACKS: Record<ThemeFont, string>`, `ALLOWED_FONTS`.
  - `normalizeHost(raw)`, `isPlatformHost(host, baseDomain)`.
  - `fetchBackend(path, { host, accessToken?, acceptLanguage?, ...RequestInit })`, `getTenant(host)`, `getTheme(host)`.
  - `env()` → `{ API_BASE_URL, BFF_PROXY_TOKEN, APP_BASE_DOMAIN, CLIENT_IP_HEADER, COOKIE_SECURE: boolean }`.
  - Tipos `TenantInfo`, `ResolvedTheme`, `MeResponse`, `Problem`.

- [ ] **Step 1: Tests de `host.ts` (fallan)**

`src/lib/tenant/host.test.ts`:

```ts
import { isPlatformHost, normalizeHost } from './host';

describe('normalizeHost', () => {
  it('lowercases, strips port and trailing dot', () => {
    expect(normalizeHost('Instituto1.AulasVirtuales.cloud:3000.')).toBe('instituto1.aulasvirtuales.cloud');
  });
  it('handles IPv6 literals', () => {
    expect(normalizeHost('[::1]:3000')).toBe('::1');
  });
  it('returns empty string for null', () => {
    expect(normalizeHost(null)).toBe('');
  });
  it('takes the first host of a comma list', () => {
    expect(normalizeHost('a.example, b.example')).toBe('a.example');
  });
});

describe('isPlatformHost', () => {
  it('matches base, www and localhost', () => {
    expect(isPlatformHost('aulasvirtuales.cloud', 'aulasvirtuales.cloud')).toBe(true);
    expect(isPlatformHost('www.aulasvirtuales.cloud', 'aulasvirtuales.cloud')).toBe(true);
    expect(isPlatformHost('localhost', 'localhost')).toBe(true);
    expect(isPlatformHost('127.0.0.1', 'localhost')).toBe(true);
  });
  it('treats subdomains as tenants', () => {
    expect(isPlatformHost('inst.aulasvirtuales.cloud', 'aulasvirtuales.cloud')).toBe(false);
    expect(isPlatformHost('inst.localhost', 'localhost')).toBe(false);
  });
});
```

- [ ] **Step 2: Implementar `host.ts`**

```ts
/** Normaliza un valor de Host: minúsculas, sin puerto, sin punto final; IPv6 entre corchetes → literal. */
export function normalizeHost(raw: string | null | undefined): string {
  if (!raw) return '';
  let h = raw.split(',')[0]!.trim().toLowerCase();
  if (h.startsWith('[')) {
    const end = h.indexOf(']');
    return end > 0 ? h.slice(1, end) : '';
  }
  const colon = h.indexOf(':');
  if (colon >= 0) h = h.slice(0, colon);
  while (h.endsWith('.')) h = h.slice(0, -1);
  return h;
}

export function isPlatformHost(host: string, baseDomain: string): boolean {
  const base = baseDomain.toLowerCase();
  return host === base || host === `www.${base}` || host === 'localhost' || host === '127.0.0.1' || host === '::1';
}
```

Run: `pnpm test src/lib/tenant` → PASS.

- [ ] **Step 3: `env.ts`**

```ts
import { z } from 'zod';

const schema = z.object({
  API_BASE_URL: z.string().url().default('http://localhost:8080'),
  BFF_PROXY_TOKEN: z.string().default(''),
  APP_BASE_DOMAIN: z.string().min(1).default('localhost'),
  CLIENT_IP_HEADER: z.enum(['x-forwarded-for', 'cf-connecting-ip', 'x-real-ip']).default('x-forwarded-for'),
  COOKIE_SECURE: z.enum(['true', 'false']).default('true').transform((v) => v === 'true'),
});

export type Env = z.infer<typeof schema>;

let cached: Env | null = null;
/** Variables de servidor validadas una vez por proceso. Nunca importar desde componentes cliente. */
export function env(): Env {
  if (!cached) cached = schema.parse(process.env);
  return cached;
}
```

- [ ] **Step 4: `types.ts`**

```ts
import type { ThemeTokens } from '@/lib/theme/schema';

export type TenantStatus = 'PENDING' | 'ACTIVE' | 'SUSPENDED';

export interface TenantInfo {
  id: string;
  slug: string;
  name: string;
  status: TenantStatus;
  defaultLocale: string;
  supportedLocales: string[];
  primaryHostname: string;
  storage: { publicBaseUrl: string; uploadOrigin: string };
}

export interface ResolvedTheme {
  themeCode: string;
  tokens: ThemeTokens;
  logoUrl: string | null;
  faviconUrl: string | null;
  customCss: string;
  version: number;
}

export interface MeResponse {
  id: string;
  kind: 'USER' | 'PLATFORM';
  email: string;
  displayName: string;
  locale: string;
  roles: string[];
  capabilities: string[];
}

/** RFC 9457 tal como lo emite el backend (ProblemAdvice). */
export interface Problem {
  type?: string;
  title?: string;
  status: number;
  detail?: string;
  code?: string;
  errors?: { field: string; message: string }[];
}
```

- [ ] **Step 5: Tests de `schema.ts` y `css.ts` (fallan)**

`src/lib/theme/fixtures/aulas.json`: exactamente el objeto `tokens` del tema `aulas` de la migración V7 (copiar el JSON de Task 1, Step 1, bloque `aulas`).

`src/lib/theme/schema.test.ts`:

```ts
import aulas from './fixtures/aulas.json';
import { mergeTokens, partialThemeTokensSchema, themeTokensSchema } from './schema';

describe('themeTokensSchema', () => {
  it('accepts the reference theme', () => {
    expect(themeTokensSchema.safeParse(aulas).success).toBe(true);
  });
  it('rejects unknown color key and reports the path', () => {
    const r = themeTokensSchema.safeParse({ ...aulas, color: { ...aulas.color, bg: { ...aulas.color.bg, foo: '#000000' } } });
    expect(r.success).toBe(false);
    expect(r.error?.issues.some((i) => i.path.join('.') === 'color.bg.foo' || i.path.join('.') === 'color.bg')).toBe(true);
  });
  it('rejects non hex colors and fonts outside the list', () => {
    expect(themeTokensSchema.safeParse({ ...aulas, color: { ...aulas.color, accent: { ...aulas.color.accent, default: '#ggg' } } }).success).toBe(false);
    expect(themeTokensSchema.safeParse({ ...aulas, font: { ...aulas.font, sans: 'Comic Sans MS' } }).success).toBe(false);
  });
  it('partial schema accepts a single nested override and rejects auto scheme', () => {
    expect(partialThemeTokensSchema.safeParse({ color: { accent: { default: '#112233' } } }).success).toBe(true);
    expect(partialThemeTokensSchema.safeParse({ colorScheme: 'auto' }).success).toBe(false);
  });
  it('mergeTokens applies nested overrides without touching siblings', () => {
    const merged = mergeTokens(themeTokensSchema.parse(aulas), { color: { accent: { default: '#112233' } } });
    expect(merged.color.accent.default).toBe('#112233');
    expect(merged.color.accent.hover).toBe(aulas.color.accent.hover);
  });
});
```

`src/lib/theme/css.test.ts`:

```ts
import aulas from './fixtures/aulas.json';
import { themeTokensSchema } from './schema';
import { themeAttributes, themeToCss } from './css';

const tokens = themeTokensSchema.parse(aulas);

describe('themeToCss', () => {
  const css = themeToCss(tokens);
  it('emits every semantic variable with the design-system name', () => {
    for (const v of ['--bg-app:#fbfbfa', '--fg-on-brand:#ffffff', '--fg-link-hover:#3d36ad', '--fill-subtle-hover:#ebebe8',
      '--accent:#5d54e8', '--accent-soft-hover:#e1dffd', '--status-xp-soft:#fff8e1', '--radius-2xl:24px', '--font-base-size:15px',
      '--sidebar-width:248px', '--shadow-focus:0 0 0 4px rgba(93,84,232,0.18)']) {
      expect(css).toContain(v);
    }
    expect(css).not.toContain('--accent-default');
  });
  it('maps fonts to full stacks', () => {
    expect(css).toContain("--font-sans:var(--font-geist),'Geist',ui-sans-serif,system-ui,sans-serif");
    expect(css).toContain("--font-serif:var(--font-fraunces),'Fraunces',Georgia,serif");
  });
  it('is a single :root rule without newlines (one <style> tag, nonce-friendly)', () => {
    expect(css.startsWith(':root{')).toBe(true);
    expect(css.endsWith('}')).toBe(true);
    expect(css).not.toContain('\n');
  });
  it('exposes html data attributes', () => {
    expect(themeAttributes(tokens)).toEqual({ 'data-theme': 'light', 'data-density': 'comfortable', 'data-nav': 'sidebar' });
  });
  it('matches the snapshot', () => {
    expect(css).toMatchSnapshot();
  });
});
```

Run: `pnpm test src/lib/theme` → FAIL (módulos no existen).

- [ ] **Step 6: Implementar `fonts.ts`, `schema.ts`, `css.ts`**

`src/lib/theme/fonts.ts`:

```ts
export const ALLOWED_FONTS = ['Geist', 'Geist Mono', 'Fraunces', 'Inter', 'Source Sans 3', 'Merriweather', 'IBM Plex Sans', 'Nunito', 'system-ui'] as const;
export type ThemeFont = (typeof ALLOWED_FONTS)[number];

/** Pila CSS por fuente permitida. Cada una referencia la variable que next/font expone en <html> (Task 9 carga las no-marca). */
export const FONT_STACKS: Record<ThemeFont, string> = {
  Geist: "var(--font-geist),'Geist',ui-sans-serif,system-ui,sans-serif",
  'Geist Mono': "var(--font-geist-mono),'Geist Mono',ui-monospace,Menlo,monospace",
  Fraunces: "var(--font-fraunces),'Fraunces',Georgia,serif",
  Inter: "var(--font-inter),'Inter',ui-sans-serif,system-ui,sans-serif",
  'Source Sans 3': "var(--font-source-sans),'Source Sans 3',ui-sans-serif,system-ui,sans-serif",
  Merriweather: "var(--font-merriweather),'Merriweather',Georgia,serif",
  'IBM Plex Sans': "var(--font-ibm-plex-sans),'IBM Plex Sans',ui-sans-serif,system-ui,sans-serif",
  Nunito: "var(--font-nunito),'Nunito',ui-sans-serif,system-ui,sans-serif",
  'system-ui': 'ui-sans-serif,system-ui,-apple-system,sans-serif',
};
```

`src/lib/theme/schema.ts`:

```ts
import { z } from 'zod';
import { ALLOWED_FONTS } from './fonts';

const hex = z.string().regex(/^#[0-9a-fA-F]{6}$/, 'color hex #RRGGBB');
const int = (min: number, max: number) => z.number().int().min(min).max(max);
const group = <K extends string>(keys: readonly K[]) =>
  z.object(Object.fromEntries(keys.map((k) => [k, hex])) as Record<K, typeof hex>).strict();

export const COLOR_GROUPS = {
  bg: ['app', 'surface', 'sunken', 'elevated', 'sidebar', 'inverse'],
  fg: ['primary', 'default', 'muted', 'subtle', 'disabled', 'onBrand', 'onStrong', 'link', 'linkHover'],
  border: ['subtle', 'default', 'strong', 'focus'],
  fill: ['subtle', 'subtleHover', 'strong', 'strongHover'],
  accent: ['default', 'hover', 'soft', 'softHover'],
  status: ['success', 'successSoft', 'info', 'infoSoft', 'warning', 'warningSoft', 'danger', 'dangerSoft', 'xp', 'xpSoft'],
} as const;

const font = z.enum(ALLOWED_FONTS);

export const themeTokensSchema = z.object({
  color: z.object({
    bg: group(COLOR_GROUPS.bg),
    fg: group(COLOR_GROUPS.fg),
    border: group(COLOR_GROUPS.border),
    fill: group(COLOR_GROUPS.fill),
    accent: group(COLOR_GROUPS.accent),
    status: group(COLOR_GROUPS.status),
  }).strict(),
  font: z.object({ sans: font, display: font, serif: font, mono: font, baseSizePx: int(12, 20) }).strict(),
  radius: z.object({ sm: int(0, 32), md: int(0, 32), lg: int(0, 32), xl: int(0, 32), '2xl': int(0, 32) }).strict(),
  shadow: z.object({ focusRing: z.string().regex(/^rgba\(\d{1,3},\d{1,3},\d{1,3},(0|0?\.\d{1,3}|1)\)$/) }).strict(),
  layout: z.object({ navStyle: z.enum(['sidebar', 'topbar']), density: z.enum(['comfortable', 'compact']), sidebarWidthPx: int(200, 320) }).strict(),
  colorScheme: z.enum(['light', 'dark']),
}).strict();

export type ThemeTokens = z.infer<typeof themeTokensSchema>;

/** Overrides: subconjunto anidado del esquema. */
export const partialThemeTokensSchema = z.object({
  color: z.object({
    bg: group(COLOR_GROUPS.bg).partial(),
    fg: group(COLOR_GROUPS.fg).partial(),
    border: group(COLOR_GROUPS.border).partial(),
    fill: group(COLOR_GROUPS.fill).partial(),
    accent: group(COLOR_GROUPS.accent).partial(),
    status: group(COLOR_GROUPS.status).partial(),
  }).strict().partial(),
  font: themeTokensSchema.shape.font.partial(),
  radius: themeTokensSchema.shape.radius.partial(),
  shadow: themeTokensSchema.shape.shadow.partial(),
  layout: themeTokensSchema.shape.layout.partial(),
  colorScheme: themeTokensSchema.shape.colorScheme,
}).strict().partial();

export type ThemeOverrides = z.infer<typeof partialThemeTokensSchema>;

/** Fusión profunda base ← overrides (misma semántica que JsonMerge.deepMerge del backend). */
export function mergeTokens(base: ThemeTokens, overrides: ThemeOverrides): ThemeTokens {
  const out: Record<string, unknown> = structuredClone(base);
  const walk = (target: Record<string, unknown>, src: Record<string, unknown>) => {
    for (const [k, v] of Object.entries(src)) {
      if (v === undefined) continue;
      if (v && typeof v === 'object' && !Array.isArray(v) && typeof target[k] === 'object' && target[k] !== null) {
        walk(target[k] as Record<string, unknown>, v as Record<string, unknown>);
      } else {
        target[k] = v;
      }
    }
  };
  walk(out, overrides as Record<string, unknown>);
  return themeTokensSchema.parse(out);
}
```

`src/lib/theme/css.ts`:

```ts
import { FONT_STACKS } from './fonts';
import type { ThemeTokens } from './schema';

const kebab = (s: string) => s.replace(/([A-Z])/g, '-$1').toLowerCase();

/** Convierte tokens v2 en una única regla `:root{…}` con los nombres de variable del design system. */
export function themeToCss(t: ThemeTokens): string {
  const vars: string[] = [];
  for (const [group, values] of Object.entries(t.color)) {
    for (const [key, hex] of Object.entries(values)) {
      const name = group === 'accent' && key === 'default' ? 'accent' : `${group}-${kebab(key)}`;
      vars.push(`--${name}:${hex}`);
    }
  }
  vars.push(`--font-sans:${FONT_STACKS[t.font.sans]}`);
  vars.push(`--font-display:${FONT_STACKS[t.font.display]}`);
  vars.push(`--font-serif:${FONT_STACKS[t.font.serif]}`);
  vars.push(`--font-mono:${FONT_STACKS[t.font.mono]}`);
  vars.push(`--font-base-size:${t.font.baseSizePx}px`);
  for (const [k, v] of Object.entries(t.radius)) vars.push(`--radius-${k}:${v}px`);
  vars.push(`--shadow-focus:0 0 0 4px ${t.shadow.focusRing}`);
  vars.push(`--sidebar-width:${t.layout.sidebarWidthPx}px`);
  return `:root{${vars.join(';')}}`;
}

export interface ThemeHtmlAttributes {
  'data-theme': 'light' | 'dark';
  'data-density': 'comfortable' | 'compact';
  'data-nav': 'sidebar' | 'topbar';
}

export function themeAttributes(t: ThemeTokens): ThemeHtmlAttributes {
  return { 'data-theme': t.colorScheme, 'data-density': t.layout.density, 'data-nav': t.layout.navStyle };
}
```

Nombres: `accent.default` → `--accent` (así lo usa el design system); `fg.onBrand` → `--fg-on-brand`; `fill.subtleHover` → `--fill-subtle-hover`; `status.successSoft` → `--status-success-soft`.

Run: `pnpm test src/lib/theme` → PASS (se escribe el snapshot).

- [ ] **Step 7: `server.ts`**

```ts
import 'server-only';
import { env } from '@/lib/env';
import { themeTokensSchema } from '@/lib/theme/schema';
import type { ResolvedTheme, TenantInfo } from './types';

export interface BackendInit extends RequestInit {
  /** Host del tenant (normalizado): se envía como X-Forwarded-Host. */
  host: string;
  accessToken?: string | null;
  acceptLanguage?: string | null;
}

/** Llama al backend con las cabeceras de proxy de confianza. Solo servidor. */
export async function fetchBackend(path: string, init: BackendInit): Promise<Response> {
  const { host, accessToken, acceptLanguage, headers, ...rest } = init;
  const h = new Headers(headers);
  h.set('X-Forwarded-Host', host);
  if (env().BFF_PROXY_TOKEN) h.set('X-Proxy-Token', env().BFF_PROXY_TOKEN);
  if (accessToken) h.set('Authorization', `Bearer ${accessToken}`);
  if (acceptLanguage) h.set('Accept-Language', acceptLanguage);
  if (!h.has('Accept')) h.set('Accept', 'application/json, application/problem+json');
  return fetch(`${env().API_BASE_URL}${path}`, { ...rest, headers: h });
}

/** Tenant del host, o null si el backend responde 404 (host desconocido). Caché 60 s por host. */
export async function getTenant(host: string): Promise<TenantInfo | null> {
  const res = await fetchBackend('/api/public/tenant', { host, next: { revalidate: 60, tags: [`tenant:${host}`] } });
  if (res.status === 404) return null;
  if (!res.ok) throw new Error(`tenant lookup failed: ${res.status}`);
  return (await res.json()) as TenantInfo;
}

/** Tema efectivo del host. Caché 60 s por host; los tokens se validan contra el esquema v2. */
export async function getTheme(host: string): Promise<ResolvedTheme> {
  const res = await fetchBackend('/api/public/theme', { host, next: { revalidate: 60, tags: [`theme:${host}`] } });
  if (!res.ok) throw new Error(`theme lookup failed: ${res.status}`);
  const body = (await res.json()) as ResolvedTheme;
  return { ...body, tokens: themeTokensSchema.parse(body.tokens) };
}
```

- [ ] **Step 8: Verificación y commit**

Run: `pnpm lint && pnpm typecheck && pnpm test`
Expected: 0 errores; tests de `host`, `schema`, `css`, `cn` en verde.

```bash
git add frontend
git commit -m "feat(frontend): esquema de tokens v2, variables CSS del tema, resolución de host y cliente servidor del backend

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---
### Task 5: Frontend — `proxy.ts` (tenant por host, CSP con nonce, guardias de sesión) y layout raíz con tema

**Files:**
- Create: `frontend/src/proxy.ts`, `frontend/src/proxy.test.ts`
- Create: `frontend/src/lib/security/csp.ts`, `frontend/src/lib/security/csp.test.ts`
- Create: `frontend/src/lib/auth/jwt.ts`, `frontend/src/lib/auth/jwt.test.ts`, `frontend/src/lib/auth/cookies.ts`
- Create: `frontend/src/lib/tenant/request.ts`
- Rewrite: `frontend/src/app/layout.tsx`
- Create: `frontend/src/app/not-found.tsx`, `frontend/src/app/error.tsx`, `frontend/src/app/(tenant)/unavailable/page.tsx`, `frontend/src/app/(tenant)/layout.tsx`, `frontend/src/app/(platform)/layout.tsx`, `frontend/src/app/(tenant)/page.tsx` (placeholder), `frontend/src/app/(platform)/page.tsx` (mover el placeholder de Task 3; borrar `src/app/page.tsx`)
- Create: `frontend/src/components/theme/ThemeStyle.tsx`

**Interfaces:**
- Consumes: `normalizeHost`, `isPlatformHost`, `env()`, `getTenant`, `getTheme`, `themeToCss`, `themeAttributes` (Task 4).
- Produces:
  - Cabeceras internas de petición: `x-tenant-host` (host normalizado), `x-tenant-kind` (`platform|tenant`), `x-nonce`.
  - `buildCsp(nonce, { imgOrigins, connectOrigins }): string`, `randomNonce()`, `originOf(url)`.
  - `COOKIE = { access: 'av_at', refresh: 'av_rt', kind: 'av_kind', locale: 'av_locale' }`, `cookieOptions(name, value, maxAge, secure)`, `clearCookieOptions(name, secure)`, `THIRTY_DAYS`, `ONE_YEAR`.
  - `decodeJwtExp(token): number | null`, `isExpired(token, skewSeconds?)`.
  - `tenantRequest()` (servidor): `{ host, kind, nonce }`.
  - Route groups: `(platform)` sirve hosts de plataforma; `(tenant)` el resto. El proxy **reescribe** `/x` → `/(platform)/x` o `/(tenant)/x` (la URL del navegador no cambia).

- [ ] **Step 1: Tests de `csp.ts` y `jwt.ts` (fallan)**

`src/lib/security/csp.test.ts`:

```ts
import { buildCsp } from './csp';

describe('buildCsp', () => {
  const csp = buildCsp('abc123', { imgOrigins: ['https://s3.aulasvirtuales.cloud'], connectOrigins: ['https://s3.aulasvirtuales.cloud'] });
  it('uses the nonce for scripts and styles', () => {
    expect(csp).toContain("script-src 'self' 'nonce-abc123' 'strict-dynamic'");
    expect(csp).toContain("style-src 'self' 'nonce-abc123'");
  });
  it('only allows self plus the tenant S3 origins for img/connect, and self for fonts', () => {
    expect(csp).toContain("img-src 'self' data: https://s3.aulasvirtuales.cloud");
    expect(csp).toContain("connect-src 'self' https://s3.aulasvirtuales.cloud");
    expect(csp).toContain("font-src 'self'");
    expect(csp).not.toContain('evil');
  });
  it('locks framing and base', () => {
    expect(csp).toContain("frame-ancestors 'none'");
    expect(csp).toContain("base-uri 'self'");
    expect(csp).toContain("object-src 'none'");
    expect(csp).toContain("frame-src 'self'");
  });
  it('ignores empty origins', () => {
    expect(buildCsp('n', { imgOrigins: [''], connectOrigins: [] })).toContain("img-src 'self' data:;");
  });
});
```

`src/lib/auth/jwt.test.ts`:

```ts
import { decodeJwtExp } from './jwt';

const b64url = (s: string) => btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const jwt = (payload: object) => `${b64url('{"alg":"RS256"}')}.${b64url(JSON.stringify(payload))}.sig`;

describe('decodeJwtExp', () => {
  it('reads exp from the payload without verifying', () => {
    expect(decodeJwtExp(jwt({ exp: 1_700_000_000 }))).toBe(1_700_000_000);
  });
  it('returns null for garbage', () => {
    expect(decodeJwtExp('nope')).toBeNull();
    expect(decodeJwtExp(jwt({}))).toBeNull();
    expect(decodeJwtExp(`${b64url('{}')}.%%%.x`)).toBeNull();
  });
});
```

- [ ] **Step 2: Implementar `csp.ts`, `jwt.ts`, `cookies.ts`**

`src/lib/security/csp.ts`:

```ts
export interface CspOrigins {
  imgOrigins: string[];
  connectOrigins: string[];
}

/** CSP estricta por respuesta: scripts y estilos solo con nonce; imágenes/conexiones solo self + S3 del tenant. */
export function buildCsp(nonce: string, origins: CspOrigins): string {
  const clean = (xs: string[]) => xs.filter((x) => x && x.trim().length > 0).map((x) => x.trim());
  const img = ["'self'", 'data:', ...clean(origins.imgOrigins)].join(' ');
  const connect = ["'self'", ...clean(origins.connectOrigins)].join(' ');
  return [
    "default-src 'self'",
    `script-src 'self' 'nonce-${nonce}' 'strict-dynamic'`,
    `style-src 'self' 'nonce-${nonce}'`,
    `img-src ${img}`,
    "font-src 'self'",
    `connect-src ${connect}`,
    "frame-src 'self'",
    "frame-ancestors 'none'",
    "base-uri 'self'",
    "form-action 'self'",
    "object-src 'none'",
  ].join('; ') + ';';
}

export function randomNonce(): string {
  const bytes = new Uint8Array(16);
  crypto.getRandomValues(bytes);
  return btoa(String.fromCharCode(...bytes));
}

/** Origen (scheme://host[:port]) de una URL, o '' si no parsea. */
export function originOf(url: string | undefined | null): string {
  if (!url) return '';
  try { return new URL(url).origin; } catch { return ''; }
}
```

`src/lib/auth/jwt.ts`:

```ts
/** Lee `exp` del payload de un JWT sin verificar la firma (solo para decidir redirecciones; la autoridad es el backend). */
export function decodeJwtExp(token: string): number | null {
  const parts = token.split('.');
  if (parts.length < 2) return null;
  try {
    const b64 = parts[1]!.replace(/-/g, '+').replace(/_/g, '/');
    const padded = b64 + '='.repeat((4 - (b64.length % 4)) % 4);
    const json = JSON.parse(atob(padded)) as { exp?: unknown };
    return typeof json.exp === 'number' ? json.exp : null;
  } catch {
    return null;
  }
}

export function isExpired(token: string, skewSeconds = 0): boolean {
  const exp = decodeJwtExp(token);
  if (exp === null) return true;
  return exp - skewSeconds <= Math.floor(Date.now() / 1000);
}
```

`src/lib/auth/cookies.ts`:

```ts
export const COOKIE = { access: 'av_at', refresh: 'av_rt', kind: 'av_kind', locale: 'av_locale' } as const;
export const REFRESH_PATH = '/bff/auth';

export interface CookieOpts {
  name: string;
  value: string;
  httpOnly: boolean;
  secure: boolean;
  sameSite: 'lax' | 'strict';
  path: string;
  maxAge: number;
}

/** Opciones por cookie. `secure` lo decide quien llama (env().COOKIE_SECURE) para que este módulo sea importable en cliente. */
export function cookieOptions(name: string, value: string, maxAge: number, secure: boolean): CookieOpts {
  switch (name) {
    case COOKIE.refresh:
      return { name, value, httpOnly: true, secure, sameSite: 'strict', path: REFRESH_PATH, maxAge };
    case COOKIE.locale:
      return { name, value, httpOnly: false, secure, sameSite: 'lax', path: '/', maxAge };
    default:
      return { name, value, httpOnly: true, secure, sameSite: 'lax', path: '/', maxAge };
  }
}

export function clearCookieOptions(name: string, secure: boolean): CookieOpts {
  return { ...cookieOptions(name, '', 0, secure), maxAge: 0 };
}

export const THIRTY_DAYS = 30 * 24 * 3600;
export const ONE_YEAR = 365 * 24 * 3600;
```

Run: `pnpm test src/lib` → PASS.

- [ ] **Step 3: Test del proxy (falla)**

`src/proxy.test.ts`:

```ts
// @vitest-environment node
import { NextRequest } from 'next/server';
import { proxy } from './proxy';

const b64url = (s: string) => btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const jwt = (exp: number) => `${b64url('{"alg":"RS256"}')}.${b64url(JSON.stringify({ exp }))}.sig`;
const rewrittenTo = (res: Response) => res.headers.get('x-middleware-rewrite') ?? '';
const redirectedTo = (res: Response) => res.headers.get('location') ?? '';
const requestHeader = (res: Response, name: string) => res.headers.get(`x-middleware-request-${name}`) ?? '';

beforeAll(() => { process.env.APP_BASE_DOMAIN = 'aulasvirtuales.cloud'; });

describe('proxy', () => {
  it('rewrites platform host to the (platform) group and sets tenant headers + CSP', async () => {
    const res = await proxy(new NextRequest('https://aulasvirtuales.cloud/register', { headers: { host: 'AulasVirtuales.cloud:443' } }));
    expect(rewrittenTo(res)).toContain('/(platform)/register');
    expect(requestHeader(res, 'x-tenant-host')).toBe('aulasvirtuales.cloud');
    expect(requestHeader(res, 'x-tenant-kind')).toBe('platform');
    expect(res.headers.get('content-security-policy')).toContain("script-src 'self' 'nonce-");
  });

  it('rewrites tenant host to the (tenant) group', async () => {
    const res = await proxy(new NextRequest('https://inst.aulasvirtuales.cloud/login', { headers: { host: 'inst.aulasvirtuales.cloud' } }));
    expect(rewrittenTo(res)).toContain('/(tenant)/login');
  });

  it('redirects protected tenant routes without session to /login?next=', async () => {
    const res = await proxy(new NextRequest('https://inst.aulasvirtuales.cloud/admin/users', { headers: { host: 'inst.aulasvirtuales.cloud' } }));
    expect(redirectedTo(res)).toBe('https://inst.aulasvirtuales.cloud/login?next=%2Fadmin%2Fusers');
  });

  it('redirects expired access with refresh cookie to /bff/auth/refresh?next=', async () => {
    const req = new NextRequest('https://inst.aulasvirtuales.cloud/profile', {
      headers: { host: 'inst.aulasvirtuales.cloud', cookie: `av_at=${jwt(1)}; av_rt=r; av_kind=USER` },
    });
    expect(redirectedTo(await proxy(req))).toBe('https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=%2Fprofile');
  });

  it('lets a valid session through', async () => {
    const future = Math.floor(Date.now() / 1000) + 600;
    const req = new NextRequest('https://inst.aulasvirtuales.cloud/profile', {
      headers: { host: 'inst.aulasvirtuales.cloud', cookie: `av_at=${jwt(future)}; av_kind=USER` },
    });
    expect(rewrittenTo(await proxy(req))).toContain('/(tenant)/profile');
  });

  it('requires PLATFORM kind for console', async () => {
    const future = Math.floor(Date.now() / 1000) + 600;
    const res = await proxy(new NextRequest('https://aulasvirtuales.cloud/console/tenants', {
      headers: { host: 'aulasvirtuales.cloud', cookie: `av_at=${jwt(future)}; av_kind=USER` },
    }));
    expect(redirectedTo(res)).toBe('https://aulasvirtuales.cloud/login?next=%2Fconsole%2Ftenants');
  });

  it('does not rewrite bff routes but still passes tenant headers', async () => {
    const res = await proxy(new NextRequest('https://inst.aulasvirtuales.cloud/bff/public/tenant', { headers: { host: 'inst.aulasvirtuales.cloud' } }));
    expect(rewrittenTo(res)).toBe('');
    expect(requestHeader(res, 'x-tenant-host')).toBe('inst.aulasvirtuales.cloud');
  });
});
```

Nota: `NextResponse.rewrite` expone el destino en la cabecera `x-middleware-rewrite` y las cabeceras de petición en `x-middleware-request-<nombre>`; si en Next 16.4 esos nombres internos cambian, usar `next/experimental/testing/server` (`getRewrittenUrl`, `isRewrite`) y anotarlo en el reporte.

- [ ] **Step 4: Implementar `proxy.ts`**

```ts
import { NextResponse, type NextRequest } from 'next/server';
import { isPlatformHost, normalizeHost } from '@/lib/tenant/host';
import { buildCsp, randomNonce } from '@/lib/security/csp';
import { COOKIE } from '@/lib/auth/cookies';
import { isExpired } from '@/lib/auth/jwt';

/**
 * Proxy de Next (antes middleware):
 *  1. host → kind (platform|tenant) → reescritura al route group correspondiente
 *  2. CSP con nonce por respuesta (orígenes S3 del tenant vía cookie av_csp que fija el layout raíz)
 *  3. guardias de sesión: rutas protegidas sin av_at → /login; access caducado con av_rt → /bff/auth/refresh
 * No hace I/O: nunca llama al backend.
 */
const PASSTHROUGH = [/^\/bff\//, /^\/api\//, /^\/_next\//, /^\/brand\//, /^\/favicon\.ico$/];
const PROTECTED_TENANT = [/^\/admin(\/|$)/, /^\/profile(\/|$)/, /^\/design(\/|$)/];
const PROTECTED_PLATFORM = [/^\/console(\/|$)/];

export function proxy(request: NextRequest) {
  const url = request.nextUrl;
  const host = normalizeHost(request.headers.get('host'));
  const baseDomain = process.env.APP_BASE_DOMAIN ?? 'localhost';
  const kind: 'platform' | 'tenant' = isPlatformHost(host, baseDomain) ? 'platform' : 'tenant';
  const nonce = randomNonce();

  const requestHeaders = new Headers(request.headers);
  requestHeaders.set('x-tenant-host', host);
  requestHeaders.set('x-tenant-kind', kind);
  requestHeaders.set('x-nonce', nonce);

  const path = url.pathname;
  const passthrough = PASSTHROUGH.some((re) => re.test(path));

  if (!passthrough) {
    const access = request.cookies.get(COOKIE.access)?.value ?? null;
    const refresh = request.cookies.get(COOKIE.refresh)?.value ?? null;
    const sessionKind = request.cookies.get(COOKIE.kind)?.value ?? null;
    // La raíz del tenant (inicio) exige sesión; la raíz de plataforma (landing) no.
    const isProtected = kind === 'tenant'
      ? path === '/' || PROTECTED_TENANT.some((re) => re.test(path))
      : PROTECTED_PLATFORM.some((re) => re.test(path));

    if (isProtected) {
      const next = encodeURIComponent(path + (url.search || ''));
      const toLogin = () => NextResponse.redirect(new URL(`/login?next=${next}`, url.origin));
      const toRefresh = () => NextResponse.redirect(new URL(`/bff/auth/refresh?next=${next}`, url.origin));
      if (!access || isExpired(access)) return refresh && kind === 'tenant' ? toRefresh() : toLogin();
      if (kind === 'platform' && sessionKind !== 'PLATFORM') return toLogin();
      if (kind === 'tenant' && sessionKind === 'PLATFORM') return toLogin();
    }
  }

  const response = passthrough
    ? NextResponse.next({ request: { headers: requestHeaders } })
    : NextResponse.rewrite(new URL(`/(${kind})${path === '/' ? '' : path}${url.search}`, url.origin), { request: { headers: requestHeaders } });

  const extra = request.cookies.get('av_csp')?.value ?? '';
  const origins = extra.split(' ').filter(Boolean);
  response.headers.set('Content-Security-Policy', buildCsp(nonce, { imgOrigins: origins, connectOrigins: origins }));
  response.headers.set('X-Content-Type-Options', 'nosniff');
  response.headers.set('Referrer-Policy', 'strict-origin-when-cross-origin');
  response.headers.set('Permissions-Policy', 'camera=(), microphone=(), geolocation=()');
  return response;
}

export const config = {
  matcher: ['/((?!_next/static|_next/image|favicon.ico|brand/).*)'],
};
```

Ruling (ya en el spec §5): el proxy no hace I/O. Los orígenes S3 llegan por la cookie `av_csp` (`<origen publicBaseUrl> <uploadOrigin>`), que el layout raíz fija la primera vez que resuelve el tenant. Si Next no permite `cookies().set` en el layout, se captura el error y la primera carga va sin orígenes S3 en la CSP (solo afecta al logo del tenant en esa primera respuesta).

Run: `pnpm test src/proxy.test.ts` → PASS.

- [ ] **Step 5: `tenant/request.ts`, `ThemeStyle`, layout raíz, grupos y páginas de error**

`src/lib/tenant/request.ts`:

```ts
import 'server-only';
import { headers } from 'next/headers';

export interface TenantRequest { host: string; kind: 'platform' | 'tenant'; nonce: string }

/** Cabeceras fijadas por src/proxy.ts. Solo en Server Components / route handlers. */
export async function tenantRequest(): Promise<TenantRequest> {
  const h = await headers();
  return {
    host: h.get('x-tenant-host') ?? '',
    kind: (h.get('x-tenant-kind') as 'platform' | 'tenant' | null) ?? 'platform',
    nonce: h.get('x-nonce') ?? '',
  };
}
```

`src/components/theme/ThemeStyle.tsx`:

```tsx
import { themeToCss } from '@/lib/theme/css';
import type { ResolvedTheme } from '@/lib/tenant/types';

/** Única etiqueta <style> con nonce: variables del tema + CSS extra del tenant (ADR-0016). */
export function ThemeStyle({ theme, nonce }: { theme: ResolvedTheme; nonce: string }) {
  const css = themeToCss(theme.tokens) + (theme.customCss ? `\n${theme.customCss}` : '');
  return <style nonce={nonce} dangerouslySetInnerHTML={{ __html: css }} />;
}
```

`src/app/layout.tsx`:

```tsx
import type { ReactNode } from 'react';
import { cookies } from 'next/headers';
import '@/styles/tailwind.css';
import { fontClassNames } from '@/lib/fonts';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import { themeAttributes, type ThemeHtmlAttributes } from '@/lib/theme/css';
import { originOf } from '@/lib/security/csp';
import { env } from '@/lib/env';
import { ThemeStyle } from '@/components/theme/ThemeStyle';
import type { ResolvedTheme } from '@/lib/tenant/types';

export const dynamic = 'force-dynamic';

const DEFAULT_ATTRS: ThemeHtmlAttributes = { 'data-theme': 'light', 'data-density': 'comfortable', 'data-nav': 'sidebar' };

async function resolveTheme(): Promise<{ theme: ResolvedTheme | null; title: string }> {
  const { host, kind } = await tenantRequest();
  if (kind === 'platform') return { theme: null, title: 'Aulas Virtuales' };
  const tenant = await getTenant(host);
  if (!tenant) return { theme: null, title: 'Aulas Virtuales' };
  const theme = await getTheme(host);
  try {
    const store = await cookies();
    const value = [originOf(tenant.storage.publicBaseUrl), tenant.storage.uploadOrigin].filter(Boolean).join(' ');
    if (store.get('av_csp')?.value !== value) {
      store.set('av_csp', value, { path: '/', sameSite: 'lax', secure: env().COOKIE_SECURE, httpOnly: true, maxAge: 86400 });
    }
  } catch {
    // La respuesta ya empezó a enviarse: esta carga va sin orígenes S3 en la CSP.
  }
  return { theme, title: tenant.name };
}

export default async function RootLayout({ children }: { children: ReactNode }) {
  const { nonce } = await tenantRequest();
  const { theme, title } = await resolveTheme();
  const attrs = theme ? themeAttributes(theme.tokens) : DEFAULT_ATTRS;
  const locale = (await cookies()).get('av_locale')?.value ?? 'es';
  return (
    <html lang={locale} className={fontClassNames} {...attrs}>
      <head>
        <title>{title}</title>
        <link rel="icon" href={theme?.faviconUrl ?? '/brand/logo-mark.svg'} type={theme?.faviconUrl ? undefined : 'image/svg+xml'} />
        {theme ? <ThemeStyle theme={theme} nonce={nonce} /> : null}
      </head>
      <body className="min-h-dvh bg-bg-app text-fg-default">{children}</body>
    </html>
  );
}
```

`src/app/(tenant)/layout.tsx`:

```tsx
import type { ReactNode } from 'react';
import { notFound } from 'next/navigation';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant } from '@/lib/tenant/server';

export default async function TenantLayout({ children }: { children: ReactNode }) {
  const { host } = await tenantRequest();
  const tenant = await getTenant(host);
  if (!tenant) notFound();
  return <>{children}</>;
}
```

(El backend ya responde 404 para tenants no `ACTIVE` al resolver por host, así que un tenant `PENDING`/`SUSPENDED` cae en `notFound()`. `/unavailable` se enlaza desde `/register/done` cuando el dominio propio sigue `PENDING`.)

`src/app/(platform)/layout.tsx`:

```tsx
import type { ReactNode } from 'react';
export default function PlatformLayout({ children }: { children: ReactNode }) {
  return <>{children}</>;
}
```

`src/app/(platform)/page.tsx`: mover el placeholder de Task 3 y borrar `src/app/page.tsx`. `src/app/(tenant)/page.tsx`: `export default function Page() { return <main className="p-8 text-fg-primary">Inicio</main>; }`.

`src/app/(tenant)/unavailable/page.tsx`, `src/app/not-found.tsx`, `src/app/error.tsx` (textos en duro hasta Task 9):

```tsx
// (tenant)/unavailable/page.tsx
export default function UnavailablePage() {
  return (
    <main className="mx-auto flex min-h-dvh max-w-md flex-col items-center justify-center gap-4 p-8 text-center">
      <img src="/brand/logo-mark.svg" alt="" width={40} height={40} />
      <h1 className="text-xl font-semibold text-fg-primary">Esta institución no está disponible</h1>
      <p className="text-fg-muted">La cuenta está pendiente de activación o suspendida. Si eres el administrador, revisa tu correo.</p>
    </main>
  );
}
```

```tsx
// not-found.tsx
export default function NotFound() {
  return (
    <main className="mx-auto flex min-h-dvh max-w-md flex-col items-center justify-center gap-4 p-8 text-center">
      <img src="/brand/logo-mark.svg" alt="" width={40} height={40} />
      <h1 className="text-xl font-semibold text-fg-primary">No encontramos esta página</h1>
      <p className="text-fg-muted">Esta dirección no corresponde a ninguna institución o la página no existe.</p>
    </main>
  );
}
```

```tsx
// error.tsx
'use client';

export default function GlobalError({ reset }: { error: Error & { digest?: string }; reset: () => void }) {
  return (
    <main className="mx-auto flex min-h-dvh max-w-md flex-col items-center justify-center gap-4 p-8 text-center">
      <h1 className="text-xl font-semibold text-fg-primary">Algo ha fallado</h1>
      <p className="text-fg-muted">Inténtalo de nuevo. Si el problema sigue, contacta con tu institución.</p>
      <button type="button" onClick={reset} className="rounded-md bg-accent px-6 py-3 font-medium text-fg-on-brand hover:bg-accent-hover focus-visible:focus-ring">Reintentar</button>
    </main>
  );
}
```

- [ ] **Step 6: Verificar con el backend real**

```bash
docker compose -f infra/docker-compose.dev.yml up -d
cd backend && ./mvnw -q spring-boot:run -Dspring-boot.run.profiles=dev     # terminal aparte
cd frontend && cp .env.example .env && pnpm dev                              # terminal aparte
```

- `curl -sI http://localhost:3000/ | grep -i content-security-policy` → contiene `nonce-`.
- `curl -s -o /dev/null -w '%{http_code}\n' -H 'Host: nadie.localhost:3000' http://localhost:3000/login` → `404`.
- Registrar un tenant: `curl -s -H 'Host: localhost:8080' -H 'Content-Type: application/json' -d '{"institutionName":"Demo","slug":"demo","adminEmail":"admin@demo.test","adminPassword":"AdminClave123!","adminDisplayName":"Admin","locale":"es"}' http://localhost:8080/api/public/registrations`; luego `curl -s -H 'Host: demo.localhost:3000' http://localhost:3000/login | grep -o ':root{[^}]*}' | head -c 200` → variables del tema.

Run: `pnpm lint && pnpm typecheck && pnpm test && pnpm build` → 0.

- [ ] **Step 7: Commit**

```bash
git add frontend
git commit -m "feat(frontend): proxy por host con reescritura a grupos, CSP con nonce, guardias de sesión y layout con tema del tenant

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 6: Frontend — BFF (proxy genérico, login/refresh/logout/session) con tests

**Files:**
- Create: `frontend/src/lib/auth/session.ts`
- Create: `frontend/src/lib/security/csrf.ts`, `frontend/src/lib/security/csrf.test.ts`
- Create: `frontend/src/lib/bff/upstream.ts`, `frontend/src/lib/bff/upstream.test.ts`
- Create: `frontend/src/app/bff/[...path]/route.ts`, `frontend/src/app/bff/[...path]/route.test.ts`
- Create: `frontend/src/app/bff/auth/_shared.ts`, `frontend/src/app/bff/auth/login/route.ts`, `frontend/src/app/bff/auth/refresh/route.ts`, `frontend/src/app/bff/auth/logout/route.ts`, `frontend/src/app/bff/auth/session/route.ts`, `frontend/src/app/bff/auth/auth.test.ts`
- Create: `frontend/src/test/msw.ts`

**Interfaces:**
- Consumes: `env()`, `COOKIE`, `cookieOptions`, `clearCookieOptions`, `decodeJwtExp`, `normalizeHost` (Tasks 4–5).
- Produces:
  - `GET|POST|PUT|PATCH|DELETE /bff/<path>` → proxy a `${API_BASE_URL}/api/<path>` (lista blanca `public/`, `auth/`, `tenant/`, `platform/`).
  - `POST /bff/auth/login` `{login, password}` → `200 {kind}` + cookies; `POST /bff/auth/refresh` → `204` + cookies (401 + borrado si falla); `GET /bff/auth/refresh?next=` → 302; `POST /bff/auth/logout` → `204`; `GET /bff/auth/session` → `{authenticated, kind, exp}`.
  - `buildUpstreamRequest(req, path, opts)`, `passthroughResponse(upstream)`, `clientIp(req, headerName)`, `isAllowedPath(path)`, `assertSameOrigin(req): Response | null`.
  - `readSession(req)`, `sessionCookies(tokens, kind, secure)`, `clearSessionCookies(secure)`, `applyCookies(res, opts[])`, `parseCookies(header)`.

- [ ] **Step 1: Tests de `csrf.ts` y `upstream.ts` (fallan)**

`src/lib/security/csrf.test.ts`:

```ts
// @vitest-environment node
import { assertSameOrigin } from './csrf';

const req = (method: string, headers: Record<string, string>) =>
  new Request('https://inst.aulasvirtuales.cloud/bff/auth/login', { method, headers });

describe('assertSameOrigin', () => {
  it('allows GET without checks', () => {
    expect(assertSameOrigin(req('GET', {}))).toBeNull();
  });
  it('allows same-origin fetch', () => {
    expect(assertSameOrigin(req('POST', { 'sec-fetch-site': 'same-origin', host: 'inst.aulasvirtuales.cloud' }))).toBeNull();
  });
  it('rejects cross-site', async () => {
    const res = assertSameOrigin(req('POST', { 'sec-fetch-site': 'cross-site', host: 'inst.aulasvirtuales.cloud' }));
    expect(res?.status).toBe(403);
    expect((await res!.json()).code).toBe('CSRF');
  });
  it('falls back to Origin vs Host when sec-fetch-site is absent', () => {
    expect(assertSameOrigin(req('POST', { origin: 'https://inst.aulasvirtuales.cloud', host: 'inst.aulasvirtuales.cloud' }))).toBeNull();
    expect(assertSameOrigin(req('POST', { origin: 'https://evil.example', host: 'inst.aulasvirtuales.cloud' }))?.status).toBe(403);
    expect(assertSameOrigin(req('POST', { host: 'inst.aulasvirtuales.cloud' }))?.status).toBe(403);
  });
});
```

`src/lib/bff/upstream.test.ts`:

```ts
// @vitest-environment node
import { buildUpstreamRequest, clientIp, isAllowedPath } from './upstream';

describe('isAllowedPath', () => {
  it('allows the four prefixes and nothing else', () => {
    expect(isAllowedPath('public/tenant')).toBe(true);
    expect(isAllowedPath('auth/me')).toBe(true);
    expect(isAllowedPath('tenant/users')).toBe(true);
    expect(isAllowedPath('platform/tenants')).toBe(true);
    expect(isAllowedPath('internal/tls/allow')).toBe(false);
    expect(isAllowedPath('../actuator')).toBe(false);
    expect(isAllowedPath('publicx')).toBe(false);
  });
});

describe('clientIp', () => {
  it('takes the last X-Forwarded-For entry (Caddy appends the real client last)', () => {
    expect(clientIp(new Request('https://x/', { headers: { 'x-forwarded-for': 'spoof, 203.0.113.9' } }), 'x-forwarded-for')).toBe('203.0.113.9');
  });
  it('reads cf-connecting-ip verbatim', () => {
    expect(clientIp(new Request('https://x/', { headers: { 'cf-connecting-ip': '198.51.100.2' } }), 'cf-connecting-ip')).toBe('198.51.100.2');
  });
  it('returns empty when absent', () => {
    expect(clientIp(new Request('https://x/'), 'x-forwarded-for')).toBe('');
  });
});

describe('buildUpstreamRequest', () => {
  it('forwards method, body, query and sets proxy headers; never forwards cookies', async () => {
    const incoming = new Request('https://inst.aulasvirtuales.cloud/bff/tenant/users?page=1', {
      method: 'POST', body: '{"a":1}',
      headers: { 'content-type': 'application/json', 'accept-language': 'en', 'x-forwarded-for': '203.0.113.9', 'if-none-match': '"abc"', cookie: 'av_at=secret' },
    });
    const up = buildUpstreamRequest(incoming, 'tenant/users', { apiBaseUrl: 'http://app:8080', host: 'inst.aulasvirtuales.cloud', proxyToken: 't0k', ipHeader: 'x-forwarded-for', accessToken: 'jwt' });
    expect(up.url).toBe('http://app:8080/api/tenant/users?page=1');
    expect(up.method).toBe('POST');
    expect(await up.text()).toBe('{"a":1}');
    expect(up.headers.get('x-forwarded-host')).toBe('inst.aulasvirtuales.cloud');
    expect(up.headers.get('x-forwarded-for')).toBe('203.0.113.9');
    expect(up.headers.get('x-proxy-token')).toBe('t0k');
    expect(up.headers.get('authorization')).toBe('Bearer jwt');
    expect(up.headers.get('accept-language')).toBe('en');
    expect(up.headers.get('if-none-match')).toBe('"abc"');
    expect(up.headers.get('cookie')).toBeNull();
  });
});
```

- [ ] **Step 2: Implementar `csrf.ts`, `upstream.ts`, `session.ts`**

`src/lib/security/csrf.ts`:

```ts
const SAFE = new Set(['GET', 'HEAD', 'OPTIONS']);

function problem(status: number, code: string, detail: string): Response {
  return new Response(JSON.stringify({ type: 'about:blank', title: code, status, detail, code }), {
    status, headers: { 'content-type': 'application/problem+json' },
  });
}

/** Rechaza mutaciones que no vengan del mismo origen (Sec-Fetch-Site, o Origin == Host como respaldo). */
export function assertSameOrigin(req: Request): Response | null {
  if (SAFE.has(req.method.toUpperCase())) return null;
  const site = req.headers.get('sec-fetch-site');
  if (site) return site === 'same-origin' || site === 'none' ? null : problem(403, 'CSRF', 'Petición rechazada: origen no permitido.');
  const origin = req.headers.get('origin');
  const host = req.headers.get('host');
  if (!origin || !host) return problem(403, 'CSRF', 'Petición rechazada: origen desconocido.');
  try {
    return new URL(origin).host.toLowerCase() === host.toLowerCase() ? null : problem(403, 'CSRF', 'Petición rechazada: origen no permitido.');
  } catch {
    return problem(403, 'CSRF', 'Petición rechazada: origen inválido.');
  }
}
```

`src/lib/bff/upstream.ts`:

```ts
const ALLOWED = ['public/', 'auth/', 'tenant/', 'platform/'];
const FORWARD_REQUEST_HEADERS = ['content-type', 'accept', 'accept-language', 'if-none-match', 'if-match', 'user-agent', 'content-length'];
export const FORWARD_RESPONSE_HEADERS = ['content-type', 'etag', 'cache-control', 'location', 'retry-after', 'vary'];

export function isAllowedPath(path: string): boolean {
  if (path.includes('..') || path.startsWith('/')) return false;
  return ALLOWED.some((p) => path.startsWith(p));
}

/** IP real del cliente según el proxy delante: Caddy añade la IP real al final de XFF; Cloudflare da cf-connecting-ip. */
export function clientIp(req: Request, headerName: string): string {
  const raw = req.headers.get(headerName);
  if (!raw) return '';
  const parts = raw.split(',').map((s) => s.trim()).filter(Boolean);
  return headerName === 'x-forwarded-for' ? (parts.at(-1) ?? '') : (parts[0] ?? '');
}

export interface UpstreamOpts {
  apiBaseUrl: string;
  host: string;
  proxyToken: string;
  ipHeader: string;
  accessToken?: string | null;
}

export function buildUpstreamRequest(incoming: Request, path: string, o: UpstreamOpts): Request {
  const search = new URL(incoming.url).search;
  const headers = new Headers();
  for (const name of FORWARD_REQUEST_HEADERS) {
    const v = incoming.headers.get(name);
    if (v) headers.set(name, v);
  }
  headers.set('X-Forwarded-Host', o.host);
  const ip = clientIp(incoming, o.ipHeader);
  if (ip) headers.set('X-Forwarded-For', ip);
  if (o.proxyToken) headers.set('X-Proxy-Token', o.proxyToken);
  if (o.accessToken) headers.set('Authorization', `Bearer ${o.accessToken}`);
  if (!headers.has('accept')) headers.set('Accept', 'application/json, application/problem+json');
  const method = incoming.method.toUpperCase();
  const hasBody = method !== 'GET' && method !== 'HEAD';
  const init: RequestInit & { duplex?: 'half' } = { method, headers, redirect: 'manual' };
  if (hasBody) { init.body = incoming.body; init.duplex = 'half'; }
  return new Request(`${o.apiBaseUrl}/api/${path}${search}`, init);
}

/** Copia status, cuerpo y solo las cabeceras seguras de la respuesta del backend. */
export function passthroughResponse(upstream: Response): Response {
  const headers = new Headers();
  for (const name of FORWARD_RESPONSE_HEADERS) {
    const v = upstream.headers.get(name);
    if (v) headers.set(name, v);
  }
  const empty = upstream.status === 204 || upstream.status === 304;
  return new Response(empty ? null : upstream.body, { status: upstream.status, headers });
}
```

`src/lib/auth/session.ts`:

```ts
import { COOKIE, THIRTY_DAYS, clearCookieOptions, cookieOptions, type CookieOpts } from './cookies';

export interface SessionCookies { access: string | null; refresh: string | null; kind: 'USER' | 'PLATFORM' | null }

export function parseCookies(header: string | null): Map<string, string> {
  const map = new Map<string, string>();
  if (!header) return map;
  for (const part of header.split(';')) {
    const i = part.indexOf('=');
    if (i < 0) continue;
    map.set(part.slice(0, i).trim(), decodeURIComponent(part.slice(i + 1).trim()));
  }
  return map;
}

export function readSession(req: Request): SessionCookies {
  const c = parseCookies(req.headers.get('cookie'));
  const kind = c.get(COOKIE.kind);
  return { access: c.get(COOKIE.access) ?? null, refresh: c.get(COOKIE.refresh) ?? null, kind: kind === 'USER' || kind === 'PLATFORM' ? kind : null };
}

export interface TokenResponse { accessToken: string; refreshToken: string | null; tokenType: string; expiresIn: number }

/** Cookies tras login/refresh. Plataforma: sin refresh. */
export function sessionCookies(t: TokenResponse, kind: 'USER' | 'PLATFORM', secure: boolean): CookieOpts[] {
  const out = [
    cookieOptions(COOKIE.access, t.accessToken, t.expiresIn, secure),
    cookieOptions(COOKIE.kind, kind, kind === 'PLATFORM' ? t.expiresIn : THIRTY_DAYS, secure),
  ];
  if (t.refreshToken) out.push(cookieOptions(COOKIE.refresh, t.refreshToken, THIRTY_DAYS, secure));
  return out;
}

export function clearSessionCookies(secure: boolean): CookieOpts[] {
  return [clearCookieOptions(COOKIE.access, secure), clearCookieOptions(COOKIE.refresh, secure), clearCookieOptions(COOKIE.kind, secure)];
}

export function serializeCookie(o: CookieOpts): string {
  const parts = [`${o.name}=${encodeURIComponent(o.value)}`, `Path=${o.path}`, `Max-Age=${o.maxAge}`, `SameSite=${o.sameSite === 'strict' ? 'Strict' : 'Lax'}`];
  if (o.httpOnly) parts.push('HttpOnly');
  if (o.secure) parts.push('Secure');
  return parts.join('; ');
}

export function applyCookies(res: Response, cookies: CookieOpts[]): Response {
  for (const c of cookies) res.headers.append('Set-Cookie', serializeCookie(c));
  return res;
}
```

Run: `pnpm test src/lib` → PASS.

- [ ] **Step 3: msw y tests de los route handlers (fallan)**

`src/test/msw.ts`:

```ts
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';

export const API = 'http://api.test';

const b64url = (s: string) => btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
export const jwtExp = (exp: number) => `${b64url('{"alg":"RS256"}')}.${b64url(JSON.stringify({ exp, sub: 'u1' }))}.sig`;
const problem = (status: number, code: string, detail = '') =>
  HttpResponse.json({ type: 'about:blank', title: code, status, code, detail }, { status, headers: { 'content-type': 'application/problem+json' } });

export const handlers = [
  http.post(`${API}/api/auth/login`, async ({ request }) => {
    const body = (await request.json()) as { login: string; password: string };
    if (body.password !== 'ok') return problem(401, 'INVALID_CREDENTIALS', 'Usuario o contraseña incorrectos.');
    const platform = request.headers.get('x-forwarded-host') === 'aulasvirtuales.cloud';
    return HttpResponse.json({ accessToken: jwtExp(Math.floor(Date.now() / 1000) + 900), refreshToken: platform ? null : 'rt-1', tokenType: 'Bearer', expiresIn: 900 });
  }),
  http.post(`${API}/api/auth/refresh`, async ({ request }) => {
    const body = (await request.json()) as { refreshToken: string };
    if (body.refreshToken !== 'rt-1') return problem(401, 'TOKEN_INVALID');
    return HttpResponse.json({ accessToken: jwtExp(Math.floor(Date.now() / 1000) + 900), refreshToken: 'rt-2', tokenType: 'Bearer', expiresIn: 900 });
  }),
  http.post(`${API}/api/auth/logout`, () => new HttpResponse(null, { status: 204 })),
  http.get(`${API}/api/tenant/users`, ({ request }) => {
    if (!request.headers.get('authorization')) return problem(401, 'UNAUTHORIZED');
    return HttpResponse.json({ content: [], totalElements: 0, page: 0, size: 50 }, { headers: { etag: '"u1"' } });
  }),
  http.get(`${API}/api/public/tenant`, ({ request }) => HttpResponse.json({
    slug: 'inst', host: request.headers.get('x-forwarded-host'), ip: request.headers.get('x-forwarded-for'), token: request.headers.get('x-proxy-token'),
  })),
];

export const server = setupServer(...handlers);
```

`src/app/bff/[...path]/route.test.ts`:

```ts
// @vitest-environment node
import { server } from '@/test/msw';
import { GET, POST } from './route';

beforeAll(() => { process.env.API_BASE_URL = 'http://api.test'; process.env.BFF_PROXY_TOKEN = 't0k'; process.env.COOKIE_SECURE = 'false'; server.listen({ onUnhandledRequest: 'error' }); });
afterAll(() => server.close());

const ctx = (path: string[]) => ({ params: Promise.resolve({ path }) });
const req = (url: string, init: RequestInit & { headers?: Record<string, string> } = {}) =>
  new Request(url, { ...init, headers: { host: 'inst.aulasvirtuales.cloud', 'x-tenant-host': 'inst.aulasvirtuales.cloud', 'x-forwarded-for': '203.0.113.9', ...(init.headers ?? {}) } });

describe('BFF proxy', () => {
  it('forwards public routes with proxy headers', async () => {
    const res = await GET(req('https://inst.aulasvirtuales.cloud/bff/public/tenant'), ctx(['public', 'tenant']));
    expect(res.status).toBe(200);
    expect(await res.json()).toMatchObject({ host: 'inst.aulasvirtuales.cloud', ip: '203.0.113.9', token: 't0k' });
  });
  it('adds the Bearer from the av_at cookie and passes ETag back', async () => {
    const res = await GET(req('https://inst.aulasvirtuales.cloud/bff/tenant/users', { headers: { cookie: 'av_at=jwt' } }), ctx(['tenant', 'users']));
    expect(res.status).toBe(200);
    expect(res.headers.get('etag')).toBe('"u1"');
  });
  it('returns the backend 401 untouched (no refresh in the proxy)', async () => {
    const res = await GET(req('https://inst.aulasvirtuales.cloud/bff/tenant/users'), ctx(['tenant', 'users']));
    expect(res.status).toBe(401);
    expect(res.headers.get('content-type')).toContain('problem+json');
  });
  it('404s outside the allow-list', async () => {
    const res = await GET(req('https://inst.aulasvirtuales.cloud/bff/internal/tls/allow'), ctx(['internal', 'tls', 'allow']));
    expect(res.status).toBe(404);
  });
  it('rejects cross-site mutations', async () => {
    const res = await POST(req('https://inst.aulasvirtuales.cloud/bff/tenant/users', { method: 'POST', body: '{}', headers: { 'sec-fetch-site': 'cross-site' } }), ctx(['tenant', 'users']));
    expect(res.status).toBe(403);
  });
});
```

`src/app/bff/auth/auth.test.ts`:

```ts
// @vitest-environment node
import { server, jwtExp } from '@/test/msw';
import { POST as login } from './login/route';
import { GET as refreshGet, POST as refreshPost } from './refresh/route';
import { POST as logout } from './logout/route';
import { GET as session } from './session/route';

beforeAll(() => { process.env.API_BASE_URL = 'http://api.test'; process.env.BFF_PROXY_TOKEN = 't0k'; process.env.COOKIE_SECURE = 'false'; server.listen({ onUnhandledRequest: 'error' }); });
afterAll(() => server.close());

const base = { host: 'inst.aulasvirtuales.cloud', 'x-tenant-host': 'inst.aulasvirtuales.cloud', 'sec-fetch-site': 'same-origin', 'content-type': 'application/json' };
const cookiesOf = (res: Response) => res.headers.getSetCookie();

describe('login', () => {
  it('sets av_at, av_kind and av_rt with the right attributes', async () => {
    const res = await login(new Request('https://inst.aulasvirtuales.cloud/bff/auth/login', { method: 'POST', headers: base, body: JSON.stringify({ login: 'a@b.c', password: 'ok' }) }));
    expect(res.status).toBe(200);
    expect(await res.json()).toEqual({ kind: 'USER' });
    const set = cookiesOf(res);
    expect(set.find((c) => c.startsWith('av_at='))).toMatch(/HttpOnly/);
    expect(set.find((c) => c.startsWith('av_at='))).toMatch(/SameSite=Lax/);
    expect(set.find((c) => c.startsWith('av_rt='))).toMatch(/Path=\/bff\/auth; .*SameSite=Strict; HttpOnly/);
    expect(set.find((c) => c.startsWith('av_kind=USER'))).toBeTruthy();
    expect(set.join(' ')).not.toMatch(/Domain=/);
  });
  it('platform host gets no refresh cookie and kind PLATFORM', async () => {
    const res = await login(new Request('https://aulasvirtuales.cloud/bff/auth/login', { method: 'POST', headers: { ...base, host: 'aulasvirtuales.cloud', 'x-tenant-host': 'aulasvirtuales.cloud', 'x-tenant-kind': 'platform' }, body: JSON.stringify({ login: 'root', password: 'ok' }) }));
    expect(await res.json()).toEqual({ kind: 'PLATFORM' });
    expect(cookiesOf(res).some((c) => c.startsWith('av_rt='))).toBe(false);
  });
  it('passes backend problems through without cookies', async () => {
    const res = await login(new Request('https://inst.aulasvirtuales.cloud/bff/auth/login', { method: 'POST', headers: base, body: JSON.stringify({ login: 'a@b.c', password: 'bad' }) }));
    expect(res.status).toBe(401);
    expect(res.headers.get('content-type')).toContain('problem+json');
    expect(cookiesOf(res)).toHaveLength(0);
  });
});

describe('refresh', () => {
  it('rotates cookies on POST', async () => {
    const res = await refreshPost(new Request('https://inst.aulasvirtuales.cloud/bff/auth/refresh', { method: 'POST', headers: { ...base, cookie: 'av_rt=rt-1' } }));
    expect(res.status).toBe(204);
    expect(cookiesOf(res).find((c) => c.startsWith('av_rt='))).toContain('av_rt=rt-2');
  });
  it('clears cookies and 401s when the backend rejects', async () => {
    const res = await refreshPost(new Request('https://inst.aulasvirtuales.cloud/bff/auth/refresh', { method: 'POST', headers: { ...base, cookie: 'av_rt=stale' } }));
    expect(res.status).toBe(401);
    expect(cookiesOf(res).every((c) => /Max-Age=0/.test(c))).toBe(true);
  });
  it('GET with next redirects back after refreshing', async () => {
    const res = await refreshGet(new Request('https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=%2Fadmin%2Fusers', { headers: { ...base, cookie: 'av_rt=rt-1' } }));
    expect(res.status).toBe(302);
    expect(res.headers.get('location')).toBe('https://inst.aulasvirtuales.cloud/admin/users');
  });
  it('GET never redirects off-host', async () => {
    for (const next of ['https://evil.example', '//evil.example', 'javascript:alert(1)']) {
      const res = await refreshGet(new Request(`https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=${encodeURIComponent(next)}`, { headers: { ...base, cookie: 'av_rt=rt-1' } }));
      expect(res.headers.get('location')).toBe('https://inst.aulasvirtuales.cloud/');
    }
  });
  it('GET without refresh cookie goes to login', async () => {
    const res = await refreshGet(new Request('https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=%2Fprofile', { headers: base }));
    expect(res.headers.get('location')).toBe('https://inst.aulasvirtuales.cloud/login?next=%2Fprofile');
  });
});

describe('logout & session', () => {
  it('logout clears cookies', async () => {
    const res = await logout(new Request('https://inst.aulasvirtuales.cloud/bff/auth/logout', { method: 'POST', headers: { ...base, cookie: 'av_rt=rt-1; av_at=x' } }));
    expect(res.status).toBe(204);
    expect(cookiesOf(res).filter((c) => /Max-Age=0/.test(c))).toHaveLength(3);
  });
  it('session reports exp without leaking tokens', async () => {
    const exp = Math.floor(Date.now() / 1000) + 500;
    const res = await session(new Request('https://inst.aulasvirtuales.cloud/bff/auth/session', { headers: { ...base, cookie: `av_at=${jwtExp(exp)}; av_kind=USER` } }));
    expect(await res.json()).toEqual({ authenticated: true, kind: 'USER', exp });
    expect(res.headers.get('cache-control')).toBe('no-store');
  });
  it('session unauthenticated', async () => {
    const res = await session(new Request('https://inst.aulasvirtuales.cloud/bff/auth/session', { headers: base }));
    expect(await res.json()).toEqual({ authenticated: false, kind: null, exp: null });
  });
});
```

Nota: los tests del BFF corren en el entorno `node` de Vitest (fetch/Request/Response nativos de Node 24 son Web APIs) porque `msw/node` intercepta `fetch` ahí; `@edge-runtime/vm` queda como dependencia opcional para pruebas puntuales. Si `Headers.prototype.getSetCookie` no existe, usar `res.headers.get('set-cookie')?.split(/,(?=\s*av_)/) ?? []` y anotarlo.

- [ ] **Step 4: Implementar los route handlers**

`src/app/bff/[...path]/route.ts`:

```ts
import { env } from '@/lib/env';
import { readSession } from '@/lib/auth/session';
import { assertSameOrigin } from '@/lib/security/csrf';
import { buildUpstreamRequest, isAllowedPath, passthroughResponse } from '@/lib/bff/upstream';
import { normalizeHost } from '@/lib/tenant/host';

export const dynamic = 'force-dynamic';

type Ctx = { params: Promise<{ path: string[] }> };

async function handle(req: Request, ctx: Ctx): Promise<Response> {
  const { path: segments } = await ctx.params;
  const path = segments.join('/');
  if (!isAllowedPath(path)) return new Response(null, { status: 404 });
  const csrf = assertSameOrigin(req);
  if (csrf) return csrf;
  const host = normalizeHost(req.headers.get('x-tenant-host') ?? req.headers.get('host'));
  const { access } = readSession(req);
  const e = env();
  const upstream = await fetch(buildUpstreamRequest(req, path, { apiBaseUrl: e.API_BASE_URL, host, proxyToken: e.BFF_PROXY_TOKEN, ipHeader: e.CLIENT_IP_HEADER, accessToken: access }));
  return passthroughResponse(upstream);
}

export const GET = handle;
export const POST = handle;
export const PUT = handle;
export const PATCH = handle;
export const DELETE = handle;
```

`src/app/bff/auth/_shared.ts` (el guion bajo evita que Next lo trate como segmento de ruta):

```ts
import { env } from '@/lib/env';
import { buildUpstreamRequest } from '@/lib/bff/upstream';
import { normalizeHost } from '@/lib/tenant/host';

export function hostOf(req: Request): string {
  return normalizeHost(req.headers.get('x-tenant-host') ?? req.headers.get('host'));
}

export function kindOf(req: Request): 'USER' | 'PLATFORM' {
  return req.headers.get('x-tenant-kind') === 'platform' ? 'PLATFORM' : 'USER';
}

/** POST JSON al backend con cabeceras de proxy; nunca reenvía cookies ni Authorization del navegador. */
export async function postAuth(req: Request, path: string, body: unknown): Promise<Response> {
  const e = env();
  const headers: Record<string, string> = { 'content-type': 'application/json' };
  for (const name of ['accept-language', 'user-agent', e.CLIENT_IP_HEADER]) {
    const v = req.headers.get(name);
    if (v) headers[name] = v;
  }
  const synthetic = new Request(req.url, { method: 'POST', headers, body: JSON.stringify(body) });
  return fetch(buildUpstreamRequest(synthetic, path, { apiBaseUrl: e.API_BASE_URL, host: hostOf(req), proxyToken: e.BFF_PROXY_TOKEN, ipHeader: e.CLIENT_IP_HEADER }));
}

/** `next` seguro: solo rutas relativas del mismo host. */
export function safeNext(raw: string | null): string {
  if (!raw) return '/';
  if (!raw.startsWith('/') || raw.startsWith('//') || raw.startsWith('/\\')) return '/';
  return raw;
}
```

`src/app/bff/auth/login/route.ts`:

```ts
import { env } from '@/lib/env';
import { applyCookies, sessionCookies, type TokenResponse } from '@/lib/auth/session';
import { assertSameOrigin } from '@/lib/security/csrf';
import { passthroughResponse } from '@/lib/bff/upstream';
import { kindOf, postAuth } from '../_shared';

export const dynamic = 'force-dynamic';

export async function POST(req: Request): Promise<Response> {
  const csrf = assertSameOrigin(req);
  if (csrf) return csrf;
  const body = (await req.json().catch(() => null)) as { login?: string; password?: string } | null;
  if (!body?.login || !body?.password) {
    return Response.json({ type: 'about:blank', title: 'VALIDATION', status: 400, code: 'VALIDATION', detail: 'login y password son obligatorios' }, { status: 400, headers: { 'content-type': 'application/problem+json' } });
  }
  const upstream = await postAuth(req, 'auth/login', { login: body.login, password: body.password });
  if (!upstream.ok) return passthroughResponse(upstream);
  const tokens = (await upstream.json()) as TokenResponse;
  const kind = kindOf(req);
  const res = Response.json({ kind }, { headers: { 'cache-control': 'no-store' } });
  return applyCookies(res, sessionCookies(tokens, kind, env().COOKIE_SECURE));
}
```

`src/app/bff/auth/refresh/route.ts`:

```ts
import { env } from '@/lib/env';
import { applyCookies, clearSessionCookies, readSession, sessionCookies, type TokenResponse } from '@/lib/auth/session';
import { assertSameOrigin } from '@/lib/security/csrf';
import { postAuth, safeNext } from '../_shared';

export const dynamic = 'force-dynamic';

async function rotate(req: Request): Promise<{ ok: true; tokens: TokenResponse } | { ok: false }> {
  const { refresh } = readSession(req);
  if (!refresh) return { ok: false };
  const upstream = await postAuth(req, 'auth/refresh', { refreshToken: refresh });
  if (!upstream.ok) return { ok: false };
  return { ok: true, tokens: (await upstream.json()) as TokenResponse };
}

export async function POST(req: Request): Promise<Response> {
  const csrf = assertSameOrigin(req);
  if (csrf) return csrf;
  const secure = env().COOKIE_SECURE;
  const r = await rotate(req);
  if (!r.ok) return applyCookies(new Response(null, { status: 401 }), clearSessionCookies(secure));
  return applyCookies(new Response(null, { status: 204 }), sessionCookies(r.tokens, 'USER', secure));
}

/** Redirección secuencial desde el proxy (SSR con access caducado): una rotación y vuelta a `next`. */
export async function GET(req: Request): Promise<Response> {
  const url = new URL(req.url);
  const next = safeNext(url.searchParams.get('next'));
  const secure = env().COOKIE_SECURE;
  const r = await rotate(req);
  if (!r.ok) {
    const res = new Response(null, { status: 302, headers: { location: new URL(`/login?next=${encodeURIComponent(next)}`, url.origin).toString(), 'cache-control': 'no-store' } });
    return applyCookies(res, clearSessionCookies(secure));
  }
  const res = new Response(null, { status: 302, headers: { location: new URL(next, url.origin).toString(), 'cache-control': 'no-store' } });
  return applyCookies(res, sessionCookies(r.tokens, 'USER', secure));
}
```

`src/app/bff/auth/logout/route.ts`:

```ts
import { env } from '@/lib/env';
import { applyCookies, clearSessionCookies, readSession } from '@/lib/auth/session';
import { assertSameOrigin } from '@/lib/security/csrf';
import { postAuth } from '../_shared';

export const dynamic = 'force-dynamic';

export async function POST(req: Request): Promise<Response> {
  const csrf = assertSameOrigin(req);
  if (csrf) return csrf;
  const { refresh } = readSession(req);
  if (refresh) await postAuth(req, 'auth/logout', { refreshToken: refresh }).catch(() => undefined);
  return applyCookies(new Response(null, { status: 204 }), clearSessionCookies(env().COOKIE_SECURE));
}
```

`src/app/bff/auth/session/route.ts`:

```ts
import { readSession } from '@/lib/auth/session';
import { decodeJwtExp } from '@/lib/auth/jwt';

export const dynamic = 'force-dynamic';

export function GET(req: Request): Response {
  const { access, kind } = readSession(req);
  const exp = access ? decodeJwtExp(access) : null;
  const authenticated = exp !== null && exp > Math.floor(Date.now() / 1000);
  return Response.json({ authenticated, kind: authenticated ? kind : null, exp: authenticated ? exp : null }, { headers: { 'cache-control': 'no-store' } });
}
```

Run: `pnpm test src/app/bff src/lib` → PASS.

- [ ] **Step 5: Comprobación manual contra el backend**

Con backend dev y `pnpm dev` arriba y el tenant `demo` de Task 5:

```bash
curl -s -c /tmp/c.txt -H 'Host: demo.localhost:3000' -H 'Sec-Fetch-Site: same-origin' -H 'Content-Type: application/json' \
  -d '{"login":"admin@demo.test","password":"AdminClave123!"}' http://localhost:3000/bff/auth/login
curl -s -b /tmp/c.txt -H 'Host: demo.localhost:3000' http://localhost:3000/bff/auth/me
```

Expected: `{"kind":"USER"}` y después el JSON de `/me` con `capabilities`.

Run: `pnpm lint && pnpm typecheck && pnpm test && pnpm build` → 0.

- [ ] **Step 6: Commit**

```bash
git add frontend
git commit -m "feat(frontend): BFF con proxy a la API, cookies httpOnly de sesión, refresh sin carreras y CSRF

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---
### Task 7: Frontend — librería `ui/` parte 1 (acciones, formularios, datos básicos, superficies, feedback)

**Files:**
- Create bajo `frontend/src/components/ui/`: `button.tsx`, `icon-button.tsx`, `link.tsx`, `input.tsx`, `password-input.tsx`, `textarea.tsx`, `select.tsx`, `checkbox.tsx`, `switch.tsx`, `radio-group.tsx`, `field.tsx`, `color-field.tsx`, `form-message.tsx`, `inline-error.tsx`, `badge.tsx`, `avatar.tsx`, `progress-bar.tsx`, `stat.tsx`, `divider.tsx`, `skeleton.tsx`, `card.tsx`, `alert.tsx`, `spinner.tsx`, `index.ts`
- Create: `frontend/src/components/ui/__tests__/actions.test.tsx`, `forms.test.tsx`, `data.test.tsx`, `surfaces.test.tsx`
- Create: `frontend/src/test/render.tsx`, `frontend/src/test/a11y.ts`
- Modify: `frontend/vitest.setup.ts` (polyfills para Radix en jsdom)

**Interfaces:**
- Consumes: `cn` (Task 3), utilidades Tailwind de tokens (Task 3).
- Produces (todas exportadas desde `@/components/ui`):
  - `Button` props: `variant?: 'primary'|'secondary'|'ghost'|'strong'|'danger'` (def `primary`), `size?: 'sm'|'md'|'lg'` (def `md`), `loading?`, `iconOnly?`, `leading?: ReactNode`, `trailing?: ReactNode`, `asChild?` + `ButtonHTMLAttributes`. `buttonVariants(opts)` exportado.
  - `IconButton` props: `label: string` (aria-label obligatorio), `size?`, `variant?: 'secondary'|'ghost'`.
  - `Link` (Next `Link` estilizado): `variant?: 'inline'|'button'`, `buttonVariant?`, `size?`.
  - `Input` (`leadingIcon?`, `trailing?`, `invalid?`), `PasswordInput` (`showLabel?`, `hideLabel?`), `Textarea` (`invalid?`), `Select` (`id?`, `name?`, `value`, `onValueChange`, `options: {value,label,disabled?}[]`, `placeholder?`, `invalid?`, `disabled?`), `Checkbox` (`id`, `checked`, `onCheckedChange`, `label?`, `description?`), `Switch` (`id`, `checked`, `onCheckedChange`, `label?`), `RadioGroup` (`value`, `onValueChange`, `options`, `name?`, `orientation?`).
  - `Field` (`htmlFor`, `label`, `help?`, `error?`, `required?`, `requiredLabel?`, children → clona `aria-describedby`/`aria-invalid`/`aria-required`). `FormMessage` (`tone: 'error'|'success'|'info'`, `id?`), `InlineError`.
  - `ColorField` (`value` hex, `onChange(hex)`, `onReset?`, `resetLabel?`, `invalid?`).
  - `Badge` (`tone?: 'neutral'|'accent'|'success'|'info'|'warning'|'danger'|'xp'`, `dot?`, `size?: 'sm'|'md'`).
  - `Avatar` (`name`, `src?`, `size?: 'sm'|'md'|'lg'|'xl'`, `seed?`), `AvatarGroup` (`items`, `max?`, `size?`), `initialsOf`, `hueIndex`.
  - `ProgressBar` (`value` 0–100, `tone?: 'accent'|'success'|'xp'|'coral'|'info'`, `label?`, `showValue?`).
  - `Stat` (`label`, `value`, `delta?`, `trend?: 'up'|'down'|'flat'`, `icon?`, `tone?: 'default'|'accent'|'success'|'xp'`).
  - `Divider` (`orientation?`), `Skeleton` (`variant?: 'text'|'rect'|'circle'`), `Card`/`CardHeader`/`CardTitle`/`CardDescription`/`CardContent`/`CardFooter` (`padding?: 'none'|'md'|'lg'`, `interactive?`).
  - `Alert` (`tone?: 'info'|'success'|'warning'|'danger'`, `title?`, `action?`, `onDismiss?`, `dismissLabel?`), `Spinner` (`size?`, `label?`).

Reglas: `'use client'` solo donde hay estado o Radix (`PasswordInput`, `Select`, `Checkbox`, `Switch`, `RadioGroup`, `ColorField`, `Avatar`, `Alert`); `forwardRef` en los que envuelven un elemento nativo; sin hex/px en `className`; iconos `lucide-react` con `strokeWidth={1.75}`; `transition-colors duration-150`; foco `focus-visible:focus-ring`; `disabled:opacity-50 disabled:pointer-events-none`.

- [ ] **Step 1: Helpers de test y polyfills**

`src/test/a11y.ts`:

```ts
import { axe } from 'vitest-axe';

export async function expectNoA11yViolations(container: Element): Promise<void> {
  const results = await axe(container);
  expect(results).toHaveNoViolations();
}
```

`src/test/render.tsx`:

```tsx
import { render, type RenderOptions } from '@testing-library/react';
import type { ReactElement, ReactNode } from 'react';

function Providers({ children }: { children: ReactNode }) {
  return <>{children}</>;
}

export function renderWithProviders(ui: ReactElement, options?: RenderOptions) {
  return render(ui, { wrapper: Providers, ...options });
}

export * from '@testing-library/react';
export { default as userEvent } from '@testing-library/user-event';
```

Añadir a `vitest.setup.ts` (Radix en jsdom):

```ts
Object.assign(window.HTMLElement.prototype, { scrollIntoView: vi.fn(), hasPointerCapture: vi.fn(), setPointerCapture: vi.fn(), releasePointerCapture: vi.fn() });
window.ResizeObserver ??= class { observe() {} unobserve() {} disconnect() {} } as unknown as typeof ResizeObserver;
```

- [ ] **Step 2: Tests de acciones (fallan)**

`src/components/ui/__tests__/actions.test.tsx`:

```tsx
import { Plus } from 'lucide-react';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { Button, IconButton, Link } from '@/components/ui';

describe('Button', () => {
  it('renders variants and sizes as data attributes', () => {
    render(<Button variant="danger" size="sm">Eliminar</Button>);
    const b = screen.getByRole('button', { name: 'Eliminar' });
    expect(b).toHaveAttribute('data-variant', 'danger');
    expect(b).toHaveAttribute('data-size', 'sm');
  });
  it('loading disables the button, keeps the label and shows a spinner', () => {
    render(<Button loading>Guardar</Button>);
    const b = screen.getByRole('button', { name: /Guardar/ });
    expect(b).toBeDisabled();
    expect(b).toHaveAttribute('aria-busy', 'true');
    expect(b.querySelector('[data-slot="spinner"]')).not.toBeNull();
  });
  it('fires onClick with keyboard', async () => {
    const onClick = vi.fn();
    render(<Button onClick={onClick}>Ir</Button>);
    await userEvent.tab();
    await userEvent.keyboard('{Enter}');
    expect(onClick).toHaveBeenCalledTimes(1);
  });
  it('has no a11y violations', async () => {
    const { container } = render(<div><Button>Primario</Button><Button variant="secondary">Secundario</Button><Button variant="ghost">Fantasma</Button><Button variant="strong">Fuerte</Button><Button variant="danger">Peligro</Button><Button disabled>Deshabilitado</Button></div>);
    await expectNoA11yViolations(container);
  });
});

describe('IconButton', () => {
  it('requires an accessible label', async () => {
    const { container } = render(<IconButton label="Crear"><Plus /></IconButton>);
    expect(screen.getByRole('button', { name: 'Crear' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
});

describe('Link', () => {
  it('renders an anchor with inline variant by default', () => {
    render(<Link href="/x">Ver todo</Link>);
    expect(screen.getByRole('link', { name: 'Ver todo' })).toHaveAttribute('href', '/x');
  });
  it('button variant reuses button styles', () => {
    render(<Link href="/x" variant="button" buttonVariant="secondary">Ir</Link>);
    expect(screen.getByRole('link')).toHaveAttribute('data-variant', 'secondary');
  });
});
```

- [ ] **Step 3: Implementar `spinner.tsx`, `button.tsx`, `icon-button.tsx`, `link.tsx`**

`spinner.tsx`:

```tsx
import { Loader2 } from 'lucide-react';
import { cn } from '@/lib/utils/cn';

export function Spinner({ size = 'sm', label, className }: { size?: 'sm' | 'md'; label?: string; className?: string }) {
  return (
    <span role={label ? 'status' : undefined} aria-label={label} data-slot="spinner" className={cn('inline-flex', className)}>
      <Loader2 aria-hidden strokeWidth={1.75} className={cn('animate-spin motion-reduce:animate-none', size === 'sm' ? 'size-4' : 'size-5')} />
    </span>
  );
}
```

`button.tsx`:

```tsx
import { forwardRef, type ButtonHTMLAttributes, type ReactNode } from 'react';
import { Slot } from 'radix-ui';
import { cva, type VariantProps } from 'class-variance-authority';
import { cn } from '@/lib/utils/cn';
import { Spinner } from './spinner';

export const buttonVariants = cva(
  'inline-flex items-center justify-center gap-2 whitespace-nowrap font-medium tracking-tight transition-colors duration-150 ease-out select-none focus-visible:focus-ring disabled:pointer-events-none disabled:opacity-50',
  {
    variants: {
      variant: {
        primary: 'bg-accent text-fg-on-brand hover:bg-accent-hover active:bg-accent-hover',
        secondary: 'bg-fill-subtle text-fg-primary ring-1 ring-inset ring-border-subtle hover:bg-fill-subtle-hover',
        ghost: 'bg-transparent text-fg-default hover:bg-fill-subtle',
        strong: 'bg-fill-strong text-fg-on-strong hover:bg-fill-strong-hover',
        danger: 'bg-bg-surface text-status-danger ring-1 ring-inset ring-status-danger/40 hover:bg-status-danger-soft',
      },
      size: {
        sm: 'h-8 rounded-sm px-3 text-sm',
        md: 'h-10 rounded-md px-4 text-sm',
        lg: 'h-12 rounded-lg px-6 text-base',
      },
      iconOnly: { true: 'px-0 aspect-square', false: '' },
    },
    defaultVariants: { variant: 'primary', size: 'md', iconOnly: false },
  },
);

export interface ButtonProps extends ButtonHTMLAttributes<HTMLButtonElement>, VariantProps<typeof buttonVariants> {
  loading?: boolean;
  leading?: ReactNode;
  trailing?: ReactNode;
  asChild?: boolean;
}

export const Button = forwardRef<HTMLButtonElement, ButtonProps>(function Button(
  { className, variant, size, iconOnly, loading = false, leading, trailing, asChild = false, disabled, children, type = 'button', ...props }, ref,
) {
  const Comp = asChild ? Slot.Root : 'button';
  return (
    <Comp
      ref={ref}
      type={asChild ? undefined : type}
      data-variant={variant ?? 'primary'}
      data-size={size ?? 'md'}
      data-loading={loading || undefined}
      aria-busy={loading || undefined}
      disabled={disabled || loading}
      className={cn(buttonVariants({ variant, size, iconOnly }), className)}
      {...props}
    >
      {loading ? <Spinner /> : leading}
      {children}
      {!loading && trailing}
    </Comp>
  );
});
```

`icon-button.tsx`:

```tsx
import { forwardRef } from 'react';
import { Button, type ButtonProps } from './button';

export interface IconButtonProps extends Omit<ButtonProps, 'iconOnly' | 'leading' | 'trailing' | 'aria-label' | 'variant'> {
  label: string;
  variant?: 'secondary' | 'ghost';
}

export const IconButton = forwardRef<HTMLButtonElement, IconButtonProps>(function IconButton({ label, variant = 'secondary', size = 'md', children, ...props }, ref) {
  return (
    <Button ref={ref} iconOnly variant={variant} size={size} aria-label={label} title={label} {...props}>
      {children}
    </Button>
  );
});
```

`link.tsx`:

```tsx
import NextLink, { type LinkProps as NextLinkProps } from 'next/link';
import { forwardRef, type AnchorHTMLAttributes } from 'react';
import { cn } from '@/lib/utils/cn';
import { buttonVariants, type ButtonProps } from './button';

export interface LinkProps extends Omit<AnchorHTMLAttributes<HTMLAnchorElement>, 'href'>, Pick<NextLinkProps, 'href' | 'prefetch' | 'replace' | 'scroll'> {
  variant?: 'inline' | 'button';
  buttonVariant?: ButtonProps['variant'];
  size?: ButtonProps['size'];
}

export const Link = forwardRef<HTMLAnchorElement, LinkProps>(function Link({ className, variant = 'inline', buttonVariant = 'primary', size = 'md', ...props }, ref) {
  const classes = variant === 'button'
    ? buttonVariants({ variant: buttonVariant, size })
    : 'rounded-sm font-medium text-fg-link underline-offset-4 hover:text-fg-link-hover hover:underline focus-visible:focus-ring';
  return <NextLink ref={ref} data-variant={variant === 'button' ? buttonVariant : 'inline'} className={cn(classes, className)} {...props} />;
});
```

`index.ts` (se amplía en cada paso):

```ts
export * from './spinner';
export * from './button';
export * from './icon-button';
export * from './link';
```

Run: `pnpm test src/components/ui/__tests__/actions.test.tsx` → PASS. Si `next/link` lanza en jsdom por falta de router, añadir a `vitest.setup.ts`:
`vi.mock('next/link', () => ({ default: ({ href, children, prefetch: _p, replace: _r, scroll: _s, ...p }: any) => <a href={String(href)} {...p}>{children}</a> }));` (archivo pasa a `vitest.setup.tsx`) y anotarlo.

- [ ] **Step 4: Tests de formularios (fallan)**

`src/components/ui/__tests__/forms.test.tsx`:

```tsx
import { useState } from 'react';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { Checkbox, ColorField, Field, Input, PasswordInput, RadioGroup, Select, Switch, Textarea } from '@/components/ui';

describe('Field + Input', () => {
  it('wires label, help and error via aria-describedby and aria-invalid', async () => {
    const { container } = render(
      <Field htmlFor="email" label="Correo" help="Usa el institucional" error="Introduce un correo válido" required>
        <Input id="email" defaultValue="x" />
      </Field>,
    );
    const input = screen.getByLabelText(/Correo/);
    expect(input).toHaveAttribute('aria-invalid', 'true');
    const described = input.getAttribute('aria-describedby')!.split(' ');
    expect(described.map((id) => document.getElementById(id)?.textContent)).toEqual(expect.arrayContaining(['Usa el institucional', 'Introduce un correo válido']));
    expect(screen.getByText('Introduce un correo válido')).toHaveAttribute('role', 'alert');
    await expectNoA11yViolations(container);
  });
});

describe('PasswordInput', () => {
  it('toggles visibility with an aria-pressed button', async () => {
    render(<Field htmlFor="pw" label="Contraseña"><PasswordInput id="pw" showLabel="Mostrar" hideLabel="Ocultar" /></Field>);
    const input = screen.getByLabelText('Contraseña');
    expect(input).toHaveAttribute('type', 'password');
    await userEvent.click(screen.getByRole('button', { name: 'Mostrar' }));
    expect(input).toHaveAttribute('type', 'text');
    expect(screen.getByRole('button', { name: 'Ocultar' })).toHaveAttribute('aria-pressed', 'true');
  });
});

describe('Select', () => {
  function Demo() {
    const [v, setV] = useState('es');
    return <Field htmlFor="loc" label="Idioma"><Select id="loc" value={v} onValueChange={setV} options={[{ value: 'es', label: 'Español' }, { value: 'en', label: 'English' }]} /></Field>;
  }
  it('opens and selects an option', async () => {
    render(<Demo />);
    const trigger = screen.getByRole('combobox', { name: 'Idioma' });
    expect(trigger).toHaveTextContent('Español');
    await userEvent.click(trigger);
    await userEvent.click(await screen.findByRole('option', { name: 'English' }));
    expect(trigger).toHaveTextContent('English');
  });
});

describe('Checkbox, Switch, RadioGroup', () => {
  it('checkbox toggles and exposes its label', async () => {
    const onChange = vi.fn();
    render(<Checkbox id="c" label="Acepto" checked={false} onCheckedChange={onChange} />);
    await userEvent.click(screen.getByRole('checkbox', { name: 'Acepto' }));
    expect(onChange).toHaveBeenCalledWith(true);
  });
  it('switch toggles with Space', async () => {
    const onChange = vi.fn();
    render(<Switch id="s" label="Activo" checked={false} onCheckedChange={onChange} />);
    screen.getByRole('switch', { name: 'Activo' }).focus();
    await userEvent.keyboard(' ');
    expect(onChange).toHaveBeenCalledWith(true);
  });
  it('radio group moves with arrows', async () => {
    const onChange = vi.fn();
    render(<RadioGroup aria-label="Acceso" value="sub" onValueChange={onChange} options={[{ value: 'sub', label: 'Subdominio' }, { value: 'own', label: 'Dominio propio' }]} />);
    screen.getByRole('radio', { name: 'Subdominio' }).focus();
    await userEvent.keyboard('{ArrowDown}');
    expect(onChange).toHaveBeenCalledWith('own');
  });
});

describe('ColorField', () => {
  it('accepts hex and offers reset', async () => {
    const onChange = vi.fn(); const onReset = vi.fn();
    render(<Field htmlFor="accent" label="Acento"><ColorField id="accent" value="#5d54e8" onChange={onChange} onReset={onReset} resetLabel="Restablecer" /></Field>);
    const input = screen.getByLabelText('Acento');
    await userEvent.clear(input);
    await userEvent.type(input, '#112233');
    expect(onChange).toHaveBeenLastCalledWith('#112233');
    await userEvent.click(screen.getByRole('button', { name: 'Restablecer' }));
    expect(onReset).toHaveBeenCalled();
  });
});

describe('Textarea', () => {
  it('renders invalid state', async () => {
    const { container } = render(<Field htmlFor="t" label="Notas" error="Demasiado largo"><Textarea id="t" /></Field>);
    expect(screen.getByLabelText('Notas')).toHaveAttribute('aria-invalid', 'true');
    await expectNoA11yViolations(container);
  });
});
```

- [ ] **Step 5: Implementar formularios**

`input.tsx`:

```tsx
import { forwardRef, type InputHTMLAttributes, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export const inputClassName = 'h-10 w-full rounded-md border border-border-subtle bg-bg-surface px-4 text-sm text-fg-primary placeholder:text-fg-subtle transition-colors duration-150 hover:border-border-default focus-visible:focus-ring disabled:cursor-not-allowed disabled:bg-bg-sunken disabled:text-fg-disabled aria-invalid:border-status-danger';

export interface InputProps extends InputHTMLAttributes<HTMLInputElement> {
  leadingIcon?: ReactNode;
  trailing?: ReactNode;
  invalid?: boolean;
}

export const Input = forwardRef<HTMLInputElement, InputProps>(function Input({ className, leadingIcon, trailing, invalid, ...props }, ref) {
  const input = (
    <input ref={ref} aria-invalid={invalid || props['aria-invalid'] || undefined}
      className={cn(inputClassName, leadingIcon && 'pl-10', trailing && 'pr-10', className)} {...props} />
  );
  if (!leadingIcon && !trailing) return input;
  return (
    <div className="relative">
      {leadingIcon ? <span aria-hidden className="pointer-events-none absolute inset-y-0 left-0 flex w-10 items-center justify-center text-fg-subtle [&_svg]:size-4">{leadingIcon}</span> : null}
      {input}
      {trailing ? <span className="absolute inset-y-0 right-0 flex w-10 items-center justify-center">{trailing}</span> : null}
    </div>
  );
});
```

`password-input.tsx`:

```tsx
'use client';
import { forwardRef, useState } from 'react';
import { Eye, EyeOff } from 'lucide-react';
import { Input, type InputProps } from './input';

export interface PasswordInputProps extends Omit<InputProps, 'type' | 'trailing'> { showLabel?: string; hideLabel?: string }

export const PasswordInput = forwardRef<HTMLInputElement, PasswordInputProps>(function PasswordInput({ showLabel = 'Mostrar contraseña', hideLabel = 'Ocultar contraseña', ...props }, ref) {
  const [visible, setVisible] = useState(false);
  return (
    <Input ref={ref} type={visible ? 'text' : 'password'} autoComplete={props.autoComplete ?? 'current-password'}
      trailing={
        <button type="button" aria-pressed={visible} aria-label={visible ? hideLabel : showLabel} onClick={() => setVisible((v) => !v)}
          className="rounded-sm p-1 text-fg-subtle hover:text-fg-primary focus-visible:focus-ring">
          {visible ? <EyeOff className="size-4" strokeWidth={1.75} aria-hidden /> : <Eye className="size-4" strokeWidth={1.75} aria-hidden />}
        </button>
      }
      {...props} />
  );
});
```

`textarea.tsx`:

```tsx
import { forwardRef, type TextareaHTMLAttributes } from 'react';
import { cn } from '@/lib/utils/cn';
import { inputClassName } from './input';

export interface TextareaProps extends TextareaHTMLAttributes<HTMLTextAreaElement> { invalid?: boolean }

export const Textarea = forwardRef<HTMLTextAreaElement, TextareaProps>(function Textarea({ className, invalid, ...props }, ref) {
  return <textarea ref={ref} aria-invalid={invalid || props['aria-invalid'] || undefined} className={cn(inputClassName, 'h-auto min-h-28 resize-y py-3 leading-normal', className)} {...props} />;
});
```

`select.tsx`:

```tsx
'use client';
import { Check, ChevronDown } from 'lucide-react';
import { Select as S } from 'radix-ui';
import { cn } from '@/lib/utils/cn';
import { inputClassName } from './input';

export interface SelectOption { value: string; label: string; disabled?: boolean }
export interface SelectProps {
  id?: string; name?: string; value: string; onValueChange: (value: string) => void; options: SelectOption[];
  placeholder?: string; invalid?: boolean; disabled?: boolean; className?: string;
  'aria-describedby'?: string; 'aria-invalid'?: boolean; 'aria-required'?: boolean;
}

export function Select({ id, name, value, onValueChange, options, placeholder, invalid, disabled, className, ...aria }: SelectProps) {
  return (
    <S.Root value={value} onValueChange={onValueChange} name={name} disabled={disabled}>
      <S.Trigger id={id} aria-invalid={invalid || aria['aria-invalid'] || undefined} aria-describedby={aria['aria-describedby']} aria-required={aria['aria-required']}
        className={cn(inputClassName, 'inline-flex items-center justify-between gap-2 text-left data-[placeholder]:text-fg-subtle', className)}>
        <S.Value placeholder={placeholder} />
        <S.Icon asChild><ChevronDown className="size-4 shrink-0 text-fg-subtle" strokeWidth={1.75} aria-hidden /></S.Icon>
      </S.Trigger>
      <S.Portal>
        <S.Content position="popper" sideOffset={6} className="z-50 min-w-[var(--radix-select-trigger-width)] overflow-hidden rounded-lg border border-border-subtle bg-bg-elevated p-1 shadow-lg">
          <S.Viewport>
            {options.map((o) => (
              <S.Item key={o.value} value={o.value} disabled={o.disabled}
                className="relative flex cursor-default select-none items-center rounded-sm py-2 pl-8 pr-3 text-sm text-fg-default outline-none data-[highlighted]:bg-fill-subtle data-[disabled]:opacity-50">
                <S.ItemIndicator className="absolute left-2 inline-flex"><Check className="size-4 text-accent" strokeWidth={1.75} aria-hidden /></S.ItemIndicator>
                <S.ItemText>{o.label}</S.ItemText>
              </S.Item>
            ))}
          </S.Viewport>
        </S.Content>
      </S.Portal>
    </S.Root>
  );
}
```

`checkbox.tsx`:

```tsx
'use client';
import { Check } from 'lucide-react';
import { Checkbox as C } from 'radix-ui';
import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export interface CheckboxProps { id: string; checked: boolean | 'indeterminate'; onCheckedChange: (checked: boolean) => void; label?: ReactNode; description?: ReactNode; disabled?: boolean; className?: string }

export function Checkbox({ id, checked, onCheckedChange, label, description, disabled, className }: CheckboxProps) {
  return (
    <div className={cn('flex items-start gap-3', className)}>
      <C.Root id={id} checked={checked} onCheckedChange={(v) => onCheckedChange(v === true)} disabled={disabled}
        className="mt-0.5 flex size-5 shrink-0 items-center justify-center rounded-xs border border-border-default bg-bg-surface transition-colors duration-150 hover:border-border-strong focus-visible:focus-ring data-[state=checked]:border-accent data-[state=checked]:bg-accent data-[state=indeterminate]:border-accent data-[state=indeterminate]:bg-accent disabled:opacity-50">
        <C.Indicator className="text-fg-on-brand"><Check className="size-3.5" strokeWidth={2} aria-hidden /></C.Indicator>
      </C.Root>
      {label ? (
        <div className="grid gap-0.5">
          <label htmlFor={id} className="text-sm font-medium text-fg-default">{label}</label>
          {description ? <p className="text-xs text-fg-muted">{description}</p> : null}
        </div>
      ) : null}
    </div>
  );
}
```

`switch.tsx`:

```tsx
'use client';
import { Switch as S } from 'radix-ui';
import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export interface SwitchProps { id: string; checked: boolean; onCheckedChange: (v: boolean) => void; label?: ReactNode; disabled?: boolean; className?: string }

export function Switch({ id, checked, onCheckedChange, label, disabled, className }: SwitchProps) {
  return (
    <div className={cn('flex items-center gap-3', className)}>
      <S.Root id={id} checked={checked} onCheckedChange={onCheckedChange} disabled={disabled}
        className="relative h-6 w-10 shrink-0 rounded-full bg-fill-subtle-hover transition-colors duration-150 focus-visible:focus-ring data-[state=checked]:bg-accent disabled:opacity-50">
        <S.Thumb className="block size-5 translate-x-0.5 rounded-full bg-bg-surface shadow-sm transition-transform duration-150 data-[state=checked]:translate-x-[18px]" />
      </S.Root>
      {label ? <label htmlFor={id} className="text-sm font-medium text-fg-default">{label}</label> : null}
    </div>
  );
}
```

`radio-group.tsx`:

```tsx
'use client';
import { RadioGroup as R } from 'radix-ui';
import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export interface RadioOption { value: string; label: ReactNode; description?: ReactNode; disabled?: boolean }
export interface RadioGroupProps { value: string; onValueChange: (v: string) => void; options: RadioOption[]; name?: string; orientation?: 'vertical' | 'horizontal'; 'aria-label'?: string; 'aria-labelledby'?: string; className?: string }

export function RadioGroup({ value, onValueChange, options, name, orientation = 'vertical', className, ...aria }: RadioGroupProps) {
  return (
    <R.Root value={value} onValueChange={onValueChange} name={name} orientation={orientation} {...aria}
      className={cn('grid gap-3', orientation === 'horizontal' && 'grid-flow-col auto-cols-fr', className)}>
      {options.map((o) => {
        const id = `${name ?? 'radio'}-${o.value}`;
        return (
          <label key={o.value} htmlFor={id} className={cn('flex cursor-pointer items-start gap-3 rounded-lg border border-border-subtle bg-bg-surface p-4 transition-colors duration-150 hover:border-border-default has-[[data-state=checked]]:border-accent has-[[data-state=checked]]:bg-accent-soft', o.disabled && 'cursor-not-allowed opacity-50')}>
            <R.Item id={id} value={o.value} disabled={o.disabled}
              className="mt-0.5 flex size-5 shrink-0 items-center justify-center rounded-full border border-border-default bg-bg-surface focus-visible:focus-ring data-[state=checked]:border-accent">
              <R.Indicator className="size-2.5 rounded-full bg-accent" />
            </R.Item>
            <span className="grid gap-0.5">
              <span className="text-sm font-medium text-fg-primary">{o.label}</span>
              {o.description ? <span className="text-xs text-fg-muted">{o.description}</span> : null}
            </span>
          </label>
        );
      })}
    </R.Root>
  );
}
```

`form-message.tsx`, `inline-error.tsx`, `field.tsx`:

```tsx
// form-message.tsx
import type { HTMLAttributes } from 'react';
import { cn } from '@/lib/utils/cn';

export interface FormMessageProps extends HTMLAttributes<HTMLParagraphElement> { tone?: 'error' | 'success' | 'info' }

export function FormMessage({ tone = 'info', className, children, ...props }: FormMessageProps) {
  return (
    <p role={tone === 'error' ? 'alert' : undefined}
      className={cn('text-xs leading-snug', tone === 'error' && 'text-status-danger', tone === 'success' && 'text-status-success', tone === 'info' && 'text-fg-muted', className)} {...props}>
      {children}
    </p>
  );
}
```

```tsx
// inline-error.tsx
import { FormMessage, type FormMessageProps } from './form-message';
export function InlineError(props: Omit<FormMessageProps, 'tone'>) { return <FormMessage tone="error" {...props} />; }
```

```tsx
// field.tsx
import { Children, cloneElement, isValidElement, type ReactElement, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { FormMessage } from './form-message';

export interface FieldProps { htmlFor: string; label: ReactNode; help?: ReactNode; error?: ReactNode; required?: boolean; requiredLabel?: string; className?: string; children: ReactNode }

/** Label + control + ayuda + error, cableados con aria-describedby / aria-invalid / aria-required. */
export function Field({ htmlFor, label, help, error, required, requiredLabel = 'obligatorio', className, children }: FieldProps) {
  const helpId = help ? `${htmlFor}-help` : undefined;
  const errorId = error ? `${htmlFor}-error` : undefined;
  const describedBy = [helpId, errorId].filter(Boolean).join(' ') || undefined;
  const control = Children.map(children, (child) => {
    if (!isValidElement(child)) return child;
    const el = child as ReactElement<Record<string, unknown>>;
    return cloneElement(el, {
      'aria-describedby': [el.props['aria-describedby'], describedBy].filter(Boolean).join(' ') || undefined,
      'aria-invalid': error ? true : el.props['aria-invalid'],
      'aria-required': required || undefined,
    });
  });
  return (
    <div className={cn('grid gap-2', className)}>
      <label htmlFor={htmlFor} className="text-sm font-medium text-fg-default">
        {label}
        {required ? <span aria-label={requiredLabel} className="ml-1 text-status-danger">*</span> : null}
      </label>
      {control}
      {help ? <FormMessage id={helpId} tone="info">{help}</FormMessage> : null}
      {error ? <FormMessage id={errorId} tone="error">{error}</FormMessage> : null}
    </div>
  );
}
```

`color-field.tsx`:

```tsx
'use client';
import { RotateCcw } from 'lucide-react';
import { forwardRef } from 'react';
import { cn } from '@/lib/utils/cn';
import { IconButton } from './icon-button';
import { Input, type InputProps } from './input';

export interface ColorFieldProps extends Omit<InputProps, 'value' | 'onChange' | 'type'> { value: string; onChange: (hex: string) => void; onReset?: () => void; resetLabel?: string; pickerLabel?: string }

const HEX = /^#[0-9a-fA-F]{6}$/;

export const ColorField = forwardRef<HTMLInputElement, ColorFieldProps>(function ColorField({ value, onChange, onReset, resetLabel = 'Restablecer', pickerLabel = 'Elegir color', className, invalid, ...props }, ref) {
  const valid = HEX.test(value);
  return (
    <div className={cn('flex items-center gap-2', className)}>
      <label className="relative size-10 shrink-0 cursor-pointer overflow-hidden rounded-md border border-border-subtle focus-within:focus-ring" style={{ background: valid ? value : undefined }}>
        <span className="sr-only">{pickerLabel}</span>
        <input type="color" tabIndex={-1} value={valid ? value : '#000000'} onChange={(e) => onChange(e.target.value)} className="absolute inset-0 size-full cursor-pointer opacity-0" />
      </label>
      <Input ref={ref} value={value} onChange={(e) => onChange(e.target.value.trim())} invalid={invalid ?? !valid} spellCheck={false} maxLength={7} className="font-mono uppercase" {...props} />
      {onReset ? <IconButton label={resetLabel} variant="ghost" onClick={onReset}><RotateCcw className="size-4" strokeWidth={1.75} aria-hidden /></IconButton> : null}
    </div>
  );
});
```

Añadir a `index.ts`: `input`, `password-input`, `textarea`, `select`, `checkbox`, `switch`, `radio-group`, `field`, `form-message`, `inline-error`, `color-field`.

Run: `pnpm test src/components/ui/__tests__/forms.test.tsx` → PASS.

- [ ] **Step 6: Tests de datos y superficies (fallan)**

`src/components/ui/__tests__/data.test.tsx`:

```tsx
import { renderWithProviders as render, screen } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { Avatar, AvatarGroup, Badge, ProgressBar, Stat } from '@/components/ui';

describe('Badge', () => {
  it('exposes tone and renders dot', async () => {
    const { container } = render(<Badge tone="success" dot>Completado</Badge>);
    expect(screen.getByText('Completado').closest('[data-tone="success"]')).not.toBeNull();
    expect(container.querySelector('[data-slot="dot"]')).not.toBeNull();
    await expectNoA11yViolations(container);
  });
});

describe('Avatar', () => {
  it('shows initials', () => {
    render(<Avatar name="Sofía Martín" />);
    expect(screen.getByText('SM')).toBeInTheDocument();
  });
  it('same seed → same hue', () => {
    const { container: a } = render(<Avatar name="A" seed="u-1" />);
    const { container: b } = render(<Avatar name="B" seed="u-1" />);
    expect(a.firstElementChild?.getAttribute('data-hue')).toBe(b.firstElementChild?.getAttribute('data-hue'));
  });
  it('group collapses extras', () => {
    render(<AvatarGroup max={2} items={[{ name: 'A B' }, { name: 'C D' }, { name: 'E F' }]} />);
    expect(screen.getByText('+1')).toBeInTheDocument();
  });
});

describe('ProgressBar', () => {
  it('is a labelled progressbar clamped to 0..100', async () => {
    const { container } = render(<ProgressBar value={140} label="Progreso del curso" showValue />);
    expect(screen.getByRole('progressbar', { name: 'Progreso del curso' })).toHaveAttribute('aria-valuenow', '100');
    expect(screen.getByText('100%')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
});

describe('Stat', () => {
  it('renders numeral with serif utility and delta trend', () => {
    render(<Stat label="XP hoy" value="240" delta="+18%" trend="up" />);
    expect(screen.getByText('240')).toHaveClass('ds-numeral');
    expect(screen.getByText('+18%').closest('[data-trend="up"]')).not.toBeNull();
  });
});
```

`src/components/ui/__tests__/surfaces.test.tsx`:

```tsx
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { Alert, Card, CardContent, CardDescription, CardHeader, CardTitle, Divider, Skeleton } from '@/components/ui';

describe('Card', () => {
  it('composes header/title/description/content', async () => {
    const { container } = render(
      <Card interactive>
        <CardHeader><CardTitle>Ajustes</CardTitle><CardDescription>Nombre e idiomas</CardDescription></CardHeader>
        <CardContent>Contenido</CardContent>
      </Card>,
    );
    expect(screen.getByRole('heading', { name: 'Ajustes' })).toBeInTheDocument();
    expect(container.firstElementChild).toHaveAttribute('data-interactive', 'true');
    await expectNoA11yViolations(container);
  });
});

describe('Alert', () => {
  it('uses role=alert for danger and status otherwise; dismiss works', async () => {
    const onDismiss = vi.fn();
    render(<Alert tone="danger" title="Error" onDismiss={onDismiss} dismissLabel="Cerrar">Algo falló</Alert>);
    expect(screen.getByRole('alert')).toHaveTextContent('Algo falló');
    await userEvent.click(screen.getByRole('button', { name: 'Cerrar' }));
    expect(onDismiss).toHaveBeenCalled();
    render(<Alert tone="info">Nota</Alert>);
    expect(screen.getByRole('status')).toHaveTextContent('Nota');
  });
});

describe('Skeleton & Divider', () => {
  it('skeleton is aria-hidden; divider is a separator', () => {
    const { container } = render(<div><Skeleton variant="text" /><Divider /></div>);
    expect(container.querySelector('[data-slot="skeleton"]')).toHaveAttribute('aria-hidden', 'true');
    expect(screen.getByRole('separator')).toBeInTheDocument();
  });
});
```

- [ ] **Step 7: Implementar datos, superficies y feedback**

`badge.tsx`:

```tsx
import { cva, type VariantProps } from 'class-variance-authority';
import type { HTMLAttributes } from 'react';
import { cn } from '@/lib/utils/cn';

const badgeVariants = cva('inline-flex items-center gap-1.5 rounded-full font-medium whitespace-nowrap', {
  variants: {
    tone: {
      neutral: 'bg-fill-subtle text-fg-muted',
      accent: 'bg-accent-soft text-fg-link',
      success: 'bg-status-success-soft text-status-success',
      info: 'bg-status-info-soft text-status-info',
      warning: 'bg-status-warning-soft text-status-warning',
      danger: 'bg-status-danger-soft text-status-danger',
      xp: 'bg-status-xp-soft text-status-xp',
    },
    size: { sm: 'h-5 px-2 text-[11px]', md: 'h-6 px-2.5 text-xs' },
  },
  defaultVariants: { tone: 'neutral', size: 'md' },
});

export interface BadgeProps extends HTMLAttributes<HTMLSpanElement>, VariantProps<typeof badgeVariants> { dot?: boolean }

export function Badge({ tone, size, dot, className, children, ...props }: BadgeProps) {
  return (
    <span data-tone={tone ?? 'neutral'} className={cn(badgeVariants({ tone, size }), className)} {...props}>
      {dot ? <span aria-hidden data-slot="dot" className="size-1.5 rounded-full bg-current" /> : null}
      {children}
    </span>
  );
}
```

`avatar.tsx`:

```tsx
'use client';
import { useState } from 'react';
import { cn } from '@/lib/utils/cn';

export interface AvatarProps { name: string; src?: string | null; size?: 'sm' | 'md' | 'lg' | 'xl'; seed?: string; className?: string }

const SIZES = { sm: 'size-7 text-[11px]', md: 'size-[34px] text-xs', lg: 'size-10 text-sm', xl: 'size-14 text-lg' } as const;
/** Gradientes del design system (iris, citrus→coral, sky, leaf, coral, violeta, dorado, menta). */
const HUES = [
  'from-iris-300 to-iris-500', 'from-citrus-300 to-coral-500', 'from-sky-300 to-sky-500', 'from-leaf-300 to-leaf-500',
  'from-coral-300 to-coral-500', 'from-iris-400 to-iris-700', 'from-citrus-400 to-citrus-600', 'from-leaf-200 to-sky-400',
];

export function initialsOf(name: string): string {
  const parts = name.trim().split(/\s+/).filter(Boolean);
  const first = parts[0]?.[0] ?? '';
  const last = parts.length > 1 ? (parts[parts.length - 1]![0] ?? '') : (parts[0]?.[1] ?? '');
  return (first + last).toUpperCase();
}

export function hueIndex(seed: string): number {
  let h = 0;
  for (let i = 0; i < seed.length; i++) h = (h * 31 + seed.charCodeAt(i)) >>> 0;
  return h % HUES.length;
}

export function Avatar({ name, src, size = 'md', seed, className }: AvatarProps) {
  const [broken, setBroken] = useState(false);
  const hue = hueIndex(seed ?? name);
  const showImage = Boolean(src) && !broken;
  return (
    <span data-hue={hue} role="img" aria-label={name}
      className={cn('inline-flex shrink-0 select-none items-center justify-center overflow-hidden rounded-full bg-gradient-to-br font-semibold text-fg-on-brand', HUES[hue], SIZES[size], className)}>
      {showImage ? <img src={src!} alt="" className="size-full object-cover" onError={() => setBroken(true)} /> : <span aria-hidden>{initialsOf(name)}</span>}
    </span>
  );
}

export function AvatarGroup({ items, max = 4, size = 'sm', className }: { items: AvatarProps[]; max?: number; size?: AvatarProps['size']; className?: string }) {
  const shown = items.slice(0, max);
  const rest = items.length - shown.length;
  return (
    <span className={cn('inline-flex -space-x-2', className)}>
      {shown.map((a, i) => <Avatar key={`${a.name}-${i}`} {...a} size={size} className="ring-2 ring-bg-surface" />)}
      {rest > 0 ? <span className={cn('inline-flex items-center justify-center rounded-full bg-fill-subtle font-semibold text-fg-muted ring-2 ring-bg-surface', SIZES[size ?? 'sm'])}>+{rest}</span> : null}
    </span>
  );
}
```

`progress-bar.tsx`:

```tsx
import { cn } from '@/lib/utils/cn';

export interface ProgressBarProps { value: number; tone?: 'accent' | 'success' | 'xp' | 'coral' | 'info'; label?: string; showValue?: boolean; className?: string }
const TONES = { accent: 'bg-accent', success: 'bg-status-success', xp: 'bg-status-xp', coral: 'bg-coral-500', info: 'bg-status-info' } as const;
const TEXT = { accent: 'text-fg-link', success: 'text-status-success', xp: 'text-status-xp', coral: 'text-coral-600', info: 'text-status-info' } as const;

export function ProgressBar({ value, tone = 'accent', label, showValue, className }: ProgressBarProps) {
  const v = Math.max(0, Math.min(100, Math.round(value)));
  return (
    <div className={cn('flex items-center gap-3', className)}>
      <div role="progressbar" aria-label={label} aria-valuemin={0} aria-valuemax={100} aria-valuenow={v} className="h-1.5 flex-1 overflow-hidden rounded-full bg-fill-subtle-hover">
        <div className={cn('h-full rounded-full transition-[width] duration-300', TONES[tone])} style={{ width: `${v}%` }} />
      </div>
      {showValue ? <span className={cn('text-xs font-semibold tabular-nums', TEXT[tone])}>{v}%</span> : null}
    </div>
  );
}
```

`stat.tsx`:

```tsx
import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export interface StatProps { label: ReactNode; value: ReactNode; delta?: ReactNode; trend?: 'up' | 'down' | 'flat'; icon?: ReactNode; tone?: 'default' | 'accent' | 'success' | 'xp'; className?: string }
const VALUE_TONE = { default: 'text-fg-primary', accent: 'text-fg-link', success: 'text-status-success', xp: 'text-status-xp' } as const;

export function Stat({ label, value, delta, trend = 'flat', icon, tone = 'default', className }: StatProps) {
  return (
    <div className={cn('rounded-lg bg-bg-surface p-6 ring-1 ring-inset ring-border-subtle', className)}>
      <div className="flex items-center gap-2 text-xs font-medium text-fg-muted [&_svg]:size-3.5">{icon}{label}</div>
      <div className={cn('ds-numeral mt-2 text-[32px] leading-none', VALUE_TONE[tone])}>{value}</div>
      {delta ? <div data-trend={trend} className={cn('mt-2 text-xs font-semibold', trend === 'up' && 'text-status-success', trend === 'down' && 'text-status-warning', trend === 'flat' && 'text-fg-muted')}>{delta}</div> : null}
    </div>
  );
}
```

`divider.tsx`, `skeleton.tsx`, `card.tsx`:

```tsx
// divider.tsx
import { cn } from '@/lib/utils/cn';
export function Divider({ orientation = 'horizontal', className }: { orientation?: 'horizontal' | 'vertical'; className?: string }) {
  return <hr role="separator" aria-orientation={orientation} className={cn('border-0 bg-border-subtle', orientation === 'horizontal' ? 'h-px w-full' : 'h-full w-px', className)} />;
}
```

```tsx
// skeleton.tsx
import { cn } from '@/lib/utils/cn';
export function Skeleton({ variant = 'rect', className }: { variant?: 'text' | 'rect' | 'circle'; className?: string }) {
  return <div aria-hidden="true" data-slot="skeleton" className={cn('animate-pulse bg-fill-subtle motion-reduce:animate-none', variant === 'text' && 'h-4 w-full rounded-xs', variant === 'rect' && 'h-24 w-full rounded-lg', variant === 'circle' && 'size-10 rounded-full', className)} />;
}
```

```tsx
// card.tsx
import { forwardRef, type HTMLAttributes } from 'react';
import { cn } from '@/lib/utils/cn';

export interface CardProps extends HTMLAttributes<HTMLDivElement> { padding?: 'none' | 'md' | 'lg'; interactive?: boolean }

export const Card = forwardRef<HTMLDivElement, CardProps>(function Card({ className, padding = 'md', interactive = false, ...props }, ref) {
  return (
    <div ref={ref} data-interactive={interactive || undefined}
      className={cn('rounded-xl bg-bg-surface shadow-xs ring-1 ring-inset ring-border-subtle', padding === 'md' && 'p-6', padding === 'lg' && 'p-8',
        interactive && 'cursor-pointer transition-[transform,box-shadow] duration-150 hover:-translate-y-0.5 hover:shadow-lg motion-reduce:hover:translate-y-0', className)} {...props} />
  );
});

export function CardHeader({ className, ...p }: HTMLAttributes<HTMLDivElement>) { return <div className={cn('mb-4 flex flex-col gap-1', className)} {...p} />; }
export function CardTitle({ className, ...p }: HTMLAttributes<HTMLHeadingElement>) { return <h3 className={cn('text-base font-semibold tracking-tight text-fg-primary', className)} {...p} />; }
export function CardDescription({ className, ...p }: HTMLAttributes<HTMLParagraphElement>) { return <p className={cn('text-sm text-fg-muted', className)} {...p} />; }
export function CardContent({ className, ...p }: HTMLAttributes<HTMLDivElement>) { return <div className={cn('text-sm text-fg-default', className)} {...p} />; }
export function CardFooter({ className, ...p }: HTMLAttributes<HTMLDivElement>) { return <div className={cn('mt-6 flex items-center justify-end gap-2', className)} {...p} />; }
```

`alert.tsx`:

```tsx
'use client';
import { AlertTriangle, CheckCircle2, Info, X, XCircle } from 'lucide-react';
import type { HTMLAttributes, ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { IconButton } from './icon-button';

export interface AlertProps extends HTMLAttributes<HTMLDivElement> { tone?: 'info' | 'success' | 'warning' | 'danger'; title?: ReactNode; action?: ReactNode; onDismiss?: () => void; dismissLabel?: string }
const STYLE = {
  info: ['bg-status-info-soft text-status-info', Info],
  success: ['bg-status-success-soft text-status-success', CheckCircle2],
  warning: ['bg-status-warning-soft text-status-warning', AlertTriangle],
  danger: ['bg-status-danger-soft text-status-danger', XCircle],
} as const;

export function Alert({ tone = 'info', title, action, onDismiss, dismissLabel = 'Cerrar', className, children, ...props }: AlertProps) {
  const [classes, Icon] = STYLE[tone];
  return (
    <div role={tone === 'danger' ? 'alert' : 'status'} data-tone={tone} className={cn('flex items-start gap-3 rounded-lg p-4 text-sm', classes, className)} {...props}>
      <Icon className="mt-0.5 size-4 shrink-0" strokeWidth={1.75} aria-hidden />
      <div className="flex-1 text-fg-default">
        {title ? <p className="font-semibold text-fg-primary">{title}</p> : null}
        <div className={cn(title && 'mt-0.5')}>{children}</div>
        {action ? <div className="mt-3">{action}</div> : null}
      </div>
      {onDismiss ? <IconButton label={dismissLabel} variant="ghost" size="sm" onClick={onDismiss}><X className="size-4" strokeWidth={1.75} aria-hidden /></IconButton> : null}
    </div>
  );
}
```

`index.ts` final de la tarea exporta todos los módulos listados en **Files**.

Run: `pnpm test src/components/ui` → PASS. `pnpm lint && pnpm typecheck` → 0.

- [ ] **Step 8: Commit**

```bash
git add frontend
git commit -m "feat(ui): librería base del design system — botones, formularios, badges, avatares, progreso, stat, card, alert

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---
### Task 8: Frontend — librería `ui/` parte 2 (overlays, tablas, navegación, superficies compuestas, IA)

**Files:**
- Create bajo `frontend/src/components/ui/`: `dialog.tsx`, `alert-dialog.tsx`, `sheet.tsx`, `dropdown-menu.tsx`, `popover.tsx`, `tooltip.tsx`, `toast.tsx`, `command-palette.tsx`, `tabs.tsx`, `breadcrumbs.tsx`, `table.tsx`, `pagination.tsx`, `key-value.tsx`, `empty-state.tsx`, `course-card.tsx`, `widget.tsx`, `hero.tsx`, `ai-panel.tsx`
- Modify: `frontend/src/components/ui/index.ts`, `frontend/src/styles/tailwind.css` (`@import 'tw-animate-css';`), `frontend/vitest.setup.ts` (mock de `next/navigation`), `frontend/package.json` (`tw-animate-css`)
- Create: `frontend/src/components/ui/__tests__/overlays.test.tsx`, `tables.test.tsx`, `composites.test.tsx`

**Interfaces:**
- Consumes: Task 7 (`Button`, `IconButton`, `ProgressBar`, `cn`).
- Produces (exportadas desde `@/components/ui`):
  - `Dialog`, `DialogTrigger`, `DialogClose`, `DialogContent` (`title` obligatorio, `description?`, `size?: 'sm'|'md'|'lg'`, `closeLabel?`), `DialogFooter`; `overlayClassName`, `panelClassName`.
  - `AlertDialog`, `AlertDialogTrigger`, `AlertDialogContent` (`title`, `description?`, `confirmLabel`, `cancelLabel`, `onConfirm: () => void | Promise<void>`, `tone?: 'danger'|'default'`, `loading?`). El llamador controla `open` y cierra tras `onConfirm`.
  - `Sheet`, `SheetTrigger`, `SheetClose`, `SheetContent` (`side?: 'left'|'right'`, `title`, `closeLabel?`).
  - `DropdownMenu`, `DropdownMenuTrigger`, `DropdownMenuContent`, `DropdownMenuItem` (`tone?: 'default'|'danger'`), `DropdownMenuSeparator`, `DropdownMenuLabel`; `menuContentClassName`, `menuItemClassName`.
  - `Popover`, `PopoverTrigger`, `PopoverContent`; `TooltipProvider`, `Tooltip` (`content`, `side?`, children = trigger).
  - `ToastProvider` (`closeLabel?`), `useToast()` → `{ toast({ title, description?, tone?: 'success'|'info'|'danger' }) }` (auto-cierre 4 s).
  - `CommandPalette` (`open`, `onOpenChange`, `items: {id, label, hint?, href?, onSelect?, group?}[]`, `placeholder`, `emptyLabel`), `useCommandPalette()` → `{ open, setOpen }` (⌘K/Ctrl+K).
  - `Tabs`, `TabsList`, `TabsTrigger`, `TabsContent`; `Breadcrumbs` (`items: {label, href?}[]`, `ariaLabel`).
  - `Table`, `TableHeader`, `TableBody`, `TableRow` (`interactive?`, `selected?`), `TableHead`, `TableCell`, `TableEmpty` (`colSpan`).
  - `Pagination` (`page` 0-based, `size`, `total`, `onPageChange`, `labels: { previous, next, status(from,to,total) }`).
  - `KeyValue` (`items: {label, value}[]`, `columns?: 1|2`).
  - `EmptyState` (`title`, `description?`, `action?`, `illustration?: 'empty'|'search'|'success'`).
  - `CourseCard` (`title`, `meta`, `tag`, `cover: 'iris'|'sunset'|'sky'|'leaf'|'coral'`, `progress?`, `progressTone?`, `progressLabel?`, `streak?`, `href?`).
  - `Widget` (`title`, `action?`), `Hero` (`eyebrow?`, `title`, `subtitle?`, `action?`).
  - `AIPanel` (`assistantName?` def `Lumen`, `status?`, `messages: {id, role, text}[]`, `suggestions?`, `onSend(text)`, `placeholder`, `sendLabel`, `disabled?`).

- [ ] **Step 1: Dependencia de animaciones y mocks**

```bash
cd frontend && pnpm add -D tw-animate-css@1.4.0
```

(Si 1.4.0 no existe, última 1.x.) En `src/styles/tailwind.css`, tras `@import 'tailwindcss';` añadir `@import 'tw-animate-css';`.

Renombrar `vitest.setup.ts` → `vitest.setup.tsx` (actualizar `vitest.config.ts` y `tsconfig.json`) y añadir:

```tsx
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), back: vi.fn() }),
  usePathname: () => '/',
  useSearchParams: () => new URLSearchParams(),
  redirect: vi.fn(),
  notFound: vi.fn(),
}));
```

- [ ] **Step 2: Tests de overlays (fallan)**

`src/components/ui/__tests__/overlays.test.tsx`:

```tsx
import { useState } from 'react';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { AlertDialog, AlertDialogContent, AlertDialogTrigger, Button, CommandPalette, Dialog, DialogContent, DialogTrigger, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger, ToastProvider, Tooltip, TooltipProvider, useToast } from '@/components/ui';

describe('Dialog', () => {
  it('opens, moves focus inside, closes with Escape and returns focus to the trigger', async () => {
    render(<Dialog><DialogTrigger asChild><Button>Abrir</Button></DialogTrigger><DialogContent title="Nuevo usuario" description="Rellena los datos" closeLabel="Cerrar"><input aria-label="Nombre" /></DialogContent></Dialog>);
    const trigger = screen.getByRole('button', { name: 'Abrir' });
    await userEvent.click(trigger);
    const dialog = await screen.findByRole('dialog', { name: 'Nuevo usuario' });
    expect(dialog).toHaveAccessibleDescription('Rellena los datos');
    expect(dialog.contains(document.activeElement)).toBe(true);
    await userEvent.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(trigger).toHaveFocus();
  });
});

describe('AlertDialog', () => {
  it('confirms with a danger button and awaits onConfirm', async () => {
    const onConfirm = vi.fn().mockResolvedValue(undefined);
    render(<AlertDialog><AlertDialogTrigger asChild><Button>Eliminar</Button></AlertDialogTrigger><AlertDialogContent title="¿Eliminar dominio?" description="No se puede deshacer" confirmLabel="Sí, eliminar" cancelLabel="Cancelar" tone="danger" onConfirm={onConfirm} /></AlertDialog>);
    await userEvent.click(screen.getByRole('button', { name: 'Eliminar' }));
    const confirm = await screen.findByRole('button', { name: 'Sí, eliminar' });
    expect(confirm).toHaveAttribute('data-variant', 'danger');
    await userEvent.click(confirm);
    expect(onConfirm).toHaveBeenCalled();
  });
});

describe('DropdownMenu', () => {
  it('opens with keyboard and activates items', async () => {
    const onSelect = vi.fn();
    render(<DropdownMenu><DropdownMenuTrigger asChild><Button>Más</Button></DropdownMenuTrigger><DropdownMenuContent><DropdownMenuItem onSelect={onSelect}>Editar</DropdownMenuItem><DropdownMenuItem tone="danger">Eliminar</DropdownMenuItem></DropdownMenuContent></DropdownMenu>);
    screen.getByRole('button', { name: 'Más' }).focus();
    await userEvent.keyboard('{Enter}');
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Editar' }));
    expect(onSelect).toHaveBeenCalled();
  });
});

describe('Tooltip', () => {
  it('shows content on focus', async () => {
    render(<TooltipProvider><Tooltip content="Ayuda"><Button>?</Button></Tooltip></TooltipProvider>);
    await userEvent.tab();
    expect(await screen.findByRole('tooltip')).toHaveTextContent('Ayuda');
  });
});

describe('Toast', () => {
  function Demo() { const { toast } = useToast(); return <Button onClick={() => toast({ title: 'Guardado', tone: 'success' })}>Guardar</Button>; }
  it('announces a toast', async () => {
    const { container } = render(<ToastProvider><Demo /></ToastProvider>);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Guardado')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
});

describe('CommandPalette', () => {
  function Demo() {
    const [open, setOpen] = useState(true);
    return <CommandPalette open={open} onOpenChange={setOpen} placeholder="Buscar…" emptyLabel="Sin resultados" items={[{ id: 'users', label: 'Usuarios', group: 'Admin' }, { id: 'theme', label: 'Tema', group: 'Admin' }]} />;
  }
  it('filters items by label', async () => {
    render(<Demo />);
    await userEvent.type(screen.getByRole('combobox', { name: 'Buscar…' }), 'tem');
    expect(screen.getByRole('option', { name: /Tema/ })).toBeInTheDocument();
    expect(screen.queryByRole('option', { name: /Usuarios/ })).toBeNull();
  });
});
```

- [ ] **Step 3: Implementar overlays**

`dialog.tsx`:

```tsx
'use client';
import { X } from 'lucide-react';
import { Dialog as D } from 'radix-ui';
import type { ComponentProps, ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { IconButton } from './icon-button';

export const Dialog = D.Root;
export const DialogTrigger = D.Trigger;
export const DialogClose = D.Close;

export const overlayClassName = 'fixed inset-0 z-40 bg-bg-inverse/40 duration-200 data-[state=open]:animate-in data-[state=open]:fade-in-0 data-[state=closed]:animate-out data-[state=closed]:fade-out-0 motion-reduce:animate-none';
export const panelClassName = 'z-50 rounded-2xl bg-bg-elevated p-8 shadow-xl ring-1 ring-inset ring-border-subtle duration-200 focus:outline-none data-[state=open]:animate-in data-[state=open]:fade-in-0 data-[state=open]:zoom-in-95 data-[state=closed]:animate-out data-[state=closed]:fade-out-0 data-[state=closed]:zoom-out-95 motion-reduce:animate-none';
const SIZES = { sm: 'max-w-sm', md: 'max-w-lg', lg: 'max-w-2xl' } as const;

export interface DialogContentProps extends Omit<ComponentProps<typeof D.Content>, 'title'> { title: ReactNode; description?: ReactNode; size?: keyof typeof SIZES; closeLabel?: string }

export function DialogContent({ title, description, size = 'md', closeLabel = 'Cerrar', className, children, ...props }: DialogContentProps) {
  return (
    <D.Portal>
      <D.Overlay className={overlayClassName} />
      <D.Content className={cn('fixed left-1/2 top-1/2 w-[calc(100%-2rem)] -translate-x-1/2 -translate-y-1/2', panelClassName, SIZES[size], className)} {...props}>
        <div className="mb-6 flex items-start justify-between gap-4">
          <div className="grid gap-1">
            <D.Title className="text-lg font-semibold tracking-tight text-fg-primary">{title}</D.Title>
            <D.Description className={cn('text-sm text-fg-muted', !description && 'sr-only')}>{description ?? title}</D.Description>
          </div>
          <D.Close asChild><IconButton label={closeLabel} variant="ghost" size="sm"><X className="size-4" strokeWidth={1.75} aria-hidden /></IconButton></D.Close>
        </div>
        {children}
      </D.Content>
    </D.Portal>
  );
}

export function DialogFooter({ className, ...p }: ComponentProps<'div'>) { return <div className={cn('mt-8 flex flex-col-reverse gap-2 sm:flex-row sm:justify-end', className)} {...p} />; }
```

`alert-dialog.tsx`:

```tsx
'use client';
import { AlertDialog as A } from 'radix-ui';
import { useState, type ComponentProps, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { Button } from './button';
import { overlayClassName, panelClassName } from './dialog';

export const AlertDialog = A.Root;
export const AlertDialogTrigger = A.Trigger;

export interface AlertDialogContentProps extends Omit<ComponentProps<typeof A.Content>, 'title'> {
  title: ReactNode; description?: ReactNode; confirmLabel: string; cancelLabel: string;
  /** Se espera antes de cerrar. El llamador controla `open` y lo pone a false cuando `onConfirm` resuelve. */
  onConfirm: () => void | Promise<void>;
  tone?: 'danger' | 'default'; loading?: boolean;
}

export function AlertDialogContent({ title, description, confirmLabel, cancelLabel, onConfirm, tone = 'default', loading, className, ...props }: AlertDialogContentProps) {
  const [busy, setBusy] = useState(false);
  const pending = loading || busy;
  return (
    <A.Portal>
      <A.Overlay className={overlayClassName} />
      <A.Content className={cn('fixed left-1/2 top-1/2 w-[calc(100%-2rem)] max-w-md -translate-x-1/2 -translate-y-1/2', panelClassName, className)} {...props}>
        <A.Title className="text-lg font-semibold tracking-tight text-fg-primary">{title}</A.Title>
        {description ? <A.Description className="mt-2 text-sm text-fg-muted">{description}</A.Description> : null}
        <div className="mt-8 flex flex-col-reverse gap-2 sm:flex-row sm:justify-end">
          <A.Cancel asChild><Button variant="secondary" disabled={pending}>{cancelLabel}</Button></A.Cancel>
          <A.Action asChild onClick={async (e) => { e.preventDefault(); setBusy(true); try { await onConfirm(); } finally { setBusy(false); } }}>
            <Button variant={tone === 'danger' ? 'danger' : 'primary'} loading={pending}>{confirmLabel}</Button>
          </A.Action>
        </div>
      </A.Content>
    </A.Portal>
  );
}
```

`sheet.tsx`:

```tsx
'use client';
import { X } from 'lucide-react';
import { Dialog as D } from 'radix-ui';
import type { ComponentProps, ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { IconButton } from './icon-button';
import { overlayClassName } from './dialog';

export const Sheet = D.Root;
export const SheetTrigger = D.Trigger;
export const SheetClose = D.Close;

export interface SheetContentProps extends Omit<ComponentProps<typeof D.Content>, 'title'> { side?: 'left' | 'right'; title: ReactNode; closeLabel?: string }

export function SheetContent({ side = 'left', title, closeLabel = 'Cerrar', className, children, ...props }: SheetContentProps) {
  return (
    <D.Portal>
      <D.Overlay className={overlayClassName} />
      <D.Content className={cn('fixed inset-y-0 z-50 flex w-[min(20rem,calc(100%-3rem))] flex-col bg-bg-sidebar shadow-xl duration-200 focus:outline-none data-[state=open]:animate-in data-[state=closed]:animate-out motion-reduce:animate-none',
        side === 'left' ? 'left-0 data-[state=open]:slide-in-from-left data-[state=closed]:slide-out-to-left' : 'right-0 data-[state=open]:slide-in-from-right data-[state=closed]:slide-out-to-right', className)} {...props}>
        <div className="flex items-center justify-between p-4">
          <D.Title className="text-sm font-semibold text-fg-primary">{title}</D.Title>
          <D.Description className="sr-only">{title}</D.Description>
          <D.Close asChild><IconButton label={closeLabel} variant="ghost" size="sm"><X className="size-4" strokeWidth={1.75} aria-hidden /></IconButton></D.Close>
        </div>
        <div className="flex-1 overflow-y-auto">{children}</div>
      </D.Content>
    </D.Portal>
  );
}
```

`dropdown-menu.tsx`:

```tsx
'use client';
import { DropdownMenu as M } from 'radix-ui';
import type { ComponentProps } from 'react';
import { cn } from '@/lib/utils/cn';

export const DropdownMenu = M.Root;
export const DropdownMenuTrigger = M.Trigger;

export const menuContentClassName = 'z-50 min-w-48 overflow-hidden rounded-lg border border-border-subtle bg-bg-elevated p-1 shadow-lg duration-150 data-[state=open]:animate-in data-[state=open]:fade-in-0 data-[state=open]:zoom-in-95 motion-reduce:animate-none';
export const menuItemClassName = 'relative flex cursor-default select-none items-center gap-2 rounded-sm px-3 py-2 text-sm outline-none transition-colors duration-150 data-[highlighted]:bg-fill-subtle data-[disabled]:pointer-events-none data-[disabled]:opacity-50 [&_svg]:size-4';

export function DropdownMenuContent({ className, sideOffset = 6, ...p }: ComponentProps<typeof M.Content>) {
  return <M.Portal><M.Content sideOffset={sideOffset} className={cn(menuContentClassName, className)} {...p} /></M.Portal>;
}
export function DropdownMenuItem({ className, tone = 'default', ...p }: ComponentProps<typeof M.Item> & { tone?: 'default' | 'danger' }) {
  return <M.Item className={cn(menuItemClassName, tone === 'danger' ? 'text-status-danger data-[highlighted]:bg-status-danger-soft' : 'text-fg-default', className)} {...p} />;
}
export function DropdownMenuSeparator({ className, ...p }: ComponentProps<typeof M.Separator>) { return <M.Separator className={cn('my-1 h-px bg-border-subtle', className)} {...p} />; }
export function DropdownMenuLabel({ className, ...p }: ComponentProps<typeof M.Label>) { return <M.Label className={cn('ds-overline px-3 py-2', className)} {...p} />; }
```

`popover.tsx`, `tooltip.tsx`:

```tsx
// popover.tsx
'use client';
import { Popover as P } from 'radix-ui';
import type { ComponentProps } from 'react';
import { cn } from '@/lib/utils/cn';

export const Popover = P.Root;
export const PopoverTrigger = P.Trigger;
export function PopoverContent({ className, sideOffset = 6, ...p }: ComponentProps<typeof P.Content>) {
  return <P.Portal><P.Content sideOffset={sideOffset} className={cn('z-50 w-72 rounded-lg border border-border-subtle bg-bg-elevated p-4 shadow-lg outline-none duration-150 data-[state=open]:animate-in data-[state=open]:fade-in-0 motion-reduce:animate-none', className)} {...p} /></P.Portal>;
}
```

```tsx
// tooltip.tsx
'use client';
import { Tooltip as T } from 'radix-ui';
import type { ReactNode } from 'react';

export const TooltipProvider = T.Provider;

export function Tooltip({ content, children, side = 'top' }: { content: ReactNode; children: ReactNode; side?: 'top' | 'bottom' | 'left' | 'right' }) {
  return (
    <T.Root delayDuration={300}>
      <T.Trigger asChild>{children}</T.Trigger>
      <T.Portal>
        <T.Content side={side} sideOffset={6} className="z-50 rounded-sm bg-bg-inverse px-2.5 py-1.5 text-xs text-fg-on-strong shadow-md duration-150 data-[state=delayed-open]:animate-in data-[state=delayed-open]:fade-in-0 motion-reduce:animate-none">
          {content}
        </T.Content>
      </T.Portal>
    </T.Root>
  );
}
```

`toast.tsx`:

```tsx
'use client';
import { CheckCircle2, Info, X, XCircle } from 'lucide-react';
import { Toast as T } from 'radix-ui';
import { createContext, useCallback, useContext, useMemo, useState, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export interface ToastInput { title: ReactNode; description?: ReactNode; tone?: 'success' | 'info' | 'danger' }
interface ToastItem extends ToastInput { id: number }
const Ctx = createContext<{ toast: (t: ToastInput) => void } | null>(null);
const ICON = { success: CheckCircle2, info: Info, danger: XCircle } as const;
const TONE = { success: 'text-status-success', info: 'text-status-info', danger: 'text-status-danger' } as const;

export function ToastProvider({ children, closeLabel = 'Cerrar' }: { children: ReactNode; closeLabel?: string }) {
  const [items, setItems] = useState<ToastItem[]>([]);
  const toast = useCallback((t: ToastInput) => setItems((xs) => [...xs, { ...t, id: Date.now() + Math.random() }]), []);
  const value = useMemo(() => ({ toast }), [toast]);
  return (
    <Ctx.Provider value={value}>
      <T.Provider duration={4000} swipeDirection="right">
        {children}
        {items.map((t) => {
          const Icon = ICON[t.tone ?? 'info'];
          return (
            <T.Root key={t.id} onOpenChange={(open) => { if (!open) setItems((xs) => xs.filter((x) => x.id !== t.id)); }}
              className="flex items-start gap-3 rounded-lg bg-bg-elevated p-4 shadow-lg ring-1 ring-inset ring-border-subtle duration-200 data-[state=open]:animate-in data-[state=open]:slide-in-from-bottom-2 data-[state=closed]:animate-out data-[state=closed]:fade-out-0 motion-reduce:animate-none">
              <Icon className={cn('mt-0.5 size-4 shrink-0', TONE[t.tone ?? 'info'])} strokeWidth={1.75} aria-hidden />
              <div className="flex-1 text-sm">
                <T.Title className="font-medium text-fg-primary">{t.title}</T.Title>
                {t.description ? <T.Description className="mt-0.5 text-fg-muted">{t.description}</T.Description> : null}
              </div>
              <T.Close aria-label={closeLabel} className="rounded-sm p-1 text-fg-subtle hover:text-fg-primary focus-visible:focus-ring"><X className="size-4" strokeWidth={1.75} aria-hidden /></T.Close>
            </T.Root>
          );
        })}
        <T.Viewport className="fixed bottom-6 right-6 z-50 flex w-[min(22rem,calc(100%-3rem))] flex-col gap-2 outline-none" />
      </T.Provider>
    </Ctx.Provider>
  );
}

export function useToast() {
  const ctx = useContext(Ctx);
  if (!ctx) throw new Error('useToast debe usarse dentro de <ToastProvider>');
  return ctx;
}
```

`command-palette.tsx`:

```tsx
'use client';
import { Search } from 'lucide-react';
import { useRouter } from 'next/navigation';
import { Dialog as D } from 'radix-ui';
import { useEffect, useId, useMemo, useState, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { overlayClassName } from './dialog';

export interface CommandItem { id: string; label: string; hint?: ReactNode; href?: string; onSelect?: () => void; group?: string }
export interface CommandPaletteProps { open: boolean; onOpenChange: (open: boolean) => void; items: CommandItem[]; placeholder: string; emptyLabel: string }

/** ⌘K / Ctrl+K alterna la paleta. */
export function useCommandPalette() {
  const [open, setOpen] = useState(false);
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') { e.preventDefault(); setOpen((o) => !o); } };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);
  return { open, setOpen };
}

export function CommandPalette({ open, onOpenChange, items, placeholder, emptyLabel }: CommandPaletteProps) {
  const [query, setQuery] = useState('');
  const [active, setActive] = useState(0);
  const listId = useId();
  const router = useRouter();
  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    return q ? items.filter((i) => i.label.toLowerCase().includes(q)) : items;
  }, [items, query]);
  useEffect(() => { setActive(0); }, [query, open]);

  const run = (item: CommandItem) => { onOpenChange(false); setQuery(''); item.onSelect?.(); if (item.href) router.push(item.href); };

  return (
    <D.Root open={open} onOpenChange={onOpenChange}>
      <D.Portal>
        <D.Overlay className={overlayClassName} />
        <D.Content aria-describedby={undefined} className="fixed left-1/2 top-[15vh] z-50 w-[calc(100%-2rem)] max-w-xl -translate-x-1/2 overflow-hidden rounded-2xl bg-bg-elevated shadow-xl ring-1 ring-inset ring-border-subtle focus:outline-none">
          <D.Title className="sr-only">{placeholder}</D.Title>
          <div className="flex items-center gap-3 border-b border-border-subtle px-4">
            <Search className="size-4 text-fg-subtle" strokeWidth={1.75} aria-hidden />
            <input role="combobox" aria-expanded aria-controls={listId} aria-activedescendant={filtered[active] ? `${listId}-${filtered[active].id}` : undefined} aria-label={placeholder} aria-autocomplete="list"
              autoFocus value={query} onChange={(e) => setQuery(e.target.value)} placeholder={placeholder}
              onKeyDown={(e) => {
                if (e.key === 'ArrowDown') { e.preventDefault(); setActive((a) => Math.min(a + 1, filtered.length - 1)); }
                if (e.key === 'ArrowUp') { e.preventDefault(); setActive((a) => Math.max(a - 1, 0)); }
                if (e.key === 'Enter' && filtered[active]) { e.preventDefault(); run(filtered[active]); }
              }}
              className="h-12 flex-1 bg-transparent text-sm text-fg-primary outline-none placeholder:text-fg-subtle" />
            <kbd className="rounded-xs bg-fill-subtle px-1.5 py-0.5 font-mono text-[11px] text-fg-subtle">esc</kbd>
          </div>
          <ul id={listId} role="listbox" className="max-h-80 overflow-y-auto p-2">
            {filtered.length === 0 ? <li className="px-3 py-6 text-center text-sm text-fg-muted">{emptyLabel}</li> : null}
            {filtered.map((item, i) => (
              <li key={item.id} id={`${listId}-${item.id}`} role="option" aria-selected={i === active} onMouseEnter={() => setActive(i)} onClick={() => run(item)}
                className={cn('flex cursor-pointer items-center justify-between rounded-sm px-3 py-2 text-sm text-fg-default', i === active && 'bg-fill-subtle')}>
                <span className="flex items-center gap-2">{item.group ? <span className="text-xs text-fg-subtle">{item.group} ·</span> : null}{item.label}</span>
                {item.hint ? <span className="text-xs text-fg-subtle">{item.hint}</span> : null}
              </li>
            ))}
          </ul>
        </D.Content>
      </D.Portal>
    </D.Root>
  );
}
```

Añadir a `index.ts` todos los módulos de este paso. Run: `pnpm test src/components/ui/__tests__/overlays.test.tsx` → PASS.

- [ ] **Step 4: Tests de tablas y navegación (fallan)**

`src/components/ui/__tests__/tables.test.tsx`:

```tsx
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { Breadcrumbs, KeyValue, Pagination, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow, Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui';

describe('Table', () => {
  it('renders header, rows and empty state', async () => {
    const { container, rerender } = render(
      <Table><TableHeader><TableRow><TableHead>Nombre</TableHead><TableHead>Estado</TableHead></TableRow></TableHeader>
        <TableBody><TableRow interactive><TableCell>Ana</TableCell><TableCell>Activa</TableCell></TableRow></TableBody></Table>,
    );
    expect(screen.getByRole('columnheader', { name: 'Nombre' })).toBeInTheDocument();
    expect(screen.getByRole('row', { name: /Ana/ })).toHaveAttribute('data-interactive', 'true');
    await expectNoA11yViolations(container);
    rerender(<Table><TableBody><TableEmpty colSpan={2}>Sin usuarios</TableEmpty></TableBody></Table>);
    expect(screen.getByText('Sin usuarios')).toBeInTheDocument();
  });
});

describe('Pagination', () => {
  const labels = { previous: 'Anterior', next: 'Siguiente', status: (f: number, t: number, n: number) => `${f}–${t} de ${n}` };
  it('reports range and navigates', async () => {
    const onPageChange = vi.fn();
    render(<Pagination page={1} size={50} total={120} onPageChange={onPageChange} labels={labels} />);
    expect(screen.getByText('51–100 de 120')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Siguiente' }));
    expect(onPageChange).toHaveBeenCalledWith(2);
    await userEvent.click(screen.getByRole('button', { name: 'Anterior' }));
    expect(onPageChange).toHaveBeenCalledWith(0);
  });
  it('disables next on the last page', () => {
    render(<Pagination page={2} size={50} total={120} onPageChange={vi.fn()} labels={labels} />);
    expect(screen.getByRole('button', { name: 'Siguiente' })).toBeDisabled();
  });
});

describe('Tabs & Breadcrumbs & KeyValue', () => {
  it('tabs switch with arrow keys', async () => {
    render(<Tabs defaultValue="a"><TabsList aria-label="Secciones"><TabsTrigger value="a">Catálogo</TabsTrigger><TabsTrigger value="b">Tokens</TabsTrigger></TabsList><TabsContent value="a">A</TabsContent><TabsContent value="b">B</TabsContent></Tabs>);
    screen.getByRole('tab', { name: 'Catálogo' }).focus();
    await userEvent.keyboard('{ArrowRight}');
    expect(screen.getByRole('tab', { name: 'Tokens' })).toHaveAttribute('aria-selected', 'true');
  });
  it('breadcrumbs mark the current page', () => {
    render(<Breadcrumbs ariaLabel="Ruta" items={[{ label: 'Admin', href: '/admin' }, { label: 'Usuarios' }]} />);
    expect(screen.getByRole('navigation', { name: 'Ruta' })).toBeInTheDocument();
    expect(screen.getByText('Usuarios')).toHaveAttribute('aria-current', 'page');
  });
  it('key-value renders a description list', () => {
    render(<KeyValue items={[{ label: 'Slug', value: 'demo' }]} />);
    expect(screen.getByRole('term')).toHaveTextContent('Slug');
    expect(screen.getByRole('definition')).toHaveTextContent('demo');
  });
});
```

- [ ] **Step 5: Implementar tablas y navegación**

`table.tsx`:

```tsx
import type { HTMLAttributes, ReactNode, TdHTMLAttributes, ThHTMLAttributes } from 'react';
import { cn } from '@/lib/utils/cn';

export function Table({ className, ...p }: HTMLAttributes<HTMLTableElement>) {
  return <div className="w-full overflow-x-auto rounded-xl ring-1 ring-inset ring-border-subtle"><table className={cn('w-full border-collapse text-sm', className)} {...p} /></div>;
}
export function TableHeader({ className, ...p }: HTMLAttributes<HTMLTableSectionElement>) { return <thead className={cn('sticky top-0 bg-bg-sunken', className)} {...p} />; }
export function TableBody({ className, ...p }: HTMLAttributes<HTMLTableSectionElement>) { return <tbody className={cn('divide-y divide-border-subtle bg-bg-surface', className)} {...p} />; }
export function TableRow({ className, interactive, selected, ...p }: HTMLAttributes<HTMLTableRowElement> & { interactive?: boolean; selected?: boolean }) {
  return <tr data-interactive={interactive || undefined} aria-selected={selected} className={cn(interactive && 'cursor-pointer transition-colors duration-150 hover:bg-fill-subtle', selected && 'bg-accent-soft', className)} {...p} />;
}
export function TableHead({ className, ...p }: ThHTMLAttributes<HTMLTableCellElement>) { return <th scope="col" className={cn('ds-overline px-4 py-3 text-left', className)} {...p} />; }
export function TableCell({ className, ...p }: TdHTMLAttributes<HTMLTableCellElement>) { return <td className={cn('px-4 py-3 align-middle text-fg-default', className)} {...p} />; }
export function TableEmpty({ colSpan, children }: { colSpan: number; children: ReactNode }) {
  return <tr><td colSpan={colSpan} className="px-4 py-12 text-center text-sm text-fg-muted">{children}</td></tr>;
}
```

`pagination.tsx`:

```tsx
'use client';
import { ChevronLeft, ChevronRight } from 'lucide-react';
import { Button } from './button';

export interface PaginationProps { page: number; size: number; total: number; onPageChange: (page: number) => void; labels: { previous: string; next: string; status: (from: number, to: number, total: number) => string } }

export function Pagination({ page, size, total, onPageChange, labels }: PaginationProps) {
  const from = total === 0 ? 0 : page * size + 1;
  const to = Math.min(total, (page + 1) * size);
  const last = Math.max(0, Math.ceil(total / size) - 1);
  return (
    <nav className="flex items-center justify-between gap-4 py-2" aria-label={labels.status(from, to, total)}>
      <p className="text-xs tabular-nums text-fg-muted">{labels.status(from, to, total)}</p>
      <div className="flex gap-2">
        <Button variant="secondary" size="sm" disabled={page <= 0} onClick={() => onPageChange(page - 1)} leading={<ChevronLeft className="size-4" strokeWidth={1.75} aria-hidden />}>{labels.previous}</Button>
        <Button variant="secondary" size="sm" disabled={page >= last} onClick={() => onPageChange(page + 1)} trailing={<ChevronRight className="size-4" strokeWidth={1.75} aria-hidden />}>{labels.next}</Button>
      </div>
    </nav>
  );
}
```

`tabs.tsx`, `breadcrumbs.tsx`, `key-value.tsx`:

```tsx
// tabs.tsx
'use client';
import { Tabs as T } from 'radix-ui';
import type { ComponentProps } from 'react';
import { cn } from '@/lib/utils/cn';

export const Tabs = T.Root;
export function TabsList({ className, ...p }: ComponentProps<typeof T.List>) { return <T.List className={cn('inline-flex h-10 items-center gap-1 rounded-md bg-fill-subtle p-1', className)} {...p} />; }
export function TabsTrigger({ className, ...p }: ComponentProps<typeof T.Trigger>) {
  return <T.Trigger className={cn('inline-flex h-8 items-center rounded-sm px-3 text-sm font-medium text-fg-muted transition-colors duration-150 focus-visible:focus-ring data-[state=active]:bg-bg-surface data-[state=active]:text-fg-primary data-[state=active]:shadow-xs', className)} {...p} />;
}
export function TabsContent({ className, ...p }: ComponentProps<typeof T.Content>) { return <T.Content className={cn('mt-4 focus-visible:focus-ring', className)} {...p} />; }
```

```tsx
// breadcrumbs.tsx
import { ChevronRight } from 'lucide-react';
import NextLink from 'next/link';
import { Fragment } from 'react';

export function Breadcrumbs({ items, ariaLabel }: { items: { label: string; href?: string }[]; ariaLabel: string }) {
  return (
    <nav aria-label={ariaLabel}>
      <ol className="flex flex-wrap items-center gap-1 text-sm text-fg-muted">
        {items.map((item, i) => {
          const last = i === items.length - 1;
          return (
            <Fragment key={`${item.label}-${i}`}>
              <li>{item.href && !last ? <NextLink href={item.href} className="rounded-sm hover:text-fg-primary focus-visible:focus-ring">{item.label}</NextLink> : <span aria-current={last ? 'page' : undefined} className={last ? 'font-medium text-fg-primary' : undefined}>{item.label}</span>}</li>
              {!last ? <li aria-hidden><ChevronRight className="size-3.5" strokeWidth={1.75} /></li> : null}
            </Fragment>
          );
        })}
      </ol>
    </nav>
  );
}
```

```tsx
// key-value.tsx
import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export function KeyValue({ items, columns = 1, className }: { items: { label: ReactNode; value: ReactNode }[]; columns?: 1 | 2; className?: string }) {
  return (
    <dl className={cn('grid gap-x-8 gap-y-4', columns === 2 && 'sm:grid-cols-2', className)}>
      {items.map((it, i) => (
        <div key={i} className="grid gap-1">
          <dt className="text-xs font-medium text-fg-muted">{it.label}</dt>
          <dd className="text-sm text-fg-primary">{it.value}</dd>
        </div>
      ))}
    </dl>
  );
}
```

Run: `pnpm test src/components/ui/__tests__/tables.test.tsx` → PASS.

- [ ] **Step 6: Tests de compuestos e IA (fallan)**

`src/components/ui/__tests__/composites.test.tsx`:

```tsx
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { AIPanel, Button, CourseCard, EmptyState, Hero, Widget } from '@/components/ui';

describe('EmptyState', () => {
  it('renders title, description and action', async () => {
    const { container } = render(<EmptyState title="Aún no hay dominios" description="Añade tu dominio propio." action={<Button>Añadir dominio</Button>} />);
    expect(screen.getByRole('heading', { name: 'Aún no hay dominios' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
});

describe('CourseCard', () => {
  it('shows tag, progress and streak', async () => {
    const { container } = render(<CourseCard title="Cálculo" meta="24 lecciones" tag="Matemáticas" cover="iris" progress={62} progressTone="success" streak="🔥 7 días" progressLabel="Progreso" />);
    expect(screen.getByText('Matemáticas')).toBeInTheDocument();
    expect(screen.getByRole('progressbar')).toHaveAttribute('aria-valuenow', '62');
    expect(screen.getByText('🔥 7 días')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
});

describe('Hero & Widget', () => {
  it('render structure', () => {
    render(<div><Hero eyebrow="Martes" title="Hola, Sofía" subtitle="Te quedan 38 XP" action={<Button>Continuar</Button>} /><Widget title="Actividad" action={<a href="/x">Ver</a>}>Lista</Widget></div>);
    expect(screen.getByRole('heading', { level: 1, name: 'Hola, Sofía' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { level: 2, name: 'Actividad' })).toBeInTheDocument();
  });
});

describe('AIPanel', () => {
  it('sends typed text with Enter and suggestions on click', async () => {
    const onSend = vi.fn();
    const { container } = render(<AIPanel status="en línea" messages={[{ id: '1', role: 'user', text: 'Hola' }, { id: '2', role: 'assistant', text: 'Hola, ¿en qué te ayudo?' }]} suggestions={['Ponme un ejemplo']} onSend={onSend} placeholder="Pregunta a Lumen…" sendLabel="Enviar" />);
    await userEvent.type(screen.getByRole('textbox', { name: 'Pregunta a Lumen…' }), 'Explica límites{Enter}');
    expect(onSend).toHaveBeenCalledWith('Explica límites');
    await userEvent.click(screen.getByRole('button', { name: 'Ponme un ejemplo' }));
    expect(onSend).toHaveBeenCalledWith('Ponme un ejemplo');
    expect(screen.getByRole('log')).toHaveTextContent('Hola, ¿en qué te ayudo?');
    await expectNoA11yViolations(container);
  });
});
```

- [ ] **Step 7: Implementar compuestos e IA**

`empty-state.tsx`:

```tsx
import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

const ART = {
  empty: <svg viewBox="0 0 120 80" className="h-20 w-30" aria-hidden><rect x="14" y="18" width="92" height="52" rx="12" className="fill-fill-subtle" /><rect x="26" y="30" width="44" height="6" rx="3" className="fill-border-default" /><rect x="26" y="44" width="68" height="6" rx="3" className="fill-border-subtle" /><circle cx="94" cy="26" r="10" className="fill-accent-soft" /></svg>,
  search: <svg viewBox="0 0 120 80" className="h-20 w-30" aria-hidden><circle cx="52" cy="38" r="22" className="fill-fill-subtle stroke-border-default" strokeWidth="3" /><path d="M68 54l20 18" className="stroke-border-default" strokeWidth="6" strokeLinecap="round" /><circle cx="52" cy="38" r="8" className="fill-accent-soft" /></svg>,
  success: <svg viewBox="0 0 120 80" className="h-20 w-30" aria-hidden><circle cx="60" cy="40" r="28" className="fill-status-success-soft" /><path d="M46 41l9 9 19-20" className="stroke-status-success" strokeWidth="5" strokeLinecap="round" strokeLinejoin="round" fill="none" /></svg>,
} as const;

export function EmptyState({ title, description, action, illustration = 'empty', className }: { title: ReactNode; description?: ReactNode; action?: ReactNode; illustration?: keyof typeof ART; className?: string }) {
  return (
    <div className={cn('flex flex-col items-center justify-center gap-3 rounded-xl border border-dashed border-border-default bg-bg-surface px-6 py-12 text-center', className)}>
      {ART[illustration]}
      <h3 className="text-base font-semibold text-fg-primary">{title}</h3>
      {description ? <p className="max-w-sm text-sm text-fg-muted">{description}</p> : null}
      {action ? <div className="mt-2">{action}</div> : null}
    </div>
  );
}
```

`course-card.tsx`:

```tsx
import NextLink from 'next/link';
import { cn } from '@/lib/utils/cn';
import { ProgressBar, type ProgressBarProps } from './progress-bar';

const COVERS = { iris: 'from-iris-300 to-iris-500', sunset: 'from-citrus-300 to-coral-500', sky: 'from-sky-300 to-sky-500', leaf: 'from-leaf-300 to-leaf-500', coral: 'from-coral-300 to-coral-500' } as const;
const TAG_TONE = { iris: 'text-iris-700', sunset: 'text-coral-600', sky: 'text-sky-700', leaf: 'text-leaf-700', coral: 'text-coral-600' } as const;

export interface CourseCardProps { title: string; meta: string; tag: string; cover: keyof typeof COVERS; progress?: number; progressTone?: ProgressBarProps['tone']; progressLabel?: string; streak?: string; href?: string; className?: string }

export function CourseCard({ title, meta, tag, cover, progress, progressTone = 'accent', progressLabel, streak, href, className }: CourseCardProps) {
  const body = (
    <>
      <div className={cn('relative h-20 bg-gradient-to-br', COVERS[cover])}>
        <span className={cn('absolute left-3 top-3 rounded-full bg-white/95 px-2 py-0.5 text-[11px] font-semibold uppercase tracking-wide', TAG_TONE[cover])}>{tag}</span>
        {streak ? <span className="absolute right-3 top-3 rounded-full bg-bg-inverse/60 px-2 py-0.5 text-[11px] font-semibold text-fg-on-strong">{streak}</span> : null}
      </div>
      <div className="p-4">
        <h3 className="text-sm font-semibold tracking-tight text-fg-primary">{title}</h3>
        <p className="mt-0.5 text-xs text-fg-muted">{meta}</p>
        {typeof progress === 'number' ? <ProgressBar className="mt-4" value={progress} tone={progressTone} label={progressLabel ?? title} showValue /> : null}
      </div>
    </>
  );
  const classes = cn('block overflow-hidden rounded-xl bg-bg-surface shadow-xs ring-1 ring-inset ring-border-subtle transition-[transform,box-shadow] duration-150 hover:-translate-y-0.5 hover:shadow-lg focus-visible:focus-ring motion-reduce:hover:translate-y-0', className);
  return href ? <NextLink href={href} className={classes}>{body}</NextLink> : <article className={classes}>{body}</article>;
}
```

`widget.tsx`, `hero.tsx`:

```tsx
// widget.tsx
import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
export function Widget({ title, action, children, className }: { title: ReactNode; action?: ReactNode; children: ReactNode; className?: string }) {
  return (
    <section className={cn('rounded-xl bg-bg-surface p-5 ring-1 ring-inset ring-border-subtle', className)}>
      <header className="mb-4 flex items-center justify-between gap-4"><h2 className="text-sm font-semibold text-fg-primary">{title}</h2>{action}</header>
      {children}
    </section>
  );
}
```

```tsx
// hero.tsx
import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
export function Hero({ eyebrow, title, subtitle, action, className }: { eyebrow?: ReactNode; title: ReactNode; subtitle?: ReactNode; action?: ReactNode; className?: string }) {
  return (
    <div className={cn('flex flex-col gap-6 sm:flex-row sm:items-center sm:justify-between', className)}>
      <div>
        {eyebrow ? <div className="mb-2 inline-flex items-center gap-2 rounded-full bg-accent-soft px-3 py-1 text-xs font-medium text-fg-link"><span aria-hidden className="size-1.5 rounded-full bg-accent" />{eyebrow}</div> : null}
        <h1 className="text-[32px] font-semibold leading-tight tracking-tighter text-fg-primary">{title}</h1>
        {subtitle ? <p className="mt-1 text-sm text-fg-muted">{subtitle}</p> : null}
      </div>
      {action}
    </div>
  );
}
```

`ai-panel.tsx`:

```tsx
'use client';
import { Send, Sparkles } from 'lucide-react';
import { useState, type FormEvent } from 'react';
import { cn } from '@/lib/utils/cn';

export interface AIMessage { id: string; role: 'user' | 'assistant'; text: string }
export interface AIPanelProps { assistantName?: string; status?: string; messages: AIMessage[]; suggestions?: string[]; onSend: (text: string) => void; placeholder: string; sendLabel: string; disabled?: boolean; className?: string }

/** Superficie de IA del design system (presentacional; el backend de IA llega en otra fase). */
export function AIPanel({ assistantName = 'Lumen', status, messages, suggestions = [], onSend, placeholder, sendLabel, disabled, className }: AIPanelProps) {
  const [input, setInput] = useState('');
  const send = (text: string) => { const t = text.trim(); if (!t || disabled) return; onSend(t); setInput(''); };
  const submit = (e: FormEvent) => { e.preventDefault(); send(input); };
  return (
    <section className={cn('rounded-xl bg-gradient-to-b from-bg-surface to-accent-soft/40 p-4 ring-1 ring-inset ring-accent-soft', className)} aria-label={assistantName}>
      <header className="flex items-center gap-3">
        <span className="flex size-8 items-center justify-center rounded-md bg-gradient-to-br from-iris-300 to-iris-500 text-fg-on-brand"><Sparkles className="size-4" strokeWidth={1.75} aria-hidden /></span>
        <div className="flex-1">
          <p className="text-sm font-semibold text-fg-primary">{assistantName}</p>
          {status ? <p className="flex items-center gap-1.5 text-[11px] text-status-success"><span aria-hidden className="size-1.5 rounded-full bg-status-success" />{status}</p> : null}
        </div>
      </header>
      <div role="log" aria-live="polite" className="mt-4 flex flex-col gap-2">
        {messages.map((m) => (
          <p key={m.id} className={cn('max-w-[90%] rounded-lg px-3 py-2 text-sm leading-snug', m.role === 'user' ? 'self-end rounded-br-xs bg-accent text-fg-on-brand' : 'self-start rounded-bl-xs bg-bg-surface text-fg-default ring-1 ring-inset ring-border-subtle')}>{m.text}</p>
        ))}
      </div>
      {suggestions.length ? (
        <div className="mt-3 flex flex-wrap gap-1.5">
          {suggestions.map((s) => <button key={s} type="button" disabled={disabled} onClick={() => send(s)} className="rounded-full border border-accent-soft bg-bg-surface px-3 py-1 text-xs font-medium text-fg-link transition-colors duration-150 hover:bg-accent-soft focus-visible:focus-ring disabled:opacity-50">{s}</button>)}
        </div>
      ) : null}
      <form onSubmit={submit} className="mt-4 flex items-center gap-2 rounded-lg border border-border-subtle bg-bg-surface px-3 py-2">
        <input aria-label={placeholder} value={input} onChange={(e) => setInput(e.target.value)} placeholder={placeholder} disabled={disabled} className="flex-1 bg-transparent text-sm text-fg-default outline-none placeholder:text-fg-subtle" />
        <button type="submit" aria-label={sendLabel} disabled={disabled} className="flex size-8 items-center justify-center rounded-sm bg-accent text-fg-on-brand hover:bg-accent-hover focus-visible:focus-ring disabled:opacity-50"><Send className="size-3.5" strokeWidth={1.75} aria-hidden /></button>
      </form>
    </section>
  );
}
```

Añadir todo a `index.ts`. Run: `pnpm test src/components/ui` → PASS. `pnpm lint && pnpm typecheck && pnpm build` → 0.

- [ ] **Step 8: Commit**

```bash
git add frontend
git commit -m "feat(ui): overlays, toasts, paleta de comandos, tablas, paginación, tabs, breadcrumbs, empty state, course card y panel de IA

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---
### Task 9: Frontend — i18n (next-intl), `AppShell`/navegación, `Brand`, fuentes alternativas y galería `/design`

**Files:**
- Rewrite: `frontend/src/i18n/request.ts`; Create: `frontend/src/lib/i18n/locale.ts`, `frontend/src/lib/i18n/locale.test.ts`, `frontend/messages/es.json`, `frontend/messages/en.json`, `frontend/src/lib/i18n/messages.test.ts`
- Modify: `frontend/src/lib/fonts.ts` (fuentes alternativas), `frontend/src/app/layout.tsx` (providers, locale), `frontend/src/test/render.tsx` (`NextIntlClientProvider` + QueryClient + Toast/Tooltip)
- Create bajo `frontend/src/components/app/`: `app-shell.tsx`, `sidebar.tsx`, `nav-item.tsx`, `top-bar.tsx`, `user-menu.tsx`, `locale-switcher.tsx`, `brand.tsx`, `page-header.tsx`, `auth-layout.tsx`, `right-rail.tsx`, `providers.tsx`, `nav-config.ts`
- Create: `frontend/src/components/app/__tests__/app-shell.test.tsx`
- Create: `frontend/src/design/registry.tsx`, `frontend/src/design/registry.test.tsx`, `frontend/src/design/gallery.tsx`, `frontend/src/design/preview-bridge.tsx`, `frontend/src/app/(tenant)/(app)/design/page.tsx`, `frontend/src/app/(platform)/console/design/page.tsx`
- Create: `frontend/src/app/bff/locale/route.ts`

**Interfaces:**
- Consumes: Tasks 3–8.
- Produces:
  - `resolveLocale({ cookie, userLocale, tenantDefault, supported }): 'es'|'en'`, `isLocale`, `SUPPORTED_LOCALES`. `POST /bff/locale {locale}` → cookie `av_locale` (1 año) → `204`.
  - Mensajes: namespaces `common`, `nav`, `home`, `auth`, `register`, `platform`, `admin.settings|domains|users|roles|theme`, `profile`, `errors`, `design`. Test de paridad de claves es/en y de frases prohibidas.
  - `AppShell` props: `nav: NavSection[]`, `user: { name, email, avatarUrl? }`, `brand: { name, logoUrl? }`, `navStyle: 'sidebar'|'topbar'`, `currentPath`, `rail?`, `commands?`, `onLogout?`, `profileHref?: string | null`, `supportedLocales?`, children.
  - `NavSection = { label?, items: NavItemDef[] }`, `NavItemDef = { href, label, icon: LucideIcon, pill?, dot?, exact? }`, `isActive(href, currentPath, exact?)`.
  - `Brand` (`name`, `logoUrl?`, `size?`, `href?`), `PageHeader` (`title`, `description?`, `actions?`, `breadcrumbs?`), `AuthLayout` (`brand`, `title`, `subtitle?`, `footer?`), `RightRail`, `UserMenu`, `LocaleSwitcher` (`supported?`, `onChange?`), `TopBar`, `Sidebar`.
  - `Providers` (cliente): `NextIntlClientProvider` + `QueryClientProvider` + `TooltipProvider` + `ToastProvider`.
  - `/design` (tenant) y `/console/design` (plataforma) con `?preview=1` → `postMessage({ type: 'theme-preview', tokens })` desde `window.parent` del mismo origen.
  - `fontClassNames` con todas las fuentes de la lista cerrada (`--font-inter`, `--font-source-sans`, `--font-merriweather`, `--font-ibm-plex-sans`, `--font-nunito`).

- [ ] **Step 1: Locale: test, implementación, request config, endpoint**

`src/lib/i18n/locale.test.ts`:

```ts
import { resolveLocale } from './locale';

describe('resolveLocale', () => {
  it('prefers cookie, then user, then tenant default, then es', () => {
    expect(resolveLocale({ cookie: 'en', userLocale: 'es', tenantDefault: 'es', supported: ['es', 'en'] })).toBe('en');
    expect(resolveLocale({ cookie: null, userLocale: 'en', tenantDefault: 'es', supported: ['es', 'en'] })).toBe('en');
    expect(resolveLocale({ cookie: null, userLocale: null, tenantDefault: 'en', supported: ['es', 'en'] })).toBe('en');
    expect(resolveLocale({ cookie: null, userLocale: null, tenantDefault: null, supported: ['es', 'en'] })).toBe('es');
  });
  it('ignores unsupported values', () => {
    expect(resolveLocale({ cookie: 'fr', userLocale: 'de', tenantDefault: 'en', supported: ['es', 'en'] })).toBe('en');
    expect(resolveLocale({ cookie: 'en', userLocale: null, tenantDefault: 'es', supported: ['es'] })).toBe('es');
  });
});
```

`src/lib/i18n/locale.ts`:

```ts
export const SUPPORTED_LOCALES = ['es', 'en'] as const;
export type Locale = (typeof SUPPORTED_LOCALES)[number];

export function isLocale(v: unknown): v is Locale {
  return typeof v === 'string' && (SUPPORTED_LOCALES as readonly string[]).includes(v);
}

export function resolveLocale(input: { cookie: string | null | undefined; userLocale: string | null | undefined; tenantDefault: string | null | undefined; supported: readonly string[] }): Locale {
  const allowed = SUPPORTED_LOCALES.filter((l) => input.supported.includes(l));
  for (const candidate of [input.cookie, input.userLocale, input.tenantDefault]) {
    if (isLocale(candidate) && allowed.includes(candidate)) return candidate;
  }
  return allowed[0] ?? 'es';
}
```

`src/i18n/request.ts`:

```ts
import { cookies, headers } from 'next/headers';
import { getRequestConfig } from 'next-intl/server';
import { COOKIE } from '@/lib/auth/cookies';
import { resolveLocale, SUPPORTED_LOCALES } from '@/lib/i18n/locale';
import { getTenant } from '@/lib/tenant/server';

export default getRequestConfig(async () => {
  const store = await cookies();
  const h = await headers();
  const kind = h.get('x-tenant-kind');
  const host = h.get('x-tenant-host') ?? '';
  let tenantDefault: string | null = null;
  let supported: readonly string[] = SUPPORTED_LOCALES;
  if (kind === 'tenant' && host) {
    const tenant = await getTenant(host).catch(() => null);
    if (tenant) { tenantDefault = tenant.defaultLocale; supported = tenant.supportedLocales; }
  }
  const locale = resolveLocale({ cookie: store.get(COOKIE.locale)?.value, userLocale: null, tenantDefault, supported });
  return { locale, messages: (await import(`../../messages/${locale}.json`)).default };
});
```

(La preferencia `me.locale` se sincroniza a la cookie en `(app)/layout.tsx`, Task 10.)

`src/app/bff/locale/route.ts`:

```ts
import { env } from '@/lib/env';
import { COOKIE, ONE_YEAR, cookieOptions } from '@/lib/auth/cookies';
import { applyCookies } from '@/lib/auth/session';
import { isLocale } from '@/lib/i18n/locale';
import { assertSameOrigin } from '@/lib/security/csrf';

export const dynamic = 'force-dynamic';

export async function POST(req: Request): Promise<Response> {
  const csrf = assertSameOrigin(req);
  if (csrf) return csrf;
  const body = (await req.json().catch(() => null)) as { locale?: unknown } | null;
  if (!body || !isLocale(body.locale)) return new Response(null, { status: 400 });
  return applyCookies(new Response(null, { status: 204 }), [cookieOptions(COOKIE.locale, body.locale, ONE_YEAR, env().COOKIE_SECURE)]);
}
```

Run: `pnpm test src/lib/i18n/locale.test.ts` → PASS.

- [ ] **Step 2: Mensajes es/en y test de paridad**

`src/lib/i18n/messages.test.ts`:

```ts
import es from '../../../messages/es.json';
import en from '../../../messages/en.json';

const flatten = (o: Record<string, unknown>, prefix = ''): string[] =>
  Object.entries(o).flatMap(([k, v]) => (v && typeof v === 'object' ? flatten(v as Record<string, unknown>, `${prefix}${k}.`) : [`${prefix}${k}`]));

describe('messages', () => {
  it('es and en have exactly the same keys', () => {
    expect(flatten(en).sort()).toEqual(flatten(es).sort());
  });
  it('contain no forbidden marketing phrases', () => {
    const all = (JSON.stringify(es) + JSON.stringify(en)).toLowerCase();
    for (const bad of ['empoder', 'desbloque', 'clase mundial', 'viaje de aprendizaje', 'empower', 'unlock', 'world-class', 'learning journey']) {
      expect(all).not.toContain(bad);
    }
  });
});
```

`messages/es.json` (completo; `en.json` = mismas claves traducidas al inglés en sentence case por el implementador):

```json
{
  "common": {
    "appName": "Aulas Virtuales",
    "save": "Guardar", "cancel": "Cancelar", "close": "Cerrar", "delete": "Eliminar", "edit": "Editar", "create": "Crear", "back": "Volver",
    "continue": "Continuar", "retry": "Reintentar", "search": "Buscar", "loading": "Cargando…", "actions": "Acciones", "yes": "Sí", "no": "No",
    "optional": "opcional", "required": "obligatorio", "copy": "Copiar", "copied": "Copiado", "reset": "Restablecer", "none": "Ninguno",
    "previous": "Anterior", "next": "Siguiente", "paginationStatus": "{from}–{to} de {total}",
    "showPassword": "Mostrar contraseña", "hidePassword": "Ocultar contraseña", "openMenu": "Abrir menú", "closeMenu": "Cerrar menú",
    "commandPlaceholder": "Buscar páginas y acciones…", "commandEmpty": "Sin resultados", "skipToContent": "Saltar al contenido"
  },
  "nav": {
    "workspace": "Espacio", "home": "Inicio", "profile": "Mi perfil", "admin": "Administración", "settings": "Ajustes", "domains": "Dominios",
    "users": "Usuarios", "roles": "Roles", "theme": "Tema", "design": "Componentes", "logout": "Cerrar sesión",
    "platform": "Plataforma", "tenants": "Instituciones", "themes": "Temas", "language": "Idioma"
  },
  "home": {
    "greeting": "Hola, {name}", "subtitle": "Esto es lo que puedes hacer hoy.", "quickActions": "Accesos rápidos",
    "firstSteps": "Primeros pasos", "firstStepsDescription": "Configura tu institución para que tu equipo pueda entrar.",
    "stepDomain": "Verifica tu dominio propio", "stepUsers": "Invita a tu primer usuario", "stepTheme": "Elige y personaliza el tema",
    "aiTeaser": "Lumen, tu tutor con IA, llegará pronto."
  },
  "auth": {
    "loginTitle": "Entrar en {tenant}", "loginSubtitle": "Usa tu correo o usuario y tu contraseña.", "login": "Correo o usuario", "password": "Contraseña",
    "signIn": "Entrar", "forgot": "¿Olvidaste tu contraseña?", "platformLoginTitle": "Acceso de plataforma",
    "forgotTitle": "Recuperar contraseña", "forgotSubtitle": "Te enviaremos un enlace si el correo existe.", "email": "Correo", "sendLink": "Enviar enlace",
    "forgotDone": "Si el correo existe, recibirás un enlace en unos minutos.", "resetTitle": "Nueva contraseña", "newPassword": "Nueva contraseña",
    "confirmPassword": "Repite la contraseña", "resetSubmit": "Cambiar contraseña", "resetDone": "Contraseña actualizada. Ya puedes entrar.",
    "resetInvalid": "El enlace no es válido o ha caducado.", "passwordsDiffer": "Las contraseñas no coinciden", "backToLogin": "Volver a entrar",
    "currentPassword": "Contraseña actual", "changePassword": "Cambiar contraseña", "passwordChanged": "Contraseña cambiada",
    "passwordHint": "Al menos 10 caracteres, con mayúscula, número y símbolo.", "rateLimited": "Demasiados intentos. Espera un minuto.",
    "unavailableTitle": "Esta institución no está disponible", "unavailableBody": "La cuenta está pendiente de activación o suspendida. Si eres el administrador, revisa tu correo."
  },
  "register": {
    "title": "Crea tu institución", "subtitle": "En tres pasos tendrás tu aula virtual lista.", "stepInstitution": "Institución", "stepAccess": "Acceso", "stepAdmin": "Administrador",
    "institutionName": "Nombre de la institución", "slug": "Subdominio", "slugHelp": "Solo minúsculas, números y guiones.", "slugChecking": "Comprobando…",
    "slugAvailable": "Disponible: {hostname}", "slugTaken": "Ese subdominio ya está en uso", "useOwnDomain": "Usar mi propio dominio", "customDomain": "Dominio propio",
    "customDomainHelp": "Por ejemplo aulas.miinstituto.edu. Tendrás que añadir un registro TXT.", "adminName": "Tu nombre", "adminEmail": "Tu correo", "adminPassword": "Contraseña",
    "locale": "Idioma", "summary": "Resumen", "submit": "Crear institución", "creating": "Creando…",
    "doneTitle": "Tu institución está lista", "doneBody": "Entra en {url} con el correo y la contraseña que acabas de crear.", "goToLogin": "Ir a mi aula",
    "txtTitle": "Verifica tu dominio", "txtBody": "Añade este registro TXT en tu DNS y después pulsa «Verificar» en Administración › Dominios.",
    "txtName": "Nombre", "txtValue": "Valor", "pendingNote": "Hasta que verifiques el dominio, usa el subdominio."
  },
  "platform": {
    "landingTitle": "Aulas virtuales para tu institución", "landingSubtitle": "Crea tu espacio, invita a tu equipo y elige tu tema.", "cta": "Crear institución", "platformAccess": "Acceso de plataforma",
    "tenants": "Instituciones", "name": "Nombre", "slug": "Subdominio", "host": "Dominio principal", "status": "Estado", "created": "Creada",
    "suspend": "Suspender", "activate": "Activar", "suspendConfirm": "¿Suspender esta institución?", "suspendBody": "Sus usuarios no podrán entrar hasta que la actives.",
    "activateConfirm": "¿Activar esta institución?", "tenantDetail": "Ficha de la institución", "themes": "Temas", "enabled": "Habilitado",
    "statusACTIVE": "Activa", "statusSUSPENDED": "Suspendida", "statusPENDING": "Pendiente", "noTenants": "Aún no hay instituciones", "defaultTheme": "Tema por defecto"
  },
  "admin": {
    "settings": { "title": "Ajustes", "description": "Nombre e idiomas de la institución.", "name": "Nombre", "defaultLocale": "Idioma por defecto", "supportedLocales": "Idiomas disponibles", "saved": "Ajustes guardados" },
    "domains": {
      "title": "Dominios", "description": "Subdominio y dominios propios de la institución.", "add": "Añadir dominio", "hostname": "Dominio", "kind": "Tipo", "status": "Estado", "primary": "Principal",
      "makePrimary": "Hacer principal", "verify": "Verificar", "verified": "Verificado", "pending": "Pendiente", "kindSUBDOMAIN": "Subdominio", "kindCUSTOM": "Propio",
      "remove": "Eliminar", "removeConfirm": "¿Eliminar {hostname}?", "removeBody": "Quien entre por ese dominio dejará de ver la institución.",
      "txtInstructions": "Añade un registro TXT con nombre {name} y valor {value}, espera unos minutos y vuelve a verificar.", "verifyFailed": "Todavía no encontramos el registro TXT.",
      "verifiedToast": "Dominio verificado", "empty": "Aún no hay dominios propios", "emptyBody": "Añade tu dominio para que tu comunidad entre por él."
    },
    "users": {
      "title": "Usuarios", "description": "Personas con acceso a la institución.", "create": "Nuevo usuario", "username": "Usuario", "email": "Correo", "displayName": "Nombre", "status": "Estado",
      "locale": "Idioma", "timezone": "Zona horaria", "roles": "Roles", "tempPassword": "Contraseña temporal", "created": "Usuario creado", "saved": "Cambios guardados",
      "statusACTIVE": "Activo", "statusPENDING": "Pendiente", "statusSUSPENDED": "Suspendido", "locked": "Bloqueado", "empty": "Aún no hay usuarios", "detail": "Ficha de usuario",
      "rolesSaved": "Roles actualizados", "lastAdmin": "No puedes quitar el último administrador."
    },
    "roles": { "title": "Roles", "description": "Roles disponibles en la institución.", "code": "Código", "name": "Nombre", "archetype": "Arquetipo" },
    "theme": {
      "title": "Tema", "description": "Elige un tema y ajusta sus tokens.", "catalog": "Catálogo", "tokens": "Tokens", "brand": "Marca", "advanced": "CSS avanzado", "preview": "Vista previa",
      "current": "Actual", "choose": "Usar este tema", "changeConfirm": "¿Cambiar de tema?", "changeBody": "Se descartarán los ajustes de tokens del tema actual.",
      "groupColorBg": "Fondos", "groupColorFg": "Textos", "groupColorBorder": "Bordes", "groupColorFill": "Rellenos", "groupColorAccent": "Acento", "groupColorStatus": "Estados",
      "groupFont": "Tipografía", "groupRadius": "Radios", "groupLayout": "Disposición", "colorScheme": "Esquema", "light": "Claro", "dark": "Oscuro",
      "navStyle": "Navegación", "sidebar": "Barra lateral", "topbar": "Barra superior", "density": "Densidad", "comfortable": "Cómoda", "compact": "Compacta",
      "logo": "Logotipo", "favicon": "Favicon", "upload": "Subir imagen", "uploading": "Subiendo… {percent}%", "remove": "Quitar", "fileTooLarge": "La imagen supera 1 MB", "fileType": "Formato no admitido",
      "customCss": "CSS adicional", "customCssWarning": "El CSS se aplica a todos tus usuarios. Evita URLs externas.", "charsLeft": "{count} caracteres restantes",
      "saved": "Tema guardado", "invalidToken": "Valor no válido en {path}", "resetToken": "Restablecer al valor del tema"
    }
  },
  "profile": { "title": "Mi perfil", "description": "Tus datos y tu contraseña.", "displayName": "Nombre", "locale": "Idioma", "timezone": "Zona horaria", "readOnly": "Pide a un administrador que cambie estos datos.", "saved": "Perfil guardado" },
  "errors": {
    "generic": "Algo ha fallado. Inténtalo de nuevo.", "network": "No hay conexión con el servidor.", "notFoundTitle": "No encontramos esta página", "notFoundBody": "Esta dirección no corresponde a ninguna institución o la página no existe.",
    "forbiddenTitle": "No tienes permiso", "forbiddenBody": "Pide acceso a un administrador de tu institución.", "sessionExpired": "Tu sesión ha caducado. Vuelve a entrar."
  },
  "design": { "title": "Componentes", "description": "Catálogo vivo del design system con el tema activo.", "states": "Estados", "previewMode": "Vista previa del editor de tema" }
}
```

Run: `pnpm test src/lib/i18n` → PASS (tras escribir `en.json`).

- [ ] **Step 3: Fuentes alternativas, `Providers`, layout raíz con next-intl, helper de test**

`src/lib/fonts.ts` (sustituir):

```ts
import { Fraunces, Geist, Geist_Mono, IBM_Plex_Sans, Inter, Merriweather, Nunito, Source_Sans_3 } from 'next/font/google';

export const geist = Geist({ subsets: ['latin'], variable: '--font-geist', display: 'swap' });
export const geistMono = Geist_Mono({ subsets: ['latin'], variable: '--font-geist-mono', display: 'swap' });
export const fraunces = Fraunces({ subsets: ['latin'], variable: '--font-fraunces', display: 'swap', axes: ['opsz'] });
export const inter = Inter({ subsets: ['latin'], variable: '--font-inter', display: 'swap' });
export const sourceSans = Source_Sans_3({ subsets: ['latin'], variable: '--font-source-sans', display: 'swap' });
export const merriweather = Merriweather({ subsets: ['latin'], variable: '--font-merriweather', display: 'swap', weight: ['400', '700'] });
export const ibmPlexSans = IBM_Plex_Sans({ subsets: ['latin'], variable: '--font-ibm-plex-sans', display: 'swap', weight: ['400', '500', '600'] });
export const nunito = Nunito({ subsets: ['latin'], variable: '--font-nunito', display: 'swap' });

/** Todas las variables de fuente de la lista cerrada: el tema elige cuál usa vía FONT_STACKS. */
export const fontClassNames = [geist, geistMono, fraunces, inter, sourceSans, merriweather, ibmPlexSans, nunito].map((f) => f.variable).join(' ');
```

`src/components/app/providers.tsx`:

```tsx
'use client';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { NextIntlClientProvider, type AbstractIntlMessages } from 'next-intl';
import { useState, type ReactNode } from 'react';
import { ToastProvider, TooltipProvider } from '@/components/ui';

export function Providers({ children, locale, messages }: { children: ReactNode; locale: string; messages: AbstractIntlMessages }) {
  const [client] = useState(() => new QueryClient({ defaultOptions: { queries: { staleTime: 30_000, retry: 1, refetchOnWindowFocus: false } } }));
  return (
    <NextIntlClientProvider locale={locale} messages={messages} timeZone="UTC">
      <QueryClientProvider client={client}>
        <TooltipProvider>
          <ToastProvider>{children}</ToastProvider>
        </TooltipProvider>
      </QueryClientProvider>
    </NextIntlClientProvider>
  );
}
```

`src/app/layout.tsx`: añadir `import { getLocale, getMessages } from 'next-intl/server';` y `import { Providers } from '@/components/app/providers';`; en el componente: `const locale = await getLocale(); const messages = await getMessages();`, `lang={locale}`, y `<body …><Providers locale={locale} messages={messages}>{children}</Providers></body>`. Eliminar la lectura directa de `av_locale`.

`src/test/render.tsx` (sustituir `Providers`):

```tsx
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { NextIntlClientProvider } from 'next-intl';
import es from '../../messages/es.json';
import { ToastProvider, TooltipProvider } from '@/components/ui';

function Providers({ children }: { children: ReactNode }) {
  const [client] = useState(() => new QueryClient({ defaultOptions: { queries: { retry: false } } }));
  return (
    <NextIntlClientProvider locale="es" messages={es} timeZone="UTC">
      <QueryClientProvider client={client}><TooltipProvider><ToastProvider>{children}</ToastProvider></TooltipProvider></QueryClientProvider>
    </NextIntlClientProvider>
  );
}
```

(añadir `useState` al import de React). Verificar que los tests de Task 7–8 siguen en verde (`pnpm test`).

- [ ] **Step 4: Test del `AppShell` (falla)**

`src/components/app/__tests__/app-shell.test.tsx`:

```tsx
import { Home, Settings } from 'lucide-react';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { AppShell } from '@/components/app/app-shell';

const nav = [{ label: 'Espacio', items: [{ href: '/', label: 'Inicio', icon: Home, exact: true }, { href: '/admin/settings', label: 'Ajustes', icon: Settings, pill: '2' }] }];
const user = { name: 'Sofía Martín', email: 's@x.test' };
const brand = { name: 'Aurora Academy' };

describe('AppShell', () => {
  it('renders sidebar nav with active item and skip link', async () => {
    const { container } = render(<AppShell nav={nav} user={user} brand={brand} navStyle="sidebar" currentPath="/admin/settings"><p>Contenido</p></AppShell>);
    expect(screen.getByRole('link', { name: 'Saltar al contenido' })).toHaveAttribute('href', '#main');
    expect(screen.getAllByRole('link', { name: /Ajustes/ })[0]).toHaveAttribute('aria-current', 'page');
    expect(screen.getByRole('main')).toHaveTextContent('Contenido');
    expect(screen.getAllByText('Aurora Academy')[0]).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
  it('topbar variant renders horizontal navigation and no sidebar', () => {
    render(<AppShell nav={nav} user={user} brand={brand} navStyle="topbar" currentPath="/"><p>C</p></AppShell>);
    expect(screen.getByRole('navigation', { name: 'Espacio' })).toBeInTheDocument();
    expect(screen.queryByTestId('sidebar')).toBeNull();
  });
  it('user menu exposes profile and logout', async () => {
    const onLogout = vi.fn();
    render(<AppShell nav={nav} user={user} brand={brand} navStyle="sidebar" currentPath="/" onLogout={onLogout}><p>C</p></AppShell>);
    await userEvent.click(screen.getByRole('button', { name: /Sofía Martín/ }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Cerrar sesión' }));
    expect(onLogout).toHaveBeenCalled();
  });
});
```

- [ ] **Step 5: Implementar `components/app/*`**

`nav-config.ts`:

```ts
import type { LucideIcon } from 'lucide-react';
export interface NavItemDef { href: string; label: string; icon: LucideIcon; pill?: string; dot?: boolean; exact?: boolean }
export interface NavSection { label?: string; items: NavItemDef[] }
export function isActive(href: string, currentPath: string, exact?: boolean): boolean {
  return exact ? currentPath === href : currentPath === href || currentPath.startsWith(`${href}/`);
}
```

`brand.tsx`:

```tsx
import NextLink from 'next/link';
import { cn } from '@/lib/utils/cn';

export function Brand({ name, logoUrl, size = 28, href, className }: { name: string; logoUrl?: string | null; size?: number; href?: string; className?: string }) {
  const inner = (
    <span className={cn('inline-flex items-center gap-2.5', className)}>
      <img src={logoUrl ?? '/brand/logo-mark.svg'} alt="" width={size} height={size} className="shrink-0 rounded-md object-contain" />
      <span className="truncate text-sm font-semibold text-fg-primary">{name}</span>
    </span>
  );
  return href ? <NextLink href={href} className="rounded-sm focus-visible:focus-ring">{inner}</NextLink> : inner;
}
```

`nav-item.tsx`:

```tsx
'use client';
import NextLink from 'next/link';
import { cn } from '@/lib/utils/cn';
import type { NavItemDef } from './nav-config';

export function NavItem({ item, active, horizontal }: { item: NavItemDef; active: boolean; horizontal?: boolean }) {
  const Icon = item.icon;
  return (
    <NextLink href={item.href} aria-current={active ? 'page' : undefined}
      className={cn('relative flex items-center gap-2.5 rounded-sm px-2.5 py-1.5 text-sm text-fg-default transition-colors duration-150 hover:bg-fill-subtle focus-visible:focus-ring',
        active && 'bg-bg-surface font-medium text-fg-primary shadow-xs ring-1 ring-inset ring-border-subtle', horizontal && 'py-2')}>
      <Icon className={cn('size-4 shrink-0', active ? 'text-accent' : 'text-fg-muted')} strokeWidth={1.75} aria-hidden />
      <span className="truncate">{item.label}</span>
      {item.pill ? <span className={cn('ml-auto rounded-full px-1.5 text-[11px] font-semibold', active ? 'bg-accent-soft text-fg-link' : 'bg-fill-subtle text-fg-muted')}>{item.pill}</span> : null}
      {item.dot ? <span aria-hidden className="ml-auto size-1.5 rounded-full bg-coral-500" /> : null}
    </NextLink>
  );
}
```

`sidebar.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import type { ReactNode } from 'react';
import { Brand } from './brand';
import { NavItem } from './nav-item';
import { isActive, type NavSection } from './nav-config';

export function Sidebar({ nav, brand, currentPath, footer }: { nav: NavSection[]; brand: { name: string; logoUrl?: string | null }; currentPath: string; footer?: ReactNode }) {
  const t = useTranslations('nav');
  return (
    <aside data-testid="sidebar" className="flex h-full w-[var(--sidebar-width)] flex-col gap-4 overflow-y-auto border-r border-border-subtle bg-bg-sidebar p-3">
      <div className="px-2 py-1"><Brand name={brand.name} logoUrl={brand.logoUrl} href="/" /></div>
      {nav.map((section, i) => (
        <nav key={section.label ?? i} aria-label={section.label ?? t('workspace')} className="flex flex-col gap-0.5">
          {section.label ? <p className="ds-overline px-2.5 pb-1.5">{section.label}</p> : null}
          {section.items.map((item) => <NavItem key={item.href} item={item} active={isActive(item.href, currentPath, item.exact)} />)}
        </nav>
      ))}
      {footer ? <div className="mt-auto border-t border-border-subtle pt-3">{footer}</div> : null}
    </aside>
  );
}
```

`user-menu.tsx`:

```tsx
'use client';
import { ChevronDown, LogOut, User } from 'lucide-react';
import NextLink from 'next/link';
import { useTranslations } from 'next-intl';
import { Avatar, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel, DropdownMenuSeparator, DropdownMenuTrigger } from '@/components/ui';

export function UserMenu({ user, onLogout, profileHref = '/profile' }: { user: { name: string; email: string; avatarUrl?: string | null }; onLogout?: () => void; profileHref?: string | null }) {
  const t = useTranslations('nav');
  return (
    <DropdownMenu>
      <DropdownMenuTrigger className="flex items-center gap-2 rounded-md p-1 pr-2 text-sm hover:bg-fill-subtle focus-visible:focus-ring">
        <Avatar name={user.name} src={user.avatarUrl} size="md" seed={user.email} />
        <span className="hidden max-w-32 truncate font-medium text-fg-primary sm:inline">{user.name}</span>
        <ChevronDown className="size-3.5 text-fg-subtle" strokeWidth={1.75} aria-hidden />
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end">
        <DropdownMenuLabel>{user.email}</DropdownMenuLabel>
        {profileHref ? <DropdownMenuItem asChild><NextLink href={profileHref}><User aria-hidden />{t('profile')}</NextLink></DropdownMenuItem> : null}
        <DropdownMenuSeparator />
        <DropdownMenuItem tone="danger" onSelect={() => onLogout?.()}><LogOut aria-hidden />{t('logout')}</DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}
```

`locale-switcher.tsx`:

```tsx
'use client';
import { Languages } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useTransition } from 'react';
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger, IconButton } from '@/components/ui';
import { SUPPORTED_LOCALES, type Locale } from '@/lib/i18n/locale';

const NAMES: Record<Locale, string> = { es: 'Español', en: 'English' };

export function LocaleSwitcher({ supported = SUPPORTED_LOCALES, onChange }: { supported?: readonly string[]; onChange?: (locale: Locale) => Promise<void> | void }) {
  const t = useTranslations('nav');
  const locale = useLocale();
  const router = useRouter();
  const [, start] = useTransition();
  const change = (l: Locale) => start(async () => {
    await fetch('/bff/locale', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ locale: l }) });
    await onChange?.(l);
    router.refresh();
  });
  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild><IconButton label={t('language')} variant="ghost"><Languages className="size-4" strokeWidth={1.75} aria-hidden /></IconButton></DropdownMenuTrigger>
      <DropdownMenuContent align="end">
        {SUPPORTED_LOCALES.filter((l) => supported.includes(l)).map((l) => <DropdownMenuItem key={l} onSelect={() => change(l)} aria-current={l === locale ? 'true' : undefined}>{NAMES[l]}</DropdownMenuItem>)}
      </DropdownMenuContent>
    </DropdownMenu>
  );
}
```

`top-bar.tsx`:

```tsx
'use client';
import { Menu, Search } from 'lucide-react';
import { useTranslations } from 'next-intl';
import type { ReactNode } from 'react';
import { IconButton } from '@/components/ui';

export function TopBar({ onOpenMenu, onOpenCommand, leading, trailing }: { onOpenMenu?: () => void; onOpenCommand?: () => void; leading?: ReactNode; trailing?: ReactNode }) {
  const t = useTranslations('common');
  return (
    <header className="flex h-[var(--topbar-height)] shrink-0 items-center gap-4 border-b border-border-subtle bg-bg-app px-4 sm:px-7">
      {onOpenMenu ? <IconButton label={t('openMenu')} variant="ghost" className="sidebar:hidden" onClick={onOpenMenu}><Menu className="size-4" strokeWidth={1.75} aria-hidden /></IconButton> : null}
      {leading}
      {onOpenCommand ? (
        <button type="button" onClick={onOpenCommand} className="flex h-9 max-w-md flex-1 items-center gap-2 rounded-md border border-border-subtle bg-bg-surface px-3 text-sm text-fg-subtle hover:border-border-default focus-visible:focus-ring">
          <Search className="size-4" strokeWidth={1.75} aria-hidden /><span className="flex-1 truncate text-left">{t('commandPlaceholder')}</span>
          <kbd className="rounded-xs bg-fill-subtle px-1.5 py-0.5 font-mono text-[11px]">⌘K</kbd>
        </button>
      ) : <div className="flex-1" />}
      <div className="ml-auto flex items-center gap-2">{trailing}</div>
    </header>
  );
}
```

`app-shell.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useState, type ReactNode } from 'react';
import { CommandPalette, Sheet, SheetContent, useCommandPalette, type CommandItem } from '@/components/ui';
import { Brand } from './brand';
import { LocaleSwitcher } from './locale-switcher';
import { NavItem } from './nav-item';
import { isActive, type NavSection } from './nav-config';
import { Sidebar } from './sidebar';
import { TopBar } from './top-bar';
import { UserMenu } from './user-menu';

export interface AppShellProps {
  nav: NavSection[];
  user: { name: string; email: string; avatarUrl?: string | null };
  brand: { name: string; logoUrl?: string | null };
  navStyle: 'sidebar' | 'topbar';
  currentPath: string;
  rail?: ReactNode;
  commands?: CommandItem[];
  onLogout?: () => void;
  profileHref?: string | null;
  supportedLocales?: readonly string[];
  onLocaleChange?: (locale: string) => Promise<void> | void;
  children: ReactNode;
}

export function AppShell({ nav, user, brand, navStyle, currentPath, rail, commands, onLogout, profileHref, supportedLocales, onLocaleChange, children }: AppShellProps) {
  const t = useTranslations('common');
  const [menuOpen, setMenuOpen] = useState(false);
  const palette = useCommandPalette();
  const items = commands ?? nav.flatMap((s) => s.items.map((i) => ({ id: i.href, label: i.label, href: i.href, group: s.label })));
  const trailing = <><LocaleSwitcher supported={supportedLocales} onChange={onLocaleChange} /><UserMenu user={user} onLogout={onLogout} profileHref={profileHref} /></>;

  return (
    <div className="flex min-h-dvh bg-bg-app">
      <a href="#main" className="sr-only focus:not-sr-only focus:absolute focus:left-4 focus:top-4 focus:z-50 focus:rounded-md focus:bg-bg-surface focus:px-4 focus:py-2 focus:text-sm focus:focus-ring">{t('skipToContent')}</a>
      {navStyle === 'sidebar' ? (
        <>
          <div className="hidden sidebar:block"><Sidebar nav={nav} brand={brand} currentPath={currentPath} /></div>
          <Sheet open={menuOpen} onOpenChange={setMenuOpen}>
            <SheetContent side="left" title={brand.name} closeLabel={t('closeMenu')}><Sidebar nav={nav} brand={brand} currentPath={currentPath} /></SheetContent>
          </Sheet>
        </>
      ) : null}
      <div className="flex min-w-0 flex-1 flex-col">
        <TopBar onOpenMenu={navStyle === 'sidebar' ? () => setMenuOpen(true) : undefined} onOpenCommand={() => palette.setOpen(true)}
          leading={navStyle === 'topbar' ? <Brand name={brand.name} logoUrl={brand.logoUrl} href="/" /> : null} trailing={trailing} />
        {navStyle === 'topbar' ? (
          <div className="border-b border-border-subtle bg-bg-app px-4 sm:px-7">
            {nav.map((s, i) => (
              <nav key={s.label ?? i} aria-label={s.label ?? t('appName')} className="flex gap-1 overflow-x-auto py-1">
                {s.items.map((item) => <NavItem key={item.href} item={item} active={isActive(item.href, currentPath, item.exact)} horizontal />)}
              </nav>
            ))}
          </div>
        ) : null}
        <div className="flex flex-1 gap-7 px-4 py-7 sm:px-8">
          <main id="main" tabIndex={-1} className="mx-auto w-full max-w-[var(--content-max)] flex-1 outline-none">{children}</main>
          {rail ? <aside className="hidden w-[var(--rail-width)] shrink-0 xl:block">{rail}</aside> : null}
        </div>
      </div>
      <CommandPalette open={palette.open} onOpenChange={palette.setOpen} items={items} placeholder={t('commandPlaceholder')} emptyLabel={t('commandEmpty')} />
    </div>
  );
}
```

(`sidebar:` es la variante del breakpoint `--breakpoint-sidebar` de Task 3.)

`page-header.tsx`, `auth-layout.tsx`, `right-rail.tsx`:

```tsx
// page-header.tsx
import type { ReactNode } from 'react';
export function PageHeader({ title, description, actions, breadcrumbs }: { title: ReactNode; description?: ReactNode; actions?: ReactNode; breadcrumbs?: ReactNode }) {
  return (
    <div className="mb-7 flex flex-col gap-3">
      {breadcrumbs}
      <div className="flex flex-col gap-4 sm:flex-row sm:items-start sm:justify-between">
        <div><h1 className="text-2xl font-semibold tracking-tight text-fg-primary">{title}</h1>{description ? <p className="mt-1 text-sm text-fg-muted">{description}</p> : null}</div>
        {actions ? <div className="flex shrink-0 items-center gap-2">{actions}</div> : null}
      </div>
    </div>
  );
}
```

```tsx
// auth-layout.tsx
import type { ReactNode } from 'react';
import { Brand } from './brand';
export function AuthLayout({ brand, title, subtitle, footer, children }: { brand: { name: string; logoUrl?: string | null }; title: ReactNode; subtitle?: ReactNode; footer?: ReactNode; children: ReactNode }) {
  return (
    <main className="flex min-h-dvh items-center justify-center bg-bg-app p-4">
      <div className="w-full max-w-md">
        <div className="mb-6 flex justify-center"><Brand name={brand.name} logoUrl={brand.logoUrl} size={40} /></div>
        <section className="rounded-2xl bg-bg-surface p-8 shadow-sm ring-1 ring-inset ring-border-subtle">
          <h1 className="text-xl font-semibold tracking-tight text-fg-primary">{title}</h1>
          {subtitle ? <p className="mt-1 text-sm text-fg-muted">{subtitle}</p> : null}
          <div className="mt-6">{children}</div>
        </section>
        {footer ? <div className="mt-4 text-center text-sm text-fg-muted">{footer}</div> : null}
      </div>
    </main>
  );
}
```

```tsx
// right-rail.tsx
import type { ReactNode } from 'react';
export function RightRail({ children }: { children: ReactNode }) { return <div className="flex flex-col gap-4">{children}</div>; }
```

Run: `pnpm test src/components/app` → PASS.

- [ ] **Step 6: Galería `/design`**

`src/design/registry.tsx`: `export const GALLERY: { group: string; name: string; render: () => ReactNode }[]` con **una entrada por componente** de Tasks 7–8 mostrando sus estados (variantes, disabled, loading, error, vacío). Ejemplo de dos entradas (el implementador completa el resto siguiendo el mismo patrón):

```tsx
import * as UI from '@/components/ui';
import type { ReactNode } from 'react';

export interface GalleryEntry { group: string; name: string; render: () => ReactNode }

export const GALLERY: GalleryEntry[] = [
  { group: 'Acciones', name: 'Button', render: () => (
    <div className="flex flex-wrap gap-2">
      {(['primary', 'secondary', 'ghost', 'strong', 'danger'] as const).map((v) => <UI.Button key={v} variant={v}>{v}</UI.Button>)}
      <UI.Button loading>Guardando</UI.Button><UI.Button disabled>Deshabilitado</UI.Button><UI.Button size="sm">Pequeño</UI.Button><UI.Button size="lg">Grande</UI.Button>
    </div>
  ) },
  { group: 'Formularios', name: 'Field', render: () => (
    <div className="grid max-w-sm gap-4">
      <UI.Field htmlFor="g-in" label="Correo" help="Institucional"><UI.Input id="g-in" placeholder="nombre@instituto.edu" /></UI.Field>
      <UI.Field htmlFor="g-err" label="Con error" error="Introduce un correo válido"><UI.Input id="g-err" defaultValue="x" /></UI.Field>
    </div>
  ) },
  // … Input, PasswordInput, Textarea, Select, Checkbox, Switch, RadioGroup, ColorField, FormMessage, InlineError, Badge, Avatar (+AvatarGroup), ProgressBar, Stat,
  //   Divider, Skeleton, Card, Alert, Spinner, IconButton, Link, Dialog, AlertDialog, Sheet, DropdownMenu, Popover, Tooltip, Toast (botón que dispara), CommandPalette (botón que abre),
  //   Tabs, Breadcrumbs, Table, Pagination, KeyValue, EmptyState (3 ilustraciones), CourseCard (5 covers), Widget, Hero, AIPanel
];
```

`src/design/registry.test.tsx`:

```tsx
import * as UI from '@/components/ui';
import { GALLERY } from './registry';

const SUBPARTS = new Set(['DialogTrigger', 'DialogClose', 'DialogContent', 'DialogFooter', 'AlertDialogTrigger', 'AlertDialogContent', 'SheetTrigger', 'SheetClose', 'SheetContent',
  'DropdownMenuTrigger', 'DropdownMenuContent', 'DropdownMenuItem', 'DropdownMenuSeparator', 'DropdownMenuLabel', 'PopoverTrigger', 'PopoverContent',
  'TabsList', 'TabsTrigger', 'TabsContent', 'TableHeader', 'TableBody', 'TableRow', 'TableHead', 'TableCell', 'TableEmpty',
  'CardHeader', 'CardTitle', 'CardDescription', 'CardContent', 'CardFooter', 'AvatarGroup']);

it('every exported component has a gallery entry', () => {
  const exported = Object.keys(UI).filter((k) => /^[A-Z]/.test(k) && !/Provider$|ClassName$|Variants$/.test(k) && !SUBPARTS.has(k));
  const covered = new Set(GALLERY.map((g) => g.name));
  expect(exported.filter((k) => !covered.has(k))).toEqual([]);
});
```

`src/design/preview-bridge.tsx`:

```tsx
'use client';
import { useEffect } from 'react';
import { themeAttributes, themeToCss } from '@/lib/theme/css';
import { themeTokensSchema } from '@/lib/theme/schema';

/** En ?preview=1: recibe tokens del editor (misma ventana padre, mismo origen) y repinta sin recargar. */
export function PreviewBridge() {
  useEffect(() => {
    const onMessage = (e: MessageEvent) => {
      if (e.origin !== window.location.origin || e.source !== window.parent) return;
      const data = e.data as { type?: string; tokens?: unknown };
      if (data?.type !== 'theme-preview') return;
      const parsed = themeTokensSchema.safeParse(data.tokens);
      if (!parsed.success) return;
      let style = document.getElementById('preview') as HTMLStyleElement | null;
      if (!style) { style = document.createElement('style'); style.id = 'preview'; document.head.appendChild(style); }
      style.textContent = themeToCss(parsed.data);
      for (const [k, v] of Object.entries(themeAttributes(parsed.data))) document.documentElement.setAttribute(k, v);
    };
    window.addEventListener('message', onMessage);
    window.parent?.postMessage({ type: 'theme-preview-ready' }, window.location.origin);
    return () => window.removeEventListener('message', onMessage);
  }, []);
  return null;
}
```

(La `<style id="preview">` sin nonce es bloqueada por la CSP salvo que el nonce esté presente: el `PreviewBridge` recibe `nonce` por prop desde el Server Component (`tenantRequest().nonce`) y lo asigna con `style.nonce = nonce` antes de insertar.)

`src/design/gallery.tsx`:

```tsx
import { useTranslations } from 'next-intl';
import { Badge } from '@/components/ui';
import { PageHeader } from '@/components/app/page-header';
import { GALLERY } from './registry';
import { PreviewBridge } from './preview-bridge';

export function Gallery({ preview, nonce }: { preview: boolean; nonce: string }) {
  const t = useTranslations('design');
  const groups = [...new Set(GALLERY.map((g) => g.group))];
  return (
    <div className="flex flex-col gap-10">
      {preview ? <><PreviewBridge nonce={nonce} /><Badge tone="accent">{t('previewMode')}</Badge></> : <PageHeader title={t('title')} description={t('description')} />}
      {groups.map((group) => (
        <section key={group} className="flex flex-col gap-4">
          <h2 className="text-lg font-semibold tracking-tight text-fg-primary">{group}</h2>
          <div className="grid gap-4 lg:grid-cols-2">
            {GALLERY.filter((g) => g.group === group).map((g) => (
              <div key={g.name} className="rounded-xl bg-bg-surface p-6 ring-1 ring-inset ring-border-subtle">
                <p className="ds-overline mb-4">{g.name}</p>
                {g.render()}
              </div>
            ))}
          </div>
        </section>
      ))}
    </div>
  );
}
```

(Si `useTranslations` en un Server Component da problemas, marcar `gallery.tsx` como `'use client'` e importar `GALLERY` igualmente; las entradas con estado ya son componentes cliente.)

Páginas:

```tsx
// src/app/(tenant)/(app)/design/page.tsx
import { Gallery } from '@/design/gallery';
import { tenantRequest } from '@/lib/tenant/request';

export default async function DesignPage({ searchParams }: { searchParams: Promise<{ preview?: string }> }) {
  const { preview } = await searchParams;
  const { nonce } = await tenantRequest();
  return <Gallery preview={preview === '1'} nonce={nonce} />;
}
```

`src/app/(platform)/console/design/page.tsx`: idéntico. En modo `preview=1` la página se renderiza **sin** `AppShell` (el layout `(app)` de Task 10 omite el shell cuando `searchParams.preview === '1'`; hasta entonces `(app)/layout.tsx` no existe y la galería se ve a pantalla completa).

Run: `pnpm test && pnpm lint && pnpm typecheck && pnpm build` → 0.

- [ ] **Step 7: Commit**

```bash
git add frontend
git commit -m "feat(frontend): i18n es/en con next-intl, AppShell con sidebar/topbar, menú de usuario, selector de idioma y galería /design

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---
### Task 10: Frontend — cliente API (problem+json, refresh single-flight), sesión en servidor, autenticación del tenant, layout `(app)`, inicio y perfil

**Files:**
- Create: `frontend/src/lib/api/problem.ts`, `frontend/src/lib/api/problem.test.ts`, `frontend/src/lib/api/client.ts`, `frontend/src/lib/api/client.test.ts`, `frontend/src/lib/api/hooks.ts`
- Create: `frontend/src/lib/auth/client.ts` (`refreshOnce`, `redirectToLogin`, `scheduleProactiveRefresh`), `frontend/src/lib/auth/server.ts` (`getSession`, `getMe`, `requireSession`, `requireCapability`, `hasCapability`, `serverApi`)
- Create: `frontend/src/components/forms/use-api-form.ts`
- Create: `frontend/src/components/auth/login-form.tsx` (compartido tenant/plataforma)
- Create: `frontend/src/app/(tenant)/login/page.tsx`; `forgot-password/page.tsx`, `forgot-form.tsx`; `reset-password/page.tsx`, `reset-form.tsx`
- Create: `frontend/src/app/(tenant)/(app)/layout.tsx`, `(app)/page.tsx`, `(app)/loading.tsx`, `(app)/profile/page.tsx`, `profile/profile-form.tsx`, `profile/change-password-form.tsx`
- Create: `frontend/src/app/forbidden/page.tsx`, `frontend/src/components/app/tenant-shell.tsx`
- Modify: `frontend/src/proxy.ts` (+ cabeceras `x-pathname`, `x-preview`) y `frontend/src/proxy.test.ts`
- Delete: `frontend/src/app/(tenant)/page.tsx` (placeholder; la home pasa a `(app)/page.tsx`)

**Interfaces:**
- Consumes: Tasks 4–9; backend `GET /api/auth/me` (`capabilities`), `POST /api/auth/password-reset/request|confirm`, `POST /api/auth/password/change`, `PATCH /api/tenant/users/{id}`, `GET /api/tenant/domains`.
- Produces:
  - `ApiError` (`status`, `code`, `message`=detail, `fieldErrors: Record<string,string>`), `parseProblem(res)`, `isApiError(e)`.
  - `apiFetch<T>(path, init?)` (prefija `/bff/`, JSON, lanza `ApiError`, reintenta una vez tras 401 `TOKEN_INVALID|UNAUTHORIZED` con `refreshOnce()`; `retry:false` lo desactiva), `api.get|post|put|patch|delete`.
  - `refreshOnce(): Promise<boolean>` single-flight; `redirectToLogin()`; `scheduleProactiveRefresh(exp)`.
  - Hooks: `useMe()`, `useApiQuery(key, path, enabled?)`, `useApiMutation(fn, invalidateKeys, options?)`.
  - Servidor: `getSession()`, `getMe()` (cache por request), `requireSession(nextPath)` → `{ me, access }` o redirect a `/bff/auth/refresh?next=`, `requireCapability(nextPath, cap)` → redirect `/forbidden`, `hasCapability(me, cap)`, `serverApi<T>(path, access, init?)`.
  - `useApiForm({ schema, defaultValues, mutate, onSuccess })` → `{ form, onSubmit, formError, pending }`.
  - `LoginForm({ next, retryable:false })` reutilizable.
  - Cabeceras internas nuevas del proxy: `x-pathname` (ruta solicitada), `x-preview` (`1|0`).
  - Nav del tenant por capability en `TenantShell`.

- [ ] **Step 1: `problem.ts` con test**

`src/lib/api/problem.test.ts`:

```ts
import { ApiError, parseProblem } from './problem';

const res = (status: number, body: unknown, type = 'application/problem+json') => new Response(JSON.stringify(body), { status, headers: { 'content-type': type } });

describe('parseProblem', () => {
  it('maps a backend problem with field errors', async () => {
    const e = await parseProblem(res(422, { status: 422, code: 'VALIDATION', detail: 'Datos inválidos', errors: [{ field: 'slug', message: 'obligatorio' }] }));
    expect(e).toBeInstanceOf(ApiError);
    expect(e.code).toBe('VALIDATION');
    expect(e.fieldErrors).toEqual({ slug: 'obligatorio' });
    expect(e.message).toBe('Datos inválidos');
  });
  it('maps THEME_INVALID path to a field error', async () => {
    const e = await parseProblem(res(422, { status: 422, code: 'THEME_INVALID', detail: 'La personalización del tema no es válida: color.accent.default: color hex #RRGGBB' }));
    expect(e.fieldErrors).toEqual({ 'color.accent.default': 'color hex #RRGGBB' });
  });
  it('handles non-json bodies', async () => {
    const e = await parseProblem(new Response('boom', { status: 502, headers: { 'content-type': 'text/plain' } }));
    expect(e.status).toBe(502);
    expect(e.code).toBe('HTTP_502');
  });
});
```

`src/lib/api/problem.ts`:

```ts
import type { Problem } from '@/lib/tenant/types';

export class ApiError extends Error {
  constructor(public readonly status: number, public readonly code: string, detail: string, public readonly fieldErrors: Record<string, string> = {}, public readonly problem?: Problem) {
    super(detail);
    this.name = 'ApiError';
  }
}

export function isApiError(e: unknown): e is ApiError { return e instanceof ApiError; }

/** "…: color.accent.default: color hex #RRGGBB" → ["color.accent.default", "color hex #RRGGBB"] */
const TOKEN_PATH = /([a-z]+(?:\.[A-Za-z0-9]+)+): ([^:]+)$/;

export async function parseProblem(res: Response): Promise<ApiError> {
  const type = res.headers.get('content-type') ?? '';
  if (!type.includes('json')) return new ApiError(res.status, `HTTP_${res.status}`, await res.text().catch(() => ''));
  const p = (await res.json().catch(() => ({}))) as Problem;
  const fieldErrors: Record<string, string> = {};
  for (const e of p.errors ?? []) fieldErrors[e.field] = e.message;
  if (p.code === 'THEME_INVALID' && p.detail) {
    const m = TOKEN_PATH.exec(p.detail);
    if (m) fieldErrors[m[1]!] = m[2]!.trim();
  }
  return new ApiError(p.status ?? res.status, p.code ?? `HTTP_${res.status}`, p.detail ?? p.title ?? '', fieldErrors, p);
}
```

Run: `pnpm test src/lib/api/problem.test.ts` → PASS.

- [ ] **Step 2: `auth/client.ts` y `api/client.ts` (test primero)**

`src/lib/api/client.test.ts`:

```ts
import { apiFetch } from './client';
import { __resetRefreshForTests } from '@/lib/auth/client';

describe('apiFetch', () => {
  beforeEach(() => { __resetRefreshForTests(); vi.restoreAllMocks(); vi.unstubAllGlobals(); });

  it('two concurrent 401s trigger exactly one refresh and both retries succeed', async () => {
    const seen = new Map<string, number>();
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      calls.push(url);
      if (url.endsWith('/bff/auth/refresh')) return new Response(null, { status: 204 });
      const n = (seen.get(url) ?? 0) + 1; seen.set(url, n);
      if (n === 1) return new Response(JSON.stringify({ status: 401, code: 'TOKEN_INVALID' }), { status: 401, headers: { 'content-type': 'application/problem+json' } });
      return Response.json({ ok: url });
    });
    const [a, b] = await Promise.all([apiFetch<{ ok: string }>('tenant/users'), apiFetch<{ ok: string }>('tenant/domains')]);
    expect(a.ok).toContain('tenant/users');
    expect(b.ok).toContain('tenant/domains');
    expect(calls.filter((c) => c.endsWith('/bff/auth/refresh'))).toHaveLength(1);
  });

  it('throws ApiError with field errors on 422 and does not refresh', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(JSON.stringify({ status: 422, code: 'VALIDATION', errors: [{ field: 'email', message: 'inválido' }] }), { status: 422, headers: { 'content-type': 'application/problem+json' } }));
    await expect(apiFetch('tenant/users', { method: 'POST', body: {} })).rejects.toMatchObject({ code: 'VALIDATION', fieldErrors: { email: 'inválido' } });
    expect(spy).toHaveBeenCalledTimes(1);
  });

  it('redirects to login when refresh fails', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => String(input).endsWith('/bff/auth/refresh')
      ? new Response(null, { status: 401 })
      : new Response(JSON.stringify({ status: 401, code: 'TOKEN_INVALID' }), { status: 401, headers: { 'content-type': 'application/problem+json' } }));
    const assign = vi.fn();
    vi.stubGlobal('location', { pathname: '/admin/users', search: '', assign });
    await expect(apiFetch('tenant/users')).rejects.toMatchObject({ code: 'TOKEN_INVALID' });
    expect(assign).toHaveBeenCalledWith('/login?next=%2Fadmin%2Fusers');
  });
});
```

`src/lib/auth/client.ts`:

```ts
let inflight: Promise<boolean> | null = null;

/** Un único refresh en vuelo por pestaña: el backend revoca la familia ante reutilización. */
export function refreshOnce(): Promise<boolean> {
  if (!inflight) {
    inflight = fetch('/bff/auth/refresh', { method: 'POST', headers: { 'content-type': 'application/json' } })
      .then((r) => r.ok)
      .catch(() => false)
      .finally(() => { inflight = null; });
  }
  return inflight;
}

export function __resetRefreshForTests(): void { inflight = null; }

export function redirectToLogin(): void {
  const next = encodeURIComponent(location.pathname + location.search);
  location.assign(`/login?next=${next}`);
}

/** Refresco proactivo: cuando quedan < 60 s de access, refresca una vez. Devuelve el cancelador. */
export function scheduleProactiveRefresh(exp: number | null, onDone?: () => void): () => void {
  if (!exp) return () => undefined;
  const ms = Math.max(0, (exp - 60) * 1000 - Date.now());
  const id = setTimeout(() => { void refreshOnce().then(() => onDone?.()); }, ms);
  return () => clearTimeout(id);
}
```

`src/lib/api/client.ts`:

```ts
import { ApiError, parseProblem } from './problem';
import { redirectToLogin, refreshOnce } from '@/lib/auth/client';

export interface ApiInit extends Omit<RequestInit, 'body'> { body?: unknown; retry?: boolean }

/** fetch al BFF: JSON por defecto, problem+json → ApiError, reintento único tras 401 con refresh single-flight. */
export async function apiFetch<T = unknown>(path: string, init: ApiInit = {}): Promise<T> {
  const { body, retry = true, headers, ...rest } = init;
  const h = new Headers(headers);
  h.set('accept', 'application/json, application/problem+json');
  const isForm = typeof FormData !== 'undefined' && body instanceof FormData;
  if (body !== undefined && !isForm) h.set('content-type', 'application/json');
  const res = await fetch(`/bff/${path.replace(/^\/+/, '')}`, { ...rest, headers: h, body: body === undefined ? undefined : isForm ? (body as FormData) : JSON.stringify(body), credentials: 'same-origin' });
  if (res.ok) return (res.status === 204 ? undefined : await res.json()) as T;
  const err = await parseProblem(res);
  if (res.status === 401 && retry && (err.code === 'TOKEN_INVALID' || err.code === 'UNAUTHORIZED')) {
    const ok = await refreshOnce();
    if (ok) return apiFetch<T>(path, { ...init, retry: false });
    redirectToLogin();
  }
  throw err;
}

export const api = {
  get: <T>(path: string) => apiFetch<T>(path),
  post: <T>(path: string, body?: unknown) => apiFetch<T>(path, { method: 'POST', body }),
  put: <T>(path: string, body?: unknown) => apiFetch<T>(path, { method: 'PUT', body }),
  patch: <T>(path: string, body?: unknown) => apiFetch<T>(path, { method: 'PATCH', body }),
  delete: <T>(path: string) => apiFetch<T>(path, { method: 'DELETE' }),
};
export { ApiError };
```

`src/lib/api/hooks.ts`:

```ts
'use client';
import { useMutation, useQuery, useQueryClient, type UseMutationOptions } from '@tanstack/react-query';
import { api, apiFetch } from './client';
import type { MeResponse } from '@/lib/tenant/types';

export function useApiQuery<T>(key: readonly unknown[], path: string, options: { enabled?: boolean; initialData?: T } = {}) {
  return useQuery<T>({ queryKey: key, queryFn: () => apiFetch<T>(path), ...options });
}

export function useMe() { return useApiQuery<MeResponse>(['me'], 'auth/me'); }

export function useApiMutation<TOut, TIn = void>(fn: (input: TIn) => Promise<TOut>, invalidate: readonly (readonly unknown[])[] = [], options: Omit<UseMutationOptions<TOut, Error, TIn>, 'mutationFn'> = {}) {
  const qc = useQueryClient();
  return useMutation<TOut, Error, TIn>({
    ...options,
    mutationFn: fn,
    onSuccess: async (data, vars, ctx, mutation) => {
      await Promise.all(invalidate.map((k) => qc.invalidateQueries({ queryKey: [...k] })));
      await options.onSuccess?.(data, vars, ctx, mutation);
    },
  });
}

export { api };
```

Run: `pnpm test src/lib/api` → PASS.

- [ ] **Step 3: Sesión en servidor y formulario con API**

`src/lib/auth/server.ts`:

```ts
import 'server-only';
import { cache } from 'react';
import { cookies } from 'next/headers';
import { redirect } from 'next/navigation';
import { COOKIE } from './cookies';
import { isExpired } from './jwt';
import { fetchBackend } from '@/lib/tenant/server';
import { tenantRequest } from '@/lib/tenant/request';
import type { MeResponse } from '@/lib/tenant/types';

export async function getSession(): Promise<{ access: string; kind: 'USER' | 'PLATFORM' } | null> {
  const c = await cookies();
  const access = c.get(COOKIE.access)?.value;
  const kind = c.get(COOKIE.kind)?.value;
  if (!access || isExpired(access) || (kind !== 'USER' && kind !== 'PLATFORM')) return null;
  return { access, kind };
}

/** /me del usuario actual, una vez por petición. */
export const getMe = cache(async (): Promise<MeResponse | null> => {
  const session = await getSession();
  if (!session) return null;
  const { host } = await tenantRequest();
  const res = await fetchBackend('/api/auth/me', { host, accessToken: session.access, cache: 'no-store' });
  if (res.status === 401) return null;
  if (!res.ok) throw new Error(`me failed: ${res.status}`);
  return (await res.json()) as MeResponse;
});

export async function requireSession(nextPath: string): Promise<{ me: MeResponse; access: string }> {
  const session = await getSession();
  const me = session ? await getMe() : null;
  if (!session || !me) redirect(`/bff/auth/refresh?next=${encodeURIComponent(nextPath)}`);
  return { me, access: session.access };
}

export function hasCapability(me: MeResponse, capability: string): boolean {
  return me.capabilities.includes(capability) || me.capabilities.includes('platform:*');
}

export async function requireCapability(nextPath: string, capability: string): Promise<{ me: MeResponse; access: string }> {
  const s = await requireSession(nextPath);
  if (!hasCapability(s.me, capability)) redirect('/forbidden');
  return s;
}

/** Llamada autenticada al backend desde Server Components. Lanza en !ok (las páginas muestran error.tsx). */
export async function serverApi<T>(path: string, access: string, init: RequestInit = {}): Promise<T> {
  const { host } = await tenantRequest();
  const res = await fetchBackend(path, { host, accessToken: access, cache: 'no-store', ...init });
  if (!res.ok) throw new Error(`${path} → ${res.status}`);
  return (await res.json()) as T;
}
```

`src/components/forms/use-api-form.ts`:

```ts
'use client';
import { zodResolver } from '@hookform/resolvers/zod';
import { useState } from 'react';
import { useForm, type DefaultValues, type FieldValues, type Path } from 'react-hook-form';
import type { z } from 'zod';
import { isApiError } from '@/lib/api/problem';

export function useApiForm<S extends z.ZodType<FieldValues>>(opts: { schema: S; defaultValues: DefaultValues<z.infer<S>>; mutate: (values: z.infer<S>) => Promise<unknown>; onSuccess?: () => void | Promise<void> }) {
  const form = useForm<z.infer<S>>({ resolver: zodResolver(opts.schema), defaultValues: opts.defaultValues, mode: 'onBlur' });
  const [formError, setFormError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const onSubmit = form.handleSubmit(async (values) => {
    setFormError(null); setPending(true);
    try {
      await opts.mutate(values);
      await opts.onSuccess?.();
    } catch (e) {
      if (isApiError(e)) {
        const fields = Object.entries(e.fieldErrors);
        for (const [field, message] of fields) form.setError(field as Path<z.infer<S>>, { message });
        if (fields.length === 0) setFormError(e.message || e.code);
      } else {
        setFormError((e as Error).message);
      }
    } finally { setPending(false); }
  });
  return { form, onSubmit, formError, pending, clearFormError: () => setFormError(null) };
}
```

- [ ] **Step 4: Login compartido y páginas de autenticación del tenant**

`src/components/auth/login-form.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { z } from 'zod';
import { Alert, Button, Field, Input, PasswordInput } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { apiFetch } from '@/lib/api/client';

const schema = z.object({ login: z.string().min(1), password: z.string().min(1) });
const safe = (next: string) => (next.startsWith('/') && !next.startsWith('//') ? next : '/');

export function LoginForm({ next }: { next: string }) {
  const t = useTranslations('auth');
  const tc = useTranslations('common');
  const router = useRouter();
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, defaultValues: { login: '', password: '' },
    mutate: (v) => apiFetch('auth/login', { method: 'POST', body: v, retry: false }),
    onSuccess: () => { router.replace(safe(next)); router.refresh(); },
  });
  const { register, formState: { errors } } = form;
  return (
    <form onSubmit={onSubmit} noValidate className="grid gap-5">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor="login" label={t('login')} error={errors.login?.message} required requiredLabel={tc('required')}>
        <Input id="login" autoComplete="username" autoFocus {...register('login')} />
      </Field>
      <Field htmlFor="password" label={t('password')} error={errors.password?.message} required requiredLabel={tc('required')}>
        <PasswordInput id="password" showLabel={tc('showPassword')} hideLabel={tc('hidePassword')} {...register('password')} />
      </Field>
      <Button type="submit" size="lg" loading={pending} className="w-full">{t('signIn')}</Button>
    </form>
  );
}
```

(El BFF devuelve los códigos del backend — `INVALID_CREDENTIALS` 401, `ACCOUNT_LOCKED` 423, `ACCOUNT_SUSPENDED` 403, `RATE_LIMITED` 429 — y `formError` muestra el `detail` ya localizado.)

`src/app/(tenant)/login/page.tsx`:

```tsx
import { getTranslations } from 'next-intl/server';
import { redirect } from 'next/navigation';
import { AuthLayout } from '@/components/app/auth-layout';
import { LoginForm } from '@/components/auth/login-form';
import { Link } from '@/components/ui';
import { getSession } from '@/lib/auth/server';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';

export default async function LoginPage({ searchParams }: { searchParams: Promise<{ next?: string }> }) {
  const { next = '/' } = await searchParams;
  if (await getSession()) redirect(next.startsWith('/') && !next.startsWith('//') ? next : '/');
  const t = await getTranslations('auth');
  const { host } = await tenantRequest();
  const [tenant, theme] = await Promise.all([getTenant(host), getTheme(host)]);
  return (
    <AuthLayout brand={{ name: tenant!.name, logoUrl: theme.logoUrl }} title={t('loginTitle', { tenant: tenant!.name })} subtitle={t('loginSubtitle')} footer={<Link href="/forgot-password">{t('forgot')}</Link>}>
      <LoginForm next={next} />
    </AuthLayout>
  );
}
```

`forgot-password/page.tsx` + `forgot-form.tsx`: `AuthLayout` con `forgotTitle`/`forgotSubtitle` y `footer` `Link` a `/login` (`backToLogin`); formulario `z.object({ email: z.string().email() })` → `apiFetch('auth/password-reset/request', { method: 'POST', body, retry: false })` (202) → estado `done` → `Alert tone="success"` `forgotDone` (siempre, exista o no el correo); `RATE_LIMITED` → `Alert danger` `rateLimited`.

`reset-password/page.tsx` + `reset-form.tsx`: lee `?token=`; sin token → `Alert danger` `resetInvalid`; formulario `z.object({ newPassword: z.string().min(10).max(128), confirm: z.string() }).refine(v => v.newPassword === v.confirm, { path: ['confirm'], message: 'passwordsDiffer' })` (el componente traduce el mensaje `passwordsDiffer`); `help` `passwordHint`; `POST auth/password-reset/confirm { token, newPassword }` (204) → `Alert success` `resetDone` + `Link variant="button" href="/login"` `backToLogin`; `TOKEN_INVALID` → `Alert danger` `resetInvalid`; `PASSWORD_POLICY` → error de campo `newPassword` con `detail`.

`src/app/forbidden/page.tsx`: centrado con `errors.forbiddenTitle`/`forbiddenBody` + `Link href="/"` `common.back`.

- [ ] **Step 5: Proxy: `x-pathname`/`x-preview`; layout `(app)`, shell, inicio y perfil**

En `src/proxy.ts`, tras `requestHeaders.set('x-nonce', nonce)`: `requestHeaders.set('x-pathname', path); requestHeaders.set('x-preview', url.searchParams.get('preview') === '1' ? '1' : '0');`. En `proxy.test.ts` añadir `expect(requestHeader(res, 'x-pathname')).toBe('/register');` al primer test.

`src/components/app/tenant-shell.tsx`:

```tsx
'use client';
import { Globe, Home, Palette, Settings, Shapes, ShieldCheck, Users } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { usePathname, useRouter } from 'next/navigation';
import type { ReactNode } from 'react';
import { AppShell } from './app-shell';
import type { NavSection } from './nav-config';
import { api } from '@/lib/api/client';
import type { MeResponse } from '@/lib/tenant/types';

const can = (me: MeResponse, c: string) => me.capabilities.includes(c);

export function TenantShell({ me, brand, navStyle, supportedLocales, children }: { me: MeResponse; brand: { name: string; logoUrl?: string | null }; navStyle: 'sidebar' | 'topbar'; supportedLocales: readonly string[]; children: ReactNode }) {
  const t = useTranslations('nav');
  const pathname = usePathname();
  const router = useRouter();
  const admin: NavSection['items'] = [];
  if (can(me, 'tenant:settings:manage')) admin.push({ href: '/admin/settings', label: t('settings'), icon: Settings });
  if (can(me, 'tenant:domains:manage')) admin.push({ href: '/admin/domains', label: t('domains'), icon: Globe });
  if (can(me, 'users:view')) admin.push({ href: '/admin/users', label: t('users'), icon: Users }, { href: '/admin/roles', label: t('roles'), icon: ShieldCheck });
  if (can(me, 'tenant:theme:manage')) admin.push({ href: '/admin/theme', label: t('theme'), icon: Palette }, { href: '/design', label: t('design'), icon: Shapes });
  const nav: NavSection[] = [{ label: t('workspace'), items: [{ href: '/', label: t('home'), icon: Home, exact: true }] }];
  if (admin.length) nav.push({ label: t('admin'), items: admin });
  const logout = async () => { await fetch('/bff/auth/logout', { method: 'POST' }); router.replace('/login'); router.refresh(); };
  // Sincroniza la preferencia de idioma del usuario cuando puede editarse (PATCH exige users:manage; ver spec §8).
  const onLocaleChange = can(me, 'users:manage') ? (l: string) => api.patch(`tenant/users/${me.id}`, { locale: l }).then(() => undefined) : undefined;
  return (
    <AppShell nav={nav} user={{ name: me.displayName, email: me.email }} brand={brand} navStyle={navStyle} currentPath={pathname} onLogout={logout} supportedLocales={supportedLocales} onLocaleChange={onLocaleChange}>
      {children}
    </AppShell>
  );
}
```

`src/app/(tenant)/(app)/layout.tsx`:

```tsx
import type { ReactNode } from 'react';
import { cookies, headers } from 'next/headers';
import { TenantShell } from '@/components/app/tenant-shell';
import { requireSession } from '@/lib/auth/server';
import { COOKIE, ONE_YEAR } from '@/lib/auth/cookies';
import { env } from '@/lib/env';
import { isLocale } from '@/lib/i18n/locale';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';

export default async function AppLayout({ children }: { children: ReactNode }) {
  const h = await headers();
  const path = h.get('x-pathname') ?? '/';
  const { me } = await requireSession(path);
  const { host } = await tenantRequest();
  const [tenant, theme] = await Promise.all([getTenant(host), getTheme(host)]);
  const c = await cookies();
  if (!c.get(COOKIE.locale) && isLocale(me.locale)) {
    try { c.set(COOKIE.locale, me.locale, { path: '/', sameSite: 'lax', secure: env().COOKIE_SECURE, maxAge: ONE_YEAR }); } catch { /* respuesta ya iniciada */ }
  }
  if (h.get('x-preview') === '1') return <>{children}</>;
  return (
    <TenantShell me={me} brand={{ name: tenant!.name, logoUrl: theme.logoUrl }} navStyle={theme.tokens.layout.navStyle} supportedLocales={tenant!.supportedLocales}>
      {children}
    </TenantShell>
  );
}
```

`src/app/(tenant)/(app)/page.tsx`:

```tsx
import { Globe, Palette, Users, type LucideIcon } from 'lucide-react';
import { getTranslations } from 'next-intl/server';
import { Card, CardContent, CardHeader, CardTitle, Hero, Link, Widget } from '@/components/ui';
import { hasCapability, requireSession, serverApi } from '@/lib/auth/server';

interface DomainView { id: string; kind: string; verificationStatus: string }

export default async function HomePage() {
  const t = await getTranslations('home');
  const tn = await getTranslations('nav');
  const { me, access } = await requireSession('/');
  const isAdmin = hasCapability(me, 'tenant:domains:manage');
  const domains = isAdmin ? await serverApi<DomainView[]>('/api/tenant/domains', access).catch(() => []) : [];
  const customPending = domains.some((d) => d.kind === 'CUSTOM' && d.verificationStatus !== 'VERIFIED');
  const quick: { href: string; label: string; icon: LucideIcon }[] = [];
  if (hasCapability(me, 'users:view')) quick.push({ href: '/admin/users', label: tn('users'), icon: Users });
  if (isAdmin) quick.push({ href: '/admin/domains', label: tn('domains'), icon: Globe });
  if (hasCapability(me, 'tenant:theme:manage')) quick.push({ href: '/admin/theme', label: tn('theme'), icon: Palette });
  return (
    <div className="flex flex-col gap-7">
      <Hero title={t('greeting', { name: me.displayName.split(' ')[0] ?? me.displayName })} subtitle={t('subtitle')} />
      {quick.length ? (
        <section aria-labelledby="quick">
          <h2 id="quick" className="ds-overline mb-3">{t('quickActions')}</h2>
          <div className="grid gap-4 sm:grid-cols-3">
            {quick.map(({ href, label, icon: Icon }) => (
              <Link key={href} href={href} className="no-underline hover:no-underline">
                <Card interactive className="flex items-center gap-3"><Icon className="size-5 text-accent" strokeWidth={1.75} aria-hidden /><span className="text-sm font-medium text-fg-primary">{label}</span></Card>
              </Link>
            ))}
          </div>
        </section>
      ) : null}
      {isAdmin && customPending ? (
        <Card>
          <CardHeader><CardTitle>{t('firstSteps')}</CardTitle></CardHeader>
          <CardContent>
            <p className="text-fg-muted">{t('firstStepsDescription')}</p>
            <ul className="mt-4 grid gap-2 text-sm">
              <li><Link href="/admin/domains">{t('stepDomain')}</Link></li>
              <li><Link href="/admin/users">{t('stepUsers')}</Link></li>
              <li><Link href="/admin/theme">{t('stepTheme')}</Link></li>
            </ul>
          </CardContent>
        </Card>
      ) : null}
      <Widget title="Lumen"><p className="text-sm text-fg-muted">{t('aiTeaser')}</p></Widget>
    </div>
  );
}
```

`(app)/loading.tsx`: `Skeleton variant="text" className="h-8 w-64"` + grid de 3 `Skeleton` rect.

`(app)/profile/page.tsx`: `requireSession('/profile')`; `PageHeader` `profile.title/description`; `KeyValue columns=2` (nombre, correo, idioma, zona horaria); si `hasCapability(me,'users:manage')` → `<ProfileForm me={me} />` (`PATCH tenant/users/{me.id}` `{ displayName, locale, timezone }`; `Select` locale `es|en`; `Input` timezone con `help` "p. ej. America/Guayaquil"; toast `profile.saved` + `router.refresh()`), si no → `Alert tone="info"` `profile.readOnly`; debajo `<ChangePasswordForm />`: `z.object({ currentPassword: z.string().min(1), newPassword: z.string().min(10).max(128), confirm: z.string() }).refine(...)` → `POST auth/password/change { currentPassword, newPassword }` → toast `auth.passwordChanged` + reset del formulario; `INVALID_CREDENTIALS` → campo `currentPassword`; `PASSWORD_POLICY` → `newPassword`.

Borrar `src/app/(tenant)/page.tsx`.

- [ ] **Step 6: Verificación y commit**

Con backend dev + `pnpm dev`: `http://demo.localhost:3000/login` con el admin de Task 5 → inicio con shell y nav completa; `/profile` cambia contraseña; `/design` muestra la galería dentro del shell y `/design?preview=1` sin shell; `/forbidden` directo renderiza.

Run: `pnpm test && pnpm lint && pnpm typecheck && pnpm build` → 0.

```bash
git add frontend
git commit -m "feat(frontend): cliente API con refresh single-flight, sesión en servidor, login/recuperación del tenant, shell por capabilities, inicio y perfil

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 11: Frontend — plataforma: landing, registro de institución, login y consola (instituciones, temas)

**Files:**
- Rewrite: `frontend/src/app/(platform)/page.tsx`; Create: `(platform)/register/page.tsx`, `register/register-wizard.tsx`, `register/register-wizard.test.tsx`, `register/done/page.tsx`, `register/done/done-view.tsx`, `(platform)/login/page.tsx`
- Create: `(platform)/console/layout.tsx`, `console/page.tsx`, `console/loading.tsx`, `console/tenants/page.tsx`, `console/tenants/tenants-table.tsx`, `console/tenants/[id]/page.tsx`, `console/themes/page.tsx`, `console/themes/themes-table.tsx`
- Create: `frontend/src/components/app/platform-shell.tsx`; Modify: `frontend/src/components/app/auth-layout.tsx` (prop `width?: 'md'|'xl'`)
- Create: `frontend/src/lib/api/types.ts` (DTOs compartidos; Task 12 añade los de admin)

**Interfaces:**
- Consumes: Tasks 7–10; backend `GET /api/public/slugs/{slug}/availability`, `POST /api/public/registrations`, `GET /api/platform/tenants`, `POST /api/platform/tenants/{id}/suspend|activate`, `GET /api/platform/tenants/{id}`, `GET /api/platform/themes`, `PATCH /api/platform/themes/{code}`.
- Produces: rutas de plataforma; `PlatformShell`; `sessionStorage['av_registration']` con `TenantRegistrationResult`; DTOs `PageResponse<T>`, `TenantInfo` (reexport), `TenantRegistrationResult`, `ThemeSummary`.

`lib/api/types.ts`:

```ts
export interface PageResponse<T> { content: T[]; totalElements: number; page: number; size: number }
export interface TenantRegistrationResult { tenantId: string; slug: string; loginUrl: string; customDomain: { hostname: string; status: string; txtRecordName: string; txtRecordValue: string } | null }
export interface ThemeSummary { code: string; name: string; description: string; tokens: import('@/lib/theme/schema').ThemeTokens; enabled: boolean }
export type { TenantInfo } from '@/lib/tenant/types';
```

- [ ] **Step 1: Landing y login de plataforma**

`(platform)/page.tsx` (servidor): si `getSession()?.kind === 'PLATFORM'` → `redirect('/console/tenants')`; `main` centrado: `<img src="/brand/logo-lockup.svg" alt="Aulas Virtuales" width={200} height={40} />`, `h1` `platform.landingTitle` (`text-[44px] font-semibold tracking-tighter`), `p` `landingSubtitle`, `Link variant="button" size="lg" href="/register"` `cta`, `Link href="/login"` `platformAccess`.

`(platform)/login/page.tsx`: si hay sesión `PLATFORM` → redirect a `next`; `AuthLayout brand={{ name: 'Aulas Virtuales' }} title={t('platformLoginTitle')}` con `<LoginForm next={next ?? '/console/tenants'} />`.

- [ ] **Step 2: Asistente de registro con test**

`register/register-wizard.test.tsx`:

```tsx
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { RegisterWizard } from './register-wizard';

const ok = (body: unknown) => Response.json(body);
const problem = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: { 'content-type': 'application/problem+json' } });

async function fillToStep3(slug = 'demo') {
  await userEvent.type(screen.getByLabelText(/Nombre de la institución/), 'Demo');
  await userEvent.click(screen.getByRole('button', { name: 'Continuar' }));
  await userEvent.type(screen.getByLabelText(/Subdominio/), slug);
  await waitFor(() => expect(screen.getByText(`Disponible: ${slug}.aulasvirtuales.cloud`)).toBeInTheDocument(), { timeout: 2000 });
  await userEvent.click(screen.getByRole('button', { name: 'Continuar' }));
}

describe('RegisterWizard', () => {
  beforeEach(() => { vi.restoreAllMocks(); sessionStorage.clear(); });

  it('checks slug availability with debounce and shows the hostname', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(ok({ slug: 'demo', available: true, hostname: 'demo.aulasvirtuales.cloud' }));
    render(<RegisterWizard baseDomain="aulasvirtuales.cloud" />);
    await fillToStep3();
    expect(spy).toHaveBeenCalledWith(expect.stringContaining('/bff/public/slugs/demo/availability'), expect.anything());
  });

  it('maps backend field errors on submit and jumps to the right step', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => String(input).includes('/availability')
      ? ok({ slug: 'demo', available: true, hostname: 'demo.aulasvirtuales.cloud' })
      : problem(422, { status: 422, code: 'PASSWORD_POLICY', detail: 'La contraseña no cumple la política: al menos un símbolo', errors: [{ field: 'adminPassword', message: 'al menos un símbolo' }] }));
    render(<RegisterWizard baseDomain="aulasvirtuales.cloud" />);
    await fillToStep3();
    await userEvent.type(screen.getByLabelText(/Tu nombre/), 'Ana');
    await userEvent.type(screen.getByLabelText(/Tu correo/), 'ana@demo.test');
    await userEvent.type(screen.getByLabelText(/^Contraseña/), 'Contrasena1234');
    await userEvent.click(screen.getByRole('button', { name: 'Crear institución' }));
    expect(await screen.findByText('al menos un símbolo')).toBeInTheDocument();
  });
});
```

`register/register-wizard.tsx` (cliente). Esquema:

```ts
const HOST = /^(?=.{1,253}$)(?!-)[a-z0-9-]{1,63}(?<!-)(\.(?!-)[a-z0-9-]{1,63}(?<!-))+$/;
const schema = z.object({
  institutionName: z.string().min(2).max(200),
  slug: z.string().regex(/^[a-z0-9](?:[a-z0-9-]{1,61}[a-z0-9])?$/),
  useCustomDomain: z.boolean(),
  customDomain: z.string().max(253).optional().or(z.literal('')),
  adminDisplayName: z.string().min(2).max(200),
  adminEmail: z.string().email(),
  adminPassword: z.string().min(10).max(128),
  locale: z.enum(['es', 'en']),
}).refine((v) => !v.useCustomDomain || HOST.test(v.customDomain ?? ''), { path: ['customDomain'], message: 'invalid' });
```

Estado `step: 1|2|3`; un solo `useForm` (`mode: 'onBlur'`). Paso 1: `institutionName`. Paso 2: `slug` (`Input` con `trailing` `.{baseDomain}`), `useEffect` con debounce 400 ms sobre `watch('slug')` válido → `apiFetch<{ available, hostname }>(`public/slugs/${slug}/availability`, { retry: false })` → estado `checking|available(hostname)|taken` mostrado con `FormMessage` (`slugChecking`/`slugAvailable {hostname}`/`slugTaken`); `Switch` `useOwnDomain`; `Input` `customDomain` condicional con `help` `customDomainHelp`. Paso 3: `adminDisplayName`, `adminEmail`, `PasswordInput` `adminPassword` (`autoComplete="new-password"`, `help` `passwordHint`, medidor local: 4 reglas → `ProgressBar` value 25/50/75/100, tone danger/warning/accent/success), `Select` `locale`. Indicador de pasos: `ol` con `aria-current="step"`. Botones `Volver`/`Continuar` (`form.trigger` de los campos del paso); el último `Crear institución` (loading `creating`) → `apiFetch<TenantRegistrationResult>('public/registrations', { method: 'POST', retry: false, body: { institutionName, slug, customDomain: useCustomDomain ? customDomain : null, adminEmail, adminPassword, adminDisplayName, locale } })` → `sessionStorage.setItem('av_registration', JSON.stringify(result))` → `router.push('/register/done')`. Errores: `SLUG_TAKEN`/`SLUG_INVALID` → campo `slug` y `setStep(2)`; `DOMAIN_TAKEN`/`DOMAIN_INVALID` → `customDomain` y `setStep(2)`; `PASSWORD_POLICY`/`VALIDATION` → campos (paso 3); `RATE_LIMITED` y resto → `Alert`.

`register/page.tsx`: `AuthLayout width="xl"` con `register.title/subtitle` y `<RegisterWizard baseDomain={env().APP_BASE_DOMAIN} />`. `auth-layout.tsx`: prop `width` → `max-w-md | max-w-xl`.

`register/done/page.tsx` → `<DoneView baseDomain={env().APP_BASE_DOMAIN} />`. `done-view.tsx` (cliente): lee `sessionStorage['av_registration']`; sin dato → `router.replace('/register')`; calcula `loginUrl`: si `window.location.hostname` termina en `localhost`, `http://${slug}.localhost:${window.location.port}/login`, si no, el `loginUrl` del backend; `EmptyState illustration="success"` con `doneTitle`, `doneBody {url}` y `Link variant="button" href={loginUrl}` `goToLogin`; si `customDomain` → `Card` `txtTitle`/`txtBody`, `KeyValue` (`txtName`→`txtRecordName`, `txtValue`→`txtRecordValue`) con `IconButton` copiar (`navigator.clipboard.writeText` → toast `copied`) y `Alert tone="info"` `pendingNote`.

- [ ] **Step 3: Consola de plataforma**

`components/app/platform-shell.tsx`: como `TenantShell` con nav fija `[{ label: t('platform'), items: [{ href: '/console/tenants', label: t('tenants'), icon: Building2 }, { href: '/console/themes', label: t('themes'), icon: Palette }, { href: '/console/design', label: t('design'), icon: Shapes }] }]`, `brand={{ name: 'Aulas Virtuales' }}`, `navStyle="sidebar"`, `profileHref={null}`, logout → `/login`.

`console/layout.tsx`: `const { me } = await requireSession(path); if (me.kind !== 'PLATFORM') redirect('/login?next=' + encodeURIComponent(path));` → `PlatformShell` (sin shell si `x-preview === '1'`). `console/page.tsx`: `redirect('/console/tenants')`.

`console/tenants/page.tsx`: `?page=` (default 0); `serverApi<PageResponse<TenantInfo>>('/api/platform/tenants?page=N&size=50', access)`; `PageHeader` `platform.tenants` + `<TenantsTable initial={data} page={N} />`.

`console/tenants/tenants-table.tsx` (cliente): `useApiQuery(['platform','tenants',page], 'platform/tenants?page=…&size=50', { initialData })`; `Table` con nombre (`Link` a `/console/tenants/{id}`), slug, host primario, estado (`Badge` ACTIVE success / SUSPENDED danger / PENDING warning, texto `statusX`), acciones (`DropdownMenu` → `suspend`/`activate` abren `AlertDialog` controlado → `useApiMutation((id) => api.post(`platform/tenants/${id}/suspend|activate`), [['platform','tenants']])` → toast); `Pagination` (`router.push('?page=')`); `TableEmpty` `noTenants`.

`console/tenants/[id]/page.tsx`: `serverApi<TenantInfo>('/api/platform/tenants/{id}')` → `PageHeader` con `Breadcrumbs` (`tenants` → nombre) + `KeyValue columns=2` (nombre, slug, estado, idioma por defecto, idiomas, host primario, id).

`console/themes/page.tsx` + `themes-table.tsx`: `GET platform/themes` → `Table`: muestra (3 `span` `size-5 rounded-full ring-1 ring-border-subtle` con `style={{ background: t.tokens.color.bg.app }}` / `accent.default` / `fg.primary` — datos, no literales), nombre + `Badge accent` `defaultTheme` si `code === 'aulas'`, descripción, fuente `tokens.font.sans`, `Switch` `enabled` (`disabled` para `aulas`) → `api.patch(`platform/themes/${code}`, { enabled })` → invalidar.

`console/loading.tsx`: skeleton de tabla (cabecera + 5 filas de `Skeleton text`).

- [ ] **Step 4: Verificación y commit**

Con backend dev: `http://localhost:3000` → landing → registro de `demo2` → `/register/done` con URL `http://demo2.localhost:3000/login` → login en ella; login de plataforma con `PLATFORM_ADMIN_*` de `application-dev.yml` → `/console/tenants` lista `demo`, `demo2`; suspender/activar; `/console/themes` alterna `campus`; `/console/design` galería.

Run: `pnpm test && pnpm lint && pnpm typecheck && pnpm build` → 0.

```bash
git add frontend
git commit -m "feat(frontend): landing, asistente de registro de instituciones, login y consola de plataforma (instituciones y temas)

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---
### Task 12: Frontend — administración del tenant: ajustes, dominios, usuarios, roles

**Files:**
- Create bajo `frontend/src/app/(tenant)/(app)/admin/`: `loading.tsx`; `settings/page.tsx`, `settings/settings-form.tsx`; `domains/page.tsx`, `domains/domains-view.tsx`, `domains/domains-view.test.tsx`, `domains/add-domain-dialog.tsx`; `users/page.tsx`, `users/users-table.tsx`, `users/create-user-dialog.tsx`, `users/[id]/page.tsx`, `users/[id]/user-detail.tsx`; `roles/page.tsx`
- Modify: `frontend/src/lib/api/types.ts` (DTOs de admin), `frontend/messages/es.json` + `en.json` (añadir `admin.users.saveRoles`, `admin.users.saveRolesDone` si faltan)

**Interfaces:**
- Consumes: Tasks 7–10; backend `GET/PUT /api/tenant/settings`, `GET/POST /api/tenant/domains`, `POST /api/tenant/domains/{id}/verify|primary`, `DELETE /api/tenant/domains/{id}`, `GET/POST /api/tenant/users`, `GET/PATCH /api/tenant/users/{id}`, `PUT /api/tenant/users/{id}/roles`, `GET /api/tenant/roles`.
- Produces: pantallas de administración con guardias `requireCapability`; DTOs `DomainView`, `UserAccount`, `UserWithRoles`, `RoleView`, `CreateUser`, `PatchUser`.

DTOs a añadir en `lib/api/types.ts` (verificar nombres exactos contra `TenantUserController.CreateUser`/`PatchUser` y `DomainView` del backend antes de implementar; ajustar si difieren):

```ts
export interface DomainView { id: string; hostname: string; kind: 'SUBDOMAIN' | 'CUSTOM'; primary: boolean; verificationStatus: 'PENDING' | 'VERIFIED'; txtRecordName: string | null; txtRecordValue: string | null; verifiedAt: string | null }
export interface UserAccount { id: string; tenantId: string; username: string; email: string; displayName: string; status: 'PENDING' | 'ACTIVE' | 'SUSPENDED'; locale: string; timezone: string; authMethod: string; locked: boolean }
export interface UserWithRoles { user: UserAccount; roles: string[] }
export interface RoleView { id: string; code: string; name: string; archetype: string | null }
export interface CreateUser { username: string; email: string; displayName: string; password: string; locale?: 'es' | 'en'; timezone?: string; roles?: string[] }
export interface PatchUser { displayName?: string; locale?: 'es' | 'en'; timezone?: string; status?: 'ACTIVE' | 'SUSPENDED' }
```

- [ ] **Step 1: Ajustes**

`settings/page.tsx`: `const { access } = await requireCapability('/admin/settings', 'tenant:settings:manage'); const tenant = await serverApi<TenantInfo>('/api/tenant/settings', access);` → `PageHeader` (`admin.settings.title/description`) + `<SettingsForm initial={tenant} />`.

`settings-form.tsx`: `useApiForm` con

```ts
const schema = z.object({ name: z.string().min(2).max(200), defaultLocale: z.enum(['es', 'en']), supportedLocales: z.array(z.enum(['es', 'en'])).min(1) })
  .refine((v) => v.supportedLocales.includes(v.defaultLocale), { path: ['defaultLocale'], message: 'defaultNotSupported' });
```

`Input` nombre, `Select` idioma por defecto, `Checkbox` por idioma (controlados con `Controller`), `PUT tenant/settings { name, defaultLocale, supportedLocales, settings: {} }` → toast `saved` + `router.refresh()`. (`settings: {}` conserva la política actual: comprobar en `TenantAdminService.updateSettings` que `settings` vacío no borra la configuración existente; si la reemplaza, enviar `initial.settings`.)

- [ ] **Step 2: Dominios (test primero)**

`domains/domains-view.test.tsx`:

```tsx
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { DomainsView } from './domains-view';
import type { DomainView } from '@/lib/api/types';

const domains: DomainView[] = [
  { id: 'd1', hostname: 'demo.aulasvirtuales.cloud', kind: 'SUBDOMAIN', primary: true, verificationStatus: 'VERIFIED', txtRecordName: null, txtRecordValue: null, verifiedAt: '2026-10-06T00:00:00Z' },
  { id: 'd2', hostname: 'aulas.demo.edu', kind: 'CUSTOM', primary: false, verificationStatus: 'PENDING', txtRecordName: '_aulasvirtuales-verify.aulas.demo.edu', txtRecordValue: 'av-verify=abc', verifiedAt: null },
];

describe('DomainsView', () => {
  beforeEach(() => vi.restoreAllMocks());
  it('shows TXT instructions for pending custom domains and a verify-failed callout', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(JSON.stringify({ status: 422, code: 'DOMAIN_VERIFICATION_FAILED', detail: 'No se encontró el registro TXT esperado en aulas.demo.edu.' }), { status: 422, headers: { 'content-type': 'application/problem+json' } }));
    render(<DomainsView initial={domains} />);
    expect(screen.getByText('_aulasvirtuales-verify.aulas.demo.edu')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Verificar' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('No se encontró el registro TXT');
  });
  it('primary domain has no remove action', () => {
    render(<DomainsView initial={domains} />);
    expect(screen.getAllByRole('button', { name: 'Eliminar' })).toHaveLength(1);
  });
});
```

`domains/domains-view.tsx` (cliente): `useApiQuery<DomainView[]>(['domains'], 'tenant/domains', { initialData: initial })`; `PageHeader` con acción `<AddDomainDialog />`; una `Card` por dominio: hostname (`font-medium`), `Badge` tipo (`kindSUBDOMAIN|kindCUSTOM`), `Badge` estado (`verified` success / `pending` warning), `Badge accent dot` `primary` si lo es; para `CUSTOM` + `PENDING`: `KeyValue` (`txtName`, `txtValue`) con `IconButton` copiar y `Button` `verify` → `useApiMutation((id) => api.post(`tenant/domains/${id}/verify`), [['domains']])`; éxito → toast `verifiedToast`; `DOMAIN_VERIFICATION_FAILED` → `Alert tone="danger"` inline (por dominio) con el `detail`. Acciones (`DropdownMenu` o botones): `makePrimary` (solo `VERIFIED` no primario) → `POST …/primary`; `remove` (no primario) → `AlertDialog` `removeConfirm {hostname}`/`removeBody` → `DELETE tenant/domains/{id}`. Sin `CUSTOM` → `EmptyState` `empty`/`emptyBody` con acción añadir (además de la lista del subdominio).

`add-domain-dialog.tsx`: `Dialog` controlado con `Field hostname` (regex `HOST` de Task 11, exportarla desde `@/lib/utils/hostname.ts` y reutilizar) → `api.post('tenant/domains', { hostname })` → invalidar `['domains']`, cerrar; `DOMAIN_TAKEN`/`DOMAIN_INVALID` → campo.

`domains/page.tsx`: `requireCapability('/admin/domains', 'tenant:domains:manage')` + `serverApi<DomainView[]>('/api/tenant/domains', access)` → `<DomainsView initial />`.

- [ ] **Step 3: Usuarios y roles**

`users/page.tsx`: `const { me, access } = await requireCapability('/admin/users', 'users:view')`; `?page=`; `serverApi<PageResponse<UserAccount>>('/api/tenant/users?page=N&size=50', access)`; `<UsersTable initial page canManage={hasCapability(me,'users:manage')} />`.

`users/users-table.tsx` (cliente): `Table` (nombre con `Avatar size="sm" seed={id}` + `Link` a `/admin/users/{id}`, usuario, correo, estado `Badge` (`statusX`), `Badge tone="danger"` `locked` si procede), `Pagination` (`router.push(`?page=${p}`)`), `TableEmpty` `empty`; acción `create` (`CreateUserDialog`) solo si `canManage`.

`users/create-user-dialog.tsx`: `Dialog` + `useApiForm` con `z.object({ username: z.string().regex(/^[a-z0-9._-]{3,64}$/), email: z.string().email(), displayName: z.string().min(2).max(200), password: z.string().min(10).max(128), locale: z.enum(['es','en']), roles: z.array(z.string()) })`; roles como `Checkbox` por `RoleView` de `useApiQuery(['roles'], 'tenant/roles')`; `mutate`: `const created = await api.post<UserWithRoles>('tenant/users', { username, email, displayName, password, locale, roles })`; si el backend ignora `roles` en la creación (`created.roles` no coincide), `await api.put(`tenant/users/${created.user.id}/roles`, { roles })`; invalidar `['users']`; toast `created`; errores `CONFLICT` → `username` o `email` según el `detail`; `PASSWORD_POLICY` → `password`.

`users/[id]/page.tsx`: `const { me, access } = await requireCapability('/admin/users/'+id, 'users:view')`; `Promise.all([serverApi<UserWithRoles>(`/api/tenant/users/${id}`), serverApi<RoleView[]>('/api/tenant/roles')])` → `PageHeader` con `Breadcrumbs` (`users` → nombre) + `<UserDetail initial roles canManage={hasCapability(me,'users:manage')} canManageRoles={hasCapability(me,'roles:manage')} />`.

`users/[id]/user-detail.tsx` (cliente): `KeyValue columns=2` (usuario, correo, método de acceso, bloqueado sí/no); si `canManage` → formulario `PATCH tenant/users/{id}` `{ displayName, locale, timezone, status }` (`Select` estado `ACTIVE|SUSPENDED`; si `PENDING`, mostrar `Badge` y no permitir cambiar) → toast `saved` + `router.refresh()`; sección roles: `Checkbox` por rol (marcados los de `initial.roles`) + `Button` `saveRoles` → `PUT tenant/users/{id}/roles { roles }` (si `canManageRoles`; si no, solo lectura con `Badge` por rol) → toast `rolesSaved`; `CONFLICT` → `Alert tone="danger"` `lastAdmin`.

Añadir a `messages/*.json`: `admin.users.saveRoles: "Guardar roles"` (en: "Save roles").

`roles/page.tsx`: `requireCapability('/admin/roles', 'users:view')`; `serverApi<RoleView[]>('/api/tenant/roles')` → `PageHeader` + `Table` código (`font-mono text-xs`), nombre, arquetipo (`Badge` accent para MANAGER, neutral para AUTHENTICATED, sin badge si null).

`admin/loading.tsx`: `Skeleton` de `PageHeader` + tabla (cabecera + 5 filas).

- [ ] **Step 4: Verificación y commit**

Con backend dev, como admin de `demo`: ajustes (cambiar nombre → `Brand` actualizado tras refresh), añadir `aulas.demo.test` → TXT visible → `Verificar` → callout; crear `prof1` con un rol del catálogo real, abrir ficha, suspender, quitar roles; entrar como `prof1` (sin roles) → solo Inicio y Perfil; `/admin/users` → `/forbidden`.

Run: `pnpm test && pnpm lint && pnpm typecheck && pnpm build` → 0.

```bash
git add frontend
git commit -m "feat(frontend): administración del tenant — ajustes, dominios con verificación TXT, usuarios con roles y catálogo de roles

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 13: Frontend — editor de tema con vista previa en vivo y subida de logo/favicon

**Files:**
- Create bajo `frontend/src/app/(tenant)/(app)/admin/theme/`: `page.tsx`, `theme-editor.tsx`, `catalog-picker.tsx`, `token-fields.tsx`, `token-fields.test.tsx`, `brand-uploader.tsx`, `custom-css-field.tsx`, `preview-frame.tsx`, `theme-errors.test.ts`
- Create: `frontend/src/lib/theme/editor.ts`, `frontend/src/lib/theme/editor.test.ts`
- Create: `frontend/src/lib/storage/upload.ts`, `frontend/src/lib/storage/upload.test.ts`
- Create: `frontend/src/app/bff/revalidate/route.ts`
- Modify: `frontend/src/lib/api/types.ts` (`TenantThemeView`, `ThemeUpdate`, `UploadTicket`, `AssetView`)

**Interfaces:**
- Consumes: Tasks 4, 7–10; backend `GET /api/tenant/themes` (`ThemeSummary[]`), `GET /api/tenant/theme` (`TenantThemeView { themeCode, overrides, logoAssetId, faviconAssetId, customCss, version }`), `PUT /api/tenant/theme` (`ThemeUpdate { themeCode, overrides, logoAssetId, faviconAssetId, customCss }`), `POST /api/tenant/assets/uploads` (`UploadRequest { filename, contentType, sizeBytes, visibility }` → `UploadTicket { assetId, uploadUrl, headers, expiresAt }`), `POST /api/tenant/assets/{id}/complete` → `AssetView { id, contentType, sizeBytes, originalFilename, visibility, status, url }`.
- Produces: `/admin/theme`; `uploadAsset(file, visibility, onProgress?)`; `diffOverrides(base, current)`, `setTokenAt(tokens, path, value)`, `getTokenAt(tokens, path)`; `POST /bff/revalidate` → `204`.

- [ ] **Step 1: `editor.ts` con test**

`src/lib/theme/editor.test.ts`:

```ts
import aulas from './fixtures/aulas.json';
import { themeTokensSchema } from './schema';
import { diffOverrides, getTokenAt, setTokenAt } from './editor';

const base = themeTokensSchema.parse(aulas);

describe('theme editor helpers', () => {
  it('diffOverrides returns only changed leaves', () => {
    const current = setTokenAt(base, 'color.accent.default', '#112233');
    expect(diffOverrides(base, current)).toEqual({ color: { accent: { default: '#112233' } } });
  });
  it('diffOverrides returns {} when equal', () => {
    expect(diffOverrides(base, structuredClone(base))).toEqual({});
  });
  it('setTokenAt handles numbers and enums; getTokenAt reads back', () => {
    expect(setTokenAt(base, 'radius.xl', 24).radius.xl).toBe(24);
    expect(setTokenAt(base, 'colorScheme', 'dark').colorScheme).toBe('dark');
    expect(getTokenAt(base, 'font.sans')).toBe('Geist');
  });
});
```

`src/lib/theme/editor.ts`:

```ts
import type { ThemeOverrides, ThemeTokens } from './schema';

type Plain = Record<string, unknown>;

/** Diferencia profunda base→current: solo hojas distintas (lo que se guarda como overrides). */
export function diffOverrides(base: ThemeTokens, current: ThemeTokens): ThemeOverrides {
  const walk = (b: Plain, c: Plain): Plain | undefined => {
    const out: Plain = {};
    for (const [k, v] of Object.entries(c)) {
      const bv = b[k];
      if (v && typeof v === 'object' && !Array.isArray(v)) {
        const inner = walk((bv ?? {}) as Plain, v as Plain);
        if (inner) out[k] = inner;
      } else if (v !== bv) out[k] = v;
    }
    return Object.keys(out).length ? out : undefined;
  };
  return (walk(base as unknown as Plain, current as unknown as Plain) ?? {}) as ThemeOverrides;
}

/** Copia con el valor en la ruta `a.b.c`. */
export function setTokenAt(tokens: ThemeTokens, path: string, value: unknown): ThemeTokens {
  const copy = structuredClone(tokens) as unknown as Plain;
  const keys = path.split('.');
  let cursor: Plain = copy;
  for (const k of keys.slice(0, -1)) cursor = cursor[k] as Plain;
  cursor[keys[keys.length - 1]!] = value;
  return copy as unknown as ThemeTokens;
}

export function getTokenAt(tokens: ThemeTokens, path: string): unknown {
  return path.split('.').reduce<unknown>((acc, k) => (acc as Plain | undefined)?.[k], tokens);
}
```

- [ ] **Step 2: `upload.ts` con test**

`src/lib/storage/upload.test.ts`:

```ts
import { uploadAsset } from './upload';

describe('uploadAsset', () => {
  it('requests a ticket, PUTs with the signed headers and completes', async () => {
    const calls: { url: string; method: string; headers: Record<string, string> }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      calls.push({ url, method: init?.method ?? 'GET', headers: Object.fromEntries(new Headers(init?.headers).entries()) });
      if (url.endsWith('/bff/tenant/assets/uploads')) return Response.json({ assetId: 'a1', uploadUrl: 'https://s3.test/aulas/t/x/pub/2026/a1?sig=1', headers: { 'Content-Type': 'image/png', 'If-None-Match': '*' }, expiresAt: '2026-10-06T00:10:00Z' });
      if (url.startsWith('https://s3.test/')) return new Response(null, { status: 200 });
      if (url.endsWith('/bff/tenant/assets/a1/complete')) return Response.json({ id: 'a1', url: 'https://s3.test/aulas/t/x/pub/2026/a1', status: 'READY' });
      throw new Error(url);
    });
    const file = new File([new Uint8Array([1, 2, 3])], 'logo.png', { type: 'image/png' });
    const progress: number[] = [];
    const asset = await uploadAsset(file, 'PUBLIC', (p) => progress.push(p));
    expect(asset.id).toBe('a1');
    expect(calls[1]).toMatchObject({ method: 'PUT', headers: { 'content-type': 'image/png', 'if-none-match': '*' } });
    expect(progress.at(-1)).toBe(100);
  });
});
```

`src/lib/storage/upload.ts`:

```ts
import { api } from '@/lib/api/client';
import type { AssetView, UploadTicket } from '@/lib/api/types';

/** Ticket prefirmado → PUT directo a S3 con TODAS las cabeceras firmadas → complete. Progreso por fases (archivos ≤ 1 MB). */
export async function uploadAsset(file: File, visibility: 'PUBLIC' | 'PRIVATE', onProgress?: (percent: number) => void): Promise<AssetView> {
  const ticket = await api.post<UploadTicket>('tenant/assets/uploads', { filename: file.name, contentType: file.type, sizeBytes: file.size, visibility });
  onProgress?.(10);
  const put = await fetch(ticket.uploadUrl, { method: 'PUT', headers: ticket.headers, body: file });
  if (!put.ok) throw new Error(`upload failed: ${put.status}`);
  onProgress?.(90);
  const asset = await api.post<AssetView>(`tenant/assets/${ticket.assetId}/complete`);
  onProgress?.(100);
  return asset;
}
```

Tipos en `lib/api/types.ts`:

```ts
export interface TenantThemeView { themeCode: string; overrides: import('@/lib/theme/schema').ThemeOverrides; logoAssetId: string | null; faviconAssetId: string | null; customCss: string; version: number }
export interface ThemeUpdate { themeCode: string; overrides: import('@/lib/theme/schema').ThemeOverrides; logoAssetId: string | null; faviconAssetId: string | null; customCss: string }
export interface UploadTicket { assetId: string; uploadUrl: string; headers: Record<string, string>; expiresAt: string }
export interface AssetView { id: string; contentType: string; sizeBytes: number; originalFilename: string; visibility: string; status: string; url: string | null }
```

- [ ] **Step 3: Tests de errores del tema y de `TokenFields`**

`theme-errors.test.ts`:

```ts
import { parseProblem } from '@/lib/api/problem';

it('THEME_INVALID detail becomes a field error keyed by token path', async () => {
  const res = new Response(JSON.stringify({ status: 422, code: 'THEME_INVALID', detail: 'La personalización del tema no es válida: color.bg.foo: clave desconocida' }), { status: 422, headers: { 'content-type': 'application/problem+json' } });
  expect((await parseProblem(res)).fieldErrors).toEqual({ 'color.bg.foo': 'clave desconocida' });
});
```

`token-fields.test.tsx`:

```tsx
import aulas from '@/lib/theme/fixtures/aulas.json';
import { setTokenAt } from '@/lib/theme/editor';
import { themeTokensSchema } from '@/lib/theme/schema';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { TokenFields } from './token-fields';

const base = themeTokensSchema.parse(aulas);

it('marks an invalid token, shows its error and resets to the base value', async () => {
  const onChange = vi.fn();
  render(<TokenFields base={base} current={setTokenAt(base, 'color.accent.default', '#112233')} onChange={onChange} errors={{ 'color.accent.default': 'color hex #RRGGBB' }} />);
  const input = screen.getByLabelText('Acento · default');
  expect(input).toHaveAttribute('aria-invalid', 'true');
  expect(screen.getByText('color hex #RRGGBB')).toBeInTheDocument();
  await userEvent.click(screen.getByRole('button', { name: 'Restablecer al valor del tema' }));
  expect(onChange).toHaveBeenCalledWith('color.accent.default', '#5d54e8');
});
```

- [ ] **Step 4: Implementar el editor**

`page.tsx`: `const { access } = await requireCapability('/admin/theme', 'tenant:theme:manage'); const [catalog, current] = await Promise.all([serverApi<ThemeSummary[]>('/api/tenant/themes', access), serverApi<TenantThemeView>('/api/tenant/theme', access)]); const { nonce } = await tenantRequest();` → `PageHeader` + `<ThemeEditor catalog={catalog} current={current} />`.

`theme-editor.tsx` (cliente): estado `{ themeCode, tokens, logo: { assetId, url } | null, favicon: …, customCss, errors: Record<string,string> }`; `base = catalog.find(c => c.code === themeCode)!.tokens`; inicial `tokens = mergeTokens(base, current.overrides)`; URLs iniciales de logo/favicon: `GET tenant/assets/{id}/url` si hay id (cliente, `useEffect`). Cambios → `setTokenAt`. `useEffect` con debounce 150 ms → `iframeRef.current?.contentWindow?.postMessage({ type: 'theme-preview', tokens }, window.location.origin)`; también al recibir `message` `theme-preview-ready`. Layout `flex flex-col gap-6 lg:flex-row`: izquierda `lg:w-[420px]` con `Tabs` (`catalog`, `tokens`, `brand`, `advanced`); derecha `flex-1` con `<PreviewFrame ref src="/design?preview=1" />`. Barra inferior pegajosa con `Button` `common.save` → `api.put('tenant/theme', { themeCode, overrides: diffOverrides(base, tokens), logoAssetId, faviconAssetId, customCss })` → toast `saved` + `fetch('/bff/revalidate', { method: 'POST' })` + `router.refresh()`; `ApiError.fieldErrors` → `errors` y `setTab('tokens')` (o `advanced` si la clave es `customCss`).

`catalog-picker.tsx`: grid `sm:grid-cols-2` de `Card interactive` por tema `enabled` (o el actual aunque esté deshabilitado): 3 swatches (`style={{ background }}` con `tokens.color.bg.app`, `accent.default`, `fg.primary`), nombre, descripción, `tokens.font.sans`; `Badge accent` `current`; clic → si `Object.keys(diffOverrides(base, tokens)).length > 0` abre `AlertDialog` `changeConfirm/changeBody`; confirmar → `onPick(code)` (el editor pone `tokens = catalog[code].tokens`).

`token-fields.tsx`: props `{ base, current, onChange(path, value), errors }`. Acordeón con `<details>`/`<summary>` por grupo (`groupColorBg`, …, `groupLayout`), `open` en Acento. Hojas de color → `Field htmlFor label="{Grupo} · {clave}"` + `ColorField` con `aria-label` igual al label, `invalid={!!errors[path]}`, `error={errors[path]}`, `onReset` solo si `getTokenAt(current,path) !== getTokenAt(base,path)` → `onChange(path, getTokenAt(base, path))`, `resetLabel={t('resetToken')}`. `font.sans|display|serif|mono` → `Select` con `ALLOWED_FONTS`; `font.baseSizePx` (12–20), `radius.*` (0–32), `layout.sidebarWidthPx` (200–320) → `Input type="number" min max`; `layout.navStyle`, `layout.density`, `colorScheme` → `RadioGroup orientation="horizontal"` con etiquetas `sidebar/topbar`, `comfortable/compact`, `light/dark`.

`brand-uploader.tsx`: dos bloques (logo, favicon): vista previa (`img` de `url` o `/brand/logo-mark.svg`), `input type="file" accept="image/png,image/svg+xml,image/jpeg,image/webp,image/x-icon"` (label `upload` estilizado como `Button variant="secondary"`); validación local (`size > 1_048_576` → `fileTooLarge`; tipo fuera de la lista → `fileType`) mostrada con `InlineError`; `uploadAsset(file, 'PUBLIC', setProgress)` → `ProgressBar` + `uploading {percent}` → `onChange({ assetId: asset.id, url: asset.url })`; `Button variant="ghost"` `remove` → `onChange(null)`.

`custom-css-field.tsx`: `Alert tone="warning"` `customCssWarning`; `Field` + `Textarea` (`maxLength={20000}`, `rows={12}`, `className="font-mono text-xs"`, `error={errors.customCss}`); `FormMessage` `charsLeft {count}`.

`preview-frame.tsx`: `forwardRef<HTMLIFrameElement, { src: string; title: string }>` → `<iframe ref src={src} title={title} sandbox="allow-scripts allow-same-origin" className="h-[70vh] w-full rounded-xl bg-bg-surface ring-1 ring-inset ring-border-subtle" />`.

`src/app/bff/revalidate/route.ts`:

```ts
import { revalidateTag } from 'next/cache';
import { assertSameOrigin } from '@/lib/security/csrf';
import { normalizeHost } from '@/lib/tenant/host';

export const dynamic = 'force-dynamic';

/** Tras guardar el tema: invalida la caché de getTheme/getTenant del host. En Cloudflare sin caché incremental es no-op (caduca a los 60 s). */
export function POST(req: Request): Response {
  const csrf = assertSameOrigin(req);
  if (csrf) return csrf;
  const host = normalizeHost(req.headers.get('x-tenant-host') ?? req.headers.get('host'));
  revalidateTag(`theme:${host}`);
  revalidateTag(`tenant:${host}`);
  return new Response(null, { status: 204 });
}
```

- [ ] **Step 5: Verificación y commit**

Con backend dev, como admin de `demo`: `/admin/theme` → cambiar `color.accent.default` → la vista previa repinta botones → guardar → `/` muestra `--accent` nuevo (`getComputedStyle(document.documentElement).getPropertyValue('--accent')`); subir PNG como logo → `Brand` lo muestra; `#ggg` en `color.bg.app` → campo inválido, no se guarda; elegir `slate` → vista previa oscura → guardar → `<html data-theme="dark">`.

Run: `pnpm test && pnpm lint && pnpm typecheck && pnpm build` → 0 (si `check-bundle` falla por `/admin/theme`, cargar `token-fields.tsx` y `catalog-picker.tsx` con `next/dynamic`).

```bash
git add frontend
git commit -m "feat(frontend): editor de tema con catálogo, tokens, marca (subida S3), CSS avanzado y vista previa en vivo

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---
### Task 14: Operación — Dockerfile, compose/Caddy, OpenNext/Cloudflare, docs y memoria

**Files:**
- Create: `frontend/Dockerfile`, `frontend/.dockerignore`, `frontend/wrangler.jsonc`, `frontend/open-next.config.ts`, `frontend/README.md`
- Modify: `infra/docker-compose.prod.yml` (servicio `frontend`, `caddy.depends_on`), `infra/caddy/Caddyfile`, `infra/.env.example`, `infra/smoke.sh`, `docs/deploy.md`, `README.md`
- Create: `memory/decisions/0018-frontend-bff-cloudflare.md`, `memory/decisions/0019-tokens-tema-v2.md`; Modify: `memory/decisions/0010-frontend-accesibilidad-presupuesto.md`, `memory/context/estado-actual.md`, `memory/tasks/backlog.md`, `memory/knowledge/aprendizajes.md`, `memory/00-index.md`

**Interfaces:**
- Consumes: todo lo anterior.
- Produces: `docker compose -f infra/docker-compose.prod.yml config` válido con frontend tras Caddy; `pnpm cf:build` genera `.open-next/worker.js`; documentación y memoria al día.

- [ ] **Step 1: Dockerfile y `.dockerignore`**

`frontend/Dockerfile`:

```dockerfile
# syntax=docker/dockerfile:1.7
FROM node:24-alpine AS base
RUN corepack enable
WORKDIR /app

FROM base AS deps
COPY package.json pnpm-lock.yaml .npmrc ./
RUN pnpm install --frozen-lockfile

FROM base AS build
COPY --from=deps /app/node_modules ./node_modules
COPY . .
ENV NEXT_TELEMETRY_DISABLED=1
RUN pnpm build

FROM node:24-alpine AS runner
WORKDIR /app
ENV NODE_ENV=production NEXT_TELEMETRY_DISABLED=1 PORT=3000 HOSTNAME=0.0.0.0
RUN addgroup -S app && adduser -S app -G app && apk add --no-cache curl
COPY --from=build --chown=app:app /app/.next/standalone ./
COPY --from=build --chown=app:app /app/.next/static ./.next/static
COPY --from=build --chown=app:app /app/public ./public
USER app
EXPOSE 3000
HEALTHCHECK --interval=15s --timeout=5s --retries=5 --start-period=20s CMD curl -fs http://localhost:3000/api/health || exit 1
CMD ["node", "server.js"]
```

`frontend/.dockerignore`: `node_modules`, `.next`, `.open-next`, `.env`, `.env.*`, `playwright-report`, `test-results`, `e2e`, `README.md`.

Comprobar: `docker build -t aulasvirtuales/frontend:dev frontend && docker run --rm -d --name fe -p 3001:3000 -e API_BASE_URL=http://host.docker.internal:8080 -e BFF_PROXY_TOKEN=dev-proxy-token -e APP_BASE_DOMAIN=localhost -e COOKIE_SECURE=false aulasvirtuales/frontend:dev && sleep 3 && curl -s localhost:3001/api/health && docker stop fe` → `{"status":"ok"}`.

- [ ] **Step 2: Compose y Caddy**

`infra/docker-compose.prod.yml` — nuevo servicio tras `app`:

```yaml
  frontend:
    image: aulasvirtuales/frontend:${APP_VERSION:-latest}
    build: ../frontend
    restart: unless-stopped
    # Sin `ports`: solo Caddy lo alcanza. El BFF habla con `app` por la red interna.
    environment:
      API_BASE_URL: http://app:8080
      BFF_PROXY_TOKEN: ${PROXY_TOKEN:?PROXY_TOKEN es obligatoria}
      APP_BASE_DOMAIN: ${APP_BASE_DOMAIN}
      CLIENT_IP_HEADER: x-forwarded-for
      COOKIE_SECURE: "true"
    deploy:
      replicas: ${FRONTEND_REPLICAS:-2}
    depends_on: [app]
    healthcheck:
      test: ["CMD-SHELL", "curl -fs http://localhost:3000/api/health || exit 1"]
      interval: 15s
      timeout: 5s
      retries: 5
      start_period: 20s
```

`caddy.depends_on: [app, frontend, minio]`. `infra/caddy/Caddyfile`: añadir snippet `(frontend_upstream)` (igual que `app_upstream` con `name frontend`, `port 3000`, `health_uri /api/health`) y en `(routes)` sustituir el bloque final `handle { encode zstd gzip; respond "Frontend pendiente" 503 }` por:

```
	handle {
		encode zstd gzip
		reverse_proxy {
			import frontend_upstream
		}
	}
```

`infra/.env.example`: `FRONTEND_REPLICAS=2`. `infra/smoke.sh`: añadir `curl -fsS "https://${APP_BASE_DOMAIN}/api/health"` y `test "$(curl -s -o /dev/null -w '%{http_code}' "https://${APP_BASE_DOMAIN}/")" = 200`.

Comprobar: `cp infra/.env.example /tmp/av.env` rellenando los `:?` con valores ficticios → `docker compose -f infra/docker-compose.prod.yml --env-file /tmp/av.env config >/dev/null` → EXIT 0. `docker run --rm -v "$PWD/infra/caddy/Caddyfile:/etc/caddy/Caddyfile" -e ACME_EMAIL=a@b.c -e APP_BASE_DOMAIN=example.test -e CLOUDFLARE_API_TOKEN=x -e INTERNAL_TOKEN=y caddy:2 caddy validate --config /etc/caddy/Caddyfile` → OK (si la imagen oficial no trae el plugin de Cloudflare y falla por `dns cloudflare`, usar `docker build infra/caddy` y validar con esa imagen).

- [ ] **Step 3: OpenNext / Cloudflare**

`frontend/wrangler.jsonc`:

```jsonc
{
  "$schema": "node_modules/wrangler/config-schema.json",
  "name": "aulasvirtuales-frontend",
  "main": ".open-next/worker.js",
  "compatibility_date": "2026-09-01",
  "compatibility_flags": ["nodejs_compat", "global_fetch_strictly_public"],
  "assets": { "directory": ".open-next/assets", "binding": "ASSETS" },
  "vars": { "APP_BASE_DOMAIN": "aulasvirtuales.cloud", "CLIENT_IP_HEADER": "cf-connecting-ip", "COOKIE_SECURE": "true" },
  "routes": [
    { "pattern": "aulasvirtuales.cloud/*", "zone_name": "aulasvirtuales.cloud" },
    { "pattern": "*.aulasvirtuales.cloud/*", "zone_name": "aulasvirtuales.cloud" }
  ]
}
```

(`API_BASE_URL` y `BFF_PROXY_TOKEN` se fijan con `wrangler secret put`; nunca en `vars`.)

`frontend/open-next.config.ts`:

```ts
import { defineCloudflareConfig } from '@opennextjs/cloudflare';

// Sin caché incremental en esta fase: `revalidate: 60` vive en memoria del isolate y `revalidateTag` es no-op.
export default defineCloudflareConfig({});
```

Comprobar: `pnpm cf:build` → EXIT 0 y existe `.open-next/worker.js`. Si falla por un módulo Node colado, corregir el import y anotarlo.

- [ ] **Step 4: Documentación**

`frontend/README.md`: arranque (`nvm use`, `corepack enable`, `pnpm i`, `cp .env.example .env`, `pnpm dev`), hosts de dev (`localhost:3000` plataforma, `<slug>.localhost:3000` tenant), variables, scripts, convenciones (tokens → utilidades Tailwind; componentes en `ui/` con `cva`; textos en `messages/*.json`; Web APIs only; tests con axe; presupuesto de bundle), estructura, cómo añadir un componente a `/design`, cómo añadir una página protegida (`requireCapability`), E2E (Task 15 lo completa).

`docs/deploy.md` — nueva sección "Frontend": compose (servicio `frontend`, `PROXY_TOKEN` compartido con `BFF_PROXY_TOKEN`, `FRONTEND_REPLICAS`); Cloud Run (imagen de `frontend/Dockerfile`, `API_BASE_URL` = URL interna del servicio backend, `CLIENT_IP_HEADER=x-forwarded-for`, `BFF_PROXY_TOKEN` desde Secret Manager); Cloudflare Workers/Pages (`pnpm cf:build && wrangler deploy`, `wrangler secret put API_BASE_URL` y `BFF_PROXY_TOKEN`, rutas del `wrangler.jsonc`; el backend debe ser alcanzable en `https://api.<dominio>` — slug `api` ya reservado; **dominios propios de tenants requieren Cloudflare for SaaS** (fuera de alcance); sin R2 la revalidación del tema es por isolate, desfase ≤ 60 s). Actualizar §0.4 con `PROXY_TOKEN` si Task 2 no lo hizo.

`README.md` raíz: `frontend/` ya no es "pendiente"; arranque rápido completo (compose dev + backend + frontend) y enlaces a los READMEs.

- [ ] **Step 5: Memoria (Obsidian; skill obsidian-markdown)**

`memory/decisions/0018-frontend-bff-cloudflare.md`:

```markdown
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
Next.js 16 (App Router, `proxy.ts`) en `frontend/`. El navegador solo habla con el frontend: `app/bff/[...path]` reenvía a la API con `X-Forwarded-Host`, `X-Forwarded-For` y `X-Proxy-Token`; access/refresh viven en cookies httpOnly (`av_at`, `av_rt` con `Path=/bff/auth`, `av_kind`). El proxy nunca refresca: el cliente hace single-flight y el SSR redirige una vez a `/bff/auth/refresh?next=`. Todo el código servidor usa solo Web APIs (ESLint lo impone) para que `@opennextjs/cloudflare` genere el Worker del mismo build que produce la imagen `standalone`.

## Consecuencias
Sin CORS, sin tokens en JS, misma experiencia en los tres destinos. Coste: el backend necesita `PROXY_TOKEN` para confiar en la IP real; en Cloudflare sin caché incremental la revalidación del tema es por isolate (≤ 60 s de desfase); los dominios propios en Cloudflare requieren Cloudflare for SaaS.

Relacionado: [[0014-resolucion-host-dominios]] · [[0015-auth-jwt-stateless]] · [[0019-tokens-tema-v2]] · [[decisions/README|ADR]]
```

`memory/decisions/0019-tokens-tema-v2.md`:

```markdown
---
tipo: adr
estado: aceptada
fecha: 2026-10-06
tags: [decision, frontend, temas, design-system]
---

# ADR-0019: Tokens de tema v2 = capa semántica del design system; tema de referencia `aulas`

## Contexto
El esquema inicial de tokens ([[0016-temas-tokens]]) tenía 9 colores planos. El design system AulasVirtuales define ~45 roles semánticos (bg/fg/border/fill/accent/status), tipografías (Geist, Fraunces, Geist Mono), radios y densidad.

## Decisión
`theme.tokens` y `tenant_theme.overrides` siguen el esquema v2 (`color.{bg,fg,border,fill,accent,status}`, `font` con lista cerrada de 9 familias, `radius`, `shadow.focusRing`, `layout`, `colorScheme`), validado en backend (`ThemeOverridesValidator`) y en frontend (zod). `aulas` es el tema por defecto; `aurora`, `campus`, `slate`, `sunset` se reescriben en v2. El frontend emite las variables con los nombres del design system (`--bg-app`, `--accent`, …) y Tailwind las consume vía `@theme inline`; las primitivas (escalas, espaciado, sombras) no son editables.

## Consecuencias
El tenant personaliza con precisión y los componentes nunca inventan colores; el editor ofrece vista previa en vivo sobre `/design`. Coste: la migración V7 reemplaza tokens y vacía overrides (sin tenants en producción); añadir una fuente exige tocar backend y frontend.

Relacionado: [[0016-temas-tokens]] · [[0018-frontend-bff-cloudflare]] · [[decisions/README|ADR]]
```

`0010-frontend-accesibilidad-presupuesto.md`: `estado: aceptada` + línea "Aplicado en `frontend/` (2026-10-06): `check-bundle.mjs` ≤170 KB por ruta, axe en Vitest y Playwright, foco visible, `prefers-reduced-motion`."

`estado-actual.md`: `actualizado: 2026-10-07`; viñeta en "Hecho": "**Frontend base implementado** (plan `docs/superpowers/plans/2026-10-06-frontend-base.md`): Next.js 16 con BFF y cookies httpOnly ([[0018-frontend-bff-cloudflare]]), tokens v2 y tema `aulas` ([[0019-tokens-tema-v2]]), librería de componentes del design system con galería `/design`, registro/login/consola/administración/editor de tema, i18n es/en, CSP con nonce, Docker + Caddy + OpenNext; E2E Playwright con axe."; "En curso" → "Siguiente fase de dominio: categorías/cursos/secciones y matrícula". `backlog.md`: marcar ✅ "Frontend Next.js…"; añadir bajo "Siguiente fase": `PATCH /api/auth/me` para el perfil propio; Cloudflare for SaaS para dominios propios; caché incremental R2 para OpenNext; progreso real de subida (XHR) para archivos grandes; `colorScheme: auto`; búsqueda real en ⌘K. `aprendizajes.md`: sección "2026-10 — Frontend base" con las lecciones **verificadas** en los reportes de las Tasks 3–15 (una viñeta por lección real; no inventar). `00-index.md`: enlazar ADR 0018/0019 y `frontend/README.md`.

- [ ] **Step 6: Commit**

```bash
git add frontend/Dockerfile frontend/.dockerignore frontend/wrangler.jsonc frontend/open-next.config.ts frontend/README.md infra docs README.md memory
git commit -m "chore(ops): Dockerfile y compose del frontend, Caddy hacia Next, OpenNext/Cloudflare, guía de despliegue y memoria (ADR 0018-0019)

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 15: E2E Playwright contra el backend real + axe

**Files:**
- Create: `frontend/playwright.config.ts`, `frontend/e2e/fixtures.ts`, `frontend/e2e/a11y.ts`, `frontend/e2e/register-and-login.spec.ts`, `frontend/e2e/admin-flows.spec.ts`
- Modify: `backend/src/main/resources/application-dev.yml` (`app.proxy.token: ${PROXY_TOKEN:dev-proxy-token}`), `frontend/README.md` (sección E2E)

**Interfaces:**
- Consumes: backend dev en `:8080` (compose dev + `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev`), frontend en `:3000` (Playwright lo arranca).
- Produces: `pnpm e2e` verde; cada página visitada sin violaciones axe (`wcag2a`, `wcag2aa`, `wcag22aa`).

- [ ] **Step 1: Configuración**

`playwright.config.ts`:

```ts
import { defineConfig, devices } from '@playwright/test';

export default defineConfig({
  testDir: './e2e',
  timeout: 60_000,
  retries: 0,
  reporter: [['list'], ['html', { open: 'never' }]],
  use: { baseURL: 'http://localhost:3000', trace: 'retain-on-failure', locale: 'es-ES' },
  webServer: {
    command: 'pnpm dev',
    url: 'http://localhost:3000/api/health',
    reuseExistingServer: true,
    timeout: 120_000,
    env: { API_BASE_URL: 'http://localhost:8080', BFF_PROXY_TOKEN: process.env.BFF_PROXY_TOKEN ?? 'dev-proxy-token', APP_BASE_DOMAIN: 'localhost', CLIENT_IP_HEADER: 'x-forwarded-for', COOKIE_SECURE: 'false' },
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
});
```

`application-dev.yml`: `app.proxy.token: ${PROXY_TOKEN:dev-proxy-token}` (mismo valor por defecto que `frontend/.env.example`). `pnpm exec playwright install chromium`.

`e2e/a11y.ts`:

```ts
import AxeBuilder from '@axe-core/playwright';
import { expect, type Page } from '@playwright/test';

export async function expectAccessible(page: Page): Promise<void> {
  const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag22aa']).analyze();
  expect(results.violations, JSON.stringify(results.violations, null, 2)).toEqual([]);
}
```

`e2e/fixtures.ts`:

```ts
import { test as base, expect, type Page } from '@playwright/test';

export interface Tenant { slug: string; host: string; adminEmail: string; adminPassword: string; name: string }

export const test = base.extend<{ tenant: Tenant }>({
  tenant: async ({ request }, use) => {
    const slug = `e2e-${Date.now().toString(36)}`;
    const t: Tenant = { slug, host: `${slug}.localhost:3000`, adminEmail: `admin@${slug}.test`, adminPassword: 'AdminClave123!', name: `Instituto ${slug}` };
    const res = await request.post('http://localhost:8080/api/public/registrations', {
      headers: { Host: 'localhost:8080', 'Content-Type': 'application/json' },
      data: { institutionName: t.name, slug, adminEmail: t.adminEmail, adminPassword: t.adminPassword, adminDisplayName: 'Admin E2E', locale: 'es' },
    });
    expect(res.status(), await res.text()).toBe(201);
    await use(t);
  },
});
export { expect };

export async function login(page: Page, t: Tenant): Promise<void> {
  await page.goto(`http://${t.host}/login`);
  await page.getByLabel(/Correo o usuario/).fill(t.adminEmail);
  await page.getByLabel(/^Contraseña/).fill(t.adminPassword);
  await page.getByRole('button', { name: 'Entrar' }).click();
  await page.waitForURL(`http://${t.host}/`);
}
```

- [ ] **Step 2: Registro y login (UI)**

`e2e/register-and-login.spec.ts`:

```ts
import { expect, test } from './fixtures';
import { expectAccessible } from './a11y';

test('registers an institution through the wizard and logs in on its subdomain', async ({ page }) => {
  const slug = `ui-${Date.now().toString(36)}`;
  await page.goto('/');
  await expectAccessible(page);
  await page.getByRole('link', { name: 'Crear institución' }).click();
  await expectAccessible(page);
  await page.getByLabel(/Nombre de la institución/).fill('Instituto UI');
  await page.getByRole('button', { name: 'Continuar' }).click();
  await page.getByLabel(/Subdominio/).fill(slug);
  await expect(page.getByText(`Disponible: ${slug}.localhost`)).toBeVisible();
  await page.getByRole('button', { name: 'Continuar' }).click();
  await page.getByLabel(/Tu nombre/).fill('Ana Admin');
  await page.getByLabel(/Tu correo/).fill(`ana@${slug}.test`);
  await page.getByLabel(/^Contraseña/).fill('AdminClave123!');
  await page.getByRole('button', { name: 'Crear institución' }).click();
  await expect(page.getByRole('heading', { name: 'Tu institución está lista' })).toBeVisible();
  await expectAccessible(page);

  await page.goto(`http://${slug}.localhost:3000/login`);
  await expectAccessible(page);
  await page.getByLabel(/Correo o usuario/).fill(`ana@${slug}.test`);
  await page.getByLabel(/^Contraseña/).fill('wrong');
  await page.getByRole('button', { name: 'Entrar' }).click();
  await expect(page.getByRole('alert')).toContainText(/incorrectos/);
  await page.getByLabel(/^Contraseña/).fill('AdminClave123!');
  await page.getByRole('button', { name: 'Entrar' }).click();
  await expect(page.getByRole('heading', { level: 1 })).toContainText('Hola, Ana');
  await expectAccessible(page);
  const csp = (await page.request.get(`http://${slug}.localhost:3000/`)).headers()['content-security-policy'];
  expect(csp).toContain("script-src 'self' 'nonce-");
});
```

(En dev el backend construye `hostname` como `<slug>.localhost` si `APP_BASE_DOMAIN=localhost` en `application-dev.yml`; comprobarlo y, si el backend devuelve `<slug>.aulasvirtuales.cloud`, cambiar la aserción `Disponible:` a una regex `new RegExp(`Disponible: ${slug}\\.`)`.)

- [ ] **Step 3: Flujos de administración**

`e2e/admin-flows.spec.ts`:

```ts
import { expect, login, test } from './fixtures';
import { expectAccessible } from './a11y';

test('theme change is applied as CSS variables', async ({ page, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/admin/theme`);
  await expectAccessible(page);
  await page.getByRole('tab', { name: 'Tokens' }).click();
  await page.getByLabel('Acento · default').fill('#112233');
  await page.getByRole('button', { name: 'Guardar' }).click();
  await expect(page.getByText('Tema guardado')).toBeVisible();
  await page.goto(`http://${tenant.host}/`);
  const value = await page.evaluate(() => getComputedStyle(document.documentElement).getPropertyValue('--accent').trim());
  expect(value).toBe('#112233');
});

test('custom domain shows TXT and verify fails with a callout', async ({ page, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/admin/domains`);
  await expectAccessible(page);
  await page.getByRole('button', { name: 'Añadir dominio' }).click();
  await page.getByLabel('Dominio').fill(`aulas.${tenant.slug}.test`);
  await page.getByRole('button', { name: 'Guardar' }).click();
  await expect(page.getByText(`_aulasvirtuales-verify.aulas.${tenant.slug}.test`)).toBeVisible();
  await page.getByRole('button', { name: 'Verificar' }).click();
  await expect(page.getByRole('alert')).toContainText(/TXT/);
});

test('creates a user, assigns a role, and Escape closes the dialog', async ({ page, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/admin/users`);
  await expectAccessible(page);
  await page.getByRole('button', { name: 'Nuevo usuario' }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(dialog).toBeHidden();
  await page.getByRole('button', { name: 'Nuevo usuario' }).click();
  await dialog.getByLabel('Usuario').fill('prof1');
  await dialog.getByLabel('Correo').fill(`prof1@${tenant.slug}.test`);
  await dialog.getByLabel('Nombre').fill('Profe Uno');
  await dialog.getByLabel(/Contraseña temporal/).fill('TempClave123!');
  await dialog.getByRole('button', { name: 'Crear' }).click();
  await expect(page.getByText('Usuario creado')).toBeVisible();
  await page.getByRole('link', { name: 'Profe Uno' }).click();
  await expectAccessible(page);
  await page.getByRole('checkbox').first().check();
  await page.getByRole('button', { name: 'Guardar roles' }).click();
  await expect(page.getByText('Roles actualizados')).toBeVisible();
});

test('logout clears the session', async ({ page, tenant }) => {
  await login(page, tenant);
  await page.getByRole('button', { name: /Admin E2E/ }).click();
  await page.getByRole('menuitem', { name: 'Cerrar sesión' }).click();
  await page.waitForURL(/\/login/);
  await page.goto(`http://${tenant.host}/admin/users`);
  await expect(page).toHaveURL(/\/login\?next=%2Fadmin%2Fusers/);
});
```

- [ ] **Step 4: Ejecutar y commit**

```bash
docker compose -f infra/docker-compose.dev.yml up -d
(cd backend && ./mvnw -q spring-boot:run -Dspring-boot.run.profiles=dev) &
cd frontend && pnpm e2e
```

Expected: 5 tests verdes. Añadir sección "E2E" al `frontend/README.md`. `pnpm e2e` queda fuera de `pnpm build`.

```bash
git add frontend backend/src/main/resources/application-dev.yml
git commit -m "test(e2e): registro, login, tema, dominios, usuarios y logout con Playwright y axe contra el backend real

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

## Cierre

Tras la Task 15: `cd backend && ./mvnw -q verify` y `cd frontend && pnpm lint && pnpm typecheck && pnpm test && pnpm build && pnpm cf:build && pnpm e2e` deben terminar en 0. La revisión final de rama (subagent-driven-development) cubre backend + frontend. Después, `superpowers:finishing-a-development-branch` sobre `feature/frontend-base` (base: `feature/base-backend`).
