---
tipo: adr
estado: aceptada
fecha: 2026-10-16
tags: [decision, calendario, frontend, bundle]
---

# ADR-0075 — Calendario, fase 3A: vista de mes, recorte de portada y recorte de la ruta del curso

## Contexto
Las fases 1 y 2 ([[0072-calendario-de-eventos-fase-1]], [[0074-calendario-fase-2-eventos-que-se-repiten]]) dejaron una agenda en lista: lo que el usuario echó en falta al compararse con Skool fue la cuadrícula del mes. La spec de la fase 3 (`docs/superpowers/specs/2026-10-16-calendario-fase-3-diseno.md`, aprobada el 2026-10-16) la dividió en cuatro subproyectos (3A vista de mes y recorte de portada, 3B asistencia, 3C audiencia por cohorte, 3D suscripción `.ics`); este ADR recoge el **3A**, solo frontend y sin migración. El plan `docs/superpowers/plans/2026-10-16-calendario-fase-3a-vista-de-mes.md` lo dividió en 6 tareas (5 de código y esta de documentación), ejecutadas con subagentes en la rama `feat/calendario-fase-3` (commits `dadc6b97..b0e50865` más el de documentación; `git log --oneline 307749de..HEAD`). La rama **no está fusionada ni desplegada**, y la revisión final de toda la rama sigue pendiente.

El 3A llevaba una obligación previa: la ruta `/tenant/courses/[id]` terminó la fase 2 en 323 KB frente a una excepción de 325 ([[0074-calendario-fase-2-eventos-que-se-repiten]], «Consecuencias»), y 3B añade botones de asistencia a la tarjeta. Había que recortarla antes de sumar nada.

## Decisión
- **Recortar la ruta primero (T1).** `/tenant/courses/[id]` baja de **323 a 312 KB** (256 inicial + 57 diferidos) y su excepción en `frontend/scripts/check-bundle.mjs` de **325 a 315 KB**. Se consigue sin sacar nada de lo que se monta al cargar: el Markdown del foro del detalle de un evento en su propio chunk (`LazyForumMarkdown`, −2,7 KB), los cuatro diálogos de matrícula con `React.lazy` (−6,9 KB) y la preparación del MP4 con `import()` al elegir un vídeo (−1,9 KB). Tras las tareas 4 y 5 la ruta queda en **313 KB** (256 inicial + 57 diferidos): la vista de mes (T4) y el recortador (T5) son diferidos y no cuentan.
- **Vista de mes** en la pestaña Calendario del curso y en `/calendar`, tal como la fijó la spec: cuadrícula de 7 columnas que empieza en lunes con 5 o 6 filas y días fuera del mes atenuados; «‹», «›» y «Hoy»; título del mes en el idioma del usuario; hasta 3 entradas por día y «+N más»; el día de hoy marcado; en móvil, puntos en lugar de texto. Todos los días se calculan en la **zona del usuario**, como la agenda. Módulo `month.ts` (`monthOf`, `shiftMonth`, `monthGrid`, `gridRange`, `byDay`, `moveFocus`) y `MonthView`.
- **Una sola consulta por mes:** `gridRange` pide del lunes anterior al día 1 al domingo posterior al último día (≤ 42 días, dentro del máximo de 92 del backend) con el `GET /api/tenant/calendar?from&to` de siempre. Sin cambios de backend.
- **Conmutador Agenda / Mes** (`useCalendarView`): la elección viaja en la URL como `?vista=mes`, junto al `?evento=` existente; por defecto, Agenda.
- **Clic en un evento** abre el detalle existente (`?evento=ID`); **clic en un día** (o en «+N más») muestra debajo de la cuadrícula la lista de ese día con las mismas tarjetas de la agenda.
- **Accesibilidad:** `role="grid"` con cabeceras de día y nombre completo por celda («martes 3 de noviembre, 2 eventos»); foco itinerante (roving tabindex) con flechas, Inicio/Fin de semana, RePág/AvPág de mes e Intro para abrir el día. En una cuadrícula con foco itinerante, **los botones de las celdas sin el foco llevan `tabIndex={-1}`**, o Tab recorre cada celda (corregido en la ronda de revisión de T3, commit `8dd46522`).
- **Recorte de portada a 3:1 en el navegador (T5).** Al elegir la imagen, `CoverCropper` (arrastrar para encuadrar y zoom, también con teclado) recorta con proporción fija **3:1** y `lib/calendar/crop.ts` genera con un canvas una imagen de como mucho 1600 px de ancho, en WebP (JPEG si el navegador no lo codifica), que es la que se sube. La original no sale del navegador. Sin librería nueva y sin cambios de backend. Vive dentro del diálogo diferido, así que no cuenta en la ruta.
- **Corrección de la spec: de 16:9 a 3:1.** La spec aprobada decía 16:9 para el recorte; al planificar se comprobó la proporción con que se muestra la portada en el detalle y en la vista previa del diálogo, que es **3:1**. Un recorte a 16:9 se habría vuelto a recortar al mostrarse y el encuadre elegido no coincidiría con lo visto. La spec quedó corregida en el commit `dadc6b97`. Coste si es incorrecto: cambiar una constante de `crop.ts` y la proporción del recortador.

