---
tipo: adr
estado: propuesta
fecha: 2026-10-06
tags: [decision, moodle, frontend]
---

# ADR-0010: Presupuesto de frontend y accesibilidad WCAG 2.2 AA

## Contexto
En Moodle cada página pesa ~1,3 MB en red (JS 71 %), el bundle AMD completo (3,67 MB, 766 KB gzip) se descarga varias veces por página (5 copias en un intento de quiz: 3,8 MB en red), activar el modo edición es una recarga completa y el quiz tarda 6,5 s con 4G y CPU x4 ([[moodle-ejecucion-frontend-rendimiento-navegador]]). Accesibilidad sólida (axe: 0 críticas) pero con fallos de nombre accesible (2.5.3), tamaño de objetivo (2.5.8), reflow a 320 px y pérdida de foco al cerrar modales ([[moodle-ejecucion-accesibilidad-wcag]]); no hay modo oscuro; el calificador no es responsive ([[moodle-ejecucion-responsive-editor-reactivo]]).

## Decisión
Presupuesto: ≤170 KB de JS inicial por ruta (code splitting por ruta en Next.js), sin descarga duplicada de módulos, caché inmutable con hash en la URL, compresión Brotli/gzip en el borde y SSR/streaming (FCP < 1,5 s en 4G con CPU x4). Accesibilidad WCAG 2.2 AA como criterio de aceptación: axe-core y pruebas de teclado en CI (Playwright), objetivos táctiles ≥ 44 px, reflow a 320 px, manejo de foco en diálogos, modo oscuro y alto contraste desde el MVP. El editor de curso aplica cambios con respuesta de diff (patrón de `core_courseformat_update_course`: 16–38 ms, 0,5–2 KB) sin recargar la página.

## Consecuencias
Mejor experiencia móvil y cumplimiento normativo; coste: disciplina de bundle y pruebas a11y automatizadas desde el primer sprint.

Relacionado: [[moodle-requisitos-verificados-y-cobertura]] · [[moodle-sintesis-nueva-plataforma]] · [[decisions/README|ADR]]
