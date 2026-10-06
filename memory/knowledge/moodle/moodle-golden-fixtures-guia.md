---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, fixtures, casos-dorados, testing, calificaciones, permisos, restricciones, finalizacion]
---

# Moodle 5.0.11 — Fixtures dorados neutrales y ejecutables (guía)

Convierte los casos dorados verificados contra la instancia real ([[moodle-validacion-calificaciones-casos-dorados]], [[moodle-validacion-permisos-restricciones-finalizacion]], [[moodle-profundo-calificaciones-casos-dorados]]) en **ficheros JSON versionados, con JSON Schema**, que cualquier stack (Spring Boot/JUnit 5, Next.js/Vitest, Python…) puede cargar como tests de contrato. Instancia y método: [[moodle-laboratorio-ejecucion-real]]. Dominios: [[moodle-libro-calificaciones]], [[moodle-contextos-roles-capabilities]], [[moodle-profundo-availability-motor-restricciones]].

> [!summary] Resumen
> - **168 casos** en 3 ficheros: **107 gradebook** (103 ejecutados + 4 no ejecutados), **22 permisos**, **39 restricciones/finalización**; **272 comprobaciones explícitas** adicionales (consultas, observaciones por paso, formateos) además de los totales/pesos/estados de los 47 casos de agregación.
> - Respaldo observado: **437 filas** de resultado real (317 del script de calificaciones + 120 del de permisos/restricciones); **ninguna fila queda sin usar** (el generador lo comprueba). Ningún valor esperado se calculó a mano: se toman de `RESULTS_JSON`.
> - **25 divergencias recomendadas** (casos con `divergencia_moodle`): 12 en gradebook, 3 en permisos, 10 en restricciones/finalización. El `esperado` del fixture sigue siendo el comportamiento **real de Moodle**; `esperado_recomendado` indica qué exigir en la plataforma nueva.
> - Todo reproducible: `python3 -I memory/attachments/moodle-lab/golden/generate.py` (determinista, verificado por hash) y `python3 -I …/golden/validate.py` (esquema + ids únicos + referencias).

## 1. Archivos

Base: `memory/attachments/moodle-lab/golden/`

| Archivo | Contenido |
|---|---|
| `gradebook.json`, `permissions.json`, `availability-completion.json` | fixtures (generados) |
| `schema/*.schema.json` | JSON Schema 2020-12 de cada fichero (generados) |
| `validate.py` | validador (usa `jsonschema` si está; si no, uno mínimo incorporado `--mini`) |
| `generate.py` + `generator/{common,gen_gradebook,gen_permissions,gen_availability,schemas}.py` | generadores (Python 3 estándar, sin dependencias) |
| `source/` | resultados reales: `grades_results.json`, `perm_results.json`, `grades_u02_isolated.json` (re-ejecución aislada), logs de ejecución y `generacion.json` (informe) |

## 2. Formato

Todos los ficheros: `{esquema_version, dominio, instancia, generado_desde, convenciones[], casos[]}` (+ `mundos` en permisos, `escenarios` en restricciones, `tolerancia_numerica` en gradebook).

### 2.1 Campos comunes de cada caso

| Campo | Significado |
|---|---|
| `id` | único en el fichero **y** entre ficheros (casos y comprobaciones comparten espacio de ids) |
| `fuente` | id(s) del caso original en las notas/scripts (`GC-14b`, `TC-01a,TC-01b…`) |
| `tipo` / `grupo` | clase del caso (ver §2.2–2.4) |
| `ejecutado` | `false` ⇒ valor derivado de código, **no verificado** (`confianza=baja`, `verificacion.estado=no_ejecutado`) |
| `verificacion.estado` | `observado_coincide` (el valor observado = esperado original) · `corregido_tras_observar` (el original difería; el fixture lleva lo **observado**) · `no_ejecutado` |
| `confianza` | `alta` observado y coincide con confianza original A · `media` original B, corregido o dependiente de implementación · `baja` no ejecutado |
| `confianza_original` | `A`/`B` de la nota profunda (solo GC) |
| `divergencia_moodle` | `null` o `{recomendacion: NO_COPIAR\|DECIDIR, severidad, comportamiento_moodle, comportamiento_recomendado, justificacion, esperado_recomendado?, comprobaciones_afectadas?}` |
| `notas`, `evidencia` | observaciones; filas observadas que respaldan el caso |
| `entrada`, `esperado` (+ `pasos`, `consultas`) | según dominio |

