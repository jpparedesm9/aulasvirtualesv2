# Frente C: certificados (diseño)

Fecha: 2026-11-11 · Estado: **aprobada por el usuario (2026-11-11)**, tras la revisión de un constructor independiente · Hoja de ruta: `docs/superpowers/specs/2026-11-10-requisitos-tecnicos-hoja-de-ruta.md` (tarjeta 7, «Frente C») · ADR de partida: [[0105-hoja-de-ruta-de-requisitos-tecnicos-y-calificador-primero]] · Investigación de mercado: `docs/superpowers/specs/2026-11-11-frente-c-certificados-investigacion-mercado.md` · Bocetos (privados del usuario): plantilla https://claude.ai/artifact/YLMqjcbWKSVATBZRQrPD7L, pantallas https://claude.ai/artifact/CaPnwvKm2gHM7MkwyPeF3d

## 1. Para qué

Una institución que dicta capacitaciones pidió certificados. Sus participantes los presentan ante un empleador o un ente que exige la capacitación, así que el papel tiene que decir lo que hizo la persona y un tercero tiene que poder comprobar que es auténtico.

Hoy la plataforma no tiene nada de esto: solo completado por ítem (`item_progress`), sin «curso culminado», sin nota final (el calificador es el frente E), sin generación de PDF y sin página pública de verificación.

El usuario pidió **tomar la experiencia del mercado** en lugar de inventar. El diseño sigue el núcleo que tienen casi todas las plataformas (emisión automática al cumplir, plantilla con datos, PDF, «Mis certificados», correo, emisión manual, lista con revocación) y toma de las mejores la verificación por QR, la regeneración con el mismo código (Moodle), la revocación que conserva el registro (LearnWorlds) y la separación participación/aprobación (LearnWorlds y el SAE de Ecuador).

**Nada es obligatorio:** un curso sin certificado activado se comporta exactamente como hoy.

## 2. Objetivos, no objetivos y lo que sería un fracaso

**Objetivos**

1. **Dos tipos de certificado por curso**, participación y aprobación, con criterios que el servidor evalúa.
2. **El participante sabe cuánto le falta** y se entera en cuanto lo obtiene (aviso y correo).
3. **Plantillas por institución con diseños listos** (opción A de los bocetos): estilo, color, logo, firmas y datos que se encienden o apagan, con vista previa.
4. **Emisión automática y manual**, con el certificado congelado al emitirse, regeneración con el mismo código y revocación con motivo.
5. **Verificación pública** por código y QR, sin iniciar sesión.
6. **Gestión por curso** (estado de cada participante, visto bueno, emisión en bloque, exportación) y lista de toda la institución.
7. **Respaldo**: plantillas, configuración y certificados emitidos entran en el respaldo de la institución.

**No objetivos (esta versión)**

- Editor libre de arrastrar y soltar (opción C) y subir arte propio con datos encima (opción B). El usuario eligió A.
- Formato vertical, varias páginas, reverso con temario, otros idiomas distintos del de la institución.
- Vencimiento y recertificación. Se deja el dato preparado (fecha de vencimiento vacía), sin interfaz ni tareas.
- Firma electrónica con valor legal (FirmaEC/.p12), Open Badges 3.0, wallets, Accredible o Credly.
- Descarga de un ZIP con muchos PDF.
- Registro ante el Ministerio del Trabajo u otros entes.
- Restricción por plan de cobro: los certificados están disponibles para todas las instituciones.

**Sería un fracaso**

- Que un cambio de plantilla, de criterios o de contenido del curso altere en silencio certificados ya emitidos.
- Que activar el certificado en un curso ya terminado emita y mande correos a decenas de personas sin que el administrador lo decida.
- Que la página de verificación diga «válido» a un certificado revocado, o muestre la cédula completa.
- Que un código se pueda adivinar o recorrer.
- Que un participante cumpla los criterios y no se entere, o que tenga que pedir al administrador que «le borre» un certificado para recibir uno corregido.
- Que un docente restringido a un paralelo dé el visto bueno o emita certificados a participantes de otro paralelo.
- Que restaurar un respaldo pierda los certificados o deje sus códigos inservibles.

## 3. Ideas que se toman del mercado

Detalle y fuentes en la investigación de mercado. Lo que se adopta:

| Idea | De dónde |
|---|---|
| Participación y aprobación como dos certificados distintos | LearnWorlds; SAE (Ecuador): participación para quien asiste, aprobación con 70/100 |
| Diseños listos, elegir estilo y color, encender o apagar datos | Kajabi, Thinkific, Teachable, Podia |
| Código único, QR y página pública de verificación | Moodle, LearnWorlds, Hotmart, Coursera |
| Regenerar conserva código y fecha | Moodle (Certificate manager) |
| Revocar con motivo sin borrar el registro | LearnWorlds |
| Emisión manual individual y en bloque | Teachable, LearnWorlds |
| «Añadir a LinkedIn» como enlace | LinkedIn Add to Profile (sin integración) |
| Mostrar al estudiante cuánto le falta | Hueco que Open edX reconoce como queja principal |

Y lo que se evita: reotorgar al cambiar requisitos (Canvas), obligar a borrar para reemitir (Docebo, Teachable), medir «tiempo en el curso» por logs (Moodle lo declara impreciso), dejar sin certificado a los matriculados a mano (Canvas Catalog).

## 4. Cuándo se gana un certificado

### 4.1 Tipos

Cada curso activa **participación**, **aprobación** o **ambos**.

- **Participación:** cumple los criterios comunes (§4.2).
- **Aprobación:** cumple los criterios comunes y la **nota mínima** (§4.3).
- **Si ambos están activos, son independientes** (como LearnWorlds): el de participación se emite en cuanto se cumplen los criterios comunes, y el de aprobación se emite además cuando se alcanza la nota. Quien aprueba termina con los dos. Ninguno revoca al otro.

### 4.2 Criterios comunes (se combinan con «y»)

1. **Ítems obligatorios completados.** Cada ítem del curso que hoy cuenta para el avance (vivo y que no es página) lleva una marca **«obligatorio para el certificado»**, encendida por defecto. Se exige que todos los obligatorios estén completados en `item_progress`. Se acepta el completado tal como funciona hoy, incluido el que marca el propio estudiante: es lo que hace el mercado, y el visto bueno del instructor (punto 3) es el resguardo para quien lo necesite. **Es una sola marca:** si el ítem obligatorio es una tarea (`course_item.kind = 'ASSIGNMENT'`), la misma marca la hace entrar en la nota (§4.3).
2. **Asistencia mínima a sesiones en vivo (opcional, por curso).** Porcentaje mínimo de las sesiones del curso a las que el participante **entró al menos una vez**. Cuentan las sesiones ya celebradas (eventos del curso con reunión que llegó a iniciarse) cuya audiencia incluye al participante (todo el curso, su paralelo o su cohorte). Si el curso no tuvo ninguna sesión, el criterio se da por cumplido. **Solo cuentan las sesiones virtuales de la propia plataforma** (reuniones de RealtimeKit) **celebradas desde el despliegue de este frente**: no se reconstruye la asistencia anterior y las clases presenciales o con enlace externo no cuentan (para ellas, el visto bueno del instructor). *Requisitos técnicos:* (a) hoy no queda registrado que una sesión llegó a iniciarse (`meeting.ended` borra `meeting_live_since` y `clearMeeting` borra `event.meeting_id`): hay que guardar, por evento, que se celebró; (b) la entrada se guarda por el identificador de la reunión en RealtimeKit (`event_meeting_join.meeting_id`), que puede cambiar dentro de un mismo evento: tiene que quedar ligada al **evento**. La «asistencia» de V34 (`event_attendance`) es solo la confirmación de que irá: no cuenta.
3. **Visto bueno del instructor (opcional, por curso).** Si está activo, cumplir los demás criterios deja al participante en «Cumple, falta visto bueno» hasta que un instructor lo da. El visto bueno queda registrado (quién y cuándo) y se puede retirar mientras el certificado no se haya emitido.

### 4.3 Nota mínima (solo aprobación)

- Porcentaje mínimo configurable por curso, **70 % por defecto**.
- **Mientras no exista el calificador (frente E):** la nota es la suma de los puntos obtenidos dividida por la suma de los puntos máximos de las **tareas obligatorias** del curso (`assignment_submission.points` sobre `assignment_activity.max_points`; las entregas se buscan por el ítem). **Todas las tareas obligatorias deben estar resueltas:** calificadas, o **sin entrega pasada su fecha de cierre**, que cuenta como **0** (la fecha de corte si la tarea la tiene; si no, la de entrega). Mientras alguna esté entregada sin calificar, o sin entregar y sin fecha vencida, el estado dice «Pendiente de calificación» o «Falta entregar». Una tarea obligatoria sin ninguna fecha deja al participante pendiente hasta que entregue y lo califiquen. *Precisión (2026-11-12, revisión final de la entrega 1):* una tarea obligatoria cerrada sin entrega cuenta como **resuelta** también en el criterio común de ítems obligatorios **de la aprobación** (si no, ese 0 no cambiaría ningún resultado); **para la participación sigue pendiente**, porque quien no entregó no la completó. Un curso de aprobación sin ninguna tarea obligatoria no puede activarse (la configuración lo impide y lo explica).
- **Cuando llegue el calificador**, la nota será su nota final del curso. El diseño debe dejar la fuente de la nota detrás de una sola pieza que se pueda cambiar.
- Esto adelanta lo que la hoja de ruta dejaba para el frente E («condición de nota mínima»), con una regla provisional aprobada por el usuario.

