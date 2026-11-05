---
tipo: adr
estado: aceptada
fecha: 2026-11-05
tags: [decision, frontend, backend, curso, unidades, apartados, calendario, bundle]
---

# ADR-0097 — Curso por unidades y apartados

Spec: `docs/superpowers/specs/2026-11-04-curso-por-unidades-diseno.md` · plan: `docs/superpowers/plans/2026-11-04-curso-por-unidades.md` (10 tareas) · rama `worktree-feat-curso-por-unidades`.
Enmienda [[0070-ficha-del-curso-estilo-skool-comunidad-como-portada]] (pestaña por defecto) y [[0054-editor-docente-compacto]] (el editor agrupa por apartados).

## Contexto
El usuario entregó tres referencias visuales: (1) un curso organizado por unidades, cada una con cinco apartados (recursos de aprendizaje,
actividades de aprendizaje autónomo, evaluación de la unidad, proyecto interdisciplinario y clases síncronas); (2) la ficha del curso como
una rejilla de tarjetas de unidad con progreso y estado; (3) la página de una unidad con la lista de unidades a la izquierda y las cinco
tarjetas en el centro. Pidió parecerse en la distribución **sin perder nada de lo que ya existe** (comunidad, calendario, tareas, foros,
grabaciones, progreso, vídeo).

La plataforma ya tenía casi todo: `course_section` ordenada, publicable y con progreso; ítems de recurso (`PAGE`, `FILE`, `LINK`, `VIDEO`)
y de actividad (`FORUM`, `ASSIGNMENT`); eventos de calendario con reuniones y grabaciones; publicación programada (`SCHEDULED`). Faltaba
partir la unidad en apartados, enlazar las clases con la unidad y mostrar al estudiante las unidades programadas.

## Decisión
- **Unidad = sección, sin renombrar nada.** Ni tabla, ni entidad, ni endpoint cambian; solo la copia («Unidad n», «Nueva unidad»). El título
  por defecto pasa a «Unidad {n}»; un título genérico («Unidad n», «Sección n») se pinta como «Unidad n» sin antetítulo; uno propio
  conserva «Unidad n» encima.
- **Apartado (`course_item.block`, V40 `-- compat: additive`)**: `RESOURCES | ACTIVITIES | ASSESSMENT | PROJECT | LIVE`, `NOT NULL DEFAULT
  'RESOURCES'` con CHECK. Relleno: `FORUM` y `ASSIGNMENT` → `ACTIVITIES`; el resto `RESOURCES`. Sin `block` en el alta, el mismo criterio por
  tipo. Los apartados son fijos (no se crean, renombran ni reordenan) y un apartado vacío **no se oculta**: muestra un vacío honesto.
- **Todas las altas llevan `block`**: `CreateItem`, `CreateVideoUpload` (Bunny/S3/servicio de vídeo) y la SPI `Materials.create(…, ItemKind,
  block)` que usan foro y tarea; nada de «crear y luego mover» (carrera con una subida larga). `publishRecording` fija `LIVE`. `POST
  items/{id}/move` acepta `block` (ausente = conserva); es la única forma de cambiarlo.
- **Posición densa por unidad; el apartado es una partición.** Mover al índice `k` de un apartado se traduce en el cliente
  (`toSectionPosition`) a la posición de la unidad, **excluyendo el ítem que se mueve** en ambas listas, como hacen `SortableList`,
  `applyItemMove` y `MaterialService.moveItem`.
- **Clase síncrona = evento enlazado a la unidad**: `event.section_id` (FK `ON DELETE SET NULL`, índice parcial por `section_id`, que sirve a la acción de la FK); la regla
  «la unidad es del curso del evento» y «un evento de la institución no admite unidad» se valida en `EventService` (422). En `Update`,
  `section` es tri-estado (ausente = sin cambio, `{sectionId:null}` = quitar). La unidad se comporta como el título: editable por
  ocurrencia con alcance THIS y propagada con ALL. Como el título, ALL solo la escribe en las ocurrencias futuras no desprendidas: una
  ocurrencia desprendida conserva su propia unidad (la regeneración y la copia de lo editado ya la arrastran).
- **El estudiante solo ve la unidad del evento si la ve**: `EventView.section` va nulo si la unidad no está viva (borrador o programada a
  futuro) y quien mira no edita el curso. El calendario lo resuelve con la SPI de solo lectura `Materials.section(id, at)` → `SectionRef`
  (Spring Modulith, sin tocar JPA ajeno).
- **Unidades es la pestaña por defecto** de la ficha para quien ve el contenido (enmienda a [[0070-ficha-del-curso-estilo-skool-comunidad-como-portada]]):
  la comunidad queda a un clic, segunda pestaña. `CourseHome` desaparece; la búsqueda por título y en vídeos pasa a «Buscar en el contenido»,
  plegada bajo la rejilla. Quien edita ve la misma rejilla (con insignias Borrador/Programada) y «Editar contenido» (`?edit=1`).
- **Marcadores bloqueados**: la vista de estudiante incluye las unidades `SCHEDULED` con `publish_at` futuro como marcador
  (`visibleToStudents=false`, `items=[]`, con la fecha): tarjeta atenuada «Bloqueada · Se abre el …», sin enlace. Los borradores siguen sin
  aparecer. El aula, «Continuar» y el progreso las ignoran. «Bloqueada» = programada (no hay bloqueo secuencial).
