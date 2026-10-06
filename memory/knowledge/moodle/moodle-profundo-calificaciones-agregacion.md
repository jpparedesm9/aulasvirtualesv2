---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, calificaciones, agregacion, algoritmos]
---

# Moodle 5.0 (profundo) — Algoritmos de agregación del libro de calificaciones

Profundiza [[moodle-libro-calificaciones]] §4/§7 y [[moodle-evaluacion-modelo-postgresql]]. Continúa en [[moodle-profundo-calificaciones-recalculo]] (cuándo y en qué orden se ejecuta esto) y [[moodle-profundo-calificaciones-casos-dorados]] (escenarios numéricos verificados). Mapa general: [[moodle-00-mapa]].

> [!abstract] Resumen en una frase
> Cada total de categoría se calcula **por usuario**: (1) se leen los `finalgrade` de los hijos directos, (2) se **normalizan a 0..1**, (3) se descartan vacíos/excluidos/drop-low/keep-high, (4) se aplica el método (`aggregate_values_and_adjust_bounds`), (5) se **des-normaliza** al rango `grademin..grademax` de la categoría y se acota con `bounded_grade`. Además se persiste *cómo* se usó cada nota (`aggregationstatus` + `aggregationweight`).

## 1. Constantes y defaults (5.0.11)

| Const | Valor | Método UI | ¿Usa `aggregationcoef`? | ¿Usa `aggregationcoef2`? |
|---|---|---|---|---|
| `GRADE_AGGREGATE_MEAN` | 0 | Media de calificaciones | no | no |
| `GRADE_AGGREGATE_MEDIAN` | 2 | Mediana | no | no |
| `GRADE_AGGREGATE_MIN` / `MAX` | 4 / 6 | Mínima / Máxima | no | no |
| `GRADE_AGGREGATE_MODE` | 8 | Moda | no | no |
| `GRADE_AGGREGATE_WEIGHTED_MEAN` | 10 | Media ponderada | **peso** (>0; ≤0 = ignorado) | no |
| `GRADE_AGGREGATE_WEIGHTED_MEAN2` | 11 | Media ponderada simple | **flag crédito extra** (>0) | no |
| `GRADE_AGGREGATE_EXTRACREDIT_MEAN` | 12 | Media con créditos extra | **multiplicador** del extra (float, no solo 0/1) | no |
| `GRADE_AGGREGATE_SUM` | 13 | Natural | flag crédito extra (0/1) | **peso efectivo** (0..1) |

Defaults de sitio (`admin/settings/grades.php`): agregación = **SUM** (l.126), `aggregateonlygraded` = **1** (l.134), `grade_includescalesinaggregation` = **1** (l.45), `droplow`/`keephigh` = 0, `grade_minmaxtouse` = `GRADE_MIN_MAX_FROM_GRADE_ITEM` (`lib/adminlib.php:6094`). `weightoverride` (0/1) solo aplica a Natural.

`grade_category::aggregation_uses_extracredit()` (`grade_category.php:1951`) devuelve true para 11, 12 y 13. `aggregation_uses_aggregationcoef()` (l.1973) para 10, 11, 12 y 13. Los métodos 0, 2, 4, 6, 8 ignoran todos los coeficientes.

Al **mover un ítem** o cambiar el método de la categoría, `grade_item::set_aggregation_fields_for_aggregation($from,$to)` (`grade_item.php:1620`) resetea coeficientes: WEIGHTED_MEAN→WEIGHTED_MEAN conserva pesos; SUM/EXTRA/SWM entre sí resetea peso pero conserva extra (acotado a `min(1,coef)` salvo destino EXTRACREDIT_MEAN); otro caso resetea todo con `get_default_aggregation_coefficient_values()` (`grade_category.php:2723`: WEIGHTED_MEAN → coef 1; SUM → coef2 1).

## 2. Flujo completo `generate_grades()` → `aggregate_grades()`

`grade_category::generate_grades($userid=null)` (`grade_category.php:488`):

```text
si grade_item de la categoría está locked → return
depends_on = grade_item.depends_on()            # hijos DIRECTOS (ítems + categorías hijas), ver recálculo
items = SELECT * FROM grade_items WHERE id IN depends_on
rs = SELECT campos FROM grade_grades WHERE itemid IN (depends_on + este_item) [AND userid=?] ORDER BY userid
por cada fila agrupada por usuario:
    grade_values[itemid]       = finalgrade
    grademin/maxoverrides[itemid] = grade_grade.get_grade_min()/max()     # ¡min/max por usuario!
    si grade.excluded: excluded += itemid
    si itemid == este_item: oldgrade = fila
    al cambiar de usuario → aggregate_grades(usuario_anterior, ...)
```

