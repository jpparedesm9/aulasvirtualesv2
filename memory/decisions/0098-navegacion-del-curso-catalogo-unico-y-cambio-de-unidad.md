---
tipo: adr
estado: aceptada
fecha: 2026-11-05
tags: [decision, frontend, navegacion, catalogo, unidades, aula]
---

# ADR-0098 — Navegación del curso: catálogo único, cambio de unidad en el cliente y regreso a la unidad

Enmienda [[0097-curso-por-unidades-y-apartados]] tras la primera revisión de uso de `v1.1.0` (rama `feat/navegacion-unidades`).

## Contexto
Con la rejilla de unidades en producción el usuario señaló tres fallos de navegación: (1) el catálogo `/courses` pintaba «Mis cursos» y, debajo,
el catálogo entero con los mismos cursos repetidos; (2) la lista de unidades de la página de la unidad era un enlace corriente que pedía al servidor
cuatro lecturas por clic (no se sentía «fluida»); (3) en el aula, «Volver al curso» llevaba a la portada del curso y no a la unidad de la que se
venía, así que desde un recurso no se podía retroceder un nivel.

## Decisión
- **Catálogo: UNA lista** (`courses-view.tsx`). Quien tiene cursos propios abre en «Mis cursos (n)» (todos, filtrados en el cliente) y alterna a
  «Todos los cursos» (catálogo paginado en el servidor, la consulta solo corre en esa vista). Búsqueda y categoría compartidas; la búsqueda ignora
  tildes y mayúsculas; un curso propio lleva su rol como etiqueta en las dos vistas, así que nunca se repite. Sin cursos propios no hay alternador.
  El encabezado de la lista es un `h2` solo para lectores de pantalla (el `h3` de la tarjeta lo necesita para el orden de encabezados).
- **Cambio de unidad sin ir al servidor** (`unit-view.tsx`, `units-rail.tsx`). El material ya está en el cliente, así que un clic normal en la lista
  (o en «Unidad anterior» / «Siguiente unidad», nuevos, al pie) hace `window.history.pushState` y la unidad abierta se **deriva de `usePathname()`**
  (Next sincroniza `pushState` con él; el botón Atrás también). Ctrl/⌘/Mayús/clic central conservan el enlace de siempre (`isPlainClick`). Una ruta
  que no sea una unidad que el usuario pueda abrir (bloqueada, desconocida) vuelve a la de la carga. Al cambiar, el foco pasa al `h1` y la página
  sube al inicio. Las migas pasaron del servidor al cliente (`UnitView` las pinta; antes `page.tsx` las pasaba por `breadcrumbs`) para no quedar
  con el título de la unidad inicial.
- **Del recurso se vuelve a su unidad** (`classroom-view.tsx`): el enlace de la cabecera es «Volver a {unidad}» (`unitHref` de la sección del ítem
  mostrado, con `?preview=1` si es la vista previa); sin ítem (curso vacío) vuelve a la ficha. El título del curso de la cabecera enlaza a la rejilla
  y el índice del aula pone junto a cada unidad un enlace a su página (`OutlinePanel.unitHref`).

## Alternativas descartadas
- `router.push` entre unidades: repite la ruta del servidor (ficha, permisos, mis cursos, material) en cada clic.
- Un `layout.tsx` que conserve la lista entre unidades: necesitaría repetir en el layout las lecturas de permisos y material para elegir la vista.
- Dos secciones con «Mis cursos» arriba y el catálogo abajo sin los propios: el catálogo paginado en el servidor no puede excluir los propios sin
  un parámetro nuevo en la API.

## Consecuencias
- Cero cambios de backend, de migraciones y de presupuesto de rutas nuevas; `UnitView` ya no recibe `breadcrumbs`.
- Pruebas: catálogo (lista única, búsqueda en «Mis cursos», sin alternador), cambio de unidad con `pushState` (y modificadores, ruta
  bloqueada, foco, anterior/siguiente, vista previa), aula (regreso a la unidad, vista previa, enlaces del índice) y un paso nuevo en el E2E
  `unidades` (recurso → «Volver a Unidad 1»).
- Una unidad borrada o despublicada mientras la página está abierta cae a la de la carga hasta que el material se refresque; aceptado.
- El título del documento no cambia al cambiar de unidad por `pushState`; pendiente menor en [[backlog]].
