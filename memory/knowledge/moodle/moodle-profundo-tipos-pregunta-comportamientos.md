---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, evaluacion, qtype, qbehaviour, estadisticas, validacion]
---

# Moodle 5.0.11 — Tipos de pregunta, comportamientos y estadísticas de calidad (análisis profundo)

Complementa (no repite) [[moodle-motor-preguntas]] y [[moodle-banco-preguntas]]. Aquí se documenta **cada `qtype_*` y cada `qbehaviour_*` leyendo el código real**: tablas propias, formato de la respuesta (`question_attempt_step_data`), fórmula exacta de calificación, estados y transiciones, y qué métricas de calidad se calculan. Todas las rutas son relativas a la raíz del código Moodle 5.0.11. Modelo de datos destino: [[moodle-evaluacion-modelo-postgresql]]; síntesis: [[moodle-sintesis-nueva-plataforma]].

> [!success] Verificación empírica (2026-10-06)
> Esta nota se contrastó con la instancia real en [[moodle-validacion-motor-preguntas]] (362 comprobaciones, 356 OK). Convención: **`✅ verificado en instancia`** = observado y coincide; **`❌ corregido`** = la versión anterior (solo leída en código) era errónea o imprecisa y se ha reescrito; **`⚠ no verificado`** = sigue siendo lectura de código (sección 5, estadísticas). Casos citados como `TF-01`, `OR-06`… son ids de la tabla de esa nota; script en `memory/attachments/moodle-lab/validacion-motor-preguntas.php`.

> [!info] Inventario real de `question/type/` en 5.0.11 (19 carpetas + 3 de apoyo)
> `calculated`, `calculatedmulti`, `calculatedsimple`, `ddimageortext`, `ddmarker`, `ddwtos`, `description`, `essay`, `gapselect`, `match`, `missingtype`, `multianswer`, `multichoice`, `numerical`, `ordering`, `random`, `randomsamatch`, `shortanswer`, `truefalse`. **No existen** `regexp`, `pmatch`, `ddwtos`-variantes ni `stack` (son plugins de terceros). `ordering` ya es núcleo. ✅ verificado en instancia (RM-01: 19 plugins `qtype`, 11 `qbehaviour`). `missingtype` y `random` son marcadores sin UI de creación (`menu_name()` devuelve `false`: `question/type/missingtype/questiontype.php:42`, `question/type/random/questiontype.php`).

## 1. Convenciones transversales del cálculo

| Concepto | Valor exacto | Dónde |
|---|---|---|
| Rango de `fraction` | `[get_min_fraction(), get_max_fraction()]`; por defecto `[0,1]`. `multichoice` simple devuelve el mínimo de `answers.fraction` (puede ser negativo) — ✅ verificado en instancia (MCS-02: opción de -1/3 ⇒ fracción -0,3333 conservada; multi se recorta a 0, MCM-03/04; CBM llega a 3 y -6, DC-01/02) | `question/type/questionbase.php:318,330`; `multichoice/question.php:211-218` |
| Umbrales de estado | `fraction < 0.000001` -> `gradedwrong`; `> 0.999999` -> `gradedright`; resto `gradedpartial` — ✅ verificado en instancia (MCS-06..09: 0,9999995 ⇒ right; 0,999998 ⇒ partial; 0,0000005 ⇒ wrong; 0,000002 ⇒ partial; MCM-05: 3×0,3333333 ⇒ right) | `question/engine/states.php:225-233` |
| Estado manual equivalente | `null` -> `needsgrading`; mismos umbrales -> `mangrwrong/mangrpartial/mangrright` — ✅ verificado en instancia (MG-03..05, S-01) | `question/engine/states.php:236-250` |
| `MARK_TOLERANCE` | `0.00000005` (comparaciones de nota) — ✅ verificado en instancia (S-02) | `question/engine/lib.php:866` |
| Penalización por defecto de una pregunta nueva | `penalty = 0.3333333` (1/3); `defaultmark = 1`; rango válido `0..1` | `question/type/questiontypebase.php:383,411,1405-1406` |
| `question_answers.fraction` | `-1..1`; el `*` en texto significa "cualquier respuesta" (shortanswer, numerical) | `questiontypebase.php` |
| Nota final | `mark = fraction * maxmark` (maxmark es del slot del quiz, no de la pregunta) — ✅ verificado en instancia (TF-04 2,5; SA-20 3,2; T-01 total 8,4). ✅ `get_total_mark()` es `null` mientras haya un ensayo `needsgrading` (T-01) | `question/engine/questionattempt.php` |
| Calificación = función pura | `grade_response(array $response): [fraction, state]` no tiene efectos secundarios; el **comportamiento** decide cuándo llamarla | todos los `*/question.php` |
| Contratos por respuesta | `get_expected_data()` (campos aceptados y su PARAM), `is_complete_response()` (¿se puede enviar?), `is_gradable_response()` (¿hay algo que calificar?), `is_same_response()` (¿cambió?), `summarise_response()` (texto plano para informes), `classify_response()` (estadística), `get_correct_response()` | `question/type/questionbase.php` |
| Datos fijados al empezar | `start_attempt($step,$variant)` guarda en `step_data` variables con prefijo `_` (orden barajado, variante, valores de dataset); `apply_attempt_state()` las restaura al reabrir — ✅ verificado en instancia (V-11..V-13: `_order` en el paso 0 y reproducido al recargar; `_separators`, `_var_a/_var_b`, `_choiceorder*`, `_stemorder`, `_correctresponse` observados en BD, sección 6.3 de la nota de validación) | `multichoice/question.php:62-70`, `match/question.php:61-73` |
| Recalificar con otra versión | `validate_can_regrade_with_other_version()` + `update_attempt_state_data_for_new_version()` mapean ids de opciones viejos a nuevos — ✅ verificado en instancia la validación (V-52 v1→v2 permitido, V-53 multichoice→truefalse rechazado: "Cannot regrade with a question of a different type"); ⚠ no se ejecutó el regrade completo | `multichoice/question.php:95-119` |

## 2. Tabla maestra de los tipos de pregunta

