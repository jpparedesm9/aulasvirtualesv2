# Frente B: administración académica (diseño)

Fecha: 2026-11-10 · Estado: **aprobada por el usuario (2026-11-10)**, tras la revisión de un constructor independiente · Hoja de ruta: `docs/superpowers/specs/2026-11-10-requisitos-tecnicos-hoja-de-ruta.md` (tarjeta 6) · ADR: [[0105-hoja-de-ruta-de-requisitos-tecnicos-y-calificador-primero]]

## 1. Para qué

La tarjeta dice: «Administración: carga masiva de usuarios (CSV), matrícula por paralelo, respaldos y año lectivo». Hoy la plataforma tiene cohortes, matrícula por cohorte, importación CSV de matrículas de cuentas que ya existen y respaldo por institución. No tiene paralelos, ni periodo o año lectivo, ni un CSV que cree usuarios, y el respaldo deja fuera el progreso y las entregas.

Este frente cierra esa tarjeta. Al terminar, un administrador puede montar un periodo completo en una tarde: crea el periodo, sube un archivo con sus estudiantes y docentes, y cada persona queda con su cuenta, en su cohorte, en sus cursos y en su paralelo.

**La plataforma no es solo para colegios.** También la usan instituciones que dictan cursos sueltos. Por eso nada de este frente es obligatorio: un curso sin paralelos y sin periodo funciona exactamente como hoy.

## 2. Objetivos, no objetivos y lo que sería un fracaso

**Objetivos**

1. **Paralelos dentro del curso.** Un curso tiene un solo contenido y varios paralelos. Cada estudiante pertenece a uno; un docente puede atender uno, varios o todos.
2. **Separación configurable por curso.** Cada curso decide si sus docentes ven todos los paralelos o solo los suyos.
3. **Periodo académico opcional** (año lectivo, semestre o convocatoria). Cerrar un periodo deja sus cursos en solo lectura.
4. **Carga masiva por CSV que crea cuentas** y, en la misma carga, las deja en su cohorte, sus cursos y su paralelo, con vista previa e informe por fila.
5. **El respaldo de la institución incluye el progreso y las entregas con su nota.**

**No objetivos**

- Foro por paralelo. En esta entrega el foro del curso sigue compartido por todos los paralelos (decidido con el usuario, 2026-11-10); es la segunda entrega natural.
- Agrupamientos (conjuntos de paralelos por actividad) y modo de paralelos distinto en cada actividad. El modelo no los impide.
- Clonar o reiniciar un curso para el periodo siguiente (ADR-0008, propuesta).
- Sincronización con un sistema académico externo (SCIM, LDAP, API). El CSV es la única vía de entrada masiva.
- Calificador. La nota sigue viviendo en la entrega de la tarea; el filtro por paralelo se aplica donde hoy se califica.
- Restricciones de acceso al contenido por paralelo («esta unidad solo la ve el paralelo B»).

**Sería un fracaso**

- Que un curso sin paralelos se comporte distinto que hoy, o que una institución que no usa periodos tenga que crear uno.
- Que un docente asignado solo al paralelo A pueda ver o calificar entregas del paralelo B en un curso con paralelos separados.
- Que una carga de 1500 usuarios pierda correos de bienvenida sin que nadie se entere, o deje la institución por encima del tope de su plan.
- Que la vista previa diga una cosa y la carga haga otra.
- Que restaurar un respaldo devuelva los cursos pero no las notas.

## 3. Ideas que se toman de Moodle

Fuente: `memory/knowledge/moodle/moodle-grupos-cohortes-restricciones.md`, `moodle-admin-tools-catalogo.md` y `memory/knowledge/matricula-moodle-vs-plataforma.md` (que ya marca «grupos y matrícula a grupo» como siguiente fase).

