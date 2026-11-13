# Frente E: el libro de notas de Moodle y lo que tomamos (investigación)

Fecha: 2026-11-12. Base: el estudio de Moodle en `memory/knowledge/moodle/` (notas `moodle-libro-calificaciones`, `moodle-profundo-calificaciones-agregacion`, `-recalculo`, `-casos-dorados`, `moodle-validacion-calificaciones-casos-dorados`, `moodle-calificacion-avanzada-reportes`, `moodle-evaluacion-modelo-postgresql`, `moodle-profundo-notas-version-5x-roadmap`, `moodle-mod-contenido-interactivo-externo`, `moodle-interoperabilidad-lti-oauth-estandares`) y las propuestas [[0005-evaluacion-proyeccion]] y [[0004-actividades-como-plugins]]. Documento de trabajo para la spec del calificador; no decide nada por sí solo.

## 1. Lo que tenemos hoy

- **Solo la tarea tiene nota:** `assignment_submission.points` sobre `assignment_activity.max_points` (≤ 1000, 2 decimales), con comentario, quién y cuándo. Un intento por persona; «devolver» borra la nota. Sin penalización por atraso.
- **Califica** quien tiene `assignment:grade` y ve a esa persona (paralelos); un periodo cerrado deja todo en solo lectura (`requireWritable`).
- **El evento `AssignmentGraded`** solo lo escucha certificados.
- **Nota provisional de los certificados** (`CourseGrades`): suma de puntos de las tareas obligatorias / suma de máximos; cerrada sin entrega cuenta 0 ([[0112-tarea-cerrada-sin-entrega-resuelve-la-aprobacion-no-la-participacion]]). La spec de certificados (§4.3) dejó la fuente de la nota detrás de esa única pieza para cambiarla cuando exista el calificador.
- **No hay** libro del curso, ni «Mis notas», ni total del curso, ni exportación de notas.
- `course_item.block` ya tiene `ASSESSMENT`, sin nada calificable que lo llene.

## 2. Cómo lo hace Moodle

- **Proyección:** cada actividad guarda su nota y la publica con `grade_update()` por una clave natural (curso, tipo, instancia, número de ítem). «Campo ausente» no cambia; `null` = sin calificar. Código de retorno: OK, FAILED, MULTIPLE, ITEM_LOCKED. El libro se puede reconstruir desde las actividades.
- **Ítems:** de actividad, manuales, de categoría y del curso; las categorías forman un árbol y cada una tiene su ítem total. Tipos de nota: valor, escala (guardada como índice), solo texto.
- **Celda:** nota bruta (`rawgrade`) y final (`finalgrade`, en caché), con marcas de sobrescrita, excluida, bloqueada (o «hasta fecha»), oculta (o «hasta fecha»), comentario, estado y peso con que entró al total.
- **Agregación:** normaliza a 0..1, quita vacías y excluidas, descarta las más bajas, aplica el método y vuelve a la escala. Ocho métodos: media, mediana, mínimo, máximo, moda, media ponderada, media ponderada simple, media con crédito extra y «Natural» (suma). Lo habitual es Natural y media ponderada.
- **Recálculo:** marca «necesita actualizar»; una nota nueva recalcula solo a esa persona; un cambio de estructura recalcula todo (desde 5.0 en segundo plano si hay más de 100 celdas).
- **Otros:** fórmulas con `[[idnumber]]`, letras heredadas, nota para aprobar (alimenta la finalización), historial completo, informes (calificador, usuario, resumen, edición masiva, historial), exportación ODS/TXT/XLS/XML e importación CSV con verificación.
- **Quién escribe notas:** las actividades; LTI por AGS (cada *lineitem* es un ítem); SCORM tras cada intento según su método; H5P vía xAPI. En Moodle xAPI es solo entrada, no un LRS.

## 3. Lo que le cuesta a Moodle