| qtype | Tablas propias (columnas clave) | Campo(s) de respuesta (`qt` vars) | Calificación (resumen) | Comportamiento forzado | Prioridad nueva plataforma |
|---|---|---|---|---|---|
| `multichoice` | `qtype_multichoice_options(layout, single, shuffleanswers, answernumbering, shownumcorrect, showstandardinstruction, 3 feedbacks combinados)` + `question_answers` | simple: `answer` (índice en `_order`); múltiple: `choiceN` (0/1) ✅ verificado en instancia | simple: `fraction` de la opción; múltiple: `clamp(sum(fractions marcadas),0,1)` | ninguno | **MVP** |
| `truefalse` | `question_truefalse(trueanswer, falseanswer -> question_answers.id, showstandardinstruction)` | `answer` (0/1) | 1 si coincide con la correcta, si no 0 | ninguno | **MVP** |
| `shortanswer` | `qtype_shortanswer_options(usecase)` + `question_answers` | `answer` (texto) | primera respuesta cuyo patrón (con `*`) coincide; su `fraction` | ninguno | **MVP** |
| `numerical` | `question_numerical(answer, tolerance)`, `question_numerical_options(showunits, unitsleft, unitgradingtype, unitpenalty)`, `question_numerical_units(multiplier, unit)` | `answer` (+ `unit` si radio/select) | primer `answer` cuyo intervalo de tolerancia contiene el valor; penalización por unidad | ninguno | **MVP** |
| `essay` | `qtype_essay_options(responseformat, responserequired, responsefieldlines, minwordlimit, maxwordlimit, attachments, attachmentsrequired, maxbytes, filetypeslist, graderinfo, responsetemplate)` | `answer`, `answerformat`, `attachments` (borrador de ficheros) | manual: `needsgrading` | **`manualgraded`** forzado | **MVP** |
| `description` | ninguna | ninguna | no califica | **`informationitem`** | **MVP** (es solo contenido) |
| `match` | `qtype_match_options(shuffleanswers + 3 feedbacks)`, `qtype_match_subquestions(questiontext, answertext)` | `subN` (índice **0-based** del stem en el orden mostrado → `sub0..sub3`; valor = posición 1-based en `_choiceorder`) ✅ verificado en instancia | `partes_correctas / total` ✅ (M-01..06) | ninguno (usa `countback` en interactive) | **v2** |
| `multianswer` (cloze) | `question_multianswer(sequence)` + subpreguntas como filas `question` con `parent=padre` | `sub{i}_<campo del subtipo>` | `sum(sub.fraction*sub.defaultmark)/sum(defaultmark)` | ninguno | **v2** |
| `gapselect` | `question_gapselect(shuffleanswers + feedbacks)` + `question_answers(answer=texto, feedback=grupo)` | `pN` (índice de opción) | `huecos_correctos/total` | ninguno | **v2** |
| `ddwtos` | `question_ddwtos(...)` + `question_answers(feedback=serialize{draggroup,infinite})` | `pN` | igual que gapselect | ninguno | **v2** |
| `ddimageortext` | `qtype_ddimageortext`, `_drags(no,draggroup,infinite,label)`, `_drops(no,xleft,ytop,choice,label)` + ficheros `bgimage`,`dragimage` | `pN` (arrastre elegido por zona) | igual que gapselect | ninguno | **v3** |
| `ddmarker` | `qtype_ddmarker`, `_drags(no,label,infinite,noofdrags)`, `_drops(no,shape,coords,choice)` + `bgimage` | ❌ corregido: `cN` = `"x,y;x,y"` donde **N = posición (1-based) del arrastre en `choiceorder` barajado**, no el nº de arrastre ni el de la zona (`get_right_choice_for($zona)`) | aciertos geométricos / `max(#zonas, #arrastres)` ✅ (DM-01..09) | ninguno | **v3** |
| `ordering` | `qtype_ordering_options(layouttype, selecttype, selectcount, gradingtype, showgrading, numberingstyle + feedbacks)` + `question_answers` | ❌ corregido: `response_<qid>` = lista separada por comas de claves **`ordering_item_<md5>`** (con ese prefijo; `qid` = `question.id`, p. ej. `response_180` en BD) | 8 algoritmos (sección 3.10), ver correcciones de los modos 3 y 6 | ninguno | **v2** |
| `calculated` | `question_calculated(answer, tolerance, tolerancetype, correctanswerlength, correctanswerformat)`, `question_calculated_options`, `question_dataset_definitions`, `question_dataset_items`, `question_datasets` | `answer` (+`unit`) | como numerical tras sustituir `{x}` por el dataset de la variante ✅ (C-01..C-07). ❌ matiz: la tolerancia se aplica al valor **sin redondear**; la respuesta que se *muestra* (`correctanswerlength`) puede no ser aceptada con tolerancia 0 (C-05b) | ninguno | **v2** (el más caro) |
| `calculatedsimple` | reutiliza tablas de calculated | idem | idem (clase vacía que hereda) ✅ verificado en instancia (C-09: 0 métodos propios; CS-01..03) | ninguno | **v3** |
| `calculatedmulti` | reutiliza calculated + opciones multichoice | como multichoice | como multichoice con `{=expr}` en opciones — ✅ (CM-01..03); ❌ matiz: el texto de cada opción se evalúa **y se formatea** con `correctanswerlength/format` (variante 2: `7.00`, `-1.00`, `11.00`, CM-04) | ninguno | **v3** |
| `randomsamatch` | `qtype_randomsamatch_options(choose, subcats + feedbacks)` | como `match` | como `match` con stems sorteados de shortanswer | ninguno | **no migrar** |
| `random` | ninguna | n/a | marcador legado (hoy `question_set_references`, ver [[moodle-banco-preguntas]]) | n/a | solo concepto |
| `missingtype` | ninguna | n/a | fallback cuando falta el plugin | n/a | no |

## 3. Detalle por tipo

### 3.1 `multichoice` (`question/type/multichoice/`)

- **Dos clases de dominio**: `qtype_multichoice_single_question` (L207) y `qtype_multichoice_multi_question` (L344) sobre `qtype_multichoice_base` (L36). La elección se hace por `single` en `questiontype.php`.
- **Barajado**: `start_attempt` hace `shuffle(array_keys($answers))` si `shuffleanswers` y guarda `_order` ("12,9,7") (`question.php:62-70`). Si se borra una opción después de intentos, `apply_attempt_state` fabrica una opción "deletedchoice" con fracción 0 (L72-95) — el intento nunca se rompe.
- ✅ verificado en instancia: barajado persistido en `_order` (V-11/V-12/V-13), opción borrada tras el intento ⇒ "opción borrada" de fracción 0 y el intento sigue funcionando (V-50/V-51), clamp del múltiple (MCM-03/04/08), `answer=-1` no es respuesta (MCS-05).
- **Simple**: respuesta `answer=k`; `grade_response` L311 = `answers[order[k]].fraction` (si no existe 0). `is_complete_response` L302: `answer` presente y distinto de `''` y `-1`.
- **Múltiple**: campos `choice{k}`; `is_complete_response` L490 = al menos uno marcado; `grade_response` L532 = `min(max(0, Σ fractions marcadas), 1.0)`. **Una opción incorrecta con fraction negativa resta** (ej. -0.3333).
- **Reglas al guardar** (`questiontype.php:146-223`): para `single`, la mayor fracción debe ser 1 (si no, aviso `fractionsnomax`); para múltiple, la suma de las fracciones **positivas** debe ser 1 tras `round(.,2)` (aviso `fractionsaddwrong`).
- `get_random_guess_score` (L270-288): simple = media de fracciones; múltiple = `null` ("imposible de calcular").
- `classify_response`: simple devuelve una clase por opción elegida con su fracción (L249); múltiple una por opción marcada (L425) -> estadística de distractores.
- **Pistas** (`question_hint_with_parts`): `shownumcorrect` (muestra cuántas son correctas) y `clearwrong` (en interactivo, borra las erróneas antes del siguiente intento); se desactiva `clearwrong` si marcó más opciones que correctas (`disable_hint_settings_when_too_many_selected`, L552) para "no regalar la respuesta".

### 3.2 `truefalse`

`question_truefalse` apunta a **dos filas de `question_answers`** (`trueanswer`, `falseanswer`) que llevan el feedback de cada opción; `rightanswer` es la que tiene `fraction=1`. `grade_response` (L111): compara booleanos -> 1/0. `get_random_guess_score` = `0.5`. La importación GIFT fuerza `penalty = 1` para T/F (`question/format/gift/format.php` ~L446). `get_validation_error`: "seleccione una respuesta" si falta `answer`. ✅ verificado en instancia: TF-01..05 (sin respuesta ⇒ `gaveup`, fracción `null`) y `get_random_guess_score = 0,5` (RM-02).

### 3.3 `shortanswer`

```text
grade(response):                       # question/type/shortanswer/question.php:89
  for answer in question.answers (orden de BD, es decir, orden de edición):
     if compare_string_with_wildcard(response.answer, answer.answer, ignorecase = !usecase):
         return (answer.fraction, estado_por_fraccion)
  return (0, gradedwrong)              # sin coincidencia

compare_string_with_wildcard(string, pattern, ignorecase):      # L100-125
  pattern = NFC(pattern); string = NFC(string)                  # normalización Unicode
  bits = split(pattern, /(?<!\\)\*+/)                            # '*' o '**' = comodín; '\*' = literal
  regexp = '|^' + join(map(preg_quote, bits), '.*') + '$|u' (+ 'i' si ignorecase)
  return match(regexp, trim(string))                             # la respuesta se recorta; el patrón no
```