| Idea de Moodle | Qué se hace aquí |
|---|---|
| Cohorte = colectivo de la institución; grupo = sección dentro de un curso. No se mezclan | El paralelo es una entidad del curso. La cohorte sigue como está |
| Modo de grupos del curso: sin grupos, visibles, separados | `course.group_mode` con esos tres valores. Sin modo por actividad |
| La pertenencia a un grupo exige estar matriculado | Igual: se valida al añadir y se limpia al quedar sin matrícula |
| Cada pertenencia guarda quién la gestiona (`component`, `itemid`) | `source_type` y `source_id`: lo que puso un método de matrícula no se edita a mano ni lo pisa una edición manual |
| La matrícula por cohorte puede «añadir al grupo X» | `enrol_method.group_id` para los métodos de cohorte y de auto-matrícula |
| `tool_uploaduser`: CSV, vista previa, ejecución en segundo plano, informe por fila | Igual, reutilizando el contrato de vista previa de la importación de matrículas |
| Permiso `accessallgroups` para ver todos los grupos | `group:access_all`, pero la regla base es la asignación del docente (§4.3) |
| Moodle no tiene «año lectivo»: usa categorías y fechas | Aquí sí hay entidad de periodo, porque la tarjeta la pide y porque «solo lectura al cerrar» necesita un sitio donde vivir |

## 4. Paralelos

### 4.1 Modelo

- `course_group(id, tenant_id, course_id, name, id_number, description, sort_order, created_at)`. Nombre único por curso sin distinguir mayúsculas; `id_number` opcional y único por curso (clave para el CSV).
- `course_group_member(id, tenant_id, group_id, course_id, user_id, source_type, source_id, added_at)`, único por `(group_id, user_id)`. `source_type` es `MANUAL` o `ENROL`; con `ENROL`, `source_id` es el método de matrícula que la creó.
- `course.group_mode`: `NONE` (por defecto), `VISIBLE` o `SEPARATE`.
- `enrol_method.group_id` (opcional, `ON DELETE SET NULL`): paralelo de destino de los métodos `COHORT` y `SELF`.
- `event.group_id` y `event_series.group_id` (opcionales, `ON DELETE SET NULL`): un evento de curso puede dirigirse a un paralelo.

Todas las tablas nuevas siguen la convención de la casa: `tenant_id`, RLS forzada con `tenant_isolation`, migración `-- compat: additive` y alta en `RlsInvariantTest` y en el respaldo (§7).

### 4.2 Reglas

1. **Pertenecer exige matrícula.** Solo se añade a un paralelo a quien tiene una matrícula en el curso. Una persona puede tener varias matrículas en el mismo curso (una por método): sus pertenencias se borran cuando desaparece **la última**, por cualquier camino (baja manual, salida de la cohorte, borrado del método o de la cohorte, caducidad con baja). Una matrícula **suspendida o fuera de fechas no borra** la pertenencia: la persona deja de contar y de verse mientras no tenga una matrícula vigente, y vuelve a su paralelo al reactivarse.
2. **Un estudiante, un paralelo por curso.** Añadir a un estudiante a un segundo paralelo lo mueve. Quien tiene un rol docente en el curso puede estar en varios. *(Decisión del diseño, no del usuario: simplifica filtros, CSV e informes. Moodle permite varios.)*
3. **Lo que puso un método no se toca a mano.** Una pertenencia con `source_type = ENROL` solo cambia cuando cambia su origen: el miembro sale de la cohorte, se cambia el paralelo de destino del método o se borra el método. Es la misma protección que ya tienen las matrículas por cohorte. Si la persona conserva otra matrícula en el curso (por ejemplo, una manual), sigue en el curso pero **sin paralelo**.
   - **Dos métodos que apuntan a paralelos distintos** para el mismo estudiante: gana el método con menor orden (`enrol_method.sort_order`); el otro no crea pertenencia. La pantalla de métodos y el informe del CSV lo avisan. *(Decisión del diseño: regla fija y repetible, para que el repaso periódico llegue siempre al mismo resultado.)*
   - **El repaso periódico** que ya reconcilia las matrículas por cohorte reconcilia también el paralelo de destino: un cambio de destino que falle a medias se corrige solo.
4. **Borrar un paralelo** borra sus pertenencias, deja sin paralelo de destino a los métodos y sin paralelo a los eventos (que pasan a ser de todo el curso). Pide confirmación con el número de miembros.
5. **Un curso con `group_mode = NONE`** puede tener paralelos creados: sirven como filtro y como destino del CSV, pero nadie queda restringido.

### 4.3 Quién ve a quién

La regla base es la **asignación**, no el rol:

| Quién | `NONE` | `VISIBLE` | `SEPARATE` |
|---|---|---|---|
| Docente sin paralelo asignado | Todo el curso | Todo, con filtro | Todo, con filtro |
| Docente asignado a uno o varios | Todo el curso | Todo; el filtro arranca en sus paralelos | **Solo sus paralelos** |
| Quien tiene `group:access_all` (administrador) | Todo | Todo | Todo |

