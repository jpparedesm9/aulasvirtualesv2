# Revisión manual de accesibilidad (Frente A, Tarea 15)

Registro de lo que se comprobó con un recorrido automático de teclado en Chromium (más capturas revisadas) además de axe (que corre solo en las pruebas de componente y en `e2e/mobile-reflow.spec.ts`). Alimenta la declaración pública `/accesibilidad` (`frontend/src/lib/accessibility/statement.ts`).

## Qué es cada columna (leer antes de la tabla)

| Columna | Qué es de verdad | Quién | Estado |
|---|---|---|---|
| **Solo teclado** | Un **recorrido automático con Tab en Chromium (escritorio, 1280×800) más capturas de pantalla revisadas**. No es una pasada visual de una persona. | El ejecutor del plan (un agente), 2026-11-10, contra `pnpm dev` y el backend local | Hecha |
| **VoiceOver** | Pasada con lector de pantalla en macOS | El usuario | **Pendiente (usuario)**, nadie la ha hecho |
| **NVDA** | Pasada con lector de pantalla en Windows | Nadie (no hay máquina con Windows) | **No realizada** |

Por eso `STATEMENT.screenReaders` está **vacío** y la declaración pública dice que la revisión con lector de pantalla está pendiente. **Cuando el usuario haga la pasada con VoiceOver, añade `'VoiceOver'` a `screenReaders` en `frontend/src/lib/accessibility/statement.ts` (y actualiza `evaluatedOn`); la página lo muestra sola.** Lo mismo con `'NVDA'` si algún día se hace.

## Tabla por ruta

Las rutas son las de `frontend/e2e/mobile-reflow.spec.ts` más `/login`; las vistas de la estudiante y de la docente se recorrieron con su propia sesión sobre las mismas rutas (no tienen filas aparte). «N paradas» es el número de paradas de Tab que recorrió el script en esa pantalla (a/d/e = administrador, docente, estudiante). Los números F# y N# remiten a «Hallazgos» más abajo.

| Ruta | Solo teclado (recorrido automático + capturas) | VoiceOver | NVDA | Hallazgos | Fecha |
|---|---|---|---|---|---|
| `/login` | 5 paradas (anónimo) | pendiente (usuario) | no realizada | — | 2026-11-10 |
| `/` inicio | 13 a / 11 d / 11 e | pendiente (usuario) | no realizada | F1 (corregido) | 2026-11-10 |
| `/courses` catálogo | 13 a / 13 d / 13 e | pendiente (usuario) | no realizada | F1 | 2026-11-10 |
| Ficha: Unidades | 18 a / 17 d / 15 e | pendiente (usuario) | no realizada | F1, F9 | 2026-11-10 |
| Ficha: Comunidad | 23 a / 20 e | pendiente (usuario) | no realizada | — | 2026-11-10 |
| Ficha: Calendario | 24 a | pendiente (usuario) | no realizada | N3; menús y diálogos de eventos comprobados (ver «Diálogos y menús») | 2026-11-10 |
| Ficha: Participantes | 24 a / 23 d | pendiente (usuario) | no realizada | F9 | 2026-11-10 |
| Ficha: Acerca de | 15 a | pendiente (usuario) | no realizada | — | 2026-11-10 |
| Ficha: Métodos de matrícula | 18 a | pendiente (usuario) | no realizada | — | 2026-11-10 |
| Ficha: Ajustes | 18 a / 17 d | pendiente (usuario) | no realizada | — | 2026-11-10 |
| Página de unidad | 19 a / 18 d / 16 e | pendiente (usuario) | no realizada | — | 2026-11-10 |
| Aula: enlace | 11 a / 12 e | pendiente (usuario) | no realizada | F2, N1 | 2026-11-10 |
| Aula: vídeo | 12 a / 8 e | pendiente (usuario) | no realizada | F2, N1, N2 | 2026-11-10 |
| Aula: tarea | 7 a / 7 d / 7 e | pendiente (usuario) | no realizada | F2, N5 | 2026-11-10 |
| Panel de entregas | 16 a / 15 d | pendiente (usuario) | no realizada | — | 2026-11-10 |
| Calendario (agenda) | 21 a / 19 d / 19 e | pendiente (usuario) | no realizada | N3, B1 | 2026-11-10 |
| Calendario (mes) | 24 a | pendiente (usuario) | no realizada | N3 | 2026-11-10 |
| Perfil | 25 a / 23 d / 23 e | pendiente (usuario) | no realizada | — | 2026-11-10 |
| Admin: usuarios | 21 a | pendiente (usuario) | no realizada | N3 | 2026-11-10 |
| Admin: cohortes | 18 a | pendiente (usuario) | no realizada | N3 | 2026-11-10 |
| Admin: categorías | 15 a | pendiente (usuario) | no realizada | F7 (AlertDialog de borrar, corregido) | 2026-11-10 |
| Admin: respaldos | 26 a | pendiente (usuario) | no realizada | N3 | 2026-11-10 |
| Admin: plan y pagos | 24 a | pendiente (usuario) | no realizada | N3 | 2026-11-10 |
| Admin: ingresos | 23 a | pendiente (usuario) | no realizada | B3 | 2026-11-10 |
| Admin: tema | 24 a medidas antes del cambio, más el enlace nuevo (con el enlace «Saltar la vista previa»; el iframe de la vista previa está en el orden del Tab y, una vez dentro, recorre la galería de muestra; no se contó cuántas paradas tiene) | pendiente (usuario) | no realizada | F3, F6 | 2026-11-10 |
| Admin: página principal (editor) | 80 a | pendiente (usuario) | no realizada | F4, F5, F7 | 2026-11-10 |
| Declaración de accesibilidad `/accesibilidad` | 2 a (la página casi no tiene controles) | pendiente (usuario) | no realizada | — | 2026-11-10 |