### 2.2 `gradebook.json` (tipos: `agregacion` 47, `raw_a_final` 9, `formula` 13, `visualizacion` 9, `visibilidad` 7, `api_publicacion` 14, `recalculo` 8)

```json
{ "id": "GC-06", "fuente": "GC-06", "tipo": "agregacion", "confianza": "alta", "divergencia_moodle": null,
  "entrada": { "arbol": { "tipo": "categoria", "clave": "_curso", "agregacion": "WEIGHTED_MEAN",
      "solo_calificados": true, "descartar_menores": 0, "conservar_mayores": 0, "min": 0, "max": 100,
      "hijos": [ { "tipo": "item", "clave": "A", "tipo_nota": "valor", "min": 0, "max": 10, "nota": 8,
                   "peso": 3, "peso_natural": null, "sobrescribe_peso": false, "excluida": false, "oculto": false } ] },
      "opciones_sitio": { } },
  "esperado": { "total": { "nota": 78, "rango_max_usuario": null, "max_item": null },
                "pesos": { "A": 0.6, "B": 0.4, "C": 0 }, "estados": { } } }
```

- **Árbol** recursivo `categoria|item`; `agregacion` ∈ MEAN, MEDIAN, MIN, MAX, MODE, WEIGHTED_MEAN, SIMPLE_WEIGHTED_MEAN, MEAN_WITH_EXTRA_CREDIT, NATURAL. `nota:null` = sin nota; `min/max:null` en NATURAL = derivado. `peso`/`peso_natural`/`sobrescribe_peso` = `aggregationcoef`/`aggregationcoef2`/`weightoverride`.
- **Esperado de agregación**: `total.nota`, `total.rango_max_usuario` (rawgrademax de la celda), `total.max_item`, `pesos` efectivos, `estados` (`used/extra/dropped/novalue/unknown`), `notas_intermedias`, `pesos_persistidos_tras_normalizar`. Tolerancia 1e-5.
- **Casos por pasos** (`raw_a_final`, `api_publicacion`, `recalculo`): `pasos[]` (acciones neutrales: `publicar_nota_actividad`, `cambiar_item`, `recalcular_curso`, `regrade_incremental`…) y `esperado.comprobaciones[]` con `despues_de` = n.º de pasos ya ejecutados al observar. Los retornos de la API se dan como `{resultado: OK|FALLO_ACTUALIZACION|ITEM_MULTIPLE|ITEM_BLOQUEADO, codigo_moodle}`.
- `formula`: `entrada.items[]` (+`formula{item,max,expresion}`), `esperado.nota_formula` (o ciclo/validez). `visualizacion`: `esperado.formateos[]` `{valor, formato, decimales?, salida}`. `visibilidad`: totales por modo (0/1/2) y combinaciones `hidden`.
- Marcas de tiempo del laboratorio normalizadas (símbolos `T1<T2`, `igual_al_previo`).

### 2.3 `permissions.json` (22 casos / 51 consultas)

`mundos.W1` = árbol de contextos (sistema > catA/catB > cursos > módulos), roles (con implícitos `user`/`guest`), `permisos_base` (role_capabilities del sistema **leídos de la BD**), usuarios (incl. `administrador_sitio`, `anonimo`), asignaciones y matrículas. Cada caso: `entrada.mundo` + `entrada.delta` (`permisos_extra` = overrides con ALLOW/PREVENT/PROHIBIT, `asignaciones_extra`, `matriculas_cambios`, `bloqueos_contexto`, `usuarios_cambios`) y `consultas[]` `{id, tipo, usuario, capability, contexto, [doanything], [cambio_rol], [sesion_de], [delta], esperado}`. Tipos: `has_capability`, `is_enrolled`, `usuarios_matriculados_con_capability`, `asignacion_rol_existe`, `cursos_accesibles`.

### 2.4 `availability-completion.json` (24 `restriccion` + 15 `finalizacion`; 129 comprobaciones)

`escenarios.AV-BASE` (grupos, agrupamiento, 3 alumnos, 1 docente con bypass). Caso: `entrada.actividades[]` (cada una con `finalizacion{modo,reglas}` y `restriccion` = **árbol de condiciones**), `pasos[]` (`fijar_reloj`, `fijar_estado_finalizacion`, `ver_actividad`, `publicar_nota`, `override_finalizacion`, `cambio_rol`, `borrar_actividad`…) y `esperado.comprobaciones[]` `{id, medida, usuario, actividad, despues_de, valor}`.

