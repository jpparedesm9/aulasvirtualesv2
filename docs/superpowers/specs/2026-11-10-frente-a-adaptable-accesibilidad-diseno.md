# Frente A: cerrar diseño adaptable, accesibilidad y respaldo remoto (diseño)

Fecha: 2026-11-10 · Estado: **aprobada por el usuario (2026-11-10)**, tras la revisión de un constructor independiente · Plan: `docs/superpowers/plans/2026-11-10-frente-a-adaptable-accesibilidad.md` · Hoja de ruta: `docs/superpowers/specs/2026-11-10-requisitos-tecnicos-hoja-de-ruta.md` (frente A) · ADR: [[0105-hoja-de-ruta-de-requisitos-tecnicos-y-calificador-primero]]

## 1. Para qué

Tres afirmaciones de la hoja de ruta están cerca de ser ciertas y este frente las cierra:

- **Diseño adaptable:** «funciona en celular, tableta y computador, con modo de bajo consumo de datos».
- **Accesibilidad:** «pautas WCAG 2.1: contraste, subtítulos, lector de pantalla y teclado».
- **Respaldos** (de la tarjeta de administración): la copia de la base tiene que salir del servidor.

El resultado no es solo código. Cada afirmación debe quedar con una prueba que se pueda repetir: una suite que corre en móvil, una validación que impide guardar un tema ilegible, una declaración de accesibilidad publicada y un respaldo restaurado y cronometrado.

## 2. Objetivos, no objetivos y lo que sería un fracaso

**Objetivos**

1. Un modo de bajo consumo de datos que se activa solo cuando el navegador lo pide y que el usuario puede encender o apagar.
2. Las vistas de la institución se usan bien en un teléfono, y hay una suite que lo comprueba a 320 px.
3. Un tema no se puede guardar si deja texto ilegible.
4. Los pendientes de teclado y lector de pantalla ya conocidos quedan resueltos.
5. Una declaración de accesibilidad pública, con sus excepciones dichas.
6. Respaldo de la base fuera del servidor, restaurado una vez de punta a punta.

**No objetivos**

- PWA, modo sin conexión y descarga de material para verlo sin red.
- Transcodificar el vídeo S3 a varias calidades (sigue en el backlog).
- Subtítulos: ya existen en el servicio de vídeo, que es el proveedor predeterminado. El residuo (grabaciones de reuniones, vídeo S3 directo y Bunny) queda en el backlog.
- La consola del superadministrador en móvil: se usa en escritorio y conserva sus tablas con desplazamiento horizontal.
- Un pipeline de CI. La decisión vigente es «sin CI por ahora» ([[0096-despliegue-por-imagenes-y-respaldos-automaticos]]); las comprobaciones nuevas entran como pasos de la lista previa a un despliegue.
- Auditar la sala de reuniones (RealtimeKit) por dentro. Va como excepción en la declaración.
- Texto alternativo escrito por el autor en las imágenes adjuntas del foro. Va como limitación conocida.

**Sería un fracaso aunque «funcione»**

- Un modo de bajo consumo que es un interruptor sin efecto medible.
- Un validador de contraste que rompe o bloquea el tema que una institución ya tiene guardado.
- Una declaración de accesibilidad que afirma más de lo que se comprobó.

## 3. Modo de bajo consumo de datos

### 3.1 Cómo se decide

Es una preferencia **del dispositivo**, no de la cuenta: el mismo usuario quiere ahorrar en el teléfono con datos móviles y no en el computador de la casa. Por eso no se guarda en el backend y no hay migración.

- Cookie `av_ds` con dos valores, `on` y `off`. Sin cookie, el modo es **automático**.
- En automático, el modo está activo si la petición trae la cabecera `Save-Data: on`. En el cliente se añade `navigator.connection.saveData` cuando existe.
- El valor se resuelve **en el servidor** (en `frontend/src/proxy.ts` o en el layout raíz, donde ya se leen las cookies de sesión) y baja por contexto de React. Así el primer HTML ya sale sin imágenes ni reproductores y no hay un parpadeo de «carga y luego quita».
- Safari y Firefox no envían `Save-Data`. Para ellos el interruptor manual es el único camino, así que tiene que estar a la vista.

### 3.2 Dónde se enciende