**«Docente», con precisión:** quien tiene una matrícula vigente en el curso con un rol de arquetipo docente (`EDITING_TEACHER` o `TEACHER`; hoy, los roles «Profesor» y «Profesor sin edición»). La restricción por paralelo se aplica **solo** a esas personas y solo si están asignadas a algún paralelo. Quien llega al curso por un permiso de más arriba (administrador, gestor de una categoría) no es «docente» para esta regla y ve todo.

Un docente único que atiende todos los paralelos no necesita asignación: ve todo. *(Decisión del diseño: restringir por rol, como hace Moodle con `accessallgroups`, no encaja aquí porque los permisos de ver y de calificar están repartidos de otra forma. La asignación lo resuelve sin tocar los roles.)*

**Calificar deja de ir atado a editar** (decidido por el usuario, 2026-11-10). Hoy no existe un permiso de calificar: califica quien puede editar el curso (`course:update`), así que «Profesor sin edición» ve a los participantes pero no puede calificar, y cualquiera que califica puede además cambiar el contenido que comparten todos los paralelos. Esta entrega crea el permiso `assignment:grade`:

- Listar entregas, ver una entrega, calificar, devolver y ver el contador de pendientes pasan a exigir `assignment:grade` en el curso, no `course:update`.
- Crear y configurar la tarea (enunciado, fechas, puntos) sigue exigiendo `course:update`.
- Quien puede calificar no entrega: la regla actual «entrega quien está matriculado y no puede editar» pasa a «…y no puede calificar».
- Por defecto lo reciben `admin`, `teacher` y `assistant`. En las instituciones que ya existen, una migración lo concede a esos tres roles, de modo que nadie que hoy califica deja de poder hacerlo.

Con esto una institución puede tener docentes de paralelo como «Profesor sin edición»: ven y califican a los suyos sin poder tocar el contenido común.

Riesgo aceptado: en `SEPARATE`, un docente recién matriculado ve todo el curso hasta que se le asigna un paralelo. La pantalla de paralelos lo avisa: «Docentes sin paralelo asignado ven todos los paralelos».

**Estudiantes.** Hoy un estudiante no ve la lista de participantes. Para él, el paralelo solo cambia dos cosas en esta entrega: ve su paralelo en la cabecera del curso y recibe los eventos dirigidos a su paralelo. El foro sigue compartido.

### 4.4 Dónde se aplica

| Pantalla o servicio | Qué cambia |
|---|---|
| Participantes del curso (`GET /courses/{id}/participants`) | Columna «Paralelo», filtro por paralelo y por «sin paralelo», acción «Mover a paralelo» (una persona o varias). En `SEPARATE`, un docente asignado solo recibe a los de sus paralelos. Hoy la lista devuelve una fila por matrícula, no por persona: el paralelo, «mover» y los contadores se calculan **por persona** |
| Entregas y calificación (`/courses/{id}/assignments/{itemId}/submissions`) | Filtro por paralelo. En `SEPARATE`, listar, ver y calificar a alguien de otro paralelo responde 404. El contador de «pendientes de calificar» cuenta solo lo visible para quien mira |
| Avance de los participantes (`GET /courses/{id}/progress/participants`) | Filtro por paralelo, con el mismo alcance que la lista de participantes |
| Participación del foro (informe y su CSV, que son por cada foro de actividad) | Filtro por paralelo, con el mismo alcance. El foro en sí no cambia |
| Calendario | El diálogo de evento de un curso con paralelos ofrece «Dirigido a: todo el curso / paralelo X». `EventAudience` (el único sitio que decide la audiencia, también para avisos, recordatorios y el calendario suscrito) añade la regla: con paralelo, solo sus miembros y los docentes que lo ven. Un evento va a una cohorte **o** a un paralelo, nunca a los dos |
| Matricular a mano y editar matrícula | Selector de paralelo |
| Métodos de matrícula (pantalla que exige `enrol:config`) | Paralelo de destino en cohorte y auto-matrícula |
| Importación CSV de matrículas del curso (la que ya existe) | Columna opcional `paralelo` / `group` |
| Ajustes del curso | «Paralelos: no separar / visibles / separados», con una frase que explica cada opción |
| Curso → pestaña nueva «Paralelos» | Lista con número de estudiantes y docentes, crear, renombrar, borrar, ver miembros, asignar docentes |