`aggregate_grades()` (`grade_category.php:605`), pseudocódigo fiel al código:

```text
si userid vacío → return                                     # primera llamada del bucle
grade = oldgrade ?? INSERT grade_grade(item=este, user)      # siempre existe fila del total
si grade.locked o grade.overridden → return                  # total fijado a mano o bloqueado: no se toca
quitar grade_values[este_item]                               # no puede usarse a sí mismo
crear grade_grades (rawgrademin/max del ítem) para cada hijo sin fila   # para poder marcar aggregationstatus

# --- cortocircuito: nada que agregar ---
si grade_values vacío o items vacío o gradetype del total ∉ {VALUE, SCALE}:
    finalgrade = null; (update+evento user_graded si antes tenía valor); dropped = grade_values
    set_usedinaggregation(...); return

# --- NORMALIZACIÓN a 0..1 ---
por cada (itemid, v) en grade_values:
    si v es null y aggregateonlygraded: quitar; novalue[itemid]=0; continuar
    si itemid ∈ excluded: quitar; dropped[itemid]=0; continuar
    min,max = overrides[itemid] ?? items[itemid].grademin/grademax
    si agregación == SUM: v = standardise(v, 0, max, 0, 1)      # asume min=0 para conservar negativos
    si no:               v = standardise(v, min, max, 0, 1)

allnull = todos los valores restantes son null (también true si quedó vacío)

# --- ítems sin valor y no excluidos ---
por cada item en items: si grade_values[item] no seteado (null cuenta) y no excluido:
    si !aggregateonlygraded: grade_values[item] = 0           # null = 0 ("peor nota")
    si no:                   novalue[item] = 0

# --- límites ---
allvalues = grade_values
si can_apply_limit_rules(): apply_limit_rules(grade_values, items)   # droplow / keephigh
dropped += (allvalues − grade_values)
extracredit = {item ∈ grade_values : método usa extra y items[item].aggregationcoef > 0}
asort(grade_values, SORT_NUMERIC)
si grade_values vacío → finalgrade=null; set_usedinaggregation; return    # "no hay suficientes notas"

# --- matemática ---
r = aggregate_values_and_adjust_bounds(grade_values, items, &usedweights, minOv, maxOv)
total_item.grademin/grademax = r.grademin/grademax          # EN MEMORIA, no persiste: sirve para bounded_grade
si SUM: r.grademin = 0                                       # el rango natural se muestra desde 0
si allnull: finalgrade = null
si no:      finalgrade = total_item.bounded_grade( standardise(r.grade, 0,1, r.grademin, r.grademax) )
grade.rawgrademin/max = r.grademin/grademax                 # ← rango REAL usado para ESTE usuario
si cambió finalgrade o rawgrademin/max (grade_floats_different, 5 decimales): UPDATE + evento user_graded
set_usedinaggregation(user, usedweights, novalue, dropped, extracredit)
```

> [!important] Tres invariantes que la nueva plataforma debe copiar
> 1. **El total de una categoría guarda su propio `rawgrademin/rawgrademax` por usuario.** Es lo que permite que un total *natural* sea "38/60" para un alumno con una nota vacía y "53/80" para otro, y que la categoría padre pondere con ese `rawgrademax` (`get_grade_max()` cuando `is_aggregate_item()`, `grade_grade.php:405`).
> 2. **`null` ≠ 0 solo si `aggregateonlygraded=1`.** Con 0 el vacío entra como 0 (tras normalizar), con 1 sale del cálculo y de los pesos.
> 3. **Si todas las entradas son null → total null**, aunque `aggregateonlygraded=0` (bandera `allnull`, l.727) — el 0 implícito no fabrica una nota.

### 2.1 `standardise_score` (`grade_grade.php:726`)

```text
standardise(x, smin, smax, tmin, tmax):
    si x es null → null
    si smax == smin  o  tmin == tmax → tmax          # evita división por 0; devuelve el máximo destino
    return ((x − smin)/(smax − smin)) * (tmax − tmin) + tmin
```

> [!warning] Sutileza: `smax==smin` devuelve `tmax`, no 0
> Un ítem con `grademax == grademin` normaliza a **1** (100 %). Un test de la nueva plataforma debe cubrirlo.

### 2.2 `min/max` por usuario (`get_grade_min_and_max`, `grade_grade.php:405`)

| Condición | min/max usado al normalizar un hijo |
|---|---|
| Hijo es categoría/curso (`is_aggregate_item()`) y **no** calculado | `rawgrademin/rawgrademax` de **la celda** (rango real del subtotal de ese usuario) |
| `grade_minmaxtouse = 2` (`GRADE_MIN_MAX_FROM_GRADE_GRADE`) para cualquier ítem | `rawgrademin/max` de la celda (ver §10 por qué importa al cambiar `grademax` de una actividad) |
| Resto (default 1) | `grademin/grademax` del `grade_item` |

