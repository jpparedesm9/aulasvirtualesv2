"""JSON Schema (draft 2020-12) de los tres ficheros golden. Los escribe generate.py en golden/schema/."""

DRAFT = "https://json-schema.org/draft/2020-12/schema"


def divergencia_def():
    return {
        "type": "object",
        "description": "Comportamiento de Moodle que la nueva plataforma NO debe copiar (o que debe decidir explicitamente).",
        "required": ["recomendacion", "severidad", "comportamiento_moodle", "comportamiento_recomendado", "justificacion"],
        "additionalProperties": False,
        "properties": {
            "recomendacion": {"enum": ["NO_COPIAR", "DECIDIR"]},
            "severidad": {"enum": ["alta", "media", "baja"]},
            "comportamiento_moodle": {"type": "string", "minLength": 10},
            "comportamiento_recomendado": {"type": "string", "minLength": 10},
            "justificacion": {"type": "string", "minLength": 10},
            "esperado_recomendado": {"description": "Valor/estructura que el test deberia exigir en la nueva plataforma (libre)."},
            "comprobaciones_afectadas": {"type": "array", "items": {"type": "string"}},
        },
    }


COMMON_DEFS = {
    "divergencia": divergencia_def(),
    "verificacion": {
        "type": "object", "required": ["estado", "instancia"], "additionalProperties": False,
        "properties": {
            "estado": {"enum": ["observado_coincide", "corregido_tras_observar", "no_ejecutado", "divergente"],
                       "description": "observado_coincide: el valor observado coincide con el esperado original; corregido_tras_observar: el original difería y el fixture contiene el valor OBSERVADO; no_ejecutado: derivado de código, sin verificar."},
            "instancia": {"type": ["string", "null"]},
        },
    },
    "instancia": {
        "type": "object", "required": ["producto", "version"],
        "properties": {"producto": {"type": "string"}, "version": {"type": "string"}, "bd": {"type": "string"}, "php": {"type": "string"}, "fecha_ejecucion": {"type": "string"}},
    },
}

CASO_BASE = {
    "id": {"type": "string", "minLength": 1, "description": "Unico en todo el fichero (casos y comprobaciones)."},
    "fuente": {"type": "string", "minLength": 1, "description": "Id(s) del caso original en las notas/scripts."},
    "grupo": {"type": "string"},
    "titulo": {"type": "string"},
    "ejecutado": {"type": "boolean"},
    "verificacion": {"$ref": "#/$defs/verificacion"},
    "confianza": {"enum": ["alta", "media", "baja"], "description": "alta=observado y coincide con A; media=observado pero B/corregido/dependiente de implementacion; baja=no ejecutado."},
    "confianza_original": {"enum": ["A", "B", None]},
    "divergencia_moodle": {"oneOf": [{"type": "null"}, {"$ref": "#/$defs/divergencia"}]},
    "notas": {"type": "array", "items": {"type": "string"}},
    "evidencia": {"type": "array", "description": "Filas observadas que respaldan el caso (trazabilidad)."},
    "descripcion_original": {"type": "string"},
}

CASO_REQ = ["id", "fuente", "tipo", "grupo", "titulo", "ejecutado", "verificacion", "confianza", "divergencia_moodle", "notas"]

NO_EJEC = {"if": {"properties": {"ejecutado": {"const": False}}, "required": ["ejecutado"]},
           "then": {"properties": {"verificacion": {"properties": {"estado": {"const": "no_ejecutado"}}}, "confianza": {"const": "baja"}}}}

NUM_OR_NULL = {"type": ["number", "null"]}


def header(titulo, descripcion, extra_props, extra_req):
    return {
        "$schema": DRAFT, "title": titulo, "description": descripcion, "type": "object",
        "required": ["esquema_version", "dominio", "instancia", "casos"] + extra_req,
        "properties": dict({"esquema_version": {"type": "string", "pattern": r"^\d+\.\d+\.\d+$"}, "instancia": {"$ref": "#/$defs/instancia"}}, **extra_props),
    }


