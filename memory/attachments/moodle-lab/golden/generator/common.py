"""Utilidades comunes de los generadores de fixtures dorados (Python 3 estandar, sin dependencias).

Principio: ningun valor esperado se calcula aqui. Todo `esperado` se toma de los resultados
observados por los scripts PHP contra la instancia Moodle real (RESULTS_JSON). Este codigo solo
(1) describe la ENTRADA de cada caso en formato neutral y (2) enlaza cada comprobacion con la fila
observada que la respalda.
"""
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "source"

INSTANCIA = {
    "producto": "Moodle",
    "version": "5.0.11",
    "bd": "PostgreSQL",
    "php": "8.3",
    "fecha_ejecucion": "2026-10-06",
}


def conv(s):
    """Convierte la cadena observada a un valor JSON tipado (null/bool/int/float/str)."""
    if s is None:
        return None
    if isinstance(s, (bool, int, float)):
        return s
    t = str(s)
    if t == "null":
        return None
    if t == "true":
        return True
    if t == "false":
        return False
    if re.fullmatch(r"-?\d+", t):
        return int(t)
    if re.fullmatch(r"-?\d+\.\d+", t):
        return float(t)
    return t


class Grades:
    """Resultados del script validacion-calificaciones.php: filas [id, check, esperado, observado, res, nota]."""

    def __init__(self):
        rows = json.loads((SOURCE / "grades_results.json").read_text(encoding="utf-8"))
        self.overrides = []
        # Filas U-02 re-ejecutadas en aislamiento (la medicion global sobre grade_grades_history es
        # no determinista en una instancia compartida; ver notas del caso U-02).
        iso = json.loads((SOURCE / "grades_u02_isolated.json").read_text(encoding="utf-8"))
        isod = {(r[0], r[1]): r for r in iso}
        out = []
        for r in rows:
            k = (r[0], r[1])
            if k in isod and r[4] != "OK":
                self.overrides.append({"id": r[0], "comprobacion": r[1], "observado_ejecucion_completa": r[3],
                                       "observado_aislado": isod[k][3]})
                r = isod[k]
            out.append(r)
        self.rows = out
        self.by_id = {}
        for r in out:
            self.by_id.setdefault(r[0], []).append(r)
        self.used = set()

    def ids(self):
        return list(self.by_id)

    def get(self, rid, check):
        for r in self.by_id.get(rid, []):
            if r[1] == check:
                self.used.add((rid, check))
                assert r[4] == "OK", f"fila no OK sin override: {r}"
                return r
        raise KeyError((rid, check))

    def O(self, rid, check, raw=False):
        r = self.get(rid, check)
        return r[3] if raw else conv(r[3])

    def evidencia(self, rid):
        return [{"comprobacion": r[1], "observado": r[3], "resultado": r[4]} for r in self.by_id.get(rid, [])]

    def unused(self):
        return [(r[0], r[1]) for r in self.rows if (r[0], r[1]) not in self.used]


class Perms:
    """Resultados del script validacion-permisos-restricciones.php: dicts {id, scen, exp, obs, ok, why}."""

    def __init__(self):
        rows = json.loads((SOURCE / "perm_results.json").read_text(encoding="utf-8"))
        self.by_id = {r["id"]: r for r in rows}
        self.rows = rows
        self.used = set()

    def row(self, rid):
        self.used.add(rid)
        return self.by_id[rid]

    def obs(self, rid):
        r = self.row(rid)
        return str(r["obs"])

    def parts(self, rid, n=None, sep="; "):
        """Divide el observado compuesto en n valores tipados."""
        s = self.obs(rid)
        p = s.split(sep)
        if n is not None:
            assert len(p) == n, f"{rid}: esperaba {n} valores, hay {len(p)}: {s!r}"
        return [conv(x) for x in p]

    def O(self, rid):
        return conv(self.obs(rid))

    def ok(self, rid):
        return self.row(rid)["ok"] == "OK"

    def unused(self):
        return [r["id"] for r in self.rows if r["id"] not in self.used]


def write_json(path, obj):
    Path(path).write_text(json.dumps(obj, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def divergencia(recomendacion, severidad, moodle, recomendado, justificacion, esperado_recomendado=None,
                afecta=None):
    d = {
        "recomendacion": recomendacion,  # NO_COPIAR | DECIDIR
        "severidad": severidad,          # alta | media | baja
        "comportamiento_moodle": moodle,
        "comportamiento_recomendado": recomendado,
        "justificacion": justificacion,
    }
    if esperado_recomendado is not None:
        d["esperado_recomendado"] = esperado_recomendado
    if afecta:
        d["comprobaciones_afectadas"] = afecta
    return d


class Steps:
    """Constructor de pasos + comprobaciones. `despues_de` = n.o de pasos de mutacion ejecutados."""

    def __init__(self, case_id):
        self.case_id = case_id
        self.pasos = []
        self.comps = []

    def p(self, accion, **kw):
        d = {"accion": accion}
        d.update(kw)
        self.pasos.append(d)
        return self

    def c(self, origen, que, valor, **kw):
        k = len(self.comps) + 1
        d = {"id": f"{self.case_id}.{k}", "origen": origen, "que": que, "despues_de": len(self.pasos), "valor": valor}
        d.update(kw)
        self.comps.append(d)
        return self