Cambiar `grade_minmaxtouse` en sitio fuerza regrade total (`adminlib.php:6118`, `grade_force_site_regrading()`).

## 3. `aggregate_values_and_adjust_bounds()` por método (`grade_category.php:1028`)

Entrada: `grade_values` ya normalizado 0..1 y **ordenado ascendente** (`asort` en l.763), `items`, y salida opcional `weights` (peso normalizado que se muestra al alumno; las filas suman 1 salvo créditos extra). Salida: `{grade (0..1), grademin, grademax}`; para métodos no-natural `grademin/max` son los de la categoría (`load_grade_item()`).

### 3.1 Tabla comparativa

| Método | Fórmula sobre valores normalizados `v_i` | Pesos reportados (`aggregationweight`) | Casos borde |
|---|---|---|---|
| MEAN (0, default del `switch`) | `Σ v_i / n` | `1/n` | n=0 imposible (se corta antes) |
| MEDIAN (2) | n impar: `v[⌊n/2⌋]`; n par: `(v[n/2−1]+v[n/2])/2` (0-index sobre lista ordenada) | impar: 1 al central; par: 0.5 a cada central; resto 0 | usa índice `intval(($num/2)-0.5)` |
| MIN (4) | `v[0]` (primer elemento tras `asort`) | 1 al primero, 0 al resto | |
| MAX (6) | último elemento | 1 al último, 0 al resto | |
| MODE (8) | valor más frecuente; **empate → el mayor** (`rsort`) | `1/top` a cada ítem == moda, 0 resto | floats pasados a **string** para `array_count_values`: dos notas "casi iguales" se separan/juntan según su representación textual (cuidado en réplica con `BigDecimal`/`double`) |
| WEIGHTED_MEAN (10) | `Σ coef_i·v_i / Σ coef_i` solo con `coef_i > 0` | `coef_i/Σcoef` (los de coef ≤ 0 reciben su coef, no 0: pueden ser negativos en pantalla; luego normalizados por `Σcoef`) | `Σcoef == 0` → `agg_grade = null` → total **null** |
| WEIGHTED_MEAN2 (11, "simple") | peso_i = `grademax_i − grademin_i` **del ítem** (no del override de usuario); normales: `S = Σ peso_i·v_i`, `W = Σ peso_i`; extras (`coef>0`) suman solo a `S`; `agg = S/W` | normales `peso_i/W`; extras: ver abajo | `W == 0` (solo extras) → `agg = S`; ítems con peso ≤ 0 se ignoran |
| EXTRACREDIT_MEAN (12) | normales (`coef==0`): `S0 = Σ v_i`, `n` = nº; extras: `S = S0 + Σ coef_j·v_j`; `agg = S/n` | normales `1/n`; extras: ver abajo | `n == 0` → `agg = S` |
| SUM / Natural (13) | `Σ v_i·w_i·G` / `G` (ver §3.3), donde `G` = suma de `grademax` usados | `w_i` | `G == 0` (solo extras) → `agg = Σ`, `grademax = Σ` |

> [!note] MIN/MAX
> Los pesos de MIN/MAX se inicializan con `$weights !== null`, pero `$weights[reset($itemids)] = 1` se ejecuta **sin** comprobar `null` (l.1077, l.1089): en PHP asigna igualmente sobre la variable por referencia. Efecto práctico: irrelevante, el peso 1 va al ítem elegido.

### 3.2 Crédito extra en los métodos "media"

Para 11 y 12 el peso efectivo del extra se calcula **simulando** el total antes/después y acotándolo (solo cuando `$weights !== null`, es decir para mostrar al alumno; **no cambia la nota**):

```text
old = S_antes/denominador;  new = S_despues/denominador
normOld = standardise(old, 0,1, catmin, catmax);  normNew = standardise(new, 0,1, catmin, catmax)
bOld = bounded(normOld);  bNew = bounded(normNew)
si bNew − bOld <= 0:           peso_extra = 0                      # no aportó nada (ya estaba al tope)
si no, si bNew < normNew:      peso_extra = standardise(bNew − normOld, catmin, catmax, 0, 1) / v_extra   # aporte parcial
si no:                         peso_extra = peso nominal (peso_i/W  en 11;  1/n  en 12)
```

(`grade_category.php:1188-1216` y `1262-1290`). La **nota** es `S/W` o `S/n` tal cual; después `bounded_grade()` la recorta a `catmax` (ver §4). Un extra solo puede subir la nota hasta el 100 % de la categoría.

### 3.3 Natural (SUM) — algoritmo exacto (`grade_category.php:1315-1475`)

