---
tipo: adr
estado: propuesta
fecha: 2026-10-06
tags: [decision, frontend, temas, theming]
---

# ADR-0016: Temas como tokens de diseño JSON con overrides validados por tenant

## Contexto
Moodle compila SCSS por tema en servidor (Boost + presets + `themeorder`) ([[moodle-ux-temas-navegacion]]); es pesado, acoplado a PHP y poco apto para Next.js.

## Decisión
Catálogo global `theme(code, tokens jsonb)` sembrado por Flyway (`aurora`, `campus`, `slate`, `sunset`). Cada tenant elige un tema y guarda `overrides` (fusión profunda, validados contra una lista blanca de claves y formatos), logo/favicon (assets S3) y CSS extra acotado (≤ 20 000 chars). `GET /api/public/theme` devuelve los tokens ya fusionados con `ETag` y `Cache-Control: max-age=60`; el frontend los convierte en variables CSS. La resolución vive en un único `ThemeResolver`, listo para añadir tema por curso/categoría (equivalente de `themeorder`) cuando existan esos contextos.

## Consecuencias
Sin compilación de estilos en servidor; el cliente personaliza sin romper el diseño; cambiar de tema es un `PUT`. Coste: el CSS extra es un vector XSS del administrador contra sus propios usuarios (aceptado y acotado).

Relacionado: [[0010-frontend-accesibilidad-presupuesto]] · [[0017-almacenamiento-s3]] · [[decisions/README|ADR]]