- **Estrategia**: `question_first_matching_answer_grading_strategy` (`question/type/questionbase.php:1164-1187`): **la primera coincidencia gana, aunque otra posterior tenga mayor fracción**. Por eso el orden de las respuestas importa; la UI de edición permite 5+ respuestas y un `*` final como "respuesta de consuelo".
- ✅ verificado en instancia (SA-01..20): mayúsculas ignoradas con `usecase=0` (SA-02) y sensibles con 1 (SA-06/07); espacios exteriores recortados (SA-05); `col*r` (SA-08..10); `a\*b` literal (SA-14/15); `a**b` = comodín (SA-17); NFC (SA-16); primera coincidencia gana (SA-11: `[fr* 0,5, frog 1]` con "frog" ⇒ 0,5); respuesta `0` se califica (SA-13); vacía ⇒ `gaveup` (SA-12).
- Solo existe el comodín `*`. **No hay regex real** ni `?` (✅ SA-18: `fr?g` no coincide con "frog"). `usecase` (0/1) es del **tipo de pregunta completo**, no por respuesta.
- Al guardar exige que alguna respuesta valga 1 (100%) (`questiontype.php` ~L39-44 -> `fractionsnomax`).
- `is_complete_response`: `answer` no vacío o exactamente `'0'` (L68).
- `get_random_guess_score`: la `fraction` de la respuesta `*` si existe, si no 0 (`questiontype.php:97-104`).

### 3.4 `numerical` (con unidades y tolerancias)

Tres capas: **patrón de respuesta numérica**, **tolerancia** y **unidades**.

**a) Parseo de la respuesta** (`qtype_numerical_answer_processor::apply_units`, `numerical/questiontype.php:656-713`):

```text
apply_units(texto, unidad_separada?):
  si vacío -> [null,null,null]
  quitar espacios;  reescribir "x10^n", "*10**n", "×10^n", "E" -> "e n"
  si contiene '.' o hay más de una ',' -> quitar todas las ','        # "2,456,789" ó "1,234.5"
  si no -> reemplazar [thousandssep, decsep, ','] por ['', '.', '.']  # "3,14" -> "3.14"
  regex número: [+-]?(\d+(\.\d*)?|\.\d+)(e[-+]?\d+)?  anclada al INICIO (unidades a la derecha) o al FINAL (unitsleft)
  resto del texto = unidad (o la unidad del radio/select si has_separate_unit_field)
  multiplier = 1/units[unidad]  si la unidad existe; si no, null
  retorna [número+0, unidad, multiplier]
```

❌ corregido el ejemplo del pseudocódigo: `"3,14" -> "3.14"` **solo** si `decsep=','`; con locale `en` (`thousandssep=','`) la coma se elimina y `3,14` se lee **314** (N-09 ✅ es-CO ⇒ 3,14 correcto; N-10 en ⇒ 314 incorrecto; `1,234.5` ⇒ 1234,5 N-08). Notación científica `1.5e2`, `1.5x10^2`, `1.5*10**2` ⇒ 150 ✅ (N-11..13).

`start_attempt` guarda `_separators = "<decsep>$<thousandssep>"` en el intento (L65-69) ✅ verificado en BD (`_separators` en el paso 0 de numerical) para que revisar con otro idioma no cambie la interpretación. `is_complete_response` (L108-131) exige: número válido; unidad solo si `unitdisplay==UNITINPUT`; unidad elegida si hay radio/select; **y rechaza el separador de miles** ("2.456" cuando el idioma usa '.' de miles).

**b) Tolerancia** (`qtype_numerical_answer`, `L371-424`): `tolerance = abs(float)`; `numerical` solo tiene `tolerance` en BD (nominal = absoluta, `tolerancetype=2` por defecto). `calculated` añade `tolerancetype`:

| `tolerancetype` | Nombre | Intervalo aceptado (ε = `10^-precision` de PHP) |
|---|---|---|
| 1 | relative | `answer ± |answer| * (tol+ε)` |
| 2 | nominal | `answer ± (tol + ε*max(|tol|,|answer|,ε))` |
| 3 | geometric | `[answer/(1+|tol+ε|), answer*(1+|tol+ε|)]` (invertido si `answer<0`) |

`answer == '*'` acepta cualquier valor (`within_tolerance` devuelve `true`, L412-417). ✅ verificado en instancia: los tres tipos de tolerancia en sus bordes con respuesta 100 y tol 0,1 (relativa 90..110, nominal 99,9..100,1, geométrica 90,909..110; negativa -110..-90,909) en `numerical` (N-T1..T3-5) y en `calculated` (C-T1..T3); `qtype_numerical_answer` admite `tolerancetype` en memoria, pero en BD `numerical` solo guarda `tolerance` (📖 leído en código, no probado) y `calculated` guarda también el tipo.

**c) Calificación** (`question.php:198-283`):

```text
grade_response(r):
  (valor, unidad, mult) = apply_units(r.answer, r.unit)
  ans = get_matching_answer(valor, mult)      # recorre answers EN ORDEN; coincide si
                                              #   within_tolerance(valor*mult) O within_tolerance(valor)
  si !ans: return (0, gradedwrong)
  unitisright = (mult != null) && ans.within_tolerance(mult*valor)       # is_unit_right L228
  fraction = apply_unit_penalty(ans.fraction, unitisright)               # L252
  # unitgradingtype 1 (UNITGRADEDOUTOFMARK): fraction -= unitpenalty*fraction
  # unitgradingtype 2 (UNITGRADEDOUTOFMAX):  fraction -= unitpenalty
  # unitpenalty por defecto 0.1; resultado max(fraction, 0)
# ✅ verificado: 125 cm ⇒ 1 (NU-01); 1.25 con unidad equivocada ⇒ 0,5 (NU-03, el valor CRUDO coincide);
#    parcial .5 con unidad mal ⇒ .25 (NU-05); OUTOFMAX 1.25 cm ⇒ 0,5 y 1.28 cm ⇒ max(0.5-0.5,0)=0 (NU-06/07);
#    UNITINPUT: '125 cm', '1.25m' ⇒ 1; sin unidad y gradingtype 1 ⇒ 0,5 (NU-08..11)
```

> [!warning] Trampa ❌ añadida tras la verificación
> Con `UNITNONE` y `unitgradingtype=1` **todas** las respuestas se penalizan (NU-12 ⇒ 0,5) porque `is_unit_right()` exige multiplicador no nulo; una unidad equivocada **no** anula la respuesta, solo la penaliza.

Constantes (`questiontype.php:44-53`): `UNITINPUT=0` (la unidad se escribe en la respuesta), `UNITRADIO=1`, `UNITSELECT=2`, `UNITNONE=3`; `UNITOPTIONAL=0`/`UNITGRADED=1`. La unidad por defecto es la **primera** de `question_numerical_units` (multiplicador 1); las otras son conversiones (`multiplier` = cuántas de esa unidad hay en la unidad base).

### 3.5 `calculated`, `calculatedsimple`, `calculatedmulti`

`qtype_calculated_question extends qtype_numerical_question` (`calculated/question.php:39`). Añade **datasets** y **comodines**:

