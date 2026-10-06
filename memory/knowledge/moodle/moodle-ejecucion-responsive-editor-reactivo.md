---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, ejecucion, ux, responsive, editor-reactivo]
---

# Responsive/móvil y editor reactivo de curso (Moodle 5.0.11)

> [!info] Alcance
> Dos partes medidas con Chromium real sobre la instancia viva ([[moodle-laboratorio-ejecucion-real]]): (A) **responsive** a 375×812 (móvil táctil, DPR 2) y 768×1024 (tablet) en 6 páginas, con capturas de cada estado de *drawer*; (B) **tiempos de interacción** del editor de curso (modo edición, selector de actividades, mover/ocultar actividad) con el *round trip* de `core_courseformat_update_course` y el tamaño del *diff* de estado. Marco de la UI en [[moodle-ux-temas-navegacion]] y de actividades en [[moodle-actividades-contrato-core]]; rendimiento global en [[moodle-ejecucion-frontend-rendimiento-navegador]] y accesibilidad en [[moodle-ejecucion-accesibilidad-wcag]].
> Scripts: `memory/attachments/moodle-lab/ux/responsive.js`, `interact.js`, `restore.js` (restaura el curso tras mover/sangrar); datos `responsive.json`, `interact.json`, `interact.log`. Capturas en `memory/attachments/moodle-ui/` (`104`-`109`).

# Parte A. Responsive

## A.1 Capturas

| Archivo | Contenido |
|---|---|
| `107-movil-375-{dashboard,curso-alumno,quiz,foro,curso-docente-edicion,calificador}.jpg` | 6 páginas a 375×812 |
| `108-tablet-768-{…}.jpg` | las mismas a 768×1024 |
| `109-movil-375-{dashboard,curso-alumno,quiz}-{menu-principal,indice,bloques,usuario}.jpg` | estados con cada *drawer*/menú abierto |
| `104-docente-edicion-activada.jpg`, `105-docente-selector-actividades.jpg`, `106-docente-mover-actividad.jpg` | editor en escritorio |

## A.2 Qué cambia al estrechar la pantalla (observado)

| Elemento | Escritorio (1366) | Tablet (768) | Móvil (375) |
|---|---|---|---|
| Navegación **primaria** (Home, Dashboard, My courses) | barra superior en línea | barra superior en línea ("demo · Home · Dashboard · My courses") | **hamburguesa** ("Side panel") → *drawer* izquierdo `theme_boost-drawers-primary` con 3 enlaces y botón ×; con fondo oscuro (*backdrop*) |
| Navegación **secundaria** del curso (Course, Participants, Grades, Activities, Competencies) | pestañas | pestañas completas | pestañas colapsadas a **"Course \| More ▾"** (menú desplegable) |
| **Índice del curso** | *drawer* izquierdo fijado | *drawer* cerrado + pestaña circular en el borde izquierdo | igual: botón flotante circular (≡) en el borde; abre un *drawer* de ~76 % del ancho |
| **Bloques** | *drawer* derecho | pestaña circular en borde derecho | pestaña "‹" en el borde derecho (aria-label "Open block drawer") |
| Notificaciones / mensajes / menú de usuario | iconos + avatar con nombre | iconos + avatar | iconos + avatar (sin nombre); aparece el **interruptor "Edit mode"** a la derecha |
| Quiz | panel de navegación en bloque lateral | en *drawer* de bloques | **el panel de navegación de preguntas queda oculto en el *drawer* derecho**; botones "Back"/"Next page" grandes |
| Calificador | tabla con scroll interno | tabla desborda (1 194 px) | tabla desborda (1 041 px): **la página entera** desplaza en horizontal |
| Edición de curso | icono lápiz, ⋮ y botones "+" visibles | igual | igual (lápiz y ⋮ por sección/actividad), "Bulk actions" junto al título |

Métricas medidas (controles visibles; "< 44 px" = área táctil menor que la recomendada por WCAG 2.5.5/Apple/Material):

