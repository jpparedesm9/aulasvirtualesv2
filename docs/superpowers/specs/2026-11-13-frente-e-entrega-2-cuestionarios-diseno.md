# Frente E, entrega 2: cuestionarios — diseño

Estado: **aprobada por el usuario el 2026-11-13** («Aprobado, haz el plan»). Decisión en [[0116-cuestionarios-foto-por-intento-y-puerto-comun-de-actividades]]. La revisión del constructor dejó cuatro preguntas y cinco choques con el código; todas se resolvieron por delegación, marcadas «tras la revisión». Entrega anterior: calificador (`2026-11-12-frente-e-calificador-diseno.md`, ADR-0115). Referencia de Moodle: `memory/knowledge/moodle/moodle-cuestionario.md`, `moodle-banco-preguntas.md`, `moodle-motor-preguntas.md`.

## 1. Intención

Los clientes usan Moodle y Aulas Virtuales se presenta como su alternativa eficiente. Hoy la plataforma evalúa solo con tareas y foros: no hay cuestionarios.

Esta entrega permite al docente:
- crear preguntas e importarlas desde Moodle;
- armar cuestionarios con tiempo e intentos;
- que la nota llegue sola al calificador y a los certificados.

Además, el porcentaje de acierto por pregunta es la primera pieza de la didáctica analítica (`memory/context/didactica-analitica.md`, N-04 y N-08).

El sistema es una propuesta que busca **su primer uso real**. Moodle es la referencia y se mejora donde sale barato. Lo que no hace falta para un primer examen real va al backlog.

**Éxito:**
- Un docente que viene de Moodle importa su banco y arma un examen de 40 minutos con preguntas al azar.
- Sus estudiantes lo rinden sin perder respuestas aunque falle la conexión.
- La nota aparece sola en «Calificaciones» y en «Mis notas».
- El docente ve qué preguntas se fallaron más.

## 2. Decisiones del usuario (2026-11-13)

1. **El usuario delega el diseño** del frente E («propón lo que consideres mejor»). Pidió tomar Moodle como referencia, mejorarlo cuando se pueda («si estamos mejorando moodle mucho mejor») y apuntar al primer uso y a ganar experiencia.
2. **Origen de las preguntas:** escritas a mano en la plataforma, más **importación de Moodle (XML y GIFT)**. La generación con IA queda para una entrega posterior.
3. **Alcance:** el diseñador propuso los tipos, el banco por curso, el armado, las reglas, las excepciones por estudiante, la revisión, la recalificación y el informe, y el usuario lo aceptó.
4. **Enfoque A**, elegido por el diseñador por delegación.

### Enfoques considerados

| Enfoque | A favor | En contra | Elegido |
|---|---|---|---|
| **A. Módulo `quiz` propio con el patrón de la tarea.** Ítem del curso con tablas propias; el intento guarda una foto de cada pregunta; la nota se calcula al pedirla. | Logra lo mismo que el versionado de Moodle (editar el banco nunca cambia un intento pasado) con mucho menos andamiaje. Encaja con el material, los permisos y el calificador existentes. | Un modo práctica o unas lecciones futuras tendrán que reutilizar el motor de corrección desde fuera del módulo. | **Sí** |
| B. Copiar la arquitectura de Moodle: banco y motor separados, registro de cada acción y comportamientos como extensiones. | Muy flexible. | Cuesta el doble y no aporta nada al primer uso. | No |
| C. Motor genérico de actividades primero (ADR-0004, nunca construido), con el cuestionario como primera pieza. | Ordena todas las actividades. | Obliga a rehacer tarea y foro, ya en producción, antes de que nadie use un cuestionario. | No |

## 3. Objetivos, no objetivos y anti-objetivos

**Objetivos**
- **Banco de preguntas por curso:**
  - categorías;
  - copia desde otro curso;
  - importación de Moodle XML y GIFT, con informe.
- **Ocho tipos de pregunta** (§5).
- **Cuestionario como actividad del curso** (ítem `QUIZ`):
  - preguntas fijas o al azar de una categoría;
  - barajado de preguntas y de opciones;
  - páginas;
  - fechas, límite de tiempo, intentos, método de nota y clave de acceso opcional;
  - excepciones por estudiante;
  - opciones de revisión.