| Elemento | Detalle |
|---|---|
| Comodín `{x}` | regex `\{([[:alpha:]][[:alpha:][:digit:]\-_\s]*)\}` (`questiontype.php:44-49`) |
| Fórmula en texto | `{=expresión}` (`FORMULAS_IN_TEXT_REGEX`, L54), válida en enunciado, feedback, pistas y respuestas |
| Dataset | `question_dataset_definitions(category, name, type, options, itemcount)`; `options="uniform:min:max:decimales"` o `loguniform:...` (L120,760); `category<>0` = **compartido** a nivel de categoría, `0` = privado |
| Items | `question_dataset_items(definition, itemnumber, value)`; **máximo 100** (`MAX_DATASET_ITEMS`, L56); `itemnumber` = número de variante |
| Vínculo | `question_datasets(question, datasetdefinition)` |
| Nº de variantes | `MIN(itemcount)` de las definiciones de la pregunta (`qtype_calculated_dataset_loader::get_number_of_items`, `question.php:~215`) |
| Selección de variante | `question_attempt.variant`; si `synchronize` y los datasets son compartidos, la semilla es `'category'.$category` (`get_variants_selection_seed`, L90-95) para que **varias preguntas compartan el mismo valor** |
| Al empezar | `start_attempt` -> `datasetloader->get_values($variant)` -> guarda `_var_<nombre>` en `step_data` (L151-170) |
| Evaluación | `calculate_all_expressions()` (L58-82): sustituye comodines por `(valor)`, valida con `qtype_calculated_find_formula_errors`, evalúa con **`eval()` de PHP** (L430-445) |
| Respuesta | `answer` calculada, formateada con `correctanswerlength` y `correctanswerformat` (1 = decimales `%.nF`, 2 = cifras significativas) |
| Tolerancia | `tolerance` + `tolerancetype` (1/2/3 de la tabla 3.4); luego igual que numerical (unidades, penalización) |

✅ verificado en instancia: variantes en `question_attempt.variant` y `_var_a/_var_b` en el paso 0 (C-07, V-41 con 12 intentos en 1..20); enunciado sustituido; tolerancias (C-T*); y ❌ matiz: `correctanswerlength/format` formatean lo que se **muestra** (C-05c `3.01`), pero la comparación usa el valor completo (C-05: `3.01416` ⇒ right; C-05b: `3.01` con tol 0 ⇒ wrong). Un `calculatedsimple` persistido con 2 definiciones tiene 10 ítems cada una (V-40).

**Funciones permitidas en fórmulas** (`questiontype.php:1945-2040`, lista blanca) ✅ verificado con 16 fórmulas (C-08: `sin(0.5)*2`, `sqrt({a})+exp(1)`, `pow(2,3)`, `min(1,2,3)`, `pi()*2`, `log(10,2)` aceptadas; `2^3`, `{a}^2`, `system(1)`, `min(1)`, `1 // 2`, `sin(1,2)`, `abs()`, `3 # x`, `pow(2)` rechazadas): `abs acos acosh asin asinh atan atanh bindec ceil cos cosh decbin decoct deg2rad exp expm1 floor is_finite is_infinite is_nan log10 log1p octdec rad2deg sin sinh sqrt tan tanh` (1 arg), `log round` (1-2), `atan2 fmod pow` (2), `min max` (>=2), `pi` (0); operadores `-+/*%>:\~<?=!` y `**` (el `^` es XOR y está prohibido); se rechazan `//`, `/*`, `#`, `<?`, `?>`.

> [!warning] Seguridad
> Moodle evalúa las fórmulas con `eval()` tras una validación por lista blanca (histórico MDL-46148). En la nueva plataforma **no evalúes con `eval`**: usa un parser/evaluador de expresiones sin acceso a runtime (p. ej. `exp4j`, `JEXL` restringido o `mXparser`) con la misma lista de funciones.

- `calculatedsimple`: `class qtype_calculatedsimple_question extends qtype_calculated_question {}` (cuerpo vacío, `calculatedsimple/question.php:38`); solo cambia el **asistente de edición** (genera datasets automáticamente).
- `calculatedmulti`: dos clases (`..._single_question` L40 y `..._multi_question` L90) que extienden las de multichoice y en `start_attempt` aplican el dataset a texto y opciones; `get_num_variants` igual.

### 3.6 `match` (emparejamiento) y `randomsamatch`

- **Estructura**: cada fila de `qtype_match_subquestions` = enunciado (`questiontext`) + respuesta correcta (`answertext`). El conjunto de opciones del desplegable = todos los `answertext` distintos. **Un `answertext` con `questiontext` vacío es un distractor** (`right[stem]==0` se ignora en `classify_response`, `question.php:181-250`).
- `start_attempt` (L61-73): baraja `_stemorder` si se pide y **siempre** baraja `_choiceorder`.
- `grade_response` (L343): `fraction = partes_correctas / count(stemorder)`; `get_num_parts_right` (L224).
- `compute_final_grade` (L349-372) para `interactivecountback`: por cada stem, si acabó correcto, aporta `max(0, 1 - (índice_último_fallo+1)*penalty)`; luego `/ #stems`.
- `is_complete_response`: todos los stems con selección; `is_gradable_response`: al menos uno. ✅ verificado en instancia (M-01..M-06; DF-04: 1 stem ⇒ `invalid` al guardar y 0,25 al cerrar; countback ICB-01 ⇒ 0,8333). Campos reales `sub0..sub3` ✅.
- `randomsamatch`: `choose` (por defecto 4) preguntas **shortanswer** de la categoría (opcional subcategorías) como enunciados; la opción correcta es la primera respuesta con fracción > 0 de cada una; se guardan en el intento `_stem_<id>`, `_right_<id>`, `_choice_<k>` (`randomsamatch/question.php:46-112`). Heredado: **no migrar**.

### 3.7 `gapselect`, `ddwtos`, `ddimageortext` (familia "huecos")

Clase base `qtype_gapselect_question_base` (`gapselect/questionbase.php:40`) con calificación común:

```text
places[n] = grupo del hueco n             # parseado de "[[n]]" en questiontext (gapselect/questiontypebase.php:179-193)
choices[grupo][id] = opción               # filas de question_answers (answer=texto; feedback=grupo|serialize)
start_attempt: por cada grupo baraja choiceorder si shufflechoices -> step '_choiceorder<g>'   (L85-95)
respuesta: pN = índice (1-based) en el orden barajado del grupo de N (0/vacío = sin respuesta)
grade_response (L290): fraction = huecos_correctos / total_huecos
compute_final_grade (L296): por hueco, si acabó correcto aporta max(0, 1-(último_fallo+1)*penalty); /total
is_complete_response: todos los huecos con valor; is_gradable_response: al menos uno
```

✅ verificado en instancia (`gapselect`, `ddwtos`, `ddimageortext` fox: n/n ⇒ 1, n-1 ⇒ (n-1)/n, 0 ⇒ wrong, solo uno contestado ⇒ 1/n, sin respuesta ⇒ `gaveup`; 15 comprobaciones). `ddwtos` guarda `_choiceorder1..3` y `p1..p3`.

| Tipo | Particularidad |
|---|---|
| `gapselect` | Opciones por **grupo de selección** (`selectgroup`): un hueco solo ofrece opciones de su grupo |
| `ddwtos` | Igual pero arrastrando; `question_answers.feedback` guarda `serialize({draggroup, infinite})` (`ddwtos/questiontype.php:42-65`); `infinite=true` permite reutilizar la opción en varios huecos |
| `ddimageortext` | Hereda de `qtype_ddtoimage_question_base` (`ddimageortext/questionbase.php:38`); las "zonas" (`drops`) tienen `xleft,ytop` sobre una imagen de fondo y cada una apunta a un `choice` (arrastre `no`). El **posicionamiento lo valida el cliente**: el servidor solo recibe qué arrastre quedó en cada zona (`pN`). `dropzonevisibility` controla si se ven las zonas |

### 3.8 `ddmarker` (marcadores sobre imagen)

La respuesta son **coordenadas**: `cN = "x,y;x,y"` (un arrastre puede repetirse `noofdrags` veces). El servidor hace geometría (`ddmarker/shapes.php`):

| Forma | `coords` (texto en `qtype_ddmarker_drops.coords`) | Test de punto |
|---|---|---|
| `circle` | `x,y;r` | `distancia <= radio` (`shapes.php:304-306`) |
| `rectangle` | `x,y;ancho,alto` | caja delimitadora (L242) |
| `polygon` | `x,y;x,y;x,y;...` | **número de vueltas** (winding number != 0, con punto en el borde = dentro) (L385-430) |

