---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, ejecucion, ux, accesibilidad]
---

# Accesibilidad (WCAG 2.1 AA) medida en Moodle 5.0.11

> [!info] Alcance y método
> Auditoría **automática con axe-core 4.14.0** (instalado desde npm: el registro sí estaba accesible; Moodle trae además `lib/behat/axe/axe.min.js` v4.10.2 sólo para Behat) más comprobaciones propias con Playwright/Chromium: árbol de accesibilidad (`ariaSnapshot`), puntos de referencia (*landmarks*), orden de encabezados, etiquetas, `alt`, nombres accesibles, contraste calculado con `getComputedStyle`, foco visible, zoom 200 %, reflow a 320 px y navegación **sólo con teclado**. 12 páginas con los roles alumno, docente y administrador. Marco: [[moodle-ux-temas-navegacion]], [[moodle-frontend-i18n-privacidad]]; rendimiento en [[moodle-ejecucion-frontend-rendimiento-navegador]]; móvil en [[moodle-ejecucion-responsive-editor-reactivo]].
> Scripts y datos: `memory/attachments/moodle-lab/ux/a11y.js`, `a11y-keyboard.js`, `a11y-keyboard2.js`, `kb3.js`, `a11y-results.json`, `a11y-keyboard*.json`, `a11y-tree-dashboard.txt`.

> [!warning] Límites
> axe detecta ~30-40 % de los problemas WCAG. Los criterios de juicio humano (1.4.1 uso del color, 1.4.11 contraste de no texto, 1.4.12 espaciado de texto, 1.4.13 contenido al pasar el cursor, 2.4.11 foco no oculto, lectores de pantalla reales) **no se evaluaron** o se evaluaron sólo de forma parcial (ver §6).

## 1. Resultado por página (observado)

Reglas: `wcag2a, wcag2aa, wcag21a, wcag21aa, wcag22aa` (violaciones) y `best-practice` aparte. "Revisar" = `incomplete` de axe (no concluyente).

| Página | Violaciones axe (WCAG 2.0/2.1/2.2 A-AA) | Mejores prácticas | "Revisar" (incomplete) | h1 / saltos | Contraste manual (muestra, mín.) | Zoom 200 % | Reflow 320 px |
|---|---|---|---|---|---|---|---|
| Login | 0 | — | — | 1 / 0 | 14 textos, 0 fallos, mín. 5.36 | OK | OK |
| Dashboard alumno | `label-content-name-mismatch` ×3 (serious) | — | `aria-valid-attr-value` ×4; `color-contrast` ×3 | 1 / 0 | 34 textos, 0 fallos, mín. 4.83 | OK | OK |
| Curso (alumno) | `label-content-name-mismatch` ×1 (serious) | `landmark-unique` | `aria-valid-attr-value` ×2 | 1 / 0 | 19 textos, 0 fallos, mín. 5.36 | OK | OK |
| Quiz: intento | `label-content-name-mismatch` ×2 (serious) | `heading-order` | `aria-valid-attr-value` ×2 | 1 / 1 | 24 textos, 0 fallos, mín. 5.36 | desborda (687 px) | desborda (324 px) |
| Foro | `label-content-name-mismatch` ×2 (serious) | `region` | `aria-valid-attr-value` ×4 | 1 / 0 | 26 textos, 0 fallos, mín. 4.58 | OK | OK |
| Tarea (alumno) | `label-content-name-mismatch` ×1 (serious) | `heading-order`; `region` | `aria-valid-attr-value` ×2 | 1 / 1 | 24 textos, 0 fallos, mín. 5.36 | OK | OK |
| Curso docente en edición | `label-content-name-mismatch` ×1 (serious) | `landmark-unique` | `aria-valid-attr-value` ×11; `target-size` ×6 | 1 / 0 | 22 textos, 0 fallos, mín. 5.36 | OK | OK |
| Calificador | `label-content-name-mismatch` ×1 (serious) | `landmark-unique` | `aria-valid-attr-value` ×6; `color-contrast` ×1; `target-size` ×6 | 1 / 0 | 23 textos, 0 fallos, mín. 5.36 | desborda (1041 px) | desborda (1041 px) |
| Participantes | `label-content-name-mismatch` ×1 (serious); `target-size` ×2 (serious) | `landmark-unique` | `aria-valid-attr-value` ×4; `color-contrast` ×2; `target-size` ×6 | 1 / 0 | 30 textos, 0 fallos, mín. 5.27 | OK | OK |
| Admin: plugins | `label-content-name-mismatch` ×1 (serious) | `landmark-unique` | `aria-valid-attr-value` ×2; `th-has-data-cells` ×1 | 1 / 0 | 29 textos, 0 fallos, mín. 5.36 | OK | OK |
| Admin: ajustes tema | `label-content-name-mismatch` ×1 (serious) | `landmark-unique` | `aria-valid-attr-value` ×2 | 1 / 0 | 18 textos, 0 fallos, mín. 5.36 | OK | OK |
| Preferencias de usuario | `label-content-name-mismatch` ×1 (serious) | — | `aria-valid-attr-value` ×2 | 1 / 0 | 19 textos, 0 fallos, mín. 5.36 | desborda (687 px) | OK |