- **Intento:** autoguardado, tiempo controlado por el servidor y envío automático. Accesible y usable a 320 px.
- **Calificación:** automática, manual para los ensayos y recalificación con vista previa.
- **Informe:** intentos, porcentaje de acierto por pregunta y exportación CSV de resultados.
- **Notas en el calificador y en los certificados** a través de un **puerto común de actividades**, que reemplaza al puerto propio de la tarea (§9).

**No objetivos (E2; van al backlog, §13)**
- Generación de preguntas con IA.
- Banco compartido por toda la institución.
- Navegador seguro (SEB), restricción por IP y ventana emergente segura.
- Modo práctica: respuesta inmediata, varios intentos por pregunta y penalización.
- Preguntas calculadas, «cloze», arrastrar sobre imagen y con unidades.
- Ensayos con archivo adjunto.
- Retroalimentación global por rango de nota.
- Excepciones por paralelo.
- Estadísticas avanzadas (discriminación, coeficientes).
- Exportar a Moodle XML.
- Fórmulas LaTeX (se muestran como texto).
- Intentos sin conexión desde una app.

**Anti-objetivos**
- Que el navegador reciba la respuesta correcta durante el intento.
- Que el reloj del navegador decida el tiempo.
- Que editar una pregunta cambie un intento ya hecho. Solo «Recalificar» lo hace, a pedido y con vista previa.
- Que un estudiante pierda respuestas por un corte de red o por cerrar la pestaña.
- Que un intento quede abierto pasada su hora límite, o que se acepte una respuesta llegada después.
- Que la nota del cuestionario y la del calificador difieran.
- Que un docente vea o califique intentos de personas fuera de sus paralelos.
- Que se abra un intento en un curso de un periodo cerrado.

## 4. Conceptos

- **Banco del curso:** las preguntas del curso, en **categorías** de un solo nivel (p. ej. «Unidad 1», «Fracciones»). Todo banco empieza con la categoría «General».
- **Pregunta:**
  - Tiene tipo, nombre interno, enunciado (HTML con imágenes), puntaje por defecto, retroalimentación general y los datos propios del tipo.
  - Cada edición sube su **versión**.
  - Los intentos **nuevos** usan siempre la versión vigente, igual que en Moodle por defecto. Los intentos ya empezados conservan su foto. *(Decisión del diseñador, tras la revisión.)* Por eso dos estudiantes del mismo examen pueden tener versiones distintas si el docente edita a mitad de examen. Al editar una pregunta que usa un cuestionario con intentos, el editor lo avisa y ofrece «Guardar como pregunta nueva». Para alinear los intentos anteriores está «Recalificar» (§8).
  - Si un cuestionario la usa, no se borra: se **archiva**. Desaparece del banco pero sigue en los cuestionarios que la usan.
  - Una categoría solo se borra si está vacía.
- **Cuestionario:** una actividad del curso. Es un ítem `QUIZ` del material, con publicación, unidad y bloque como cualquier otro ítem, más su configuración y su **estructura**.
- **Estructura:** lista ordenada de **casillas**.
  - Cada casilla es una **pregunta fija** o **«una al azar de la categoría X»**, con su puntaje y su página.
  - «Añadir 5 al azar de X» crea 5 casillas.
- **Nota del cuestionario:** tiene escala propia (por defecto **sobre 10**). La suma de puntos de las casillas se reescala a ella, y ese es el máximo de la columna en el calificador.
- **Intento:** una vez que una persona rinde el cuestionario. Al empezar quedan fijados:
  - las preguntas que tocan, incluidas las de azar;
  - el orden de preguntas y opciones;
  - una **foto de cada pregunta** tal como se mostró, con su clave;
  - la **hora límite**.
- **Excepción:** para una persona concreta, cambia la apertura, el cierre, el límite de tiempo o el número de intentos. Un campo vacío hereda lo general.

## 5. Tipos de pregunta y corrección

La corrección es una **función pura por tipo**: recibe la foto de la pregunta y la respuesta, y devuelve una fracción entre 0 y 1. Los puntos de la casilla son esa fracción por su puntaje. Se prueba con casos de referencia de Moodle.