### 4.4 Quién es elegible

Solo las personas con **rol de estudiante** en el curso (como `enrolledStudentIds`, no la regla del avance, que también cuenta a un «Profesor sin edición» matriculado). **Una matrícula vencida o suspendida sigue siendo elegible** (es justo lo que pasa al terminar el curso, cuando llegan las notas); hace falta una consulta de elegibilidad en `enrollment` que no filtre por vigencia. Solo deja de ser elegible quien **ya no tiene matrícula** (se borró); si ya tenía certificado, lo conserva (§6.4).

### 4.5 Cuándo se evalúa

- Cada vez que cambia algo que afecta a un participante: completa un ítem, recibe o cambia una nota, entra a una sesión, recibe o pierde el visto bueno, cambia la configuración del curso.
- Además, un repaso periódico: por si un evento se perdió y porque un ítem pasa a estar vivo con el tiempo (`publishAt`) sin que nada lo avise.
- El estado de cada participante (§8.1) se puede calcular al vuelo para la lista; la emisión automática no debe depender de que alguien abra una pantalla.

### 4.6 Activar en un curso que ya tiene gente que cumple

Al activar un tipo de certificado (o al cambiar criterios de forma que más gente pase a cumplir), **no se emite en masa sin avisar**. Quien ya cumplía en ese momento queda en estado «Cumple» y el administrador ve, por ejemplo, «12 participantes ya cumplen» con la acción «Emitir a todos». La emisión automática actúa para quien pasa a cumplir **después** de activarla.

**Regla general (también para el repaso periódico):** solo se emite sola cuando lo que hizo cumplir a la persona fue **algo sobre esa persona**: completó un ítem, la calificaron, entró a una sesión, recibió el visto bueno, o venció la fecha de cierre de una tarea suya. Un **cambio del personal sobre el curso** (configuración del certificado, quitar la marca «obligatorio», borrar o despublicar un ítem, borrar un evento) nunca emite por sí mismo: quien pasa a cumplir por eso queda en «Cumple» para «Emitir a todos». El constructor decide cómo se guarda lo necesario para distinguir ambos casos.

## 5. Plantillas (opción A: diseños listos)

### 5.1 Dónde viven

En la administración de la institución, «Certificados → Plantillas». La institución puede tener **varias plantillas**; una es la **por defecto**. Cada curso usa la por defecto o elige otra (la misma plantilla sirve para participación y aprobación: el título cambia solo).

### 5.2 Qué se configura

- **Estilo:** uno de los diseños de la plataforma. Se empieza con **4** (por ejemplo: clásico, moderno, sobrio y uno con banda lateral de color); el constructor los diseña.
- **Color de acento.**
- **Logo:** el de la institución (tema) por defecto, o uno propio subido para la plantilla.
- **Firmas:** hasta **3**, cada una con imagen (PNG con transparencia recomendado), nombre y cargo. Puede no haber ninguna.
- **Datos que se encienden o apagan:** horas del curso, fechas del curso, nota (solo se imprime en aprobación), periodo académico, cédula (apagada por defecto).
- **Texto libre corto opcional** (por ejemplo, «Aval: …» o una línea de agradecimiento), una sola línea.
- **Vista previa en vivo** con un participante de ejemplo, en participación y en aprobación.

### 5.3 Lo que siempre aparece

Título según el tipo («Certificado de participación» o «Certificado de aprobación»), nombre del participante, nombre del curso, nombre de la institución, fecha de emisión, código y QR.

- **Nombre:** el nombre visible que fija la institución (ADR-0073: es dato institucional, pensado ya para certificados).
- **Fechas del curso:** inicio y fin del curso (`course.start_at`, `end_at`). Si el curso no las tiene, la línea no se imprime.
- **Formato:** A4 horizontal; textos en el idioma de la institución.
- Nombres o cursos muy largos no pueden salirse del papel: el constructor decide cómo encogen o parten.