- **Demasiados métodos**, y los coeficientes significan cosas distintas en cada uno; cambiar de método borra los pesos; pesos que no suman se normalizan en silencio.
- **«Natural» cambia el máximo por persona:** con una nota vacía alguien queda 38/60 mientras el total dice 80; anidado, el padre pondera con rangos distintos por persona.
- **Vacía frente a cero** depende de un ajuste; en fórmulas, vacía = 0.
- **Notas ocultas:** el total guardado las incluye; tres modos de mostrar al alumno; fugas conocidas por ítems calculados.
- **«Descartar las más bajas»** se ignora sin avisar en ciertos casos.
- **Recálculo pesado:** ~200 celdas/s (5.000 alumnos × 30 ítems ≈ 12 min); mientras el curso está «sucio» las notas nuevas no mueven los totales; un ajuste del sitio ensucia todos los cursos; los ciclos de fórmulas se descubren al recalcular.
- **Escalas** que suman como puntos (una escala 1..5 vale 5 puntos).
- **La penalización** de 5.0 sobrescribe la nota bruta.
- **UX del calificador:** el propio Moodle tiene en su hoja de ruta rehacerlo.
- **Unas 15 capacidades** de notas.

## 4. Lo que tomamos tal cual

- **El libro como proyección** con un contrato de publicación: clave natural, «ausente frente a `null`» y respuesta tipada (cierra [[0005-evaluacion-proyeccion]]).
- **La celda** con nota bruta, final, sobrescrita, excluida y bloqueada, y el peso con que entró al total (para que el estudiante vea de dónde sale su nota).
- **Historial** que solo crece, con origen y autor.
- **Los casos de referencia de Moodle** (102 verificados) como oráculo de las pruebas de una función de cálculo pura.
- **Importar CSV con vista previa**, como la carga masiva de usuarios.

## 5. Lo que mejoramos

- **Dos métodos y nada más:** «Suma de puntos» y «Porcentajes» (media ponderada); los porcentajes se validan al guardar (deben sumar 100 %), sin normalizar en silencio. Sin mediana, moda, mínimo, máximo ni fórmulas en la primera versión.
- **El máximo no cambia por persona:** las vacías tienen una sola regla, la de los certificados: «pendiente» no cuenta todavía; «cerrada sin entrega» vale 0; «exonerado» se excluye con motivo.
- **Escala de presentación** (sobre 10 o sobre 100) y **nota mínima** por institución, con ajuste por curso. Se guardan puntos y se convierte solo al mostrar.
- **Periodos como primer nivel** del árbol para colegios (parciales, trimestres o quimestres del año lectivo que ya existe), con su peso; cerrar el periodo bloquea sus notas (reemplaza el «bloqueo hasta fecha»).
- **Paralelos:** un libro por curso, filtrado por paralelo con la regla que ya usan tareas y certificados.
- **Publicar por ítem** en lugar de «ocultas» con tres modos: el total que ve el estudiante se calcula solo con lo publicado, con la misma función.
- **Recálculo por (curso, persona)**, encolado y agrupado; los cambios de estructura se encolan y la pantalla dice «recalculando». Con paralelos de 30–45 personas es barato.
- **Errores al guardar**, nunca en silencio al recalcular.
- **Escalas cualitativas** (por ejemplo, comportamiento) como ítems que no entran al promedio.
- **Penalización** guardada aparte: bruta, penalización y neta.
- **Tres permisos:** ver mis notas, calificar donde enseño, administrar la estructura (y exportar).
- **Un solo puerto de entrada** para tareas, SCORM, LTI y xAPI (fuente, número de ítem, nota, máximo); la política de intentos (mejor, último, promedio) vive en la actividad.
- **Certificados sin sorpresas:** con «Suma de puntos» sobre las tareas obligatorias, el total coincide con la nota provisional de hoy; los certificados pasan a leer la nota del libro.

## 6. Decisiones para el usuario

1. **Métodos de la primera versión:** «Suma de puntos» y «Porcentajes», elegibles por categoría (recomendado).
2. **Estructura:** plantilla por periodos del año lectivo para colegios, con peso y cierre por periodo; árbol libre para institutos de capacitación (recomendado).
3. **Escala y aprobado:** sobre 10 o sobre 100 y nota mínima por institución, heredadas por el curso; escalas cualitativas que no promedian (recomendado).
4. **Vacías y exoneraciones:** pendiente no cuenta, cerrada sin entrega = 0, exonerado se excluye con motivo (recomendado).
5. **Visibilidad y cambios a mano:** publicar por ítem; sobrescribir solo ítems (no totales) con motivo obligatorio; historial siempre (recomendado).