Resumen: **0 violaciones críticas**, 0 en login, y sólo dos reglas fallan de verdad en 11 páginas: `label-content-name-mismatch` y `target-size`. Ninguna página tiene controles sin etiqueta (`label`), imágenes sin `alt` (411 iconos de la página de plugins llevan `alt=""` decorativo), `lang` ausente ni títulos vacíos.

## 2. Fallos concretos, con severidad y criterio WCAG

| # | Fallo (observado) | Dónde | Severidad | Criterio |
|---|---|---|---|---|
| F1 | El **menú de usuario** `<a role="button" id="user-menu-toggle" aria-label="User menu">` muestra el nombre/iniciales ("LE") pero su nombre accesible es "User menu": el texto visible no está incluido en el nombre | **todas** las páginas autenticadas | Media-alta (afecta a control por voz) | **2.5.3 Label in Name (A)** |
| F2 | Botones de la línea de tiempo: texto visible "Next 7 days"/"Sort by dates", `aria-label="Filter timeline by date"`/`"Sort timeline items"` | Dashboard | Media | 2.5.3 (A) |
| F3 | Enlace de ordenación de columna del foro y el icono "Flagged" del quiz con `aria-label` que no contiene el texto visible | Foro, quiz | Baja-media | 2.5.3 (A) |
| F4 | Paginadores alfabéticos del filtro de iniciales ("I") con área táctil < 24×24 px | Participantes (axe: 2 nodos; "revisar": 6 más en curso docente y calificador: flechas del índice del curso) | Media (2.2) | **2.5.8 Target Size (Minimum) (AA, WCAG 2.2)**; no exigido en 2.1 |
| F5 | Menús desplegables con `aria-haspopup` + `aria-controls` hacia contenedores creados al abrir (`popover-region-container-*`, `user-action-menu`, `menudayfilter`, `menusortby`) | Todas | Baja (falso positivo probable; axe: "no se puede determinar") | 4.1.2 (A) |
| F6 | `<a href="#" role="button">` (enlace usado como botón) para el menú de usuario y las acciones ⋮ del curso | Todas | Baja (el rol está, pero el teclado Espacio no activa un `a` con rol button sin JS adicional) | 4.1.2, 2.1.1 |
| F7 | **Salto de encabezados** h1→h3 en el intento de quiz y en la vista de tarea | Quiz, tarea | Baja | 1.3.1/2.4.6 (best practice; AA discutible) |
| F8 | `nav` repetidos **sin etiqueta única** (navegación secundaria, índice, paginación) y contenido fuera de *landmarks* (`region`) | Curso, calificador, participantes, admin, foro, tarea | Baja | 1.3.1, 2.4.1 (best practice) |
| F9 | **Reflow 320 px**: el calificador desborda a **1 041 px** de scroll horizontal de página (la tabla bidimensional está exenta por 1.4.10, pero toda la página, no sólo la tabla, desplaza); quiz +4 px (324); preferencias +4 px a 200 % | Calificador, quiz, preferencias | Media (calificador, exento parcialmente) / baja | **1.4.10 Reflow (AA)** |
| F10 | **Foco perdido al cerrar modales**: tras `Esc` en el selector de actividades y en el modal "Move" el foco queda en `<body>` y no vuelve al botón que lo abrió (sí vuelve en el menú de usuario, menú ⋮ y *drawer* de mensajes) | Curso en edición | Media | 2.4.3 Focus Order (A) |
| F11 | **Skip link no siempre primero**: presente en todas las páginas, primer `Tab` en login/dashboard/curso; en foro, tarea y página (con índice del curso) el primer `Tab` cae en "Open course index" y el destino `#maincontent` precede a la navegación secundaria/breadcrumb, de modo que tras activar el salto el siguiente `Tab` va a "Course" (menú secundario) y no al contenido | Foro, tarea, página, curso | Baja | 2.4.1 Bypass Blocks (A): se cumple, con eficacia reducida |
| F12 | Los *drawers* móviles (menú principal, índice, bloques) **no se cierran con `Esc`** si el foco está en el botón que los abrió (sí hay botón ×) | Móvil 375 px | Baja | 2.1.1 / buenas prácticas ARIA |
| F13 | Sin **modo oscuro** (`prefers-color-scheme`: 0 reglas en 1 MB de CSS) ni `forced-colors` (0 reglas) | Todo | Informativo (no exigido por AA) | 1.4.x (cobertura) |