| Tipo | Datos | Corrección |
|---|---|---|
| **Opción múltiple, una respuesta** | Opciones con fracción (−100 % a 100 %) y retroalimentación por opción; barajar sí/no | La fracción de la opción elegida, nunca menos de 0 |
| **Opción múltiple, varias respuestas** | Igual que la anterior | Suma de las fracciones elegidas, acotada a [0, 1] |
| **Verdadero o falso** | Respuesta correcta y retroalimentación de cada lado | 1 o 0 |
| **Respuesta corta** | Respuestas aceptadas con fracción; comodín `*`; distinguir mayúsculas (por defecto no); **ignorar tildes** (por defecto no) | La primera respuesta aceptada que coincide; los espacios se normalizan |
| **Numérica** | Respuestas con fracción y **margen absoluto** | Acepta coma o punto decimal; vale la primera respuesta dentro del margen |
| **Emparejar** | Pares enunciado–respuesta y respuestas distractoras | Aciertos / enunciados |
| **Ordenar** | Elementos en su orden correcto | Elementos en su posición correcta / total |
| **Ensayo** | Límite de palabras opcional y guía para quien califica | Manual: «por calificar» hasta que alguien pone los puntos |

Además está el **texto informativo**: sin respuesta ni puntaje, para lecturas o contexto antes de un grupo de preguntas.

*Mejoras sobre Moodle (decisión del diseñador):*
- La respuesta corta puede ignorar tildes.
- La numérica acepta coma decimal.
- La nota se calcula al enviar, sin esperar a una tarea de fondo.

## 6. Configuración y armado

- **Fechas:** apertura y cierre, ambas opcionales. El cierre es duro: no hay entrega tardía.
- **Límite de tiempo** (opcional, en minutos):
  - **Hora límite** = la menor entre «inicio + límite» y el cierre.
  - Al llegar a ella, el intento **se envía solo** con lo guardado.
  - *Decisión del diseñador:* en Moodle el intento puede quedar «abandonado» y la nota perderse. Aquí nunca se pierde.
- **Intentos:** 1 (por defecto), de 2 a 10, o ilimitados.
- **Método con varios intentos:** la más alta (por defecto), el promedio, el primero o el último. Solo cuentan los intentos calificados.
- **Clave de acceso** (opcional): el docente la ve y la dicta en el aula; se pide al empezar.
- **Páginas:** todas en una, una por página, o saltos manuales en la estructura. La navegación entre páginas es libre.
- **Barajar:** el orden de las preguntas y, en cada pregunta que lo permita, el de sus opciones.
- **Revisión:** decide qué ve el estudiante en dos momentos, **al terminar el intento** y **después del cierre**:
  - la nota;
  - qué respondió bien o mal;
  - la respuesta correcta;
  - la retroalimentación.

  Por defecto: al terminar, solo la nota; después del cierre, todo.
  - *Decisión del diseñador:* la nota se ve como muy tarde al cierre, para que la nota oficial nunca quede oculta para siempre (§9).
  - «Nota solo después del cierre» exige una fecha de cierre; sin ella, la opción no se puede elegir. *(Decisión del diseñador, tras la revisión.)*
- **La estructura se bloquea con el primer intento real:**
  - Bloqueado: añadir, quitar o cambiar casillas o puntajes.
  - Sigue editable: fechas, tiempo, intentos, revisión y nota del cuestionario.
  - Cambiar la escala de la nota reescala sola, porque la nota se calcula al pedirla.
  - Para corregir una clave mal puesta en intentos ya hechos está «Recalificar» (§8).
- **Vista previa:** el personal puede rendir el cuestionario como lo vería el estudiante. Esos intentos no cuentan para nada y se borran solos.

## 7. El intento

**Empezar.** Se comprueba, en orden:
1. Es estudiante matriculado y activo.
2. El ítem está visible.
3. El periodo del curso no está cerrado (`requireWritable`).
4. La ventana está abierta, con su excepción.
5. Le quedan intentos.
6. La clave es correcta.

Si ya tiene un intento en curso, lo **retoma**; nunca hay dos a la vez.

Preguntas al azar:
- Se eligen entre las **no archivadas** de la categoría, sin repetir dentro del intento.
- Se prefieren las que la persona vio menos en intentos anteriores.
- Si la categoría no tiene suficientes, el intento no empieza. El docente ve este aviso en la estructura antes de publicar.

**Responder.**
- Cada respuesta se guarda sola en el servidor: al cambiar, tras una pequeña espera.
- Cada pregunta lleva un **número de secuencia**, para que una pestaña vieja no pise una respuesta más nueva.
- Si falla la red, la respuesta queda en el navegador y se reenvía; la pantalla avisa «Sin guardar».
- Se puede **marcar una pregunta para revisar**.