```text
# 1) rango del usuario: solo ítems con coef2 > 0 que NO sean extra y que sobrevivieron (no vacíos/excluidos/dropped)
G = Σ usergrademax_i   ;  Gmin = Σ usergrademin_i   ;  Σw = Σ coef2_i           # i ∈ no-extra, coef2>0
extra_items = { i : coef_i > 0 }

# 2) pesos de los ítems con peso manual (weightoverride=1)
para i con weightoverride:
    si coef2_i <= 0: w_i = 0
    si no:           w_i = coef2_i / Σw ;   si i no es extra: totalOverW += w_i ; totalOverG += usergrademax_i
nonOverPoints = G − totalOverG

# 3) pesos automáticos (no override, no extra)
para i sin override:
    si nonOverPoints > 0: w_i = (usergrademax_i / nonOverPoints) * (1 − totalOverW)
    si no:                w_i = 0 ; si coef2_i>0: G −= usergrademax_i

# 4) extras automáticos: w_i = usergrademax_i / G      (G ya final)
# 5) suma
sum = Σ_{i no extra} v_i · w_i · G
para i extra:  sum += v_i · w_i · G           (con simulación de bounded para reportar peso real)
agg = (G > 0) ? sum / G : sum  (y G = sum si todo era extra)
resultado: grademin=0 (r.grademin se fuerza a 0 en aggregate_grades), grademax = G
```

Idea clave: con pesos 100 % automáticos, `w_i·G = usergrademax_i`, así que `sum = Σ nota_i` (puntos crudos). Con pesos manuales, el alumno ve un total sobre `G` pero los puntos de cada ítem se reescalan por `w_i·G`.

> [!warning] `usergrademax_i` de un hijo **categoría** es su `rawgrademax` por usuario
> Si la subcategoría es Natural y el alumno tiene un ítem vacío (con `aggregateonlygraded=1`), su `rawgrademax` baja y el padre pondera esa subcategoría con menos puntos. No es un bug: es el diseño "natural" (ver caso GC-22 en [[moodle-profundo-calificaciones-casos-dorados]]).

### 3.4 Preparación previa de pesos y máximos (`pre_regrade_final_grades`, `grade_category.php:464`)

Se ejecuta **antes** de agregar, en cada categoría de más profunda a menos profunda (`gradelib.php:1223-1236`):

1. `auto_update_weights()` (l.1605, solo Natural): recalcula `aggregationcoef2` de cada hijo directo. Excluye hijos `GRADE_TYPE_NONE/TEXT`, outcomes (si `!aggregateoutcomes`) y escalas (si `!grade_includescalesinaggregation`).
   - Con `T = Σ grademax` de no-extra con peso>0, `To` = Σ pesos manuales, `Go` = Σ grademax de ítems con override: peso automático = `(grademax/(T−Go))·(1−To)`, o 0 si `To ≥ 1`, `T−Go == 0` o `grademax == 0`.
   - Extra automático: `grademax/T`. Si la suma de overrides `> 1` se **normaliza** dividiendo cada peso manual por `Σoverrides` (`requiresnormalising`); si todos son manuales y `Σ ≠ 1` también.
2. `auto_update_max()` (l.1518, solo Natural): `grademax` del ítem-categoría = `Σ grademax` de hijos no-extra con `coef2 > 0` **tras aplicar droplow/keephigh sobre los máximos** (solo si `can_apply_limit_rules()`); `grademin=0`, `gradetype=VALUE`. Si no hay hijos: `grademax=0`. **Persistente** (UPDATE sobre `grade_items`), al contrario del `grademax` en memoria de `aggregate_grades`.

> [!note] Items "calculados" en una categoría natural
> `auto_update_max` se salta si el ítem total es calculado (`is_calculated()`), salvo congelado histórico (`gradebook_calculations_freeze_<courseid> <= 20150627`).

## 4. Acotado (`bounded_grade`, `grade_item.php:1665`)

```text
bounded(x):
    null → null
    SCALE: (int) clamp(round(x + 0.00001), grademin, grademax)       # nunca >100 % en escalas
    VALUE: grademax_efectivo = grademax
           si CFG.unlimitedgrades: ×10  (gradeoverhundredprocentmax, default 10)
           si no, si es ítem categoría/curso y category.aggregation >= 100: ×10   # herencia: ninguna constante actual ≥100 → nunca
           return (float) clamp(x, grademin, grademax_efectivo)
```

Consecuencia: en Moodle 5.0 **ningún total puede exceder su `grademax`** (salvo `unlimitedgrades`). El crédito extra solo "rellena" hasta el 100 %.

## 5. `apply_limit_rules` (drop lowest / keep highest) — `grade_category.php:1781`