API pública del módulo de matrícula para los demás módulos (`enrollment/Enrollments.java` o una interfaz hermana): paralelos de una persona en un curso, miembros de un paralelo, y **estudiantes visibles para quien mira** en un curso. Los módulos de tareas, foro y calendario usan esta última en vez de reimplementar la regla. Se resuelve una vez por petición (el contador de pendientes se calcula por cada tarea de la página y no debe repetir la consulta).

### 4.5 Permisos

- `group:manage`: crear, editar y borrar paralelos, y cambiar pertenencias manuales. Por defecto: `admin` y `teacher`.
- `group:access_all`: ver todos los paralelos aunque el curso esté en `SEPARATE`. Por defecto: `admin`.
- `assignment:grade`: ver entregas y calificar (§4.3). Por defecto: `admin`, `teacher` y `assistant`.
- Ver los paralelos de un curso y filtrar: quien ya tiene `enrol:view` en el curso.

### 4.6 Cómo se llama

En la interfaz se llama **«paralelo»** (en inglés, *section*), que es la palabra de la tarjeta. Que cada institución elija su término («grupo», «sección») **queda en el backlog**: la revisión mostró que no hay hoy ajustes de institución de ese tipo y que cada texto necesitaría variantes con su concordancia («el paralelo», «la sección»); cuesta más de lo que aporta en esta entrega. *(Decisión del diseño.)*

## 5. Periodo académico

### 5.1 Modelo

- `academic_period(id, tenant_id, name, code, starts_on, ends_on, status, created_at)`. `status`: `PLANNED`, `ACTIVE` o `CLOSED`. Nombre único por institución. Puede haber varios activos a la vez (dos convocatorias que se solapan).
- `course.period_id` y `cohort.period_id`, opcionales, `ON DELETE SET NULL`.
- Permiso `period:manage` (por defecto `admin`).

El estado se cambia a mano. Las fechas son informativas y ordenan las listas; no abren ni cierran nada solas. *(Decisión del diseño: un cierre automático por fecha puede dejar en solo lectura un curso con exámenes atrasados.)*

### 5.2 Qué significa «cerrado»

Un curso es de **solo lectura** cuando su periodo está `CLOSED`. Entonces:

| Sigue funcionando | Deja de funcionar (409 `COURSE_READ_ONLY`) |
|---|---|
| Entrar al curso y ver todo el material | Entregar o reenviar una tarea |
| Ver entregas, notas y foro | Calificar o devolver una entrega |
| Descargar el informe de participación | Publicar o responder en el foro |
| Registrar avance de lectura o de vídeo | Editar el contenido o los ajustes del curso |
| Respaldar la institución | Auto-matricularse; crear, editar o borrar matrículas y paralelos |

Quien tiene `period:manage` puede **reabrir** el periodo; no hay excepciones por curso. La pregunta «¿este curso es de solo lectura?» la responde un solo sitio (el catálogo), pero **no hay un único punto de paso**: cada módulo la consulta en su propia puerta de escritura (tareas: entregar y editar o calificar; material: editar; catálogo: ajustes del curso; matrícula: gestión y auto-matrícula; calendario: crear y editar eventos del curso; foro: escribir, que cubre también los comentarios de vídeo). La interfaz muestra un aviso «Periodo cerrado: este curso es de solo lectura» y desactiva los controles.

**Un curso cerrado es una foto fija.** Tampoco escriben en él las tareas automáticas: la sincronización de cohortes y la caducidad de matrículas lo saltan (quien sale de la cohorte «8.º A» al año siguiente sigue figurando en sus cursos del año cerrado), y no se publica material programado, ni grabaciones, ni se envían recordatorios. Al reabrir el periodo, el siguiente repaso aplica lo pendiente. *(Decisión del diseño.)*

El foro ya tiene su propia lectura tras la fecha de fin del curso, con reapertura (`forum:reopen`). No se toca: el cierre del periodo se suma a esa regla y manda sobre la reapertura. **Moderar** (ocultar o retirar un mensaje) sigue permitido en un curso cerrado.

### 5.3 Interfaz

