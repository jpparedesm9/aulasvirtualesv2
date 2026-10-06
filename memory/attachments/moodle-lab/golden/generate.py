#!/usr/bin/env python3
"""Regenera golden/*.json y golden/schema/*.json.

Uso (desde cualquier directorio):  python3 -I golden/generate.py

Entrada : golden/source/grades_results.json, perm_results.json, grades_u02_isolated.json
          (salidas RESULTS_JSON reales de validacion-calificaciones.php y validacion-permisos-restricciones.php).
Salida  : golden/gradebook.json, permissions.json, availability-completion.json, schema/*.schema.json
Reproducir los resultados fuente (instancia Moodle 5.0.x en marcha):
  php -d max_input_vars=6000 validacion-calificaciones.php $MOODLE_DIR '' $PWD/golden/source/grades_results.json
  MOODLE_DIR=... RESULTS_JSON=$PWD/golden/source/perm_results.json php -d max_input_vars=6000 validacion-permisos-restricciones.php all
"""
import importlib.util
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
GEN = HERE / "generator"
sys.dont_write_bytecode = True


def load(name):
    spec = importlib.util.spec_from_file_location(name, GEN / f"{name}.py")
    mod = importlib.util.module_from_spec(spec)
    sys.modules[name] = mod
    spec.loader.exec_module(mod)
    return mod


CONVENCIONES = {
    "gradebook": [
        "Notas y pesos con tolerancia absoluta `tolerancia_numerica` (1e-5; los pesos observados vienen redondeados a 5 decimales).",
        "`entrada.arbol`: categoria raiz `_curso` con `hijos` (categorias o items). `nota: null` = sin nota. `min/max: null` en NATURAL = derivado de los hijos.",
        "`peso` = aggregationcoef de Moodle (peso en WEIGHTED_MEAN; 1/0 de credito extra en SIMPLE_WEIGHTED_MEAN y NATURAL; multiplicador en MEAN_WITH_EXTRA_CREDIT). `peso_natural` = aggregationcoef2 (0..1) y `sobrescribe_peso` = weightoverride.",
        "`esperado.total.rango_max_usuario` = rawgrademax de la celda del usuario (NATURAL); `max_item` = grademax del item total (puede diferir).",
        "Estados de agregacion: used, extra, dropped, novalue, unknown (tal como los reporta Moodle).",
        "Casos por pasos (`raw_a_final`, `api_publicacion`, `recalculo`): `esperado.comprobaciones[].despues_de` = n.o de pasos ejecutados cuando se observa. Marcas de tiempo del laboratorio normalizadas (simbolos T1<T2, 'igual_al_previo').",
        "`divergencia_moodle` != null => el valor de `esperado` es el de Moodle (verificado) y `esperado_recomendado` indica lo que deberia exigir la nueva plataforma.",
    ],
    "permissions": [
        "`mundos`: arbol de contextos (sistema>categoria>curso>modulo), roles (con implicitos user/guest), `permisos_base` (role_capabilities en el sistema, leidas de la BD), usuarios, asignaciones y matriculas. Cada caso referencia un mundo y aplica un `delta`.",
        "Permisos: ALLOW(1) / PREVENT(-1) / PROHIBIT(-1000). Un override es un permiso de rol en un contexto distinto del sistema.",
        "Cada `consulta` lleva su `esperado`; `delta` y `cambio_rol` a nivel de consulta modifican el mundo solo para esa consulta. `sesion_de`: usuario que realiza la consulta cuando difiere del evaluado.",
        "Regla verificada: primer permiso visto por rol de la hoja a la raiz; PROHIBIT corta; union de roles con PROHIBIT dominante; admin de sitio con bypass salvo doanything=false.",
    ],
    "availability-completion": [
        "Arbol de condiciones: `{op: AND|OR|NAND|NOR, hijos, mostrar}`; `mostrar` es booleano en OR/NAND y lista por hijo en AND/NOR (false = ocultar la actividad si ese hijo falla). Hojas: fecha (>= desde, < hasta, exclusivo), grupo, finalizacion, nota (min inclusivo, max exclusivo), perfil.",
        "Estado de acceso: AVAILABLE | LOCKED_VISIBLE (bloqueada con motivo) | HIDDEN (sin motivo). `disponible` = condiciones cumplidas sin bypass de rol; `uservisible` = incluye bypass.",
        "Estados de finalizacion: INCOMPLETE, COMPLETE, COMPLETE_PASS, COMPLETE_FAIL (Moodle 0..3).",
        "Tiempo simbolico: `{ref, offset_s}` (T_FUT = ahora+7h). El paso `fijar_reloj` cambia 'ahora'. Los textos de motivo se congelan como hojas mencionadas, no como cadena localizada.",
        "`pasos` mutan el estado; `esperado.comprobaciones[].despues_de` indica cuantos pasos se han ejecutado al observar. Los ids de comprobacion son los de la tabla original (TC-xx).",
    ],
}
FUENTES_PHP = {"gradebook": ["validacion-calificaciones.php"], "permissions": ["validacion-permisos-restricciones.php"], "availability-completion": ["validacion-permisos-restricciones.php"]}
FUENTES_RES = {"gradebook": ["source/grades_results.json", "source/grades_u02_isolated.json"], "permissions": ["source/perm_results.json"], "availability-completion": ["source/perm_results.json"]}


def main():
    sys.path.insert(0, str(GEN))  # `common` se importa por nombre desde los generadores
    common = load("common")
    schemas = load("schemas")
    report = {}
    for name, modname in (("gradebook", "gen_gradebook"), ("permissions", "gen_permissions"), ("availability-completion", "gen_availability")):
        mod = load(modname)
        doc, info = mod.main()
        doc["generado_desde"] = {"scripts_php": FUENTES_PHP[name], "resultados_json": FUENTES_RES[name], "generador": "golden/generate.py"}
        doc["convenciones"] = CONVENCIONES[name]
        common.write_json(HERE / f"{name}.json", doc)
        common.write_json(HERE / "schema" / f"{name}.schema.json", schemas.SCHEMAS[name]())
        n = len(doc["casos"])
        comps = 0
        for c in doc["casos"]:
            comps += len(c.get("esperado", {}).get("comprobaciones", [])) + len(c.get("consultas", [])) + len(c.get("esperado", {}).get("formateos", []))
        report[name] = {"casos": n, "comprobaciones_explicitas": comps, **info}
        print(f"{name}.json: {n} casos; filas fuente sin usar: {len(info['filas_no_usadas'])}")
    common.write_json(HERE / "source" / "generacion.json", report)


if __name__ == "__main__":
    main()