Opera sobre valores **normalizados 0..1** (y en `auto_update_max` sobre máximos).

```text
extraused = método usa crédito extra (11, 12, 13)
si droplow > 0:
    asort(valores)                       # ascendente, PHP 8: estable
    dropped = 0
    mientras dropped < droplow y se pudo quitar algo:
        found = primer ítem en orden cuyo (¬extraused o coef<=0)  (los extra NUNCA se quitan)
        # desempate: entre ítems con el MISMO valor consecutivos a partir de found, elegir el de MAYOR grademax
        para siguiente en lista mientras valor == valor(found):
            si extra → saltar;  si grademax(siguiente) > grademax(found) → found = siguiente
        quitar found ; dropped++
si no, si keephigh > 0:
    arsort(valores)
    para cada (item, v): si extra → conservar siempre ; si kept < keephigh → kept++ ; si no → quitar
```

Reglas de `grade_category::update()` (l.255): `droplow` y `keephigh` son **excluyentes** (si `droplow>0` fuerza `keephigh=0`). Extra credit no cuenta contra `droplow/keephigh`.

`can_apply_limit_rules()` (l.1881): en Natural **solo** se permite si **todos** los hijos son ítems (no categorías), ninguno extra, todos con el mismo `aggregationcoef2` y el mismo `grademax` (para que el máximo de la categoría sea idéntico para todos los alumnos). Si no, `droplow/keephigh` se **ignora silenciosamente**. En métodos no-natural siempre es true.

> [!tip] Test unitario original
> `lib/grade/tests/grade_category_test.php:473-603` fija 9 escenarios de `apply_limit_rules` (empates con distinto `grademax`, extras conservados, `droplow=5` sobre 4 → vacío, bucle infinito MDL-35667). Los casos GC-14..GC-16 de [[moodle-profundo-calificaciones-casos-dorados]] los reutilizan conceptualmente.

## 6. Persistencia de "cómo se usó cada nota" (`set_usedinaggregation`, l.847)

| `aggregationstatus` | Cuándo | `aggregationweight` |
|---|---|---|
| `used` | está en `usedweights` (salida `weights` del método) | peso normalizado (`0..1`) |
| `extra` | método usa extras y `coef>0` y sobrevivió | peso efectivo calculado en §3.2/§3.3 |
| `dropped` | quitado por `apply_limit_rules` **o excluido** (`excluded`) | 0 |
| `novalue` | `aggregateonlygraded=1` y valor null | 0 |
| `unknown` | cualquier celda hija que no entró en ninguna lista | 0 |

Optimización: solo hace `UPDATE` si el estado/peso cambió (comparación a 5 decimales, `grade_floats_equal`). Importante: el status `'excluded'` solo existe en el **cálculo virtual** de `get_hiding_affected` (visibilidad), no se persiste.

## 7. Ocultos, bloqueos, excluidos y overrides en la agregación

| Concepto | Dónde se guarda | Efecto en el total **almacenado** | Efecto en la vista de alumno |
|---|---|---|---|
| `excluded` (timestamp en `grade_grades`) | por celda | La celda sale del cálculo (status `dropped`, peso 0) y los máximos de Natural se recalculan para ese usuario | igual (el padre usa `rawgrademax` del subtotal) |
| `overridden` (timestamp) | por celda | **El total NO se recalcula** (`aggregate_grades` hace `return` si `is_overridden()`); en un ítem de actividad, `update_raw_grade` sigue actualizando `rawgrade` pero no `finalgrade` | muestra el valor puesto a mano |
| `locked` | ítem y/o celda | `regrade_final_grades` y `aggregate_grades` omiten; `update_raw_grade` devuelve false | — |
| `hidden` (0/1/timestamp) | ítem y celda | **Ninguno**: los totales almacenados incluyen notas ocultas | Ver §8 |
| `needsupdate` | ítem | marca "valor obsoleto"; reportes de alumno muestran error si `needsupdate` (`user.php:672`) | |

### `set_overridden` / `set_excluded` / `set_locked` (grade_grade.php)

- `set_overridden(true)` (l.481): si no lo estaba, `overridden = time()` y `update(null, true)`; `set_overridden(false)`: `overridden = 0` y **refresca desde el módulo** (`grade_item::refresh_grades($userid)`) para reponer el `finalgrade` real.
- `set_excluded(true)` (l.516): `excluded = time()`; **no** dispara regrade por sí mismo: es responsabilidad del llamador (`grade/edit/tree/grade.php:256` y `grade/report/singleview/classes/local/ui/exclude.php:144` llaman `get_parent_category()->force_regrading()`). Lección: el modelo nuevo debe encolar el recálculo dentro del mismo caso de uso que cambia `excluded`/`overridden`/`locktime`.
- `set_locked(true)` (l.538) **falla** si `grade_item.needsupdate` (no se puede bloquear una nota no recalculada). Desbloquear con `locktime` ya pasado lo pone a 0 para que no se vuelva a bloquear. `check_locktime_all()` (l.577) bloquea en bloque las celdas con `locktime < now` al final de un regrade completo.
- `is_overridable_item()` (`grade_item.php:1187`): editable a mano si es ítem externo (`mod`), calculado, o categoría/curso con `grade_overridecat=1` (default 1). Los outcomes no. `markasoverriddenwhengraded` (default true) hace que `update_final_grade()` ponga `overridden=time()` al calificar a mano un ítem sobreescribible.