- `/admin/periods`: lista, crear, editar, activar, cerrar (con confirmación que dice cuántos cursos quedan en solo lectura) y reabrir.
- Ajustes del curso y diálogo de cohorte: selector de periodo.
- Listas de cursos (administración y catálogo): filtro por periodo; por defecto, periodos activos más cursos sin periodo.
- «Mis cursos»: los de periodos cerrados pasan a una sección «Anteriores».

## 6. Carga masiva de usuarios

### 6.1 El archivo

CSV en UTF-8, separador `,` o `;` (misma detección que la importación de matrículas), con cabecera obligatoria. Cabeceras en español o en inglés:

| Columna | Obligatoria | Qué es |
|---|---|---|
| `correo` / `email` | Sí | Identifica a la persona. Si la cuenta existe, no se crea otra |
| `nombre` / `name` | Para cuentas nuevas | Nombre visible |
| `usuario` / `username` | No | Si falta, se deriva de la parte local del correo y se desambigua con un número |
| `rol` / `role` | No | Rol en la institución (código). Vacío: usuario normal |
| `cohorte` / `cohort` | No | `id_number` o nombre exacto de una cohorte que ya existe |
| `curso` / `course` | No | Nombre corto o `id_number` de un curso que ya existe |
| `rol_curso` / `course_role` | No | Por defecto `student` |
| `paralelo` / `group` | No | Nombre o `id_number` de un paralelo de ese curso. Exige `curso` |
| `idioma` / `locale` | No | `es` o `en`; por defecto, el de la institución |

Una persona con varios cursos ocupa varias filas con el mismo correo. Las filas se agrupan por correo: los datos de la cuenta se toman de la primera y las demás solo aportan cohorte, curso y paralelo. Límite: 5000 filas y 2 MB por archivo.

El archivo **no crea** cursos, cohortes ni paralelos: una referencia que no existe es un error de esa fila. La pantalla ofrece una plantilla descargable con un ejemplo.

### 6.2 Vista previa

`dryRun` valida todo sin escribir y devuelve, por fila, lo que pasaría: `CREAR` (cuenta nueva), `EXISTENTE` (la cuenta ya existe; solo se asigna), `ERROR` con su motivo, más un resumen (cuentas nuevas, asignaciones, errores, cupos libres del plan). Es síncrona.

La vista previa y la carga ejecutan **el mismo código de validación**; la carga vuelve a validar, porque los datos pueden cambiar entre las dos.

### 6.3 La carga

- **En segundo plano.** `POST` crea un trabajo y responde enseguida; un planificador lo procesa por tandas (una transacción por tanda) y la pantalla consulta el avance. Un reinicio del backend no pierde el trabajo: continúa en la tanda siguiente. Un solo trabajo activo por institución. Las tandas son **pequeñas**: la guarda de cupos toma un bloqueo por institución hasta el final de la transacción, y una tanda larga frenaría cualquier otra alta de usuario mientras dura. El patrón a seguir es el de los trabajos de respaldo (`backup_job`).
- **Por fila, no todo o nada.** Una fila con error se salta y queda en el informe; las demás se aplican.
- **Tope del plan.** Si las cuentas nuevas no caben en los cupos libres, la vista previa lo dice («caben 40 de 120») y la carga **no arranca**. Los cupos libres se calculan en el momento, sin caché. Además, cada alta sigue pasando por la guarda de cupos actual, por si otro administrador crea cuentas a la vez.
- **Cuentas nuevas sin contraseña.** Se crean activas y sin contraseña; la persona la fija con el enlace de bienvenida (ADR-0052, validez de 7 días). No hay contraseñas en el archivo ni contraseñas temporales. Es un camino de alta nuevo (el actual exige contraseña). Un intento de entrar a una cuenta que aún no tiene contraseña falla, como hoy, pero **no cuenta para el bloqueo** por intentos.
- **Nombre de usuario derivado:** parte local del correo, normalizada al formato permitido (minúsculas, dígitos, `.`, `_`, `-`; entre 3 y 64 caracteres) y con sufijo numérico si ya existe.
- **El rol de institución se añade**, no sustituye a los que la persona ya tenga.
- **Cuentas existentes.** No se modifican su nombre, usuario ni rol; solo se añaden cohorte, cursos y paralelo. Añadir a una cohorte dispara su matrícula por cohorte, como hoy.
- **Orden dentro de una persona:** cuenta → rol de institución → cohorte → matrícula manual en el curso → paralelo.
- **Informe.** Al terminar, resumen y CSV descargable con una línea por fila (resultado y motivo). El trabajo y su informe se conservan 30 días; el archivo original no se guarda.
- **Quién y cuándo:** el trabajo guarda quién lanzó la carga, cuándo y con qué totales. No existe hoy un registro de auditoría por institución y este frente no lo crea.

