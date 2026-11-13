# Frente E, entrega 1: el calificador — diseño

Estado: **aprobada por el usuario el 2026-11-12** (tras la revisión del constructor; las decisiones marcadas «del diseñador» resuelven sus 9 preguntas, por delegación del usuario). Decisión en [[0115-calificador-totales-calculados-dos-metodos-y-foto-al-cerrar]]. Hoja de ruta: [ADR-0105](../../../memory/decisions/0105-hoja-de-ruta-de-requisitos-tecnicos-y-calificador-primero.md). Investigación: `docs/superpowers/specs/2026-11-12-frente-e-calificador-investigacion-moodle.md`. Cierra la propuesta [[0005-evaluacion-proyeccion]].

## 1. Intención

Los clientes de la plataforma usan hoy Moodle. Aulas Virtuales se presenta como **la alternativa eficiente**: lo que usan del libro de calificaciones de Moodle, más simple de configurar, más claro para el estudiante y sin esperas. Hoy la plataforma no tiene libro de notas: la única nota vive en cada tarea y no existe nota del curso, ni «Mis notas», ni exportación.

El calificador es además la base del resto del frente E: cuestionarios, SCORM, LTI y xAPI escribirán sus notas aquí.

Éxito: un docente arma la nota de su curso (por trimestres o por categorías), califica en una sola cuadrícula, publica y exporta; el estudiante ve sus notas y entiende de dónde sale su total; los certificados usan esa nota.

## 2. Decisiones del usuario (2026-11-12)

1. **El usuario delega el diseño** («propón lo que consideres mejor»), con un criterio: ser una alternativa eficiente a Moodle para sus clientes actuales.
2. **Camino 1:** se guardan las notas de cada celda y **los totales se calculan al pedirlos** con una función pura; nunca hay recálculos pendientes. Al cerrar un bloque se guarda una foto fija de sus totales.
3. **El frente E se reparte en entregas:** E1 calificador (este documento), E2 cuestionarios (nuevo, a pedido del usuario), E3 SCORM, E4 LTI con notas, E5 xAPI.
4. Alcance aprobado (propuesta del diseñador aceptada): estructura por bloques de evaluación o por categorías, tareas automáticas, columnas manuales y cualitativas, «Suma de puntos» o «Porcentajes», escala sobre 10 o 100 con nota mínima y equivalencias, regla única de vacías, cuadrícula del docente, «Mis notas», historial, exportación CSV e importación CSV de notas manuales, certificados leyendo la nota del libro.

### Enfoques considerados

| Enfoque | A favor | En contra | Elegido |
|---|---|---|---|
| **1. Celdas guardadas, totales calculados al pedirlos** | Nunca hay totales desactualizados (la mayor queja de Moodle); una sola función pura probada con los casos de referencia de Moodle; paralelos de 30–45 personas se calculan en milisegundos | Una lista de miles de personas ordenada por total se calcula en memoria (se pagina) | **Sí** |
| 2. Totales guardados y cola de recálculo (como Moodle) | Consultas grandes por total más rápidas | Estados «sucios», totales que van por detrás, recálculos pesados | No |
| 3. Copiar el modelo completo de Moodle (8 métodos, fórmulas, letras por contexto) | Migración literal | Hereda toda su complejidad; contradice el argumento de venta | No |

## 3. Objetivos, no objetivos y anti-objetivos

**Objetivos**
- Libro por curso con estructura en árbol: bloques de evaluación o categorías; ítems de actividades (hoy: tareas), manuales y cualitativos.
- Dos métodos de cálculo por categoría: «Suma de puntos» y «Porcentajes».
- Esquema de calificación de la institución: escala de presentación, nota mínima, equivalencias cualitativas y plantilla de estructura.
- Cuadrícula del docente, «Mis notas» del estudiante, historial por celda, exonerar con motivo, publicar por ítem, cerrar bloques.
- Exportar CSV; importar CSV de notas manuales con vista previa.
- Certificados leyendo la nota del libro.
- Un puerto de entrada de notas que usarán las próximas entregas (cuestionarios, SCORM, LTI, xAPI).