- Nodo `{op: AND|OR|NAND|NOR, hijos, mostrar}`: `mostrar` booleano (OR/NAND) o lista por hijo (AND/NOR; `false` ⇒ oculta la actividad si ese hijo falla). Hojas: `fecha` (`>=` inclusivo, `<` exclusivo), `grupo`, `finalizacion` (estado requerido o `PREVIA`), `nota` (min inclusivo, **max exclusivo**), `perfil`.
- Medidas: `estado_acceso` (`AVAILABLE|LOCKED_VISIBLE|HIDDEN`), `disponible` (condiciones sin bypass), `motivo` (hojas mencionadas, no texto localizado), `estado_finalizacion` (`INCOMPLETE|COMPLETE|COMPLETE_PASS|COMPLETE_FAIL`), etc.

## 3. Cómo se generó

1. Los scripts PHP se ejecutaron en la instancia real (Moodle 5.0.11, PostgreSQL) el 2026-10-06 con `php -d max_input_vars=6000`; salidas en `golden/source/`. En esta ejecución: calificaciones **316/317 OK** (la fila `U-02` falló por una medición global, ver §6) y permisos/restricciones **119/120 OK** (`TC-10d`, expected original erróneo).
2. `generate.py` describe la **entrada** neutral de cada caso (traducida del `spec` del script PHP; verificado con un evaluador de usar y tirar para MEAN/SWM/NATURAL) y enlaza cada comprobación con la **fila observada** (`G.O(id, comprobación)` / `P.O(id)`). Si falta una fila o no está `OK` sin override explícito, el generador falla.
3. Normalizaciones: marcas de tiempo → símbolos; strings compuestos (`"true; false; true"`) → consultas tipadas; textos localizados → hojas mencionadas; `U-02` se toma de la re-ejecución en aislamiento (`grades_u02_isolated.json`); `TC-10d` usa el valor **observado** (`false`).
4. `validate.py` comprueba esquema, **unicidad de ids** (global), `despues_de ≤ nº pasos`, referencias de mundo/contextos/usuarios/actividades y coherencia `ejecutado`/`confianza`. Se comprobó que detecta ids duplicados, enums inválidos, mundos inexistentes y `despues_de` fuera de rango.

## 4. Casos por dominio

| Dominio | Casos | De ellos ejecutados | Comprobaciones explícitas | Divergencias | Corregidos tras observar |
|---|---|---|---|---|---|
| gradebook | 107 (47 agregación, 9 raw→final, 13 fórmula, 9 display, 7 visibilidad, 14 API, 8 recálculo) | 103 | 92 | 12 | 6 (GC-14b default, GC-15a/b, F-09, F-10, V-05) |
| permissions | 22 (G01–G15 + G16x–G22x) | 22 | 51 | 3 | 0 |
| availability-completion | 39 (TC-01…TC-15 + X1–X5) | 39 | 129 | 10 | 5 (TC-08, TC-09bc, TC-10d, TC-15-5, TC-15-5b) |
| **Total** | **168** | **164** | **272** | **25** | **11** |

No ejecutados (4, `ejecutado:false`, `confianza:baja`): `U-14`, `V-06`, `G-07` (instrumentación del orden de pasadas) y `G-09` (cambia un ajuste global del sitio: prohibido en el laboratorio compartido). Su `esperado` es lo derivado de código en la nota original y **no debe usarse como oráculo**.

## 5. Divergencias recomendadas respecto a Moodle

> [!warning] Política
> El `esperado` de estos casos es lo que Moodle **hace**. La plataforma nueva debe elegir: modo `moodle` (compatibilidad, p. ej. migración) o modo `recommended` (aplicar `esperado_recomendado`). Cada divergencia queda justificada aquí y en el propio JSON.

