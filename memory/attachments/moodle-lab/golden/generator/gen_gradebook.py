"""Genera golden/gradebook.json a partir de los resultados observados de validacion-calificaciones.php."""
import re
from pathlib import Path

from common import INSTANCIA, ROOT, Grades, conv, divergencia, Steps

SCHEMA_VERSION = "1.0.0"
NOTE = ROOT.parents[2] / "knowledge" / "moodle" / "moodle-profundo-calificaciones-casos-dorados.md"

AGG = {"MEAN": "MEAN", "MEDIAN": "MEDIAN", "MIN": "MIN", "MAX": "MAX", "MODE": "MODE",
       "WM": "WEIGHTED_MEAN", "SWM": "SIMPLE_WEIGHTED_MEAN", "ECM": "MEAN_WITH_EXTRA_CREDIT", "SUM": "NATURAL"}


def parse_note():
    """Confianza original (A/B) y marca (verificado/corregido/no ejecutado) de la nota profunda."""
    conf, marca = {}, {}
    for ln in NOTE.read_text(encoding="utf-8").splitlines():
        m = re.match(r"^\| ([A-Z]+-\d+[a-z]*)<br>(\S+ \S+)", ln)
        if not m:
            continue
        cid = m.group(1)
        marca[cid] = "corregido" if "❌" in m.group(2) else ("no_ejecutado" if "⏭" in m.group(2) else "verificado")
        cells = [c.strip() for c in ln.strip().strip("|").split("|")]
        if cid.startswith("GC-") and cells[-1] in ("A", "B"):
            conf[cid] = cells[-1]
    return conf, marca


CONF, MARCA = parse_note()


def base_id(sid):
    m = re.match(r"^([A-Z]+-\d+[a-z]*)", sid)
    return m.group(1)


# ---------------------------------------------------------------- arbol neutral
def A(g, max=10, **x):
    d = {"max": max, "g": g}
    d.update(x)
    return d


def build_tree(spec, natural_default_none=True):
    """Convierte la especificacion compacta (misma forma que el script PHP) en el arbol neutral."""
    r = spec.get("root", {})
    agg = AGG[r.get("agg", "MEAN")]
    root = {"tipo": "categoria", "clave": "_curso", "agregacion": agg,
            "solo_calificados": bool(r.get("only", 1)), "descartar_menores": r.get("droplow", 0),
            "conservar_mayores": r.get("keephigh", 0)}
    if agg == "NATURAL":
        root["min"] = None
        root["max"] = None
    else:
        root["min"] = r.get("min", 0)
        root["max"] = r.get("max", 100)
    root["hijos"] = []
    cats = {"_root": root}

    def mkitem(k, o):
        it = {"tipo": "item", "clave": k}
        if "scale" in o:
            esc = o["scale"].split(",")
            it.update({"tipo_nota": "escala", "escala": esc, "min": 1, "max": len(esc)})
        else:
            it.update({"tipo_nota": "valor", "min": o.get("min", 0), "max": o.get("max", 100)})
        it["nota"] = o.get("g")
        it["peso"] = o.get("coef")
        it["peso_natural"] = o.get("w2")
        it["sobrescribe_peso"] = bool(o.get("ov"))
        it["excluida"] = bool(o.get("ex"))
        it["oculto"] = bool(o.get("hid"))
        return it

    for k, o in spec.get("cats", {}).items():
        a = AGG[o.get("agg", "MEAN")]
        c = {"tipo": "categoria", "clave": k, "agregacion": a, "solo_calificados": bool(o.get("only", 1)),
             "descartar_menores": o.get("droplow", 0), "conservar_mayores": o.get("keephigh", 0),
             "min": None if a == "NATURAL" else o.get("min", 0), "max": None if a == "NATURAL" else o.get("max", 100),
             "peso": o.get("coef"), "peso_natural": o.get("w2"), "sobrescribe_peso": bool(o.get("ov")), "hijos": []}
        cats[o.get("parent", "_root")]["hijos"].append(c)
        cats[k] = c
    for k, o in spec.get("items", {}).items():
        cats[o.get("cat", "_root")]["hijos"].append(mkitem(k, o))
    return root


def agg_esperado(G, rid):
    """Construye el esperado de un caso de agregacion leyendo SOLO filas observadas."""
    e = {"total": {}, "pesos": {}, "estados": {}}
    for r in G.by_id[rid]:
        chk = r[1]
        val = conv(r[3])
        G.get(rid, chk)
        if chk == "total":
            e["total"]["nota"] = val
        elif chk == "rawgrademax(usuario)":
            e["total"]["rango_max_usuario"] = val
        elif chk == "item grademax":
            e["total"]["max_item"] = val
        elif chk.startswith("peso "):
            e["pesos"][chk[5:]] = val
        elif chk.startswith("estado "):
            e["estados"][chk[7:]] = val
        elif chk.startswith("nota "):
            e.setdefault("notas_intermedias", {}).setdefault(chk[5:], {})["nota"] = val
        elif chk.startswith("rawgrademax "):
            e.setdefault("notas_intermedias", {}).setdefault(chk[12:], {})["rango_max_usuario"] = val
        elif chk.startswith("aggregationcoef2 persistido "):
            e.setdefault("pesos_persistidos_tras_normalizar", {})[chk[len("aggregationcoef2 persistido "):]] = val
        elif chk == "keephigh tras guardar":
            e["conservar_mayores_persistido"] = val
        else:
            raise ValueError((rid, chk))
    if not e["pesos"]:
        del e["pesos"]
    if not e["estados"]:
        del e["estados"]
    return e


def notas_de(G, rid):
    return [r[5] for r in G.by_id[rid] if r[5]]


def mk(G, cid, fuente, tipo, grupo, titulo, entrada, esperado, div=None, notas=None, rids=None, ejecutado=True,
       estado=None, conf_orig=None):
    rids = rids or [cid]
    ev = []
    for r in rids:
        ev += G.evidencia(r)
    ob = base_id(fuente)
    marca = MARCA.get(ob)
    if estado is None:
        estado = "no_ejecutado" if not ejecutado else ("corregido_tras_observar" if marca == "corregido" else "observado_coincide")
    if conf_orig is None:
        conf_orig = CONF.get(ob)
    if not ejecutado:
        conf = "baja"
    elif estado == "corregido_tras_observar" or conf_orig == "B":
        conf = "media"
    else:
        conf = "alta"
    c = {"id": cid, "fuente": fuente, "tipo": tipo, "grupo": grupo, "titulo": titulo, "ejecutado": ejecutado,
         "verificacion": {"estado": estado, "instancia": f"{INSTANCIA['producto']} {INSTANCIA['version']}" if ejecutado else None},
         "confianza": conf, "confianza_original": conf_orig, "divergencia_moodle": div,
         "notas": (notas or []) + ([n for n in notas_de(G, rids[0]) if "solo informativo" not in n] if ejecutado and tipo == "agregacion" else []),
         "entrada": entrada, "esperado": esperado}
    if ev:
        c["evidencia"] = ev
    return c


