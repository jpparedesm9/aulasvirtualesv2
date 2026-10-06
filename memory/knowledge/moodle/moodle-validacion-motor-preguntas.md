---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, validacion, preguntas]
---

# Moodle 5.0.11 — Validación empírica del motor de preguntas

Ejecución **real** del `question_engine` de Moodle (API PHP sobre la instancia de laboratorio, ver [[moodle-laboratorio-ejecucion-real]]) contra lo escrito **solo leyendo código** en [[moodle-profundo-tipos-pregunta-comportamientos]], [[moodle-motor-preguntas]], [[moodle-banco-preguntas]], [[moodle-profundo-qbank-plugins-formatos]] y [[moodle-cuestionario]]. Misma filosofía que [[moodle-validacion-calificaciones-casos-dorados]] y [[moodle-validacion-permisos-restricciones-finalizacion]]: tabla de casos → esperado → observado → OK/DIFF.

> [!summary] Resultado
> - **362 comprobaciones** (270 identificadores de caso) sobre los **19 `qtype_*`**, los **11 `qbehaviour_*`**, el versionado de preguntas, preguntas aleatorias y la persistencia en BD: **356 OK** y **6 DIFF**.
> - Los 6 DIFF son **afirmaciones de la nota que eran imprecisas o erróneas** (no fallos de Moodle); todos están explicados en la sección 3 y **corregidos** en [[moodle-profundo-tipos-pregunta-comportamientos]] (marcadas `❌ corregido`; lo confirmado lleva `✅ verificado en instancia`).
> - Además aparecieron **errores de diseño del propio script** en la primera pasada (expectativas mal derivadas, un bug de barajado en ddmarker, caché `questiondata`): están listados en la sección 4 para no repetirlos.
> - Coste del motor: **0,01–0,7 ms de CPU por pregunta** (start + responder + finish, en memoria); persistir 10 preguntas cuesta **15–25 ms** y 2–7 filas `question_attempt_step_data` por pregunta (sección 6).
> - No ejecutado: render HTML/JS de los tipos de arrastre, estadísticas de calidad (`question_statistics`), importación/exportación XML-GIFT, `randomsamatch` con BD, regrade completo con otra versión (solo su validación). Ver sección 8.

## 1. Método

| Aspecto | Detalle |
|---|---|
| Instancia | Moodle 5.0.11, PostgreSQL, PHP 8.3 CLI. Curso propio `LIVE_qe_motor`, usuario `qe_student1`, `mod_qbank` + quizzes creados por el script. No se tocó el curso 2 ni ajustes globales |
| Script | `memory/attachments/moodle-lab/validacion-motor-preguntas.php` (un único script, tabla de casos; ~2 s). `php -d max_input_vars=6000 validacion-motor-preguntas.php [MOODLE_DIR] [filtro-regex] [salida.json]` |
| Grupos G/B/T/S | Preguntas **en memoria** (`question_definition`) construidas con los *helpers* de pruebas de Moodle (`question/type/*/tests/helper.php`) o a mano; pasan por el motor real: `make_questions_usage_by_activity` → `add_question` → `start_question` → `process_all_actions` (POST simulado con `sequencecheck`) → `finish_all_questions` / `manual_grade` → `get_state()/get_fraction()/get_mark()`. El estado de partida de cada pregunta barajada se toma con `get_correct_response()` de la pregunta ya iniciada |
| Grupo V | Preguntas **persistidas** con `save_question` en una categoría **hija** de `top` del `mod_qbank` (si no, el modelo queda inconsistente), quiz con `quiz_add_quiz_question`/`structure::add_random_questions`, intentos reales (`quiz_prepare_and_start_new_attempt`, `quiz_attempt`), `save/load_questions_usage_by_activity` |
| Trampa técnica | `question/engine/tests/helpers.php` **extiende `PHPUnit\Framework\TestCase`**: el script extrae solo `question_test_helper`/`test_question_maker` y recarga los helpers quitando sus `require_once` de pruebas |
| Penalización/hints | `question_hint` en `$q->hints` define el nº de intentos de `interactive` (`hints + 1`); `penalty` por defecto de la fábrica = 0,3333333 |

> [!note] Cómo leer las tablas
> **Esperado** sale de las fórmulas/tablas de la nota original (lectura de código) o, donde ésta no lo fijaba, de la derivación indicada en el caso. **Observado** = lo que devuelve la instancia (`estado f=fracción mark=nota`; en B, traza de estados `todo>complete>…` y fracción final). 🔎 = observado en la instancia; 📖 = leído en código. `f=null` = fracción nula (sin calificar).

## 2. Resumen por grupo

| Grupo | Qtype / comportamiento | Comprobaciones | OK | DIFF |
|---|---|---|---|---|
| Calificación por qtype | `truefalse` | 6 | 6 | 0 |
| Calificación por qtype | `multichoice` | 19 | 19 | 0 |
| Calificación por qtype | `shortanswer` | 21 | 21 | 0 |
| Calificación por qtype | `numerical` | 39 | 39 | 0 |
| Calificación por qtype | `calculated` | 34 | 34 | 0 |
| Calificación por qtype | `calculatedsimple` | 5 | 5 | 0 |
| Calificación por qtype | `calculatedmulti` | 5 | 4 | 1 |
| Calificación por qtype | `match` | 6 | 6 | 0 |
| Calificación por qtype | `gapselect` | 5 | 5 | 0 |
| Calificación por qtype | `ddwtos` | 5 | 5 | 0 |
| Calificación por qtype | `ddimageortext` | 5 | 5 | 0 |
| Calificación por qtype | `ddmarker` | 9 | 9 | 0 |
| Calificación por qtype | `ordering` | 15 | 13 | 2 |
| Calificación por qtype | `multianswer` | 8 | 8 | 0 |
| Calificación por qtype | `multianswer-cloze` | 9 | 9 | 0 |
| Calificación por qtype | `essay` | 13 | 13 | 0 |
| Calificación por qtype | `description` | 6 | 6 | 0 |
| Calificación por qtype | `random` | 2 | 2 | 0 |
| Calificación por qtype | `missingtype` | 2 | 2 | 0 |
| Calificación por qtype | `randomsamatch` | 1 | 1 | 0 |
| Calificación por qtype | `inventario` | 1 | 1 | 0 |
| Comportamientos | `deferredfeedback` | 9 | 9 | 0 |
| Comportamientos | `immediatefeedback` | 5 | 5 | 0 |
| Comportamientos | `interactive` | 11 | 11 | 0 |
| Comportamientos | `interactivecountback` | 15 | 15 | 0 |
| Comportamientos | `adaptive` | 8 | 7 | 1 |
| Comportamientos | `adaptivenopenalty` | 2 | 1 | 1 |
| Comportamientos | `deferredcbm` | 12 | 12 | 0 |
| Comportamientos | `immediatecbm` | 5 | 5 | 0 |
| Comportamientos | `manualgraded` | 7 | 7 | 0 |
| Comportamientos | `informationitem` | 4 | 4 | 0 |
| Totales del uso | `total` | 5 | 5 | 0 |
| Estados, umbrales y arquetipos | `estados` | 21 | 20 | 1 |
| Estados, umbrales y arquetipos | `arquetipos` | 3 | 3 | 0 |
| Versionado, quiz, aleatorias y persistencia | `setup` | 26 | 26 | 0 |
| Versionado, quiz, aleatorias y persistencia | `persistencia` | 13 | 13 | 0 |

## 3. Discrepancias y explicación (🔎 observado, 📖 código)

| Caso | Nota decía | Instancia hace | Explicación en el código | Corrección |
|---|---|---|---|---|
| **OR-06** ordering modo 3 (`RELATIVE_ONE_PREVIOUS_AND_NEXT`) | "vecino inmediato anterior y siguiente correctos" (denominador no precisado; mi cálculo manual daba 6/10) | B,A,C,D,E,F → **7/12 = 0,5833** | 📖 `ordering/question.php:495-514`: sin vecino se guarda el centinela `0`; el primer ítem "tiene" `prev=[0]` y el último `next=[0]`; el denominador es **2·n** y el centinela correcto **cuenta como acierto** (F acierta su `next=0`) | ❌ corregido (fórmula `(aciertos incl. extremos)/2n`) |
| **OR-09** ordering modo 6 (`LONGEST_CONTIGUOUS_SUBSET`) | "idem contigua" (esperaba C,D,E,F = 4/6) | 5/6 en B,A,C,D,E,F; 2/6 en A,C,E,B,D,F (OR-14) | 📖 `get_ordered_subsets()` (L567-623): *contiguo* = cadena de **posiciones correctas consecutivas** (`value == end+1`) tomadas en el orden de la respuesta, **no** adyacencia física en la respuesta. Modo 5 permite saltos (`value > end`). Un subconjunto de 1 elemento **no cuenta** (OR-15: orden inverso ⇒ 0, no 1/6) | ❌ corregido |
| **CM-04** calculatedmulti | opciones = "como multichoice con `{=expr}`" (esperaba `7,-1,11`) | `7.00,-1.00,11.00` | 📖 las respuestas llevan `correctanswerlength=2`/`correctanswerformat=1` (decimales) y se **formatean al sustituir** en la opción mostrada. No afecta a la nota (CM-01/02 OK) | ❌ matizado |
| **AD-07** adaptive (frog, newt, finish) | "califica y fija `fraction = max(prevbest, …)` con el estado graded" | traza `…complete>complete>**gradedwrong**` pero **fracción = 1** | 📖/🔎 el **estado** final sale de la última respuesta *cruda* (`newt` ⇒ `gradedwrong`) mientras la **fracción** es el máximo histórico. Mismo efecto en `adaptivenopenalty` (**ADN-02**: `gradedpartial` con fracción 1) | ❌ corregido (trampa: nunca derivar la nota del estado) |
| **S-01** `corresponding_commented_state` | `todo/needsgrading/graded*` → estado manual | `todo` **lanza** `coding_exception` ("Unexpected question state") | 📖 `states.php:261` (base lanza) y sólo definen el método `needsgrading` (L363), `finished` (L371), `gaveup` (L385) y `graded*`/`manuallygraded` (L404). Un comentario manual solo es válido **tras cerrar** la pregunta | ❌ corregido |

## 4. Fe de erratas del propio script (primera pasada, **no** son discrepancias de la nota)

| Síntoma inicial | Causa | Arreglo / lección |
|---|---|---|
| ddmarker flaky (DM-06/DM-08 fallaban según la semilla) | La clave de respuesta es `c<N>` con **N = posición del arrastre en `choiceorder` barajado** (`get_right_choice_for($zona)`), no el nº de arrastre (`rightchoices[zona]`). Coincidía solo si el barajado era identidad | Usar `get_right_choice_for()`; **toda prueba con barajado debe derivarse de `get_correct_response()`** de la pregunta ya iniciada |
| AD-04 / AD-06 / DC-10 / T-01 / ICB-ordering | Expectativas mal derivadas de la nota: adaptive `save` deja `todo` (no `complete`); adaptive `gaveup` guarda fracción **0** (deferred: `null`); CBM sin certeza + `save` ⇒ `invalid`; `get_total_mark()` es `null` si queda un ensayo en `needsgrading`; `ordering` **no** es *countback* | Corregidas las expectativas; los hechos quedan documentados en la nota original |
| C-05 (3,01 vs 3,01416) | Esperaba que la respuesta *mostrada* (3,01) se aceptase | Con tolerancia 0 **no** se acepta (se compara con el valor sin redondear): trampa registrada (C-05b/C-05c) |
| V-40 (40 filas de dataset) | El formulario de `calculatedsimple` trae **20 números intercalados para 2 definiciones** = 10 ítems por definición | Expectativa 2/20/10 |
| V-50 (opción borrada no visible) | La caché `questiondata` seguía con la versión previa | `question_bank::notify_question_edited($id)` tras tocar tablas a mano |
| `Class PHPUnit\Framework\TestCase not found` | helpers de pruebas arrastran PHPUnit | Carga selectiva descrita en el método |

