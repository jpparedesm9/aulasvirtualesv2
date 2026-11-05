# Curso organizado por unidades (diseño)

Fecha: 2026-11-04 · Estado: **spec para aprobación del usuario** · Reorganiza la ficha del curso, el editor del docente y el aula
alrededor de la unidad de estudio y sus cinco apartados.

## 1. Intención

El usuario entregó tres referencias visuales: (1) «Un curso organizado por unidades», cada unidad con cinco apartados
(recursos de aprendizaje, actividades de aprendizaje autónomo, evaluación de la unidad, proyecto interdisciplinario y
clases síncronas); (2) la vista del curso como una rejilla de tarjetas de unidad con progreso y estado; (3) la vista de una
unidad con la lista de unidades a la izquierda y las cinco tarjetas en el centro. Pidió que la plataforma adopte esa
organización, que se parezca en la distribución y que **no se pierda nada de lo que ya existe** (foros, calendario,
tareas, comunidad, grabaciones, progreso, vídeo).

Lo que ya tenemos encaja casi uno a uno:

| Referencia | Hoy en la plataforma | Qué falta |
|---|---|---|
| Unidad de estudio | `course_section` (ordenada, publicable, con progreso por sección) | Solo el nombre en la interfaz y la tarjeta |
| Recursos de aprendizaje | Ítems `PAGE`, `FILE`, `LINK`, `VIDEO` | Separarlos de las actividades dentro de la unidad |
| Actividades autónomas | Ítems `FORUM` (actividad del foro) y `ASSIGNMENT` (tarea) | Lo mismo |
| Evaluación de la unidad | No hay cuestionarios ([[backlog]]: cuestionarios y banco de preguntas) | Un lugar fijo para «la evaluación», que hoy solo puede ser una tarea |
| Proyecto interdisciplinario | Nada específico | Un lugar fijo; el producto es una tarea, la discusión un foro, el brief un archivo |
| Clases síncronas | Eventos del calendario del curso, reuniones RealtimeKit, grabaciones publicadas como vídeo | Enlazar el evento con la unidad |
| Estados Completada / En curso / Disponible / Bloqueada | Progreso por sección; publicación programada (`SCHEDULED`) | Mostrar al estudiante la unidad programada como «bloqueada» |

**Éxito:** el estudiante abre el curso y ve sus unidades con progreso; entra a una unidad y encuentra los cinco apartados
con su contenido real (o un vacío honesto); desde cualquier ítem llega al aula de siempre. El docente organiza la unidad
por apartados sin perder arrastrar, publicar, programar, cuotas ni vista previa, y al crear una clase en el calendario la
asigna a una unidad.

## 2. Objetivos, no objetivos y anti-objetivos

**Objetivos**
1. La ficha del curso muestra una rejilla de **unidades** con progreso y estado como pestaña por defecto para quien ve el contenido.
2. Página propia de la unidad con los **cinco apartados** en la distribución de la referencia y la lista de unidades al lado.
3. Cada ítem pertenece a un **apartado**; el docente lo elige al crearlo y puede cambiarlo.
4. Las clases síncronas de una unidad son **eventos del calendario enlazados a ella**, con «Unirse», próximos y grabaciones.
5. La unidad programada para más adelante aparece al estudiante como **bloqueada con su fecha**.
6. Ninguna función existente desaparece: comunidad, calendario con mes y asistencia, participantes, métodos, ajustes, aula, editor
   compacto con arrastre y publicación, cuotas, vista previa, progreso, comentarios de vídeo, transcripciones, tareas y foros.

**No objetivos (quedan fuera de esta entrega y van al [[backlog]])**
- Cuestionarios con intentos y tiempo («2 intentos permitidos», «40 min»): no existe el motor de cuestionarios. La tarjeta
  Evaluación muestra lo que el docente ponga en ese apartado (hoy, tareas y foros) y lo dice con claridad.