| Página | 375×812: desborde | controles visibles | < 44 px | < 24 px | tipografía mín. (px) | 768×1024: desborde | < 44 px | < 24 px |
|---|---|---:|---:|---:|---:|---|---:|---:|
| Dashboard alumno | no | 25 | 22 | 12 | 15 | no | 18 | 6 |
| Curso (alumno) | no | 25 | 22 | 13 | 11.25 | no | 16 | 7 |
| Quiz: intento | sí (379 px) | 20 | 19 | 11 | 12 | no | 13 | 4 |
| Foro | no | 26 | 23 | 12 | 15 | no | 24 | 11 |
| Curso docente (edición) | no | 57 | 53 | 22 | 11.25 | no | 37 | 15 |
| Calificador | sí (1041 px) | 99 | 95 | 30 | 14 | sí (1194 px) | 88 | 22 |

## A.3 Problemas de usabilidad detectados

1. **Áreas táctiles pequeñas**: en móvil **19-24 de 20-27 controles** (más del 85 %) miden < 44 px, y en el editor 53 de 57; ~11-22 miden < 24 px (incumplen incluso 2.5.8). Son iconos ⋮, lápiz, ">" del índice y enlaces de texto en línea.
2. **Calificador no responsive**: 95 de 99 controles pequeños, tabla de 1 041 px dentro de una página que desborda; no existe una vista "tarjeta por alumno" ni columnas fijas visibles (sólo la primera columna).
3. **Descubribilidad de los *drawers***: el índice del curso y los bloques sólo se revelan con una pestaña flotante sin etiqueta visible (botón con icono); en el quiz el **navegador de preguntas queda enterrado** en un *drawer* que el alumno no ve (relevante si hay límite de tiempo).
4. **Cierre de *drawers***: `Esc` **no** los cerró con el foco en el botón de apertura (los tres, en las 3 páginas); hay botón × (ver [[moodle-ejecucion-accesibilidad-wcag]], F12).
5. **Texto cortado en el calendario del dashboard**: el enlace del mes anterior se parte como "Septembe/r" a 375 px (observado en la captura `107-movil-375-dashboard.jpg`).
6. **Tipografía mínima de 11,25 px** en metadatos de curso y 12 px en el quiz (el cuerpo es 15 px): legible pero por debajo de 12 px recomendados.
7. **Desbordes menores**: quiz +4 px a 375 px (379 px); preferencias +4 px a 200 % de zoom.
8. **Mismo HTML, mismo peso**: el móvil recibe exactamente el mismo *bundle* de 1,3 MB (ver [[moodle-ejecucion-frontend-rendimiento-navegador]]); no hay variante ligera.
9. **Arrastrar y soltar** en el editor depende del ratón (`dndcmitem.js`); en táctil la alternativa es el menú "Move" (modal). No se probó el DnD táctil real.

Lo que funciona bien: el *layout* es de una sola columna fluida, sin zoom forzado (`<meta name="viewport" content="width=device-width, initial-scale=1.0">`), las tarjetas de sección y actividad se leen bien, el menú secundario se colapsa limpiamente y los botones primarios ("Next page", "New event") son grandes.

# Parte B. Editor reactivo: tiempos de interacción

## B.1 Cómo funciona (leído en código)

- El curso en modo edición usa un **estado reactivo en el cliente** (`lib/amd/src/local/reactive/reactive.js`, `statemanager.js`; `course/format/amd/src/local/courseeditor/courseeditor.js`, `mutations.js`). Al cargar, `core_courseformat_get_state` trae el estado completo (curso, secciones, cms) como JSON.
- Cada acción (ocultar, mover, duplicar…) llama a **`core_courseformat_update_course`** con `{action, courseid, ids, targetsectionid, targetcmid}`; el servidor ejecuta `core_courseformat\stateactions::<action>` (p. ej. `cm_move`, `cm_hide`, `cm_moveright`) y devuelve **sólo las actualizaciones** como lista `[{name, action: put|create|delete|override, fields}]` (`course/format/classes/stateupdates.php`). El *StateManager* las fusiona y los componentes reaccionan por *watchers* (el DOM se actualiza **después** de la respuesta: no hay actualización optimista).

## B.2 Resultados (observado, escritorio sin limitación, curso 2: 6 actividades, 2 secciones)

