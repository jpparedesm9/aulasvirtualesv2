---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, calificaciones, tests, casos-dorados]
---

# Moodle 5.0 (profundo) — Casos de prueba dorados del libro de calificaciones

Conjunto de **escenarios numéricos** calculados a mano a partir del código de Moodle 5.0.11 y pensados para convertirse en tests de la nueva plataforma (Spring Boot + PostgreSQL). Algoritmos de origen: [[moodle-profundo-calificaciones-agregacion]] (cada fórmula citada con archivo:línea) y [[moodle-profundo-calificaciones-recalculo]]. Modelo base: [[moodle-libro-calificaciones]], [[moodle-evaluacion-modelo-postgresql]].

> [!warning] Método y límites de confianza
> - **ACTUALIZACIÓN (validación empírica, ver [[moodle-validacion-calificaciones-casos-dorados]])**: se ejecutaron 102 subcasos en una instancia 5.0.11 real; 96 coincidían con lo esperado y 6 se corrigieron (marcados ❌ en la primera columna; ✅ = verificado en instancia; ⏭ = no ejecutado). Los casos de confianza B (GC-11, GC-13c, GC-21, GC-22, GC-24) quedan **verificados**. El párrafo siguiente describe el método original.
> - Cada resultado se derivó **leyendo la fórmula en el código** (columna *Verifica*) y se recomprobó con aritmética independiente. **No se ejecutó PHP** ni se consultó una instancia Moodle (restricción de la máquina de pruebas de carga), así que son resultados *derivados*, no *observados*. Antes de congelarlos, contrastar los GC-xx con una instancia 5.0.x real (script `behat`/PHPUnit de `lib/grade/tests/` o `grade_category_test.php`) — marcado en la columna **Conf.** (A = fórmula trivial y consistente con tests de Moodle; B = camino con varios pasos, revisar una vez contra instancia real).
> - Tolerancia recomendada: `|esperado − real| ≤ 1e-5` (Moodle compara a 5 decimales con `grade_floats_different`, `lib/gradelib.php:1665`). Todos los resultados se dan con 5 decimales cuando no son exactos.

## 0. Convenciones de los fixtures

- **Defaults**: `grademin=0` en ítems; categoría raíz del caso **no natural** con `grademin=0, grademax=100`; `aggregateonlygraded=1` (default de sitio); sin `droplow/keephigh`; sin ocultos/bloqueos; `unlimitedgrades` desactivado; `grade_includescalesinaggregation=1`; `grade_minmaxtouse=1` (item).
- Notación de ítem: `A 8/10` = nota 8 sobre `grademax` 10. `null` = sin nota. `coef` = `aggregationcoef` (peso en método 10; flag/multiplicador de crédito extra en 11, 12, 13). `w2` = `aggregationcoef2` (peso natural). `ov` = `weightoverride=1`.
- `v` = nota normalizada 0..1 (`standardise_score(nota, min, max, 0, 1)`, `grade_grade.php:726`). En Natural se normaliza con **min=0** (`grade_category.php:717`).
- Resultado = `nota total` y, entre paréntesis, el **rango del usuario** (`rawgrademin..rawgrademax` del total) cuando aplica.

### Plantilla JSON sugerida (agnóstica al lenguaje)

```json
{
  "id": "GC-01",
  "category": { "aggregation": "MEAN", "min": 0, "max": 100, "dropLow": 0, "keepHigh": 0, "onlyGraded": true },
  "items": [ { "key": "A", "max": 10, "min": 0, "grade": 8, "weight": null, "extra": 0, "weightOverride": false, "excluded": false } ],
  "expected": { "grade": 71.66667, "rangeMax": 100, "weights": { "A": 0.33333, "B": 0.33333, "C": 0.33333 },
                "status": { "A": "used", "B": "used", "C": "used" } }
}
```

```java
// Esqueleto JUnit5: la estrategia es pura (sin I/O)
@ParameterizedTest @MethodSource("goldenCases")
void aggregates(GoldenCase c) {
    var r = strategyFor(c.category().aggregation()).aggregate(c.inputs(), c.category());
    assertThat(r.grade()).isCloseTo(c.expected().grade(), within(1e-5));
    c.expected().weights().forEach((k, w) -> assertThat(r.weights().get(k)).isCloseTo(w, within(1e-5)));
}
```

## 1. Media (`GRADE_AGGREGATE_MEAN`, 0)