## 8. Visibilidad (hidden) — reglas

### 8.1 Estados

`hidden` en `grade_items`, `grade_categories` y `grade_grades`: `0` visible, `1` oculto siempre, `>1` timestamp "oculto hasta".

```text
grade_object.is_hidden()  = hidden == 1  o  (hidden != 0 y hidden > now)          # grade_object.php:457
grade_grade.is_hidden()   = celda.hidden activa  o  grade_item.is_hidden()        # grade_grade.php:626
grade_grade.is_hiddenuntil():  si celda o ítem == 1 → false (oculto "para siempre")
                               si cualquiera > 1   → true
grade_grade.get_hidden():  item=1 → 1 ; item=0 → celda ; ambos timestamp → el MAYOR ; celda=1 → 1
```

`grade_item::set_hidden($h, $cascade)` (l.750): con `cascade` copia a todas las celdas; **al mostrar** (`!$hidden`) hace visible también la categoría padre (MDL-21367). `grade_category::set_hidden` con cascade oculta ítem-total, hijos que `can_control_visibility()` (los módulos con `FEATURE_CONTROLS_GRADE_VISIBILITY` no) y subcategorías.

### 8.2 Qué ve el alumno (informe de usuario, `grade/report/user/classes/report/user.php:507-560`)

| Ajuste `grade_report_user_showhiddenitems` | Valor | Comportamiento |
|---|---|---|
| 0 `HIDE_HIDDEN` | no mostrar | la fila del ítem/categoría oculta **desaparece** |
| 1 `HIDE_UNTIL` (default) | mostrar solo "oculto hasta" | desaparecen los ocultos permanentes; los "hasta fecha" se ven con `-` |
| 2 `SHOW_HIDDEN` | mostrar todos | fila visible, valor `-` |

Además: con `$CFG->grade_hiddenasdate` (default 0) se muestra "Enviado el <fecha>" en lugar de `-`; la actividad no visible por disponibilidad (`!cm->uservisible` sin `availableinfo`) oculta la fila; quien tiene `moodle/grade:viewhidden` ve todo atenuado (`dimmed_text`).

### 8.3 Totales que "contienen" ocultos (`grade/report/lib.php:512 blank_hidden_total_and_adjust_bounds`)

Ajuste `report_user_showtotalsifcontainhidden` (default `0` = ocultar):

| Valor | Constante | Qué ve el alumno en el total afectado |
|---|---|---|
| 0 | `GRADE_REPORT_HIDE_TOTAL_IF_CONTAINS_HIDDEN` | `-` (nota null) y estado/peso `unknown` para que no se pueda despejar |
| 1 | `…SHOW_TOTAL_IF_CONTAINS_HIDDEN` | total **recalculado sin** las notas ocultas, con `grademin/max` ajustados y pesos ajustados |
| 2 | `…SHOW_REAL_TOTAL_IF_CONTAINS_HIDDEN` | total real almacenado (incluye ocultas) |

El recálculo "virtual" es `grade_grade::get_hiding_affected($grade_grades, $grade_items)` (`grade_grade.php:806`):

```text
para cada celda del usuario (omitir excluidas):
    si hidden:      altered[item]=null; status[item]='dropped'; peso[item]=0 ; hiddenfound=true
    sino si no overridden y tiene dependencias: todo += item
aplanar dependencias (flatten_dependencies_array, tolera ciclos) y ordenar todo por profundidad (hojas primero)
repetir hasta que no haya progreso:
    para item en todo:
        si depende de 'unknown' → unknown[item] = finalgrade almacenado           # no se puede recalcular (calculados, bloqueados, módulos)
        si no depende de nada alterado y no es categoría SUM → terminar
        si es categoría (no calculada, no bloqueada):
            values = hijos directos con su 'altered' (null → quitar) o finalgrade
            quitar excluded (status 'excluded'); normalizar con min/max alterados
            aggregateonlygraded: null → quitar (status 'novalue'); si no: null → 0
            apply_limit_rules; (dropped extra → status)
            r = aggregate_values_and_adjust_bounds(values, items, &usedweights)
            altered[item] = bounded(standardise(r.grade, 0,1, r.grademin, r.grademax))
            alteredgrademin/max[item] = r.grademin/max ; (se muta el grade_item en memoria)
        # los ítems calculados (fórmula) o de módulo que dependen de ocultos → 'unknown'
```