| Interacción | Tiempo medido | Peticiones | Detalle |
|---|---:|---|---|
| Clic en **Edit mode** (activar) | mediana **1 302 ms** (1 294-1 350) | `core_change_editmode` (`setmode:true`) + **recarga completa** de la página + `core_courseformat_get_state` + `core_courseformat_file_handlers` | no es reactivo: se recarga el documento |
| Clic en **Edit mode** (desactivar) | mediana **1 195 ms** (1 189-1 203) | `core_change_editmode` + recarga | |
| Edit mode con **4G + CPU ×4** | activar **1 965 ms**, desactivar **1 580 ms** | igual | |
| Abrir el **selector de actividades** ("Insert content" → "Activity or resource") | **556 ms** la primera vez; 417-440 ms después | 1.ª vez: `core_course_get_activity_chooser_footer` + `core_course_get_course_content_items`; luego 0 (caché cliente) | incluye dos clics y render del modal; 4G+CPU×4: 945 ms / 691 ms |
| **Ocultar** actividad (`cm_hide`) | mediana 342-359 ms hasta ver el estado | `core_courseformat_update_course` | espera de servidor **30-38 ms**, descarga 1-3 ms, petición 115 B |
| **Mostrar** actividad (`cm_show`) | 47-57 ms | ídem | respuesta 542 B; la asimetría ocultar/mostrar (~300 ms) no se pudo atribuir (probable transición/reconstrucción de la vista) |
| **Sangrar** (`cm_moveright`) | 65 ms | ídem | respuesta 532 B |
| **Mover** (menú ⋮ → Move → destino) | abrir modal **576-1 091 ms**; clic → modal cerrado 55-283 ms | `cm_move` (petición 137-154 B) | espera de servidor **16-34 ms**; respuesta **1 510-1 518 B** (mover tras otra actividad) o **2 022 B** (mover al inicio de sección; esta variante sólo se midió en una ejecución previa cuya salida no se conservó en `interact.json`) |
| `core_courseformat_get_state` (estado completo) | 24 ms | 1 | **3 943 B** sin comprimir (sin `Content-Encoding`) |

Tamaño del *diff* (observado): una actualización de **un cm** = 1 `put` de **19 campos** (id, anchor, name, visible, stealth, sectionid, sectionnumber, uservisible, hascmrestrictions, modname, indent, groupmode, module, plugin, hasdelegatedsection, accessvisible, url, istrackeduser, allowstealth) ≈ **530 B**. El `cm_move` devuelve **dos `put` idénticos del mismo cm y uno de la sección** (con su `sequence`): ~1,5 KB, es decir ≈ **38 %** del estado completo en un curso de 6 actividades. Extrapolación (estimación, no medida): ~45 B de JSON por campo → un curso de 100 actividades tendría ~45-50 KB de estado y un movimiento seguiría costando ~1,5-2 KB; el servidor tarda ~16-34 ms por acción (consulta de `modinfo` en caché + escritura de `sequence`).

Llamadas AJAX vistas en toda la sesión de edición: `core_courseformat_update_course` (10-14), `core_courseformat_get_state` (6, una por recarga), `core_change_editmode` (6), `core_message_get_unsent_message` (11), `core_get_fragment` (9: formularios/diálogos), `core_course_get_*chooser*` (2), `core_courseformat_file_handlers` (1, para la subida por arrastre), `media_videojs_get_language` (1).

> [!warning] Defecto reproducible en el selector de actividades
> Pulsar `Esc` **inmediatamente** (< ~300 ms) después de abrir el selector provocó un diálogo YUI "TypeError: Cannot read properties of undefined (reading 'keyboard')" que **bloquea la página** (la capa `moodle-dialogue-exception` intercepta todos los clics). Con 700-800 ms de espera, o cerrando con el botón ×, no ocurre. Observado en 2 de 2 ejecuciones con `Esc` rápido; probablemente carrera con la inicialización del modal de Bootstrap.

## B.3 Interpretación