### 5.4 Cambiar o borrar una plantilla

Cambiar una plantilla **no toca** los certificados emitidos (§6.2). Una plantilla en uso por algún curso no se borra; se cambia el curso a otra antes. Los certificados emitidos guardan lo necesario para regenerarse aunque su plantilla ya no exista (§6.3).

## 6. Emisión

### 6.1 Cómo se emite

- **Automática:** al pasar a cumplir (§4.5, §4.6), si el curso tiene el tipo activo.
- **Manual por participante:** «Emitir a mano» para quien no cumple en la plataforma (completó fuera, matrícula tardía, caso especial). Pide confirmación, admite una nota interna y queda constancia de quién lo emitió y por qué es manual.
- **En bloque:** a los seleccionados o a «todos los que cumplen».
- **No hay duplicados:** un participante tiene como mucho **un certificado vigente por curso y tipo**. Emitir de nuevo uno revocado crea un certificado nuevo con código nuevo.

### 6.2 Un certificado emitido es una foto

Al emitir se guardan **los datos impresos** (nombre, cédula si va, curso, horas, fechas, nota, institución, periodo, firmas, estilo y color usados) y el **PDF**. Nada de lo que cambie después (plantilla, criterios, contenido, nombre del participante, baja del curso) lo altera por sí solo.

### 6.3 Regenerar

Rehace el PDF con la **plantilla actual del curso** y los **datos actuales del participante**, **conservando el código y la fecha de emisión**. Sirve para corregir el nombre o la cédula, o aplicar un rediseño. Individual y en bloque. Queda registrado quién regeneró y cuándo. La página de verificación muestra siempre la última versión.

### 6.4 Revocar

Con **motivo obligatorio**. Conserva el registro, el código y el PDF (para auditoría), y la verificación pasa a «Revocado el …». Revocar no se deshace: para devolverlo se emite uno nuevo. El participante deja de ver «Descargar» y ve «Revocado». Darse de baja del curso no revoca.

### 6.5 Código y QR

- Código **único en toda la instalación**, aleatorio y no adivinable, legible para dictarlo por teléfono (por ejemplo, 12 caracteres sin letras ambiguas en tres grupos: `K7P3-9QX2-M4TD`). Formato exacto a cargo del constructor.
- El QR apunta a la página de verificación en el dominio de la institución (`https://<institución>/verificar/<código>`).

### 6.6 Avisos

- **Aviso en la aplicación y correo** al emitir (automático, manual o en bloque), con enlace a «Mis certificados». El correo no adjunta el PDF.
- Una emisión en bloque grande usa el carril de correo masivo, igual que la carga masiva de usuarios.
- Regenerar y revocar no mandan correo; revocar sí cambia el estado en «Mis certificados».

## 7. Verificación pública

- Página `/verificar/<código>` en el dominio de la institución, **sin iniciar sesión**, más un formulario `/verificar` para escribir el código.
- **Válido:** institución con su logo, «✓ Certificado válido», nombre, tipo, curso, horas, fechas, fecha de emisión, código, vista del certificado y «Ver PDF».
- **Revocado:** «✕ Revocado el …», los mismos datos de identificación y **sin PDF**. No muestra el motivo.
- **No existe:** «No encontramos ese certificado». No distingue entre «no existe» y «es de otra institución».
- **Cédula:** si la plantilla la imprime, la página muestra solo los **últimos 4 dígitos**.
- Límite de peticiones por IP en el endpoint público, para que nadie recorra códigos.
- La página no se indexa en buscadores.

## 8. Pantallas

### 8.1 El participante

- **En el curso:** un recuadro «Tu certificado de …» con lo que falta: ítems obligatorios pendientes, asistencia actual frente a la mínima, nota actual frente a la mínima o «Pendiente de calificación», «Falta el visto bueno del instructor». Al obtenerlo: «¡Obtuviste tu certificado!» con «Descargar».
- **«Mis certificados»** (en el menú del perfil): lista con curso, tipo, horas y fecha; «Descargar PDF», «Copiar enlace de verificación» y «Añadir a LinkedIn» (enlace de LinkedIn Add to Profile con nombre del certificado, institución, fecha y URL de verificación). Los revocados aparecen como tales, sin descarga.

### 8.2 Gestión en el curso