> [!warning] Dos implicaciones de diseño
> - Una **categoría Natural** se reprocesa siempre que su hijo esté "alterado" **o** aunque no (`$issumaggregate`), para recalcular `grademax` sin los ítems vacíos/dropped.
> - Los ítems **calculados** que referencian un oculto nunca se reconstruyen: caen en `unknown` y con `showtotals=0` se ocultan, con `=1` se muestran con su valor almacenado (que incluye el oculto) — comportamiento con fuga potencial documentado en el código como "REALLY BIG HACK".

## 9. Display: formatos, decimales, letras (`lib/gradelib.php:791-1013`)

```text
grade_format_gradevalue(value, item, localized, displaytype=null, decimals=null):
    gradetype NONE/TEXT → ''       ;  value null → '-'
    displaytype = param ?? item.get_displaytype()      # item.display; si 0(DEFAULT) → grade_get_setting(curso,'displaytype', CFG.grade_displaytype=REAL)
    decimals    = param ?? item.get_decimals()         # item.decimals (null) → setting curso 'decimalpoints' → CFG.grade_decimalpoints=2
    REAL        → scale: bounded→ scale_items[value−1] ; value: format_float(value, decimals) (number_format, separador local)
    PERCENTAGE  → min==max → '' ; pct = (bounded(value) − min)·100/(max − min) → "xx.xx %"
    LETTER      → pct0100 = standardise(value, min, max, 0, 100) clamp 0..100
                  primera letra (orden DESC de límite) con pct0100 >= boundary ; si ninguna → '-'
    combos (REAL_PERCENTAGE 12, REAL_LETTER 13, PERCENTAGE_REAL 21, PERCENTAGE_LETTER 23, LETTER_REAL 31, LETTER_PERCENTAGE 32) = "A (B)"
```

`grade_get_letters($context)` (l.975): busca `grade_letters` en el contexto dado y luego **sube por `get_parent_context_ids()`**; la **primera** capa que tenga filas gana (no se mezclan capas). Si no hay ninguna → tabla fija: `93 A, 90 A-, 87 B+, 83 B, 80 B-, 77 C+, 73 C, 70 C-, 67 D+, 60 D, 0 F`. El `lowerboundary` es un % (0..100) con 5 decimales; se comparan con `>=` y se cachea por `context->id` (`cache 'grade_letters'`).

> [!note] Dos niveles de decimales
> Almacenamiento: `NUMBER(10,5)` y `grade_floatval()` redondea a 5 decimales (`gradelib.php:1648`); **display** usa `decimals` (0–5). Las comparaciones de cambio (`grade_floats_different`) son a 5 decimales: no persistir/eventar por diferencias menores.

## 10. Escalas, outcomes y ámbitos mixtos

- Escala = `gradetype=2`; `grade_item::load_scale()` (l.1043) **fuerza** `grademin=1`, `grademax=nº de elementos` (los valores son índices 1..N; el "0" = sin nota). El alumno ve `scale_items[valor−1]`.
- `bounded_grade` en escalas redondea a entero (`round(x+0.00001)`); un total tipo escala de una media de escalas produce un índice entero.
- `grade_includescalesinaggregation=1` (default): las escalas **participan** en la agregación (`depends_on` incluye `GRADE_TYPE_SCALE`). En Natural una escala cuenta `grademax = N` puntos; en medias se normaliza con min=1 (en SUM con min=0, ver §2).
- Si 0: las escalas no se agregan y `auto_update_weights` ignora sus coeficientes.
- **Outcomes** (`outcomeid`): se agregan solo si `aggregateoutcomes=1` en la categoría (`depends_on`: `gi.outcomeid IS NULL` cuando `enableoutcomes` y no `aggregateoutcomes`). Un ítem outcome no usa `rawgrade` (`is_raw_used()` falso) y su `regrade_final_grades()` es no-op (valores "ya finales").
- **Cambiar `grademax` de una actividad**: la celda conserva `rawgrademax` anterior; en un regrade completo `adjust_raw_grade` **reescala** `raw` del rango viejo al nuevo, salvo que el módulo defina `<mod>_rescale_activity_grades` (solo `assign`, `mod/assign/lib.php:1313`): entonces el módulo reescala sus propias notas y el libro no lo hace. `grade_item::rescale_grades_keep_percentage()` (l.980) es el reescalado explícito "mantener porcentaje" (`raw' = (raw − oldmin)·(newrange/oldrange) + newmin`; se niega si `newrange <= 1` por pérdida de precisión).