- Metadatos del proyecto («Integra: Matemática, Ciencias…», rúbrica): no hay modelo de rúbricas ni de asignaturas integradas.
- Entradas de menú «Calificaciones» y «Mensajes»: no existen el libro de calificaciones ni la mensajería. «Mis logros» ya vive en
  el perfil (insignias). El menú lateral de la institución no cambia.
- Bloqueo secuencial («no puedes abrir la 3 sin terminar la 2»): no existe el acceso condicional. «Bloqueada» = programada.
- Fecha de cierre editable de la unidad («Cierra el 21 nov»): se deriva de las fechas límite de sus tareas y actividades.
- Progreso en las tarjetas de «Mis cursos» del catálogo (una lectura más por curso): otra entrega.

**Anti-objetivos (sería un fracaso aunque funcione)**
- Inventar datos: contadores, «2 intentos», asignaturas integradas o estados que la plataforma no calcula.
- Perder el aula a pantalla completa o el editor compacto y volver a formularios por tipo.
- Romper el presupuesto de bundle de la ficha sin decirlo (hoy 320 KB con límite 321).
- Una segunda forma de «volver»: las migas de pan siguen siendo el único patrón ([[0055-navegacion-coherente-menu-agrupado]]).

## 3. Restricciones

- Monorepo: `backend/` Spring Boot 3 + PostgreSQL con RLS; `frontend/` Next.js 16 con design system propio, i18n es/en y
  presupuesto de bundle por ruta (`frontend/scripts/check-bundle.mjs`). Reutilizar `components/ui` antes de crear nada.
- Migraciones desde V40 llevan cabecera `-- compat: additive|breaking` (`MigrationHeaderTest`); esta entrega es **aditiva**.
- Tokens de tema, nunca colores literales; WCAG AA; teclado y foco visible; alternativa de un clic al arrastre (WCAG 2.5.7).
- Español como lengua base de la copia; claves en `messages/es.json` y `messages/en.json`.
- La comunidad del curso dejó de ser la pestaña por defecto: se registra en un ADR nuevo que enmienda
  [[0070-ficha-del-curso-estilo-skool-comunidad-como-portada]] (la comunidad sigue a un clic, segunda pestaña).

## 4. Modelo: unidad y apartado

### 4.1 Vocabulario
- **Unidad** = `course_section`. No se renombra ninguna tabla, entidad ni endpoint; solo la copia de la interfaz («Unidad 1», «Nueva
  unidad», «Unidades del curso»). El título sigue siendo libre: la referencia numera y titula («Unidad 2 · Funciones lineales»);
  el número es la posición + 1 y el título es `section.title`.
- **Apartado** (`block`) = una de cinco cajas fijas dentro de la unidad, en este orden:

| Código | Nombre | Qué contiene | Icono |
|---|---|---|---|
| `RESOURCES` | Recursos de aprendizaje | Páginas, archivos, enlaces, vídeos | libro |
| `ACTIVITIES` | Actividades de aprendizaje autónomo | Tareas, foros (actividades), retos | bombilla |
| `ASSESSMENT` | Evaluación de la unidad | Lo que evalúa la unidad (hoy una tarea; mañana el cuestionario) | círculo con check |
| `PROJECT` | Proyecto interdisciplinario | Brief (archivo), discusión (foro), producto (tarea) | personas |
| `LIVE` | Clases síncronas | Eventos del calendario enlazados a la unidad y sus grabaciones | play |

Los apartados son fijos: no se crean, renombran ni reordenan. Un apartado vacío **no se oculta** al estudiante: muestra un vacío
corto («Todavía no hay recursos en esta unidad»), porque la estructura es el mensaje pedagógico de la referencia.

### 4.2 Datos (migración V40, `-- compat: additive`)
- `course_item.block text NOT NULL DEFAULT 'RESOURCES' CHECK (block IN ('RESOURCES','ACTIVITIES','ASSESSMENT','PROJECT','LIVE'))`.
  Relleno en la misma migración: `FORUM` y `ASSIGNMENT` → `ACTIVITIES`; el resto queda en `RESOURCES`. Sin índice (se lee por curso).