| Caso(s) | Moodle hace | Recomendación | Sev. |
|---|---|---|---|
| **F-08** (y G-03) | Acepta guardar fórmulas cíclicas; el ciclo solo emerge al recalcular y deja ambos ítems `needsupdate=1` para siempre | Detectar ciclos **al guardar** (grafo) y rechazar con 422 | alta |
| **TC-X2** | Permite ciclo A↔B de condiciones de finalización; ambas quedan inaccesibles para alumnos | Validar y rechazar con 422 al guardar | alta |
| **TC-07a / TC-X4 / TC-X5 / TC-10e** | Referencias colgantes (actividad/ítem/grupo/campo borrado) evaluadas de forma **inconsistente**: completion ⇒ `false` aun bajo NOT; nota/grupo/campo ⇒ `false` normal pero **`true` bajo NOT** (acceso por accidente) | Integridad referencial: cascada/invalidar al borrar; evaluador uniforme sin inversión por NOT | alta |
| **G15** | `has_capability` devuelve `true` con matrícula **suspendida** (el corte lo hace `is_enrolled` por página) | Un único punto de autorización que incluya el estado de matrícula | alta |
| GC-14b (default) | `keephigh` forzado a 0 en cada cálculo: se acepta el ajuste y se ignora en silencio (observado 70 en vez de 90) | Aplicarlo o rechazarlo (422); nunca ignorarlo. Algoritmo de referencia: GC-14b-noforce (90) | media |
| GC-21b | La normalización **reescribe en BD** los pesos introducidos (.8/.6 → .57143/.42857) | Conservar la entrada; pesos efectivos como campo derivado | media |
| F-09 / F-10 | `validate_formula` devuelve `true` o un **string** ("Invalid formula"), nunca `false`; mismo mensaje para autorreferencia e inexistente | `{valida, errores[{codigo,variable}]}` | media |
| V-05 | `set_hidden(0)` de un hijo no destapa el total de su categoría (rama MDL-21367 inoperante) | Regla explícita "mostrar hijo ⇒ mostrar ancestros" | media |
| G-02 | Regrade incremental con el curso sucio devuelve un error y **no actualiza** el total | Degradar al recálculo completo o fallar de forma explícita | media |
| G21x | Override ALLOW del rol implícito `user` en un curso concede la capability a **no matriculados** | Capabilities de curso exigen matrícula activa o rol explícito | media |
| G22x | El motor de capabilities ignora `user.suspended` (lo corta autenticación) | Decidir: motor puro + test de que una cuenta suspendida no obtiene sesión/token | media |
| TC-13-d | Ítem de nota **oculto** + "requerir aprobado" + nota 40 ⇒ `INCOMPLETE` (no `FAIL`) | La finalización no depende de la visibilidad de la nota | media |
| TC-15-5 / TC-15-5b | Fecha de cumplimiento del criterio COURSE: cron ⇒ fecha del prerrequisito; `review()` ⇒ ahora | Un único camino/valor (fecha del prerrequisito) | media |
| GC-15a / GC-15b | Empate de valor en droplow ⇒ el descartado queda `unknown` (`array_diff` por valor) | `dropped` por identidad de ítem | baja |
| GC-26a | Nota excluida se reporta `dropped` | Estado `excluded` propio | baja |
| U-12 | Esquema permite ítems duplicados por (módulo, instancia, itemnumber); la API devuelve MULTIPLE | `UNIQUE` en BD | baja |
| G-04 | `set_locked` con ítem sucio solo programa el bloqueo (`locktime`) hasta el fin del regrade | Bloqueo atómico/transaccional | baja |
| TC-10c / TC-10d | `contains` de perfil **sensible a mayúsculas** (PHP y SQL en PostgreSQL; en MySQL `_ci` sería insensible: depende del motor) | Decidir regla explícita (propuesta: insensible a mayúsculas/acentos) con un solo evaluador | baja |

No son divergencias (se **copian**): precedencia por cercanía y por rol (G18x–G20x), PROHIBIT dominante, switch role por rama, siteadmin y `doanything`, bloqueo de contexto, max **exclusivo** de la condición de nota, `date <` exclusivo, bypass `accessallgroups` bajo NOT (TC-04), override COMPLETE congelado / INCOMPLETE recalculable (TC-14), curso completado monótono con evento único (TC-15), normalización con rango por usuario en NATURAL (GC-19/22/26), extra recortado (GC-11), `null→0` en fórmulas salvo todo `null` (F-01).

## 6. Discrepancias entre notas y scripts encontradas