**Tiempo.**
- El servidor da la hora límite y la hora actual; el contador del navegador solo las muestra.
- Avisos accesibles a los 5 minutos y a 1 minuto del final.

**Terminar.**
- Un resumen muestra cuántas preguntas quedan sin responder; al confirmar, se envía.
- El envío es idempotente y se corrige en el acto.
- Con ensayos, el intento queda **«por calificar»**.

**Envío automático.**
- Una tarea periódica de cada minuto envía los intentos vencidos, usando el índice por hora límite.
- Además, toda lectura de un intento vencido lo envía antes de responder.

**Periodo académico cerrado a mitad de examen** *(decisión del diseñador, tras la revisión)*:
- Desde el cierre del periodo, el estudiante ya no puede guardar ni enviar (409, como toda escritura de ADR-0109).
- Los intentos en curso de ese curso **se envían solos con lo guardado**. La tarea periódica los envía aunque el curso esté cerrado. Es la única excepción de este módulo a «las tareas automáticas saltan los cursos cerrados»: no cambia nada que el estudiante no haya guardado ya, y evita intentos abiertos para siempre.

**Revisar.** Se aplican las opciones de revisión del momento. El servidor arma la vista y nunca manda lo que no toca mostrar.

## 8. Calificación manual, recalificación, informe y excepciones

**Calificar ensayos** (`assignment:grade`, limitado a sus paralelos):
- Lista de respuestas «por calificar», por pregunta o por intento.
- Se ponen puntos (hasta 2 decimales, entre 0 y el puntaje) y un comentario.
- Corregir a mano una pregunta automática también es posible; queda en el historial.

**Recalificar** (`course:update`), sobre una pregunta del cuestionario:
- Vuelve a corregir las respuestas guardadas con la **versión actual** de la pregunta.
- Primero muestra una **vista previa** («12 intentos cambian; 3 bajan de nota»).
- Al confirmar, actualiza la foto de la clave en esos intentos y deja el cambio en el historial.
- Solo se puede si la pregunta conserva el mismo tipo y las mismas opciones. Si cambió la cantidad de opciones, se explica por qué no.
- **Una respuesta calificada a mano no cambia al recalificar.** La vista previa la cuenta aparte («2 no cambian: calificadas a mano»). *(Decisión del diseñador, tras la revisión; Moodle hace lo mismo.)*

**Informe** (`assignment:grade`, por paralelo):
- Tabla de intentos: persona, número, estado, inicio, duración y nota. Filtros por paralelo y por estado.
- **Porcentaje de acierto por pregunta** (fracción media). En opción múltiple, además, cuántos eligieron cada opción.
- Exportación CSV de resultados (persona, intento, nota y puntos por pregunta), con el formato del CSV del calificador: separador `;`, coma decimal y BOM.

**Excepciones por estudiante** (`course:update`):
- Lista de personas con su apertura, cierre, tiempo e intentos propios.
- Si una excepción cambia el cierre, también cambia cuándo vence esa persona en el calificador.

## 9. Calificador, certificados y el resto de la plataforma

**Puerto común de actividades** *(decisión del diseñador)*:
- El calificador deja de depender de `assignment.AssignmentGradeSource` y pasa a un puerto propio que implementa cada actividad; Spring inyecta la lista. La tarea y el cuestionario son las dos primeras implementaciones.
- El puerto conserva lo que hoy da la tarea:
  - columnas: id, título, máximo, vencimiento, visible y **tipo**;
  - celdas por persona, en lote, con estado `PENDING`, `SUBMITTED`, `GRADED` o `MISSED`.
- Las seis piezas del calificador que hoy leen la tarea pasan a leer el puerto. Lo mismo las fechas de cierre que usan los certificados (`CourseGrades.closedBetween`).

**Estado de la celda de un cuestionario para una persona:**
- `GRADED`: tiene intentos enviados y ninguno «por calificar». Su nota sale del método y se escala al máximo.
- `SUBMITTED`: algún intento enviado espera calificación manual. Cuenta como entrega sin calificar, así que **impide cerrar el bloque**, igual que una tarea.
- `PENDING`: sin intentos enviados y aún abierto para esa persona, incluido un intento en curso.
- `MISSED`: cerrado para esa persona (por su cierre propio o el general) sin intentos enviados. Vale 0. Sin fecha de cierre nunca es `MISSED`.