| ID | Entradas | Cálculo | Resultado | Verifica | Conf. |
|---|---|---|---|---|---|
| GC-01<br>✅ verificado en instancia | A 8/10, B 15/20, C 30/50 | `v = .8, .75, .6` → `Σ/3 = .716667` → `×100` | **71.66667** (peso 1/3 c/u, estado `used`) | `grade_category.php:1477-1488`, `:805` | A |
| GC-02a<br>✅ verificado en instancia | A 8/10, B `null`, C 6/10; `onlyGraded=1` | B sale (`novalue`, peso 0); `(.8+.6)/2 = .7` | **70.00000** | `:694-699`, `:737-743` | A |
| GC-02b<br>✅ verificado en instancia | ídem con `onlyGraded=0` | B entra como 0: `(.8+0+.6)/3` | **46.66667** (B `used`, peso 1/3) | `:737-739` | A |
| GC-03<br>✅ verificado en instancia | A, B, C todos `null` (ambos modos de `onlyGraded`) | `allnull` ⇒ total `null` (no 0) | **null** | `:727-731`, `:801-803` | A |
| GC-04<br>✅ verificado en instancia | S: escala-valor 60 en rango **20..100**; T 10/10 | `v_S = (60−20)/80 = .5`, `v_T = 1` → `.75` | **75.00000** | `standardise_score` `:719` | A |
| GC-05<br>✅ verificado en instancia | A 8/10, B 6/10; categoría con `grademin=10, grademax=60` | `mean=.7` → `.7×(60−10)+10` | **45.00000** (rango 10..60) | `:805` | A |

## 2. Media ponderada (10), ponderada simple (11), media con crédito extra (12)

| ID | Entradas | Cálculo | Resultado | Verifica | Conf. |
|---|---|---|---|---|---|
| GC-06<br>✅ verificado en instancia | Método 10: A 8/10 coef 3; B 15/20 coef 2; C 6/10 coef 0 | `(3×.8 + 2×.75)/(3+2) = 3.9/5`; C ignorado (`coef ≤ 0`) | **78.00000**; pesos A .6, B .4, C 0 | `:1126-1153` | A |
| GC-07<br>✅ verificado en instancia | Método 10: todos con `coef` 0 (o negativo) | `Σcoef = 0` ⇒ `agg=null` | total **null** | `:1140-1141` | A |
| GC-08<br>✅ verificado en instancia | Método 11: A 8/10, B 15/20, C 30/50 | pesos = rango del ítem 10, 20, 50; `S = 8+15+30 = 53`, `W = 80` | **66.25000** (= puntos/total) | `:1155-1225` | A |
| GC-09a<br>✅ verificado en instancia | Método 11: A 8/10, B 15/20, **E 5/10 extra** (`coef` 1) | `S = 8+15 = 23`, `W = 30`; extra suma solo a `S`: `+10×.5 = 28` → `28/30` | **93.33333**; peso real de E = `10/30` | `:1177-1225` | A |
| GC-09b<br>✅ verificado en instancia | Método 11: A 10/10, B 20/20, E 5/10 extra | `S=30+5=35`, `35/30 = 1.16667` → `bounded` a `grademax=100` | **100.00000**; peso de E = **0** (no aportó) | `:1205-1207`, `grade_item.php:1694` | A |
| GC-10a<br>✅ verificado en instancia | Método 12: A 6/10, B 12/20, **E 5/10 extra coef 1** | `S0 = .6+.6`, `n=2`; `+1×.5` → `1.7/2` | **85.00000**; pesos A,B,E = .5, .5, .5 | `:1244-1313` | A |
| GC-10b<br>✅ verificado en instancia | Método 12: igual pero E `coef` 0.5 | `(1.2 + .5×.5)/2 = 1.45/2` | **72.50000** | `:1263` | A |
| GC-11<br>✅ verificado en instancia | Método 12: A 9/10, B 19/20, E 10/10 extra coef 1 | `(.9+.95+1)/2 = 1.425` → bounded **100**; peso de E = `(100−92.5)/100/1.0` | **100.00000**; peso A=B=.5; **peso E = 0.075** | `:1281-1285` | B |

> [!note] Detalles de GC-11
> El peso de un extra "recortado" se reporta como `(bounded − normOld)/(catmax−catmin) / v_extra`; `normOld = (.9+.95)/2 = .925 → 92.5`. El peso solo afecta a la explicación al alumno; la **nota** es la acotada.

## 3. Mediana, mínima, máxima, moda

Fixture común: A 4/10, B 12/20, C 40/50, D 100/100 → `v = .4, .6, .8, 1.0`.

| ID | Método y entradas | Resultado | Pesos | Verifica | Conf. |
|---|---|---|---|---|---|
| GC-12a<br>✅ verificado en instancia | MEDIAN (2) con A,B,C,D (n par) | `(.6+.8)/2` = **70.00000** | `0, .5, .5, 0` | `:1041-1065` | A |
| GC-12b<br>✅ verificado en instancia | MEDIAN con A,B,C (n impar) | **60.00000** (valor central) | `0,1,0` | `:1051,1062` | A |
| GC-12c<br>✅ verificado en instancia | MIN (4) con A..D | **40.00000** | 1 al menor, 0 resto | `:1067-1078` | A |
| GC-12d<br>✅ verificado en instancia | MAX (6) con A..D | **100.00000** | 1 al mayor | `:1080-1091` | A |
| GC-13a<br>✅ verificado en instancia | MODE (8): 8/10, 16/20, 6/10 → `.8, .8, .6` | **80.00000** | `.5, .5, 0` (`1/top`) | `:1093-1124` | A |
| GC-13b<br>✅ verificado en instancia | MODE: `.6, .6, .8, .8` (empate de frecuencia) | **80.00000** (el **mayor** de los modos: `rsort`) | `.5` a los dos .8 | `:1114-1115` | A |
| GC-13c<br>✅ verificado en instancia | MODE sin repetidos: `.2,.5,.9` | todas freq 1 ⇒ moda = mayor ⇒ **90.00000** | `1.0` solo al ítem .9 | `:1112-1122` | B |