1. **`U-02` no es determinista en una instancia compartida**: el script mide `COUNT(*)` global de `grade_grades_history` antes/después; con la instancia compartida dio 4 filas nuevas (DIFF) en la ejecución completa y 0 en dos re-ejecuciones aisladas (`'^U-02'`); la causa más probable son escrituras concurrentes de otros procesos (no se instrumentó para confirmarlo). La nota afirma todo OK; el fixture usa 0 y lo deja anotado. Corregir el script para filtrar por `itemid` del ítem propio.
2. **`GC-21b`**: la nota dice «23.35714 … coinciden exactamente»; Moodle devuelve **23.35715** (usa los pesos ya redondeados a 5 decimales). Pasa por tolerancia (`|Δ|=1e-5 ≤ TOL+1e-9`) justo en el borde; el fixture guarda 23.35715. Cualquier implementación con pesos exactos (23.357143) pasa con 1e-5.
3. **Recuentos**: el resumen de la nota de calificaciones dice «102 subcasos (…10 F…)»; sus propias filas marcadas suman **103 ejecutados** (97 ✅ + 6 ❌; F=11) + 4 ⏭ = 107. El script produce 107 ids de resultado (47 GC porque `GC-03` y `GC-14b` se desdoblan). No afecta a los valores.
4. **Los scripts no tienen la misma interfaz**: `validacion-permisos-restricciones.php` lee `MOODLE_DIR`/`RESULTS_JSON` del entorno; `validacion-calificaciones.php` solo acepta argumentos posicionales `[MOODLE_DIR] [filtro] [fichero_salida]` (usar ruta **absoluta** de salida) e ignora las variables de entorno.
5. **`U-07` depende de datos ajenos**: lee el usuario `load1` (creado por las pruebas de carga); si otro agente lo borra, el caso lanza excepción.
6. **`TC-10d`** queda `DIFF` en el script a propósito (conserva el esperado original erróneo «LIKE insensible»); la nota lo documenta como 119/120. El fixture usa el valor observado.
7. **Textos dependientes de la hora** (`Available from 7 October 2026, 2:34 AM`): no congelar cadenas; los fixtures guardan solo qué hojas menciona el motivo.
8. **`G04`** consulta `mod/forum:replypost` sobre un **quiz**: el `true` observado se explica por el ALLOW del rol en el sistema heredado hasta el módulo (la capability no se vincula al tipo de módulo en la consulta). Es un test válido de herencia/hermanos, pero sin sentido de negocio; en la plataforma nueva (capabilities por tipo de recurso) el caso debe consultar una capability del quiz.
9. La **plantilla JSON** de [[moodle-profundo-calificaciones-casos-dorados]] (`category/items/expected`) queda **superada** por este esquema (árbol anidado, `fuente`, `confianza`, `divergencia_moodle`, pasos/comprobaciones); hay correspondencia directa: `category`→`entrada.arbol`, `items[].weight`→`peso`, `expected.status`→`estados`.
10. Los 4 «matices» de la nota de permisos (TC-08, TC-09, TC-10, TC-15-5) no son DIFF en el script excepto TC-10d: el script ya lleva el esperado corregido para los otros tres.

## 7. Esqueleto JUnit 5 parametrizado (Spring Boot)

Copiar `golden/*.json` a `src/test/resources/golden/` con una tarea Gradle/Maven (`syncGolden`) o subir la carpeta como submódulo; **no editar a mano** (regenerar).