> [!note] Elementos "sin nombre" según mi heurística
> Mi comprobación propia contó 20 enlaces/botones sin texto en Participantes y 2 en el foro, pero **axe no los marca** (`button-name`, `link-name` = 0 violaciones): se nombran por `aria-labelledby`/`title`. Se trata como falso positivo de la heurística, no como hallazgo.

## 3. Estructura semántica (observado)

| Aspecto | Resultado |
|---|---|
| Idioma | `<html lang="en">` en todas |
| `h1` | exactamente 1 por página; secuencia normal 1-2-3-3-4 (dashboard) |
| *Landmarks* | `main`, `header`, `nav[aria-label="Site navigation"]`, `nav[aria-label="Breadcrumb"]`, `search`, regiones con `aria-labelledby`; el pie vive en un *popover* "Show footer" (sin `contentinfo` visible) |
| Skip link | `<a href="#maincontent">Skip to main content</a>`, visible al enfocar |
| Formularios | 0 controles sin etiqueta en 12 páginas; login con `autocomplete="username"` y `"current-password"` (1.3.5) |
| Imágenes | 0 sin atributo `alt` |
| `tabindex` positivo | 0 |
| Regiones vivas | `status/polite` (contenedor de notificaciones), `log` y `tabpanel aria-live=polite` (mensajería), `role=alert` en el quiz (aviso de guardado/tiempo) |
| Roles ARIA más usados | `menuitem`, `button`, `tabpanel`, `tab`, `dialog`, `option` (selector de disponibilidad) |
| Árbol de accesibilidad | `a11y-tree-dashboard.txt` (117 líneas) para el dashboard del alumno |

## 4. Contraste (calculado) y preferencias

- Muestra de **14-32 textos por página** (enlaces, botones, `text-muted`, encabezados, `th`, `badge`, `placeholder`, pie): **0 fallos**; mínimo 4,58:1 (foro) y habitual 5,36:1 (azul de enlace `#0f6cbf` sobre blanco). axe sólo deja "por revisar" 3 nodos (selector de calendario con imagen de fondo y las flechas ◄ ► `aria-hidden`).
- CSS (1 MB): `prefers-reduced-motion` **56** reglas, `:focus-visible` **44**, `prefers-color-scheme` **0**, `forced-colors` **0**. Con `colorScheme: dark` el `body` sigue `rgb(255,255,255)`: **no existe modo oscuro** en Boost 5.0.
- `user/preferences.php` ofrece sólo idioma, foros, editor, calendario y notificaciones; **no hay preferencias de accesibilidad** (tamaño de fuente, contraste, movimiento) por usuario.

## 5. Teclado (observado, `a11y-keyboard*.js`)