**No objetivos (E1)**
- Mediana, moda, mínimo, máximo, media simple, fórmulas, «descartar las más bajas», crédito extra.
- Sobrescribir totales a mano o sobrescribir en el libro la nota de una actividad (se corrige en la actividad).
- Examen supletorio/remedial con reglas de reemplazo (queda en el backlog; ver §13).
- Importar el libro desde una copia de seguridad de Moodle (backlog).
- Exportar a XLSX nativo (CSV con BOM abre en Excel).
- Cuestionarios, SCORM, LTI y xAPI (entregas siguientes).

**Anti-objetivos**
- Un total que muestre algo distinto según cuándo se mire (recálculos pendientes).
- Pesos que no suman 100 % aceptados en silencio.
- Un estudiante que vea una nota **manual** no publicada, o un total que la incluya. (Las notas de las tareas siguen viéndose como hoy, al calificarse: §4.)
- Un docente que califique a personas fuera de sus paralelos.
- Cambiar una nota en un bloque cerrado o en un curso de un periodo cerrado.

## 4. Conceptos

- **Esquema de calificación (institución):** escala de presentación (**sobre 10** o **sobre 100**), 2 decimales, **nota mínima para aprobar** (por defecto 7/10 o 70/100), **equivalencias cualitativas** opcionales (rangos con etiqueta, p. ej. «Domina los aprendizajes 9–10») y una **plantilla de estructura** opcional. Un curso puede cambiar escala y nota mínima si la institución lo permite.
- **Libro del curso:** un árbol con raíz = el curso. Hijos de la raíz: **bloques de evaluación** (p. ej. Trimestre 1, 2, 3, con fechas y peso) o **categorías** libres (p. ej. Tareas 40 %, Exámenes 60 %). Como mucho dos niveles bajo la raíz (bloque → categoría → ítems).
- **Método por categoría (y por la raíz):**
  - **Suma de puntos:** nota = Σ puntos / Σ máximos de los ítems que cuentan.
  - **Porcentajes:** cada hijo tiene un porcentaje; deben sumar **exactamente 100 %** (se valida al guardar).
- **Ítem:** de **actividad** (una tarea; aparece solo; su nota se corrige en la actividad), **manual** (máximo en puntos; se califica en la cuadrícula) o **cualitativo** (lista de etiquetas, p. ej. comportamiento A/B/C/D/E; no entra en ningún total).
- **Publicación** *(decisión del diseñador, tras la revisión)*: solo los ítems **manuales y cualitativos** se publican u ocultan; nacen **ocultos**. Los ítems de **actividad** están siempre publicados: el estudiante ya ve hoy la nota de su tarea al calificarse, y ocultarla exigiría que la tarea dependa del libro (dependencia circular). Una «liberación» de notas de la tarea, si hace falta, es trabajo de la tarea, no del libro.
- **Anidar** *(decisión del diseñador)*: una categoría con **«Suma de puntos» contiene solo ítems**; una con **«Porcentajes» contiene ítems o categorías**, cada uno con su porcentaje. Así nunca hay que inventar el «máximo» de una categoría dentro de una suma (fuente de las sorpresas de Moodle). Patrón típico: raíz y bloques con «Porcentajes», categorías interiores con «Suma de puntos».
- **Celda:** la nota de una persona en un ítem: puntos, o etiqueta (cualitativo), o vacía; más **exonerado** (con motivo) y su historial.
- **Estado de una celda:** `pendiente` (sin nota y aún abierta), `calificada`, `cerrada sin entrega` (actividad cuyo plazo cerró sin entrega, o celda manual vacía cuando se cierra su bloque) o `exonerada`.

## 5. Reglas de cálculo (una sola función pura)