```java
public final class Golden {
    private static final ObjectMapper M = new ObjectMapper();
    /** moodle = compatibilidad exacta; recommended = aplica esperado_recomendado en casos con divergencia. */
    public static boolean recommended() { return "recommended".equals(System.getProperty("golden.mode", "moodle")); }

    public static JsonNode load(String name) {
        try (var in = Golden.class.getResourceAsStream("/golden/" + name + ".json")) { return M.readTree(in); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }
    /** Casos ejecutados (los no ejecutados no son oraculo) de un tipo. */
    public static Stream<JsonNode> cases(String file, String tipo) {
        return StreamSupport.stream(load(file).get("casos").spliterator(), false)
            .filter(c -> c.get("ejecutado").asBoolean() && c.get("tipo").asText().equals(tipo));
    }
    /** Sobrescribe campos del esperado con esperado_recomendado cuando el modo es recommended. */
    public static JsonNode expected(JsonNode c) {
        var exp = c.get("esperado");
        var div = c.get("divergencia_moodle");
        if (!recommended() || div.isNull() || !div.has("esperado_recomendado")) return exp;
        var rec = div.get("esperado_recomendado");
        return rec.isObject() ? merge((ObjectNode) exp.deepCopy(), rec) : exp;   // merge profundo trivial
    }
}

class GradebookAggregationGoldenTest {
    @Autowired GradeAggregationService service;               // o new ...() si es logica pura

    static Stream<Arguments> cases() {
        return Golden.cases("gradebook", "agregacion").map(c -> Arguments.of(c.get("id").asText(), c));
    }

    @ParameterizedTest(name = "{0}") @MethodSource("cases")
    void aggregates(String id, JsonNode c) {
        var tree = GradeTreeJson.toDomain(c.get("entrada").get("arbol"));
        var r = service.aggregate(tree, SiteOptions.from(c.get("entrada").path("opciones_sitio")));
        var exp = Golden.expected(c);
        assertClose(r.total().grade(), exp.at("/total/nota"));
        exp.path("pesos").fields().forEachRemaining(e -> assertClose(r.weight(e.getKey()), e.getValue()));
        exp.path("estados").fields().forEachRemaining(e -> assertEquals(e.getValue().asText(), r.status(e.getKey()).name().toLowerCase()));
    }
    static void assertClose(Double actual, JsonNode expected) {                // tolerancia del fichero: 1e-5
        if (expected.isNull() || expected.isMissingNode()) { if (expected.isNull()) assertNull(actual); return; }
        assertNotNull(actual); assertEquals(expected.asDouble(), actual, 1e-5);
    }
}

class PermissionsGoldenTest {
    static Stream<Arguments> queries() {
        var doc = Golden.load("permissions");
        return StreamSupport.stream(doc.get("casos").spliterator(), false)
            .flatMap(c -> StreamSupport.stream(c.get("consultas").spliterator(), false).map(q -> Arguments.of(q.get("id").asText(), doc.at("/mundos/" + c.at("/entrada/mundo").asText()), c, q)));
    }
    @ParameterizedTest(name = "{0}") @MethodSource("queries")
    void authorizes(String id, JsonNode world, JsonNode c, JsonNode q) {
        var model = AccessWorld.build(world, c.at("/entrada/delta"), q.path("delta"));      // contextos+roles+overrides+matriculas
        var expected = q.get("esperado");                                                    // honrar esperado_recomendado en modo recommended
        switch (q.get("tipo").asText()) {
            case "has_capability" -> assertEquals(expected.asBoolean(),
                authz.has(model, q.get("usuario").asText(), q.get("capability").asText(), q.get("contexto").asText(), q.path("doanything").asBoolean(true)));
            case "is_enrolled" -> assertEquals(expected.asBoolean(), model.isEnrolled(q.get("usuario").asText(), q.get("curso").asText(), q.get("solo_activas").asBoolean()));
            default -> { /* usuarios_matriculados_con_capability, asignacion_rol_existe, cursos_accesibles */ }
        }
    }
}

class AvailabilityGoldenTest {          // los pasos se ejecutan en orden y se observa tras `despues_de` pasos
    static Stream<Arguments> observations() { /* por cada caso: (caso, comprobacion) */ }
    @ParameterizedTest(name = "{0}") @MethodSource("observations")
    void evaluates(String id, JsonNode caso, JsonNode comp) {
        var sim = AvailabilitySimulator.from(caso.at("/entrada"));      // actividades + arbol de condiciones + escenario
        caso.get("pasos").stream().limit(comp.get("despues_de").asInt()).forEach(sim::apply);
        assertEquals(comp.get("valor"), sim.measure(comp));             // estado_acceso / disponible / estado_finalizacion …
    }
}
```

## 8. Esqueleto Vitest (frontend)

El frontend consume sobre todo **formato de notas** (casos `visualizacion`) y el **estado de acceso** a actividades; sus tests no necesitan backend.