# ------------------------------------------------------------------ gradebook
def gradebook():
    nodo_item = {
        "type": "object", "required": ["tipo", "clave", "tipo_nota", "min", "max", "nota"],
        "properties": {
            "tipo": {"const": "item"}, "clave": {"type": "string"}, "tipo_nota": {"enum": ["valor", "escala", "texto", "ninguna"]},
            "escala": {"type": "array", "items": {"type": "string"}, "description": "Valores de la escala en orden ascendente (puntos 1..n)."},
            "min": NUM_OR_NULL, "max": NUM_OR_NULL, "nota": {**NUM_OR_NULL, "description": "null = sin nota."},
            "peso": {**NUM_OR_NULL, "description": "aggregationcoef: peso (WEIGHTED_MEAN), flag de extra (SIMPLE_WEIGHTED_MEAN/NATURAL), multiplicador (MEAN_WITH_EXTRA_CREDIT)."},
            "peso_natural": {**NUM_OR_NULL, "description": "aggregationcoef2: peso sobrescrito en NATURAL (0..1)."},
            "sobrescribe_peso": {"type": "boolean"}, "excluida": {"type": "boolean"}, "oculto": {"type": "boolean"},
        },
    }
    nodo_cat = {
        "type": "object", "required": ["tipo", "clave", "agregacion", "solo_calificados", "descartar_menores", "conservar_mayores", "min", "max", "hijos"],
        "properties": {
            "tipo": {"const": "categoria"}, "clave": {"type": "string"},
            "agregacion": {"enum": ["MEAN", "MEDIAN", "MIN", "MAX", "MODE", "WEIGHTED_MEAN", "SIMPLE_WEIGHTED_MEAN", "MEAN_WITH_EXTRA_CREDIT", "NATURAL"]},
            "solo_calificados": {"type": "boolean"}, "descartar_menores": {"type": "integer", "minimum": 0}, "conservar_mayores": {"type": "integer", "minimum": 0},
            "min": NUM_OR_NULL, "max": {**NUM_OR_NULL, "description": "null en NATURAL (se deriva de los hijos)."},
            "peso": NUM_OR_NULL, "peso_natural": NUM_OR_NULL, "sobrescribe_peso": {"type": "boolean"},
            "hijos": {"type": "array", "items": {"$ref": "#/$defs/nodo"}},
        },
    }
    total = {"type": "object", "properties": {"nota": NUM_OR_NULL, "rango_max_usuario": NUM_OR_NULL, "max_item": NUM_OR_NULL}}
    s = header("Golden fixtures: libro de calificaciones", "Casos dorados neutrales del libro de calificaciones (validados contra Moodle 5.0.11).",
               {"dominio": {"const": "gradebook"}, "tolerancia_numerica": {"type": "number", "exclusiveMinimum": 0},
                "casos": {"type": "array", "minItems": 1, "items": {"$ref": "#/$defs/caso"}}}, ["tolerancia_numerica"])
    s["$defs"] = dict(COMMON_DEFS)
    s["$defs"]["nodo"] = {"oneOf": [nodo_item, nodo_cat]}
    paso = {"type": "object", "required": ["accion"], "properties": {"accion": {"type": "string"}}}
    comp = {"type": "object", "required": ["id", "origen", "que", "despues_de", "valor"],
            "properties": {"id": {"type": "string"}, "origen": {"type": "string"}, "que": {"type": "string"}, "despues_de": {"type": "integer", "minimum": 0}, "valor": {}}}
    s["$defs"]["caso"] = {
        "type": "object", "required": CASO_REQ + ["entrada", "esperado"],
        "properties": dict(CASO_BASE, tipo={"enum": ["agregacion", "raw_a_final", "formula", "visualizacion", "visibilidad", "api_publicacion", "recalculo"]},
                           entrada={"type": "object"}, esperado={"type": "object"},
                           pasos={"type": "array", "items": paso}),
        "allOf": [
            NO_EJEC,
            {"if": {"properties": {"tipo": {"const": "agregacion"}}, "required": ["tipo"]},
             "then": {"properties": {"entrada": {"required": ["arbol"], "properties": {"arbol": {"$ref": "#/$defs/nodo"}, "opciones_sitio": {"type": "object"}}},
                                     "esperado": {"required": ["total"], "properties": {"total": total, "pesos": {"type": "object", "additionalProperties": NUM_OR_NULL},
                                                                                         "estados": {"type": "object", "additionalProperties": {"type": "string"}}}}}}},
            {"if": {"properties": {"tipo": {"enum": ["raw_a_final", "api_publicacion", "recalculo"]}, "ejecutado": {"const": True}}, "required": ["tipo", "ejecutado"]},
             "then": {"required": ["pasos"], "properties": {"esperado": {"required": ["comprobaciones"], "properties": {"comprobaciones": {"type": "array", "minItems": 1, "items": comp}}}}}},
            {"if": {"properties": {"tipo": {"const": "formula"}}, "required": ["tipo"]},
             "then": {"properties": {"entrada": {"required": ["items"]}}}},
            {"if": {"properties": {"tipo": {"const": "visualizacion"}, "id": {"not": {"const": "D-09"}}}, "required": ["tipo"]},
             "then": {"properties": {"esperado": {"required": ["formateos"], "properties": {"formateos": {"type": "array", "items": {"type": "object", "required": ["id", "valor", "formato", "salida"]}}}}}}},
        ],
    }
    return s