- `event.section_id uuid NULL REFERENCES course_section(id) ON DELETE SET NULL` + índice `(tenant_id, section_id)`. La regla «la unidad
  pertenece al curso del evento» se valida en `EventService` (no cabe en un CHECK): un evento de la institución (`course_id` nulo) no
  admite unidad. Al editar una serie con alcance `ALL`, la unidad se propaga como los demás campos.
- Nada más cambia de esquema. La posición de los ítems sigue siendo **densa por unidad**; el apartado es una partición de esa lista
  (ver §6.3 para cómo se traduce un movimiento dentro de un apartado).

### 4.3 API
- `ItemView.block`. `CreateItem.block` opcional (ausente = por tipo: `FORUM`/`ASSIGNMENT` → `ACTIVITIES`, el resto `RESOURCES`).
  Las altas de actividad del foro y de tarea (módulos `forum` y `assignment`, que llaman a `Materials.create(…, ItemKind)`) aceptan
  `block` opcional y lo pasan por la SPI; si el constructor prefiere no tocar la SPI, el frontend crea y luego mueve (§6.3) y lo deja
  anotado.
- `POST tenant/items/{id}/move {sectionId, position, block?}`: `block` ausente conserva el actual. Es la única forma de cambiar el apartado.
- `EventView.section: {id, title, position} | null`; `EventRequests.Create/Update.sectionId` (en `Update`, ausente = sin cambio,
  `null` = quitar). `GET …/calendar/range` y `upcoming` lo incluyen sin cambios de forma.
- `POST tenant/events/{id}/recordings/{rid}/publish {sectionId, title}`: el ítem nace con `block = LIVE`; el diálogo propone la
  unidad del evento.
- **Vista de estudiante del material:** las unidades `SCHEDULED` con `publish_at` futuro se incluyen como marcador bloqueado
  (`visibleToStudents=false`, `publishAt` con la fecha, `items=[]`). Los borradores siguen sin aparecer. El progreso no las cuenta
  (no tienen ítems); el aula y «Continuar» las ignoran (§5.3).

## 5. Pantallas

### 5.1 Ficha del curso `/courses/{id}` (sin cambiar de ruta)
Cabecera y migas iguales. Pestañas, en este orden: **Unidades** · Comunidad · Calendario · Participantes · Acerca de; el menú
«Gestionar» no cambia. `?tab=content` sigue valiendo y apunta a Unidades (es el mismo valor interno; no se rompe ningún enlace).
Pestaña por defecto: Unidades si el usuario ve contenido (matriculado o editor); si no, Comunidad y, sin comunidad, Acerca de.

**Pestaña Unidades (estudiante):**
```
┌ Mis unidades de estudio                          Avance del curso: 38 % ▓▓▓░░ ┐
│ ┌──────────────┐ ┌──────────────┐ ┌──────────────┐                            │
│ │▮ UNIDAD 1     │ │▮ UNIDAD 2     │ │▮ UNIDAD 3     │  (3 col ≥ xl, 2 ≥ sm, 1)  │
│ │ Números reales│ │ Funciones…    │ │ Sistemas…     │                            │
│ │ 4 recursos ·  │ │ jue 30 · 10:00│ │ Entrega 21 nov│   ← una línea de contexto │
│ │ ▓▓▓▓▓ 100 %   │ │ ▓▓▓░░ 60 %    │ │ ░░░░░ 0 %     │                            │
│ │ Completada    │ │ En curso      │ │ Disponible    │                            │
│ └──────────────┘ └──────────────┘ └──────────────┘                            │
│ ┌──────────────┐                                                               │
│ │▮ UNIDAD 4     │  atenuada, 🔒 Se abre el 21 nov                               │
│ └──────────────┘                                                               │
└───────────────────────────────────────────────────────────────────────────────┘
```
- Tarjeta = enlace a la página de la unidad. Franja superior de color por posición (ciclo de `COVER_CLASSES`: iris, sunset, sky,
  leaf, coral), overline «UNIDAD n», título, **una** línea de contexto (la primera que exista: próxima clase de la unidad, próxima
  entrega, o «n recursos · m actividades»), barra de progreso y estado en texto (no solo color).
