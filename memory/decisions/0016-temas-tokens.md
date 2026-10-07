---
tipo: adr
estado: aceptada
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

## Riesgo residual y CSP requerida
`fontFamily` usa lista blanca de caracteres y `customCss` pasa por `CustomCssPolicy` (rechaza `<`, `\`, caracteres de control, `@import`, `expression(`, `javascript:`, `behavior:`, `-moz-binding`, sin distinguir mayúsculas). Se permite `url(` porque los fondos lo necesitan, de modo que un administrador malicioso aún podría exfiltrar datos de visitas hacia un origen externo mediante una URL de imagen o fuente (riesgo aceptado). Mitigación obligatoria en el frontend: enviar `Content-Security-Policy` con `img-src` y `font-src` limitados a `'self'` y al CDN de assets (más `style-src` sin orígenes externos y sin `unsafe-eval`), e inyectar el CSS del tenant en una única etiqueta `<style>` con `nonce`.

## Enmienda (2026-10-07)
El esquema de tokens pasa a v2 y el CSS del tema ya no se inyecta como `<style nonce>`: se sirve como hoja externa del mismo origen `GET /theme.css?v=<versión>` ([[0019-tokens-tema-v2]]). El resto de la mitigación (CSP sin orígenes externos ni `unsafe-eval` en producción, `img-src` limitado) se mantiene.

Relacionado: [[0010-frontend-accesibilidad-presupuesto]] · [[0017-almacenamiento-s3]] · [[decisions/README|ADR]]
