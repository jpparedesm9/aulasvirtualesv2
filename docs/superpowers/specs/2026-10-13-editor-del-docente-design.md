# Editor de contenido del docente (subproyecto E)

Fecha: 2026-10-13 · Estado: spec para revisión · Parte 3 de 3 del rediseño de la pantalla del curso
(P progreso ✅ → A aula del estudiante ✅ → **E editor del docente**).

## Intención

Hoy el docente trabaja en `ContentEditor`: cuotas arriba, una tarjeta alta por sección (cabecera con asa, título,
estado, «Agregar», Subir/Bajar y menú) y filas de ítem también altas (asa, icono, título, línea secundaria,
hasta cuatro badges, Subir/Bajar, menú). Un curso de 6 secciones × 6 ítems exige varias pantallas de
desplazamiento, no muestra miniaturas y no deja ver de un vistazo qué está publicado, en borrador o en proceso.

E compacta el editor **sin cambiar su lógica**: la misma edición en el sitio, el mismo arrastre, los mismos menús,
subidas y cuotas, con menos altura y más información visible.

**Éxito:** un curso de ~36 ítems se ve y se reordena con ≤ 2 pantallas de scroll; el docente reconoce cada vídeo
por su miniatura y ve el estado de publicación de un vistazo; pliega secciones y el navegador lo recuerda.

## Decisiones tomadas

| Tema | Decisión |
|---|---|
| Disposición | **Una columna compacta**: mismo flujo vertical del editor actual. Descartado el modelo de dos paneles (mucho más trabajo, peor en móvil). |
| Secciones | **Plegables**, abiertas por defecto; el pliegue se recuerda por curso y navegador (`localStorage`, nunca bloquea). |
| Cuotas | **Resumen plegado en la cabecera** del editor; se despliega a las barras actuales. El aviso al 80 %/100 % sigue en texto, visible plegado. |
| Filas | Compactas con **miniatura** (`ItemThumb`, reutilizado de A), título editable en línea, meta y **un solo estado** visible. |
| Backend | Sin cambios. Mismos DTO, endpoints y `useMaterialActions`. |
| Alcance | Solo el editor (`canEdit`). La vista del estudiante y la vista previa («Ver como estudiante») no cambian. |

## Estructura

```
┌ Cabecera del editor ─────────────────────────────────────────────────┐
│ 6 secciones · 36 ítems          [Cuotas ▸ 62 % · Vídeo 91 % ⚠]        │
│                         [Plegar todo] [Ver como estudiante ○]         │
├──────────────────────────────────────────────────────────────────────┤
│ ▾ ⠿ Introducción        Publicada · 5 ítems · 2 borradores  [+ ⋯]    │
│    ⠿ ▭ Bienvenida            4:12 ·········· Publicado         ⋯     │
│    ⠿ ▭ Instalación           8:40 ·········· Borrador          ⋯     │
│ ▸ ⠿ Fundamentos         Publicada · 7 ítems                  [+ ⋯]   │
└──────────────────────────────────────────────────────────────────────┘
```

### Cabecera del editor (`EditorToolbar`, nuevo)

- El `h2` de pestaña ya existe (sr-only en `ContentTab`); aquí van **contadores** (secciones, ítems) y los
  controles que hoy están dispersos: «Plegar/Desplegar todo», el interruptor «Ver como estudiante» (se mueve
  desde `ContentTab` al mismo renglón) y el resumen de cuotas.
- **Resumen de cuotas (`QuotaSummary` compacto):** botón con el porcentaje más alto entre archivos y vídeo y,
  si alguna está ≥ 80 %, un aviso **en texto** («Cuota de vídeo casi llena»). Al activarlo se despliegan las
  `QuotaBar` actuales (sin cambios) debajo de la cabecera. `aria-expanded`/`aria-controls`. Sin datos de cuota:
  no se muestra nada (como hoy).

### Sección (`SectionPanel`)

- Cabecera en **una línea**: botón de pliegue (chevron, `aria-expanded`, `aria-controls`), asa, título editable en
  línea, resumen «N ítems · M borradores» en texto, `StatusBadge`, «Agregar» y menú. Subir/Bajar de la sección
  siguen dentro de la cabecera (ver «Subir/Bajar y asa»).
- Plegada, el contenido queda `inert` y oculto (patrón de `CollapsibleSection`); no se puede arrastrar un ítem
  **dentro** de una sección plegada. Mitigación: «Mover a…» del menú del ítem sigue disponible; las secciones
  plegadas no se abren solas durante un arrastre (YAGNI; se documenta).