Rutas **no** cubiertas (necesitan lo que aquí no hay): todo lo que sube archivos (S3), la consola de plataforma (sin credenciales de superadministrador) y la sala de reuniones (tercero). Tampoco se recorrió con teclado el modo de ahorro de datos activado (solo con el modo desactivado, el valor por defecto).

## Qué se comprueba en cada pasada (las tres columnas usan la misma lista)

1. Se llega a todo con Tab, en un orden lógico (sin saltos que no se expliquen por la maquetación en columnas).
2. El foco siempre se ve (contorno visible, no recortado por un contenedor y no tapado por una barra fija).
3. Ningún control atrapa el foco (se puede salir con Tab/Mayús+Tab o con Escape).
4. Los diálogos y menús se abren con Enter o Espacio, se cierran con Escape y **devuelven el foco** a quien los abrió.
5. Cada control tiene nombre accesible.
6. Los cambios de estado se anuncian (guardado, error, carga, apertura de un pliegue).
7. Los encabezados forman un esquema coherente (un `h1`, sin saltos de nivel absurdos).

Los puntos 1 a 5 los cubre el recorrido automático de teclado; **los puntos 6 y 7 solo los puede juzgar un lector de pantalla** y siguen pendientes.

## Método de la pasada de teclado (para repetirla)

Se ejecutó con un script de Playwright desechable (no se confirma en el repositorio; vive como un `.spec.ts` temporal en `frontend/e2e/` que reutiliza `e2e/fixtures.ts` y `e2e/support/course-fixtures.ts`). Para repetirlo: backend local en `:8080` con la declaración configurada (`accessibility.contact_email`), `pnpm dev` en `:3000`, y un spec que haga lo siguiente.

- **Datos reales.** Una institución nueva (`registerTenant`), `buildCourseFixture` (curso con unidad, enlace, vídeo y tarea con una entrega), una docente matriculada con el rol `teacher` y una estudiante. Viewport 1280×800, Chromium.
- **Recorrido.** Por cada ruta de `mobile-reflow.spec.ts` (y `/accesibilidad`), con la sesión del administrador, del docente y de la estudiante donde aplica: quita el foco, pulsa Tab hasta volver al inicio de la página o hasta 150 paradas, esperando 120 ms tras cada Tab (la portada usa `scroll-behavior: smooth`).
- **Por cada parada registra** el rol y el nombre accesible (árbol de accesibilidad del navegador por CDP, `Accessibility.getPartialAXTree`), si hay indicador de foco (contorno con estilo y ancho distintos de `none`/0, o `box-shadow`), si el elemento queda dentro del viewport tras el foco, y su posición en la página.
- **Marca como hallazgo:** nombre accesible vacío; sin indicador de foco; **contorno recortado** (el cuadro del contorno, con su `outline-offset`, sale del rectángulo de un ancestro con `overflow` distinto de `visible`); elemento **tapado** (`elementFromPoint` en el centro o en el borde superior devuelve otro elemento, p. ej. una barra fija); fuera del viewport; **salto atrás** en la página de más de 300 px entre dos paradas consecutivas (se revisa a mano si es lógico); y **trampa** (el foco vuelve a un elemento ya visitado distinto del primero, o no sale de un `iframe` en 80 Tab).
- **Capturas.** Para una muestra de controles (botón, enlace dentro de un contenedor con `overflow`, campo, tarjeta-enlace, anillo del conmutador «Ver más») y para lo marcado «para la pasada manual» (tablas apiladas a 320 px, conmutador de periodo de `/` en el apex y de `/admin/billing`, cabecera del aula a 320 px) se enfoca el control con el teclado y se mira la captura.