```text
get_all_hits(resp): para cada zona, toma las coordenadas del marcador correcto de esa zona y cuenta
                     las que caen dentro (coordenadas redondeadas a entero)           # L186-215
choose_hits(resp):   asigna a cada zona a lo sumo UN acierto, sin reutilizar el mismo marcador   # L165-185
grade_response (L245): fraction = |aciertos| / max(|zonas|, total_marcadores_arrastrados)
       -> arrastrar marcadores de más REDUCE la nota (denominador mayor)
compute_final_grade (L251): (aciertos_finales - Σ índice_primer_acierto_estable * penalty) / max(max_arrastrados, #zonas)
```

✅ verificado en instancia (DM-01..09): círculo borde exacto (100,50) con radio 50 ⇒ dentro, (101,50) ⇒ fuera; polígono con vértice (0,100) ⇒ dentro, (0,99) ⇒ fuera; 3 aciertos con un marcador extra ⇒ 3/max(3,4) = 0,75. ❌ corregido: la clave de respuesta es `c<N>` con N = posición del arrastre en el orden barajado.

`get_random_guess_score() = null`. `showmisplaced` muestra los arrastres erróneos tras calificar.

### 3.9 `multianswer` (Cloze)

El enunciado contiene incrustaciones `{peso:TIPO:alternativas}`:

```text
{1:MULTICHOICE:=Correcta#fb~%50%Parcial#fb~Mala#fb}
{2:NUMERICAL:=23.8:0.1#fb~%50%23.8:2#fb}
{1:SHORTANSWER:=casa#fb~%50%*ca*}
```

Gramática real (`multianswer/questiontype.php:322-379`):