| Flujo | Resultado |
|---|---|
| Foco visible | **140 paradas de tabulación muestreadas, 0 sin contorno o sombra** (2.4.7 OK) |
| Dashboard | 23 paradas hasta cerrar el ciclo; **9 Tab hasta el contenido principal sin skip link** (1 Tab + Enter con él); `Skip Timeline` es el primer enlace dentro de `main` |
| Menú de usuario | `Enter` abre y mueve el foco al primer elemento; `↓` avanza; `Esc` cierra y **devuelve el foco** al botón (patrón ARIA APG correcto) |
| *Drawer* de mensajes | `Enter` en el botón → foco a "Close"; `Esc` cierra y devuelve el foco |
| Curso docente (edición) | 20 Tab hasta el primer menú ⋮ de actividad; `Enter` abre, `↓` recorre "Edit settings, Move, Move right…", `Esc` devuelve el foco al ⋮. La opción **Move es alcanzable por teclado** y abre un modal con el foco dentro; el árbol de destino responde a clic, pero con flechas sólo se movió el foco a un contenedor (no se pudo confirmar mover **sólo con teclado**). 25 Tab hasta "Insert content in section"; `Enter` abre menú (Activity or resource, Subsection); `Enter` en el primero abre el selector (`role="dialog"`, `aria-modal="true"`), con **foco atrapado** (0 de 30 Tab escapan) |
| **Quiz** | **Se puede responder y enviar íntegramente con teclado**: 3 Tab al botón "Continue/Start", 5 Tab al primer radio, `Espacio` marca la opción, 27 Tab hasta "Finish attempt…" (incluye el panel de navegación de 16 preguntas), `Enter` abre el resumen, 18 Tab hasta "Submit all and finish", `Enter` abre el modal (el foco inicial queda en el contenedor del diálogo, no en un botón), 3 Tab hasta confirmar → página de revisión "Finished". El cuestionario de prueba muestra 1 pregunta por página (16 páginas) |

## 6. Comparación con WCAG 2.1 AA (criterio por criterio, cuando aplica)

| Criterio | Estado | Evidencia |
|---|---|---|
| 1.1.1 Contenido no textual | Cumple (muestra) | 0 `<img>` sin `alt` |
| 1.3.1 Información y relaciones | Cumple con matices | landmarks, `th`, etiquetas; saltos h1→h3 (F7), `nav` sin etiqueta única (F8) |
| 1.3.4 Orientación / 1.3.5 Propósito de entrada | Cumple (no se bloquea la orientación; `autocomplete` en login) | HTML del login |
| 1.4.1 Uso del color | No evaluado | — |
| 1.4.3 Contraste mínimo | Cumple en la muestra | 0 fallos, mín. 4,58:1 |
| 1.4.4 Cambio de tamaño | Cumple (200 % = 683 px de ancho) salvo calificador | F9 |
| 1.4.5 Imágenes de texto | No evaluado | — |
| 1.4.10 Reflow (320 px) | **Falla parcial** | calificador 1 041 px; quiz +4 px (F9) |
| 1.4.11, 1.4.12, 1.4.13 | No evaluados | — |
| 2.1.1 Teclado | Cumple en los flujos probados (quiz completo, menús, selector); mover por teclado no confirmado | §5 |
| 2.1.2 Sin trampas de teclado | Cumple (los modales se cierran con `Esc`) | §5 |
| 2.4.1 Evitar bloques | Cumple con eficacia reducida | F11 |
| 2.4.2 Título de página | Cumple | `<title>` en todas |
| 2.4.3 Orden del foco | **Falla puntual** | F10 |
| 2.4.6 Encabezados y etiquetas | Cumple con saltos puntuales | F7 |
| 2.4.7 Foco visible | **Cumple** | 140/140 |
| 2.5.3 Etiqueta en el nombre | **Falla** (A) | F1-F3, en todas las páginas |
| 3.1.1 Idioma de la página | Cumple | `lang="en"` |
| 3.3.2 Etiquetas o instrucciones | Cumple | 0 controles sin etiqueta |
| 4.1.2 Nombre, función, valor | Cumple con "por revisar" | F5, F6 |
| 4.1.3 Mensajes de estado | Cumple (regiones `polite`, `role=alert`) | §3 |
| 2.5.8 Tamaño mínimo (WCAG 2.2 AA) | Falla en paginadores | F4 |