**Nota visible para el estudiante** *(decisión del diseñador, rehecha tras la revisión para encajar con E1)*:
- La ocultación es **por columna, no por persona**. Si la revisión dice «nota después del cierre», la **columna entera** del cuestionario queda oculta para los estudiantes hasta el **cierre general**. Hasta entonces no entra en «Mis notas» ni en la **nota oficial**, igual que hoy una columna manual no publicada.
- Cuando llega el cierre general, la columna pasa a visible sola. Por eso el puerto da, por columna, **desde cuándo la ven los estudiantes** («siempre» o «desde el cierre»).
- Así el certificado nunca usa una nota que el estudiante no ve (regla de E1).
- La cuadrícula del docente la muestra siempre.
- Quien tiene una excepción con cierre posterior ve la columna como todos, pero su celda sigue `PENDING` mientras no envíe.

**Colocación en el libro:** igual que la tarea, según la fecha de cierre.

**Cerrar un bloque o el curso con cuestionarios** *(decisión del diseñador, tras la revisión)*:
- **No se puede cerrar** si en el bloque hay un cuestionario **todavía abierto para alguien**: cierre general futuro, una excepción con cierre futuro o un intento en curso. Se listan, igual que las entregas sin calificar.
- Tampoco si hay intentos «por calificar» (estado `SUBMITTED`).
- Un cuestionario **sin fecha de cierre** no impide cerrar: como las tareas sin fecha, sus celdas sin intentos cuentan 0 en la foto. El aviso de celdas vacías lo menciona.
- En el cierre por periodo de toda la institución, el informe añade «cursos con cuestionarios abiertos».

**Certificados:**
- El evaluador deja de preguntar «¿es una tarea?». Pregunta al puerto si el ítem está **resuelto** para la aprobación (`GRADED` o `MISSED`) y si está **participado** (algún intento enviado).
- Un cuestionario cerrado sin intentos cuenta como hecho para aprobar, no para participar (ADR-0112).
- Toda nota nueva o cambiada (intento corregido, ensayo calificado, recalificación) publica un evento del cuestionario que encola la revisión de esa persona, como `AssignmentGraded`.
- **Todos los lugares de certificados que hoy solo miran tareas pasan a mirar actividades calificables (tarea o cuestionario):** el evaluador (`exemptActivityItems`, `missedAtCourseClose`), la validación de `CertificateService.configure` (`CERTIFICATE_NO_GRADED_ITEMS`: un curso con solo cuestionarios debe poder exigir aprobación) y el conteo de la vista de ajustes.
- **Barrido de cierres:** al llegar el cierre de un cuestionario se encola la revisión de **todas las personas matriculadas**, también las que rindieron, porque su nota acaba de volverse visible. Las excepciones generan su propio cierre **por persona**. Por eso la unidad del barrido (`CourseGrades.closedBetween` y su cursor) pasa de «(curso, ítem)» a «(curso, ítem, persona opcional)».

**Progreso:** el primer intento enviado completa el ítem (`ProgressRecorder.activityParticipated`).

**Calendario:** fuente de vencimientos con la fecha de cierre (tipo `QUIZ`).

**Avisos** (la persona puede desactivarlos):
- `quiz.graded`: la nota de un intento queda lista tras calificar ensayos o recalificar.
- `quiz.reminder`: 24 h antes del cierre, a quien no tiene intentos enviados.

**Borrar el ítem** borra sus intentos y su configuración; el banco no se toca.

**Respaldo:** todas las tablas nuevas, con su `BackupContributor`.

## 10. Pantallas

**Banco del curso** (`/courses/{id}/questions`, `course:update`):
- Categorías a la izquierda; lista de preguntas con búsqueda y filtro por tipo.
- Un editor por tipo, con el mismo editor y la misma limpieza de HTML que las páginas.
- Vista previa de la pregunta.
- **Importar** (Moodle XML o GIFT):
  - Primero una **vista previa**: cuántas preguntas por tipo y cuáles se omiten, con su motivo. Después se confirma.
  - Las categorías del archivo se crean como categorías del banco, con el nombre de la ruta (`Unidad 1 / Fracciones`).
  - Las imágenes incrustadas se guardan como archivos.