## Lecciones para la nueva plataforma

- **Implementa la agregación como puro `strategy` sin I/O**: `AggregationResult aggregate(List<Input>, CategoryConfig)` con `Input{itemId, value?, min, max, weight, weightOverride, extra, excluded}` → `{grade01, min, max, weights, statuses}`. Los tests de [[moodle-profundo-calificaciones-casos-dorados]] se convierten en tests parametrizados JUnit sin base de datos.
- **Persiste el rango por celda** (`raw_grade_min/max` o `weight_basis`) en el total de la categoría: sin él, los totales naturales con vacíos no son componibles en niveles superiores.
- **Normaliza siempre a [0,1] antes de límites/medias** y trata `smax==smin` como 100 % (o rechaza explícitamente; decidir y testear).
- **Usa `BigDecimal` (`NUMERIC(12,5)`)** con redondeo `HALF_UP` a 5 decimales y compara con tolerancia `1e-5`; evita convertir doubles a texto (la moda de Moodle depende de la representación textual).
- **Separa "nota almacenada" y "nota visible"**: Moodle guarda el total real y calcula una vista virtual para alumnos (`get_hiding_affected`). Mejor: calcular en el servicio de lectura con la misma estrategia pero filtrando `hidden=true` (misma función pura, otra entrada), sin hacks `unknown`; y no permitir calculadas sobre ocultos o marcar el resultado `non_derivable`.
- **Registra siempre `aggregation_status` + `aggregation_weight` por celda** (`used/extra/dropped/novalue/excluded`): es el contrato de transparencia al alumno ("contribución a la nota").
- **Decide explícitamente** las diferencias: ¿`droplow` en Natural solo con ítems homogéneos (como Moodle) o permitir con puntos variables? Recomendado: copiar la restricción y validarla en la API (422) en vez de ignorarla en silencio.
- **Máximo de total = `grademax`** (sin overflow) con flag de sitio opcional para sobre-100 %; modelar crédito extra como puntos adicionales acotados.
- **Letras como tabla ordenada por `lower_boundary`** con resolución curso → categoría → sitio y cache; mostrar nota con `display_type`, `decimals` y `grademin/max` del ítem **y** del rango de usuario para totales naturales.

## Rutas clave en el código

Base: `/tmp/.../scratchpad/src/moodle/` (Moodle 5.0.11).

| Tema | Archivo:línea |
|---|---|
| Orquestación por categoría | `lib/grade/grade_category.php:488` `generate_grades`; `:605` `aggregate_grades` |
| Persistir estados/pesos | `lib/grade/grade_category.php:847` `set_usedinaggregation` |
| Métodos: MEDIAN `:1041`, MIN `:1067`, MAX `:1080`, MODE `:1093`, WEIGHTED_MEAN `:1126`, SWM `:1155`, EXTRA_MEAN `:1244`, SUM `:1315`, MEAN `:1477` | `lib/grade/grade_category.php:1028` |
| Natural: máximo y pesos | `lib/grade/grade_category.php:1518` `auto_update_max`; `:1605` `auto_update_weights` |
| Drop/keep | `lib/grade/grade_category.php:1781` `apply_limit_rules`; `:1881` `can_apply_limit_rules` |
| Uso de extra / coef | `lib/grade/grade_category.php:1951`, `:1973`; defaults `:2723` |
| `standardise_score` | `lib/grade/grade_grade.php:726` |
| min/max por celda | `lib/grade/grade_grade.php:405` |
| `set_overridden/excluded/locked` | `lib/grade/grade_grade.php:481`, `:516`, `:538` |
| hidden | `lib/grade/grade_object.php:457`; `lib/grade/grade_grade.php:626-689`; `lib/grade/grade_item.php:750` |
| Vista alumno con ocultos | `lib/grade/grade_grade.php:806` `get_hiding_affected`; `grade/report/lib.php:512` |
| Informe de usuario | `grade/report/user/classes/report/user.php:507-560, 672-710` |
| `bounded_grade` / `adjust_raw_grade` | `lib/grade/grade_item.php:1665`, `:906` |
| Reescalado | `lib/grade/grade_item.php:980`; `mod/assign/lib.php:1313` |
| Display | `lib/gradelib.php:791-931`, `:975` letras; `lib/grade/grade_item.php:2505` (`get_displaytype`), `:2523` |
| Constantes | `lib/grade/constants.php` (agregaciones, display, `HIDE_TOTAL…`) |
| Defaults de sitio | `admin/settings/grades.php:45,126,134,147-153,162-165` |
| Tests originales | `lib/grade/tests/grade_category_test.php:253-603` |