Conclusión: **Moodle 5.0 tiene una base de accesibilidad sólida** (semántica de servidor, skip link, foco visible, teclado funcional en el quiz) y fallos acotados y repetitivos (principalmente 2.5.3 en el menú de usuario y la gestión del foco al cerrar modales). Eso fija una barra alta: la nueva plataforma debe **partir** de este nivel, no mejorarlo marginalmente.

## Lecciones para la nueva plataforma

- Adoptar **WCAG 2.2 AA** como requisito de aceptación y automatizarlo: `@axe-core/playwright` en CI sobre las rutas clave (login, dashboard, curso, quiz, calificador) con **0 violaciones serious/critical** como puerta; el coste real fue de ~2 min para 12 páginas.
- Componentes UI accesibles de serie (Radix UI / React Aria / shadcn): menús, diálogos, *drawers* y selectores con **gestión del foco** (devolver el foco al disparador, `aria-modal`, atrapar foco, `Esc`) para evitar F10/F12. Evitar `<a href="#" role="button">`: usar `<button>`.
- Regla de **Label in Name** en el diseño de componentes: si un botón muestra texto visible, su `aria-label` debe contenerlo (F1-F3); no sobrescribir con etiquetas distintas.
- Tamaño táctil ≥ 24 px (2.5.8) y recomendado 44 px: Moodle tiene 22 de 25 controles interactivos < 44 px en móvil (ver [[moodle-ejecucion-responsive-editor-reactivo]]).
- Un solo `h1`, jerarquía sin saltos y *landmarks* únicos con `aria-label` (migas, navegación secundaria, paginación); colocar el skip link **antes** de cualquier drawer y apuntar a `<main id="main-content" tabindex="-1">`.
- Quiz y evaluación: conservar lo que Moodle hace bien (radios nativos con `Espacio`/flechas, resumen previo al envío, confirmación en modal con foco) y **añadir** `aria-live` para guardado automático y tiempo restante, y foco inicial en el botón de confirmar del modal.
- Tablas anchas (calificador): contenedor con `overflow-x:auto`, `role="region"` + `aria-label` + `tabindex="0"` para que la página no desborde a 320 px.
- Ofrecer **modo oscuro** (`prefers-color-scheme`), `prefers-reduced-motion`, `forced-colors` y preferencias de usuario (tamaño de fuente, alto contraste) que Moodle no ofrece.
- Completar con pruebas manuales que aquí **no se hicieron**: lector de pantalla (NVDA/VoiceOver), espaciado de texto (1.4.12), contraste de no texto (1.4.11), foco no oculto por *sticky headers* (2.4.11).

## Rutas clave en el código

- `theme/boost/templates/` (`drawers.mustache`, `columns2.mustache`, `lib/templates/skip_links.mustache`), `theme/boost/amd/src/drawers.js` (apertura/cierre y foco de *drawers*), `theme/boost/amd/src/aria.js` y `theme/boost/amd/src/bootstrap/` (menús desplegables, `aria-expanded`).
- `lib/templates/user_menu.mustache` y `lib/templates/user_menu_metadata.mustache`: origen del `aria-label="User menu"` frente al texto visible (F1).
- `lib/amd/src/modal.js`, `lib/amd/src/modal_events.js`, `lib/amd/src/local/modal/` (foco y `aria-modal` de modales), `course/format/amd/src/local/courseeditor/` y `course/amd/src/activitychooser.js` (selector de actividades).
- `lib/templates/action_menu.mustache`, `lib/templates/action_menu_item.mustache` (menú ⋮), `course/format/templates/local/content/cm/` (acciones por actividad).
- `mod/quiz/templates/`, `mod/quiz/amd/src/` (autosave, navegación), `question/engine/renderer.php` (HTML de preguntas), `mod/quiz/classes/output/`.
- `lib/behat/axe/axe.min.js` (axe 4.10.2 usado por Behat `accessibility` tag) (Moodle ya ejecuta axe en Behat con el paso de accesibilidad); es el patrón a replicar.