- **Copiar desde otro curso:** lista los cursos donde la persona tiene `course:update`. Se copian preguntas sueltas o categorías enteras.

**Crear el cuestionario:** «Agregar → Cuestionario» en cualquier bloque de una unidad. Se propone el bloque «Evaluación».

**Editar el cuestionario** (en el aula, como la tarea), con tres pestañas:
- **Configuración.**
- **Preguntas:**
  - añadir desde el banco, crear una nueva (se guarda en el banco) o añadir N al azar de una categoría;
  - puntajes, saltos de página y orden;
  - suma de puntos y aviso de categorías con pocas preguntas.
- **Resultados:** informe, calificar, recalificar, excepciones y CSV.

**Estudiante en el aula:**
- Fechas, tiempo, intentos usados y restantes, método y la mejor nota visible.
- Lista de sus intentos, con enlace a cada revisión.
- Botón «Comenzar» o «Continuar».
- Si hay límite de tiempo, antes de empezar se avisa de que el tiempo corre aunque cierre la ventana.

**Pantalla del intento** (ruta propia, cargada aparte para no pesar en el aula):
- Las preguntas de la página.
- Panel de navegación (respondida, sin responder, marcada) y contador.
- Estado de guardado.
- «Terminar intento», con resumen.
- Se usa solo con teclado y con lector de pantalla. A 320 px, el panel se pliega y el contador queda fijo arriba.

**Revisión del intento:** la misma pantalla en solo lectura, según las opciones de revisión.

## 11. Permisos (sin capacidades nuevas)

- **Rendir:** estudiante matriculado que no edita ni califica el curso.
- **Banco, crear y editar cuestionarios, excepciones y recalificar:** `course:update`.
- **Informe, calificar ensayos y exportar resultados:** `assignment:grade` («Calificar»), limitado a sus paralelos (`CourseGroups`). Un docente restringido recibe 404 al pedir una persona que no ve.
- **Ver el libro:** sin cambios (`grades:viewall`).
- **Vista previa:** quien edita o califica.

## 12. Datos (migración V56, `-- compat: additive`)

Tablas nuevas. Cada una lleva `tenant_id`, tiene la RLS forzada, se añade a `RlsInvariantTest` y entra en el respaldo.

| Tabla | Contenido |
|---|---|
| Categorías del banco | Curso, nombre, posición |
| Preguntas | Curso, categoría, tipo, nombre, enunciado, puntaje por defecto, retroalimentación general, datos del tipo (`jsonb`), versión, archivada, origen (manual, importada, copiada), autor, fechas |
| Cuestionario (1:1 con `course_item`) | Fechas, límite, intentos, método, nota máxima, clave, barajar, páginas, revisión (`jsonb`) |
| Casillas | Cuestionario, posición, página, pregunta fija **o** categoría al azar, puntaje |
| Excepciones | Cuestionario, persona, campos opcionales |
| Intentos | Cuestionario, persona, número, estado (`IN_PROGRESS`, `SUBMITTED`, `NEEDS_GRADING`, `GRADED`), vista previa, inicio, hora límite (indexada), envío, puntos y máximo |
| Preguntas del intento | Intento, posición, página, pregunta y versión, **foto** (`jsonb`, con la clave), orden de opciones, respuesta (`jsonb`), secuencia, guardado, marcada, fracción, puntos, comentario, quién y cuándo calificó |
| Historial de calificación | Solo crece: calificación manual y recalificación, con antes, después, quién y cuándo |

**Cambios en lo que ya existe:**
- `QUIZ` en las dos restricciones de tipo de `course_item` y en `ItemKind` (backend y frontend). `ItemKind.isActivity()` incluye `QUIZ`, y `ItemBlock.defaultFor(QUIZ)` es `ASSESSMENT` («Evaluación»).
- El puerto del calificador gana, por columna, «desde cuándo la ven los estudiantes». `CourseBook` (vista oficial) y la foto de `ClosingService` lo respetan.
- Un propósito de archivo nuevo para las imágenes de preguntas.
- `MaterialController` rechaza `QUIZ` en la creación genérica, como hace con la tarea.

La nota del cuestionario por persona **no se guarda**: se calcula al pedirla a partir de los intentos, igual que los totales del calificador.

## 13. Backlog que este diseño deja anotado