- En el menú del usuario, un interruptor «Ahorro de datos» con tres estados: automático, activado, desactivado.
- En `/profile`, el mismo control con una línea que explica qué cambia.
- Con el modo activo, una marca discreta en la barra superior. El usuario tiene que poder saber por qué no ve las portadas.

### 3.3 Qué cambia con el modo activo

| Área | Sin el modo | Con el modo |
|---|---|---|
| Vídeo nativo (S3, grabaciones) | `preload="metadata"` | `preload="none"` |
| Vídeo en iframe (servicio de vídeo, Bunny, YouTube) | El iframe se monta al abrir el ítem | Fachada: un recuadro con el título y un botón «Cargar vídeo». El iframe solo se monta al pulsarlo |
| Calidad del vídeo | La que elija el reproductor | Sin cambios. El reproductor del servicio de vídeo es HLS adaptativo (ya baja de calidad solo con mala red) y no admite fijar un tope desde fuera: su página solo acepta `start`, `autoplay` y `progress`, y sus comandos son `play`, `pause`, `seek` y `setSource` (`docs/integration/video-service/videos.md` §7 y §8.2). Un tope de calidad es una petición a ese servicio y va al backlog |
| Portadas de evento y miniaturas de ítems (`calendar/event-card.tsx`, `content/item-thumb.tsx`) | Se cargan | No se piden: bloque de color del tema con el título |
| Miniaturas e imágenes adjuntas del foro (`community/topic-card.tsx`, `[topicId]/post-item.tsx`, `lib/community/forum-markdown.tsx`) | Se cargan (diferidas) | Recuadro con el nombre del archivo y «Ver imagen» |
| Vista previa de PDF e imagen de un ítem (`content/item-content.tsx`) | Se carga al abrir el ítem | Recuadro con el nombre, el tamaño y «Ver» |
| Imágenes de la portada de la institución, también en el inicio con sesión (`(home)`) | Se cargan | No se piden: bloque de color |
| Precarga de enlaces de Next | Activa | Desactivada. Hoy 21 archivos importan `next/link` directo además del envoltorio `components/ui/link.tsx`; todos tienen que pasar por un único punto que lea el modo |
| Sondeo de avisos | Cada 60 s (`lib/notifications/constants.ts`) | Cada 5 min |
| Otros sondeos periódicos | Como hoy | Intervalo multiplicado por 5, salvo los que esperan el resultado de una acción del propio usuario (pago, subida) |
| Sala de reuniones | Como hoy | Sin cambios; antes de entrar, un aviso de que la reunión consume muchos datos |

Lo que el modo **no** toca: el contenido que el usuario pide de forma explícita. Si pulsa «Cargar vídeo» o «Ver imagen», se carga completo.

No hay nada que ahorrar en las portadas de curso (son degradados CSS, `lib/courses/cover.ts`) ni en los avatares (siempre iniciales; `avatarUrl` no se rellena). El logotipo de la institución se sigue cargando.

### 3.4 Alcance

Todas las rutas de la institución: la aplicación con sesión (`(app)`), el inicio (`(home)`), el aula y la portada pública. El layout raíz es dinámico (`app/layout.tsx`), así que el HTML no sale de una caché compartida y puede variar por visitante. La landing del apex queda fuera: es página comercial y no es donde se estudia.

### 3.5 Cómo se comprueba

Una prueba e2e abre la lista de cursos, la ficha de un curso y un ítem de vídeo dos veces, con el modo y sin él, y cuenta las peticiones de imagen, de medios y de iframes. Con el modo activo, antes de cualquier interacción, ese número tiene que ser cero para portadas, miniaturas, avatares y reproductores. El resultado en bytes de una corrida se anota en la memoria del proyecto para poder citarlo.

## 4. Móvil

### 4.1 Suite móvil