def build(G):
    cases = []
    abc = {"A": A(8), "B": A(15, 20), "C": A(30, 50)}
    four = {"A": A(4), "B": A(12, 20), "C": A(40, 50), "D": A(100, 100)}

    def agg(cid, spec, titulo, grupo="agregacion", div=None, notas=None, opciones=None, fuente=None, rid=None, estado=None):
        rid = rid or cid
        ent = {"arbol": build_tree(spec)}
        if opciones:
            ent["opciones_sitio"] = opciones
        cases.append(mk(G, cid, fuente or base_id(cid), "agregacion", grupo, titulo, ent, agg_esperado(G, rid), div, notas,
                        rids=[rid], estado=estado))

    # -------------------------------------------------------------- media, ponderadas, extra
    agg("GC-01", {"root": {"agg": "MEAN"}, "items": abc}, "Media simple de 3 items con maximos distintos")
    agg("GC-02a", {"root": {"agg": "MEAN", "only": 1}, "items": {"A": A(8), "B": A(None), "C": A(6)}}, "Media: vacio excluido (solo calificados)")
    agg("GC-02b", {"root": {"agg": "MEAN", "only": 0}, "items": {"A": A(8), "B": A(None), "C": A(6)}}, "Media: vacio cuenta como 0")
    agg("GC-03(only=1)", {"root": {"agg": "MEAN", "only": 1}, "items": {"A": A(None), "B": A(None), "C": A(None)}}, "Media con todos vacios (solo calificados) => null", fuente="GC-03")
    agg("GC-03(only=0)", {"root": {"agg": "MEAN", "only": 0}, "items": {"A": A(None), "B": A(None), "C": A(None)}}, "Media con todos vacios (vacio=0) => null, no 0", fuente="GC-03")
    agg("GC-04", {"root": {"agg": "MEAN"}, "items": {"S": {"max": 100, "min": 20, "g": 60}, "T": A(10)}}, "Normalizacion con grademin distinto de 0")
    agg("GC-05", {"root": {"agg": "MEAN", "min": 10, "max": 60}, "items": {"A": A(8), "B": A(6)}}, "Rango de la categoria 10..60")
    agg("GC-06", {"root": {"agg": "WM"}, "items": {"A": A(8, 10, coef=3), "B": A(15, 20, coef=2), "C": A(6, 10, coef=0)}}, "Media ponderada con peso 0")
    agg("GC-07", {"root": {"agg": "WM"}, "items": {"A": A(8, 10, coef=0), "B": A(15, 20, coef=0)}}, "Media ponderada con todos los pesos 0 => null")
    agg("GC-08", {"root": {"agg": "SWM"}, "items": abc}, "Ponderada simple (peso = maximo del item)")
    agg("GC-09a", {"root": {"agg": "SWM"}, "items": {"A": A(8), "B": A(15, 20), "E": A(5, 10, coef=1)}}, "Ponderada simple con credito extra")
    agg("GC-09b", {"root": {"agg": "SWM"}, "items": {"A": A(10), "B": A(20, 20), "E": A(5, 10, coef=1)}}, "Ponderada simple: extra recortado al maximo (100)")
    agg("GC-10a", {"root": {"agg": "ECM"}, "items": {"A": A(6), "B": A(12, 20), "E": A(5, 10, coef=1)}}, "Media con credito extra (multiplicador 1)")
    agg("GC-10b", {"root": {"agg": "ECM"}, "items": {"A": A(6), "B": A(12, 20), "E": A(5, 10, coef=0.5)}}, "Media con credito extra (multiplicador 0.5)")
    agg("GC-11", {"root": {"agg": "ECM"}, "items": {"A": A(9), "B": A(19, 20), "E": A(10, 10, coef=1)}}, "Media con extra: peso reportado del extra recortado (0.075)")
    agg("GC-12a", {"root": {"agg": "MEDIAN"}, "items": four}, "Mediana de 4 items (promedia los 2 centrales)")
    d3 = dict(four)
    d3.pop("D")
    agg("GC-12b", {"root": {"agg": "MEDIAN"}, "items": d3}, "Mediana de 3 items")
    agg("GC-12c", {"root": {"agg": "MIN"}, "items": four}, "Minimo")
    agg("GC-12d", {"root": {"agg": "MAX"}, "items": four}, "Maximo")
    agg("GC-13a", {"root": {"agg": "MODE"}, "items": {"A": A(8), "B": A(16, 20), "C": A(6)}}, "Moda con un valor repetido")
    agg("GC-13b", {"root": {"agg": "MODE"}, "items": {"A": A(6), "B": A(12, 20), "C": A(8), "D": A(16, 20)}}, "Moda con empate => el mayor valor")
    agg("GC-13c", {"root": {"agg": "MODE"}, "items": {"A": A(2), "B": A(5), "C": A(9)}}, "Moda sin repetidos => el mayor")

    # -------------------------------------------------------------- limites (drop/keep)
    agg("GC-14a", {"root": {"agg": "MEAN", "droplow": 1}, "items": four}, "Descartar la nota mas baja (droplow=1)")
    div_keep = divergencia(
        "NO_COPIAR", "media",
        "keephigh (conservar las N mayores) esta forzado a 0 en la configuracion por defecto de Moodle 5.0: la fila guardada con keephigh=2 se ignora SILENCIOSAMENTE en cada calculo (apply_forced_settings se invoca al calcular).",
        "Si la funcionalidad existe, aplicarla; si no existe, rechazar la configuracion (422). Nunca aceptar un ajuste y no honrarlo.",
        "Un ajuste aceptado y no aplicado produce notas que el docente no espera. El algoritmo en si es correcto (ver GC-14b-noforce).",
        esperado_recomendado={"total": {"nota": 90}, "estados": {"A": "dropped", "B": "dropped", "C": "used", "D": "used"}})
    agg("GC-14b(default)", {"root": {"agg": "MEAN", "keephigh": 2}, "items": four}, "keephigh=2 con la configuracion por defecto de Moodle (ignorado)", div=div_keep,
        opciones={"conservar_mayores_habilitado": False}, fuente="GC-14b")
    agg("GC-14b-noforce", {"root": {"agg": "MEAN", "keephigh": 2}, "items": four}, "keephigh=2 con la opcion habilitada (algoritmo de referencia)",
        opciones={"conservar_mayores_habilitado": True}, fuente="GC-14b", estado="observado_coincide",
        notas=["Se obtuvo desactivando el forzado SOLO en memoria del proceso PHP; es el comportamiento de referencia del algoritmo."])
    agg("GC-14c", {"root": {"agg": "MEAN", "droplow": 1, "keephigh": 2}, "items": four}, "droplow y keephigh a la vez: keephigh se pone a 0 al guardar",
        opciones={"conservar_mayores_habilitado": False})
    div_tie = divergencia(
        "NO_COPIAR", "baja",
        "Con empate de valor normalizado entre un item descartado y uno conservado, Moodle reporta el descartado como 'unknown' (array_diff compara valores, no claves). La nota total es correcta.",
        "Marcar 'dropped' por identidad de item, no por valor.",
        "Es un defecto latente; el alumno no ve 'dropped' en el item realmente descartado.",
        esperado_recomendado={"total": {"nota": 70}, "estados": {"A": "used", "B": "dropped", "C": "used"}, "pesos": {"B": 0}})
    agg("GC-15a", {"root": {"agg": "MEAN", "droplow": 1}, "items": {"A": A(5), "B": A(10, 20), "C": A(9)}}, "Empate en droplow: se descarta el de mayor maximo (MEAN)", div=div_tie)
    agg("GC-15b", {"root": {"agg": "SWM", "droplow": 1}, "items": {"A": A(5), "B": A(10, 20), "C": A(9)}}, "Empate en droplow: se descarta el de mayor maximo (ponderada simple)", div=div_tie)
    agg("GC-16a", {"root": {"agg": "MEAN", "droplow": 1, "only": 0}, "items": {"A": A(10), "B": A(None), "C": A(5)}}, "droplow con vacio contado como 0 (se descarta el vacio)")
    agg("GC-16b", {"root": {"agg": "MEAN", "droplow": 1, "only": 1}, "items": {"A": A(10), "B": A(None), "C": A(5)}}, "droplow con vacio excluido (se descarta C)")
    agg("GC-17", {"root": {"agg": "SWM", "droplow": 1}, "items": {"A": A(2), "B": A(6), "E": A(1, 10, coef=1)}}, "droplow no descarta items de credito extra")
    agg("GC-17b", {"root": {"agg": "MEAN", "droplow": 5}, "items": four}, "droplow >= numero de items => null")

    # -------------------------------------------------------------- natural
    agg("GC-18", {"root": {"agg": "SUM"}, "items": abc}, "Natural: suma de puntos")
    agg("GC-19a", {"root": {"agg": "SUM", "only": 1}, "items": {"A": A(8), "B": A(None, 20), "C": A(30, 50)}}, "Natural solo calificados: rango por usuario 60, maximo del item 80")
    agg("GC-19b", {"root": {"agg": "SUM", "only": 0}, "items": {"A": A(8), "B": A(None, 20), "C": A(30, 50)}}, "Natural con vacio=0: rango por usuario 80")
    agg("GC-20a", {"root": {"agg": "SUM", "droplow": 1}, "items": {"A": A(3), "B": A(7), "C": A(9)}}, "Natural con droplow homogeneo")
    agg("GC-20b", {"root": {"agg": "SUM", "droplow": 1}, "items": {"A": A(3), "B": A(7, 20), "C": A(9)}}, "Natural con droplow no homogeneo: droplow ignorado")
    agg("GC-21a", {"root": {"agg": "SUM"}, "items": {"A": A(8, 10, w2=0.5, ov=1), "B": A(15, 20), "C": A(30, 50)}}, "Natural con un peso sobrescrito")
    agg("GC-21b", {"root": {"agg": "SUM"}, "items": {"A": A(8, 10, w2=0.8, ov=1), "B": A(15, 20, w2=0.6, ov=1), "C": A(30, 50)}}, "Natural: pesos sobrescritos que suman >1 se normalizan",
        div=divergencia("NO_COPIAR", "media",
                        "La normalizacion REESCRIBE en BD los pesos sobrescritos introducidos (aggregationcoef2 .8/.6 pasan a .57143/.42857).",
                        "Conservar la entrada del docente tal cual y calcular los pesos efectivos aparte (campo derivado).",
                        "Mutar la entrada al calcular impide reproducir/auditar y rompe la idempotencia del recalculo.",
                        esperado_recomendado={"pesos": {"A": 0.57143, "B": 0.42857, "C": 0}, "pesos_persistidos_tras_normalizar": "no se modifican (A=.8, B=.6)"}))
    agg("GC-22", {"root": {"agg": "SUM"}, "cats": {"Sub": {"agg": "SUM"}}, "items": {"A": A(8, 10, cat="Sub"), "B": A(None, 10, cat="Sub"), "D": A(40, 50)}}, "Natural anidado: rango por usuario vs maximo del item")
    agg("GC-23a", {"root": {"agg": "SUM"}, "items": {"A": A(6), "B": A(15, 20), "E": A(5, 10, coef=1)}}, "Natural con item de credito extra")
    agg("GC-23b", {"root": {"agg": "SUM"}, "items": {"A": A(10), "B": A(20, 20), "E": A(5, 10, coef=1)}}, "Natural: extra acotado al maximo")
    agg("GC-24", {"root": {"agg": "SUM"}, "items": {"S": {"scale": "1,2,3,4,5", "g": 3}, "A": A(8)}}, "Natural con item de escala (cuenta su maximo 5)")
    agg("GC-25", {"root": {"agg": "SUM"}, "cats": {"Cat1": {"agg": "MEAN", "max": 100}}, "items": {"A": A(8, 10, cat="Cat1"), "B": A(15, 20, cat="Cat1"), "D": A(40, 50)}}, "Natural con subcategoria de media")

    # -------------------------------------------------------------- excluidos / jerarquia
    agg("GC-26a", {"root": {"agg": "MEAN"}, "items": {"A": A(8), "B": A(15, 20, ex=1), "C": A(6)}}, "Nota excluida en media",
        div=divergencia("NO_COPIAR", "baja",
                        "Una nota excluida se reporta con aggregationstatus='dropped' (no existe 'excluded' en la columna).",
                        "Estado propio 'excluded' distinto de 'dropped'.",
                        "Excluir (decision manual del docente) y descartar (regla automatica droplow) son conceptos distintos para el alumno y para auditoria.",
                        esperado_recomendado={"estados": {"B": "excluded"}}))
    agg("GC-26b", {"root": {"agg": "SUM"}, "items": {"A": A(8), "B": A(15, 20, ex=1), "C": A(30, 50)}}, "Nota excluida en natural: rango por usuario 60, maximo item 80")
    agg("GC-27", {"root": {"agg": "WM"}, "cats": {"Cat1": {"agg": "MEAN", "max": 100, "coef": 2}}, "items": {"A": A(8, 10, cat="Cat1"), "B": A(15, 20, cat="Cat1"), "D": A(40, 50, coef=1)}}, "Ponderada con subcategoria de media")

    # ============================================================== RAW -> FINAL (R) y API (U)
    def item_valor(mx=10, mn=0):
        return {"tipo_nota": "valor", "min": mn, "max": mx}

    def stepcase(cid, fuente, tipo, grupo, titulo, entrada, st, div=None, notas=None, rids=None, **kw):
        cases.append(mk(G, cid, fuente, tipo, grupo, titulo, entrada, {"comprobaciones": st.comps}, div, notas,
                        rids=rids or [cid], **kw) | {"pasos": st.pasos})

    pub = lambda s, raw, mx=10, mn=0: s.p("publicar_nota_actividad", item="Q", raw=raw, rango_raw={"min": mn, "max": mx})

    # R-01..R-04 comparten escenario (ver script)
    s = Steps("R-01"); pub(s, 8); s.p("recalcular_curso").c("R-01|final", "nota final", G.O("R-01", "final"))
    stepcase("R-01", "R-01", "raw_a_final", "raw_a_final", "Sin reescalado: raw 8 sobre 0..10", {"item": {"clave": "Q", **item_valor()}}, s)
    s = Steps("R-02"); pub(s, 8); s.p("recalcular_curso").p("cambiar_item", item="Q", max=20).p("recalcular_curso")
    s.c("R-02|final tras 0..10 -> 0..20 + regrade", "nota final tras ampliar el maximo del item (reescala raw)", G.O("R-02", "final tras 0..10 -> 0..20 + regrade"))
    stepcase("R-02", "R-02", "raw_a_final", "raw_a_final", "Item pasa a 0..20: raw se reescala", {"item": {"clave": "Q", **item_valor()}}, s,
             notas=["Salvo modulos con rescale_activity_grades (assign): en ese caso el libro no reescala."])
    s = Steps("R-03"); pub(s, 8); s.p("recalcular_curso").p("cambiar_item", item="Q", max=20).p("cambiar_item", item="Q", mult=0.5, plus=2).p("recalcular_curso")
    s.c("R-03|final (mult .5, plus 2)", "nota final = raw reescalado*mult+plus", G.O("R-03", "final (mult .5, plus 2)"))
    stepcase("R-03", "R-03", "raw_a_final", "raw_a_final", "multfactor 0.5 y plusfactor 2", {"item": {"clave": "Q", **item_valor()}}, s)
    s = Steps("R-04"); pub(s, 8); s.p("recalcular_curso").p("cambiar_item", item="Q", max=20).p("cambiar_item", item="Q", mult=2, plus=0).p("recalcular_curso")
    s.c("R-04|final (mult 2) acotado", "nota final acotada al maximo", G.O("R-04", "final (mult 2) acotado"))
    stepcase("R-04", "R-04", "raw_a_final", "raw_a_final", "multfactor 2: resultado acotado a grademax", {"item": {"clave": "Q", **item_valor()}}, s)
    s = Steps("R-05"); pub(s, 8); s.p("cambiar_item", item="Q", min=5, max=5, mult=1, plus=0).p("recalcular_curso")
    s.c("R-05|final con grademin=grademax=5", "nota final con min=max", G.O("R-05", "final con grademin=grademax=5"))
    stepcase("R-05", "R-05", "raw_a_final", "raw_a_final", "grademin = grademax => devuelve grademax", {"item": {"clave": "Q", **item_valor()}}, s)
    s = Steps("R-05b"); pub(s, 8); s.p("cambiar_item", item="Q", min=10, max=5, mult=1, plus=0).p("recalcular_curso")
    s.c("R-05b|final con grademax<grademin", "nota final con max<min", G.O("R-05b", "final con grademax<grademin"))
    stepcase("R-05b", "R-05", "raw_a_final", "raw_a_final", "grademax < grademin => null", {"item": {"clave": "Q", **item_valor()}}, s)
    s = Steps("R-06")
    for raw in ("3.6", "2.4", "2.5", "7", "0.2"):
        s.p("publicar_nota_actividad", item="Q", raw=conv(raw), rango_raw={"min": 1, "max": 5})
        s.c(f"R-06|raw {raw}", f"nota final (escala 1..5) con raw {raw}", G.O("R-06", f"raw {raw}"))
    stepcase("R-06", "R-06", "raw_a_final", "raw_a_final", "Escala 1..5: redondeo y acotado", {"item": {"clave": "Q", "tipo_nota": "escala", "escala": ["1", "2", "3", "4", "5"], "min": 1, "max": 5}}, s)
    s = Steps("R-07"); pub(s, 8); s.p("recalcular_curso").p("cambiar_item", item="Q", max=20)
    s.p("reescalar_notas_existentes", item="Q", de={"min": 0, "max": 10}, a={"min": 0, "max": 20})
    s.c("R-07|rescale 0..10->0..20 (raw 8)", "nota final tras reescalar manteniendo porcentaje", G.O("R-07", "rescale 0..10->0..20 (raw 8)"))
    s.p("reescalar_notas_existentes", item="Q", de={"min": 0, "max": 100}, a={"min": 0, "max": 1})
    s.c("R-07|0..100 -> 0..1 rechazado (newrange<=1)", "reescalar a un rango <= 1 se acepta", G.O("R-07", "0..100 -> 0..1 rechazado (newrange<=1)"))
    stepcase("R-07", "R-07", "raw_a_final", "raw_a_final", "Reescalar notas existentes manteniendo porcentaje", {"item": {"clave": "Q", **item_valor()}}, s,
             notas=["Precondicion: el item debe tener ya el nuevo grademax antes de reescalar (orden de pasos significativo)."])
    s = Steps("R-08"); pub(s, 8); s.p("recalcular_curso").p("sobrescribir_nota_final", item="Q", valor=9).p("recalcular_curso")
    s.c("R-08|previo: final override=9, overridden>0", "final y marca de sobrescrita antes del nuevo envio", dict(zip(("final", "sobrescrita"), (conv(x) if i == 0 else bool(int(x)) for i, x in enumerate(G.O("R-08", "previo: final override=9, overridden>0", raw=True).split("/"))))))
    pub(s, 5); s.p("recalcular_curso")
    s.c("R-08|rawgrade tras nuevo envio", "raw guardado tras nuevo envio del modulo", G.O("R-08", "rawgrade tras nuevo envio"))
    s.c("R-08|finalgrade sigue 9", "la nota final sobrescrita no cambia", G.O("R-08", "finalgrade sigue 9"))
    stepcase("R-08", "R-08", "raw_a_final", "raw_a_final", "Nota final sobrescrita sobrevive a un nuevo raw", {"item": {"clave": "Q", **item_valor()}}, s)
    # el primer comprobante de R-08 es "9/1" (final/sobrescrita): ya tipado como cadena

    # ---- U: contrato grade_update
    CODE = {0: "OK", 1: "FALLO_ACTUALIZACION", 2: "ITEM_MULTIPLE", 4: "ITEM_BLOQUEADO"}
    ret = lambda rid, chk: {"resultado": CODE[G.O(rid, chk)], "codigo_moodle": G.O(rid, chk)}
    s = Steps("U-01"); pub(s, 8)
    s.c("U-01|retorno grade_update crear item", "resultado de publicar nota creando el item", ret("U-01", "retorno grade_update crear ítem"))
    s.c("U-01|raw/rawmin/rawmax", "raw/rawmin/rawmax guardados", dict(zip(("raw", "rawmin", "rawmax"), map(conv, G.O("U-01", "raw/rawmin/rawmax", raw=True).split("/")))))
    s.c("U-01|item marca needsupdate=1 (item sucio)", "item marcado como pendiente de recalculo", G.O("U-01", "ítem marca needsupdate=1 (ítem sucio)"))
    stepcase("U-01", "U-01", "api_publicacion", "api_publicacion", "Publicar nota crea el item y lo marca sucio", {"item": {"clave": "Q", "creacion_implicita": True, **item_valor()}}, s)
    s = Steps("U-02"); s.p("publicar_nota_actividad", item="Q", raw=15, rango_raw={"min": 0, "max": 20}).p("recalcular_curso")
    s.p("publicar_nota_actividad", item="Q", raw=15, rango_raw={"min": 0, "max": 20}, nota="repeticion identica")
    s.c("U-02|repetir sin cambios: sin historial nuevo", "filas de historial anadidas por la repeticion", G.O("U-02", "repetir sin cambios: sin historial nuevo"),
        nota_medicion="La comprobacion global sobre la tabla de historial es no determinista en una instancia compartida; el valor 0 se obtuvo re-ejecutando el caso en aislamiento.")
    s.c("U-02|timemodified sin cambio", "timemodified igual al previo", "igual_al_previo")
    G.get("U-02", "timemodified sin cambio")
    s.c("U-02|retorno", "resultado de la repeticion", ret("U-02", "retorno"))
    stepcase("U-02", "U-02", "api_publicacion", "api_publicacion", "Repetir la misma nota no escribe historial", {"item": {"clave": "Q", **item_valor(20)}}, s,
             notas=["Hallazgo: la fila 'repetir sin cambios: sin historial nuevo' fallo (4 filas) en la ejecucion completa y pasa (0) en aislamiento; la medicion es global sobre la tabla (probable escritura concurrente en la instancia compartida), no un fallo de Moodle."],
             estado="observado_coincide")
    s = Steps("U-03"); pub(s, 7); s.p("publicar_nota_actividad", item="Q", feedback="ok", raw=None, solo_feedback=True)
    s.c("U-03|rawgrade intacto", "raw no cambia al enviar solo feedback", G.O("U-03", "rawgrade intacto")); s.c("U-03|feedback", "feedback guardado", G.O("U-03", "feedback"))
    stepcase("U-03", "U-03", "api_publicacion", "api_publicacion", "Enviar solo feedback no toca el raw", {"item": {"clave": "Q", **item_valor()}}, s)
    s = Steps("U-04"); pub(s, 7); s.p("publicar_nota_actividad", item="Q", raw=None, rango_raw=None)
    s.c("U-04|finalgrade null", "nota final tras raw null explicito", G.O("U-04", "finalgrade null")); s.c("U-04|timemodified null", "timemodified de la celda", G.O("U-04", "timemodified null"))
    stepcase("U-04", "U-04", "api_publicacion", "api_publicacion", "rawgrade=null explicito borra la nota", {"item": {"clave": "Q", **item_valor()}}, s)
    s = Steps("U-05"); s.p("publicar_nota_actividad", item="Q", raw=5, crear_con_tipo_nota="ninguna")
    s.c("U-05|retorno", "resultado", ret("U-05", "retorno")); s.c("U-05|item no creado", "el item existe tras la llamada", G.O("U-05", "ítem no creado"))
    stepcase("U-05", "U-05", "api_publicacion", "api_publicacion", "gradetype NONE no crea item", {"item": {"clave": "Q", "tipo_nota": "ninguna"}}, s)
    s = Steps("U-06"); pub(s, 5); s.p("recalcular_curso").p("bloquear_item", item="Q", despues_de_recalcular=True)
    s.c("U-06|set_locked ok tras regrade", "el bloqueo se acepta tras recalcular", G.O("U-06", "set_locked ok tras regrade"))
    pub(s, 6)
    s.c("U-06|retorno (ITEM_LOCKED=4)", "publicar sobre item bloqueado", ret("U-06", "retorno (ITEM_LOCKED=4)")); s.c("U-06|nota no cambia", "raw tras el intento", G.O("U-06", "nota no cambia"))
    stepcase("U-06", "U-06", "api_publicacion", "api_publicacion", "Item bloqueado rechaza publicaciones", {"item": {"clave": "Q", **item_valor()}}, s,
             notas=["Moodle difiere el bloqueo si el item esta sucio (ver G-04); el test debe recalcular antes de bloquear."])
    s = Steps("U-07"); pub(s, 5); s.p("recalcular_curso").p("bloquear_celda", item="Q", usuario="u1")
    s.p("publicar_notas_lote", item="Q", notas=[{"usuario": "u1", "raw": 9}, {"usuario": "u2", "raw": 4}])
    s.c("U-07|retorno (GRADE_UPDATE_FAILED=1)", "resultado del lote", ret("U-07", "retorno (GRADE_UPDATE_FAILED=1)"))
    s.c("U-07|la otra celda si se aplica", "raw de u2", G.O("U-07", "la otra celda sí se aplica")); s.c("U-07|celda bloqueada intacta", "raw de u1", G.O("U-07", "celda bloqueada intacta"))
    stepcase("U-07", "U-07", "api_publicacion", "api_publicacion", "Lote con una celda bloqueada: aplica el resto y devuelve fallo", {"item": {"clave": "Q", **item_valor()}}, s, rids=["U-07"])
    s = Steps("U-08"); s.p("publicar_notas_lote", item="Q", notas_con_clave_distinta_de_usuario=True)
    s.c("U-08|indice != userid: retorno", "resultado cuando la clave del lote no coincide con el userid", ret("U-08", "índice != userid: retorno"))
    stepcase("U-08", "U-08", "api_publicacion", "api_publicacion", "Lote con clave != userid se rechaza", {"item": {"clave": "Q", **item_valor()}}, s)
    s = Steps("U-09"); s.p("publicar_nota_actividad", item="Q", raw=3, crear_item={"tipo_nota": "escala", "escala": ["1", "2", "3", "4", "5"], "max_indicado": 100})
    s.c("U-09|grademax/min", "max/min del item creado como escala (el max indicado se ignora)", dict(zip(("max", "min"), map(conv, G.O("U-09", "grademax/min", raw=True).split("/")))))
    stepcase("U-09", "U-09", "api_publicacion", "api_publicacion", "Item de escala fija max/min por la escala", {"item": {"clave": "Q", "tipo_nota": "escala", "escala": ["1", "2", "3", "4", "5"]}}, s)
    s = Steps("U-10"); pub(s, 3); s.p("borrar_item_via_api", item="Q")
    s.c("U-10|retorno", "resultado del borrado", ret("U-10", "retorno")); s.c("U-10|item borrado", "el item existe", G.O("U-10", "ítem borrado"))
    s.p("borrar_item_via_api", item="Q"); s.c("U-10|borrar inexistente: retorno", "borrar un item inexistente", ret("U-10", "borrar inexistente: retorno"))
    stepcase("U-10", "U-10", "api_publicacion", "api_publicacion", "Borrado por API e idempotencia", {"item": {"clave": "Q", **item_valor()}}, s)
    s = Steps("U-11"); pub(s, 3); s.p("recalcular_curso").p("bloquear_celda", item="Q", usuario="u1").p("reset_notas_item", item="Q")
    s.c("U-11|retorno", "resultado del reset", ret("U-11", "retorno")); s.c("U-11|celdas restantes", "celdas tras reset (incluso bloqueadas)", G.O("U-11", "celdas restantes"))
    stepcase("U-11", "U-11", "api_publicacion", "api_publicacion", "Reset de notas elimina tambien celdas bloqueadas", {"item": {"clave": "Q", **item_valor()}}, s)
    s = Steps("U-12"); pub(s, 3); s.p("duplicar_item_en_bd", item="Q")
    s.p("publicar_nota_actividad", item="Q", raw=3)
    s.c("U-12|retorno (MULTIPLE=2)", "resultado ante items duplicados", ret("U-12", "retorno (MULTIPLE=2)"))
    stepcase("U-12", "U-12", "api_publicacion", "api_publicacion", "Dos items con la misma clave de actividad => error MULTIPLE", {"item": {"clave": "Q", **item_valor()}}, s,
             div=divergencia("NO_COPIAR", "baja", "El esquema permite items duplicados para la misma (modulo, instancia, itemnumber) y la API lo detecta en tiempo de ejecucion.",
                             "Restriccion UNIQUE (curso, tipo, modulo, instancia, numero_item) en BD; el estado es inalcanzable.", "Un invariante se garantiza mejor con una restriccion de BD."))
    s = Steps("U-13"); s.p("publicar_nota_actividad", item="Q", raw=4, fecha_calificada=1700000000, fecha_envio=1700000100, crear_item=item_valor())
    s.c("U-13|timemodified=dategraded / timecreated=datesubmitted", "timemodified/timecreated de la celda", dict(zip(("timemodified", "timecreated"), map(conv, G.O("U-13", "timemodified=dategraded / timecreated=datesubmitted", raw=True).split("/")))))
    stepcase("U-13", "U-13", "api_publicacion", "api_publicacion", "Fechas de calificacion/envio del modulo se respetan", {"item": {"clave": "Q", **item_valor()}}, s)

    # ============================================================== FORMULAS (F)
    def fcase(cid, items, formula, fuente=None, fmax=100, extra=None, div=None, notas=None, esperado=None):
        ent = {"items": [{"clave": k, "idnumber": k, "min": 0, "max": o["max"], "nota": o["g"]} for k, o in items.items()],
               "formula": {"item": "F", "max": fmax, "expresion": formula}}
        cases.append(mk(G, cid, fuente or base_id(cid), "formula", "formula", extra or "", ent, esperado, div, notas, rids=[cid]))

    fo = lambda rid, extra=None: {"nota_formula": G.O(rid, "F final"), **(extra or {})}
    fcase("F-01a", {"A": A(40, 100), "B": A(None, 100)}, "=[[A]]+[[B]]", esperado=fo("F-01a"), extra="Variable vacia cuenta como 0 si hay otra con nota")
    fcase("F-01b", {"A": A(None, 100), "B": A(None, 100)}, "=[[A]]+[[B]]", esperado=fo("F-01b"), extra="Todas las variables vacias => null")
    fcase("F-02", {"A": A(80, 100)}, "=[[A]]*2", esperado=fo("F-02"), extra="Resultado acotado al maximo del item formula (100)")
    fcase("F-03", {"A": A(60, 100), "B": A(None, 100)}, "=([[A]]+[[B]])/2", esperado=fo("F-03"), extra="Vacio=0 en una media aritmetica")
    fcase("F-04a(B=0)", {"A": A(60, 100), "B": A(0, 100)}, "=[[A]]/[[B]]", fuente="F-04", esperado=fo("F-04a(B=0)", {"error_regrade_contiene": G.O("F-04a(B=0)", "errores regrade")}), extra="Division por cero => null y error de calculo")
    fcase("F-04b(B=null)", {"A": A(60, 100), "B": A(None, 100)}, "=[[A]]/[[B]]", fuente="F-04", esperado=fo("F-04b(B=null)"), extra="Division por variable vacia => null")
    fcase("F-05a", {"A": A(50, 100)}, "=if([[A]]>=50, 100, 0)", esperado=fo("F-05a"), extra="if: limite inclusivo")
    fcase("F-05b", {"A": A(49.99999, 100)}, "=if([[A]]>=50, 100, 0)", esperado=fo("F-05b"), extra="if: 49.99999 no alcanza 50")
    fcase("F-06", {"A": A(8, 10)}, "=round([[A]]/3, 1)", fmax=10, esperado=fo("F-06"), extra="round con decimales")
    fcase("F-07", {"A": A(9, 10), "B": A(6, 10), "C": A(None, 10)}, "=average([[A]],[[B]],[[C]])", fmax=10, esperado=fo("F-07"), extra="average trata el vacio como 0")
    # ciclo
    ent = {"items": [{"clave": "X", "idnumber": "X", "min": 0, "max": 100, "nota": None, "formula": "=[[Y]]"},
                     {"clave": "Y", "idnumber": "Y", "min": 0, "max": 100, "nota": None, "formula": "=[[X]]"}]}
    esp = {"guardar_formula_aceptado": [G.O("F-08/G-03", "set_calculation X (devuelve)"), G.O("F-08/G-03", "set_calculation Y (devuelve)")],
           "recalculo_devuelve_errores": G.O("F-08/G-03", "regrade devuelve array de errores"),
           "items_con_error": ["X", "Y"] if G.O("F-08/G-03", "errores incluyen X e Y") else None,
           "pendiente_de_recalculo": {"X": bool(G.O("F-08/G-03", "needsupdate X")), "Y": bool(G.O("F-08/G-03", "needsupdate Y"))},
           "notas_finales": {"X": G.O("F-08/G-03", "final X"), "Y": G.O("F-08/G-03", "final Y")},
           "mensaje_error_empieza_por": G.O("F-08/G-03", "mensaje", raw=True)}
    cases.append(mk(G, "F-08", "F-08/G-03", "formula", "formula", "Ciclo X<->Y entre formulas", ent, esp,
                    divergencia("NO_COPIAR", "alta",
                                "Moodle acepta guardar formulas ciclicas; el ciclo solo aparece al recalcular (error 'Error in the calculation of grade item X.' por item, ambos quedan needsupdate=1 indefinidamente).",
                                "Detectar ciclos al guardar la formula (grafo de dependencias) y rechazar con 422 indicando la ruta del ciclo.",
                                "Un estado con ciclo deja el libro permanentemente sucio y silencioso para el docente; es evitable validando al escribir.",
                                esperado_recomendado={"guardar_formula_aceptado": [False, False], "error_validacion": "CICLO_DE_FORMULAS"}),
                    ["Cubre tambien el caso G-03 (mismo escenario)."], rids=["F-08/G-03"]))
    for cid, chk, exp_code in (("F-09", "validate_formula(auto-ref)", "AUTORREFERENCIA"), ("F-10", "validate_formula(inexistente)", "VARIABLE_INEXISTENTE")):
        expr = "=[[F]]+1" if cid == "F-09" else "=[[inexistente]]"
        valor = G.O(cid, chk, raw=True)
        cases.append(mk(G, cid, cid, "formula", "formula", "Validacion de formula: " + exp_code.lower(),
                        {"items": [{"clave": "F", "idnumber": "F", "min": 0, "max": 100, "nota": None}], "formula": {"item": "F", "max": 100, "expresion": expr}},
                        {"valida": False},
                        divergencia("NO_COPIAR", "media",
                                    f"validate_formula() devuelve true o el STRING '{valor}' (nunca false); mismo mensaje generico para autorreferencia y variable inexistente. En PHP el string es truthy.",
                                    "Resultado estructurado {valida:boolean, errores:[{codigo, variable}]}",
                                    "Contrato ambiguo y trampa de truthiness; el codigo de error distingue la causa.",
                                    esperado_recomendado={"valida": False, "codigo_error": exp_code}),
                        [f"Retorno observado de Moodle: '{valor}'. El esperado neutral es solo 'valida=false'."], rids=[cid]))

    # ============================================================== DISPLAY (D)
    def dcase(cid, item, rows, letras="por_defecto_sitio", titulo="", notas=None):
        cons = []
        for k, (check, valor, fmt, dec) in enumerate(rows, 1):
            x = {"id": f"{cid}.{k}", "origen": f"{cid}|{check}", "valor": valor, "formato": fmt,
                 "salida": G.O(cid, check, raw=True)}
            if dec is not None:
                x["decimales"] = dec
            cons.append(x)
        cases.append(mk(G, cid, cid, "visualizacion", "visualizacion", titulo, {"item": item, "letras": letras},
                        {"formateos": cons}, None, notas, rids=[cid]))

    dcase("D-01", item_valor(100), [("REAL dec=2", 71.666667, "REAL", 2), ("REAL dec=1", 71.666667, "REAL", 1), ("REAL dec=0", 71.666667, "REAL", 0)], titulo="Formato REAL con decimales")
    dcase("D-02", item_valor(80), [("PERCENTAGE 53/80", 53, "PERCENTAGE", None), ("PERCENTAGE dec=0", 53, "PERCENTAGE", 0)], titulo="Formato porcentaje (item 0..80)")
    # D-02 min==max se anade con item distinto
    cases[-1]["entrada"]["comprobacion_extra_item"] = {"item": item_valor(5, 5), "valor": 5, "formato": "PERCENTAGE",
                                                           "salida": G.O("D-02", "PERCENTAGE min==max", raw=True), "origen": "D-02|PERCENTAGE min==max"}
    dcase("D-03", item_valor(100, 20), [("PERCENTAGE 60 en 20..100", 60, "PERCENTAGE", None)], titulo="Porcentaje respecto al rango (min 20)")
    vals = [100, 93, 92.99999, 90, 89.99999, 87, 83, 80, 77, 73, 70, 67, 60, 59.99999, 0]
    dcase("D-04", item_valor(100), [(f"LETTER {v}%", v, "LETTER", None) for v in vals], titulo="Letras por defecto: fronteras inclusivas por abajo")
    dcase("D-05", item_valor(20), [("REAL_LETTER 17.5/20", 17.5, "REAL_LETTER", None), ("LETTER_PERCENTAGE", 17.5, "LETTER_PERCENTAGE", None)], titulo="Formatos combinados")
    dcase("D-06", item_valor(20), [("null", None, "REAL", None)], titulo="Nota null se muestra como '-'")
    cases[-1]["entrada"]["comprobaciones_extra_item"] = [
        {"item": {"tipo_nota": "texto", "min": 0, "max": 20}, "valor": 5, "formato": "REAL", "salida": G.O("D-06", "TEXT", raw=True), "origen": "D-06|TEXT"},
        {"item": {"tipo_nota": "ninguna", "min": 0, "max": 20}, "valor": 5, "formato": "REAL", "salida": G.O("D-06", "NONE", raw=True), "origen": "D-06|NONE"}]
    dcase("D-07", {"tipo_nota": "escala", "escala": ["No cumple", "Parcial", "Cumple"], "min": 1, "max": 3},
          [("REAL 2", 2, "REAL", None), ("REAL 3.4", 3.4, "REAL", None), ("PERCENTAGE 2", 2, "PERCENTAGE", None)], titulo="Escala textual: redondeo y porcentaje")
    dcase("D-08", item_valor(100), [("LETTER 69.9%", 69.9, "LETTER", None), ("LETTER 95%", 95, "LETTER", None)],
          letras=[{"limite_inferior": 90, "letra": "Sobresaliente"}, {"limite_inferior": 70, "letra": "Notable"}, {"limite_inferior": 50, "letra": "Aprobado"}, {"limite_inferior": 0, "letra": "Suspenso"}],
          titulo="Letras personalizadas del curso")
    cases.append(mk(G, "D-09", "D-09", "visualizacion", "visualizacion", "Porcentaje y letra usan el rango del USUARIO (natural), no el del item",
                    {"arbol": build_tree({"root": {"agg": "SUM"}, "items": {"A": A(8), "B": A(None, 20), "C": A(30, 50)}}), "letras": "por_defecto_sitio"},
                    {"rango_max_usuario": G.O("D-09", "grademax de usuario"), "porcentaje_con_rango_usuario": G.O("D-09", "porcentaje con max usuario"),
                     "letra_con_rango_usuario": G.O("D-09", "LETTER con rango de usuario"), "formato_real_item_max_80": G.O("D-09", "REAL item (max 80)", raw=True)}, None, None, rids=["D-09"]))

    # ============================================================== VISIBILIDAD (V)
    vm = {"root": {"agg": "MEAN"}, "items": {"A": A(8, 10, hid=1), "B": A(15, 20), "C": A(30, 50)}}
    cases.append(mk(G, "V-01", "V-01", "visibilidad", "visibilidad", "Item oculto: tres modos de total (0 ocultar, 1 recalcular sin ocultos, 2 mostrar real)",
                    {"arbol": build_tree(vm), "modos_total_con_ocultos": {"0": "ocultar total", "1": "recalcular excluyendo ocultos", "2": "mostrar total real"}},
                    {"alumno_modo_0": {"total": G.O("V-01a", "total alumno (=0)")},
                     "alumno_modo_1": {"total": G.O("V-01b", "total recalculado sin A (=1)"), "estados": {"A": G.O("V-01b", "estado A en vista")},
                                       "pesos": {"B": G.O("V-01b", "peso B en vista"), "C": G.O("V-01b", "peso C en vista")}},
                    "alumno_modo_2": {"total": G.O("V-01c", "total real (=2)")}, "profesor": {"total_almacenado": G.O("V-01d", "profesor: valor almacenado")}},
                    None, ["La regla de recalculo 'sin ocultos' vive en el informe (grade/report/lib.php), no en grade_category; el script la reimplementa."],
                    rids=["V-01a", "V-01b", "V-01c", "V-01d"]))
    vn = {"root": {"agg": "SUM"}, "items": {"A": A(8, 10, hid=1), "B": A(15, 20), "C": A(30, 50)}}
    cases.append(mk(G, "V-02", "V-02", "visibilidad", "visibilidad", "Natural con item oculto: total y maximo recalculados",
                    {"arbol": build_tree(vn), "modos_total_con_ocultos": {"1": "recalcular excluyendo ocultos"}},
                    {"alumno_modo_1": {"total": G.O("V-02a", "total (=1)"), "max": G.O("V-02a", "max (=1)"), "pesos": {"B": G.O("V-02a", "peso B"), "C": G.O("V-02a", "peso C")},
                                       "estados": {"A": G.O("V-02a", "estado A")}}, "alumno_modo_0": {"total": G.O("V-02b", "total (=0)")}}, None, None, rids=["V-02a", "V-02b"]))
    cases.append(mk(G, "V-03", "V-03", "visibilidad", "visibilidad", "hidden como booleano o fecha futura",
                    {"item": {"hidden": "ahora+1h"}, "comprobaciones": ["is_hidden con T futuro", "is_hidden con T pasado", "is_hiddenuntil con T futuro", "is_hiddenuntil con 1"]},
                    {"is_hidden_T_futuro": G.O("V-03", "is_hidden() con T futuro"), "is_hidden_T_pasado": G.O("V-03", "is_hidden() con T pasado (sin guardar)"),
                     "is_hiddenuntil_T_futuro": G.O("V-03", "is_hiddenuntil()"), "is_hiddenuntil_flag_1": G.O("V-03", "is_hiddenuntil() con 1")}, None, None, rids=["V-03"]))
    names = [r[1] for r in G.by_id["V-04"]]
    t1 = int(re.search(r"celda=(\d+)", names[1]).group(1))
    t2 = int(re.search(r"celda=(\d+)", names[2]).group(1))

    def sym(x):
        x = int(x)
        return {1: "1", 0: "0", t1: "T1", t2: "T2"}[x]

    rows = []
    for k, r in enumerate(G.by_id["V-04"], 1):
        G.get("V-04", r[1])
        m = re.match(r"item=(\d+) celda=(\d+)", r[1])
        rows.append({"id": f"V-04.{k}", "origen": "V-04|item=%s celda=%s" % (sym(m.group(1)), sym(m.group(2))), "item_hidden": sym(m.group(1)), "celda_hidden": sym(m.group(2)), "hidden_efectivo": sym(r[3])})
    cases.append(mk(G, "V-04", "V-04", "visibilidad", "visibilidad", "Combinacion de hidden del item y de la celda (get_hidden)",
                    {"simbolos": {"0": "visible", "1": "oculto permanente", "T1": "oculto hasta T1", "T2": "oculto hasta T2 (T2>T1)"}},
                    {"combinaciones": rows}, None, ["Las marcas de tiempo del script (time()+1000/+5000) se normalizaron a simbolos T1<T2."], rids=["V-04"]))
    cases.append(mk(G, "V-05", "V-05", "visibilidad", "visibilidad", "Mostrar un hijo oculto no destapa el total de su categoria",
                    {"arbol": build_tree({"root": {"agg": "MEAN"}, "cats": {"Cat": {"agg": "MEAN", "max": 100}}, "items": {"A": A(8, 10, cat="Cat")}}),
                     "pasos": ["ocultar total de Cat", "ocultar A", "mostrar A (sin/ con cascada)", "mostrar Cat con cascada"]},
                    {"total_cat_oculto_previo": bool(G.O("V-05", "previo: cat oculta")),
                     "total_cat_oculto_tras_mostrar_A": bool(G.O("V-05", "tras A->set_hidden(0): ítem total de la cat sigue oculto (esperado original: visible)")),
                     "total_cat_oculto_tras_mostrar_A_con_cascada": bool(G.O("V-05", "A->set_hidden(0,true) tampoco")),
                     "total_cat_oculto_tras_mostrar_Cat_con_cascada": bool(G.O("V-05", "Cat->set_hidden(0,true) si limpia el total de la categoria"))},
                    divergencia("NO_COPIAR", "media",
                                "grade_item::set_hidden(0) sobre un hijo NO limpia 'hidden' del item total de su categoria (la rama MDL-21367 es un no-op).",
                                "Regla explicita y consistente: mostrar un hijo muestra sus ancestros (o decidir y documentar que no).",
                                "Comportamiento accidental; el esperado original ('visible') era la intencion.",
                                esperado_recomendado={"total_cat_oculto_tras_mostrar_A": False})))
    cases.append(mk(G, "V-07", "V-07", "visibilidad", "visibilidad", "Formula que depende de un item oculto: total desconocido en la vista",
                    {"arbol": build_tree({"root": {"agg": "MEAN"}, "items": {"A": A(8, 10, hid=1, idn="A"), "B": A(6, 10, idn="B"), "F": {"max": 100}}}),
                     "formula": {"item": "F", "expresion": "=[[A]]+[[B]]"}},
                    {"F_almacenado": G.O("V-07", "F almacenado incluye A (8+6)"), "F_en_unknowngrades": G.O("V-07", "F en unknowngrades")}, None,
                    ["Se observo F en 'unknowngrades' y no en 'altered' (no se recalcula sin A: se oculta)."], rids=["V-07"]))

    # ============================================================== RECALCULO (G)
    s = Steps("G-01"); s.p("recalcular_curso")
    s.c("G-01|total inicial", "total tras regrade completo", G.O("G-01", "total inicial"))
    s.p("actualizar_nota", item="A", usuario="u1", valor=9).p("regrade_incremental", desde_item="A", usuario="u1")
    s.c("G-01|regrade incremental devuelve true", "retorno del regrade incremental", G.O("G-01", "regrade incremental devuelve true"))
    s.c("G-01|total tras A=9", "total", G.O("G-01", "total tras A=9")); s.c("G-01|Cat1 tras A=9", "Cat1", G.O("G-01", "Cat1 tras A=9")); s.c("G-01|Cat2 intacta", "Cat2 no cambia", G.O("G-01", "Cat2 intacta"))
    s.c("G-01|ningun item queda con needsupdate", "items sucios tras el regrade", G.O("G-01", "ningún ítem queda con needsupdate"))
    s.c("G-01|timemodified Cat2 sin escritura", "Cat2 no se reescribe", "igual_al_previo")
    G.get("G-01", "timemodified Cat2 sin escritura"); G.get("G-01", "needsupdate antes del regrade (update_final_grade no marca)")
    stepcase("G-01", "G-01", "recalculo", "recalculo", "Regrade incremental: solo la rama afectada",
             {"arbol": build_tree({"root": {"agg": "SUM"}, "cats": {"Cat1": {"agg": "SUM"}, "Cat2": {"agg": "SUM"}}, "items": {"A": A(5, 10, cat="Cat1"), "B": A(5, 10, cat="Cat1"), "C": A(7, 10, cat="Cat2")}})}, s,
             notas=["update_final_grade NO marca needsupdate (estado observado antes del regrade: todo 0). El test debe ejecutar el camino incremental Y el completo y exigir el mismo resultado."])
    s = Steps("G-02"); s.p("recalcular_curso").p("marcar_sucio", item="_curso").p("actualizar_nota", item="A", usuario="u1", valor=9).p("regrade_incremental", desde_item="A", usuario="u1")
    s.c("G-02|devuelve error (no true)", "el camino rapido devuelve error", G.O("G-02", "devuelve error (no true)"))
    s.c("G-02|total NO actualizado (sigue 10)", "total tras el intento", G.O("G-02", "total NO actualizado (sigue 10)"))
    s.c("G-02|item curso needsupdate=1", "item curso sigue sucio", G.O("G-02", "ítem curso needsupdate=1"))
    s.p("recalcular_curso"); s.c("G-02|regrade completo posterior lo arregla", "total tras regrade completo", G.O("G-02", "regrade completo posterior lo arregla"))
    stepcase("G-02", "G-02", "recalculo", "recalculo", "Camino rapido rechazado con el curso sucio",
             {"arbol": build_tree({"root": {"agg": "SUM"}, "items": {"A": A(5, 10), "B": A(5, 10)}})}, s,
             div=divergencia("NO_COPIAR", "media",
                             "El regrade incremental devuelve un array con el mensaje 'Can not do fast regrading after updating of raw grades' y NO actualiza el total; el llamante debe reintentar un regrade completo.",
                             "El servicio de calculo debe degradar automaticamente al recalculo completo (o fallar de forma explicita), nunca dejar el total desactualizado.",
                             "Evita notas obsoletas silenciosas; ambos caminos deben dar el mismo resultado (ver G-01)."),
             notas=["Mensaje observado: " + (G.by_id['G-02'][0][5] or "")])
    s = Steps("G-04"); s.p("recalcular_curso"); s.c("G-04|total inicial", "total", G.O("G-04", "total inicial"))
    s.p("marcar_sucio", item="A").p("bloquear_item", item="A", despues_de_recalcular=False)
    s.c("G-04|set_locked con needsupdate=1: locked=0 y locktime programado", "locked/locktime>0 con el item sucio", dict(zip(("locked", "locktime_programado"), (conv(x) if i == 0 else bool(int(x)) for i, x in enumerate(G.O("G-04", "set_locked con needsupdate=1: locked=0 y locktime programado", raw=True).split("/"))))))
    s.p("recalcular_curso"); s.c("G-04|tras regrade: A locked", "A bloqueado tras recalcular", G.O("G-04", "tras regrade: A locked"))
    s.c("G-04|depends_on() de A bloqueado (no categoria)", "n.o de dependencias de un item bloqueado", G.O("G-04", "depends_on() de A bloqueado (no categoría)"))
    stepcase("G-04", "G-04", "recalculo", "recalculo", "El bloqueo de un item sucio se programa hasta el fin del regrade",
             {"arbol": build_tree({"root": {"agg": "MEAN"}, "items": {"A": A(6, 10), "B": A(10, 10)}})}, s,
             div=divergencia("DECIDIR", "baja", "set_locked(1) con el item sucio no bloquea: fija locktime=ahora-1 y bloquea al terminar el regrade.",
                             "Bloqueo atomico dentro de la transaccion (o rechazar bloquear un item pendiente de recalculo).", "El modelo de dos fases es un artefacto del recalculo asincrono; en una transaccion unica no hace falta."))
    s = Steps("G-05"); s.p("recalcular_curso").p("regrade_asincrono", curso_sucio=False)
    s.c("G-05|needsupdate=0 + async: retorna true", "retorno", G.O("G-05", "needsupdate=0 + async: retorna true")); s.c("G-05|no encola tarea", "tareas encoladas", G.O("G-05", "no encola tarea"))
    stepcase("G-05", "G-05", "recalculo", "recalculo", "Regrade asincrono con curso limpio no encola trabajo", {"arbol": build_tree({"root": {"agg": "MEAN"}, "items": {"A": A(6, 10)}})}, s)
    s = Steps("G-06"); s.p("marcar_sucio", item="_curso").p("regrade_asincrono", curso_sucio=True).p("regrade_asincrono", curso_sucio=True)
    s.c("G-06|dos llamadas needsupdate=1 async: tareas encoladas", "tareas encoladas por dos llamadas (deduplicadas)", G.O("G-06", "dos llamadas needsupdate=1 async: tareas encoladas"))
    stepcase("G-06", "G-06", "recalculo", "recalculo", "Dos regrades asincronos deduplican la tarea", {"arbol": build_tree({"root": {"agg": "MEAN"}, "items": {"A": A(6, 10)}})}, s)
    s = Steps("G-08"); s.p("recalcular_curso").p("cambiar_agregacion_categoria", categoria="Cat1", agregacion="NATURAL")
    s.c("G-08|cambio de metodo marca categoria+curso (needsupdate)", "items categoria/curso sucios", dict(zip(("categoria_sucia", "curso_sucio"), map(conv, G.O("G-08", "cambio de método marca categoría+curso (needsupdate)", raw=True).split("/")))))
    s.c("G-08|items manuales no marcados", "items manuales sucios", G.O("G-08", "ítems manuales no marcados"))
    stepcase("G-08", "G-08", "recalculo", "recalculo", "Cambiar el metodo de agregacion ensucia categoria y curso",
             {"arbol": build_tree({"root": {"agg": "SUM"}, "cats": {"Cat1": {"agg": "MEAN", "max": 100}}, "items": {"A": A(5, 10, cat="Cat1"), "B": A(8, 10)}})}, s)

    # ============================================================== NO EJECUTADOS
    for cid, titulo, esp in (
        ("U-14", "Cambio de grademax 20->40 via itemdetails", "update() + needsupdate; las celdas existentes se reescalan en el regrade completo (R-02)"),
        ("V-06", "showhiddenitems 0/1/2 en el informe de usuario", "0: fila oculta siempre; 1: oculta solo los permanentes; 2: visible con '-'"),
        ("G-07", "Orden de pasadas del regrade (curso, cat, item)", "pasada 1 recalcula A; pasada 2 Cat; pasada 3 Curso (converge en ~profundidad pasadas)"),
        ("G-09", "Ajuste de sitio grade_minmaxtouse", "todos los grade_items del sitio quedan needsupdate=1")):
        tipo = {"U": "api_publicacion", "V": "visibilidad", "G": "recalculo"}[cid[0]]
        cases.append(mk(G, cid, cid, tipo, tipo, titulo, {"descripcion": "Escenario no ejecutado; ver nota original."},
                        {"derivado_de_lectura_de_codigo": esp}, None,
                        ["NO EJECUTADO contra la instancia: el esperado se derivo leyendo codigo y NO esta verificado. " +
                         ("Cambia un ajuste global del sitio (prohibido en el laboratorio compartido)." if cid == "G-09" else "")],
                        rids=[cid], ejecutado=False, estado="no_ejecutado"))
    return cases


def main():
    G = Grades()
    cases = build(G)
    unused = [u for u in G.unused()]
    return {"esquema_version": SCHEMA_VERSION, "dominio": "gradebook", "instancia": INSTANCIA, "tolerancia_numerica": 1e-5,
            "casos": cases}, {"filas_no_usadas": unused, "overrides": G.overrides, "n_filas": len(G.rows)}