## Desviaciones y decisiones durante la ejecución
Cada una salió del escaneo previo o de una tarea concreta, con su coste si resulta incorrecta, y está en el registro de la ejecución (`.superpowers/sdd/2026-10-16-calendario-fase-3a-vista-de-mes/progress.md`):

| Tema | Plan o spec | Decidido | Motivo y coste si es incorrecto |
|---|---|---|---|
| Excepción si T1 no llegaba a 315 KB | El plan prohíbe subirla pero no dice qué hacer si no se alcanza | Ruling: quedaría en el valor medido redondeado hacia arriba (sin superar 325) y se anotaría en el backlog | El objetivo de la spec es dejar margen a 3B. Coste: menos margen para 3B. **No hizo falta:** T1 llegó a 312 KB y la excepción quedó en 315. |
| Pruebas de T3 y T4 descritas en prosa | El plan las describía con comentarios | Ruling: deben quedar con aserciones reales; una prueba con comentarios en vez de aserciones es Important en la revisión | Ninguno. |
| Enlace `?tab=calendar&evento=ID` frente a la REGLA del presupuesto (T1) | `React.lazy` solo para lo que no se monta al cargar | Ruling: el enlace que abre el detalle al cargar no viola la REGLA: ninguna vista por defecto lo monta, el diálogo es usable sin la descripción y el chunk de `ForumMarkdown` llega tras el `GET`. Se documentará con una línea en `check-bundle.mjs` en la ola final | Coste si es incorrecto: unos 2,7 KB de JS usable no contados. |
| Orden de tabulación de la cuadrícula (T3, ronda 1 de 5) | Foco itinerante en la celda | Los botones dentro de las celdas sin el foco itinerante pasan a `tabIndex={-1}` | Sin ello Tab recorría todas las celdas. Ninguno. |

Los menores que las revisiones dejaron aplazados están agrupados en [[backlog]] (sección «Calendario fase 3A»).

## Consecuencias
- **Solo frontend, sin migración ni variables:** el despliegue es solo de Workers (`docs/deploy.md` §28). Revertir es volver al Worker anterior: no hay esquema que deshacer.
- **Presupuesto de bundle:** `/tenant/courses/[id]` queda en **313 KB** frente a la excepción de **315 KB**: 2 KB de margen otra vez, y 3B (botones de asistencia en la tarjeta) lo gastará. La REGLA que guía los recortes está en [[aprendizajes]]: `React.lazy` es legítimo solo para lo que se monta tras una acción del usuario o un enlace profundo no predeterminado (`?evento=`, `?vista=mes`); aquí se llegó a 312 KB difiriendo diálogos, no paneles montados.
- **Recargar vuelve al mes actual:** el mes visible no va en la URL (solo `?vista=mes`); es una elección de la spec y queda en el backlog por si se quiere.
- **CSP:** el recorte usa URL `data:` (sin `blob:` en `img-src`) y un `File` local no contamina el canvas; ver [[aprendizajes]].
- **Pruebas por tarea, todas en verde:** `month.test.ts` 6, `month-view.test.tsx` 20; vitest de las carpetas de calendario 131 tras la T4 y 169 (`lib/calendar` más el calendario del curso) tras la T5; `tsc` y lint limpios y `npm run build` con «✔ Presupuesto OK». **Pendiente:** la revisión final de toda la rama, su ola de correcciones (incluida la línea de `check-bundle.mjs` sobre `?evento=`, que además debe actualizar su comentario a 313 KB), la fusión y el despliegue (con el humo de `docs/deploy.md` §28.3).
- Estado en [[estado-actual]]; pendientes en [[backlog]]; aprendizajes en [[aprendizajes]]. Siguientes subproyectos de la fase 3: 3B asistencia (V34), 3C cohorte (V35), 3D feed `.ics` (V36).