En Gestionar → «Certificados» (subruta del curso, como «Paralelos»):

- **Configuración:** tipos activos, plantilla, asistencia mínima, nota mínima, visto bueno requerido, y la marca «obligatorio» de los ítems (que también se puede cambiar desde el editor del curso).
- **Lista de participantes** con avance, asistencia, nota y **estado**: en curso, cumple, cumple pero falta visto bueno, emitido (con código), solo participación, revocado.
- **Filtros** por paralelo y estado; **acciones**: dar o retirar visto bueno (individual y en bloque), emitir a mano, emitir a seleccionados o a todos los que cumplen, regenerar, revocar, exportar CSV.

### 8.3 Administración de la institución

«Certificados» en la administración: plantillas (§5) y **lista de todos los emitidos** con búsqueda por código, nombre o curso, filtros por estado y fecha, y exportación CSV.

### 8.4 Quién puede hacer qué

| Acción | Quién |
|---|---|
| Plantillas | Administrador |
| Configurar el certificado de un curso | Quien edita el curso (hoy: administrador y «Profesor») |
| Dar visto bueno, emitir a mano, emitir en bloque, regenerar | Instructores del curso («Profesor» y «Profesor sin edición») y administrador |
| Revocar | Administrador |
| Ver la lista de toda la institución | Administrador |

Un **docente restringido a ciertos paralelos** (modo «Separados», frente B) solo ve y actúa sobre los participantes de sus paralelos. Los permisos concretos (por ejemplo `certificate:manage` y `certificate:issue`) y su concesión a las instituciones existentes por arquetipo quedan para el plan.

## 9. Datos nuevos

- **Horas del curso** («carga horaria»): campo opcional del curso, editable en sus ajustes. Admite medias horas.
- **Cédula o documento del participante:** campo opcional del perfil que **llena la institución** (no el participante), editable por quien gestiona usuarios y como columna nueva de la carga masiva de usuarios (`cedula` / `document`). Texto libre corto (sirve para pasaportes y otros países). El participante lo ve en su perfil, sin editarlo.
- **Marca «obligatorio para el certificado»** por ítem (y por tarea), encendida por defecto.
- **Entrada a una sesión ligada al evento** (§4.2, punto 2).
- **Fecha de vencimiento** en el certificado, siempre vacía en esta versión.

## 10. Casos límite

- **Periodo cerrado (frente B):** aunque el curso esté en solo lectura, se puede dar visto bueno, emitir, regenerar y revocar, y la emisión automática sigue. El certificado suele llegar al final del periodo. La configuración del certificado sí queda bloqueada como el resto del curso.
- **Curso borrado:** sus certificados emitidos se conservan y siguen verificándose (son una foto).
- **Participante borrado o suspendido:** sus certificados siguen verificándose; un borrado de cuenta no debe dejar el certificado sin nombre (está en la foto).
- **Cambia el nombre o la cédula:** el certificado no cambia solo; se regenera.
- **Ítem nuevo obligatorio tras emitir:** no afecta a lo emitido; puede hacer que otros dejen de cumplir.
- **Tarea recalificada a la baja tras emitir el de aprobación:** el certificado no se revoca solo.
- **Institución suspendida:** la **verificación sigue funcionando** (un empleador tiene que poder comprobar el certificado aunque la institución deje de pagar). Hoy `TenantResolver` solo resuelve por dominio las instituciones activas: hace falta una vía para resolver el dominio de una institución suspendida **solo para la verificación pública** (página y endpoint), con la RLS de esa institución, mostrando su nombre y logo. El resto de la institución sigue cerrado. La emisión y la gestión se detienen con la suspensión, como todo lo demás.

## 11. Respaldo

Entran en el respaldo de la institución: plantillas (con sus imágenes de logo y firmas), configuración del certificado de cada curso, marcas de obligatorio, visto bueno, certificados emitidos con su foto y sus PDF (los archivos, como el resto, solo en respaldos «con archivos»). Un respaldo anterior a este frente se restaura sin certificados y lo avisa. Al restaurar, los códigos se conservan; el constructor resuelve qué pasa si un código ya existe en la instalación (por ejemplo, al mover una institución a otra instalación donde ya se restauró).

## 12. Cuándo se puede afirmar que está hecho