- Proyecto nuevo `mobile` en `frontend/playwright.config.ts`, con un dispositivo Android de Playwright sobre Chromium (el mismo binario que ya se usa; no se añade WebKit).
- Una spec nueva de reflow que recorre a **320 px de ancho** las rutas principales de estudiante, docente y administrador, y en cada una comprueba dos cosas: que el documento no desborda en horizontal y que axe no da fallos (`e2e/a11y.ts`).
- Rutas mínimas: login, lista de cursos, ficha del curso (cada pestaña), página de unidad, aula, tarea y su panel de entregas, calendario en agenda y en mes, perfil, y de administración: usuarios, cohortes, categorías, respaldos, tema, portada, cobros e ingresos.
- Las dos pruebas sueltas a 375 px que hoy fijan el ancho a mano pasan a este proyecto.
- **Es una puerta estricta para estudiante y docente.** Para los dos editores de escritorio de la administración (portada y tema, este con un iframe de vista previa) se admite una exclusión escrita si el arreglo no es pequeño: no se han probado nunca en móvil y son herramientas de escritorio.

### 4.2 Tablas

Hay 26 vistas con `<Table>` y hoy todas resuelven el móvil con desplazamiento horizontal (`components/ui/table.tsx`). WCAG 1.4.10 exceptúa las tablas de datos, así que no es un incumplimiento; es incomodidad. Se arregla donde lo usa la gente de la institución.

- `Table` gana un modo apilado opcional. Por debajo del punto de corte `sm`, cada fila se pinta como una tarjeta y cada celda como un par «etiqueta: valor». La etiqueta sale del encabezado de su columna.
- La tabla sigue siendo una tabla para el lector de pantalla. Cambiar `display` en `tr` y `td` le quita la semántica en algunos navegadores, así que el modo apilado declara los roles (`table`, `row`, `cell`, `columnheader`) de forma explícita. Se verifica con axe y en la revisión manual con VoiceOver.
- Se aplica a las **14 vistas de la institución** (administración, participantes, entregas, informe de participación, diálogo de importación). Las 12 de la consola del superadministrador no cambian.
- En las tablas anchas (ingresos con 9 columnas, informe de participación con 9) la tarjeta muestra primero las columnas que identifican la fila y deja el resto bajo «Ver más».

## 5. Contraste de los temas

Hoy el editor de temas acepta cualquier color ([[0020-contraste-texto-estado]] lo reconoce como limitación). La regla nueva vive en el backend, que es quien manda, y el editor la refleja mientras se escribe.

### 5.1 Qué se comprueba

Sobre los tokens **resueltos** (tema del catálogo más los cambios de la institución), no sobre los cambios sueltos:

| Par | Mínimo |
|---|---|
| `fg.primary`, `fg.default`, `fg.muted` sobre `bg.app`, `bg.surface`, `bg.sunken`, `bg.elevated` y `bg.sidebar` | 4,5:1 |
| `fg.link` y `fg.linkHover` sobre `bg.app` y `bg.surface` | 4,5:1 |
| `fg.onBrand` sobre `accent.default` y `accent.hover` | 4,5:1 |
| `fg.onStrong` sobre `fill.strong` y `fill.strongHover` | 4,5:1 |
| Texto de estado (la mezcla al 55 % con `fg.primary` de `styles/tailwind.css`) sobre `bg.surface` y sobre su fondo suave | 4,5:1 |
| `fg.subtle` (solo iconos) sobre `bg.app` y `bg.surface` | 3:1 |
| `border.focus` y `accent.default` sobre `bg.app` y `bg.surface` | 3:1 |

Los tokens de color solo admiten `#RRGGBB`, así que no hay transparencias que componer. La fórmula es la de luminancia relativa de WCAG 2.1.

**El anillo de foco cambia.** Hoy `focus-ring` (`styles/tailwind.css`) es una sombra `shadow.focusRing` con alfa de 0,18 a 0,25 más el color del borde. En un control sin borde solo queda la sombra, que según el revisor ronda 1,3:1 sobre blanco: no llega a 3:1 en ningún tema. El indicador pasa a ser un contorno sólido de 2 px con `border.focus` y separación, que es justo el token que la tabla ya exige a 3:1; la sombra queda como halo decorativo. Cambia un poco el aspecto del foco en todos los temas.

### 5.2 Comportamiento

