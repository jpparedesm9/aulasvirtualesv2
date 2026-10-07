---
tipo: adr
estado: aceptada
fecha: 2026-10-06
tags: [decision, moodle, frontend]
---

# ADR-0010: Presupuesto de frontend y accesibilidad WCAG 2.2 AA

## Contexto
En Moodle cada página pesa ~1,3 MB en red (JS 71 %), el bundle AMD completo (3,67 MB, 766 KB gzip) se descarga varias veces por página (5 copias en un intento de quiz: 3,8 MB en red), activar el modo edición es una recarga completa y el quiz tarda 6,5 s con 4G y CPU x4 ([[moodle-ejecucion-frontend-rendimiento-navegador]]). Accesibilidad sólida (axe: 0 críticas) pero con fallos de nombre accesible (2.5.3), tamaño de objetivo (2.5.8), reflow a 320 px y pérdida de foco al cerrar modales ([[moodle-ejecucion-accesibilidad-wcag]]); no hay modo oscuro; el calificador no es responsive ([[moodle-ejecucion-responsive-editor-reactivo]]).

## Decisión
Presupuesto: ≤170 KB de JS inicial por ruta (code splitting por ruta en Next.js), sin descarga duplicada de módulos, caché inmutable con hash en la URL, compresión Brotli/gzip en el borde y SSR/streaming (FCP < 1,5 s en 4G con CPU x4). Accesibilidad WCAG 2.2 AA como criterio de aceptación: axe-core y pruebas de teclado en CI (Playwright), objetivos táctiles ≥ 44 px, reflow a 320 px, manejo de foco en diálogos, modo oscuro y alto contraste desde el MVP. El editor de curso aplica cambios con respuesta de diff (patrón de `core_courseformat_update_course`: 16–38 ms, 0,5–2 KB) sin recargar la página.

## Enmienda (2026-10-07): presupuesto medido en gzip real
La cifra original de **170 KB** salió de una estimación (bytes/3). Medido con gzip real (`frontend/scripts/check-bundle.mjs`), Next 16 + React 19 pesan ≈ 132 KB antes de una línea de aplicación y con next-intl + react-query la base sube a ≈ 153 KB, así que 170 KB solo dejaba ~17 KB para toda la aplicación. El presupuesto pasa a **250 KB de JS inicial por ruta, en gzip real** (variable `BUNDLE_LIMIT_KB`; el gate de `pnpm build` falla por encima), que sigue siendo ~3× menos que Moodle (766 KB gzip) y evita dividir en lazy-load formularios sin necesidad. Máximo actual: ≈ 241 KB (`/platform/register`); técnicas aplicadas: `"sideEffects": ["*.css"]`, imports de módulos concretos en Server Components, formularios pesados con `next/dynamic` y `zod/mini`. El resto de la decisión (SSR, caché inmutable, axe en CI, WCAG 2.2 AA) no cambia.

## Enmienda (2026-10-07, revisión final): el gate cuenta también los chunks lazy
La medición anterior solo sumaba el JS inicial y dejaba fuera los chunks de `next/dynamic` (formularios, editor de tema, galería): se renderizan en SSR, pero el navegador debe descargarlos para hidratar el contenido principal, así que el «máximo ≈ 241 KB» era engañoso. `check-bundle.mjs` suma ahora, por ruta, el JS inicial más los chunks del `react-loadable-manifest.json` de la página (sin repetir los ya incluidos), imprime `inicial / lazy / total` y el gate falla sobre el **total**. Medido (gzip real): `/design` 275 KB (209 + 66), `/platform/console/design` 274, `/admin/theme` 263 (209 + 53), `/admin/users` 262 (215 + 48), `/profile` 257, `/admin/settings` 256, `/platform/register` 241 (241 + 0). **Límite total: 300 KB** (`BUNDLE_LIMIT_KB`; antes 250 KB solo sobre el inicial): mismo criterio de ruling 100 (no trocear formularios artificialmente), ahora con la cifra honesta y ~25 KB de holgura sobre el máximo actual (275 KB).

Aplicado en `frontend/` (2026-10-06): `check-bundle.mjs` ≤ 300 KB gzip real por ruta contando chunks lazy (original 170 KB; ver enmiendas), axe en Vitest y Playwright, foco visible, `prefers-reduced-motion`.

## Consecuencias
Mejor experiencia móvil y cumplimiento normativo; coste: disciplina de bundle y pruebas a11y automatizadas desde el primer sprint.

Relacionado: [[moodle-requisitos-verificados-y-cobertura]] · [[moodle-sintesis-nueva-plataforma]] · [[decisions/README|ADR]]