| Parte | Regex/valor |
|---|---|
| Inicio | `\{([0-9]*):(TIPO):` (el número = peso/`defaultmark` de la subpregunta) |
| TIPO | `NUMERICAL|NM`, `MULTICHOICE|MC` (+ `_V`/`MCV` vertical, `_H`/`MCH` horizontal, `_S`/`MCS` barajado, `_VS`, `_HS`), `SHORTANSWER|SA|MW`, `SHORTANSWER_C|SAC|MWC` (sensible a mayúsculas), `MULTIRESPONSE|MR` (+ `_H`, `_S`, `_HS`) |
| Alternativa | `(=|%(-?\d+([.,]\d*)?)%)?respuesta(#feedback)?`, separadas por `~`; `=` = 100% |
| Numérica | `NUMBER[:margen]` con `NUMBER=-?(\d+[.,]?\d*|[.,]\d+)([eE][-+]?\d+)?` |
| Escape | `\}`, `\~`, `\#` con `\` |

- Cada subpregunta se guarda como **fila `question` con `parent = id del padre`** y el orden en `question_multianswer.sequence` ("id1,id2,..."). El padre **no usa `defaultmark`** de las hijas: cada hija tiene el suyo (el peso).
- Respuesta: se **prefija** el nombre de campo: `sub1_answer`, `sub2_choice0`... mediante `question_attempt_step_subquestion_adapter` (`question.php:62-67`).
- **Calificación** (L292-312): `fraction = Σ(subfraction*defaultmark) / Σ(defaultmark)`. Una subpregunta no contestada cuenta como `gaveup`. Estado global por `combine_states` (L269-290): todas `gradedright` -> `gradedright`; todas `gradedwrong` (o gaveup) -> `gradedwrong`; si no -> `gradedpartial`.
- `compute_final_grade` (L346): por subpregunta, penaliza `lastchange * penalty` donde `lastchange` es el índice de la última respuesta distinta.
- ✅ verificado en instancia: pesos y `combine_states` (MA-01..07: 1 de 2 ⇒ 0,5; mal + sin contestar ⇒ `gradedwrong`) y la gramática cloze (CL-01: `MULTICHOICE` layout 0, `NUMERICAL` peso 2 con márgenes 0,1 y 2, `SHORTANSWER` `*ca*`, `SAC` usecase 1, `MCH`/`MCVS`, escape `\}`, peso omitido ⇒ 1, `NM` sin margen ⇒ 0). ❌ añadido: en `MR` las fracciones se **reparten** al analizar (`{=a~=b~c}` ⇒ [0,5; 0,5; -0,5]).
- No tiene `penalty` ni `defaultmark` propios en el formulario (`questiontypebase.php:329-335`).

### 3.10 `ordering` (núcleo desde 4.x)

Cada ítem es una fila de `question_answers`. Respuesta: `response_<qid> = md5key1,md5key2,...` (orden propuesto, ids ofuscados con md5). `start_attempt` (`ordering/question.php:107-150`):

```text
selecttype: 0 SELECT_ALL | 1 SELECT_RANDOM (array_rand de selectcount) | 2 SELECT_CONTIGUOUS (slice aleatorio contiguo)
selectcount = clamp(selectcount, 2 (MIN_SUBSET_ITEMS), n)
_correctresponse = ids elegidos en orden correcto; _currentresponse = shuffle(ids)
```

**Ocho modos de calificación** (`gradingtype`, `grade_response` L287-376):

| Código | Constante | `countcorrect / countanswers` |
|---|---|---|
| -1 | ALL_OR_NOTHING | posición absoluta; si algún ítem falla, `countcorrect=0` ✅ (OR-03) |
| 0 | ABSOLUTE_POSITION | ítems en su posición exacta / n ✅ (OR-02: 4/6; OR-11: 0) |
| 1 | RELATIVE_NEXT_EXCLUDE_LAST | pares (ítem->siguiente) correctos, sin contar el último ✅ (OR-04: 3/5) |
| 2 | RELATIVE_NEXT_INCLUDE_LAST | idem incluyendo el último ✅ (OR-05: 4/6) |
| 3 | RELATIVE_ONE_PREVIOUS_AND_NEXT | ❌ corregido: por ítem se compara `prev` y `next` inmediatos; el extremo sin vecino usa el centinela `0` y **cuenta** (primer ítem `prev=[0]`, último `next=[0]`) ⇒ denominador **2·n**. B,A,C,D,E,F ⇒ 7/12 = 0,5833 (OR-06) |
| 4 | RELATIVE_ALL_PREVIOUS_AND_NEXT | todos los anteriores y siguientes ✅ (B,A,C,D,E,F ⇒ 28/30, OR-07) |
| 5 | LONGEST_ORDERED_SUBSET | longitud de la subsecuencia creciente más larga / nº ítems ✅ (OR-08/13); ❌ añadido: un subconjunto de **1** elemento no cuenta (orden inverso ⇒ 0, OR-15) |
| 6 | LONGEST_CONTIGUOUS_SUBSET | ❌ corregido: cadena más larga de posiciones **consecutivas en el orden correcto** (`value == end+1`) tomadas en el orden de la respuesta (no hace falta adyacencia en la respuesta): A,C,E,B,D,F ⇒ 2/6 (OR-14); B,A,C,D,E,F ⇒ 5/6 (OR-09) |
| 7 | RELATIVE_TO_CORRECT | por ítem `(n-1) - |posCorrecta - posActual|` (si >0) / `(n-1)*n` ✅ (OR-10: 28/30) |

`is_complete_response()` y `is_gradable_response()` devuelven siempre `true` (L270-276) ✅ (OR-12: sin respuesta ⇒ se califica la baraja inicial, nunca `gaveup`; `ordering` **no** usa `interactivecountback`, ICB-01): reordenar es siempre una respuesta. `classify_response` (L235): una clase por ítem = "posición k".

### 3.11 `essay` (editor / archivos / plantilla)

- `make_behaviour()` fuerza **`manualgraded`** (`essay/question.php:~75`). Nunca autocalifica.
- **Formatos de respuesta** (`responseformat`, `questiontype.php:130-137`): `editor` (HTML), `editorfilepicker` (HTML con ficheros embebidos), `plain`, `monospaced`, `noinline` (solo adjuntos).
- `responsefieldlines` (tamaño del campo), `responserequired` (¿texto obligatorio? 0/1), `attachments` (0..N ó -1 ilimitado), `attachmentsrequired` (mínimo), `maxbytes`, `filetypeslist` (tipos permitidos, validados con `core_form\filetypes_util`), `minwordlimit/maxwordlimit` (`check_input_word_count`, L269-289: cuenta con `count_words()` y bloquea el envío si excede), `responsetemplate` (texto inicial; `is_same_response` ignora el texto idéntico a la plantilla, L198), `graderinfo` (notas privadas para el corrector).
- `is_complete_response` (L129-177): hay texto o adjuntos; archivos con extensión permitida; `attachcount >= attachmentsrequired`; texto exigido si `responserequired` y formato != `noinline`.
- Campos esperados: `answer` (PARAM_RAW; o `PARAM_RAW_FILES` si `editorfilepicker`), `answerformat`, `attachments` (`PARAM_FILES`) (L100-110).
- `get_correct_response()` = `null`. ✅ verificado en instancia (E-01..05): con texto + finish ⇒ `needsgrading` (fracción `null`); vacío ⇒ `gaveup`; comportamiento forzado `manualgraded` aunque el quiz pida deferred/interactive/adaptive/immediate/CBM (E-04); `is_same_response` ignora la plantilla; límites de palabras (max 3 ⇒ 4 palabras no completa; min 2 ⇒ 1 palabra no completa).

### 3.12 `description`, `random`, `missingtype`

`description` extiende `question_information_item` (`questionbase.php:572`): sin respuesta, `get_expected_data()=[]`, comportamiento `informationitem`. `random` no tiene dominio (carga una pregunta concreta del banco). `missingtype` evita romper revisión cuando se desinstala un plugin. ✅ verificado en instancia: `description` ⇒ `informationitem`, estado inicial `todo`, `get_expected_data()=[]`, finish ⇒ `finished` (D-01); `random` y `missingtype` ⇒ `menu_name()===false` y `can_analyse_responses()===false` (RM-01).

## 4. Comportamientos (`question/behaviour/*`) y máquina de estados exacta

### 4.1 Estados y sus predicados (`question/engine/states.php`)

| Estado | `is_active` | `is_finished` | `is_graded` | `is_commented` | Clase CSS de estado |
|---|---|---|---|---|---|
| `notstarted` / `unprocessed` | no | no | - | - | interno (lanza excepción al renderizar) |
| `todo` | sí | no | - | - | `notyetanswered` |
| `invalid` | sí | no | - | - | `invalidanswer` |
| `complete` | sí | no | - | - | `answersaved` |
| `needsgrading` | no | sí | no | no | pendiente de corrector |
| `finished` | no | sí | no | no | `complete` |
| `gaveup` | no | sí | no | no | `notanswered` |
| `gradedwrong/partial/right` | no | sí | sí | no | `incorrect/partiallycorrect/correct` |
| `manfinished`, `mangaveup` | no | sí | no | sí | tras comentario manual |
| `mangrwrong/partial/right` | no | sí | sí | sí | tras nota manual |

✅ verificado en instancia: los 14 estados con sus predicados `is_active/is_finished/is_graded/is_commented` coinciden con la tabla (S-01, 14 comprobaciones) y existen exactamente 16 estados nombrados.

`corresponding_commented_state($fraction)`: ❌ corregido: `todo` **no** lo implementa y lanza `coding_exception` ("Unexpected question state", `states.php:261`); un comentario manual solo es posible **tras cerrar** la pregunta. `needsgrading/graded*` -> `manually_graded_state_for_fraction(fraction)` (L363-366) ✅ (S-01: needsgrading 1 ⇒ mangrright; gradedwrong 0 ⇒ mangrwrong); `finished` -> `manfinished` (L371) ✅; `gaveup` -> `mangaveup` si fracción `null`, si no la manual equivalente (L385-392) ✅ (S-01, DF-08). El **comentario manual** es un step con `-comment`, `-mark`, `-maxmark` (`behaviourbase.php:492-526`): requiere estado `finished`, valida `fraction` en `[min,max]` y **lanza excepción si fuera de rango** ✅ verificado en instancia (`coding_exception` "Score out of range", DF-09, MG-06; la pregunta queda intacta).

### 4.2 Qué es "arquetípico" (elegible como preferido del quiz)

✅ verificado en instancia (S-02): `question_engine::get_archetypal_behaviours()` devuelve exactamente esos 8. `is_archetypal()=true` en `adaptive`, `adaptivenopenalty`, `deferredfeedback`, `deferredcbm`, `immediatefeedback`, `immediatecbm`, `interactive`, `manualgraded`; `false` en `interactivecountback` (se elige automáticamente cuando el preferido es `interactive` y la pregunta es `question_graded_automatically_with_countback`, `questionbase.php:886-894`). ✅ verificado en instancia (ICB-01): con preferido `interactive` se elige `interactivecountback` para `match`, `gapselect`, `ddwtos`, `ddimageortext`, `multianswer` y `ddmarker`; `interactive` para `multichoice`, `shortanswer`, `numerical`, `truefalse`, `calculated` y **`ordering`** (no es countback); `manualgraded` para `essay`. `make_archetypal_behaviour($preferred,$qa)` (`question/engine/lib.php:185`) es la fábrica; cada qtype puede forzar otra con `make_behaviour()` (essay -> manualgraded, description -> informationitem).

### 4.3 Transiciones por comportamiento

**Acciones** que llegan en el POST como *behaviour vars* (prefijo `-`): `save` (implícita = solo respuesta), `submit`, `finish`, `comment`, `tryagain`, `seen`, `certainty`. `process_action` despacha por presencia (`deferredfeedback/behaviour.php:~28`; `interactive`: `finish` > `tryagain` > `comment` > `submit` > `save`; `immediatefeedback`: `comment` > `submit` > `finish` > `save`).

| Comportamiento | Estado inicial | `save` | `submit` | `finish` (cierre del intento) | Otras |
|---|---|---|---|---|---|
| **deferredfeedback** ✅ verificado en instancia (DF-01..09) | `todo` | si finished -> DISCARD; misma respuesta -> DISCARD; completa -> `complete`; gradable pero incompleta -> `invalid`; si no -> `todo` | (no existe) | no gradable -> `gaveup`; si no `grade_response` -> `graded*` con `fraction` | `comment` post-cierre |
| **immediatefeedback** ✅ verificado en instancia (IF-01..05) | `todo` | como base pero `complete` se degrada a `todo` (`immediatefeedback/behaviour.php`, `process_save`) | incompleta -> `invalid`; completa -> califica en el acto: `graded*` + `fraction` (sin penalización). Como `graded*` es estado *finished*, **un submit válido cierra la pregunta** (un solo intento con feedback inmediato) | no gradable -> `gaveup`; si no califica | `can_finish_during_attempt()=true`; `get_min_fraction` = el de la pregunta |
| **interactive** ✅ verificado en instancia (INT-01..11; `_triesleft` 3→2 tras el primer submit; ❌ añadido: si la penalización agota la nota el **estado** queda `gradedright` con fracción 0, INT-09; un submit vacío ⇒ `invalid` sin gastar intento, INT-08; sin pistas ⇒ 1 solo intento, INT-11) | `todo` + `_triesleft = #hints + 1` | `complete`->`todo` | incompleta -> `invalid`; completa: `grade_response`; si `gradedright` **o** `triesleft==1` -> estado graded + `fraction = max(0, fraction - (totaltries-triesleft)*penalty)`; si no -> `todo` y `_triesleft-1` (se muestra pista y botón "Intentar de nuevo") | no gradable -> `gaveup`; si no califica con la misma penalización | `tryagain` -> `todo`; en "try again" se descartan acciones distintas |
| **interactivecountback** ✅ verificado en instancia (ICB-01: 0,8333 vs 0,6667 de `interactive`) | idem | idem | idem pero `adjust_fraction` = `question->compute_final_grade(respuestas_enviadas, totaltries)` (calcula por parte, p. ej. match/gapselect/multianswer/ddmarker) | idem | solo para tipos `..._with_countback` |
| **adaptive** ✅ verificado en instancia (AD-01..08; ❌ corregido: al cerrar, el **estado** sigue la última respuesta cruda y la **fracción** es el máximo histórico — `frog, newt, finish` ⇒ `gradedwrong` con nota 1, AD-07; `save` deja `todo`, AD-04; `gaveup` guarda fracción **0**, AD-06) | `todo` | `process_save` conserva la fracción previa y fija `todo` | incompleta -> `invalid`; misma respuesta que el último submit -> DISCARD; si no: `fraction = max(prevbest, rawfraction - penalty*prevtries)`; estado `complete` si ya estaba `complete` o `gradedright`, si no `todo`; `_try+1`, `_rawfraction` | no gradable -> `gaveup` (fracción 0); si no califica y fija `fraction = max(prevbest, raw - penalty*prevtries)` con el estado graded | nota = **máximo histórico** |
| **adaptivenopenalty** ✅ verificado en instancia (ADN-01/02: `newt, toad` ⇒ 0,8; máximo 1; mismo matiz de estado final) | idem adaptive | idem | `adjusted_fraction()` devuelve `fraction` sin penalización | idem | clase de 44 líneas que sobreescribe `adjusted_fraction` |
| **deferredcbm** / **immediatecbm** ✅ verificado en instancia (DC-01..11, IC-01..03: `save` sin certeza ⇒ `invalid`; `finish` sin certeza ⇒ certeza asumida **baja (1)**, `_assumedcertainty=1`) | `todo` + variable `certainty` obligatoria para `complete` | `is_same_response` incluye el cambio de certeza | `adjust_fraction(fraction, certainty)`: `fraction<=MARK_TOLERANCE` -> `wrongscore[c]`; si no `rightscore[c]*fraction` | `_rawfraction` guarda la original; certeza ausente -> `_assumedcertainty` | tabla CBM abajo |
| **manualgraded** ✅ verificado en instancia (MG-01..07) | `todo` | como base (`complete`/`invalid`/`todo`) | (no) | gradable -> `needsgrading`; no gradable -> `gaveup` | `adjust_display_options`: ocultar feedback automático al terminar |
| **informationitem** ✅ verificado en instancia (II-01..04) | `todo` | DISCARD | (no) | `finished` (error si no activo) | `seen` -> `complete`; `comment` con `-mark` -> excepción "no se puede calificar" |
| **missing** | - | - | - | - | solo evita error si falta el plugin |

**Tabla CBM** (`behaviourbase.php:731-748`, `question_cbm`) ✅ verificado en instancia (frog/newt con certeza 1/2/3 ⇒ 1,2,3 / 0,-2,-6; toad 0,8 ⇒ 2,4 con certeza 3 y 1,6 con 2; DC-01..08):

| Certeza | Código | Si acierta (`rightscore`) | Si falla (`wrongscore`) |
|---|---|---|---|
| Baja | 1 | `1 * fraction` | `0` |
| Media | 2 | `2 * fraction` | `-2` |
| Alta | 3 | `3 * fraction` | `-6` |

`get_max_fraction()` del CBM diferido = `adjust_fraction(1, HIGH)` = 3; `get_min_fraction` = -6 ✅ (DC-11, también `immediatecbm`).

### 4.4 Diagrama de estados (unificado)

```text
                    save(incompleta)
          +---------------------------------+
          v                                 |
  start -> todo --save(completa)--> complete --+
          |  \                        |
          |   \--save(gradable pero   |
          |        incompleta)--> invalid
          |
          |   finish ----------------------------------------------+
          |      (no gradable)  -> gaveup                           |
          |      (deferred/immediate/interactive) -> gradedwrong/partial/right
          |      (manualgraded)  -> needsgrading                    |
          |      (informationitem) -> finished                      |
          |                                                         v
          |  submit (immediate)    -> graded*               [FINAL: is_finished]
          |  submit (interactive)  -> todo(+pista, _triesleft-1)  -- tryagain --> todo
          |                         -> graded* si right o sin intentos
          |  submit (adaptive)     -> todo/complete (nunca finished hasta `finish`)
          |
  [FINAL] --comment(+mark)--> man* (mangrwrong/partial/right | manfinished | mangaveup)
```

> [!tip] Por qué copiar este modelo
> Todas las transiciones son **funciones puras `(estado, paso_pendiente, pregunta) -> (estado', fracción')`** y los pasos son append-only. Esto permite recalificar (`regrade`) rejugando los pasos con otra versión de la pregunta (`question_usage_by_activity::regrade_question`), revisar intentos antiguos exactamente como se vieron y auditar.

## 5. Estadísticas de calidad ("stats")

> [!warning] ⚠ no verificado
> Esta sección sigue siendo **lectura de código**: no se generó en la instancia el volumen de intentos para `question_statistics` (ver sección 8 de [[moodle-validacion-motor-preguntas]]).

### 5.1 Estadísticas por pregunta (`question/classes/statistics/questions/calculator.php`)

Se calculan sobre los **últimos pasos** de cada intento (un intento por usuario según `whichattempts`), tabla de salida `question_statistics`. Con `S` = nº de intentos, `m_i` = nota de la pregunta en el intento *i*, `o_i` = nota del **resto del test** (suma total - `m_i`), `T_i` = nota total:

| Métrica | Fórmula | Líneas |
|---|---|---|
| `facility` (facilidad) | `media(m) / maxmark` (`null` si `maxmark=0`) | 360-362 |
| `sd` | `sqrt( Σ(m-media)² / (S-1) )` (solo `S>1`) | 427 |
| `markvariance`, `othermarkvariance` | `Σ(·-media)² / (S-1)` | 421-423 |
| `covariance` | `Σ(m-m̄)(o-ō) / (S-1)` | 424 |
| **`discriminationindex`** | `100 * covariance / sqrt(markvariance * othermarkvariance)` = **correlación de Pearson x100** entre la pregunta y el resto del test (corrección "item-rest") | 445-447 |
| **`discriminativeefficiency`** | `100 * covariance / covariancemax`, donde `covariancemax` usa las notas **ordenadas** (la covarianza máxima posible dados los marginales) | 452-454 |
| `effectiveweight` | `100 * sqrt(cov(m,T)) / Σ_slots sqrt(cov(m_s,T))` (`null` si covarianza negativa) | 245-256 |
| `negcovar` | `1` si `cov(m,T) < 0` (la pregunta correlaciona **negativo** con el total) | 428-432 |
| `randomguessscore` | `qtype->get_random_guess_score()`: true/false 0.5, match `1/#opciones`, multichoice simple media de fracciones, shortanswer fracción del `*`, ddmarker/multichoice-multi `null` | `469-474` |
| `variant` | desglose por variante (preguntas calculadas) cuando difieren | 322-346 |

Interpretación en `qbank_statistics` (`question/bank/statistics/classes/helper.php:32-37,101-115`): `discriminationindex < 30` -> "muy probable revisar" (rojo); `< 50` -> "probable" (ámbar); `>= 50` -> "improbable" (verde).

### 5.2 Estadísticas del cuestionario (`mod/quiz/report/statistics/classes/calculator.php`)

Con `s` intentos, `m2..m4` momentos centrales, `p` nº de preguntas:

```text
k2 = s*m2/(s-1)
k3 = s²*m3 / ((s-1)(s-2))        skewness  = k3 / k2^(3/2)
k4 = s²*((s+1)m4 - 3(s-1)m2²) / ((s-1)(s-2)(s-3))      kurtosis = k4/k2²
cic (coeficiente de consistencia interna, equivalente a alfa de Cronbach, en %) =
        (100*p/(p-1)) * (1 - Σ var(pregunta_j) / k2)          # L108
errorratio    = 100 * sqrt(1 - cic/100)                         # L109
standarderror = errorratio * sd(notas) / 100                    # L110
median  = promedio de la(s) nota(s) central(es) (SQL con LIMIT/OFFSET)   # L247-265
```

Interpretación (guía de la documentación de usuario de Moodle, **no está en el código**): CIC > 90 excelente, 75-90 buena, < 64 pobre.

### 5.3 Análisis de respuestas (distractores)

`question_bank::get_qtype()->get_possible_responses()` define las clases posibles y `question_definition::classify_response()` clasifica cada respuesta real en `question_classified_response(responseclassid, response, fraction)`; `analyser::calculate` (`question/classes/statistics/responses/analyser.php:121-146`) acumula por `subpartid` + `responseclassid` + `whichtries` (primer/último/todos los intentos) y se cachea en `question_response_analysis` / `question_response_count`. `can_analyse_responses()` es `false` para `description`, `missingtype`, `multianswer` (se analiza por subpregunta) y `randomsamatch`.

## 6. Prioridad para la nueva plataforma y modelo propuesto

| Fase | Tipos | Comportamientos | Estadísticas |
|---|---|---|---|
| **MVP** | multichoice (simple y múltiple), truefalse, shortanswer (comodines `*`), numerical (tolerancia + unidades), essay (editor + adjuntos + plantilla), description | `deferredfeedback`, `manualgraded`, `informationitem` | facilidad, discriminación (Pearson item-rest), CIC |
| **v2** | match, gapselect, ddwtos, multianswer (cloze), ordering, calculated (con dataset y variantes) | + `interactive` (pistas/penalización), `immediatefeedback` | análisis de distractores, discriminative efficiency, effective weight |
| **v3** | ddimageortext, ddmarker, calculatedsimple/multi | + `adaptive`, CBM | `randomguessscore`, desglose por variante |
| **No migrar** | randomsamatch, random (como tipo), missingtype | `interactivecountback` como comportamiento aparte | - |

```jsonc
// Un solo contenido jsonb por versión (esquema por qtype), en vez de 20 tablas qtype_*_options
{
  "qtype": "numerical",
  "answers": [{ "value": "23.8", "tolerance": 0.1, "toleranceType": "nominal", "fraction": 1.0, "feedback": "<p>…</p>" }],
  "units": { "display": "select", "left": false, "gradingType": "outOfMark", "penalty": 0.1,
             "list": [{"unit":"m","multiplier":1},{"unit":"cm","multiplier":100}] }
}
```

## Lecciones para la nueva plataforma

- **Verificado en instancia** ([[moodle-validacion-motor-preguntas]]): congelar en el paso 0 y el `question_version_id`, separar **estado** de **fracción** (adaptive/interactive/CBM), y tests dorados ejecutables con la tabla de casos del script.

- **Interfaz `QuestionType` mínima y pura**: `Grade grade(QuestionDefinition q, Response r)`, `boolean isComplete(r)`, `boolean isGradable(r)`, `boolean sameResponse(a,b)`, `String summarise(r)`, `Classified classify(r)`, `Map<String,Object> startAttempt(q, variant)` (devuelve el *estado congelado* que se persiste en el primer paso). Implementar como beans Spring y registro por `qtype` string.
- **Congelar el estado del intento en el primer paso** (`_order`, `_choiceorder`, `_var_*`, `_correctresponse`): es lo que hace deterministas revisión y regrade y evita romper intentos cuando se edita la pregunta (Moodle fabrica "opción borrada" en `apply_attempt_state`).
- **Mismo orden de coincidencia en shortanswer/numerical**: *primera coincidencia gana*; documentar y mostrar el orden en el editor. Para shortanswer ofrecer además regex opcional (v2) pero conservar `*` por compatibilidad con importaciones GIFT/XML.
- **Numerical**: separar claramente (1) normalización de entrada con locale (`es-CO`: coma decimal, punto de miles), (2) tolerancia (`relative/nominal/geometric`), (3) unidades con multiplicador y penalización `outOfMark/outOfMax`. Guardar el separador usado en el intento (como `_separators`).
- **Calculated**: variantes = filas de dataset pre-generadas (hasta 100) con `uniform/loguniform`; seleccionar variante por semilla `hash(userId, quizId, slot)` y opción "sincronizada" por categoría. **No usar `eval`**; usar evaluador con lista blanca de funciones.
- **Notas parciales por hueco**: unificar gapselect/ddwtos/ddimageortext/match/ordering en una interfaz "partes" (`partsRight/total`) y un `computeFinalGrade(responses, penalty)` para interactive; evita duplicar 5 implementaciones.
- **Geometría de ddmarker**: replicar `circle/rectangle/polygon(winding)` en el servidor (no confiar en el cliente) y la fórmula `aciertos / max(zonas, arrastres)`.
- **Cloze**: parsear la gramática `{peso:TIPO:alternativas}` a un árbol de subpreguntas al importar y guardar el árbol en `jsonb`; calificar con la ponderación `Σ f*peso / Σ peso` y `combine_states`.
- **Comportamientos como máquina de estados explícita** (enum de 16 estados + funciones `transition`); en MVP solo `deferred`, `manualgraded`, `informationitem`, pero dejar `Step{state, fraction, behaviourVars, qtData}` listo para `interactive` (`triesLeft`) y `adaptive` (`try`, `rawFraction`).
- **Estadísticas**: calcular a demanda y cachear por `(quizId, whichAttempts, groupHash)` como hace `question_statistics`; usar solo el **último paso por intento**. Implementar facilidad, SD, discriminación (Pearson item-rest x100), eficiencia discriminativa, peso efectivo y CIC con las fórmulas de la sección 5. Mostrar semáforo `<30/<50/>=50`.
- **Evitar**: `question.parent` para subpreguntas (usar árbol en jsonb), 20 tablas `qtype_*_options`, `serialize()` PHP en columnas (`ddwtos` feedback) y EAV `step_data`.

## Rutas clave en el código

- `question/type/questionbase.php` (interfaces/bases; estrategia primera coincidencia L1164-1187; `question_information_item` L572; countback L886).
- `question/type/multichoice/question.php` (L36-345-560), `questiontype.php` (L125-288).
- `question/type/shortanswer/question.php` (L89-125), `question/type/numerical/question.php` (L65-283, L371-424), `question/type/numerical/questiontype.php` (L44-53, L520-760).
- `question/type/calculated/question.php` (L39-185 loader L188-285 sustituidor L287-460), `question/type/calculated/questiontype.php` (L44-56, L1848-2040).
- `question/type/match/question.php` (L61, L224, L343-372), `question/type/gapselect/questionbase.php` (L40-345), `question/type/ddwtos/questiontype.php`, `question/type/ddimageortext/questionbase.php`, `question/type/ddmarker/question.php` (L157-345) y `shapes.php`.
- `question/type/multianswer/question.php` (L43-312), `multianswer/questiontype.php` (L322-379), `question/type/ordering/question.php` (L24-376), `question/type/essay/question.php` (L37-289), `question/type/randomsamatch/question.php`.
- `question/behaviour/behaviourbase.php` (L363 init_first_step, L492-526 comment, L672 save, L731-791 CBM), `question/behaviour/{deferredfeedback,immediatefeedback,interactive,interactivecountback,adaptive,adaptivenopenalty,deferredcbm,immediatecbm,manualgraded,informationitem,missing}/behaviour.php`, `*/behaviourtype.php`.
- `question/engine/states.php` (L139-250 predicados, L363-520 clases), `question/engine/lib.php` (`question_engine::make_archetypal_behaviour` L185).
- `question/classes/statistics/questions/calculator.php` (L92-474), `question/classes/statistics/responses/analyser.php`, `mod/quiz/report/statistics/classes/calculator.php` (L59-136, L247-290), `question/bank/statistics/classes/helper.php`.
- `*/db/install.xml` de cada `question/type/*` (esquemas de la sección 2).