- **Numeración por la posición del servidor + 1**, igual para todos los roles y pantallas: con un borrador entre dos publicadas el
  estudiante ve «Unidad 1» y «Unidad 3» (honesto, y docente y estudiante nunca llaman «Unidad 2» a cosas distintas).
- **Ventana del calendario compartida con la agenda**: la rejilla y la página de unidad usan `useCalendarRange(hoy, hoy + 60 días)` con las
  mismas `from/to` que la agenda (una sola petición por visita); el apartado Clases síncronas del editor pide desde hoy − 30 días para
  listar la clase pasada junto a su grabación. Una clase o entrega a más de 60 días no sale en la línea de contexto: aceptado.
- **Orden de lectura = orden agrupado**: el índice del aula agrupa por apartado y `flattenItems` emite los ítems de cada unidad por `BLOCKS`
  y luego por posición, así «anterior/siguiente», «Continuar» y el carril siguen lo que se ve.
- **Editor por apartados** (enmienda a [[0054-editor-docente-compacto]]): misma columna compacta, unidades plegables, arrastre y
  «Subir/Bajar», publicación, cuotas y vista previa; dentro de cada unidad los cinco apartados con su «Agregar» y su lista reordenable (grupo
  `items`: se arrastra entre apartados y unidades), submenú «Apartado» en la fila y, en Clases síncronas, las clases de la unidad con
  Editar/Borrar y «Nueva clase» (diálogo de evento con la unidad fija). `?unit=` despliega y revela esa unidad.
- **Presupuesto** (medido 2026-11-05 con la rama completa, `pnpm build`): `/tenant/courses/[id]` **314 KB** (259 inicial + 54 lazy) con
  límite 321 **sin cambios**; `/tenant/courses/[id]/units/[sectionId]` (ruta nueva) **262 KB** (247 + 15); `/tenant/courses/[id]/learn`
  **273 KB** (246 + 27); límite general 300. Para no subir el límite pasaron a `React.lazy` (no se montan al cargar) los cuatro diálogos de
  «Agregar», el editor Markdown del foro dentro del suyo y el cuerpo de «Buscar en el contenido». Anotado en `frontend/scripts/check-bundle.mjs`.

## Consecuencias
- **No objetivos al [[backlog]]**: cuestionarios con intentos y tiempo; metadatos del proyecto (asignaturas integradas, rúbrica);
  «Calificaciones» y «Mensajes»; bloqueo secuencial; fecha de cierre editable de la unidad; progreso en «Mis cursos»; numeración sin huecos.
  El vacío de Evaluación en el editor lo dice («Agrega aquí la evaluación (una tarea). Los cuestionarios con intentos llegarán en otra
  entrega», `units.empty.ASSESSMENT.editor`).
- Pruebas: backend con `V40MigrationTest`, `MaterialBlocksFlowTest`, marcadores bloqueados, `EventService` (unidad ajena → 422) y
  publicación de grabaciones en `LIVE`; frontend (vitest + axe) en rejilla, página de unidad, índice del aula, editor por apartados y
  diálogo de evento; E2E `unidades: crear, agregar en dos apartados, publicar y verla como estudiante` en `frontend/e2e/material-flows.spec.ts`
  (pasa contra `make up`). Suites: frontend 326 archivos / 3912 pruebas sobre `a8d5f815`; backend 3006 pruebas sobre `2ff2eb32`, sin cambios
  de backend después (detalle en [[estado-actual]]).
- Los dos E2E anteriores de `material-flows.spec.ts` se pasaron al nuevo flujo (rejilla → página de la unidad → fila → aula; el docente con
  «Editar contenido» y el «Agregar» de cada apartado). El del móvil pasa. El del docente **tal como está en el repositorio** (subida del PDF,
  publicación de «guia» y «Siguiente» → `iframe`) **nunca ha pasado de principio a fin**: sigue omitido sin S3 y solo pasó una copia
  temporal sin la subida del PDF ni esos pasos (ya borrada); pendiente en [[backlog]]. Su comprobación del `iframe` de YouTube ahora admite
  los parámetros de seguimiento (`src^=`).
- Revisión a ojo hecha por el controlador sobre `make up` (ficha, página de unidad, editor y aula, docente y estudiante, sin errores de
  consola); de ella salieron el antetítulo del aula «Unidad n · {apartado}» (siempre el número) y el rótulo visible «Avance del curso».
- **Producción (2026-11-05, 11:04–11:06 UTC):** fusionado en `main` (`107da155`) y desplegado como `v1.1.0` con `deploy.sh` (código 0, Flyway
  V39 → V40, `.previous=v1.0.1`, Workers `510fbf06`/`d289440c`, humo público correcto). El relleno de V40 no tenía filas que mover (sin
  `FORUM`/`ASSIGNMENT` en producción). **No verificado**: el flujo real en producción con una sesión de docente o estudiante (la revisión a ojo
  fue en `demo.localhost:3000`); el E2E del docente con S3 real. El relleno de V40 no tiene prueba propia (Flyway lo aplica antes de las pruebas).
- Menores diferidos de las revisiones en [[backlog]]; aprendizajes en [[aprendizajes]]; estado en [[estado-actual]].