- **Cuentan** las celdas calificadas y las cerradas sin entrega (valen 0). **No cuentan** las pendientes ni las exoneradas.
- **Suma de puntos:** Σ puntos de las que cuentan / Σ máximos de las que cuentan.
- **Porcentajes:** media ponderada de los hijos que tienen al menos una celda que cuenta; si un hijo aún no tiene nada que cuente, **queda fuera y los porcentajes de los demás se reparten** para la «nota al día»; la nota es **definitiva** cuando no queda nada pendiente.
- **Nota al día y nota definitiva:** el libro siempre muestra la nota al día y cuánto queda pendiente; es definitiva cuando no hay pendientes (mismo criterio que hoy usan los certificados: `resolved`).
- **Lo que ve el estudiante** se calcula **solo con los ítems publicados**, con la misma función. **Esa es la nota oficial del curso** (la que usan certificados y exportación «oficial»); la cuadrícula del docente muestra además la nota «con lo no publicado» como vista previa. *(Decisión del diseñador: el certificado nunca imprime una nota que el estudiante no ve.)*
- **Ítem nuevo en «Porcentajes»:** entra con **0 %** y una marca «sin porcentaje» en la estructura (0 % no rompe la suma de 100 % y no cuenta hasta que el docente le asigne su parte). *(Decisión del diseñador.)*
- **Cálculo exacto** con decimales de precisión arbitraria; se muestra redondeado a 2 decimales (mitad hacia arriba) en la escala del curso. Las comparaciones con la nota mínima usan el valor exacto.
- **Compatibilidad con los certificados:** si el curso nunca configuró su libro, su estructura por defecto es **la raíz con «Suma de puntos» sobre todas las tareas del curso**.
- **Pruebas:** los casos de referencia de Moodle para «Natural» con «solo calificadas» y para media ponderada (notas `moodle-profundo-calificaciones-casos-dorados` y `moodle-validacion-calificaciones-casos-dorados`) que caen dentro de las reglas de arriba son oráculo de la función; los que dependen de métodos o ajustes que no tenemos se descartan con su motivo.

## 6. Bloques de evaluación y cierre

- Un bloque tiene nombre, porcentaje (si la raíz usa «Porcentajes»), **fechas opcionales** y estado **abierto / cerrado**.
- Una tarea nueva se coloca sola en el bloque cuyas fechas contienen su fecha de entrega; si no hay ninguno, en la raíz. El docente puede moverla.
- **Cerrar un bloque** (quien administra la estructura del curso):
  - **No se puede** cerrar con **entregas de tareas sin calificar** en el bloque: se listan para calificarlas primero.
  - Avisa de las celdas pendientes («12 celdas vacías contarán como 0»): las manuales vacías y las tareas sin entrega (también las que no tienen fecha) cuentan **0** en el cierre.
  - Guarda una **foto** del bloque por persona: el valor de cada celda y los totales. **Desde ese momento la foto manda** para ese bloque en la cuadrícula, «Mis notas», certificados y exportación. Si después alguien califica o devuelve una tarea de un bloque cerrado (la tarea es su propio módulo y no se bloquea desde el libro), la cuadrícula marca la celda «cambió después del cierre»; el cambio entra solo si se **reabre** y se vuelve a cerrar. *(Decisión del diseñador, tras la revisión: el libro no sobrescribe notas de tareas.)*
  - Bloquea las celdas manuales del bloque. Reabrir: misma capacidad, con motivo, queda en el historial.
- **Cerrar las notas del curso** *(decisión del diseñador)*: la misma acción sobre la raíz cierra todos los bloques abiertos y los ítems sueltos. Es como se vuelve **definitiva** la nota en un curso sin bloques (institutos de capacitación).
- **Cerrar un bloque en todos los cursos de un periodo académico** (acción de la institución, `period:manage`): para «cerrar el Trimestre 1» de todo el colegio de una vez. Se emparejan bloques por el **identificador del bloque de la plantilla** que el curso guarda al aplicarla (no por nombre). La acción devuelve un informe: cursos cerrados, cursos sin ese bloque y cursos que no se pudieron cerrar por entregas sin calificar. *(Decisión del diseñador, tras la revisión.)*
- Un curso de un periodo académico cerrado ya es de solo lectura (ADR-0109): el calificador llama a `requireWritable()` en toda escritura y sus tareas automáticas lo saltan.

