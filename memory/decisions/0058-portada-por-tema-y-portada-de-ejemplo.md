---
tipo: adr
estado: propuesta
fecha: 2026-10-14
tags: [decision, portada, frontend, temas, diseño, rendimiento]
---

# ADR-0058: Portada con composición propia por tema y portada de ejemplo completa

## Contexto
La portada de cada institución ([[0030-portada-por-bloques-json-validado]]) se veía como una lista de tarjetas dentro de un contenedor estrecho, y una institución nueva solo mostraba un héroe con su nombre. Se pidió mejorarla mucho, con inspiración en sitios de facultades (cabecera con menú, héroe a sangre, cifras, programas, testimonios, llamada a la acción, pie rico) y aprovechando que hay varios temas ([[0016-temas-tokens]], [[0019-tokens-tema-v2]]): cada tema debía dar una portada distinta, y la primera vez debía haber imágenes, espacios y textos de ejemplo para editar.

## Decisión
- **Estilo de portada derivado del tema** (`siteStyleFor(theme.themeCode)`, `src/lib/site/styles.ts`): `aulas` (cuaderno), `aurora` (institucional), `campus` (claustro), `slate` (laboratorio), `sunset` (taller); un código desconocido usa `aulas`. Es presentación pura: **el documento JSON no cambia** y no hay ajuste nuevo. El mismo contenido cambia de héroe, forma de las imágenes, tipografía de títulos, fondos de sección y orden de la portada de ejemplo al cambiar de tema.
- **Secciones a ancho completo**: el renderizador ya no separa bloques con huecos; cada bloque pinta su sección (`Section`/`Shell` en `blocks/shared.tsx`) con su fondo y su ritmo vertical. Siguen siendo solo variantes de contenedor (`@…`), salvo la cabecera pública.
- **Arte de relleno en SVG** (`components/site/art.tsx`): donde falta una imagen (héroe, texto con imagen, programas) se dibuja la ilustración del tema, con colores por clases (la CSP prohíbe `style` en línea) y variaciones por semilla. Así la portada nunca tiene huecos y no hace falta subir fotos de stock ni crear activos falsos (el backend exige `SITE_IMAGE` reales).
- **Cuatro bloques nuevos** en el contrato cerrado (backend `SiteBlockTypes`, zod, fixtures compartidas): `stats` (2–4 cifras), `programs` (1–8 programas con etiqueta, imagen y enlace opcionales; no dependen de cursos reales), `split` (texto Markdown con imagen a un lado) y `testimonials` (1–6 citas con iniciales, sin fotos de personas). Sin migración: el documento sigue en `schemaVersion: 1` y los tipos nuevos solo amplían la lista.
- **Portada de ejemplo completa** (`buildTemplate('portada-completa', { style })`): héroe, cifras, programas, texto con imagen, testimonios, preguntas, llamada a la acción y pie, en es/en, con un orden distinto por tema. Se usa (1) como portada pública por defecto cuando no hay nada publicado (`defaultHome`, ids estables) y (2) como **punto de partida del editor** de una institución nueva (borrador vacío y nada publicado nunca): se arma en el servidor (`page.tsx`) y se autoguarda como borrador; **nunca se publica sola**. También figura primera en el diálogo de plantillas.
- **Cabecera pública fija** con marca, menú de secciones generado de los bloques (`lib/site/nav.ts`: programas, cursos, nosotros, testimonios, preguntas, contacto; máx. 5, anclas `s-<id>`) y «Ingresar». Desplazamiento suave salvo movimiento reducido.
- **Presupuesto de bundle**: la ruta del editor `/tenant/admin/site` (solo administradores) pinta la vista previa real con los cinco estilos y los bloques nuevos: pasa de 298 a 305 KB. Se añade una excepción por ruta en `scripts/check-bundle.mjs` (310 KB) en lugar de subir el límite global de 300 KB ([[0010-frontend-accesibilidad-presupuesto]]); ninguna ruta de visitantes cambia.

## Consecuencias
- Cambiar de tema cambia la portada entera sin tocar contenido; un tema nuevo del catálogo necesita su estilo en `SITE_STYLES` (si no, usa el de referencia).
- La portada pública por defecto ya no es «solo el nombre»: muestra textos y cifras **de ejemplo** a los visitantes hasta que la institución publique. Las cifras y testimonios de ejemplo son genéricos (iniciales, nombres de pila), pero conviene avisar a las instituciones existentes sin portada publicada.
- El arte SVG no es una foto: invita a subir imágenes propias, pero la portada queda presentable sin ellas.
- Deuda: el resumen de errores del editor reutiliza etiquetas genéricas (`fields.label`, `fields.items`) para los campos de los bloques nuevos (p. ej. la descripción de una cifra figura como «Texto del botón»).

## Alternativas descartadas
- **Un campo `variant` en el héroe** (o en cada bloque): duplicaba la elección del tema y exigía editar todos los bloques al cambiar de tema.
- **Fotos de stock empaquetadas o activos de ejemplo en S3**: peso, licencias y activos `SITE_IMAGE` falsos que el validador del backend rechazaría.
- **Subir el límite global del bundle**: relajaba el presupuesto de rutas de visitantes que no lo necesitan.

Relacionado: [[0030-portada-por-bloques-json-validado]] · [[0016-temas-tokens]] · [[0019-tokens-tema-v2]] · [[0010-frontend-accesibilidad-presupuesto]] · [[estado-actual]] · [[decisions/README|ADR]]