Permiso: `users:manage`. Las asignaciones a cohortes y cursos exigen además los permisos que ya piden esas acciones a mano (`cohort:manage`, `enrol:manage`).

### 6.4 Correos de bienvenida

Hoy cada alta envía su bienvenida por el carril de correos transaccionales, con una cola en memoria de 2000 mensajes que **descarta** lo que no cabe. Una carga grande la llenaría.

Las altas de una carga **no disparan** la bienvenida inmediata de hoy. Se anotan en una **cola persistida** y un planificador las entrega al carril masivo (`sendBulk`) a un ritmo muy por debajo de su capacidad, para que nunca se llene. El enlace se genera al entregar, así los 7 días cuentan desde ese momento.

Límite honesto: el carril de correo está en memoria y no confirma si un mensaje salió. La pantalla del trabajo dice por eso «bienvenidas **entregadas al servicio de correo** X de Y», no «recibidas». La red de seguridad es la acción «Enviar bienvenida» de la lista de usuarios, para quien nunca ha entrado.

La carga tiene una casilla «Enviar correo de bienvenida» (marcada por defecto). Sin marcar, las cuentas quedan creadas y el administrador puede enviar las bienvenidas después desde la lista de usuarios: filtro «nunca han entrado» y acción «Enviar bienvenida» a una o varias cuentas (pasan por la misma cola).

### 6.5 Interfaz

`/admin/users` → «Importar usuarios»: elegir archivo, vista previa con contadores y tabla de filas (filtrable por errores), casilla de bienvenida, «Importar», avance y descarga del informe. La tabla usa el modo apilado en móvil, como el resto de vistas de administración.

## 7. Respaldo

El respaldo por institución (ADR-0024) gana:

- `item_progress`: el avance de cada estudiante.
- `assignment_submission` y `assignment_submission_file`: las entregas con su nota. Los **archivos** entregados dejan de estar excluidos, pero viajan como el resto de archivos: solo si el respaldo se hace «con archivos» y dentro de su límite de tamaño. Restaurar devuelve siempre las notas; los adjuntos, solo si el paquete los traía.
- Las tablas nuevas de este frente: `academic_period`, `course_group`, `course_group_member`. Las columnas nuevas viajan solas.

Quedan fuera, dichos: el foro y las insignias (siguen como límite declarado), y los trabajos de importación con su cola de bienvenidas (son operación, no datos de la institución).

Un respaldo anterior a este cambio se sigue pudiendo restaurar: las tablas que no trae quedan vacías, con el aviso que el motor ya da. No hace falta cambiar la versión del formato.

## 8. Entregas

Cuatro entregas, cada una desplegable por separado y con su propio plan. Tamaño estimado por el revisor entre paréntesis:

1. **Respaldo ampliado** (§7) (pequeña). Va primero porque es la más barata, la de menos riesgo y no depende de las demás. Las tablas nuevas de las otras entregas se registran en el respaldo dentro de cada una (hay una prueba que lo exige).
2. **Paralelos** (§4) (grande).
3. **Periodo académico** (§5) (mediana a grande).
4. **Carga masiva de usuarios** (§6) (grande). Va después de los paralelos porque los asigna. Al cerrar, se corrige `PRODUCT.md`, que ya promete paralelos, periodos e importación masiva.

*(El orden es decisión del diseño.)*

Las migraciones toman el siguiente número libre en `main` en el momento de implementarse. Hoy hay otra rama en curso con una `V44` propia; el número no se fija aquí.

### Lo que ninguna entrega puede saltarse