- Estado: `Completada` (100 %), `En curso` (> 0), `Disponible` (0 % y publicada), `Bloqueada · Se abre el {fecha}` (marcador
  programado; la tarjeta no es un enlace). Sin seguimiento de progreso (docente sin matrícula) no hay barra ni estado: solo conteos.
- Barra de «Avance del curso» arriba a la derecha (`useCourseProgress`); «Continuar» se queda en la columna derecha (`CourseRail`)
  como hoy: no se duplica.
- Búsqueda por título y búsqueda en vídeos (`LazyVideoSearch`) de la portada actual se conservan **debajo** de la rejilla, en una
  fila plegada «Buscar en el contenido» (botón que la despliega), para no perder esa función sin que domine la pantalla.
- Vacío: «Todavía no hay unidades» con la copia actual de `emptyStudent`.

**Pestaña Unidades (quien edita):** la misma rejilla (con la vista de editor: todas las unidades, insignia de estado Borrador /
Programada en la tarjeta) y, a la derecha de la fila superior, el botón **«Editar contenido»** que cambia al editor (§6). El
interruptor «Ver como estudiante» sigue dentro del editor y la rejilla hace de vista previa natural. El editor se recuerda con
`?tab=content&edit=1` para que «atrás» desde un foro o una tarea vuelva a él.

**Columna derecha (`CourseRail`):** sin cambios; «Continuar en el aula» sigue ahí.

### 5.2 Página de la unidad `/courses/{id}/units/{sectionId}` (nueva, dentro del shell)
Server Component con las mismas lecturas que la ficha (curso, permisos, mis cursos) más `material` (vista de estudiante para el
estudiante, de editor para quien edita, y `?preview=1` para que el editor vea la de estudiante) y `progress`. Migas:
«Cursos › {curso} › Unidad n». Quien no ve contenido vuelve a la ficha (misma regla que `/learn`). Una unidad bloqueada o
inexistente para el estudiante: 404.

```
┌ Cursos › MAT101 › Unidad 2 ─────────────────────────────────────────────────────┐
│ UNIDADES        │ Matemática · Unidad 2                 [60 % completado] [Entrega 21 nov] │
│ ● Unidad 1  ✓   │ Funciones lineales                                                       │
│ ● Unidad 2  ◐   │ (resumen de la unidad, si hay)                                           │
│ ● Unidad 3      │ ┌ 📖 Recursos ──────┐ ┌ 💡 Actividades ────┐ ┌ ✓ Evaluación ───────┐   │
│ ● Unidad 4  🔒  │ │ ▷ Vídeo: la recta  │ │ ✎ Tarea: tabla…    │ │ ✎ Prueba de unidad   │   │
│ ● Unidad 5  🔒  │ │ 📄 Lectura (PDF)   │ │ 💬 Foro de discusión│ │  Entrega 21 nov      │   │
│                 │ └────────────────────┘ └────────────────────┘ └──────────────────────┘   │
│                 │ ┌ 👥 Proyecto interdisciplinario ──────────┐ ┌ ▷ Clases síncronas ──┐   │
│                 │ │ 📄 Brief del proyecto                     │ │ Jue 30 oct · 10:00    │   │
│                 │ │ 💬 Foro del equipo  ✎ Entrega: infografía │ │ [Unirse a la clase]   │   │
│                 │ └──────────────────────────────────────────┘ │ ▷ Grabaciones (3)     │   │
│                 │                                               └──────────────────────┘   │
└──────────────────────────────────────────────────────────────────────────────────────────┘
```
- **Lista de unidades** a la izquierda (`lg:grid-cols-[16rem_minmax(0,1fr)]`): punto de color, «Unidad n», estado como icono + texto
  oculto (`✓` completada, `◐` en curso, `🔒` bloqueada con la fecha en `title`), la actual con `aria-current="page"`. Debajo de `lg` es
  una tira horizontal de chips desplazable (mismo estilo que los chips del muro). El enlace «Volver al curso» de la referencia **no se
  añade**: las migas ya lo son (anti-objetivo 4).