# ------------------------------------------------------------------ permissions
def permissions():
    perm = {"enum": ["ALLOW", "PREVENT", "PROHIBIT"]}
    s = header("Golden fixtures: permisos (roles/capabilities/contextos)", "Consultas (usuario, capability, contexto) con resultado esperado, sobre mundos jerarquicos.",
               {"dominio": {"const": "permissions"}, "mundos": {"type": "object", "minProperties": 1, "additionalProperties": {"$ref": "#/$defs/mundo"}},
                "casos": {"type": "array", "minItems": 1, "items": {"$ref": "#/$defs/caso"}}}, ["mundos"])
    s["$defs"] = dict(COMMON_DEFS)
    pe = {"type": "object", "required": ["rol", "capability", "contexto", "permiso"],
          "properties": {"rol": {"type": "string"}, "capability": {"type": "string", "pattern": r"^[a-z_]+(/[a-z_0-9]+)?:[a-zA-Z_0-9]+$"}, "contexto": {"type": "string"}, "permiso": perm, "es_override": {"type": "boolean"}}}
    s["$defs"]["permiso_rol"] = pe
    s["$defs"]["mundo"] = {
        "type": "object", "required": ["contextos", "roles", "permisos_base", "usuarios", "asignaciones", "matriculas"],
        "properties": {
            "descripcion": {"type": "string"},
            "contextos": {"type": "array", "minItems": 1, "items": {"type": "object", "required": ["id", "tipo", "padre"],
                          "properties": {"id": {"type": "string"}, "tipo": {"enum": ["sistema", "categoria", "curso", "modulo"]}, "padre": {"type": ["string", "null"]}, "modulo": {"type": "string"}}}},
            "roles": {"type": "array", "items": {"type": "object", "required": ["id"], "properties": {"id": {"type": "string"}, "arquetipo": {"type": "string"}, "implicito": {"type": "boolean"}}}},
            "permisos_base": {"type": "array", "items": {"$ref": "#/$defs/permiso_rol"}},
            "usuarios": {"type": "array", "items": {"type": "object", "required": ["id", "tipo"], "properties": {"id": {"type": "string"}, "tipo": {"enum": ["normal", "invitado", "administrador_sitio", "anonimo"]}}}},
            "asignaciones": {"type": "array", "items": {"type": "object", "required": ["usuario", "rol", "contexto"]}},
            "matriculas": {"type": "array", "items": {"type": "object", "required": ["usuario", "curso", "estado"], "properties": {"estado": {"enum": ["active", "suspended", "none"]}}}},
        },
    }
    consulta_comun = {"id": {"type": "string"}, "usuario": {"type": "string"}, "esperado": {}, "nota": {"type": "string"}, "delta": {"type": "object"}}
    s["$defs"]["consulta"] = {
        "type": "object", "required": ["id", "tipo", "esperado"],
        "properties": dict(consulta_comun, tipo={"enum": ["has_capability", "is_enrolled", "usuarios_matriculados_con_capability", "asignacion_rol_existe", "cursos_accesibles"]},
                           capability={"type": "string"}, contexto={"type": "string"}, doanything={"type": "boolean"}, cambio_rol={"type": "object", "required": ["rol", "contexto"]},
                           sesion_de={"type": "string"}, opciones={"type": "object"}, solo_activas={"type": "boolean"}, curso={"type": "string"}, rol={"type": "string"}, contiene={"type": "string"}),
        "allOf": [
            {"if": {"properties": {"tipo": {"const": "has_capability"}}, "required": ["tipo"]}, "then": {"required": ["usuario", "capability", "contexto"], "properties": {"esperado": {"type": "boolean"}}}},
            {"if": {"properties": {"tipo": {"const": "is_enrolled"}}, "required": ["tipo"]}, "then": {"required": ["usuario", "curso", "solo_activas"], "properties": {"esperado": {"type": "boolean"}}}},
            {"if": {"properties": {"tipo": {"const": "usuarios_matriculados_con_capability"}}, "required": ["tipo"]}, "then": {"required": ["contiene", "curso", "capability", "solo_activas"], "properties": {"esperado": {"type": "boolean"}}}},
            {"if": {"properties": {"tipo": {"const": "asignacion_rol_existe"}}, "required": ["tipo"]}, "then": {"required": ["usuario", "rol", "contexto"], "properties": {"esperado": {"type": "boolean"}}}},
            {"if": {"properties": {"tipo": {"const": "cursos_accesibles"}}, "required": ["tipo"]}, "then": {"required": ["usuario", "capability"], "properties": {"esperado": {"type": "object", "required": ["incluye", "excluye"]}}}},
        ],
    }
    s["$defs"]["caso"] = {
        "type": "object", "required": CASO_REQ + ["entrada", "consultas"],
        "properties": dict(CASO_BASE, tipo={"const": "permiso"},
                           entrada={"type": "object", "required": ["mundo", "delta"], "properties": {
                               "mundo": {"type": "string"},
                               "delta": {"type": "object", "properties": {
                                   "permisos_extra": {"type": "array", "items": {"$ref": "#/$defs/permiso_rol"}},
                                   "asignaciones_extra": {"type": "array", "items": {"type": "object", "required": ["usuario", "rol", "contexto"]}},
                                   "matriculas_cambios": {"type": "array", "items": {"type": "object", "required": ["usuario", "curso", "estado"]}},
                                   "bloqueos_contexto": {"type": "array", "items": {"type": "object", "required": ["contexto", "aplica_a_admin"]}},
                                   "usuarios_cambios": {"type": "array", "items": {"type": "object", "required": ["usuario"]}}}}}},
                           consultas={"type": "array", "minItems": 1, "items": {"$ref": "#/$defs/consulta"}}),
        "allOf": [NO_EJEC],
    }
    return s