> [!warning] GC-13a depende de la representación de floats
> Moodle convierte a **string** antes de contar (`array_count_values`). `8/10` y `16/20` producen el mismo double (`0.8`), pero valores calculados con distinto camino pueden diferir en el último bit. En la nueva plataforma, comparar la moda con redondeo a 5 decimales (`BigDecimal.setScale(5)`) para ser determinista.

## 4. Drop lowest / keep highest

| ID | Entradas | Cálculo | Resultado | Verifica | Conf. |
|---|---|---|---|---|---|
| GC-14a<br>✅ verificado en instancia | MEAN `droplow=1`; A 4/10, B 12/20, C 40/50, D 100/100 | se quita A (.4); `(.6+.8+1)/3` | **80.00000** (A `dropped`, peso 0) | `:1784-1851` | A |
| GC-14b<br>❌ corregido | MEAN `keephigh=2` mismos ítems | se conservan D y C: `(1+.8)/2` (si `keephigh` está liberado) | **70.00000** con la config por defecto de 5.0 (`grade_keephigh` forzado a 0 ⇒ `keephigh` se ignora aunque la fila valga 2). **90.00000** solo si el sitio libera el ajuste (verificado desactivando el flag en memoria; A y B `dropped`) | `:1853-1869`, `grade_category.php:2684`, `grade_item.php:1736`, `admin/settings/grades.php:147` | A |
| GC-14c<br>✅ verificado en instancia | MEAN `droplow=1` y `keephigh=2` configurados a la vez | al guardar, `droplow>0` fuerza `keephigh=0` | = GC-14a (80.0) | `:256-261` | A |
| GC-15a<br>❌ corregido | MEAN `droplow=1`; A 5/10 (.5), B 10/20 (.5), C 9/10 (.9) | empate .5: se quita el de **mayor `grademax`** (B); `(.5+.9)/2` | **70.00000** ✅; estado de B = **`unknown`** (peso 0), no `dropped` (`array_diff` por valor, `grade_category.php:752`); A `used` | `:1822-1845` | A |
| GC-15b<br>❌ corregido | Método 11 `droplow=1`; mismos ítems | se quita B (20): `S=10×.5+10×.9=14`, `W=20` | **70.00000** ✅ (si se quitara A sería 63.33333); B queda `unknown` peso 0, no `dropped` (ver GC-15a) | `:1839-1843`, `:1155` | A |
| GC-16a<br>✅ verificado en instancia | MEAN `droplow=1`; A 10/10, B `null`, C 5/10; `onlyGraded=0` | B=0 es el menor ⇒ se quita B; `(1+.5)/2` | **75.00000** | `:737-739`, `:1784` | A |
| GC-16b<br>✅ verificado en instancia | ídem con `onlyGraded=1` | B sale antes (novalue); `droplow` quita el menor de {A,C}=C; queda A | **100.00000** | `:694-699`, `:748` | A |
| GC-17<br>✅ verificado en instancia | Método 11 `droplow=1`; A 2/10 (.2), B 6/10 (.6), **E 1/10 extra** (.1) | los extra nunca se quitan: se quita A (no E); `S=10×.6+10×.1=7`, `W=10` | **70.00000** (sin drop: `(2+6+1)/20=45.0`) | `:1807`, `:1834` | A |
| GC-17b<br>✅ verificado en instancia | `droplow=5` con 4 ítems no extra (test unitario de Moodle) | se quitan todos ⇒ `grade_values` vacío ⇒ total **null** | **null** | `grade_category_test.php:563-573`, `:766-781` | A |

## 5. Natural (`GRADE_AGGREGATE_SUM`, 13)

Todas las categorías naturales cumplen `grademax(categoría) = Σ grademax` de hijos no-extra con `w2>0`, `grademin=0` (`auto_update_max`, `:1518`).