## Diálogos y menús (Enter/Espacio abre, Escape cierra, el foco vuelve)

Comprobado con el mismo script (abrir con Enter, comprobar que el foco entra, 25 Tab sin salir si es modal, Escape, comprobar cierre y foco en el disparador). Resultado final, tras las correcciones: **todos devuelven el foco**.

| Elemento | Abre | Foco entra | No escapa (modal) | Escape cierra | Foco vuelve | Antes de corregir |
|---|---|---|---|---|---|---|
| Menú de usuario (con las tres opciones de ahorro de datos) | Enter | sí | n/a (menú) | sí | sí | igual |
| Menú Idioma | Enter | sí | n/a | sí | sí | igual |
| Avisos | Enter | sí | n/a | sí | sí | igual |
| Paleta de comandos (botón ⌘K) | Enter | sí | sí | sí | sí | **no volvía** (F7) |
| Menú «Gestionar» (ficha del curso) | Enter | sí | n/a | sí | sí | igual |
| Detalle de evento (clic en el título) | Enter | sí | sí | sí | sí | n/a |
| Editar evento | Enter | sí | sí | sí | sí | n/a |
| AlertDialog «Borrar» evento | Enter | sí (Cancelar) | sí | sí | sí | n/a |
| Menú «Añadir» al calendario | Enter | sí | n/a | sí | sí | igual |
| Nuevo evento | Enter | sí | sí | sí | sí | n/a |
| AlertDialog eliminar categoría | Enter | sí (Cancelar) | sí | sí, con Escape o Cancelar: el foco vuelve. **Al confirmar y desaparecer la fila el foco cae en `<body>`** (el disparador ya no existe; no es una regresión, ver B5) | sí solo con Escape/Cancelar | **no volvía** (F7) |
| Plantillas / Historial (portada) | Enter | sí | sí | sí | sí | igual |
| Publicar (portada) | Enter | sí | sí | sí | sí | **no volvía** (F7) |
| Conmutador «Ver más» de la tabla apilada a 320 px | Enter y Espacio | n/a | n/a | n/a | el foco se queda en el botón | igual |
| Hoja «Contenido del curso» del aula a 320 px | Enter | sí | sí | sí | sí | n/a |

No se comprobó el caso «opción de un menú que abre un diálogo» (el menú se desmonta al elegirla y quien abrió el diálogo deja de existir): ver B4.

Dos comportamientos que conviene conocer: **tras elegir una opción de la paleta de comandos que navega**, y cuando la hoja del menú móvil se cierra al cambiar de ruta, el foco vuelve al botón de la cabecera (búsqueda o menú) en lugar de quedar para la página nueva; es aceptable, pero es un cambio de `useFocusReturn` respecto de antes (el foco caía en `<body>`).

## Lo que se vio en las capturas

- **Anillo de foco sólido** (iris, 2 px más 2 px de separación y un halo suave): se ve completo en botones (`Nuevo usuario`), campos (`Nombre` del perfil), tarjetas-enlace (accesos rápidos, tarjeta de unidad), el conmutador «Ver más» y los radios de los conmutadores de periodo. Tras las correcciones no queda ninguno recortado en los casos revisados.
- **Cabecera del aula a 320 px:** «Volver a la unidad» y el título del curso se truncan con puntos suspensivos, sin desbordar. En desarrollo el indicador de Next.js (`nextjs-portal`) tapa el logotipo de la esquina superior izquierda; solo existe con `pnpm dev` (N1).
- **Tablas apiladas a 320 px:** `/admin/users` (tarjetas con «Usuario / Correo / Estado»), la ficha de participación (tarjeta con «Temas / Respuestas», «Ver más» que despliega «Primera participación» y «Última participación») y la pestaña de participantes no se desplazan en horizontal (`scrollWidth` = 320). `/admin/income` y la tabla de créditos de `/admin/billing` solo se vieron con sus tarjetas de resumen y el estado vacío (B3).
- **Conmutador de periodo a 320 px:** en `/` (apex) las dos opciones «Mensual» y «Anual · 2 meses gratis» se apilan en columna y el radio enfocado se ve con su anillo; en `/admin/billing` queda a la derecha de «Planes», también apilado, con el anillo visible.
- **Cabecera a 320 px:** el botón de búsqueda era una caja vacía con «⌘K» (el icono se encogía a 0): corregido (F8).