## 5. Hallazgos clave (🔎 observado)

1. **Estado ≠ nota** en tres comportamientos: *adaptive* (estado de la última respuesta, nota = máximo histórico, AD-07), *interactive* (con penalización que agota la nota el estado queda `gradedright` con fracción **0**, INT-09) y *CBM* (`gradedwrong` con fracción **-6**, `gradedright` con **3**, DC-01/02). En la nueva plataforma guardar **ambos** y no inferir uno del otro. Con `multichoice` simple la fracción **negativa** (-1/3) también se conserva (MCS-02).
2. **Numérica con unidades**: una unidad equivocada no anula la respuesta: coincide por el valor crudo y recibe **penalización** (NU-03 ⇒ 0,5; NU-05 ⇒ 0,25 = 0,5-0,5·0,5; OUTOFMAX NU-06/07). Trampa: con `UNITNONE` + `unitgradingtype=1` **toda** respuesta se penaliza (NU-12 = 0,5) porque nunca hay unidad "correcta". El separador decimal depende del *locale*: `3,14` con `thousandssep=','` se lee **314** (N-10); con `decsep=','` se lee 3,14 (N-09). Tolerancias relativa/nominal/geométrica exactas en los bordes (N-T*, incluida la geométrica negativa N-T3-5).
3. **Calculated**: la tolerancia se compara con el valor **sin redondear**; la respuesta "correcta" que se muestra (3,01) puede ser **rechazada** con tolerancia 0 (C-05b). Variante = `question_attempt.variant` + `_var_a/_var_b` en el paso 0 (C-07, V-41); validador de fórmulas confirma la lista blanca y que `^`, `//`, `#`, `system()`, `min(1)`, `pow(2)` se rechazan (C-08, 16 comprobaciones).
4. **`interactivecountback`** se elige automáticamente para `match`, `gapselect`, `ddwtos`, `ddimageortext`, `multianswer` y `ddmarker`; **no** para `ordering` ni `calculated*`. Con `match`: 2 stems fallan una vez y luego aciertan ⇒ **0,8333** (countback) frente a 0,6667 de `interactive` normal (ICB-01).
5. **Versionado verificado de extremo a extremo**: editar crea **otra fila `question`** + `question_versions.version+1` en la misma `question_bank_entries` (V-04); el intento conserva `question_attempts.questionid` y `_order` de la versión con que empezó y se califica contra ella aunque la v2 cambie la correcta (V-05..V-06); `question_references.version = NULL` ⇒ última versión **lista** (V-07, V-09), versión fija ⇒ la fijada (V-08), una v3 `draft` no se sirve (V-10). Aleatorias: `question_set_references.filtercondition` JSON `{"filter":{"category":{"jointype":1,"values":[cat],"filteroptions":{"includesubcategories":false}}}}`, sin fila en `question_references` (V-20/21); 4 intentos con 4 candidatas ⇒ **4 preguntas distintas** (V-23), el `draft` nunca sale y las subcategorías solo con `includesubcategories` (V-22/V-25).
6. **Robustez ante ediciones**: borrar una opción después del intento fabrica la "opción borrada" (id 0, fracción 0) y el intento sigue funcionando (V-50/V-51); `validate_can_regrade_with_other_version` acepta v1→v2 con igual nº de opciones y rechaza multichoice→truefalse (V-52/V-53).
7. **ordering**: 8 modos con matices no documentados (centinela `0` en el modo 3, "contiguo" = posiciones consecutivas en el modo 6, subconjuntos de 1 ignorados). `is_gradable_response()` es siempre `true`: sin respuesta se califica el barajado inicial (OR-12).
8. **Cierre y comentarios**: `finish` sin respuesta ⇒ `gaveup` (fracción `null`, salvo adaptive: **0**); un `save` tras cerrar se descarta (DF-05); la nota manual fuera de rango lanza `coding_exception` y deja la pregunta intacta (DF-09, MG-06); `description` rechaza calificar (II-04). `get_total_mark()` es **null** mientras exista un ensayo `needsgrading` (T-01) y suma bien al calificar (4/5 ⇒ 8,4).

## 6. Costos y huella en BD

### 6.1 Motor en memoria (10 preguntas por tipo; start + responder correcta + finish; ms de CPU por pregunta)

| qtype | deferredfeedback | interactive |
|---|---|---|
| truefalse | 0.114 | 0.099 |
| multichoice | 0.157 | 0.152 |
| multichoice-multi | 0.169 | 0.181 |
| shortanswer | 0.086 | 0.105 |
| numerical | 0.119 | 0.114 |
| calculated | 0.137 | 0.147 |
| calculatedsimple | 0.136 | 0.14 |
| calculatedmulti | 0.213 | 0.221 |
| match | 0.472 | 0.452 |
| gapselect | 0.682 | 0.209 |
| ddwtos | 0.332 | 0.319 |
| ddimageortext | 0.206 | 0.21 |
| ddmarker | 0.177 | 0.197 |
| ordering | 0.476 | 0.499 |
| multianswer | 0.413 | 0.482 |
| essay | 0.052 | 0.055 |
| description | 0.014 | 0.01 |

> [!note] Lectura
> Tras un calentamiento (autoload) todos los tipos cuestan **< 1 ms**; los más caros son los de "partes" y barajados (`match`, `ordering`, `multianswer`, `ddwtos`: 0,4-0,8 ms). `calculated` no es caro (0,16 ms) con *dataset loader* en memoria; el coste real está en cargar datasets de BD. Microbenchmark informativo (CPU de PHP, sin red ni HTML); la instancia estaba compartida con otros agentes, repetir antes de usar como referencia absoluta.

### 6.2 Con BD (un uso de 10 preguntas del mismo tipo; ms totales por uso de 10)

| qtype | cargar defs | start | process | finish | `save_questions_usage_by_activity` | `load_questions_usage_by_activity` | CPU total |
|---|---|---|---|---|---|---|---|
| truefalse | 0.4 | 0.6 | 0.4 | 0.1 | 23.5 | 2.3 | 5.9 |
| multichoice | 0.5 | 1.3 | 0.3 | 0.1 | 16 | 2 | 6 |
| shortanswer | 0.3 | 0.9 | 0.3 | 0.1 | 16.1 | 1.6 | 5.1 |
| numerical | 0.5 | 0.6 | 0.4 | 0.1 | 19.3 | 1.9 | 5.8 |
| match | 0.4 | 2.3 | 0.3 | 0.9 | 16.5 | 2 | 8.3 |
| ordering | 0.4 | 2.4 | 0.3 | 2.1 | 17.8 | 2.3 | 10 |

> [!note] Lectura
> **Guardar domina** (15-25 ms por 10 preguntas ≈ 1,5-2,5 ms/pregunta, INSERT de `question_attempts`, pasos y `step_data`); cargar cuesta ~2 ms. `load_def` es ~0,4 ms porque `question_bank::load_question` usa la caché `questiondata` (en frío será mayor).

### 6.3 Filas por pregunta tras start + responder + finish (🔎)

| qtype | `question_attempt_steps` | `question_attempt_step_data` | variables guardadas (`question_attempt_step_data.name`) |
|---|---|---|---|
| truefalse | 3 | 2 | -finish, answer |
| multichoice | 3 | 3 | -finish, _order, answer |
| shortanswer | 3 | 2 | -finish, answer |
| numerical | 3 | 3 | -finish, _separators, answer |
| essay | 3 | 3 | -finish, answer, answerformat |
| match | 3 | 6 | -finish, _choiceorder, _stemorder, sub0..sub2 |
| multianswer | 3 | 4 | -finish, _sub2_order, sub1_answer, sub2_answer |
| ddwtos | 3 | 7 | -finish, _choiceorder1..3, p1..p3 |
| ordering | 3 | 4 | -finish, _correctresponse, _currentresponse, response_<qid> |
| description | 2 | 1 | -finish |
| calculatedsimple | 3 | 5 | -finish, _separators, _var_a, _var_b, answer |

Los pasos son 3 (inicio, respuesta guardada, cierre) o 2 si no hubo respuesta; el estado derivado se congela en el **paso 0** (`_order`, `_choiceorder*`, `_stemorder`, `_var_*`, `_correctresponse`, `_separators`).

## 7. Matriz de transiciones observada (resumen de B)

| Comportamiento | Secuencia | Estados observados | Fracción final | Coincide con la nota |
|---|---|---|---|---|
| deferredfeedback | save toad → finish | todo>complete>gradedpartial | 0,8 | ✅ |
| deferredfeedback | match: 1 stem → save → finish | todo>invalid>gradedpartial | 0,25 | ✅ (gradable incompleta ⇒ `invalid`) |
| deferredfeedback | finish sin respuesta; save tras finish | gaveup; DISCARD | null | ✅ |
| immediatefeedback | save frog → submit frog | todo>todo>gradedright | 1 | ✅ (`complete` se degrada a `todo`) |
| immediatefeedback | submit newt → save frog | gradedwrong>gradedwrong | 0 | ✅ (bloquea) |
| immediatefeedback | submit vacío → submit toad | invalid>gradedpartial | 0,8 | ✅ (sin penalización) |
| interactive (3 intentos, pen 1/3) | newt, tryagain, frog | todo>todo>todo>gradedright | 0,6667 | ✅ |
| interactive | newt×2 + frog | …gradedright | 0,3333 | ✅ (penalización creciente) |
| interactive | newt×3 | …gradedwrong | 0 | ✅ |
| interactive | toad×3 | …gradedpartial | 0,8-2/3 = 0,1333 | ✅ |
| interactive | newt, tryagain, save frog, finish | …gradedright | 0,6667 | ✅ |
| interactive (pen 0,5; 4 intentos) | 3 fallos + frog | …gradedright | **0** | ⚠ no documentado (estado≠nota) |
| adaptive (pen 1/3) | newt, frog, toad, finish | todo>todo>complete>complete>gradedpartial | 0,6667 | ✅ |
| adaptive | newt, toad, finish | …gradedpartial | 0,4667 | ✅ |
| adaptive | frog, newt, finish | …complete>complete>**gradedwrong** | **1** | ❌ corregido |
| adaptive | save frog → finish | todo>todo>gradedright | 1 | ✅ (`save` deja `todo`) |
| adaptivenopenalty | newt, toad / +frog,+toad | …gradedpartial | 0,8 / 1 | ✅ (estado final = última respuesta) |
| deferredcbm | frog/newt con certeza 1/2/3 | gradedright/gradedwrong | 1,2,3 / 0,-2,-6 | ✅ |
| deferredcbm | toad (0,8) con certeza 3 / 2 | gradedpartial | 2,4 / 1,6 | ✅ |
| deferredcbm | save frog sin certeza → finish | todo>invalid>gradedright | 1 (`_assumedcertainty=1`) | ✅ (+ valor asumido = baja) |
| immediatecbm | submit frog+certeza 2 / sin certeza | gradedright / invalid | 2 / null | ✅ |
| manualgraded | save frog → finish → nota 0,8 / 1 / 0 | needsgrading>mangrpartial/mangrright/mangrwrong | 0,8 / 1 / 0 | ✅ |
| manualgraded | nota 3 con maxmark 2 | needsgrading (excepción) | null | ✅ |
| informationitem | save / seen / finish / nota | todo / complete / finished / excepción | null | ✅ |
| (cualquiera) | finish → comentario manual 0,5 sobre gradedright; gaveup + comentario sin nota | …mangrpartial; mangaveup | 0,5; null | ✅ |