# ------------------------------------------------------------------ availability-completion
def availability():
    estado = {"enum": ["INCOMPLETE", "COMPLETE", "COMPLETE_PASS", "COMPLETE_FAIL"]}
    tiempo = {"type": "object", "required": ["ref", "offset_s"], "properties": {"ref": {"type": "string"}, "offset_s": {"type": "integer"}}}
    hoja = {"type": "object", "required": ["tipo"], "properties": {"tipo": {"enum": ["fecha", "grupo", "finalizacion", "nota", "perfil"]}},
            "allOf": [
                {"if": {"properties": {"tipo": {"const": "fecha"}}, "required": ["tipo"]}, "then": {"required": ["op", "t"], "properties": {"op": {"enum": [">=", "<"]}, "t": tiempo}}},
                {"if": {"properties": {"tipo": {"const": "grupo"}}, "required": ["tipo"]}, "then": {"required": ["grupo"]}},
                {"if": {"properties": {"tipo": {"const": "finalizacion"}}, "required": ["tipo"]}, "then": {"required": ["actividad", "estado"], "properties": {"estado": estado}}},
                {"if": {"properties": {"tipo": {"const": "nota"}}, "required": ["tipo"]}, "then": {"required": ["item"]}},
                {"if": {"properties": {"tipo": {"const": "perfil"}}, "required": ["tipo"]}, "then": {"required": ["campo", "op"], "properties": {"op": {"enum": ["isequalto", "contains", "doesnotcontain", "isempty", "isnotempty", "startswith", "endswith"]}}}},
            ]}
    nodo = {"type": "object", "required": ["op", "hijos", "mostrar"], "properties": {
        "op": {"enum": ["AND", "OR", "NAND", "NOR"]}, "hijos": {"type": "array", "minItems": 1, "items": {"$ref": "#/$defs/arbol"}},
        "mostrar": {"oneOf": [{"type": "boolean"}, {"type": "array", "items": {"type": "boolean"}}],
                    "description": "OR/NAND: booleano global (mostrar la actividad bloqueada con motivo si no se cumple). AND/NOR: un booleano por hijo (false = ocultar la actividad si ESE hijo falla)."}},
        "allOf": [{"if": {"properties": {"op": {"enum": ["OR", "NAND"]}}, "required": ["op"]}, "then": {"properties": {"mostrar": {"type": "boolean"}}}},
                  {"if": {"properties": {"op": {"enum": ["AND", "NOR"]}}, "required": ["op"]}, "then": {"properties": {"mostrar": {"type": "array"}}}}]}
    s = header("Golden fixtures: restricciones de acceso y finalizacion", "Arbol de condiciones + estado de usuario -> acceso (AVAILABLE/LOCKED_VISIBLE/HIDDEN) y estados de finalizacion.",
               {"dominio": {"const": "availability-completion"}, "escenarios": {"type": "object", "minProperties": 1},
                "casos": {"type": "array", "minItems": 1, "items": {"$ref": "#/$defs/caso"}}}, ["escenarios"])
    s["$defs"] = dict(COMMON_DEFS)
    s["$defs"]["arbol"] = {"oneOf": [hoja, nodo]}
    s["$defs"]["actividad"] = {"type": "object", "required": ["id", "finalizacion", "restriccion"], "properties": {
        "id": {"type": "string"}, "seccion": {"type": "integer"}, "visible": {"type": "boolean"},
        "finalizacion": {"type": "object", "required": ["modo"], "properties": {"modo": {"enum": ["ninguno", "manual", "automatico"]}, "reglas": {"type": "object"}}},
        "restriccion": {"oneOf": [{"type": "null"}, {"$ref": "#/$defs/arbol"}]}}}
    comp = {"type": "object", "required": ["id", "origen", "medida", "despues_de", "valor"], "properties": {
        "id": {"type": "string"}, "origen": {"type": "string"}, "despues_de": {"type": "integer", "minimum": 0},
        "medida": {"enum": ["estado_acceso", "disponible", "uservisible", "motivo", "estado_finalizacion", "estado_finalizacion_con_override", "usuarios_con_acceso_en_lista",
                            "visibilidad_actividad_y_seccion", "seccion_con_motivo", "estado_y_motivo", "texto_fecha", "usuarios_filtrados_incluye", "validacion_json",
                            "rechazo_por_permiso", "eventos_emitidos", "criterio_cumplido", "curso_completado", "fecha_completado_igual_max_criterios",
                            "fecha_criterio_igual_fecha_prerrequisito", "fecha_criterio"]},
        "valor": {}},
        "allOf": [{"if": {"properties": {"medida": {"const": "estado_acceso"}}, "required": ["medida"]},
                   "then": {"required": ["usuario", "actividad"], "properties": {"valor": {"enum": ["AVAILABLE", "LOCKED_VISIBLE", "HIDDEN"]}}}},
                  {"if": {"properties": {"medida": {"const": "disponible"}}, "required": ["medida"]},
                   "then": {"required": ["usuario", "actividad"], "properties": {"valor": {"type": "boolean"}}}},
                  {"if": {"properties": {"medida": {"const": "estado_finalizacion"}}, "required": ["medida"]}, "then": {"properties": {"valor": estado}}}]}
    s["$defs"]["caso"] = {
        "type": "object", "required": CASO_REQ + ["entrada", "pasos", "esperado"],
        "properties": dict(CASO_BASE, tipo={"enum": ["restriccion", "finalizacion"]},
                           entrada={"type": "object", "required": ["escenario", "actividades"], "properties": {"escenario": {"type": "string"}, "actividades": {"type": "array", "items": {"$ref": "#/$defs/actividad"}}}},
                           pasos={"type": "array", "items": {"type": "object", "required": ["accion"], "properties": {"accion": {"type": "string"}}}},
                           esperado={"type": "object", "required": ["comprobaciones"], "properties": {"comprobaciones": {"type": "array", "minItems": 1, "items": comp}}}),
        "allOf": [NO_EJEC],
    }
    return s


SCHEMAS = {"gradebook": gradebook, "permissions": permissions, "availability-completion": availability}