- **Cabecera de la unidad:** overline «{curso} · Unidad n», h1 con el título, resumen (`section.summary`), chips: «{p} % completado»
  (solo con seguimiento) y «Próxima entrega: {fecha}» o «Próxima clase: {fecha}» (lo más cercano; nada si no hay). Quien edita ve el
  botón **«Editar unidad»** → `/courses/{id}?tab=content&edit=1&unit={sectionId}` (el editor despliega y revela esa unidad).
- **Cinco tarjetas** en la rejilla de la referencia: fila 1 Recursos · Actividades · Evaluación; fila 2 Proyecto (dos columnas) ·
  Clases síncronas. En `md` dos columnas; en móvil una. Cabecera de tarjeta teñida con el color del apartado (tokens de estado y
  acento del tema, no colores literales) con icono y título; cuerpo = lista de ítems del apartado con icono por tipo, título, meta
  (duración, tamaño, host) y estado (✓ / ● / ∅) igual que `OutlinePanel`; tocar un ítem abre el aula en ese ítem (`learnHref`), con
  `preview` para quien edita. Las tareas y foros muestran además «Entrega: {fecha}» si la tienen (ya viene en los `deadlines` del
  calendario: no se pide la tarea una a una).
- **Evaluación:** si está vacía, el estudiante lee «El docente aún no publicó la evaluación de esta unidad» y quien edita «Agrega aquí
  la evaluación (una tarea). Los cuestionarios con intentos llegarán en otra entrega» (copia honesta, no objetivo 1).
- **Clases síncronas:** la próxima clase de la unidad (eventos con `section.id` igual, desde ahora; de `useCalendarRange` del curso,
  que ya trae 60 días) con fecha y hora en la zona del usuario, botón **«Unirse a la clase»** reutilizando `JoinLink` (misma ventana
  de entrada, reunión en la plataforma o enlace externo; presencial muestra la dirección), lista de hasta 3 próximas, «Ver en el
  calendario» (`?tab=calendar`), y «Grabaciones (n)» = ítems del apartado `LIVE` (vídeos), cada uno abre el aula. Quien edita ve
  «Nueva clase» que abre `LazyEventDialog` con la unidad preseleccionada. Sin eventos ni grabaciones: «No hay clases programadas».
- Esta ruta es nueva: presupuesto de 300 KB propio. Carga `JoinLink`/`EventDialog` igual que la pestaña Calendario (`React.lazy`
  para el diálogo; el botón cuenta).

### 5.3 Aula `/courses/{id}/learn` (ajustes pequeños)
- El índice (`OutlinePanel`) agrupa dentro de cada unidad por apartado con un subtítulo pequeño (solo apartados con ítems); la
  cabecera de la unidad conserva «hechos/total». El overline del artículo pasa a «Unidad n · {apartado}».
- Las unidades bloqueadas (marcadores) no aparecen en el índice ni en «anterior/siguiente» (`flattenItems` las salta).
- Nada más cambia: reproductor, comentarios, transcripción, progreso, panel de tarea, foro.

### 5.4 Calendario
- El diálogo de evento de un curso gana el campo **«Unidad»** (`Select` opcional, lista las unidades del curso en vista de editor;
  «Sin unidad» por defecto; al venir desde la tarjeta Clases síncronas, preseleccionada).
- La tarjeta de evento y el detalle muestran la insignia «Unidad n» cuando existe; el calendario de la institución también (ya muestra
  el curso).
- Publicar una grabación propone la unidad del evento y el ítem nace en `LIVE`.

### 5.5 Catálogo `/courses` y menú lateral
Sin cambios en esta entrega (no objetivos).