- Estado de pliegue: `useCollapsedSections(courseId)` → `{ isOpen(id), toggle(id), setAll(open, ids) }`.
  Clave `aulas:editor:collapsed:{courseId}`, valor = ids plegados. Lectura/escritura en `try/catch`; sin
  almacenamiento, todas abiertas. Secciones nuevas nacen abiertas. Ids que ya no existen se descartan al leer.

### Fila de ítem (`ItemRow`)

- Altura objetivo ≈ 56 px (hoy ≈ 88 px con badges): asa · `ItemThumb` (w-16) · título + meta · estado · menú.
- **Un estado primario** a la derecha: `StatusBadge` de publicación. Los avisos accesorios («Vídeo
  interrumpido», estado del vídeo mientras procesa, «Publicar al estar listo», «Oculto por la sección») pasan a
  **chips pequeños en la línea de meta** solo cuando aplican, con el mismo texto actual (no solo color).
- `KindIcon` desaparece de la fila: la miniatura/marcador ya indica el tipo; su texto accesible se conserva
  como `sr-only` junto al título.
- Subida en curso (`ItemUpload`) se muestra bajo la fila como hoy.
- Foro: «Ir al foro» pasa de botón con texto a enlace en la línea de meta (sigue accesible con su `aria-label`).

### Subir/Bajar y asa

El asa de arrastre (teclado + puntero) se conserva siempre visible. Subir/Bajar (alternativa de un clic, WCAG
2.5.7) se muestran **solo con `hover`/`focus-within`** en dispositivos con puntero (`@media (hover: hover)`) y
**siempre** en táctil. La alternativa está disponible en todos los dispositivos.

## Datos y estado

Sin endpoints nuevos. `useCourseMaterial(courseId, 'editor')`, `useMaterialQuota` y `useMaterialActions` igual.
Estado local nuevo: pliegue de secciones (arriba) y apertura del resumen de cuotas (no persiste).

## Errores y estados

Sin cambios de comportamiento: carga con esqueleto, fallo con «Reintentar», vacío con `EmptyState`.
`localStorage` inaccesible ⇒ todo abierto, sin avisos.

## Accesibilidad

- Pliegue y cuotas: botón con `aria-expanded` y `aria-controls`, foco visible, `prefers-reduced-motion` respetado.
- Toda la información que hoy se transmite con color/badge sigue en texto.
- El foco tras eliminar/mover/cerrar diálogos (`rememberNeighbour`, `focusRow`, `afterDialog`) **no cambia**; la
  fila conserva `data-item-id` y el menú `aria-haspopup="menu"` de los que depende. Al plegar una sección con
  el foco dentro, el foco pasa al botón de pliegue.
- Un ítem dentro de una sección plegada no es alcanzable por teclado (`inert`).

## Pruebas

- **Hook** `useCollapsedSections`: lee/escribe, descarta ids obsoletos, tolera `localStorage` que lanza.
- **`SectionPanel`:** pliega y despliega, contenido `inert` plegado, resumen «N ítems · M borradores»,
  `aria-expanded`, el foco vuelve al botón de pliegue.
- **`QuotaSummary`:** plegado muestra el máximo y el aviso en texto a 80 %/100 %; desplegado muestra ambas
  barras; sin vídeo solo archivos; sin datos, nada.
- **`ItemRow`:** miniatura presente, un solo estado primario, chips accesorios solo cuando aplican, texto del
  tipo `sr-only`, foco tras eliminar sin regresiones.
- **`ContentEditor`/`ContentTab`:** «Plegar todo» y «Desplegar todo»; el interruptor de vista previa sigue
  funcionando; **regresión** de `content-editor.test`, `content-items.test`, `content-video.test`,
  `content-tab.test`.
- **Bundle:** respetar ≤ 300 KB gzip por ruta; el editor ya es diferido (`lazy.tsx`).

## Fuera de alcance de E

Editor en dos paneles con vista previa; edición del cuerpo/resumen del ítem; arrastrar a secciones plegadas;
miniaturas reales para S3 (backlog de A); acciones masivas (publicar/mover varios); duplicar ítems.

## Riesgos y preguntas abiertas

- **Arrastre entre secciones con plegado:** límite aceptado; si molesta, abrir la sección bajo el cursor tras
  500 ms es un cambio aislado en `SortableList`.
- **Foco al eliminar:** `rememberNeighbour` navega por `closest('li')`; la nueva estructura debe conservar la
  anidación `li` (sección) › `li` (ítem). Hay prueba de regresión.
- **Miniaturas Bunny** siguen condicionadas a `MEDIA_CDN_ORIGINS` (ver A); el marcador cubre el fallo.
