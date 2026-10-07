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
- `theme.tokens` y `tenant_theme.overrides` siguen el esquema v2 (`color.{bg,fg,border,fill,accent,status}`, `font` con lista cerrada de 9 familias, `radius`, `shadow.focusRing`, `layout`, `colorScheme`), validado en backend (`ThemeOverridesValidator` v2) y en frontend (zod, `lib/theme/schema.ts`).
- `aulas` es el tema por defecto (y no se puede deshabilitar); `aurora`, `campus`, `slate`, `sunset` se reescriben en v2 (migración `V7__theme_tokens_v2.sql`).
- El frontend emite las variables con los nombres del design system (`--bg-app`, `--accent`, `--fg-on-brand`…) y Tailwind las consume vía `@theme inline`; las primitivas (escalas, espaciado, sombras) no son editables. El espaciado del design system es una escala propia en px (claves 0–13) con tokens semánticos `size-icon*`, `h-control*`, `size-avatar-*`, `text-2xs`, `text-stat`, `text-display`.
- **Entrega del CSS (enmienda a [[0016-temas-tokens]]):** el tema (tokens fusionados + `customCss`) se sirve como hoja externa del mismo origen `GET /theme.css?v=<versión>` (`text/css`, caché por versión), no como `<style nonce>` en línea. `style-src 'self'` la permite sin nonce, de modo que `router.refresh()` (que renderiza con un nonce nuevo) ya no pierde el tema. La seguridad es equivalente: el mismo origen bajo CSP.
- El editor (`/admin/theme`) edita tokens y marca (logo/favicon por subida S3 prefirmada), con vista previa en vivo en un iframe de `/design?preview=1`.

## Consecuencias
El tenant personaliza con precisión y los componentes nunca inventan colores. Costes: una petición extra cacheable por página; la migración V7 reemplaza tokens, pero su `UPDATE tenant_theme SET overrides='{}'` **no afecta filas** bajo `FORCE ROW LEVEL SECURITY` cuando la ejecuta el rol dueño `aulas` (no BYPASSRLS): se acepta porque no hay tenants en producción; un tenant preexistente conservaría overrides v1 hasta que un administrador guarde el tema. Añadir una fuente exige tocar backend y frontend.

Relacionado: [[0016-temas-tokens]] · [[0018-frontend-bff-cloudflare]] · [[0010-frontend-accesibilidad-presupuesto]] · [[decisions/README|ADR]]