- **Permisos nuevos en instituciones que ya existen:** además de `Capabilities` y `DefaultRoles`, una migración que los concede a los roles por defecto de cada institución, como se ha hecho antes.
- **Pruebas que obligan:** cada tabla nueva entra en `RlsInvariantTest` y en el respaldo, o en su lista de excluidas con motivo (los trabajos de importación y la cola de bienvenidas van excluidos). Cada migración lleva `-- compat: additive`.
- **Errores nuevos** (`COURSE_READ_ONLY`, los de la importación) con su texto en español e inglés.
- **Peso de la página del curso:** `/tenant/courses/[id]` está a 3 KB de su límite. La pestaña de paralelos, los selectores de los diálogos y el aviso de solo lectura se cargan en diferido o van en una subruta; el límite no se sube.
- **Móvil y accesibilidad:** las pantallas nuevas (`/admin/periods`, la importación, la pestaña de paralelos) entran en la suite de 320 px y axe del frente A.
- **Limpieza a los 30 días** de trabajos de importación e informes.
- **Runbook:** cada entrega añade su sección a `docs/deploy.md`.
- **El paralelo del estudiante** en la cabecera del curso exige un dato nuevo en la vista del curso.

## 9. Cuándo se puede afirmar

La tarjeta 6 queda cumplida cuando, en una institución de prueba:

1. Un administrador crea un periodo, lo asigna a dos cursos y, al cerrarlo, un estudiante ya no puede entregar una tarea ni un docente calificarla, y al reabrirlo sí.
2. Un curso tiene dos paralelos en modo separado, con un docente en cada uno y un tercero sin asignar: cada docente asignado ve y califica solo a los suyos; el tercero ve a todos.
3. Una cohorte conectada a un curso con paralelo de destino deja a sus miembros en ese paralelo, y al salir de la cohorte dejan el paralelo.
4. Un CSV de 200 filas crea las cuentas que faltan, respeta el tope del plan, deja a cada persona en su cohorte, curso y paralelo, envía todas las bienvenidas y entrega un informe donde las filas con error dicen por qué.
5. Tras restaurar un respaldo, las entregas, sus notas, el avance, los paralelos y los periodos están como antes.
6. Un «Profesor sin edición» asignado a un paralelo califica las entregas de ese paralelo y no puede editar el contenido del curso.
7. Todo lo anterior pasa a 320 px y sin fallos de axe, como exige el frente A.

## 10. Límites que se declaran

- El foro no separa por paralelo.
- Un estudiante pertenece a un solo paralelo por curso.
- Sin agrupamientos, sin modo de paralelos por actividad y sin restricciones de contenido por paralelo.
- El CSV no crea cursos, cohortes ni paralelos, y no actualiza los datos de cuentas que ya existen.
- Cerrar un periodo no borra ni archiva nada: solo impide escribir.
- El respaldo sigue sin incluir el foro ni las insignias.

## 11. Decisiones tomadas en el diseño (para que el usuario las revise)

1. Un estudiante, un solo paralelo por curso (§4.2).
2. La visibilidad entre paralelos depende de la asignación del docente, no de su rol (§4.3).
3. Un docente sin paralelo asignado ve todos (§4.3).
4. La palabra es «paralelo», fija; que cada institución elija su término queda en el backlog (§4.6).
5. El periodo se cierra a mano, nunca solo por fecha (§5.1).
6. En un curso cerrado se sigue registrando el avance de lectura y vídeo (§5.2).
7. Varias filas con el mismo correo para varios cursos, en vez de columnas `curso1`, `curso2` (§6.1).
8. Si las cuentas nuevas no caben en el plan, la carga no arranca (§6.3).
9. Las cuentas existentes no se modifican con el CSV (§6.3).
10. Las cuentas nuevas no llevan contraseña temporal (§6.3).
11. El respaldo pasa a incluir también las entregas, no solo el progreso (§7).
12. Dos métodos que apuntan a paralelos distintos: gana el de menor orden (§4.2).
13. Una matrícula suspendida conserva su paralelo (§4.2).
14. Un evento va a una cohorte o a un paralelo, no a ambos (§4.4).
15. Un curso cerrado es una foto fija: ni la sincronización de cohortes, ni la caducidad, ni las publicaciones programadas, ni los recordatorios escriben en él (§5.2).
16. Moderar el foro sigue permitido en un curso cerrado (§5.2).
17. El respaldo ampliado va primero (§8).

### Decidido por el usuario

- El foro no separa por paralelo en esta entrega; es la segunda (2026-11-10).
- El diseño debe servir a instituciones que dictan cursos, no solo a colegios; un curso puede tener docentes distintos por paralelo o uno que atienda varios (2026-11-10).
- Se crea el permiso `assignment:grade` para que «Profesor sin edición» pueda calificar (2026-11-10, §4.3).