## 8. Qué no se pudo ejecutar

- **Render** (HTML/JS/AJAX) de los tipos de arrastre y de `renderer`/`display_options`; solo se validó la parte servidor (calificación, estados, persistencia). `ddimageortext`/`ddmarker` se probaron con las preguntas de los *helpers* (sin imágenes reales cargadas por el editor).
- **Estadísticas de calidad** (`question_statistics`, discriminación, CIC) y **análisis de respuestas**: no se generó el volumen de intentos necesario; la sección 5 de la nota original queda como *leído en código*.
- **`randomsamatch`** (necesita BD con `shortanswer`) y **`random`/`missingtype`** como preguntas jugables: solo se comprobó que son marcadores (`menu_name()===false`, `can_analyse_responses()===false`).
- **Importación/exportación** GIFT/XML y el editor de preguntas (formularios): fuera de alcance de este script.
- **Regrade completo** con otra versión (solo `validate_can_regrade_with_other_version`); **aleatorias con filtro por etiquetas** y *"previously used"* a gran escala.
- **Calculated con datasets compartidos/sincronizados** (`synchronize`) y `loguniform`; solo variantes en memoria y un `calculatedsimple` persistido con 10 ítems por definición.

## 9. Tabla completa de resultados (362 comprobaciones)


### 1. Calificación por qtype (en memoria, `deferredfeedback` + finish)