## 6. Editor del docente por apartados

### 6.1 Disposición
Sigue siendo el editor compacto de una columna ([[0054-editor-docente-compacto]]): lista de **unidades** plegables, arrastre y
«Subir/Bajar», publicación y programación, cuotas plegadas, «Ver como estudiante». Dentro de cada unidad desplegada, los ítems se
agrupan en los **cinco apartados en orden fijo**, cada uno con su subtítulo, su botón «Agregar» y su lista reordenable:

```
▾ Unidad 2 · Funciones lineales            3 elementos · 1 en borrador  [Publicada] [Agregar ▾] […]
   Recursos de aprendizaje                                                              [+ Agregar]
     ⋮ ▭ Vídeo: la recta        4:12  Publicado  […]
     ⋮ ▭ Lectura guiada (PDF)   1,2 MB Borrador   […]
   Actividades de aprendizaje autónomo                                                  [+ Agregar]
     ⋮ ✎ Tarea: tabla de valores           Publicado  […]
   Evaluación de la unidad                                                              [+ Agregar]
     (vacío: «Sin evaluación. Agrega una tarea.»)
   Proyecto interdisciplinario                                                          [+ Agregar]
   Clases síncronas                                                       [+ Nueva clase] [+ Agregar]
     Jue 30 oct · 10:00 · En línea · Reunión en la plataforma   (evento: Editar / Borrar como en el calendario)
     ⋮ ▭ Grabación 28 oct   52:10  Publicado  […]
```
- Los apartados vacíos se pintan con una sola línea gris y su «Agregar» (no un recuadro grande) para que una unidad vacía no ocupe
  una pantalla. El «Agregar» de la cabecera de la unidad se mantiene y crea en Recursos (lo que hacía hasta ahora).
- El menú «Agregar» de cada apartado ofrece los mismos tipos que hoy (archivo, vídeo, enlace o YouTube, foro, tarea); el apartado va
  implícito. En Clases síncronas, «Nueva clase» abre el diálogo de evento con la unidad fija.
- El menú de la fila (`PublicationMenu`) gana «Apartado › Recursos / Actividades / Evaluación / Proyecto / Clases» además de «Mover a
  (otra unidad)»; mover a otra unidad conserva el apartado.
- Arrastrar entre apartados de la misma unidad o de otra está permitido (grupo `items` de `SortableList`, un listado por apartado y
  unidad); «Subir/Bajar» mueve dentro del apartado.

### 6.2 Estado plegado
`useCollapsedSections` (por curso en `localStorage`) no cambia. `?unit={sectionId}` en la dirección revela y despliega esa unidad
(`useRevealSection`) y hace scroll a ella una vez.

### 6.3 Traducción de posiciones
La posición del servidor es densa por unidad. La lista de un apartado es la lista de la unidad filtrada por `block`. Mover un ítem
al índice `k` dentro del apartado `B` de la unidad `U` se traduce en el cliente a la posición de unidad: la del `k`-ésimo ítem de `B`
en `U` (o, si `k` es el final, la siguiente a la del último de `B`; con `B` vacío, el final de la unidad). `applyItemMove` (optimista)
recibe además el `block` y lo escribe en el ítem; el POST lleva `{sectionId, position, block}`. Así el orden del servidor sigue
siendo uno solo y la vista por apartados es estable: dos ítems del mismo apartado nunca se intercalan con otro apartado en pantalla
aunque sí en la posición plana.

### 6.4 Reglas que no cambian
Publicación de unidad e ítem, «publicar cuando esté listo», programar, borrar con confirmación, subidas con pausa/reanudar, cuotas,
transcribir, subtítulos, vista previa de vídeo, foco tras borrar o mover. Todo sigue en los mismos componentes (`SectionPanel`,
`ItemRow`, `AddMenu`, `PublicationMenu`), que reciben el apartado como dato.

