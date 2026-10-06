#!/usr/bin/env python3
"""Valida los fixtures dorados: (1) cumplen su JSON Schema, (2) los ids son unicos, (3) coherencia referencial.

Uso:  python3 -I golden/validate.py [directorio_golden]      (codigo de salida 0 = todo OK)

Usa la libreria `jsonschema` si esta instalada; si no, un validador minimo incorporado
(type, required, properties, additionalProperties, items, enum, const, pattern, minimum, minLength,
minItems, minProperties, oneOf, anyOf, allOf, if/then, not, $ref local) suficiente para estos esquemas.
"""
import json
import re
import sys
from pathlib import Path

DOMINIOS = ["gradebook", "permissions", "availability-completion"]


# --------------------------------------------------------------------------- validador minimo
class Mini:
    def __init__(self, root):
        self.root = root

    def ref(self, r):
        assert r.startswith("#/"), r
        node = self.root
        for part in r[2:].split("/"):
            node = node[part]
        return node

    def is_type(self, v, t):
        return {"object": isinstance(v, dict), "array": isinstance(v, list), "string": isinstance(v, str), "boolean": isinstance(v, bool),
                "integer": isinstance(v, int) and not isinstance(v, bool), "number": isinstance(v, (int, float)) and not isinstance(v, bool),
                "null": v is None}[t]

    def errors(self, v, sc, path="$"):
        out = []
        if "$ref" in sc:
            out += self.errors(v, self.ref(sc["$ref"]), path)
        if "type" in sc:
            ts = sc["type"] if isinstance(sc["type"], list) else [sc["type"]]
            if not any(self.is_type(v, t) for t in ts):
                return out + [f"{path}: tipo {type(v).__name__} no es {ts}"]
        if "const" in sc and (v != sc["const"] or type(v) is not type(sc["const"])):
            out.append(f"{path}: debe ser {sc['const']!r}")
        if "enum" in sc and v not in sc["enum"]:
            out.append(f"{path}: {v!r} no esta en {sc['enum']}")
        if isinstance(v, str):
            if "minLength" in sc and len(v) < sc["minLength"]:
                out.append(f"{path}: longitud < {sc['minLength']}")
            if "pattern" in sc and not re.search(sc["pattern"], v):
                out.append(f"{path}: no cumple pattern {sc['pattern']}")
        if isinstance(v, (int, float)) and not isinstance(v, bool):
            if "minimum" in sc and v < sc["minimum"]:
                out.append(f"{path}: < {sc['minimum']}")
            if "exclusiveMinimum" in sc and v <= sc["exclusiveMinimum"]:
                out.append(f"{path}: <= {sc['exclusiveMinimum']}")
        if isinstance(v, list):
            if "minItems" in sc and len(v) < sc["minItems"]:
                out.append(f"{path}: menos de {sc['minItems']} elementos")
            if "items" in sc:
                for i, x in enumerate(v):
                    out += self.errors(x, sc["items"], f"{path}[{i}]")
        if isinstance(v, dict):
            for r in sc.get("required", []):
                if r not in v:
                    out.append(f"{path}: falta '{r}'")
            if "minProperties" in sc and len(v) < sc["minProperties"]:
                out.append(f"{path}: menos de {sc['minProperties']} propiedades")
            props = sc.get("properties", {})
            for k, x in v.items():
                if k in props:
                    out += self.errors(x, props[k], f"{path}.{k}")
                elif sc.get("additionalProperties") is False:
                    out.append(f"{path}: propiedad no permitida '{k}'")
                elif isinstance(sc.get("additionalProperties"), dict):
                    out += self.errors(x, sc["additionalProperties"], f"{path}.{k}")
        if "not" in sc and not self.errors(v, sc["not"], path):
            out.append(f"{path}: no debe cumplir 'not'")
        if "oneOf" in sc:
            ok = [i for i, s in enumerate(sc["oneOf"]) if not self.errors(v, s, path)]
            if len(ok) != 1:
                out.append(f"{path}: oneOf cumple {len(ok)} alternativas (debe ser 1)")
        if "anyOf" in sc and not any(not self.errors(v, s, path) for s in sc["anyOf"]):
            out.append(f"{path}: anyOf no cumple ninguna")
        for s in sc.get("allOf", []):
            out += self.errors(v, s, path)
        if "if" in sc and not self.errors(v, sc["if"], path) and "then" in sc:
            out += self.errors(v, sc["then"], path)
        return out


def schema_errors(doc, schema, usar_lib=True):
    if usar_lib:
        try:
            import jsonschema
            v = jsonschema.Draft202012Validator(schema)
            return [f"{'.'.join(str(p) for p in e.absolute_path) or '$'}: {e.message[:200]}" for e in v.iter_errors(doc)], "jsonschema " + __import__("importlib.metadata").metadata.version("jsonschema")
        except ImportError:
            pass
    return Mini(schema).errors(doc, schema), "validador minimo incorporado"