- El **modo edición cuesta ~1,2 s** (recarga completa) y no es instantáneo; la parte reactiva (mover/ocultar/sangrar) es **muy rápida** (50-350 ms de extremo a extremo, 16-38 ms de servidor, < 2 KB de red): es el mejor patrón de Moodle para copiar.
- Lo caro es la **primera apertura de diálogos** (selector 556 ms; modal Move 0,6-1,1 s) y el **tamaño constante de overhead por llamada** (cabeceras de sesión/cookies, `sesskey` en URL).
- Falta de **actualización optimista**: el usuario espera el viaje completo (en 4G con RTT 85 ms sumaría ≥ 170 ms + servidor).
- No se pudo medir con 4G + CPU ×4 las acciones de ocultar/mover (el script falló por tiempos de espera bajo limitación); sólo el modo edición y el selector.

## Lecciones para la nueva plataforma

- **Reproducir el patrón "acción → diff de estado"** del editor: `POST /api/courses/{id}/actions` con `{type: "cm.move", ids, targetSectionId, beforeCmId}` y respuesta con **sólo las entidades modificadas** (`[{entity, id, op, fields}]`), versionada con un `stateVersion`/ETag para detectar estado obsoleto. Spring Boot: un único `@Transactional` por acción + salida de eventos; el coste de servidor medido en Moodle (16-38 ms) es el objetivo.
- **Corregir sus defectos**: eliminar los `put` duplicados del diff, devolver el diff **mínimo** (campos que cambian, no los 19 del cm) y aplicar **actualización optimista** en Next.js (TanStack Query `onMutate` + *rollback*) para que mover/ocultar se vean en < 50 ms incluso en 4G.
- **Modo edición sin recarga**: alternar el estado en el cliente (`editMode` en la sesión/cookie) y renderizar los controles bajo demanda; en Moodle son 1,2 s de recarga.
- **Diálogos pesados precargados o cacheados** (selector de actividades: prefetch de `content-items` al enfocar el botón; Moodle lo cachea tras la 1.ª vez pero la 1.ª cuesta 556 ms y 2 llamadas).
- **Móvil como requisito de primera clase**: diseño por contenedor (CSS container queries), áreas táctiles ≥ 44 px (≥ 24 px mínimo duro), calificador con vista de tarjetas por alumno y columnas fijas, navegador del quiz visible en la barra inferior, y **ruta de edición alternativa por menú** (como "Move") además de arrastrar/soltar táctil. Probar 375 y 768 px en CI con capturas.
- **Un único estado reactivo con control de concurrencia**: dos docentes editando el mismo curso (Moodle devuelve el diff sin comprobar la versión del cliente; riesgo de pisarse) → `If-Match`/versión de sección y fusión de conflictos.
- Cerrar *drawers* y modales con `Esc` desde cualquier foco y **devolver el foco al disparador** (F10/F12 de la nota de accesibilidad); inicializar el modal antes de aceptar eventos de teclado (evitar la carrera del `keyboard`).

## Rutas clave en el código

- `course/format/amd/src/local/courseeditor/courseeditor.js` (`dispatch`, carga del estado), `mutations.js` (acciones `cmHide`, `cmMove`, `cmMoveRight`, `sectionMove`…), `dndcmitem.js`, `dndsection.js` (arrastrar/soltar), `course/format/amd/src/local/content/actions.js` (delegación de eventos `data-action`).
- `lib/amd/src/local/reactive/reactive.js`, `statemanager.js`, `basecomponent.js`, `dragdrop.js`.
- `course/format/classes/external/update_course.php` (`core_courseformat_update_course`), `get_state.php`, `file_handlers.php`; `course/format/classes/stateactions.php` (`cm_move` línea ~53, `cm_hide` ~437, `cm_moveright` ~635), `course/format/classes/stateupdates.php` (lista de `put/create/delete/override`).
- `course/amd/src/activitychooser.js` y `course/templates/local/activitychooser/` (selector), `lib/amd/src/modal.js` (carrera del `keyboard`), `theme/boost/amd/src/drawers.js` (*drawers* móviles), `lib/ajax/service.php` (transporte).
- `theme/boost/scss/moodle/` (puntos de ruptura y *drawers*), `theme/boost/templates/drawers.mustache` (estructura de los tres *drawers*).
- `grade/report/grader/` (tabla ancha sin versión móvil), `mod/quiz/templates/` (panel de navegación en bloque).