## 7. Presupuesto de bundle (decisión explícita)
- `/tenant/courses/[id]`: la rejilla de unidades sustituye a `CourseHome` como contenido por defecto (chunk `next/dynamic`, cuenta);
  el muro deja de montarse por defecto pero sigue contando por `?tab=community`. Estimación ±2 KB sobre 320. **Si supera 321, la
  excepción sube a lo medido** y se anota en el ADR y en `check-bundle.mjs`, como en las entregas anteriores; antes de subirla, el
  constructor intenta dejar fuera del inicial lo que no se monta al cargar (menú «Apartado», diálogo de evento).
- `/tenant/courses/[id]/units/[sectionId]`: ruta nueva, 300 KB. Comparte chunks con la ficha (tarjetas, `JoinLink`).
- `/tenant/courses/[id]/learn`: +1 KB por los subtítulos de apartado.

## 8. Accesibilidad y copia
- Tarjetas de unidad y de apartado: una sola `<a>`/`<button>` por acción, `h2`/`h3` sin saltos (h1 ficha › h2 pestaña › h3 unidad;
  en la página de unidad h1 unidad › h2 apartado › h3 ítem), estado siempre en texto (`sr-only` cuando solo hay icono), color de
  apartado con contraste AA sobre el fondo teñido (tokens `status-*-soft` + `fg-primary`).
- Copia en español neutro: «Unidad», «Apartado», «Recursos de aprendizaje», «Actividades de aprendizaje autónomo», «Evaluación de la
  unidad», «Proyecto interdisciplinario», «Clases síncronas», «Unirse a la clase», «Se abre el {fecha}», «Avance del curso».
  Inglés: «Unit», «Learning resources», «Self-paced activities», «Unit assessment», «Interdisciplinary project», «Live classes».
- Las claves `material.section*` existentes cambian su texto a «unidad» sin renombrarse, salvo donde el constructor prefiera claves
  nuevas (`material.unit*`) y borrar las viejas: no se dejan claves huérfanas.

## 9. Pruebas
- Backend: `V40MigrationTest` (cabecera, relleno de `block`, CHECK, FK de `event.section_id`), `MaterialViews` (marcador bloqueado
  solo para `SCHEDULED` futuro; borrador nunca), `move` con `block`, `EventService` (unidad de otro curso → 422; evento de institución
  con unidad → 422), publicación de grabación en `LIVE`.
- Frontend (vitest): rejilla de unidades (estados, bloqueada sin enlace, por defecto la pestaña Unidades según persona), página de
  unidad (cinco tarjetas siempre, vacíos por rol, «Unirse» dentro de la ventana, grabaciones), editor por apartados (traducción de
  posiciones, «Apartado ›» en el menú, «Agregar» por apartado), índice del aula agrupado, diálogo de evento con «Unidad», axe en
  las tres pantallas.
- E2E (`material-flows.spec.ts`): crear unidad, agregar en dos apartados, publicar, verla como estudiante en la página de unidad.
- Revisión a ojo en `demo.localhost:3000` a 800 y 1440 px, estudiante y docente.

## 10. Lo que queda al constructor
- Nombres exactos de componentes y archivos (sugeridos: `units-grid.tsx`, `unit-card.tsx`, `units/[sectionId]/page.tsx`,
  `unit-view.tsx`, `block-card.tsx`, `block-list.tsx` en el editor, `lib/material/blocks.ts` con el orden, iconos, colores y la
  traducción de posiciones).
- Si `Materials.create` gana el parámetro `block` o si foro/tarea crean y mueven.
- Cómo se obtiene la «línea de contexto» de cada tarjeta de unidad sin una petición por unidad: con `material` + `progress` +
  `upcoming` del curso (una llamada cada uno, ya existentes), nunca N llamadas.
- Orden de entrega sugerido: (1) migración y API; (2) rejilla y página de unidad; (3) aula; (4) editor por apartados; (5) calendario
  y grabaciones; (6) ADR, memoria, `check-bundle.mjs`, backlog.