# --------------------------------------------------------------------------- reglas semanticas
def ids_de(doc):
    """(id, ubicacion) de casos y de todas las comprobaciones/consultas/formateos."""
    out = []
    for c in doc["casos"]:
        out.append((c["id"], "caso"))
        for k in ("comprobaciones", "formateos"):
            for x in c.get("esperado", {}).get(k, []) if isinstance(c.get("esperado"), dict) else []:
                out.append((x["id"], f"{c['id']}/{k}"))
        for x in c.get("consultas", []):
            out.append((x["id"], f"{c['id']}/consultas"))
    return out


def semantica(nombre, doc):
    errs = []
    ids = ids_de(doc)
    vistos = {}
    for i, loc in ids:
        if i in vistos:
            errs.append(f"id duplicado '{i}' en {vistos[i]} y {loc}")
        vistos[i] = loc
    todos = set(vistos)
    for c in doc["casos"]:
        n = len(c.get("pasos", []))
        for x in (c.get("esperado", {}).get("comprobaciones", []) if isinstance(c.get("esperado"), dict) else []):
            if x["despues_de"] > n:
                errs.append(f"{c['id']}/{x['id']}: despues_de={x['despues_de']} > n.o de pasos ({n})")
        d = c.get("divergencia_moodle")
        if d:
            for ref in d.get("comprobaciones_afectadas", []):
                if ref not in todos:
                    errs.append(f"{c['id']}: comprobaciones_afectadas referencia id inexistente '{ref}'")
        if not c["ejecutado"] and c["confianza"] != "baja":
            errs.append(f"{c['id']}: no ejecutado pero confianza != baja")
        if c["ejecutado"] and c["verificacion"]["estado"] == "no_ejecutado":
            errs.append(f"{c['id']}: ejecutado=true con estado no_ejecutado")
    if nombre == "permissions":
        for c in doc["casos"]:
            w = doc["mundos"].get(c["entrada"]["mundo"])
            if w is None:
                errs.append(f"{c['id']}: mundo inexistente")
                continue
            ctx = {x["id"] for x in w["contextos"]}
            us = {x["id"] for x in w["usuarios"]}
            roles = {x["id"] for x in w["roles"]}
            for x in w["contextos"]:
                if x["padre"] is not None and x["padre"] not in ctx:
                    errs.append(f"mundo {c['entrada']['mundo']}: padre inexistente {x['padre']}")
            for p in c["entrada"]["delta"].get("permisos_extra", []):
                if p["contexto"] not in ctx or p["rol"] not in roles:
                    errs.append(f"{c['id']}: permiso_extra con rol/contexto inexistente {p}")
            for q in c["consultas"]:
                if "contexto" in q and q["contexto"] not in ctx:
                    errs.append(f"{c['id']}/{q['id']}: contexto inexistente {q['contexto']}")
                for k in ("usuario", "sesion_de", "contiene"):
                    if k in q and q[k] not in us:
                        errs.append(f"{c['id']}/{q['id']}: usuario inexistente {q[k]}")
    if nombre == "availability-completion":
        for c in doc["casos"]:
            if c["entrada"]["escenario"] not in doc["escenarios"]:
                errs.append(f"{c['id']}: escenario inexistente")
            ids_act = {a["id"] for a in c["entrada"]["actividades"]}
            for a in c["entrada"]["actividades"]:
                for ref in refs_finalizacion(a["restriccion"]):
                    if ref not in ids_act | {"PREVIA"}:
                        errs.append(f"{c['id']}: la actividad {a['id']} referencia actividad inexistente '{ref}' (usa un paso borrar_actividad si es intencionado)")
    return errs


def refs_finalizacion(nodo):
    if not nodo:
        return []
    if "hijos" in nodo:
        return [r for h in nodo["hijos"] for r in refs_finalizacion(h)]
    return [nodo["actividad"]] if nodo.get("tipo") == "finalizacion" else []


def main():
    base = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parent
    fallos = 0
    ids_globales = {}
    for nombre in DOMINIOS:
        doc = json.loads((base / f"{nombre}.json").read_text(encoding="utf-8"))
        schema = json.loads((base / "schema" / f"{nombre}.schema.json").read_text(encoding="utf-8"))
        e1, motor = schema_errors(doc, schema, usar_lib="--mini" not in sys.argv)
        e2 = semantica(nombre, doc)
        for i, loc in ids_de(doc):
            if i in ids_globales and ids_globales[i] != nombre:
                e2.append(f"id '{i}' repetido entre ficheros ({ids_globales[i]} y {nombre})")
            ids_globales[i] = nombre
        n = len(doc["casos"])
        print(f"[{'OK ' if not (e1 or e2) else 'ERR'}] {nombre}.json: {n} casos, {sum(1 for _ in ids_de(doc))} ids unicos ({motor})")
        for e in (e1 + e2)[:40]:
            print("      -", e)
        fallos += len(e1) + len(e2)
    print("RESULTADO:", "VALIDO" if fallos == 0 else f"{fallos} errores")
    return 1 if fallos else 0


if __name__ == "__main__":
    sys.exit(main())