- Generación de preguntas con IA desde el material del docente (borradores que el docente revisa).
- Banco compartido por la institución; exportar a Moodle XML.
- Modo práctica (respuesta inmediata, varios intentos por pregunta) y refuerzo condicionado.
- Tipos: calculadas, «cloze», arrastrar, con unidades; ensayo con adjuntos.
- Fórmulas LaTeX.
- Excepciones por paralelo; retroalimentación global por rango.
- Navegador seguro y restricción por IP.
- Estadísticas avanzadas.
- Aviso al docente de ensayos por calificar.

## 14. Rendimiento

- **Inicio de examen:** 45 personas pueden empezar en el mismo minuto. Empezar es una transacción corta (elegir preguntas y escribir la foto), sin llamadas externas.
- **Autoguardar:** una sola actualización por respuesta.
- **Presupuesto de ADR-0006:** ≤ 10 consultas por lectura. La cuadrícula del calificador hace **una consulta por fuente** de actividades.
- **Frontend:** el intento vive en su propia ruta. A la página del curso le queda menos de 1 KB de su presupuesto de 322 KB (`frontend/scripts/check-bundle.mjs`), así que **todo** lo del cuestionario que viva en ella (el diálogo «Agregar → Cuestionario», el panel del aula y las pestañas de edición) se carga aparte con `React.lazy`, como el de la tarea.

## 15. Pruebas que deben existir

- **Corrección por tipo:** fracciones negativas, varias respuestas acotadas, comodín y tildes, coma decimal y margen, emparejar con distractores, ordenar con acierto parcial y casos de referencia de Moodle.
- **Importación:** un archivo Moodle XML y uno GIFT de ejemplo, con todos los tipos soportados y algunos no soportados; el informe debe ser exacto. También imágenes incrustadas y categorías por ruta.
- **Intento:**
  - azar sin repetición, y con pocas preguntas;
  - retomar en vez de duplicar;
  - secuencia que rechaza lo viejo;
  - envío automático por tarea periódica y por lectura;
  - respuesta llegada después de la hora límite (rechazada);
  - clave;
  - excepciones;
  - periodo cerrado;
  - la clave nunca sale en la respuesta del intento.
- **Nota:** los cuatro métodos; ensayos pendientes; reescalar al cambiar la nota máxima; «nota después del cierre» en la vista del estudiante y en la nota oficial.
- **Recalificación:** vista previa exacta, aplicar, rechazo por opciones distintas e historial.
- **Calificador:**
  - columnas del cuestionario junto a las tareas, y sus estados;
  - columna oculta hasta el cierre general y visible después, sin intervención;
  - cerrar un bloque rechazado por ensayos por calificar, por un cuestionario abierto o por una excepción con cierre futuro;
  - cuestionario sin fecha que cuenta 0 al cerrar;
  - **las pruebas de E1 siguen pasando con el puerto común**.
- **Certificados:**
  - aprobación y participación con cuestionarios;
  - curso con solo cuestionarios aceptado en la configuración;
  - barrido al cierre que revisa también a quien rindió;
  - cierre por persona con excepción;
  - cursos solo con tareas con el mismo resultado que hoy.
- **Periodo cerrado a mitad de examen:** el guardado se rechaza y el intento se envía solo con lo guardado.
- **Versiones:** un intento nuevo usa la versión editada y uno ya empezado conserva su foto; una respuesta calificada a mano no cambia al recalificar.
- **Permisos:** paralelos; 404 por persona no visible; estudiante que también edita; vista previa que no cuenta.
- **e2e:**
  1. El docente importa un GIFT y arma un cuestionario con azar y tiempo.
  2. El estudiante lo rinde, recarga a mitad sin perder nada, y el intento se envía solo al vencer.
  3. El docente califica un ensayo.
  4. La nota aparece en el calificador y en «Mis notas».
  5. Recalificación.
  6. 320 px y axe en cada pantalla.

## 16. Lo que queda al constructor

- Nombres de tablas, columnas y endpoints, y la forma exacta del puerto común.
- La forma del `jsonb` de cada tipo y de la respuesta.
- Los analizadores de GIFT y de Moodle XML (con una biblioteca o a mano), siempre que cumplan las pruebas de §15.
- La espera del autoguardado y el almacenamiento local del navegador.
- Cuánto vive un intento de vista previa antes de borrarse.
- El diseño visual dentro del sistema de diseño.