## 11. Decisiones tras la revisión del constructor (mis llamadas, para que el usuario las valide al leer)

1. **Traducción de posiciones (§6.3), sin desfase de uno.** Tanto la lista del apartado `B` como las posiciones de la unidad `U` se
   calculan **excluyendo el ítem que se mueve**, igual que hacen `SortableList.onMove`, `applyItemMove` y `MaterialService.moveItem`
   (quitan y luego insertan). «k es el final» se evalúa sobre esa lista sin el ítem. La prueba de §9 cubre el caso «mover hacia abajo
   dentro de la misma unidad con un ítem de otro apartado en medio».
2. **Número de unidad = posición del servidor + 1, en todas las pantallas y para todos los roles.** Si hay una unidad en borrador entre
   dos publicadas, el estudiante ve «Unidad 1» y «Unidad 3»: es honesto (hay una unidad que vendrá) y evita que docente y estudiante
   llamen «Unidad 2» a cosas distintas. La insignia del evento en el calendario muestra «Unidad n · {título}» con ese mismo número.
3. **`CourseHome` desaparece.** La rejilla de unidades es la portada; «Ver como estudiante» muestra la rejilla con la vista `student`
   (marcadores bloqueados incluidos) y `course-home.tsx` y su prueba se borran. La búsqueda por título y `LazyVideoSearch` pasan a un
   componente propio plegado bajo la rejilla («Buscar en el contenido»), que al desplegarse pinta el `OutlinePanel` filtrado como hoy.
   La resolución de `?item=&t=` para quien edita (salto al aula en vista previa, ADR-0053) sigue en `ContentTab` sin cambios.
4. **Ventana del calendario.** La rejilla y la página de unidad usan `useCalendarRange(hoy, hoy + 60 días, courseId)` con las mismas
   `from/to` que la pestaña Calendario en modo agenda (misma clave de caché: una sola petición por visita). No se usa `upcoming` para
   esto (tope de 10 de todo el curso). Una entrega o clase a más de 60 días no sale en la línea de contexto y la tarjeta cae a los
   conteos: aceptado y documentado. El apartado Clases síncronas del **editor** pide el rango desde hoy − 30 días (el mismo `PAST_DAYS`
   de la agenda) para listar la clase pasada junto a su grabación.
5. **Todas las altas aceptan `block`.** `CreateItem`, `CreateVideoUpload` (vídeos Bunny/S3/servicio) y las sobrecargas de la SPI
   `Materials.create(…, ItemKind, block)` que usan foro y tarea. Nada de «crear y luego mover»: evitaría la carrera con una subida de
   vídeo larga. `publishRecording` fija `LIVE`.
6. **Unidad del evento solo si quien mira la ve.** `EventView.section` va nulo cuando la unidad no está viva (borrador o programada a
   futuro) y quien pregunta no puede editar el curso; el calendario lo resuelve con una consulta de solo lectura a la SPI de
   `material` (`Materials.section(id)` → título, posición, `liveAt`), sin tocar JPA ajeno (`ModularityTest`). Así el estudiante nunca
   ve una insignia que enlace a un 404. Los eventos limitados a otra cohorte ya no llegan en `range`: la tarjeta de la unidad tampoco
   los muestra.
7. **Título por defecto «Unidad {n}» y sin duplicar.** `sectionDefaultTitle` pasa a «Unidad {n}». Cuando el título de una unidad coincide
   con el patrón «Unidad n» o «Sección n» (sin distinguir mayúsculas; cubre las secciones ya creadas en producción), la tarjeta, la
   lista lateral y la cabecera pintan solo «Unidad n» como título y omiten el overline, para no leer «UNIDAD 1 / Sección 1».

## 12. Registro
ADR nuevo «Curso por unidades y apartados» (enmienda a [[0070-ficha-del-curso-estilo-skool-comunidad-como-portada]] y
[[0054-editor-docente-compacto]]); actualizar [[estado-actual]], [[aprendizajes]] y [[backlog]] (no objetivos de §2).