## Hallazgos y disposición

| Id | Hallazgo | Disposición |
|---|---|---|
| F1 | Un nombre de institución largo se desbordaba en la barra lateral (sin puntos suspensivos) y su anillo de foco quedaba recortado en el borde derecho. | **Corregido** (`f937fe6d`). |
| F2 | El índice del aula (lg) rebasaba su columna ~10 px con un título de unidad largo: el enlace «Abrir la página de la unidad» perdía el lado derecho de su anillo y el índice tenía desplazamiento horizontal. | **Corregido** (`7ef329db`). |
| F3 | En el editor del tema la barra «Guardar» fija tapaba el botón «Usar este tema» enfocado al tabular hasta el final del catálogo. | **Corregido** (`73c65173`). |
| F4 | La barra superior fija tapaba parte del bloque enfocado al tabular hacia arriba (lienzo del editor de la portada). | **Corregido** (`10d37ddc` y `637f6265`: `scroll-padding-top` solo en páginas con la barra superior de la aplicación, `html:has([data-app-topbar])`). |
| F5 | En el editor de la portada, el anillo de foco de los controles del borde izquierdo (asa «Reordenar» del primer bloque) y del borde inferior de la columna con desplazamiento propio quedaba recortado. | **Corregido** (`f6bcebf3`, `d03f9387`). |
| F6 | La vista previa del tema es un `iframe` interactivo con la galería entera de componentes: ≥ 80 paradas de Tab sin salir de él antes de llegar al botón «Guardar». | **Corregido** (`8892d80d` puso `tabindex=-1`, lo que la dejaba inalcanzable con teclado; sustituido en la ronda de revisión por un enlace «Saltar la vista previa» justo antes del iframe, que lleva el foco a «Guardar»; el iframe sigue en el orden del Tab). |
| F7 | Los diálogos, hojas y la paleta controlados con `open` desde un botón o una fila (unos 70 usos en la aplicación; no tienen el `Trigger` de Radix) dejaban el foco en `<body>` al cerrarse: la paleta ⌘K, «eliminar categoría», «Publicar»… | **Corregido** (`08c47a28`, `6ece1dd8`): `useFocusReturn` en `Dialog`, `AlertDialog`, `Sheet` y `CommandPalette`. |
| F8 | A 320 px el botón de búsqueda de la cabecera era una caja vacía con «⌘K» (icono encogido a 0; la pista de teclado no sirve en un teléfono). | **Corregido** (`6d3dfdad`). |
| F9 | Todos los botones «Ver más» de las tablas apiladas se llamaban igual. | **Corregido** (`84d399e4`): se describen con la celda que identifica la fila. |
| N1 | `nextjs-portal` (indicador de desarrollo de Next.js) aparece como parada sin nombre y sin indicador, y tapa el logotipo en el aula. | No es un defecto: solo existe en `pnpm dev`. |
| N2 | El `iframe` del reproductor de YouTube no muestra indicador de foco propio. | No es un defecto de la plataforma: el foco pasa al reproductor de terceros, que dibuja el suyo. |
| N3 | «Saltos atrás» de más de 300 px (barra lateral → cabecera → contenido; columna izquierda del calendario → barra de la vista; contenido → índice del aula; columnas del editor de la portada). | No es un defecto: el orden del DOM sigue la lectura por columnas. |
| N4 | La primera ejecución dio «fuera de vista» en el editor de la portada. | No es un defecto: el desplazamiento suave de la portada se leía a mitad de animación; el script espera 120 ms. |
| N5 | En las pantallas de tarea del aula el primer Tab no pasa por el enlace «Saltar» ni por las cabeceras. | No investigado a fondo: parece que el foco inicial ya está dentro del contenido al abrir la tarea (patrón habitual al cambiar de ítem) y el siguiente Tab sigue desde ahí. No se comprobó que las cabeceras se alcancen con Mayús+Tab; se deja para la pasada con lector. |
| B1 | `/calendar` (vista personal) muestra «No hay eventos próximos» para un administrador no matriculado aunque la pestaña de calendario del curso lista tres eventos. | **Backlog**: comprobar si es el diseño o un fallo (no se investigó; no es de teclado). |
| B2 | El ahorro real de bytes del modo de ahorro de datos no tiene cifra: con `pnpm dev` el JS propio (≈ 4,2 MB) la oculta y YouTube está simulado. | **Pendiente (operador/usuario)**: medir con `next start` y una red real. Sin número no se afirma ningún porcentaje. |
| B3 | Las tablas apiladas de `/admin/income` y de créditos de `/admin/billing` no se vieron con datos (una institución nueva no tiene cobros y no hay PayPal). | **Backlog**: revisarlas con datos reales en un teléfono. |
| B5 | Al confirmar un borrado que elimina la fila que abrió el diálogo, el foco cae en `<body>` (no hay a quién devolverlo). | **Backlog** (mejora pendiente: llevarlo a la fila siguiente o al encabezado de la lista). |
| B4 | No se comprobó el caso «opción de un menú desplegable que abre un diálogo»: el foco debería volver al disparador del menú. | **Backlog**. |