| ID | Entradas | Cálculo | Resultado (rango de usuario) | Verifica | Conf. |
|---|---|---|---|---|---|
| GC-18<br>✅ verificado en instancia | A 8/10, B 15/20, C 30/50 (pesos automáticos) | `G=80`; `w = 10/80, 20/80, 50/80`; `Σ v·w·G = 8+15+30` | **53.00000 / 80** (66.25 %) | `:1315-1475` | A |
| GC-19a<br>✅ verificado en instancia | ídem pero B `null`, `onlyGraded=1` | B sale; `G=60` (solo A y C); `38` | **38.00000 / 60** (63.33 %); el **ítem** total sigue en 80 | `:1330-1352`, `:811-812` | A |
| GC-19b<br>✅ verificado en instancia | ídem con `onlyGraded=0` | B=0 y cuenta su máximo: `G=80`; `8+0+30` | **38.00000 / 80** (47.5 %) | `:737-739` | A |
| GC-20a<br>✅ verificado en instancia | `droplow=1`; A 3/10, B 7/10, C 9/10 (mismo max, mismo `w2`) | `auto_update_max`: `max=20`; usuario: se quita A; `G=20`; `7+9` | **16.00000 / 20** | `:1584`, `:1881-1934` | A |
| GC-20b<br>✅ verificado en instancia | `droplow=1`; A 3/10, B 7/**20**, C 9/10 (max distintos) | `can_apply_limit_rules()=false` ⇒ **se ignora** `droplow`; `3+7+9` | **19.00000 / 40** (47.5 %) | `:1919-1923` | A |
| GC-21a<br>✅ verificado en instancia | A 8/10 **ov w2=0.5**, B 15/20, C 30/50 | `auto_update_weights`: `wB=(20/70)(.5)=.142857`, `wC=(50/70)(.5)=.357143`; `Σ v·w·G = 32+8.57143+17.14286` | **57.71429 / 80** (72.14286 %) | `:1359-1398`, `:1750-1751` | B |
| GC-21b<br>✅ verificado en instancia | A ov w2=.8, B ov w2=.6, C auto (overrides suman 1.4 > 1) | se normalizan: `wA=.8/1.4=.571429`, `wB=.428571`, `wC=0` (C no cuenta en el máximo: `G=30`); `.8×.571429×30 + .75×.428571×30` | **23.35714 / 30** (77.857 %) | `:1695-1700`, `:1763`, `:1744` | B |
| GC-22<br>✅ verificado en instancia | Curso natural ⊃ Sub natural {A 8/10, B `null`/10} + D 40/50; `onlyGraded=1` | Sub: `G=10` ⇒ nota **8/10** (rawgrademax 10, ítem total max 20). Curso: Sub pesa su **rawgrademax de usuario** (10): `G=10+50=60`; `8+40` | Curso **48.00000 / 60** (80 %) | `grade_grade.php:405-430`, `grade_category.php:1334-1339` | B |
| GC-23a<br>✅ verificado en instancia | A 6/10, B 15/20, **E 5/10 extra (coef 1)** | `G=30` (el extra no suma al máximo), `wE = 10/30`; `6+15+5` | **26.00000 / 30** | `:1342-1347`, `:1408` | A |
| GC-23b<br>✅ verificado en instancia | A 10/10, B 20/20, E 5/10 extra | `sum=35 > G=30` ⇒ `bounded_grade` con `grademax=30` | **30.00000 / 30**; peso de E = **0** | `:805-806`, `:1451-1453` | A |
| GC-24<br>✅ verificado en instancia | Natural: S (escala 1..5, nota 3) + A 8/10 | la escala cuenta `grademax=5`; `v_S = 3/5` (min=0 en natural) ; `G=15`; `3+8` | **11.00000 / 15** (73.33333 %) | `:717`, `grade_item.php:1062-1063` | B |
| GC-25<br>✅ verificado en instancia | Natural anidado: Curso ⊃ Cat1 (**MEAN**, max 100: A 8/10, B 15/20) + D 40/50 | Cat1 = `.775×100 = 77.5`; curso `G=100+50=150`; `77.5+40` | **117.50000 / 150** (78.33333 %) | `:1477`, `:1388` | A |

> [!note] Notas
> - GC-21a: la categoría padre persiste `coef2`; los pesos automáticos se recalculan **antes** de agregar (`pre_regrade_final_grades`). El peso manual del ítem sin cambios conserva `0.5`.
> - GC-21b: efecto secundario **destructivo**: `auto_update_weights` reescribe los `aggregationcoef2` de los ítems con override (0.571/0.429) cuando la suma > 1; hay que decidir si el modelo nuevo normaliza al guardar o al calcular.
> - GC-22: ilustra el invariante #1 de [[moodle-profundo-calificaciones-agregacion]] (rango por usuario).
> - GC-24: con `grade_includescalesinaggregation=0` la escala no entraría (`depends_on` solo `GRADE_TYPE_VALUE`): resultado **8/10**.

## 6. Mixtos: excluidos, jerarquía no natural

| ID | Entradas | Cálculo | Resultado | Verifica | Conf. |
|---|---|---|---|---|---|
| GC-26a<br>✅ verificado en instancia | MEAN; A 8/10, B 15/20 **excluida**, C 6/10 | B ⇒ `dropped` (peso 0); `(.8+.6)/2` | **70.00000** | `:701-705` | A |
| GC-26b<br>✅ verificado en instancia | Natural; A 8/10, B 15/20 **excluida**, C 30/50 | `G=60`; `8+30` | **38.00000 / 60** | `:701-705`, `:1330` | A |
| GC-27<br>✅ verificado en instancia | Curso método 10; Cat1 coef 2 (MEAN: A 8/10, B 15/20 ⇒ .775), D 40/50 coef 1 (.8) | `(2×.775+1×.8)/3` | **78.33333** | `:1126-1153` | A |

## 7. Capa raw → final de un ítem de actividad (`adjust_raw_grade`)

| ID | Entradas | Resultado | Verifica |
|---|---|---|---|
| R-01<br>✅ verificado en instancia | ítem 0..10; raw 8 (raw 0..10) | final **8** (sin reescalado) | `grade_item.php:906-932` |
| R-02<br>✅ verificado en instancia | el ítem pasa a 0..20; la celda conserva `rawgrademax=10`; **regrade completo** | final **16** (reescala `raw`) — salvo que el módulo tenga `<mod>_rescale_activity_grades` (solo `assign`), en cuyo caso **no** se reescala en el libro | `:923-926`, `mod/assign/lib.php:1313` |
| R-03<br>✅ verificado en instancia | ítem 0..20, `multfactor=0.5`, `plusfactor=2`; raw 8 (rawmax 10) | `16×.5+2 =` **10** | `:929-930` |
| R-04<br>✅ verificado en instancia | igual con `multfactor=2` | `16×2=32` ⇒ acotado a **20** | `:932`, `:1694` |
| R-05<br>✅ verificado en instancia | ítem con `grademin=grademax=5` | siempre devuelve `grademax` (**5**) para cualquier raw no null; con `grademax<grademin` ⇒ `null` | `:913-919` |
| R-06<br>✅ verificado en instancia | escala 1..5; raw 3.6 / 2.4 / 2.5 / 7 | **4 / 2 / 3 / 5** (`round(x+0.00001)`, luego clamp) | `:1675` |
| R-07<br>✅ verificado en instancia | "Reescalar notas existentes" 0..10 → 0..20; raw 8 | **16** (`(raw−oldmin)·scale+newmin`) ; 0..100→0..1 **rechazado** (`newrange ≤ 1`). Precondición observada: el ítem debe tener ya el nuevo `grademax` antes de llamar a la función (si no, `adjust_raw_grade` acota a 10) | `:980-1022` |
| R-08<br>✅ verificado en instancia | celda `overridden` (final 9) y llega `rawgrade=5` | `rawgrade=5` se guarda; `finalgrade` **sigue 9**; el feedback del módulo no se aplica | `:2062-2070` |

## 8. Fórmulas (`grade_item::compute`)

Ítem F con rango 0..100 salvo indicación. Entradas = `finalgrade` de A, B (C).

| ID | Fórmula | Entradas | Resultado | Verifica |
|---|---|---|---|---|
| F-01a<br>✅ verificado en instancia | `=[[A]]+[[B]]` | A=40, B=`null` | **40** (null = 0) | `grade_item.php:2304-2310` |
| F-01b<br>✅ verificado en instancia | idem | A=`null`, B=`null` | **null** (todas null) | `:2363-2365` |
| F-02<br>✅ verificado en instancia | `=[[A]]*2` | A=80 | `160` ⇒ **100** (acotado) | `:2378` |
| F-03<br>✅ verificado en instancia | `=([[A]]+[[B]])/2` | A=60, B=`null` | **30** | idem |
| F-04<br>✅ verificado en instancia | `=[[A]]/[[B]]` | B=0 (o null) | evaluación `false` ⇒ final **null** y el regrade devuelve error `"Could not calculate grades for grade item"` | `evalmath.class.php:447`, `grade_item.php:2373-2375`, `:822-826` |
| F-05<br>✅ verificado en instancia | `=if([[A]]>=50, 100, 0)` | A=50 / 49.99999 | **100 / 0** | `evalmath.class.php:521-528`, `:452-460` |
| F-06<br>✅ verificado en instancia | `=round([[A]]/3, 1)` (ítem 0..10) | A=8 | `2.67` → **2.7** | `$fc round(1,2)` |
| F-07<br>✅ verificado en instancia | `=average([[A]],[[B]],[[C]])` | A=9, B=6, C=`null` | `(9+6+0)/3 =` **5** | `:2304-2310`, `EvalMathFuncs::average` |
| F-08<br>✅ verificado en instancia | X: `=[[Y]]`, Y: `=[[X]]` | cualquiera | ni X ni Y llegan a final (observado: ambos `needsupdate=1`, mensaje exacto `Error in the calculation of grade item X.`); tras 2 pasadas sin progreso ⇒ `errors[X]`, `errors[Y]` = `"Error in the calculation of grade item …"`; siguen `needsupdate=1` | `gradelib.php:1350-1368` |
| F-09<br>❌ corregido | F: `=[[F]]+1` (auto-referencia) | — | `validate_formula` la quita de dependencias y evalúa ⇒ devuelve el **string `"Invalid formula"`** (no `false`; `true` si es válida) | `grade_item.php:2449-2452`, `evalmath.class.php` `undefinedvariable` |
| F-10<br>❌ corregido | `=[[inexistente]]` | — | `normalize_formula` no lo reemplaza ⇒ queda `[[`; `compute()` devuelve `false`; `validate_formula` devuelve el **string `"Invalid formula"`** (truthy en PHP) | `:2233-2236`, `:2477-2479` |

## 9. Visualización (`grade_format_gradevalue`)

Valores `v` de ejemplo; decimales por defecto = 2.

| ID | Entrada | Resultado | Verifica |
|---|---|---|---|
| D-01<br>✅ verificado en instancia | REAL, `71.666667`, decimales 2 / 1 / 0 | `"71.67"` / `"71.7"` / `"72"` | `gradelib.php:861-872` (`number_format`, redondeo half-up) |
| D-02<br>✅ verificado en instancia | PERCENTAGE, ítem 0..80, `53` | `"66.25 %"`; decimales 0: `"66 %"`; `min==max` ⇒ `''` | `:884-893` |
| D-03<br>✅ verificado en instancia | PERCENTAGE, ítem 20..100, `60` | `"50.00 %"` | `:891` |
| D-04<br>✅ verificado en instancia | LETTER (tabla de sitio por defecto) para % = 100, 93, 92.99999, 90, 89.99999, 87, 83, 80, 77, 73, 70, 67, 60, 59.99999, 0 | `A, A, A-, A-, B+, B+, B, B-, C+, C, C-, D+, D, F, F` (comparación `>=` de arriba abajo) | `:975-981`, `:919-929` |
| D-05<br>✅ verificado en instancia | REAL_LETTER, ítem 0..20, `17.5` | `"17.50 (B+)"`; LETTER_PERCENTAGE ⇒ `"B+ (87.50 %)"` | `:828-831`, `:840-843` |
| D-06<br>✅ verificado en instancia | `null` / gradetype TEXT o NONE | `"-"` / `""` | `:792-799` |
| D-07<br>✅ verificado en instancia | Escala `"No cumple,Parcial,Cumple"` (1..3): REAL valor 2 / 3.4; PERCENTAGE valor 2 | `"Parcial"` / `"Cumple"` (3.4 → round → 3); `"50.00 %"` | `:862-868`, `grade_item.php:1675` |
| D-08<br>✅ verificado en instancia | Letras de curso `{90:Sobresaliente, 70:Notable, 50:Aprobado, 0:Suspenso}`; valor 69.9 % | `"Aprobado"` (la capa de **curso reemplaza** por completo a la de sistema; no se mezclan) | `:995-1007` |
| D-09<br>✅ verificado en instancia | Total natural 38/60 (GC-19a) en informe de usuario, LETTER | % calculado con el `grademax` **de usuario** (60): 63.33 % ⇒ `D` | `user.php:566-569` |

## 10. Visibilidad (ocultos) — vista del alumno

Fixture: MEAN, A 8/10 **oculta (`hidden=1`)**, B 15/20, C 30/50; cálculo "virtual" `get_hiding_affected`.

| ID | Entradas | Resultado | Verifica |
|---|---|---|---|
| V-01a<br>✅ verificado en instancia | `showtotalsifcontainhidden=0` (default) | total del alumno **`-`** (null), estado `unknown`, peso null | `report/lib.php:586-612` |
| V-01b<br>✅ verificado en instancia | `=1` | total **recalculado sin A**: `(.75+.6)/2` = **67.50000**; A `dropped`; B,C peso .5 | `grade_grade.php:831-834`, `:974-1016` |
| V-01c<br>✅ verificado en instancia | `=2` | total real **71.66667** | `report/lib.php:540-546` |
| V-01d<br>✅ verificado en instancia | Profesor (`moodle/grade:viewhidden`) | siempre 71.66667, filas atenuadas | `user.php:527-529`, `:558` |
| V-02a<br>✅ verificado en instancia | Natural, A 8/10 oculta, B 15/20, C 30/50; `=1` | **45.00000 / 70** (64.28571 %); pesos B 20/70=.28571, C 50/70=.71429; A `dropped` | `:1330`, `:1001-1005` |
| V-02b<br>✅ verificado en instancia | ídem `=0` | `-`; estado `unknown` para que no se despeje el total por pesos | `report/lib.php:607-612` |
| V-03<br>✅ verificado en instancia | `hidden = T` (timestamp futuro) | `is_hidden()` = verdadero hasta `T`; `is_hiddenuntil()` verdadero; a `T+1` visible **sin escritura en BD** (función del reloj) | `grade_object.php:457-467`, `grade_grade.php:626-652` |
| V-04<br>✅ verificado en instancia | `get_hidden()`: ítem 1 / celda 0 ⇒ 1; ítem 0 / celda t ⇒ t; ambos timestamps ⇒ el **mayor**; celda 1 ⇒ 1 | tabla de arriba | `grade_grade.php:659-681` |
| V-05<br>❌ corregido | `set_hidden(0)` sobre un ítem oculto cuya categoría está oculta | **NO** tiene efecto sobre el total de la categoría: `grade_category::set_hidden($h,false)` no toca el ítem total; solo `Cat->set_hidden(0, true)` (cascada) lo destapa (observado) | `grade_item.php:762-770` |
| V-06<br>⏭ no ejecutado | `showhiddenitems`: 0 / 1 / 2 con ítem `hidden=1` y con `hidden=T` | 0: fila oculta siempre; 1: oculta solo los **permanentes**; 2: visible con `-` | `user.php:533-536`, `:507-509` |
| V-07<br>✅ verificado en instancia | Ítem calculado que cita A (oculta), `=1` | cae en `unknown` ⇒ se muestra su valor **almacenado** (que incluye A) — fuga conocida | `grade_grade.php:897-908`, `report/lib.php:614-621` |

## 11. Contrato `grade_update()`

| ID | Llamada | Efecto / retorno | Verifica |
|---|---|---|---|
| U-01<br>✅ verificado en instancia | `grade_update('mod/quiz', 2, 'mod','quiz',7,0, [5=>['userid'=>5,'rawgrade'=>15]], ['itemname'=>'Q1','gradetype'=>1,'grademax'=>20,'grademin'=>0])` | crea ítem (marca `needsupdate` ítem + curso); celda `raw=15, rawmin=0, rawmax=20, final=15`; no hay regrade inline (ítem sucio); retorna **0** | `gradelib.php:105-130`, `grade_item.php:568`, `:2153` |
| U-02<br>✅ verificado en instancia | misma llamada repetida sin cambios | sin escrituras, sin evento, sin historial | `grade_item.php:2126-2132` |
| U-03<br>✅ verificado en instancia | nota con `feedback` pero **sin** clave `rawgrade` | `rawgrade` intacto (clave ausente = no cambiar) | `gradelib.php:254-264` |
| U-04<br>✅ verificado en instancia | `rawgrade => null` y sin feedback | `finalgrade=null`; `timemodified=null` ("sin calificar") | `grade_item.php:2082-2084` |
| U-05<br>✅ verificado en instancia | ítem nuevo con `gradetype=0` | **no se crea**; retorna 0 | `gradelib.php:122-125` |
| U-06<br>✅ verificado en instancia | ítem existente con `locked` | retorna **4** (`ITEM_LOCKED`); no aplica detalles ni notas. Observado: bloquear un ítem con `needsupdate=1` solo programa `locktime`; hacer regrade antes de bloquear | `:133-136` |
| U-07<br>✅ verificado en instancia | celda bloqueada entre varias | esa celda falla; las demás se aplican; retorna **1** | `:291-294` |
| U-08<br>✅ verificado en instancia | `[7 => ['userid'=>8,...]]` (índice ≠ userid) | nota ignorada; si no queda ninguna, retorna **1** | `:192-206` |
| U-09<br>✅ verificado en instancia | alta con `scaleid=3` y `grademax=100` | `grademax/min` **ignorados**; el ítem queda `1..N` | `:109-115`, `grade_item.php:1062` |
| U-10<br>✅ verificado en instancia | `itemdetails['deleted']=1` | borra el ítem y sus notas (historial `delete`); **0** aunque no exista | `:92-101` |
| U-11<br>✅ verificado en instancia | `itemdetails['reset']=1` | borra todas las notas, incluso bloqueadas; **0** | `:166-169` |
| U-12<br>✅ verificado en instancia | dos ítems con la misma clave natural | **2** (`MULTIPLE`) | `:84-90` |
| U-13<br>✅ verificado en instancia | `dategraded`/`datesubmitted` en la nota | `timemodified` / `timecreated` de la celda | `grade_item.php:2077-2093` |
| U-14<br>⏭ no ejecutado | cambio de `grademax` 20→40 en `itemdetails` | `update()` + `needsupdate`; las celdas existentes se reescalan en el regrade completo (R-02) | `gradelib.php:146-160`, `grade_item.php:316` |

## 12. Recálculo y grafo

| ID | Escenario | Resultado esperado | Verifica |
|---|---|---|---|
| G-01<br>✅ verificado en instancia | Curso limpio. Árbol: Curso ⊃ {Cat1 ⊃ {A,B}, Cat2 ⊃ {C}}. Cambia la nota de A (alumno U) | solo se recalculan A, Cat1 y Curso **para U**; Cat2 se marca final sin cálculo (no depende de A) | `gradelib.php:1304-1325` |
| G-02<br>✅ verificado en instancia | Igual pero el ítem curso ya tiene `needsupdate=1` | no hay camino rápido: `updated_item.force_regrading()` y se devuelve error; el siguiente lector hace regrade completo | `:1178-1181` |
| G-03<br>✅ verificado en instancia | Ciclo X↔Y | `errors` con X e Y; ambos `needsupdate=1` | `:1350-1368` |
| G-04<br>✅ verificado en instancia | Ítem bloqueado (y no categoría) | `depends_on=[]` ⇒ se trata como final y no se recalcula | `grade_item.php:1712-1716`, `:816-818` |
| G-05<br>✅ verificado en instancia | `needsupdate=0` + `async=true` | retorna `true`, **no** encola | `gradelib.php:1184-1192` |
| G-06<br>✅ verificado en instancia | `needsupdate=1` + `async=true`, dos llamadas en la misma petición y otra desde otra petición | 1 tarea encolada (caché de petición + `queue_adhoc_task(...,true)`) | `:1194-1215` |
| G-07<br>⏭ no ejecutado | Ítems con ids Curso(1), Cat(2), A(3) (si el orden de iteración es por id) y A sucio | pasada 1 recalcula A (Curso y Cat esperan); pasada 2 Cat; pasada 3 Curso (converge en ≈`profundidad` pasadas) | `:1265-1349` |
| G-08<br>✅ verificado en instancia | Cambio de método de agregación de una categoría | marca ítem categoría + curso; el regrade recorre de la **categoría más profunda a la raíz** (`pre_regrade` en orden decreciente de `depth`) | `grade_category.php:239-266`, `gradelib.php:1223-1236` |
| G-09<br>⏭ no ejecutado | Ajuste de sitio `grade_minmaxtouse` | **todos** los `grade_items` del sitio `needsupdate=1` | `adminlib.php:6118`, `gradelib.php:1071` |

## 13. Cobertura sugerida y orden de implementación

| Fase | Casos | Objetivo |
|---|---|---|
| 1. Núcleo puro | GC-01..GC-05, GC-12, GC-13 | `standardise`, normalización, vacíos/`onlyGraded`, `allnull`, mediana/moda |
| 2. Pesos | GC-06..GC-11, GC-27 | media ponderada, SWM, crédito extra, pesos reportados |
| 3. Límites | GC-14..GC-17 | drop/keep, empates por `grademax`, extras |
| 4. Natural | GC-18..GC-25 | máximos por usuario, overrides, anidación, extras, escalas |
| 5. Estados | GC-26, R-01..R-08, U-01..U-14 | excluidos, overrides, raw→final, API de publicación |
| 6. Presentación | D-01..D-09, V-01..V-07 | formato y reglas de visibilidad (otra fuente de verdad: servicio de lectura) |
| 7. Orquestación | F-01..F-10, G-01..G-09 | fórmulas, dependencias, regrade incremental y asíncrono |

## Lecciones para la nueva plataforma

- Implementar la agregación como **funciones puras** (`AggregationStrategy`) y probarlas con esta tabla *antes* de tocar BD: GC-01..GC-27 no requieren infraestructura y cubren cada rama del `switch` de Moodle (`grade_category.php:1039-1489`).
- Mantener los **mismos nombres de estado** (`used/extra/dropped/novalue/excluded/unknown`) y pesos reportados; son parte del contrato visible al alumno (GC-02, GC-09..GC-11, V-01/V-02).
- Fijar por contrato las **decisiones sutiles** que estos tests exponen: empate de drop-low por mayor `grademax` (GC-15), `droplow` ignorado en Natural no homogéneo (GC-20b), moda → mayor valor (GC-13b), `smax==smin` ⇒ 100 % (sección 0 de [[moodle-profundo-calificaciones-agregacion]]), acotado al `grademax` con crédito extra (GC-09b, GC-23b), `null→0` en fórmulas salvo todos null (F-01).
- Cada fixture debería ejecutarse **dos veces**: por el servicio de cálculo completo y por el camino incremental (G-01) — ambos deben coincidir; es la mejor defensa contra deriva entre regrade completo y rápido.
- Añadir **property-based tests** (jqwik): para MEAN/SWM/Natural con pesos automáticos y sin vacíos, `total = Σ puntos / Σ máximos` (equivalencia GC-08 ≡ GC-18); permutar el orden de ítems no cambia el resultado (salvo empates de drop-low); `0 ≤ total ≤ max`.
- ~~Validar contra una instancia real los casos B~~ **Hecho** (2026-10-06): ver [[moodle-validacion-calificaciones-casos-dorados]]; script en `memory/attachments/moodle-lab/validacion-calificaciones.php`. Excepciones a congelar distinto: GC-14b (`keephigh` forzado a 0), estado `unknown` en empates (GC-15), `validate_formula` devuelve string (F-09/F-10), `set_hidden(0)` ineficaz sobre el total (V-05).

## Rutas clave en el código

Base: `/tmp/.../scratchpad/src/moodle/`.

| Tema | Archivo:línea |
|---|---|
| `switch` de métodos | `lib/grade/grade_category.php:1039-1489` |
| Normalización/vacíos/excluidos | `lib/grade/grade_category.php:689-745` |
| `bounded_grade` final | `lib/grade/grade_category.php:805-806`; `lib/grade/grade_item.php:1665-1695` |
| Límites | `lib/grade/grade_category.php:1781-1934`; test `lib/grade/tests/grade_category_test.php:473-603` |
| Natural: máximo y pesos | `lib/grade/grade_category.php:1518-1772` |
| Raw→final | `lib/grade/grade_item.php:906-966`, `:980-1022`, `:2000-2163` |
| Fórmulas | `lib/grade/grade_item.php:2187-2496`; `lib/evalmath/evalmath.class.php:107-120,398-470,521-560` |
| Display | `lib/gradelib.php:791-1013` |
| Ocultos | `lib/grade/grade_grade.php:626-681,806-1036`; `grade/report/lib.php:512-640`; `grade/report/user/classes/report/user.php:507-560,672-710` |
| API | `lib/gradelib.php:64-306` |
| Recalculo | `lib/gradelib.php:1162-1381`; `course/classes/task/regrade_final_grades.php` |