## 7. Plantilla de la institución

- Opcional. Define los hijos de la raíz (bloques o categorías, con nombre, porcentaje, fechas) y, dentro de cada uno, categorías opcionales (p. ej. «Formativa 70 % / Sumativa 30 %»).
- Se aplica a los cursos **nuevos** y, a petición, a un curso existente (si su libro está vacío de ítems manuales y celdas).
- **Estructura fija o editable:** la institución elige si los docentes pueden cambiar la estructura de la plantilla (renombrar, pesos, añadir categorías) o solo añadir ítems. Por defecto: editable.

## 8. Pantallas

**Docente — «Calificaciones» del curso** (`/courses/{id}/grades`):
- Cuadrícula: personas en filas (primera columna fija), ítems en columnas agrupadas por bloque/categoría, totales de cada categoría y del curso; filtro por paralelo; búsqueda; filas de 50 en 50.
- Escribir notas manuales en la celda (teclado: flechas, Tab, Intro); las de actividades son de solo lectura con enlace a la actividad.
- Por celda: exonerar (con motivo), ver historial.
- Por ítem: publicar/ocultar, editar (nombre, máximo, categoría), mover.
- Por bloque: cerrar/reabrir.
- «Estructura»: árbol con métodos y porcentajes, con validación en vivo («los porcentajes suman 90 %»).
- Exportar CSV; importar CSV de notas manuales con vista previa (filas válidas, errores por fila).
- A 320 px: la cuadrícula se desplaza en horizontal con la primera columna fija; la estructura se apila.

**Estudiante — «Mis notas»** (pestaña del curso y lista de todos sus cursos):
- Por bloque/categoría: ítems publicados con su nota, el máximo, los comentarios de la tarea, el estado («pendiente», «exonerado — motivo»), los totales y **cómo se compone** («Trimestre 1 vale 33,33 %»).
- Nota al día del curso, si es definitiva, nota mínima y equivalencia cualitativa.

**Institución — «Calificación»** (administración): esquema y plantilla.

## 9. Permisos (una capacidad nueva)

- **Ver mis notas:** estar matriculado como estudiante.
- **Calificar** (celdas manuales, exonerar, importar): `assignment:grade`, limitado a las personas que ve (paralelos, `CourseGroups`). Se renombra en la interfaz a «Calificar» (el código conserva el nombre).
- **Administrar la estructura** del libro del curso, publicar, cerrar y reabrir bloques: `course:update`.
- **Exportar:** `assignment:grade` (solo las filas que ve).
- **Esquema y plantilla de la institución:** `tenant:settings:manage`.
- **Cerrar un bloque en todos los cursos de un periodo:** `period:manage`.
- Nueva: **`grades:viewall`** — ver el libro de cualquier curso sin calificar (dirección académica, coordinadores); concedida a MANAGER.

## 10. Entrada de notas y certificados