## Cómo hacer la pasada con VoiceOver (para el usuario)

1. **Activar.** `Cmd + F5` (o Ajustes del Sistema → Accesibilidad → VoiceOver). Abre «Utilidad VoiceOver» si quieres el tutorial. Navega con Safari (es la combinación que se usa y la mejor soportada). `Ctrl + Opción` es la tecla «VO» en los atajos de abajo.
2. **Moverse.** `VO + →` / `VO + ←` va elemento a elemento; `VO + Espacio` activa; `Tab` salta entre controles. El **rotor** (`VO + U`) lista por categorías con `←`/`→` y `↑`/`↓`: **Encabezados**, **Enlaces**, **Controles de formulario**, **Puntos de referencia** (landmarks), **Tablas**.
3. **Qué escuchar, ruta por ruta de la tabla:**
   - **Encabezados:** en el rotor de Encabezados hay un único nivel 1 y los niveles bajan de uno en uno (1, 2, 3), sin saltos raros ni encabezados vacíos.
   - **Puntos de referencia:** existen «principal», «navegación», «banner»; el enlace «Saltar al contenido» lleva al principal.
   - **Enlaces y botones:** cada uno se anuncia con un nombre que se entiende **fuera de contexto** (en el rotor de Enlaces no debe haber «Ver más», «Haz clic aquí» o «Abrir» sueltos sin más). El icono-botón dice su función («Avisos», «Idioma»).
   - **Controles de formulario:** cada campo anuncia su etiqueta, si es obligatorio y su error; los grupos de radios anuncian el nombre del grupo y «n de m».
   - **Tablas:** al entrar en una tabla anuncia filas y columnas; en un teléfono (o con la ventana a < 640 px de ancho) las tablas apiladas anuncian la fila por su primera celda y el botón «Ver más» anuncia de qué fila es y «contraído/expandido».
   - **Diálogos y menús:** al abrir, VoiceOver anuncia su título y cae dentro; con `Esc` cierra y vuelve al botón que lo abrió.
   - **Cambios de estado (punto 6 de la lista de arriba):** al guardar, al fallar un envío, al cargar una lista o al desplegar un pliegue, VoiceOver dice el resultado sin que muevas el foco («Guardado», un mensaje de error, «Cargando…»).
   - **Imágenes y vídeo:** las imágenes decorativas no se anuncian; las informativas tienen texto alternativo; el reproductor de vídeo tiene título.
4. **Dónde escribir los hallazgos.** En la tabla de arriba, columna «VoiceOver» (cambia «pendiente (usuario)» por «hecha» y la fecha) y una fila nueva por cada problema en «Hallazgos y disposición» con su id (V1, V2…), la ruta, qué se oyó y qué se esperaba. Lo que no se arregle en el momento va a `memory/tasks/backlog.md`. Al terminar, añade `'VoiceOver'` a `STATEMENT.screenReaders` y actualiza `evaluatedOn`.

## Pendiente de medir (sin número todavía)

- **Ahorro real de bytes del modo de ahorro de datos.** No hay cifra: en `pnpm dev` el JS de la propia aplicación (≈ 4,2 MB) esconde la diferencia y YouTube está simulado. Hay que medirlo con `next start` (build de producción) y una red real, comparando con el modo activado y desactivado en una pantalla con vídeo y miniaturas. Mientras tanto la declaración y la documentación no afirman ningún porcentaje.