```ts
// web/src/lib/__golden__/grades.golden.test.ts   (tsconfig: "resolveJsonModule": true)
import { describe, it, expect } from 'vitest';
import gradebook from '../../../golden/gradebook.json';           // copiado por `npm run golden:sync`
import { formatGradeValue } from '@/lib/grades/format';

type Fmt = { id: string; valor: number | null; formato: string; decimales?: number; salida: string };
const casos = (gradebook.casos as any[]).filter(c => c.ejecutado && c.tipo === 'visualizacion' && c.esperado.formateos);

describe.each(casos.map(c => [c.id, c] as const))('golden %s', (_id, c) => {
  it.each(c.esperado.formateos as Fmt[])('$id: $formato($valor) => "$salida"', f => {
    const out = formatGradeValue(f.valor, c.entrada.item, f.formato, { decimals: f.decimales, letters: c.entrada.letras });
    expect(out).toBe(f.salida);                                      // "-" para null, "" para texto/ninguna/min==max
  });
});

// availability.golden.test.ts: mapea estado_acceso => componente (AVAILABLE: enlace; LOCKED_VISIBLE: candado + motivo; HIDDEN: no se lista)
import avail from '../../../golden/availability-completion.json';
it.each((avail.casos as any[]).flatMap(c => c.esperado.comprobaciones.filter((k: any) => k.medida === 'estado_acceso')))(
  '$id => $valor', k => expect(accessBadge(k.valor).kind).toBe({ AVAILABLE: 'link', LOCKED_VISIBLE: 'locked', HIDDEN: 'none' }[k.valor as string]));
```

## 9. Estrategia de adopción por fases

| Fase | Alcance | Criterio de salida |
|---|---|---|
| 0. Congelar | Carpeta `golden/` en el repo de la app (monorepo o submódulo); job CI `python3 -I golden/validate.py`; script de sincronización a `src/test/resources/golden` y `web/golden`; el JSON no se edita a mano (se regenera) | CI verde; hash de los JSON registrado |
| 1. Núcleo puro | `agregacion` (GC), `visualizacion` (D) y `formula` F-01..F-07 como **unit tests sin Spring** (modo `moodle`); Vitest para formato | 100 % de GC/D/F-01..07 salvo los marcados `divergencia` (esos en modo `moodle`) |
| 2. Permisos | Motor `has(user, capability, context)` (G01–G14, G16x–G20x) + modelo de matrícula (G15) | 22/22 en modo `moodle`; G15/G21x/G22x con `recommended` decidido |
| 3. Restricciones/finalización | Evaluador puro de árbol (TC-01…TC-11, X) y luego estados de finalización + criterios de curso (TC-12…TC-15) con jobs | 39/39 en modo `moodle`; ciclos y referencias colgantes ya **validadas al guardar** (modo `recommended`) |
| 4. Orquestación | `raw_a_final`, `api_publicacion`, `recalculo`, `visibilidad` con Testcontainers PostgreSQL; **cada fixture de agregación se ejecuta por el camino completo y por el incremental (G-01) y deben coincidir** | equivalencia completo/incremental; G-02 resuelto (degradación) |
| 5. Cambio de modo | Pasar dominio a dominio a `golden.mode=recommended`; los `esperado_recomendado` se convierten en el contrato; añadir tests de propiedades (jqwik: `total = Σpuntos/Σmáximos`, invarianza a permutación) y **nuevos casos propios** con ids `NP-xxx` (no tocar los `Moodle`) | 0 casos `NO_COPIAR` en modo `moodle` en el dominio; changelog |
| Mantenimiento | Cambios de esquema = semver en `esquema_version`; reejecutar los 4 casos no ejecutados cuando haya instancia libre (G-09 con instancia dedicada); repetir la ejecución contra Moodle 5.0.x nuevas para detectar derivas | ejecución periódica documentada |

## Reproducir

```bash
# 1) (opcional) regenerar resultados reales con la instancia en marcha
php -d max_input_vars=6000 memory/attachments/moodle-lab/validacion-calificaciones.php "$MOODLE_DIR" '' "$PWD/memory/attachments/moodle-lab/golden/source/grades_results.json"
MOODLE_DIR="$MOODLE_DIR" RESULTS_JSON="$PWD/memory/attachments/moodle-lab/golden/source/perm_results.json" \
  php -d max_input_vars=6000 memory/attachments/moodle-lab/validacion-permisos-restricciones.php all
# 2) regenerar fixtures + esquemas y validar
python3 -I memory/attachments/moodle-lab/golden/generate.py && python3 -I memory/attachments/moodle-lab/golden/validate.py
```

> [!note] Pendiente de proceso (fuera de este encargo)
> Registrar en `context/estado-actual.md`, `knowledge/aprendizajes.md` y un ADR (política de modos `moodle`/`recommended` y lista de divergencias) según el protocolo de memoria del proyecto; este trabajo solo escribió en `knowledge/moodle/` y `attachments/`.