- **Bloquea solo lo que empeora.** El guardado del tema es una sola petición con colores, logotipo, favicon y CSS (`theming/internal/ThemeService.java`). Si se validara siempre, una institución con un tema antiguo que no cumple no podría ni cambiar el logotipo. Por eso el validador compara con lo guardado: rechaza (422) un par que **pasa a incumplir o empeora**, y deja pasar los que ya incumplían igual.
- **Todos los fallos de una vez.** Hoy el validador de temas lanza en el primer error y el frontend extrae una sola ruta del texto con una expresión que no admite «:» (`lib/api/problem.ts`), así que un mensaje con «3,2:1» la rompe. La respuesta de contraste lleva una lista estructurada: ruta del token, proporción obtenida y mínima.
- **Avisa antes.** El editor calcula lo mismo en el navegador y muestra la proporción junto a cada campo mientras se edita. Los pares que ya incumplían se ven como aviso, no como error.
- **No rompe lo guardado.** Un tema ya guardado que no cumpla sigue funcionando.
- **Catálogo primero.** Una prueba recorre los temas del catálogo, en claro y en oscuro. El revisor calculó que `aurora` incumple cuatro pares (`fg.muted` 4,34:1 sobre `sunken` y `sidebar`; `fg.subtle` cerca de 2,5:1); está por confirmar con la prueba. Los valores que fallen se corrigen con una migración aditiva **antes** de activar el bloqueo. Las instituciones que usen ese tema verán esos tonos un poco más oscuros.
- **CSS propio.** El campo de CSS a medida puede saltarse cualquier validación. No se analiza; va como excepción en la declaración.

## 6. Teclado y lector de pantalla

Pendientes ya conocidos, todos del frontend:

1. **Enlace «saltar al contenido»** en el aula (`content/classroom-view.tsx`) y en la sala de reunión (`meet/[eventId]/meet-room.tsx`). No tienen `AppShell`, que es quien lo aporta hoy.
2. **Texto ampliado (1.4.4).** `h-control-sm` es una altura fija de 32 px: pasa a altura mínima en unidades relativas para que el control crezca con el texto.
3. **Calendario.** La casilla de un día se lee «nov3»: nombre accesible con la fecha completa. El esqueleto de carga gana `role="status"`.
4. **`AlertDialog`.** Las opciones de radio se leen dos veces porque quedan dentro de `aria-describedby`.
5. **Tarjeta de unidad.** El nombre accesible del enlace es todo el texto concatenado: `aria-labelledby` con antetítulo y título.
6. **`SortableList`.** Con `aria-disabled` se pierden el clic y el `title`, y el foco tras un guardado lento.
7. **Informe de participación.** El «—» lleva `aria-label` en un `span`: texto solo para lector de pantalla.

8. **Etiquetas de axe.** `e2e/a11y.ts` evalúa `wcag2a`, `wcag2aa` y `wcag22aa`; faltan `wcag21a` y `wcag21aa`. Sin ellas la declaración afirmaría WCAG 2.1 sin haberlo medido. Se añaden ahí y en el ayudante de Vitest, y se corrige lo que salga.
9. **Anillo de foco**, descrito en §5.1.

Cada uno entra con su prueba de componente (los ayudantes de axe ya existen en `src/test/a11y.ts`).

## 7. Evidencia

### 7.1 Revisión manual

Las herramientas automáticas no detectan todo. Se escribe una lista de comprobación en `docs/accesibilidad/revision-manual.md`: los recorridos de §4.1, cada uno solo con teclado y con lector de pantalla (VoiceOver en macOS y iOS; NVDA en Windows si hay una máquina disponible), con una columna de resultado y fecha. Los fallos que salgan se corrigen dentro de este frente si son pequeños; si no, van al backlog y a las excepciones de la declaración.

Quien redacta puede preparar la lista y hacer la pasada de teclado con el navegador. La pasada con lector de pantalla la hace una persona.

### 7.2 Declaración de accesibilidad

Una página pública, en español e inglés, **en la dirección de cada institución** (`/accesibilidad`), con su logotipo y sus colores, enlazada desde el pie del login. El texto es común a todas: lo mantiene la plataforma, no lo escribe cada institución, y nombra a la plataforma como responsable técnico. Decidido por el usuario el 2026-11-10. Contenido:

- Norma de referencia: WCAG 2.1 nivel AA. Estado: **parcialmente conforme**.
- Cómo se evaluó: axe en pruebas de componente y de extremo a extremo, más la revisión manual, con fecha.
- Excepciones conocidas: sala de reuniones (componente de terceros), contenido que suben docentes y estudiantes (archivos, imágenes del foro), CSS propio de la institución, vídeos sin subtítulos fuera del servicio de vídeo.
- Un contacto para avisar de barreras: un correo de la plataforma, porque quien puede corregir una barrera es quien mantiene el código. Se guarda como ajuste de plataforma editable en el portal (`platform_setting`, clave nueva `accessibility.contact_email`), sin valor por defecto. Mientras esté vacío, el enlace del pie no se muestra y la página responde 404: no se publica una declaración sin contacto.