- **Puerto único** `GradeSources`: cada fuente de notas (hoy la tarea; luego cuestionario, SCORM, LTI, xAPI) declara sus ítems y entrega las notas de un curso en lote. Las tareas **siguen siendo la fuente de verdad** de su nota (el libro la lee; no la copia). Las fuentes externas futuras (LTI AGS, SCORM) que no tienen almacén propio escribirán celdas del libro por el mismo puerto.
- **Revisión de certificados** *(decisión del diseñador, alineada con ADR-0113)*: lo que cambia la nota **de una persona** (tarea calificada o devuelta, celda manual escrita, exoneración) encola la revisión de esa persona, como hoy `AssignmentGraded` («recibir nota» es un acto de la persona). Las acciones del personal **sobre todo el curso** (publicar un ítem, cerrar un bloque o el curso, cambiar la estructura) **no emiten nada solas**: dejan a quien ya cumple en «Cumple» para «Emitir a todos».
- **Exonerar y los criterios del certificado** *(decisión del diseñador)*: un ítem exonerado cuenta como **resuelto** para la aprobación y como **completado** para la participación (la institución lo excusó expresamente); el evaluador de certificados lo consulta al libro.
- **Certificados:** `CourseGrades` pasa a leer la **nota del curso del libro** (nota al día + definitiva). La nota mínima del certificado sigue siendo su ajuste; por defecto toma la nota mínima del curso. ★ Cambio visible: con el libro por defecto entran **todas** las tareas del curso, no solo las «obligatorias para el certificado»; un certificado ya emitido no cambia (es una foto).

## 11. Datos (migración nueva, `additive`)

Tablas de la institución, con RLS forzada y en el respaldo:
- **Esquema de calificación** de la institución (o una sección de `tenant.settings`, a elección del constructor).
- **Categorías del libro** (curso, padre, nombre, tipo bloque/categoría, método, porcentaje, posición, fechas, estado, cerrado por/cuándo).
- **Ítems del libro** (curso, categoría, fuente — tarea, manual, cualitativo, futuras —, referencia a la actividad, máximo, etiquetas del cualitativo, publicado, posición).
- **Celdas** (ítem, persona, puntos o etiqueta, exonerada y motivo, quién y cuándo) — solo para ítems manuales/cualitativos y exoneraciones sobre cualquier ítem.
- **Historial de celdas** (solo crece: antes, después, motivo, quién, cuándo, origen).
- **Fotos de cierre** de bloque o del curso (bloque, persona, valor de cada celda, totales al cerrar).
- La categoría de un curso guarda el **identificador del bloque de la plantilla** del que salió, si salió de una.

## 12. Rendimiento

- La cuadrícula de un curso pide en lote: estructura, notas de las fuentes (una consulta por fuente), celdas, y calcula en memoria. Objetivo: < 300 ms para 50 filas × 40 ítems.
- «Mis notas» de un estudiante: una persona, todos sus cursos.
- Certificados: la evaluación de un curso entero reutiliza el cálculo por lotes.

## 13. Backlog que este diseño deja anotado

- Examen supletorio/remedial (reglas de reemplazo de la nota final).
- Importar el libro desde una copia de Moodle.
- Exportar XLSX nativo; libretas en PDF por estudiante.
- Métodos adicionales si un cliente los pide (mediana, descartar las más bajas).

## 14. Pruebas que deben existir

- Función de cálculo: los casos de §5 (pendiente, cerrada sin entrega, exonerada, pesos repartidos, nota definitiva, solo publicadas) y los casos de referencia de Moodle aplicables.
- Validaciones: porcentajes que no suman 100 %, profundidad > 2, categoría dentro de una «Suma de puntos», ítem cualitativo en un total, cerrar con entregas sin calificar.
- Cierre: foto que manda tras el cierre; cambio de tarea después del cierre marcado y aplicado solo al reabrir; cierre del curso sin bloques que vuelve definitiva la nota; cierre de un periodo por identificador de plantilla con su informe.
- Permisos: paralelos, solo lectura del periodo, bloque cerrado, `grades:viewall`.
- Certificados: misma nota que hoy con el libro por defecto y solo tareas obligatorias; cambio esperado con tareas no obligatorias.
- e2e: armar estructura, calificar en la cuadrícula, publicar, «Mis notas», cerrar bloque, exportar/importar; 320 px.

## 15. Lo que queda al constructor

- Nombres de tablas, columnas y endpoints; forma del puerto `GradeSources`.
- Dónde vive el esquema de la institución (tabla o `tenant.settings`).
- Diseño visual de la cuadrícula y de «Mis notas» dentro del sistema de diseño.