1. Un curso con participación activa emite solo, en cuanto un participante completa lo obligatorio, y el participante recibe aviso y correo y lo descarga.
2. Un curso con aprobación al 70 % no emite mientras haya una tarea obligatoria sin calificar y emite al calificarla por encima del mínimo.
3. Con visto bueno requerido, nadie recibe certificado sin que un instructor lo dé.
4. Activar en un curso con gente que ya cumple no manda ni un correo hasta que el administrador pulsa «Emitir a todos».
5. Cambiar la plantilla no cambia ningún PDF emitido hasta regenerar; regenerar conserva el código.
6. El QR de un PDF impreso abre la verificación correcta; un certificado revocado se ve como revocado y sin PDF; un código inventado dice que no existe.
7. Un docente restringido al paralelo A no ve ni emite a participantes del B.
8. Restaurar un respaldo devuelve plantillas y certificados verificables.
9. Todo cumple lo del frente A: 320 px sin desplazamiento horizontal, axe sin violaciones y el presupuesto de peso de cada ruta.

## 13. Límites que se declaran

- El completado marcado por el propio estudiante cuenta para el certificado. El resguardo es el visto bueno.
- La asistencia es «entró al menos una vez», no tiempo de permanencia.
- La nota de aprobación es provisional (promedio de tareas obligatorias) hasta el calificador.
- El PDF no lleva firma electrónica con valor legal: es un documento verificable por código.

## 14. Lo que queda al constructor

- Librería de PDF y de QR (no hay ninguna hoy) y dónde se genera; el PDF se guarda en S3 como archivo privado y se sirve con enlace firmado.
- El diseño exacto de los 4 estilos, fuentes (con tildes y eñes) y cómo encogen los textos largos.
- Formato exacto del código y valores del límite de peticiones.
- En qué módulo vive cada pieza y cómo se evitan ciclos (el avance está en `material`, las notas en `assignment`, la asistencia en `calendar`, la matrícula y los paralelos en `enrollment`).
- Cómo se parte en entregas. Una partición razonable: (1) datos nuevos, criterios, estado del participante y gestión con visto bueno, sin PDF; (2) plantillas, emisión, PDF, verificación, «Mis certificados», avisos y respaldo.
- Rutas concretas, respetando el presupuesto de peso (la ficha del curso está a ~7 KB de su límite: lo nuevo va en subrutas o diálogos diferidos).

## 15. Decisiones tomadas en el diseño (para que el usuario las revise)

### Decidido por el usuario

- Basarse en la experiencia del mercado (2026-11-11).
- Dos tipos (participación y aprobación), criterios de §4, emisión automática y manual, foto al emitir, regenerar con el mismo código, revocar con motivo (2026-11-11).
- Plantillas con diseños listos (opción A); B y C quedan fuera (2026-11-11).
- Plantilla por institución con estilo, color, logo, hasta 3 firmas, datos que se encienden o apagan y vista previa; cada curso elige la suya; A4 horizontal en el idioma de la institución; horas del curso y cédula como datos nuevos (2026-11-11).
- Verificación pública con cédula enmascarada; «Mis certificados» con LinkedIn; recuadro de «cuánto te falta»; gestión por curso y lista de la institución; permisos de §8.4 (2026-11-11).
- Casos límite de §4.6 y §10 y lo que queda fuera (§2) (2026-11-11).
- Tras la revisión del constructor, siguiendo la recomendación: con los dos tipos activos, son independientes y quien aprueba recibe los dos (§4.1); la verificación sigue funcionando con la institución suspendida (§10) (2026-11-11).

### Decidido en el diseño (a cargo de Claude)

- Nota provisional ponderada por puntos y exigencia de que todas las tareas obligatorias estén calificadas (§4.3).
- La asistencia cuenta sesiones ya celebradas de la audiencia del participante y se da por cumplida si no hubo ninguna (§4.2).
- Un certificado vigente por curso y tipo; emitir tras revocar crea uno nuevo (§6.1).
- Regenerar y revocar no mandan correo (§6.6).
- La cédula la llena la institución, texto libre, también por CSV (§9).
- Sin restricción por plan de cobro (§2).
- Una sola marca «obligatorio» para completar y para la nota (§4.2).
- Tarea obligatoria sin entrega pasada su fecha de cierre cuenta 0 y queda resuelta para la aprobación; para la participación sigue pendiente (§4.3).
- Matrícula vencida o suspendida sigue siendo elegible; solo la borrada deja de serlo (§4.4).
- Asistencia: solo sesiones virtuales de la plataforma y desde el despliegue (§4.2).
- Solo emite solo un acto sobre la persona; un cambio del personal sobre el curso deja a los nuevos en «Cumple» (§4.6).

