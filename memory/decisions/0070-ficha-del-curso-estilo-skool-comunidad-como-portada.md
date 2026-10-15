---
tipo: adr
estado: aceptada
fecha: 2026-10-15
tags: [decision, frontend, ux, skool, curso, comunidad, navegacion, bundle]
---

# ADR-0070 — Ficha del curso al estilo de Skool: la comunidad como portada, «Gestionar» y columna derecha

## Contexto
El usuario comparó la plataforma con skool.com y pidió mejorar la distribución de la ficha del curso. En la ficha anterior la comunidad era un botón secundario que llevaba a otra ruta con su propio H1 y migas ([[0049-foro-modal-de-tema-y-caja-de-comentario-estilo-skool]] ya había copiado el diálogo del tema); las pestañas mezclaban lo del estudiante (Contenido, Resumen) con lo administrativo (Participantes, Métodos de matrícula, Ajustes); y nadie usaba la columna derecha que `AppShell` ya ofrecía (`rail`, 320 px en `xl`). En Skool la comunidad es la portada, la navegación es horizontal y la identidad del grupo va en una tarjeta a la derecha.

## Decisión
- **Comunidad es la pestaña por defecto de la ficha** (`/courses/{id}?tab=community`): `CourseView` monta `LazyWall` dentro de la pestaña con el `SpaceInfo` leído en el servidor (la página pide `/forum/space` con `serverApiOrNull`; `null` = sin pestaña, mismo criterio que el 404 de la ruta antigua). `Wall` pierde su H1 y descripción (h2 `sr-only`); conserva Buscar, Moderación y Nuevo tema. El diálogo del tema (`?tema=`) convive con `?tab=`.
- **Pestañas horizontales en vocabulario de Skool:** Comunidad | Aula (antes «Contenido») | Participantes (solo con `canViewEnrolments`) | Acerca de (antes «Resumen»). Los valores de `?tab=` no cambian (`content`, `overview`…), solo los textos.
- **Menú «Gestionar»** a la derecha de las pestañas, solo con permisos: Métodos de matrícula (`canViewEnrolments`) y Ajustes (`canUpdate`). Elegir uno deselecciona las pestañas (Radix `Tabs` con valor vacío) y pinta el panel debajo como `<section aria-label>` (el de métodos trae su propio h2; el de ajustes recibe uno). `?tab=methods|settings` siguen valiendo para enlazar.
- **`/courses/{id}/community` redirige** a `communityHref(id, tema)` (`/courses/{id}?tab=community[&tema=…]`) sin pedir sesión (la ficha ya la exige). Las subrutas (tema, búsqueda, moderación, actividades) no cambian; su miga «Comunidad» apunta a la nueva dirección. `TOPIC_PARAM` pasa a `lib/community/constants.ts`.
- **Columna derecha `CourseRail`** dentro de `CourseView` (grid `xl:[1fr_320px]`, pegajosa bajo la barra), no del shell: portada de color (`COVER_CLASSES` en `lib/courses/cover.ts`, compartida con `CourseCard`), nombre corto, categoría, resumen, fechas y rol propio; para quien pertenece, barra de progreso (`useCourseProgress`) y «Continuar en el aula» en el primer ítem pendiente (`continueTarget`); el docente sin matrícula ve «Abrir el aula» en vista previa. Para quien no pertenece no se pide material ni progreso. Por debajo de `xl` la tarjeta va **encima** de las pestañas sin portada (`order-first`).
- **Sin contadores de miembros ni «en línea»:** no hay endpoint de recuento ni presencia ([[0038-sondeo-en-lugar-de-tiempo-real]]); se dejan para cuando existan datos reales.
- **Presupuesto de bundle:** la ruta pasa de 302 a **308 KB** porque el muro (montado al cargar) y sus diálogos en `next/dynamic` ahora cuentan en `/tenant/courses/[id]`. La excepción de `scripts/check-bundle.mjs` sube de 305 a **310 KB** para esa ruta; recortar la ficha sigue en [[backlog]]. Se probó diferir los paneles de gestión con `React.lazy` y se descartó: Turbopack los reparte en chunks que el script sí ve (314 KB) y el truco no es honesto.

## Fuera de alcance (propuestas 2 a 6 del análisis, pendientes en [[backlog]])
Píldora «Escribe algo…» que abra el formulario, chips de categoría, fijados con borde cálido, tarjeta de tema con último comentario, avatares y miniatura; participantes visibles para el estudiante; lista «Comienza aquí»; clasificación a 30 días; ocultar la barra lateral al estudiante dentro del curso.

## Consecuencias
- Pruebas: `course-view.test.tsx` reescrito (defecto por persona, `?tab=` válido e inválido, menú Gestionar y sus paneles, `?tema=` conservado, axe), `course-rail.test.tsx`, `community/page.test.tsx` (redirección), muro sin H1; la prueba de `ContentTab` espera el h2 «Aula». Verificado a ojo en `demo.localhost:3000` contra un backend simulado en Node (estudiante y docente, 800 y 1440 px).
- `CourseView` recibe la prop `space: SpaceInfo | null`; cualquier otra página que lo monte debe pasarla.
- `COVER_CLASSES` vive en `lib/courses/cover.ts` para que el barril `components/ui` no exporte una constante que la prueba del registro de la galería tomaría por componente.
- Estado en [[estado-actual]]; aprendizajes en [[aprendizajes]].