| Caso | Grupo | Descripción | Esperado | Observado | OK/DIFF | Explicación |
|---|---|---|---|---|---|---|
| TF-01 | G/truefalse | Respuesta correcta (verdadero) | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| TF-02 | G/truefalse | Respuesta incorrecta | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| TF-03 | G/truefalse | Sin respuesta + finish => gaveup, fraccion null | gaveup f=null | gaveup f=null | ✅ OK | — |
| TF-04 | G/truefalse | Correcta con maxmark 2.5 => mark = fraction*maxmark | gradedright f=1 mark=2.5 | gradedright f=1 mark=2.5 | ✅ OK | — |
| TF-05 | G/truefalse | Pregunta con correcta=falso, responde falso | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| MCS-01 | G/multichoice | Single: opcion correcta | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| MCS-02 | G/multichoice | Single: distractor con fraccion -1/3 => fraccion negativa conservada | gradedwrong f=-0.333333 | gradedwrong f=-0.333333 mark=-0.333333 | ✅ OK | la nota afirma que la fraccion puede ser negativa |
| MCS-03 | G/multichoice | Single: sin respuesta => gaveup | gaveup f=null | gaveup f=null | ✅ OK | — |
| MCS-04 | G/multichoice | Single: opcion parcial 0.5 | gradedpartial f=0.5 | gradedpartial f=0.5 mark=0.5 | ✅ OK | — |
| MCS-05 | G/multichoice | Single: answer=-1 (sin seleccion) no es completa => gaveup | gaveup f=null | gaveup f=null | ✅ OK | — |
| MCM-01 | G/multichoice | Multi: A+C => 1 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| MCM-02 | G/multichoice | Multi: solo A => 0.5 | gradedpartial f=0.5 | gradedpartial f=0.5 mark=0.5 | ✅ OK | — |
| MCM-03 | G/multichoice | Multi: A+B => suma -0.5 recortada a 0 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | clamp(sum,0,1) |
| MCM-04 | G/multichoice | Multi: B+D => -2 recortada a 0 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| MCM-05 | G/multichoice | Multi: 3 x 0.3333333 = 0.9999999 (> 0.999999) => gradedright | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | borde del umbral de estado |
| MCM-06 | G/multichoice | Multi: A+B+C (0.5-1+0.5=0) => 0 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| MCM-07 | G/multichoice | Multi: sin marcar => gaveup | gaveup f=null | gaveup f=null | ✅ OK | — |
| MCM-08 | G/multichoice | Multi: suma > 1 (A,B,C con .5/.5/.5) => recorte a 1 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| SA-01 | G/shortanswer | Exacta "frog" | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| SA-02 | G/shortanswer | Mayusculas ignoradas (usecase=0) "FROG" | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| SA-03 | G/shortanswer | Parcial "toad" | gradedpartial f=0.8 | gradedpartial f=0.8 mark=0.8 | ✅ OK | — |
| SA-04 | G/shortanswer | Cae en "*" (fraccion 0) "newt" | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| SA-05 | G/shortanswer | Espacios alrededor " frog " (se recorta) | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| SA-06 | G/shortanswer | usecase=1: "FROG" cae en "*" | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| SA-07 | G/shortanswer | usecase=1: "frog" exacta | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| SA-08 | G/shortanswer | Comodin col*r con "colour" | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| SA-09 | G/shortanswer | Comodin col*r con "colr" (cero caracteres) | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| SA-10 | G/shortanswer | Comodin col*r con "cool" (no coincide) | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| SA-11 | G/shortanswer | Primera coincidencia gana: [fr* .5, frog 1] con "frog" => 0.5 | gradedpartial f=0.5 | gradedpartial f=0.5 mark=0.5 | ✅ OK | orden de edicion importa |
| SA-12 | G/shortanswer | Respuesta vacia => gaveup | gaveup f=null | gaveup f=null | ✅ OK | — |
| SA-13 | G/shortanswer | Respuesta "0" es completa y se califica | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| SA-14 | G/shortanswer | Comodin escapado a\*b: "a*b" literal coincide | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| SA-15 | G/shortanswer | Comodin escapado a\*b: "axb" NO coincide | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| SA-16 | G/shortanswer | Normalizacion NFC: patron compuesto, respuesta descompuesta (e + U+0301) | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| SA-17 | G/shortanswer | Doble asterisco a**b equivale a comodin: "axyb" | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| SA-18 | G/shortanswer | No existe "?" como comodin: patron fr?g con "frog" | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| SA-19 | G/shortanswer | Sin "*" final y sin coincidencia => 0 gradedwrong | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| SA-20 | G/shortanswer | Maxmark 4 y parcial 0.8 => mark 3.2 | gradedpartial f=0.8 mark=3.2 | gradedpartial f=0.8 mark=3.2 | ✅ OK | — |
| N-01 | G/numerical | Valor exacto 3.14 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| N-02 | G/numerical | Borde superior nominal 3.14+0.01=3.15 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | incluye epsilon |
| N-03 | G/numerical | Justo fuera 3.151 cae en 2a respuesta (3.1+-0.1, f=0.5) | gradedpartial f=0.5 | gradedpartial f=0.5 mark=0.5 | ✅ OK | — |
| N-04 | G/numerical | Muy fuera: "*" => 0 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| N-05 | G/numerical | Vacio => gaveup | gaveup f=null | gaveup f=null | ✅ OK | — |
| N-06 | G/numerical | Texto no numerico "abc" | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | observado: se califica (no es gaveup) |
| N-07 | G/numerical | Espacios " 3.14 " se recortan | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| N-08 | G/numerical | Separador de miles: "1,234.5" (en: decsep=. miles=,) | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| N-09 | G/numerical | Coma decimal es-CO (decsep=, miles=.): "3,14" | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| N-10 | G/numerical | Locale en: "3,14" (miles=,) se lee como 314 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | trampa de locale: la coma es separador de miles en en |
| N-11 | G/numerical | Notacion cientifica "1.5e2" vs 150 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| N-12 | G/numerical | Notacion "1.5x10^2" vs 150 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| N-13 | G/numerical | Notacion "1.5*10**2" vs 150 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| N-T1-1 | G/numerical | Tolerancia relative (100, tol 0.1): respuesta 90 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| N-T1-2 | G/numerical | Tolerancia relative (100, tol 0.1): respuesta 89.9 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| N-T1-3 | G/numerical | Tolerancia relative (100, tol 0.1): respuesta 110 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| N-T1-4 | G/numerical | Tolerancia relative (100, tol 0.1): respuesta 110.1 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| N-T2-1 | G/numerical | Tolerancia nominal (100, tol 0.1): respuesta 100.1 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| N-T2-2 | G/numerical | Tolerancia nominal (100, tol 0.1): respuesta 100.2 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| N-T2-3 | G/numerical | Tolerancia nominal (100, tol 0.1): respuesta 99.9 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| N-T2-4 | G/numerical | Tolerancia nominal (100, tol 0.1): respuesta 99.8 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| N-T3-1 | G/numerical | Tolerancia geometric (100, tol 0.1): respuesta 90.91 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | [100/1.1, 100*1.1] = [90.909, 110] |
| N-T3-2 | G/numerical | Tolerancia geometric (100, tol 0.1): respuesta 90.9 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | [100/1.1, 100*1.1] = [90.909, 110] |
| N-T3-3 | G/numerical | Tolerancia geometric (100, tol 0.1): respuesta 110 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | [100/1.1, 100*1.1] = [90.909, 110] |
| N-T3-4 | G/numerical | Tolerancia geometric (100, tol 0.1): respuesta 110.1 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | [100/1.1, 100*1.1] = [90.909, 110] |
| N-T3-5 | G/numerical | Geometrica con respuesta negativa -100: -109 dentro [-110,-90.909] | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| NU-01 | G/numerical | Unidad select: 125 cm (convierte) => 1 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| NU-02 | G/numerical | Unidad select: 1.25 m => 1 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| NU-03 | G/numerical | Unidad equivocada: 1.25 cm => penalizacion OUTOFMARK 0.5 => 0.5 | gradedpartial f=0.5 | gradedpartial f=0.5 mark=0.5 | ✅ OK | el valor crudo 1.25 coincide; unidad mal => 1 - 0.5*1 |
| NU-04 | G/numerical | Parcial 1.28 m (2a respuesta .5), unidad bien => 0.5 | gradedpartial f=0.5 | gradedpartial f=0.5 mark=0.5 | ✅ OK | — |
| NU-05 | G/numerical | Parcial 1.28 cm, unidad mal OUTOFMARK: .5 - .5*.5 = .25 | gradedpartial f=0.25 | gradedpartial f=0.25 mark=0.25 | ✅ OK | — |
| NU-06 | G/numerical | OUTOFMAX: 1.25 cm => 1 - 0.5 = 0.5 | gradedpartial f=0.5 | gradedpartial f=0.5 mark=0.5 | ✅ OK | — |
| NU-07 | G/numerical | OUTOFMAX: 1.28 cm => max(0.5-0.5,0)=0 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| NU-08 | G/numerical | Unidad en el texto (UNITINPUT): "125 cm" => 1 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| NU-09 | G/numerical | UNITINPUT: "1.25m" sin espacio => 1 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| NU-10 | G/numerical | UNITINPUT: "1.25" sin unidad (graded) => penalizada 0.5 | gradedpartial f=0.5 | gradedpartial f=0.5 mark=0.5 | ✅ OK | — |
| NU-11 | G/numerical | UNITINPUT con gradingtype=0 (unidad opcional): "1.25" => 1 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| NU-12 | G/numerical | UNITNONE + unitgradingtype=1 + penalty .5: 1.25 => penaliza igual? | gradedpartial f=0.5 | gradedpartial f=0.5 mark=0.5 | ✅ OK | trampa: con UNITNONE no hay unidad nunca "correcta" |
| NU-13 | G/numerical | get_correct_response con unidades select = {answer:1.25, unit:m} | {"answer":"1.25","unit":"m"} | {"answer":"1.25","unit":"m"} | ✅ OK | — |
| C-01 | G/calculated | Variante 1 (a=1,b=5): "6" correcto | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| C-02 | G/calculated | Variante 2 (a=3,b=4): "7" correcto | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| C-03 | G/calculated | Variante 2 con la respuesta de la variante 1 ("6") => incorrecta | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| C-04 | G/calculated | Variante 1 "-4" = {a}-{b} (fraccion 0) | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| C-05 | G/calculated | Variante 3 (3+0.01416=3.01416): valor completo "3.01416" | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| C-05b | G/calculated | Variante 3: "3.01" (la respuesta mostrada, longitud 2 decimales) con tolerancia 0 => NO se acepta | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | trampa: se compara con el valor sin redondear; get_correct_response muestra 3.01 |
| C-05c | G/calculated | get_correct_response() variante 3 (formato decimales, longitud 2) | 3.01 | 3.01 | ✅ OK | — |
| C-06 | G/calculated | Variante 1: sin respuesta => gaveup | gaveup f=null | gaveup f=null | ✅ OK | — |
| C-T1-1 | G/calculated | Tolerancia relative (100, 0.1) respuesta 90 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| C-T1-2 | G/calculated | Tolerancia relative (100, 0.1) respuesta 89.9 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| C-T2-1 | G/calculated | Tolerancia nominal (100, 0.1) respuesta 100.1 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| C-T2-2 | G/calculated | Tolerancia nominal (100, 0.1) respuesta 100.2 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| C-T3-1 | G/calculated | Tolerancia geometric (100, 0.1) respuesta 90.91 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| C-T3-2 | G/calculated | Tolerancia geometric (100, 0.1) respuesta 90.9 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| C-07 | G/calculated | start_attempt(variante 2) guarda _var_a=3,_var_b=4 en el primer paso | 3,4 | 3,4 | ✅ OK | — |
| C-07 | G/calculated | question_attempt.variant = 2 | 2 | 2 | ✅ OK | — |
| C-07 | G/calculated | Numero de variantes del loader de prueba = 4 | 4 | 4 | ✅ OK | — |
| C-07 | G/calculated | Enunciado sustituido "What is 3 + 4?" | What is 3 + 4? | What is 3 + 4? | ✅ OK | — |
| C-08 | G/calculated | Formula "{a}+{b}" aceptada | ok | ok | ✅ OK | — |
| C-08 | G/calculated | Formula "sin(0.5)*2" aceptada | ok | ok | ✅ OK | — |
| C-08 | G/calculated | Formula "sqrt({a})+exp(1)" aceptada | ok | ok | ✅ OK | — |
| C-08 | G/calculated | Formula "pow(2,3)" aceptada | ok | ok | ✅ OK | — |
| C-08 | G/calculated | Formula "min(1,2,3)" aceptada | ok | ok | ✅ OK | — |
| C-08 | G/calculated | Formula "pi()*2" aceptada | ok | ok | ✅ OK | — |
| C-08 | G/calculated | Formula "2^3" rechazada | error | error | ✅ OK | Illegal formula syntax starting with '^' |
| C-08 | G/calculated | Formula "{a}^2" rechazada | error | error | ✅ OK | Illegal formula syntax starting with '^' |
| C-08 | G/calculated | Formula "system(1)" rechazada | error | error | ✅ OK | The function system is not supported |
| C-08 | G/calculated | Formula "min(1)" rechazada | error | error | ✅ OK | The function min must have at least two arguments |
| C-08 | G/calculated | Formula "1 // 2" rechazada | error | error | ✅ OK | Illegal formula syntax starting with '//' |
| C-08 | G/calculated | Formula "sin(1,2)" rechazada | error | error | ✅ OK | The function sin must have exactly one argument |
| C-08 | G/calculated | Formula "abs()" rechazada | error | error | ✅ OK | The function abs must have exactly one argument |
| C-08 | G/calculated | Formula "3 # x" rechazada | error | error | ✅ OK | Illegal formula syntax starting with '#' |
| C-08 | G/calculated | Formula "pow(2)" rechazada | error | error | ✅ OK | The function pow must have exactly two arguments |
| C-08 | G/calculated | Formula "log(10,2)" aceptada | ok | ok | ✅ OK | — |
| C-09 | G/calculatedsimple | qtype_calculatedsimple_question hereda de qtype_calculated_question (clase vacia) | true | true | ✅ OK | — |
| C-09 | G/calculatedsimple | Metodos propios declarados en la clase calculatedsimple | 0 | 0 | ✅ OK | — |
| CS-01 | G/calculatedsimple | Variante 1 "6" correcto | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| CS-02 | G/calculatedsimple | Variante 2 "7" correcto | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| CS-03 | G/calculatedsimple | Variante 1 "99" => 0 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| CM-01 | G/calculatedmulti | Single: opcion correcta (indice 0 sin barajar) | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| CM-02 | G/calculatedmulti | Single: opcion incorrecta (indice 1) | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| CM-03 | G/calculatedmulti | Single: sin respuesta => gaveup | gaveup f=null | gaveup f=null | ✅ OK | — |
| CM-04 | G/calculatedmulti | Opciones evaluadas en variante 2 (a=3,b=4): {={a}+{b}},{={a}-{b}},{={a}+2*{b}} | 7,-1,11 | 7.00,-1.00,11.00 | ❌ DIFF | — |
| CM-05 | G/calculatedmulti | Multi: marca solo la(s) correcta(s) | gaveup f=null | gaveup f=null | ✅ OK | sin respuesta |
| M-01 | G/match | 4/4 correctos | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| M-02 | G/match | 3/4 correctos => 0.75 | gradedpartial f=0.75 | gradedpartial f=0.75 mark=0.75 | ✅ OK | — |
| M-03 | G/match | 2/4 => 0.5 | gradedpartial f=0.5 | gradedpartial f=0.5 mark=0.5 | ✅ OK | — |
| M-04 | G/match | 0/4 (todos mal) => 0 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| M-05 | G/match | Solo 1 stem contestado y correcto, resto en blanco => 0.25 | gradedpartial f=0.25 | gradedpartial f=0.25 mark=0.25 | ✅ OK | gradable pero no completa |
| M-06 | G/match | Sin respuesta => gaveup | gaveup f=null | gaveup f=null | ✅ OK | — |
| GS-gapselect-1 | G/gapselect | 3/3 huecos correctos | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| GS-gapselect-2 | G/gapselect | Un hueco mal => 2/3 | gradedpartial f=0.666667 | gradedpartial f=0.666667 mark=0.666667 | ✅ OK | — |
| GS-gapselect-3 | G/gapselect | Todos mal => 0 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| GS-gapselect-4 | G/gapselect | Solo el primero contestado bien (resto vacio) => 1/3 | gradedpartial f=0.333333 | gradedpartial f=0.333333 mark=0.333333 | ✅ OK | — |
| GS-gapselect-5 | G/gapselect | Sin respuesta => gaveup | gaveup f=null | gaveup f=null | ✅ OK | — |
| GS-ddwtos-1 | G/ddwtos | 3/3 huecos correctos | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| GS-ddwtos-2 | G/ddwtos | Un hueco mal => 2/3 | gradedpartial f=0.666667 | gradedpartial f=0.666667 mark=0.666667 | ✅ OK | — |
| GS-ddwtos-3 | G/ddwtos | Todos mal => 0 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| GS-ddwtos-4 | G/ddwtos | Solo el primero contestado bien (resto vacio) => 1/3 | gradedpartial f=0.333333 | gradedpartial f=0.333333 mark=0.333333 | ✅ OK | — |
| GS-ddwtos-5 | G/ddwtos | Sin respuesta => gaveup | gaveup f=null | gaveup f=null | ✅ OK | — |
| GS-ddimageortext-1 | G/ddimageortext | 4/4 huecos correctos | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| GS-ddimageortext-2 | G/ddimageortext | Un hueco mal => 3/4 | gradedpartial f=0.75 | gradedpartial f=0.75 mark=0.75 | ✅ OK | — |
| GS-ddimageortext-3 | G/ddimageortext | Todos mal => 0 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| GS-ddimageortext-4 | G/ddimageortext | Solo el primero contestado bien (resto vacio) => 1/4 | gradedpartial f=0.25 | gradedpartial f=0.25 mark=0.25 | ✅ OK | — |
| GS-ddimageortext-5 | G/ddimageortext | Sin respuesta => gaveup | gaveup f=null | gaveup f=null | ✅ OK | — |
| DM-01 | G/ddmarker | 3 marcadores dentro de su zona => 1 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| DM-02 | G/ddmarker | Uno fuera de zona => 2/3 | gradedpartial f=0.666667 | gradedpartial f=0.666667 mark=0.666667 | ✅ OK | — |
| DM-03 | G/ddmarker | Todos fuera => 0 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| DM-04 | G/ddmarker | Circulo: borde exacto (100,50) distancia = radio => dentro | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| DM-05 | G/ddmarker | Circulo: (101,50) distancia 51 > radio => fuera | gradedpartial f=0.666667 | gradedpartial f=0.666667 mark=0.666667 | ✅ OK | — |
| DM-06 | G/ddmarker | Poligono: vertice (0,100) en el borde => dentro | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| DM-07 | G/ddmarker | Poligono: (0,99) fuera | gradedpartial f=0.666667 | gradedpartial f=0.666667 mark=0.666667 | ✅ OK | — |
| DM-08 | G/ddmarker | Marcador extra (2 marcas para el mismo arrastre): 3 aciertos / max(3 zonas, 4 marcas) = 0.75 | gradedpartial f=0.75 | gradedpartial f=0.75 mark=0.75 | ✅ OK | denominador max(zonas, arrastrados) |
| DM-09 | G/ddmarker | Sin respuesta => gaveup | gaveup f=null | gaveup f=null | ✅ OK | — |
| OR-01 | G/ordering | Orden correcto (tipo 4 relativo todos) => 1 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| OR-02 | G/ordering | ABSOLUTE_POSITION (0): B,A,C,D,E,F => 4/6 | gradedpartial f=0.666667 | gradedpartial f=0.666667 mark=0.666667 | ✅ OK | — |
| OR-03 | G/ordering | ALL_OR_NOTHING (-1): B,A,... => 0 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| OR-04 | G/ordering | NEXT_EXCLUDE_LAST (1): 3 de 5 pares => 0.6 | gradedpartial f=0.6 | gradedpartial f=0.6 mark=0.6 | ✅ OK | — |
| OR-05 | G/ordering | NEXT_INCLUDE_LAST (2): 4/6 | gradedpartial f=0.666667 | gradedpartial f=0.666667 mark=0.666667 | ✅ OK | incluye el ultimo (F acaba bien) |
| OR-06 | G/ordering | ONE_PREVIOUS_AND_NEXT (3): 6/10 (calculado a mano) | gradedpartial f=0.6 | gradedpartial f=0.583333 mark=0.583333 | ❌ DIFF | — |
| OR-07 | G/ordering | ALL_PREVIOUS_AND_NEXT (4): 28/30 (calculado a mano) | gradedpartial f=0.933333 | gradedpartial f=0.933333 mark=0.933333 | ✅ OK | — |
| OR-08 | G/ordering | LONGEST_ORDERED_SUBSET (5): LIS=5 => 5/6 | gradedpartial f=0.833333 | gradedpartial f=0.833333 mark=0.833333 | ✅ OK | — |
| OR-09 | G/ordering | LONGEST_CONTIGUOUS_SUBSET (6): C,D,E,F => 4/6 (segun la nota "idem contigua") | gradedpartial f=0.666667 | gradedpartial f=0.833333 mark=0.833333 | ❌ DIFF | — |
| OR-10 | G/ordering | RELATIVE_TO_CORRECT (7): 28/30 | gradedpartial f=0.933333 | gradedpartial f=0.933333 mark=0.933333 | ✅ OK | — |
| OR-11 | G/ordering | Orden inverso con ABSOLUTE: 0/6 => 0 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| OR-12 | G/ordering | Sin respuesta explicita + finish: is_gradable siempre true => estado graded* (no gaveup) | graded* | graded* | ✅ OK | se califica la baraja inicial: f=0.333333 |
| OR-13 | G/ordering | LONGEST_ORDERED_SUBSET (5) con A,C,E,B,D,F: LIS=4 => 4/6 | gradedpartial f=0.666667 | gradedpartial f=0.666667 mark=0.666667 | ✅ OK | — |
| OR-14 | G/ordering | LONGEST_CONTIGUOUS_SUBSET (6) con A,C,E,B,D,F: cadenas de posiciones correctas consecutivas (A,B \| C,D \| E,F) => 2/6 | gradedpartial f=0.333333 | gradedpartial f=0.333333 mark=0.333333 | ✅ OK | contiguo = valores consecutivos en el orden correcto (value == end+1), no adyacencia en la respuesta |
| OR-15 | G/ordering | LONGEST_ORDERED_SUBSET (5) con orden inverso: LIS=1 se ignora (bestcount inicial 1) => 0, no 1/6 | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | los subconjuntos de 1 elemento no cuentan |
| MA-01 | G/multianswer | twosubq: ambas subpreguntas correctas | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| MA-02 | G/multianswer | twosubq: solo la primera correcta (pesos 1 y 1) => 0.5 | gradedpartial f=0.5 | gradedpartial f=0.5 mark=0.5 | ✅ OK | — |
| MA-03 | G/multianswer | twosubq: ambas mal => gradedwrong | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| MA-04 | G/multianswer | twosubq: una mal y otra sin contestar => gradedwrong (combine_states: wrong+gaveup) | gradedwrong f=0 | gradedwrong f=0 mark=0 | ✅ OK | — |
| MA-05 | G/multianswer | fourmc: 4/4 | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| MA-06 | G/multianswer | fourmc: 2/4 => 0.5 | gradedpartial f=0.5 | gradedpartial f=0.5 mark=0.5 | ✅ OK | — |
| MA-07 | G/multianswer | fourmc: sin respuesta => gaveup | gaveup f=null | gaveup f=null | ✅ OK | — |
| CL-01 | G/multianswer-cloze | MULTICHOICE: qtype/peso/single/layout/fracciones | multichoice/1/1/0/[1,0.5,0] | multichoice/1/1/0/[1,0.5,0] | ✅ OK | layout 0=desplegable |
| CL-01 | G/multianswer-cloze | NUMERICAL: peso 2, dos respuestas con tolerancias 0.1 y 2, fracciones 1 y 0.5 | numerical/2/[0.1,2]/[1,0.5] | numerical/2/[0.1,2]/[1,0.5] | ✅ OK | — |
| CL-01 | G/multianswer-cloze | SHORTANSWER: usecase=0, fracciones [1,0.5], comodin *ca* conservado | shortanswer/0/[1,0.5]/*ca* | shortanswer/0/[1,0.5]/*ca* | ✅ OK | — |
| CL-01 | G/multianswer-cloze | SAC (sensible a mayusculas): usecase=1, peso 3 | shortanswer/1/3 | shortanswer/1/3 | ✅ OK | — |
| CL-01 | G/multianswer-cloze | MR (multirespuesta): single=0; dos correctas valen 0.5; la incorrecta resta -0.5 | single=0 [0.5,0.5,-0.5] | single=0 [0.5,0.5,-0.5] | ✅ OK | trampa: las fracciones se REPARTEN al parsear |
| CL-01 | G/multianswer-cloze | MCH horizontal con escape \}: layout=2 y texto "y}z" | layout=2 y}z | layout=2 y}z | ✅ OK | — |
| CL-01 | G/multianswer-cloze | MCVS vertical barajado: layout=1, shuffleanswers=1 | layout=1 shuffle=1 | layout=1 shuffle=1 | ✅ OK | — |
| CL-01 | G/multianswer-cloze | Peso omitido {:SA:...} => defaultmark 1 | 1 | 1 | ✅ OK | — |
| CL-01 | G/multianswer-cloze | NM sin margen => tolerancia 0 | 0 | 0 | ✅ OK | — |
| E-01 | G/essay | Con texto + finish => needsgrading (fraccion null) | needsgrading f=null | needsgrading f=null | ✅ OK | — |
| E-02 | G/essay | Vacio + finish => gaveup | gaveup f=null | gaveup f=null | ✅ OK | — |
| E-03 | G/essay | Sin respuesta => gaveup | gaveup f=null | gaveup f=null | ✅ OK | — |
| E-04 | G/essay | Comportamiento forzado con preferido deferredfeedback | manualgraded | manualgraded | ✅ OK | — |
| E-04 | G/essay | Comportamiento forzado con preferido interactive | manualgraded | manualgraded | ✅ OK | — |
| E-04 | G/essay | Comportamiento forzado con preferido adaptive | manualgraded | manualgraded | ✅ OK | — |
| E-04 | G/essay | Comportamiento forzado con preferido immediatefeedback | manualgraded | manualgraded | ✅ OK | — |
| E-04 | G/essay | Comportamiento forzado con preferido deferredcbm | manualgraded | manualgraded | ✅ OK | — |
| E-05 | G/essay | get_correct_response() = null | null | null | ✅ OK | — |
| E-05 | G/essay | is_same_response ignora el texto identico a la plantilla | true | true | ✅ OK | — |
| E-05 | G/essay | maxwordlimit=3: 4 palabras => no completa | false | false | ✅ OK | — |
| E-05 | G/essay | maxwordlimit=3,min=2: 2 palabras => completa | true | true | ✅ OK | — |
| E-05 | G/essay | min=2: 1 palabra => no completa | false | false | ✅ OK | — |
| D-01 | G/description | Comportamiento | informationitem | informationitem | ✅ OK | — |
| D-01 | G/description | Estado inicial | todo | todo | ✅ OK | — |
| D-01 | G/description | get_expected_data() vacio | [] | [] | ✅ OK | — |
| D-01 | G/description | finish => finished, fraccion null | finished/null | finished/null | ✅ OK | — |
| D-01 | G/description | maxmark de un description anadido con maxmark 1 => get_max_mark() | 1 | 1 | ✅ OK | el slot conserva maxmark aunque no puntua |
| RM-01 | G/random | menu_name() === false (no se crea desde la UI) | false | false | ✅ OK | — |
| RM-01 | G/missingtype | menu_name() === false | false | false | ✅ OK | — |
| RM-01 | G/missingtype | missingtype can_analyse_responses() === false | false | false | ✅ OK | — |
| RM-01 | G/description | description can_analyse_responses() === false | false | false | ✅ OK | — |
| RM-01 | G/multianswer | multianswer can_analyse_responses() === false | false | false | ✅ OK | — |
| RM-01 | G/randomsamatch | randomsamatch can_analyse_responses() === false | false | false | ✅ OK | — |
| RM-01 | G/random | random can_analyse_responses() | false | false | ✅ OK | — |
| RM-01 | G/inventario | Plugins qtype instalados (19 esperados) | 19 | 19 | ✅ OK | calculated,calculatedmulti,calculatedsimple,ddimageortext,ddmarker,ddwtos,description,essay,gapselect,match,missingtype,multianswer,multichoice,numerical,ordering,random,randomsamatch,shortanswer,truefalse |
| RM-02 | G/truefalse | get_random_guess_score = 0.5 | 0.5 | 0.5 | ✅ OK | — |
| RM-02 | G/multichoice | get_random_guess_score simple (1,0,0) = media = 1/3 | 0.333333 | 0.333333 | ✅ OK | — |
| RM-02 | G/multichoice | get_random_guess_score multi = null | null | null | ✅ OK | — |
| RM-02 | G/shortanswer | get_random_guess_score = fraccion de "*" (0.25) | 0.25 | 0.25 | ✅ OK | — |
| MCS-06 | G/multichoice | Umbral: fraccion 0.9999995 (> 0.999999) => gradedright | gradedright f=1 | gradedright f=1 mark=1 | ✅ OK | — |
| MCS-07 | G/multichoice | Umbral: fraccion 0.999998 (< 0.999999) => gradedpartial | gradedpartial f=0.999998 | gradedpartial f=0.999998 mark=0.999998 | ✅ OK | — |
| MCS-08 | G/multichoice | Umbral: fraccion 0.0000005 (< 0.000001) => gradedwrong | gradedwrong f=0.000001 | gradedwrong f=0.000001 mark=0.000001 | ✅ OK | — |
| MCS-09 | G/multichoice | Umbral: fraccion 0.000002 (> 0.000001) => gradedpartial | gradedpartial f=0.000002 | gradedpartial f=0.000002 mark=0.000002 | ✅ OK | — |

### 2. Comportamientos (secuencias de acciones)

| Caso | Grupo | Descripción | Esperado | Observado | OK/DIFF | Explicación |
|---|---|---|---|---|---|---|
| DF-01 | B/deferredfeedback | save toad -> complete; finish -> gradedpartial 0.8 | todo>complete>gradedpartial \| f=0.8 | todo>complete>gradedpartial \| f=0.8 | ✅ OK | — |
| DF-02 | B/deferredfeedback | save vacio -> todo; finish -> gaveup | todo>todo>gaveup \| f=null | todo>todo>gaveup \| f=null | ✅ OK | — |
| DF-03 | B/deferredfeedback | save frog, save newt, finish: gana la ultima respuesta guardada | todo>complete>complete>gradedwrong \| f=0 | todo>complete>complete>gradedwrong \| f=0 | ✅ OK | — |
| DF-04 | B/deferredfeedback | match: 1 stem contestado -> invalid; finish -> gradedpartial | todo>invalid>gradedpartial \| f=0.25 | todo>invalid>gradedpartial \| f=0.25 | ✅ OK | — |
| DF-05 | B/deferredfeedback | save tras finish se descarta (estado y fraccion no cambian) | todo>complete>gradedpartial>gradedpartial \| f=0.8 | todo>complete>gradedpartial>gradedpartial \| f=0.8 | ✅ OK | — |
| DF-06 | B/deferredfeedback | guardar la misma respuesta dos veces no crea paso nuevo (num_steps) | todo>complete>complete \| f=skip | todo>complete>complete \| f=null \| steps=2 | ✅ OK | — |
| DF-07 | B/deferredfeedback | finish + comentario manual 0.5 sobre gradedright => mangrpartial | todo>complete>gradedright>mangrpartial \| f=0.5 | todo>complete>gradedright>mangrpartial \| f=0.5 | ✅ OK | — |
| DF-08 | B/deferredfeedback | gaveup + comentario sin nota => mangaveup (fraccion null) | todo>gaveup>mangaveup \| f=null | todo>gaveup>mangaveup \| f=null | ✅ OK | — |
| DF-09 | B/deferredfeedback | comentario manual con nota fuera de rango (2 > maxmark 1) => excepcion | todo>complete>gradedright>gradedright \| f=1 | todo>complete>gradedright>gradedright \| f=1 | ✅ OK | la excepcion se registra en ERR ERR:core\exception\coding_exception: Coding error detected, it must be fixed by a programmer: Score out of range when processing a manual grading action. |
| IF-01 | B/immediatefeedback | save frog -> todo (complete degradado); submit -> gradedright | todo>todo>gradedright \| f=1 | todo>todo>gradedright \| f=1 | ✅ OK | — |
| IF-02 | B/immediatefeedback | submit newt -> gradedwrong y se bloquea; save frog posterior ignorado | todo>gradedwrong>gradedwrong \| f=0 | todo>gradedwrong>gradedwrong \| f=0 | ✅ OK | — |
| IF-03 | B/immediatefeedback | submit vacio -> invalid; luego submit toad -> gradedpartial 0.8 (sin penalizacion) | todo>invalid>gradedpartial \| f=0.8 | todo>invalid>gradedpartial \| f=0.8 | ✅ OK | — |
| IF-04 | B/immediatefeedback | submit toad y luego finish: fraccion estable 0.8 | todo>gradedpartial>gradedpartial \| f=0.8 | todo>gradedpartial>gradedpartial \| f=0.8 | ✅ OK | — |
| IF-05 | B/immediatefeedback | finish sin responder -> gaveup | todo>gaveup \| f=null | todo>gaveup \| f=null | ✅ OK | — |
| INT-01 | B/interactive | frog al primer intento => gradedright 1 | todo>gradedright \| f=1 | todo>gradedright \| f=1 | ✅ OK | — |
| INT-02 | B/interactive | newt, tryagain, frog => 1-1*penalty = 0.6666667 | todo>todo>todo>gradedright \| f=0.666667 | todo>todo>todo>gradedright \| f=0.666667 \| triesleft=2 | ✅ OK | — |
| INT-03 | B/interactive | newt, newt, frog => 1-2*penalty = 0.3333334 (penalizacion creciente) | todo>todo>todo>todo>todo>gradedright \| f=0.333333 | todo>todo>todo>todo>todo>gradedright \| f=0.333333 | ✅ OK | — |
| INT-04 | B/interactive | tres fallos: tercer intento agota => gradedwrong 0 | todo>todo>todo>todo>todo>gradedwrong \| f=0 | todo>todo>todo>todo>todo>gradedwrong \| f=0 | ✅ OK | — |
| INT-05 | B/interactive | toad (parcial) x3: 0.8 - 2*penalty = 0.1333334 en el ultimo intento | todo>todo>todo>todo>todo>gradedpartial \| f=0.133333 | todo>todo>todo>todo>todo>gradedpartial \| f=0.133333 | ✅ OK | — |
| INT-06 | B/interactive | newt, tryagain, save frog, finish => califica con 1 intento gastado: 0.6666667 | todo>todo>todo>todo>gradedright \| f=0.666667 | todo>todo>todo>todo>gradedright \| f=0.666667 | ✅ OK | — |
| INT-07 | B/interactive | finish sin responder => gaveup | todo>gaveup \| f=null | todo>gaveup \| f=null | ✅ OK | — |
| INT-08 | B/interactive | submit vacio => invalid (no consume intento) | todo>invalid \| f=skip | todo>invalid \| f=null \| triesleft=3 | ✅ OK | — |
| INT-09 | B/interactive | penalty 0.5, 4 intentos (3 pistas): acierta en el 4o => max(0, 1-3*0.5) = 0, estado? | todo>todo>todo>todo>todo>todo>todo>gradedright \| f=0 | todo>todo>todo>todo>todo>todo>todo>gradedright \| f=0 | ✅ OK | trampa: estado gradedright con fraccion 0 |
| INT-10 | B/interactive | multichoice single (1 pista => 2 intentos): mal, tryagain, bien => 0.6666667 | todo>todo>todo>gradedright \| f=0.666667 | todo>todo>todo>gradedright \| f=0.666667 | ✅ OK | — |
| INT-11 | B/interactive | Pregunta SIN pistas: 1 solo intento; submit incorrecto => gradedwrong directo | todo>gradedwrong \| f=0 | todo>gradedwrong \| f=0 | ✅ OK | — |
| ICB-01 | B/interactivecountback | match + preferido interactive => comportamiento elegido | interactivecountback | interactivecountback | ✅ OK | — |
| ICB-01 | B/interactivecountback | 2 stems fallan 1a vez, luego todos bien => (2*1 + 2*(1-0.3333333))/4 = 0.8333333 (countback) | 0.833333 | 0.833333 | ✅ OK | interactive normal daria 0.6666667 |
| ICB-01 | B/interactivecountback | Acierta todo al primer intento => 1 | 1 | 1 | ✅ OK | — |
| ICB-01 | B/interactivecountback | Preferido interactive con gapselect => comportamiento | interactivecountback | interactivecountback | ✅ OK | depende de ser question_graded_automatically_with_countback |
| ICB-01 | B/interactivecountback | Preferido interactive con ddwtos => comportamiento | interactivecountback | interactivecountback | ✅ OK | depende de ser question_graded_automatically_with_countback |
| ICB-01 | B/interactivecountback | Preferido interactive con ddimageortext => comportamiento | interactivecountback | interactivecountback | ✅ OK | depende de ser question_graded_automatically_with_countback |
| ICB-01 | B/interactivecountback | Preferido interactive con multianswer => comportamiento | interactivecountback | interactivecountback | ✅ OK | depende de ser question_graded_automatically_with_countback |
| ICB-01 | B/interactivecountback | Preferido interactive con ddmarker => comportamiento | interactivecountback | interactivecountback | ✅ OK | depende de ser question_graded_automatically_with_countback |
| ICB-01 | B/interactivecountback | Preferido interactive con ordering => comportamiento | interactive | interactive | ✅ OK | depende de ser question_graded_automatically_with_countback |
| ICB-01 | B/interactivecountback | Preferido interactive con calculated => comportamiento | interactive | interactive | ✅ OK | depende de ser question_graded_automatically_with_countback |
| ICB-01 | B/interactivecountback | Preferido interactive con multichoice => comportamiento | interactive | interactive | ✅ OK | depende de ser question_graded_automatically_with_countback |
| ICB-01 | B/interactivecountback | Preferido interactive con shortanswer => comportamiento | interactive | interactive | ✅ OK | depende de ser question_graded_automatically_with_countback |
| ICB-01 | B/interactivecountback | Preferido interactive con numerical => comportamiento | interactive | interactive | ✅ OK | depende de ser question_graded_automatically_with_countback |
| ICB-01 | B/interactivecountback | Preferido interactive con truefalse => comportamiento | interactive | interactive | ✅ OK | depende de ser question_graded_automatically_with_countback |
| ICB-01 | B/interactivecountback | Preferido interactive con essay => comportamiento | manualgraded | manualgraded | ✅ OK | depende de ser question_graded_automatically_with_countback |
| AD-01 | B/adaptive | newt (0), frog (1-1*pen=0.6667), toad (no baja): finish => 0.6666667 | todo>todo>complete>complete>gradedpartial \| f=0.666667 | todo>todo>complete>complete>gradedpartial \| f=0.666667 | ✅ OK | — |
| AD-02 | B/adaptive | frog al primer submit => fraccion 1, no se cierra hasta finish | todo>complete \| f=1 | todo>complete \| f=1 | ✅ OK | — |
| AD-03 | B/adaptive | misma respuesta enviada dos veces => no crea paso (DISCARD) | todo>todo>todo \| f=0 | todo>todo>todo \| f=0 \| steps=2 | ✅ OK | — |
| AD-04 | B/adaptive | solo save frog + finish => califica la guardada: 1 | todo>todo>gradedright \| f=1 | todo>todo>gradedright \| f=1 | ✅ OK | — |
| AD-05 | B/adaptive | submit vacio => invalid | todo>invalid \| f=skip | todo>invalid \| f=null | ✅ OK | — |
| AD-06 | B/adaptive | finish sin responder => gaveup con fraccion 0 (no null) | todo>gaveup \| f=0 | todo>gaveup \| f=0 | ✅ OK | — |
| AD-07 | B/adaptive | frog, newt: nota = maximo historico 1 (no baja) | todo>complete>complete>gradedright \| f=1 | todo>complete>complete>gradedwrong \| f=1 | ❌ DIFF | trampa: el estado final sigue la ultima respuesta cruda; la fraccion es el maximo historico |
| AD-08 | B/adaptive | newt, toad: 0.8 - 1*0.3333333 = 0.4666667 | todo>todo>todo>gradedpartial \| f=0.466667 | todo>todo>todo>gradedpartial \| f=0.466667 | ✅ OK | — |
| ADN-01 | B/adaptivenopenalty | newt, toad => 0.8 (sin penalizacion) | todo>todo>todo>gradedpartial \| f=0.8 | todo>todo>todo>gradedpartial \| f=0.8 | ✅ OK | — |
| ADN-02 | B/adaptivenopenalty | newt, toad, frog, toad => maximo 1 | todo>todo>todo>complete>complete>gradedright \| f=1 | todo>todo>todo>complete>complete>gradedpartial \| f=1 | ❌ DIFF | trampa: estado final = ultima respuesta cruda (toad parcial) |
| DC-01 | B/deferredcbm | frog con certeza 3 => fraccion 3 | todo>complete>gradedright \| f=3 | todo>complete>gradedright \| f=3 \| estado final=gradedright | ✅ OK | — |
| DC-02 | B/deferredcbm | newt con certeza 3 => fraccion -6 | todo>complete>gradedwrong \| f=-6 | todo>complete>gradedwrong \| f=-6 \| estado final=gradedwrong | ✅ OK | — |
| DC-03 | B/deferredcbm | frog con certeza 2 => fraccion 2 | todo>complete>gradedright \| f=2 | todo>complete>gradedright \| f=2 \| estado final=gradedright | ✅ OK | — |
| DC-04 | B/deferredcbm | newt con certeza 2 => fraccion -2 | todo>complete>gradedwrong \| f=-2 | todo>complete>gradedwrong \| f=-2 \| estado final=gradedwrong | ✅ OK | — |
| DC-05 | B/deferredcbm | frog con certeza 1 => fraccion 1 | todo>complete>gradedright \| f=1 | todo>complete>gradedright \| f=1 \| estado final=gradedright | ✅ OK | — |
| DC-06 | B/deferredcbm | newt con certeza 1 => fraccion 0 | todo>complete>gradedwrong \| f=0 | todo>complete>gradedwrong \| f=0 \| estado final=gradedwrong | ✅ OK | — |
| DC-07 | B/deferredcbm | toad con certeza 3 => fraccion 2.4 | todo>complete>gradedpartial \| f=2.4 | todo>complete>gradedpartial \| f=2.4 \| estado final=gradedpartial | ✅ OK | — |
| DC-08 | B/deferredcbm | toad con certeza 2 => fraccion 1.6 | todo>complete>gradedpartial \| f=1.6 | todo>complete>gradedpartial \| f=1.6 \| estado final=gradedpartial | ✅ OK | — |
| DC-09 | B/deferredcbm | frog SIN certeza (save) + finish: certeza asumida | todo>invalid>gradedright \| f=1 | todo>invalid>gradedright \| f=1 \| f=1 certeza=null asumida=1 | ✅ OK | certeza ausente en finish => _assumedcertainty = 1 (baja): 1*1 |
| DC-10 | B/deferredcbm | save frog sin certeza => invalid (gradable pero incompleta) | todo>invalid \| f=skip | todo>invalid \| f=null | ✅ OK | — |
| DC-11 | B/deferredcbm | get_max_fraction() = 3 | 3 | 3 | ✅ OK | — |
| DC-11 | B/deferredcbm | get_min_fraction() = -6 | -6 | -6 | ✅ OK | — |
| DC-11 | B/immediatecbm | get_max_fraction() = 3 | 3 | 3 | ✅ OK | — |
| DC-11 | B/immediatecbm | get_min_fraction() = -6 | -6 | -6 | ✅ OK | — |
| IC-01 | B/immediatecbm | submit frog + certeza 2 => gradedright, fraccion 2 | todo>gradedright \| f=2 | todo>gradedright \| f=2 | ✅ OK | — |
| IC-02 | B/immediatecbm | submit frog SIN certeza => invalid | todo>invalid \| f=skip | todo>invalid \| f=null | ✅ OK | — |
| IC-03 | B/immediatecbm | submit newt + certeza 3 => -6 | todo>gradedwrong \| f=-6 | todo>gradedwrong \| f=-6 | ✅ OK | — |
| MG-01 | B/manualgraded | shortanswer: save frog + finish => needsgrading (no autocalifica) | todo>complete>needsgrading \| f=null | todo>complete>needsgrading \| f=null | ✅ OK | — |
| MG-02 | B/manualgraded | finish sin respuesta => gaveup | todo>gaveup \| f=null | todo>gaveup \| f=null | ✅ OK | — |
| MG-03 | B/manualgraded | needsgrading + nota 0.8 => mangrpartial | todo>complete>needsgrading>mangrpartial \| f=0.8 | todo>complete>needsgrading>mangrpartial \| f=0.8 | ✅ OK | — |
| MG-04 | B/manualgraded | nota 1 => mangrright | todo>complete>needsgrading>mangrright \| f=1 | todo>complete>needsgrading>mangrright \| f=1 | ✅ OK | — |
| MG-05 | B/manualgraded | nota 0 => mangrwrong | todo>complete>needsgrading>mangrwrong \| f=0 | todo>complete>needsgrading>mangrwrong \| f=0 | ✅ OK | — |
| MG-06 | B/manualgraded | nota 3 con maxmark 2 (fuera de rango) => excepcion y sigue needsgrading | todo>complete>needsgrading>needsgrading \| f=null | todo>complete>needsgrading>needsgrading \| f=null | ✅ OK |  ERR:core\exception\coding_exception: Coding error detected, it must be fixed by a programmer: Score out of range when processing a manual grading action. |
| MG-07 | B/manualgraded | essay: comentario sin nota sobre needsgrading => estado | todo>complete>needsgrading>needsgrading \| f=null | todo>complete>needsgrading>needsgrading \| f=null | ✅ OK | informativo: comentario sin nota no sale de needsgrading |
| II-01 | B/informationitem | description: save => se descarta (sigue todo) | todo>todo \| f=null | todo>todo \| f=null | ✅ OK | — |
| II-02 | B/informationitem | seen => complete | todo>complete \| f=null | todo>complete \| f=null | ✅ OK | — |
| II-03 | B/informationitem | finish => finished (fraccion null) | todo>finished \| f=null | todo>finished \| f=null | ✅ OK | — |
| II-04 | B/informationitem | comentario con nota => excepcion (no se puede calificar) | todo>finished>finished \| f=null | todo>finished>finished \| f=null | ✅ OK |  ERR:core\exception\coding_exception: Coding error detected, it must be fixed by a programmer: Information items cannot be graded. |

### 3. Totales del uso

| Caso | Grupo | Descripción | Esperado | Observado | OK/DIFF | Explicación |
|---|---|---|---|---|---|---|
| T-01 | T/total | get_total_mark() mientras hay un ensayo needsgrading => null (no 4.4) | null | null | ✅ OK | el total solo existe cuando todas las notas estan calificadas |
| T-01 | T/total | get_question_attempt(essay)->get_state() = needsgrading | needsgrading | needsgrading | ✅ OK | — |
| T-01 | T/total | maxmark del slot description = 0 y mark null | 0/null | 0/null | ✅ OK | — |
| T-01 | T/total | Tras calificar el ensayo 4/5 => total 8.4 | 8.4 | 8.4 | ✅ OK | — |
| T-01 | T/total | Estado ensayo => mangrpartial | mangrpartial | mangrpartial | ✅ OK | — |

### 4. Estados, umbrales y arquetipos

| Caso | Grupo | Descripción | Esperado | Observado | OK/DIFF | Explicación |
|---|---|---|---|---|---|---|
| S-01 | S/estados | Predicados de 'todo' [activo,terminado,calificado,comentado] | 1,0,0,0 | 1,0,0,0 | ✅ OK | — |
| S-01 | S/estados | Predicados de 'invalid' [activo,terminado,calificado,comentado] | 1,0,0,0 | 1,0,0,0 | ✅ OK | — |
| S-01 | S/estados | Predicados de 'complete' [activo,terminado,calificado,comentado] | 1,0,0,0 | 1,0,0,0 | ✅ OK | — |
| S-01 | S/estados | Predicados de 'needsgrading' [activo,terminado,calificado,comentado] | 0,1,0,0 | 0,1,0,0 | ✅ OK | — |
| S-01 | S/estados | Predicados de 'finished' [activo,terminado,calificado,comentado] | 0,1,0,0 | 0,1,0,0 | ✅ OK | — |
| S-01 | S/estados | Predicados de 'gaveup' [activo,terminado,calificado,comentado] | 0,1,0,0 | 0,1,0,0 | ✅ OK | — |
| S-01 | S/estados | Predicados de 'gradedwrong' [activo,terminado,calificado,comentado] | 0,1,1,0 | 0,1,1,0 | ✅ OK | — |
| S-01 | S/estados | Predicados de 'gradedpartial' [activo,terminado,calificado,comentado] | 0,1,1,0 | 0,1,1,0 | ✅ OK | — |
| S-01 | S/estados | Predicados de 'gradedright' [activo,terminado,calificado,comentado] | 0,1,1,0 | 0,1,1,0 | ✅ OK | — |
| S-01 | S/estados | Predicados de 'manfinished' [activo,terminado,calificado,comentado] | 0,1,0,1 | 0,1,0,1 | ✅ OK | — |
| S-01 | S/estados | Predicados de 'mangaveup' [activo,terminado,calificado,comentado] | 0,1,0,1 | 0,1,0,1 | ✅ OK | — |
| S-01 | S/estados | Predicados de 'mangrwrong' [activo,terminado,calificado,comentado] | 0,1,1,1 | 0,1,1,1 | ✅ OK | — |
| S-01 | S/estados | Predicados de 'mangrpartial' [activo,terminado,calificado,comentado] | 0,1,1,1 | 0,1,1,1 | ✅ OK | — |
| S-01 | S/estados | Predicados de 'mangrright' [activo,terminado,calificado,comentado] | 0,1,1,1 | 0,1,1,1 | ✅ OK | — |
| S-01 | S/estados | Existen exactamente los 16 estados nombrados en la nota | 16 | 16 | ✅ OK | — |
| S-01 | S/estados | corresponding_commented_state: todo con fraccion 0.5 | mangrpartial | EXCEPCION | ❌ DIFF | — |
| S-01 | S/estados | corresponding_commented_state: needsgrading con fraccion 1 | mangrright | mangrright | ✅ OK | — |
| S-01 | S/estados | corresponding_commented_state: gradedwrong con fraccion 0 | mangrwrong | mangrwrong | ✅ OK | — |
| S-01 | S/estados | corresponding_commented_state: finished con fraccion null | manfinished | manfinished | ✅ OK | — |
| S-01 | S/estados | corresponding_commented_state: gaveup con fraccion null | mangaveup | mangaveup | ✅ OK | — |
| S-01 | S/estados | corresponding_commented_state: gaveup con fraccion 0.5 | mangrpartial | mangrpartial | ✅ OK | — |
| S-02 | S/arquetipos | Comportamientos arquetipicos (8) | adaptive,adaptivenopenalty,deferredcbm,deferredfeedback,immediatecbm,immediatefeedback,interactive,manualgraded | adaptive,adaptivenopenalty,deferredcbm,deferredfeedback,immediatecbm,immediatefeedback,interactive,manualgraded | ✅ OK | — |
| S-02 | S/arquetipos | Plugins qbehaviour instalados (11) | adaptive,adaptivenopenalty,deferredcbm,deferredfeedback,immediatecbm,immediatefeedback,informationitem,interactive,interactivecountback,manualgraded,missing | adaptive,adaptivenopenalty,deferredcbm,deferredfeedback,immediatecbm,immediatefeedback,informationitem,interactive,interactivecountback,manualgraded,missing | ✅ OK | — |
| S-02 | S/arquetipos | MARK_TOLERANCE = 5e-8 | 5.0E-8 | 5.0E-8 | ✅ OK | — |

### 5. Versionado, quiz, aleatorias y persistencia (BD real)

| Caso | Grupo | Descripción | Esperado | Observado | OK/DIFF | Explicación |
|---|---|---|---|---|---|---|
| V-00 | V/setup | Categoria de las preguntas es HIJA de top (no top directo) | true | true | ✅ OK | qbank cm 839 ctx 4926 cat 188 |
| V-01 | V/setup | Pregunta v1 creada en la categoria hija; version=1 | 1/188 | 1/188 | ✅ OK | — |
| V-02 | V/setup | quiz_add_quiz_question guarda question_references.version = NULL ("Always latest") y apunta a la bank entry, no a la pregunta | null/363 | null/363 | ✅ OK | — |
| V-03 | V/setup | Intento 1 referencia question.id de la v1 | 381 | 381 | ✅ OK | — |
| V-04 | V/setup | Editar crea FILA question NUEVA y version 2 en la misma bank entry | 1,2 / ids distintos | 1,2 / ids distintos | ✅ OK | q1=381 q2=382 |
| V-05 | V/setup | Intento 1 (en curso) sigue mostrando el texto v1 tras crear v2 | Texto v1 | Texto v1 | ✅ OK | id pregunta=381 |
| V-05b | V/setup | question_attempts.questionid del intento 1 sigue = v1 | 381 | 381 | ✅ OK | — |
| V-05c | V/setup | _order del intento 1 invariable tras la nueva version (ids = answers de la v1) | true | true | ✅ OK | _order=904,905,907,906 |
| V-06 | V/setup | Responder "Alfa" (correcta en v1, incorrecta en v2) y terminar => se califica con la v1: mark=1 | 1 | 1 | ✅ OK | estado gradedright |
| V-07 | V/setup | Intento 2 usa la ultima version (v2) con "Always latest" | 382 | 382 | ✅ OK | — |
| V-08 | V/setup | Tras fijar la version 1 en el slot, el intento 3 usa v1 | 381 | 381 | ✅ OK | — |
| V-09 | V/setup | update_slot_version(null) restablece "Always latest": intento 4 usa v2 | 382 | 382 | ✅ OK | version en references=null |
| V-10 | V/setup | Version 3 en estado draft: el intento 5 sigue usando la ultima version LISTA (v2) | 382 | 382 | ✅ OK | v3 version=3 status=draft |
| V-11 | V/setup | Paso 0 de un intento con multichoice barajada guarda variable "_order" (ids de question_answers separados por coma) | true | true | ✅ OK | vars=_order |
| V-12 | V/setup | Cada intento tiene su propio _order (5 intentos: al menos 2 ordenes distintos) | true | true | ✅ OK | 904,905,907,906 \| 908,909,911,910 \| 906,905,904,907 \| 910,909,911,908 \| 911,910,909,908 |
| V-13 | V/setup | Recargar el intento 2 reproduce el mismo orden (get_order == _order guardado) | 908,909,911,910 | 908,909,911,910 | ✅ OK | — |
| V-20 | V/setup | Slot aleatorio: fila en question_set_references (NO en question_references) | set_ref=1 ref=0 | set_ref=1 ref=0 | ✅ OK | — |
| V-21 | V/setup | filtercondition JSON con filter.category.values=[cat] e includesubcategories=false | [191]/false | [191]/false | ✅ OK | questionscontextid=4926 json={"filter":{"category":{"jointype":1,"values":[191],"filteroptions":{"includesubcategories":false}}}} |
| V-22 | V/setup | 4 intentos aleatorios: todas las preguntas salen de la categoria (ready, sin subcategoria, sin draft) | true | true | ✅ OK | sorteadas=387,386,384,385 pool=384,385,386,387 draft=388 sub=389 |
| V-23 | V/setup | 4 intentos del mismo usuario con 4 candidatas: el sorteo evita repetir (4 distintas) | 4 | 4 | ✅ OK | — |
| V-24 | V/setup | Quinto intento (pool agotado): sigue sorteando de la categoria | true | true | ✅ OK | q=386 |
| V-25 | V/setup | includesubcategories=true: la pregunta de la subcategoria entra en el sorteo (12 intentos) y el draft nunca | sub=true draft=false | sub=true draft=false | ✅ OK | sorteadas=389,389,386,387,385,384,384,387,386,385,389,385 |
| V-52 | V/setup | validate_can_regrade_with_other_version(v1 -> v2, mismo n de opciones) = null (permitido) | null | null | ✅ OK | — |
| V-53 | V/setup | validate_can_regrade_with_other_version(multichoice -> truefalse) devuelve mensaje de error | mensaje | mensaje | ✅ OK | Cannot regrade with a question of a different type. |
| V-50 | V/setup | Se borra una opcion despues de iniciar el intento: el intento carga y fabrica una "opcion borrada" (id=0, fraccion 0, clase notifyproblem) | id=0 f=0 notifyproblem=true | id=0 f=0 notifyproblem=true | ✅ OK | apply_attempt_state de multichoice |
| V-51 | V/setup | Responder la opcion borrada y terminar => 0 (no se rompe el intento) | gradedwrong f=0 | gradedwrong f=0 | ✅ OK | — |
| V-3truefalse | V/persistencia/truefalse | Guardar y recargar el quba (truefalse): estado y mark idénticos | gradedright f=1 steps=3 | gradedright f=1 steps=3 | ✅ OK | filas: steps=3 step_data=2 vars=-finish,answer |
| V-3multichoice | V/persistencia/multichoice | Guardar y recargar el quba (multichoice): estado y mark idénticos | gradedright f=1 steps=3 | gradedright f=1 steps=3 | ✅ OK | filas: steps=3 step_data=3 vars=-finish,_order,answer |
| V-3shortanswer | V/persistencia/shortanswer | Guardar y recargar el quba (shortanswer): estado y mark idénticos | gradedright f=1 steps=3 | gradedright f=1 steps=3 | ✅ OK | filas: steps=3 step_data=2 vars=-finish,answer |
| V-3numerical | V/persistencia/numerical | Guardar y recargar el quba (numerical): estado y mark idénticos | gradedright f=1 steps=3 | gradedright f=1 steps=3 | ✅ OK | filas: steps=3 step_data=3 vars=-finish,_separators,answer |
| V-3essay | V/persistencia/essay | Guardar y recargar el quba (essay): estado y mark idénticos | needsgrading f=null steps=3 | needsgrading f=null steps=3 | ✅ OK | filas: steps=3 step_data=3 vars=-finish,answer,answerformat |
| V-3match | V/persistencia/match | Guardar y recargar el quba (match): estado y mark idénticos | gradedright f=1 steps=3 | gradedright f=1 steps=3 | ✅ OK | filas: steps=3 step_data=6 vars=-finish,_choiceorder,_stemorder,sub0,sub1,sub2 |
| V-3multianswer | V/persistencia/multianswer | Guardar y recargar el quba (multianswer): estado y mark idénticos | gradedright f=1 steps=3 | gradedright f=1 steps=3 | ✅ OK | filas: steps=3 step_data=4 vars=-finish,_sub2_order,sub1_answer,sub2_answer |
| V-3ddwtos | V/persistencia/ddwtos | Guardar y recargar el quba (ddwtos): estado y mark idénticos | gradedright f=1 steps=3 | gradedright f=1 steps=3 | ✅ OK | filas: steps=3 step_data=7 vars=-finish,_choiceorder1,_choiceorder2,_choiceorder3,p1,p2,p3 |
| V-3ordering | V/persistencia/ordering | Guardar y recargar el quba (ordering): estado y mark idénticos | gradedright f=1 steps=3 | gradedright f=1 steps=3 | ✅ OK | filas: steps=3 step_data=4 vars=-finish,_correctresponse,_currentresponse,response_400 |
| V-3description | V/persistencia/description | Guardar y recargar el quba (description): estado y mark idénticos | finished f=null steps=2 | finished f=null steps=2 | ✅ OK | filas: steps=2 step_data=1 vars=-finish |
| V-3calculatedsimple | V/persistencia/calculatedsimple | Guardar y recargar el quba (calculatedsimple): estado y mark idénticos | gradedright f=1 steps=3 | gradedright f=1 steps=3 | ✅ OK | filas: steps=3 step_data=5 vars=-finish,_separators,_var_a,_var_b,answer |
| V-40 | V/persistencia/calculatedsimple | Datasets en BD: 2 definiciones (a,b); el formulario trae 20 numeros intercalados => 10 items por definicion = 20 filas | 2/20/10 | 2/20/10 | ✅ OK | definiciones/items/num_variants |
| V-41 | V/persistencia/calculatedsimple | 12 intentos: variante aleatoria en 1..20 y _var_a/_var_b en el paso 0 | true | true | ✅ OK | variantes=3,9,2,5,5,5,4,9,10,2,7,1 |

## Lecciones para la nueva plataforma

- **Un oráculo ejecutable**: conservar este script como *caso dorado* y portar la tabla (id, qtype, definición, respuesta, estado/fracción esperados) a un fichero de datos (JSON/YAML) que ejecuten **tanto** Moodle como la nueva implementación Java; ver [[0009-oraculo-casos-dorados]]. Los casos con `trampa` deben quedar como pruebas de regresión.
- **Separar estado y nota** (hallazgo 1): `Step{state, fraction, rawFraction, behaviourVars, qtData}`; el estado final de `adaptive`/`interactive`/CBM no es función de la fracción. Admitir fracciones fuera de `[0,1]` (negativas por opción, CBM 3/-6).
- **Congelar en el paso 0** `_order`, `_choiceorder`, `_stemorder`, `_var_*`, `_correctresponse`, `_separators` y el `question_version_id`: es lo que hace estable la revisión tras editar (V-05/V-06/V-13) y evita romper intentos al borrar opciones (V-50).
- **Versionado inmutable**: editar = nueva fila/versión; los slots referencian `(entry, version|null)`; `null` = última **lista** (no `draft`); versión fija opcional. Las aleatorias son un **filtro JSON** sobre categoría (+ subcategorías/etiquetas) con selección que **evita repetir** al mismo usuario.
- **Numérica**: pipeline explícito *normalizar con locale → buscar primera respuesta cuyo intervalo contenga (valor crudo **o** valor×multiplicador) → penalizar unidad*; documentar que una unidad errónea sigue dando nota parcial y que `UNITNONE` no debe llevar penalización de unidad. Guardar `_separators` en el intento.
- **Fórmulas** de `calculated`: lista blanca (16 casos de validador) con evaluador propio, nunca `eval`; tolerancia sobre el valor **sin redondear** y mostrar la respuesta correcta con el mismo criterio con que se acepta.
- **ordering**: replicar los 8 modos con sus matices (centinela del modo 3, "contiguo" del modo 6, ignorar subconjuntos de 1, `is_gradable` siempre `true`) o simplificar a 3-4 modos documentados.
- **countback** (`interactivecountback`): solo para tipos con partes (`match`, `gapselect`, `ddwtos`, `ddimageortext`, `multianswer`, `ddmarker`); implementar `computeFinalGrade(responses, penalty)` por parte.
- **Persistencia**: 2 pasos + 1-7 variables por pregunta; el coste está en el INSERT (~2 ms/pregunta en PostgreSQL local): insertar en **lote** y guardar pasos/variables como filas append-only o `jsonb` por paso.
- **Pruebas**: no depender de los helpers de pruebas de Moodle (arrastran PHPUnit); derivar siempre las respuestas de `get_correct_response()` del intento iniciado (barajados).

## Rutas clave en el código

- Motor: `question/engine/lib.php` (`question_engine`, `question_utils::MARK_TOLERANCE` L866), `questionusage.php` (`process_all_actions`, `finish_all_questions`, `manual_grade`, `get_total_mark`, `validate_can_regrade_with_other_version` L907), `questionattempt.php` (`process_action` L1358, manual L1167, `validate_can_regrade…` L1411), `states.php` (`corresponding_commented_state` L261/363/371/385/404).
- Tipos: `question/type/numerical/question.php` (L40-283, tolerancias L371-424), `calculated/question.php` + `calculated/questiontype.php` (`qtype_calculated_find_formula_errors`), `ordering/question.php` (L287-376 modos, L495-514 centinela, L522-623 subconjuntos), `ddmarker/question.php` (L150-260, `get_right_choice_for`) y `shapes.php`, `multianswer/questiontype.php` (`qtype_multianswer_extract_question` L322-379), `multichoice/question.php` (L62-119 `_order`, opción borrada, regrade con otra versión), `essay/question.php`.
- Comportamientos: `question/behaviour/{deferredfeedback,immediatefeedback,interactive,interactivecountback,adaptive,adaptivenopenalty,deferredcbm,immediatecbm,manualgraded,informationitem}/behaviour.php`, `behaviourbase.php` (CBM L731-748, comentario manual L492-526).
- Versionado y quiz: `mod/quiz/classes/structure.php` (`update_slot_version` L1193, `add_random_questions` L1685), `mod/quiz/classes/question/bank/qbank_helper.php`, `mod/quiz/locallib.php` (`quiz_add_quiz_question` L1749, `quiz_prepare_and_start_new_attempt` L2085), `question/type/questiontypebase.php` (`save_question` L365: crea versión).
- Script de esta validación: `memory/attachments/moodle-lab/validacion-motor-preguntas.php`; casos G/B/T/S/V/P en una sola tabla; ver [[moodle-validacion-calificaciones-casos-dorados]] para el mismo estilo.