### 7.3 Antes de cada despliegue

`docs/deploy.md` no tiene hoy una lista de comprobaciones previas y `make check` no corre las e2e. Se añade un objetivo de `make` que corre las e2e con el proyecto `mobile` (axe va dentro de las specs, no es una suite aparte) y una sección corta en `docs/deploy.md` que lo pide antes de etiquetar una versión. Sustituye al CI que no existe.

## 8. Respaldo fuera del servidor

No hay diseño nuevo. Los scripts existen y están en uso (`infra/bin/backup.sh`, `restore.sh`, `restore-check.sh`, `install-cron.sh`); falta ejecutar las acciones del operador que el backlog ya lista bajo «Acciones pendientes del operador» y que `docs/deploy.md` §6.12 describe:

1. Guardar `SETTINGS_MASTER_KEY` y la clave privada de `age` en el gestor de contraseñas.
2. Crear el bucket R2 de respaldos con bloqueo y su token limitado.
3. Configurar `BACKUP_REMOTE` y la clave de verificación, lanzar un respaldo manual y comprobar los tres objetos en el bucket.
4. `restore-check.sh` en verde e `install-cron.sh`.
5. Una restauración completa cronometrada, con el tiempo real anotado.

Son pasos del usuario en el servidor y en Cloudflare. Este frente los da por cerrados cuando el resultado esté anotado en `memory/knowledge/infra-produccion.md`.

## 9. Preguntas resueltas

1. **Dónde vive la declaración.** En cada institución, con texto común y contacto de la plataforma (usuario, 2026-11-10). Ver §7.2.
2. **Correo de contacto.** No se fija en el código: es un ajuste de plataforma que el usuario rellena en el portal al desplegar. Decisión de quien redacta.
3. **Calidad de vídeo en bajo consumo.** Resuelta leyendo la documentación del servicio de vídeo: no hay tope de calidad desde fuera. El modo se queda en «no cargar hasta que se pida». Ver §3.3.
4. **Lector de pantalla.** Por defecto, el usuario hace la pasada con VoiceOver siguiendo la lista de §7.1. Si no hay una máquina con Windows, la pasada con NVDA no se hace y la declaración lo dice tal cual en «cómo se evaluó». Decisión de quien redacta; el usuario puede delegarla.

## 10. Decisiones tomadas por quien redacta

El usuario no las pidió así; se pueden cambiar:

- El modo de bajo consumo es por dispositivo (cookie), no por cuenta.
- El modo se aplica a todas las rutas de la institución y no a la landing del apex.
- El contraste **bloquea** el guardado, pero solo los pares que el cambio empeora.
- El anillo de foco pasa a contorno sólido: cambia el aspecto del foco en todos los temas.
- Los valores del catálogo que no cumplan se corrigen por migración, aunque cambie un poco el aspecto de quien use ese tema.
- La suite a 320 px es estricta para estudiante y docente; los editores de portada y de tema pueden quedar excluidos por escrito.
- Las tablas apiladas son para las vistas de la institución; la consola del superadministrador no cambia.
- Sin CI: pasos manuales en la lista de despliegue, por la decisión de ADR-0096.
- El texto alternativo de las imágenes del foro queda fuera.
- El correo de la declaración es un ajuste de plataforma, y la página no se publica mientras esté vacío.
- La pasada con lector de pantalla la hace el usuario con VoiceOver; NVDA solo si hay máquina.

## 11. Qué queda para quien construya

- La forma exacta del modo apilado de `Table` (CSS puro o componente) y qué columnas identifican cada fila.
- Dónde se resuelve la cookie `av_ds` (proxy o layout) y cómo baja el contexto.
- La lista completa de sondeos periódicos y cuáles se excluyen.
- Si el validador de contraste del navegador y el del backend comparten casos de prueba (se recomienda un mismo juego de pares de ejemplo para los dos).
- El orden de las tareas. Las secciones 3 a 8 son independientes entre sí.
