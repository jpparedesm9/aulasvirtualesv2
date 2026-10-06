"""Genera golden/availability-completion.json (restricciones de acceso + finalizacion) a partir de los
resultados de validacion-permisos-restricciones.php (Parte B)."""
from common import INSTANCIA, Perms, divergencia, conv

SCHEMA_VERSION = "1.0.0"
ST = {0: "INCOMPLETE", 1: "COMPLETE", 2: "COMPLETE_PASS", 3: "COMPLETE_FAIL"}

ESCENARIOS = {
    "AV-BASE": {
        "descripcion": "Curso con finalizacion habilitada y 3 secciones; grupos G1 (sIn, sAll) y G2 (agrupamiento Gp); 3 alumnos y 1 docente.",
        "tiempos": {"ahora": "instante real o fijado por paso fijar_reloj", "T_FUT": "ahora + 7h", "T_PAST": "ahora - 7h"},
        "grupos": [{"id": "G1", "miembros": ["sIn", "sAll"]}, {"id": "G2", "miembros": []}],
        "agrupamientos": [{"id": "Gp", "grupos": ["G2"]}],
        "usuarios": [
            {"id": "sIn", "rol": "student", "grupos": ["G1"]}, {"id": "sOut", "rol": "student", "grupos": []},
            {"id": "sAll", "rol": "student", "grupos": ["G1"]}, {"id": "tch", "rol": "editingteacher", "grupos": []},
        ],
        "permisos_relevantes": [
            {"rol": "editingteacher", "capability": "moodle/course:ignoreavailabilityrestrictions", "permiso": "ALLOW"},
            {"rol": "editingteacher", "capability": "moodle/site:accessallgroups", "permiso": "ALLOW"},
            {"rol": "student", "capability": "moodle/course:ignoreavailabilityrestrictions", "permiso": "no definido"},
        ],
    }
}


# ---------------------------------------------------------------- constructores del arbol neutral
def T(ref, off=0):
    return {"ref": ref, "offset_s": off}


def fecha(op, t):
    return {"tipo": "fecha", "op": op, "t": t}  # op: '>=' (desde) | '<' (hasta)


def grupo(g):
    return {"tipo": "grupo", "grupo": g}


def finalizacion(act, estado="COMPLETE"):
    return {"tipo": "finalizacion", "actividad": act, "estado": estado}


def nota(item, mn, mx):
    d = {"tipo": "nota", "item": item}
    if mn is not None:
        d["min"] = mn
    if mx is not None:
        d["max_exclusivo"] = mx
    return d


def perfil(campo, op, valor=None, custom=False):
    d = {"tipo": "perfil", "campo": campo, "campo_personalizado": custom, "op": op}
    if valor is not None:
        d["valor"] = valor
    return d


def nodo(op, hijos, mostrar):
    """op: AND | OR | NAND | NOR. mostrar: bool (OR/NAND) o lista de bool por hijo (AND/NOR)."""
    return {"op": op, "hijos": hijos, "mostrar": mostrar}


def act(aid, restriccion=None, seguimiento="ninguno", reglas=None, seccion=1, visible=True, tipo="page", **kw):
    d = {"id": aid, "tipo": tipo, "seccion": seccion, "visible": visible,
         "finalizacion": {"modo": seguimiento, "reglas": reglas or {}}, "restriccion": restriccion}
    d.update(kw)
    return d


class S:
    def __init__(self):
        self.pasos, self.comps = [], []

    def p(self, accion, **kw):
        d = {"accion": accion}
        d.update(kw)
        self.pasos.append(d)
        return self

    def c(self, cid, medida, valor, origen=None, **kw):
        d = {"id": cid, "origen": origen or cid.split(".")[0], "medida": medida, "despues_de": len(self.pasos), "valor": valor}
        d.update(kw)
        self.comps.append(d)
        return self


def build(P):
    cases = []

    def caso(cid, titulo, entrada, s, div=None, notas=None, conf="alta", estado=None, fuentes=None, tipo="restriccion"):
        rids = fuentes or [cid]
        rows = [P.row(r) for r in rids]
        allok = all(r["ok"] == "OK" for r in rows)
        why = [r["why"] for r in rows if r["why"]]
        c = {"id": cid, "fuente": cid if len(rids) == 1 else ",".join(rids), "tipo": tipo, "grupo": "finalizacion" if tipo == "finalizacion" else "restricciones",
             "titulo": titulo, "ejecutado": True,
             "verificacion": {"estado": estado or ("observado_coincide" if allok else "corregido_tras_observar"), "instancia": "Moodle 5.0.11"},
             "confianza": conf if not (estado == "corregido_tras_observar") else "media", "confianza_original": None,
             "divergencia_moodle": div, "notas": (notas or []) + [w for w in why if not w.startswith("info=")],
             "entrada": entrada, "pasos": s.pasos, "esperado": {"comprobaciones": s.comps},
             "evidencia": [{"id": r["id"], "escenario": r["scen"], "observado": str(r["obs"]), "resultado": r["ok"]} for r in rows]}
        cases.append(c)

    def must(rid, label):
        assert P.obs(rid) == label, (rid, P.obs(rid), label)
        return True

    def ent(acts, esc="AV-BASE", **kw):
        d = {"escenario": esc, "actividades": acts}
        d.update(kw)
        return d

    # ---------------------------------------------------------------- TC-01
    r = nodo("AND", [fecha(">=", T("T_FUT")), grupo("G1")], [True, False])
    s = S()
    s.c("TC-01a", "estado_acceso", P.O("TC-01a"), usuario="sOut", actividad="P")
    s.c("TC-01b", "estado_acceso", P.O("TC-01b"), usuario="sIn", actividad="P")
    s.c("TC-01b2", "motivo", {"menciona": ["fecha"], "no_menciona": ["grupo"]} if must("TC-01b2", "date-only") else None, usuario="sIn", actividad="P")
    s.p("fijar_reloj", valor=T("T_FUT", 10))
    s.c("TC-01c", "estado_acceso", P.O("TC-01c"), usuario="sOut", actividad="P")
    s.c("TC-01d", "estado_acceso", P.O("TC-01d"), usuario="sIn", actividad="P")
    caso("TC-01", "AND con hijo grupo oculto-si-falla y fecha visible-si-falla",
         ent([act("P", r)]), s, fuentes=["TC-01a", "TC-01b", "TC-01b2", "TC-01c", "TC-01d"],
         notas=["showc=false del hijo fallido => la actividad se OCULTA; el motivo solo incluye hojas con showc=true que fallan."])
    # ---------------------------------------------------------------- TC-02
    s = S()
    s.c("TC-02a", "estado_acceso", P.O("TC-02a"), usuario="sOut", actividad="P")
    s.c("TC-02a2", "motivo", {"modo": "alguno_de", "menciona": ["grupo", "finalizacion"]} if must("TC-02a2", "both") else None, usuario="sOut", actividad="P")
    s.p("fijar_estado_finalizacion", usuario="sOut", actividad="X", estado="COMPLETE")
    s.c("TC-02b", "estado_acceso", P.O("TC-02b"), usuario="sOut", actividad="P")
    s.p("fijar_estado_finalizacion", usuario="sOut", actividad="X", estado="INCOMPLETE")
    s.p("reemplazar_restriccion", actividad="P", restriccion=nodo("OR", [grupo("G1"), finalizacion("X")], False))
    s.c("TC-02c", "estado_acceso", P.O("TC-02c"), usuario="sOut", actividad="P")
    caso("TC-02", "OR: motivo 'alguno de' y efecto de mostrar=false",
         ent([act("X", seguimiento="manual"), act("P", nodo("OR", [grupo("G1"), finalizacion("X")], True))]), s,
         fuentes=["TC-02a", "TC-02a2", "TC-02b", "TC-02c"])
    # ---------------------------------------------------------------- TC-03
    s = S()
    s.c("TC-03a", "estado_acceso", P.O("TC-03a"), usuario="sIn", actividad="P")
    s.c("TC-03b", "estado_acceso", P.O("TC-03b"), usuario="sCity", actividad="P")
    s.c("TC-03c", "estado_acceso", P.O("TC-03c"), usuario="sOut", actividad="P")
    s.c("TC-03d", "motivo", {"negado": True, "menciona": ["grupo"]} if must("TC-03d", "neg") else None, usuario="sIn", actividad="P")
    caso("TC-03", "NOR (ninguno de): motivo negado y estados",
         ent([act("P", nodo("NOR", [grupo("G1"), perfil("city", "isequalto", "Bogota")], [True, True]))],
             usuarios_extra=[{"id": "sCity", "rol": "student", "grupos": [], "perfil": {"city": "Bogota"}}],
             perfiles={"sOut": {"city": "Cali"}}), s, fuentes=["TC-03a", "TC-03b", "TC-03c", "TC-03d"])
    # ---------------------------------------------------------------- TC-04
    s = S()
    s.c("TC-04a", "disponible", P.O("TC-04a"), usuario="sAll", actividad="P", nota="cm->available (condiciones, sin bypass de rol); ignoreavailability=false")
    s.c("TC-04b", "estado_acceso", P.O("TC-04b"), usuario="sAll", actividad="P")
    s.c("TC-04c", "estado_acceso", P.O("TC-04c"), usuario="sIn", actividad="P")
    s.p("quitar_permiso", rol="student", capability="moodle/site:accessallgroups", contexto="curso")
    s.c("TC-04d", "estado_acceso", P.O("TC-04d"), usuario="sIn", actividad="P")
    caso("TC-04", "accessallgroups hace que la condicion de grupo no restrinja (incluso bajo NOT)",
         ent([act("P", nodo("NOR", [grupo("G1")], [True]))],
             permisos_extra=[{"rol": "student", "capability": "moodle/site:accessallgroups", "contexto": "curso", "permiso": "ALLOW", "es_override": True}]),
         s, fuentes=["TC-04a", "TC-04b", "TC-04c", "TC-04d"])
    # ---------------------------------------------------------------- TC-05
    s = S()
    vals = [("sin nota", None), ("49.99", 49.99), ("50", 50), ("99.99", 99.99), ("100", 100)]
    for k, (lab, v) in enumerate(vals, 1):
        s.p("publicar_nota" if v is not None else "eliminar_nota", usuario="u5", item="gi", **({"valor": v} if v is not None else {}))
        s.c(f"TC-05-{k}", "disponible", P.O(f"TC-05-{k}"), usuario="u5", actividad="P", nota=f"nota {lab}; condicion min=50 max=100 (max exclusivo)")
        s.c(f"TC-05-{k}N", "disponible", P.O(f"TC-05-{k}N"), usuario="u5", actividad="P2", nota=f"nota {lab}; envuelto en NAND")
    caso("TC-05", "Condicion de nota: minimo inclusivo, maximo EXCLUSIVO, y negacion",
         ent([act("P", nodo("AND", [nota("gi", 50, 100)], [True])), act("P2", nodo("NAND", [nota("gi", 50, 100)], True))],
             items_nota=[{"id": "gi", "min": 0, "max": 100}], usuarios_extra=[{"id": "u5", "rol": "student", "grupos": []}]),
         s, fuentes=[f"TC-05-{k}{x}" for k in range(1, 6) for x in ("", "N")])
    # ---------------------------------------------------------------- TC-06
    s = S()
    E = [1, 0, 2, 3]
    for state in range(4):
        s.p("fijar_estado_finalizacion", usuario="u6", actividad="A6", estado=ST[state])
        for e in E:
            s.c(f"TC-06-s{state}e{e}", "disponible", P.O(f"TC-06-s{state}e{e}"), usuario="u6", actividad=f"P{e}", nota=f"A6={ST[state]}; exige {ST[e]}")
    caso("TC-06", "Tabla de verdad de la condicion de finalizacion (4 estados x 4 requeridos)",
         ent([act("A6", seguimiento="manual")] + [act(f"P{e}", nodo("AND", [finalizacion("A6", ST[e])], [True])) for e in E],
             usuarios_extra=[{"id": "u6", "rol": "student", "grupos": []}]), s, fuentes=[f"TC-06-s{a}e{b}" for a in range(4) for b in E],
         notas=["Cuadro: exige COMPLETE acepta COMPLETE y COMPLETE_PASS; exige COMPLETE_PASS solo PASS; exige COMPLETE_FAIL solo FAIL; exige INCOMPLETE acepta INCOMPLETE y FAIL."])
    # ---------------------------------------------------------------- TC-07
    s = S()
    s.p("borrar_actividad", actividad="dead")
    s.c("TC-07a", "disponible", P.O("TC-07a"), usuario="u6", actividad="P", nota="la hoja con objetivo borrado devuelve false SIN aplicar el NOT")
    div_dangling = divergencia(
        "NO_COPIAR", "alta",
        "Referencias colgantes (actividad/item de nota/grupo borrados) se evaluan de forma INCONSISTENTE: completion borrado => false incluso bajo NOT (TC-07a); item de nota o grupo inexistente => false normal pero TRUE bajo NOT (TC-X4, TC-X5). Moodle no limpia las condiciones al borrar el objetivo.",
        "Integridad referencial: al borrar la actividad/item/grupo, eliminar o invalidar en cascada las condiciones que lo referencian (y avisar al docente); el evaluador trata cualquier referencia colgante como 'no disponible' de forma uniforme y nunca invierte por NOT.",
        "Un NOT sobre un objeto borrado concede acceso por accidente (fallo de apertura); la inconsistencia entre tipos de condicion hace imposible razonar sobre el estado.",
        esperado_recomendado={"TC-07a": False, "TC-X4.2": False, "TC-X5.2": False})
    caso("TC-07a", "NOR sobre una actividad borrada", ent([act("dead", seguimiento="manual"), act("P", nodo("NOR", [finalizacion("dead")], [True]))],
                                                         usuarios_extra=[{"id": "u6", "rol": "student", "grupos": []}]), s, div=div_dangling)
    s = S()
    s.p("fijar_estado_finalizacion", usuario="u6", actividad="Q", estado="INCOMPLETE")
    s.c("TC-07b", "disponible", P.O("TC-07b"), usuario="u6", actividad="F")
    s.p("fijar_estado_finalizacion", usuario="u6", actividad="Q", estado="COMPLETE")
    s.c("TC-07c", "disponible", P.O("TC-07c"), usuario="u6", actividad="F")
    caso("TC-07bc", "Condicion 'actividad previa' (-1): la previa es la ultima con seguimiento",
         ent([act("P"), act("Q", seguimiento="automatico", reglas={"ver": True}), act("F", nodo("AND", [finalizacion("PREVIA")], [True]), seguimiento="automatico", reglas={"ver": True})],
             usuarios_extra=[{"id": "u6", "rol": "student", "grupos": []}]), s, fuentes=["TC-07b", "TC-07c"],
         notas=["P no tiene seguimiento y se salta; la previa de F es Q."])
    s = S()
    s.c("TC-07d", "disponible", P.O("TC-07d"), usuario="u6", actividad="F")
    caso("TC-07d", "'Actividad previa' sin ninguna previa con seguimiento => false",
         ent([act("P"), act("F", nodo("AND", [finalizacion("PREVIA")], [True]), seguimiento="automatico", reglas={"ver": True})],
             usuarios_extra=[{"id": "u6", "rol": "student", "grupos": []}]), s)
    # ---------------------------------------------------------------- TC-08
    s = S()
    s.c("TC-08a", "disponible", P.O("TC-08a"), usuario="u6", actividad="X", nota="X sin restriccion propia, en una seccion restringida")
    comp = dict(kv.split("=") for kv in P.obs("TC-08b").split("|"))
    s.c("TC-08b", "visibilidad_actividad_y_seccion",
        {"actividad_visible_para_usuario": conv(comp["uservisible"]), "motivo_propio_actividad": "" if comp["info"] == "[]" else comp["info"],
         "seccion_visible_para_usuario": conv(comp["sec_uservisible"]), "seccion_con_motivo": conv(comp["sec_info"])}, usuario="u6", actividad="X", seccion=1)
    s.c("TC-08b2", "seccion_con_motivo", P.O("TC-08b2"), usuario="u6", seccion=1)
    s.c("TC-08c", "estado_acceso", P.O("TC-08c"), usuario="tch", actividad="X")
    s.p("reemplazar_restriccion", seccion=1, restriccion=None)
    s.p("reemplazar_restriccion", actividad="V", restriccion=nodo("AND", [fecha(">=", T("T_FUT"))], [True]))
    s.p("ocultar_actividad", actividad="V")
    est, info = P.obs("TC-08d").split("|")
    s.c("TC-08d", "estado_y_motivo", {"estado": est, "motivo_vacio": info == "info=[]"}, usuario="u6", actividad="V")
    caso("TC-08", "Restriccion de seccion y actividad oculta",
         ent([act("X", seccion=1), act("V", seccion=1)], usuarios_extra=[{"id": "u6", "rol": "student", "grupos": []}],
             secciones=[{"numero": 1, "restriccion": nodo("AND", [fecha(">=", T("T_FUT"))], [True])}]),
         s, fuentes=["TC-08a", "TC-08b", "TC-08b2", "TC-08c", "TC-08d"], estado="corregido_tras_observar",
         notas=["Matiz respecto a la nota original: el alumno ve la SECCION restringida con el motivo; la actividad dentro no se lista (HIDDEN, sin motivo propio)."])
    # ---------------------------------------------------------------- TC-09
    s = S()
    v = P.parts("TC-09a", 4)
    s.p("fijar_reloj", valor=T("T3", 0))
    s.c("TC-09a.1", "disponible", v[0], origen="TC-09a", usuario="u6", actividad="P", nota="date>=T con ahora==T")
    s.c("TC-09a.2", "disponible", v[1], origen="TC-09a", usuario="u6", actividad="P2", nota="date<T con ahora==T")
    s.p("fijar_reloj", valor=T("T3", -1))
    s.c("TC-09a.3", "disponible", v[2], origen="TC-09a", usuario="u6", actividad="P", nota="date>=T con ahora==T-1")
    s.c("TC-09a.4", "disponible", v[3], origen="TC-09a", usuario="u6", actividad="P2", nota="date<T con ahora==T-1")
    caso("TC-09a", "Limites de fecha: '>=' inclusivo y '<' exclusivo",
         ent([act("P", nodo("AND", [fecha(">=", T("T3"))], [True])), act("P2", nodo("AND", [fecha("<", T("T3"))], [True]))],
             usuarios_extra=[{"id": "u6", "rol": "student", "grupos": []}], tiempos_extra={"T3": "ahora + 3h"}), s)
    s = S()
    must("TC-09b", "prev")
    s.p("fijar_reloj", valor=T("T_MED", 3600))
    s.c("TC-09b", "texto_fecha", {"dia_mostrado": "DIA_ANTERIOR_A_T"}, usuario="u9", actividad="P3", nota="condicion '<' T (T = medianoche local); el texto 'hasta' muestra el dia anterior")
    must("TC-09c", "same")
    s.p("fijar_reloj", valor=T("T_MED", -3600))
    s.c("TC-09c", "texto_fecha", {"dia_mostrado": "MISMO_DIA_QUE_T"}, usuario="u9", actividad="P4", nota="condicion '>=' T; el texto 'desde' muestra el mismo dia")
    caso("TC-09bc", "Texto de fechas a medianoche (zona horaria del usuario que consulta)",
         ent([act("P3", nodo("AND", [fecha("<", T("T_MED"))], [True])), act("P4", nodo("AND", [fecha(">=", T("T_MED"))], [True]))],
             usuarios_extra=[{"id": "u9", "rol": "student", "grupos": [], "zona_horaria": "UTC"}],
             tiempos_extra={"T_MED": "medianoche (zona del usuario que CONSULTA, no del evaluado) de dentro de 5 dias"}),
         s, fuentes=["TC-09b", "TC-09c"], estado="corregido_tras_observar", conf="media",
         notas=["Texto de interfaz: se congela solo la semantica (dia mostrado), no la cadena localizada."])
    # ---------------------------------------------------------------- TC-10
    def tc10(cid, op, valor, campo, val_usuario, titulo, esperado, div=None, notas=None, estado=None):
        s = S()
        s.c(cid, "disponible", esperado, usuario="s10", actividad="P")
        caso(cid, titulo, ent([act("P", nodo("AND", [perfil(campo, op, valor)], [True]))],
                              usuarios_extra=[{"id": "s10", "rol": "student", "grupos": [], "perfil": {campo: val_usuario}}]), s, div=div, notas=notas, estado=estado)

    tc10("TC-10a", "isempty", None, "city", "0", "isempty con valor '0' (cadena)", P.O("TC-10a"))
    tc10("TC-10b", "doesnotcontain", "", "city", "Cali", "doesnotcontain con valor vacio", P.O("TC-10b"))
    div_case = divergencia("DECIDIR", "baja",
                           "'contains' es sensible a mayusculas en el camino PHP y en SQL sobre PostgreSQL (sql_like casesensitive=true por defecto); en MySQL con collation _ci el camino SQL seria insensible: el comportamiento depende del motor.",
                           "Definir explicitamente la regla (recomendado: insensible a mayusculas y acentos) y aplicarla con UN solo evaluador en lista (SQL) y en consulta individual.",
                           "La nota original asumia LIKE insensible; es un error. Evita divergencias entre listados y acceso real.",
                           esperado_recomendado=True)
    tc10("TC-10c", "contains", "Bogota", "city", "bogota", "contains 'Bogota' con valor 'bogota' (camino individual)", P.O("TC-10c"), div=div_case)
    s = S()
    s.c("TC-10d", "usuarios_filtrados_incluye", P.obs("TC-10d").startswith("true"), usuario="s10", actividad="P",
        nota="camino de listado (filter_user_list/SQL) con city='bogota' y condicion contains 'Bogota'")
    caso("TC-10d", "contains en el camino de listado (SQL)", ent([act("P", nodo("AND", [perfil("city", "contains", "Bogota")], [True]))],
                                                              usuarios_extra=[{"id": "s10", "rol": "student", "grupos": [], "perfil": {"city": "bogota"}}]), s,
         div=div_case, estado="corregido_tras_observar", notas=["Resultado de Moodle (PostgreSQL) = false (sensible). La nota original esperaba true; el script lo deja como DIFF."])
    # el validador del script marca DIFF en TC-10d solo por el texto esperado original, el valor observado es la verdad
    v = P.parts("TC-10e", 2)
    s = S()
    s.c("TC-10e.1", "disponible", v[0], origen="TC-10e", usuario="s10", actividad="Pn", nota="campo personalizado inexistente, sin NOT")
    s.c("TC-10e.2", "disponible", v[1], origen="TC-10e", usuario="s10", actividad="Pnot", nota="campo personalizado inexistente bajo NOR")
    caso("TC-10e", "Perfil: campo personalizado inexistente",
         ent([act("Pn", nodo("AND", [perfil("noexiste", "isequalto", "x", custom=True)], [True])), act("Pnot", nodo("NOR", [perfil("noexiste", "isequalto", "x", custom=True)], [True]))],
             usuarios_extra=[{"id": "s10", "rol": "student", "grupos": [], "perfil": {}}]), s,
         div=divergencia("NO_COPIAR", "media", "Condicion sobre un campo de perfil inexistente: false normal pero TRUE bajo NOT (la referencia colgante se invierte).",
                         "Ver divergencia de referencias colgantes (TC-07a): validar al guardar y rechazar campos inexistentes.", "Mismo defecto de fondo que TC-X4/TC-X5.",
                         esperado_recomendado={"TC-10e.2": False}))
    v = P.parts("TC-10f", 2)
    s = S()
    s.c("TC-10f.1", "disponible", v[0], origen="TC-10f", usuario="guest", actividad="Pg", nota="isempty(city) para invitado")
    s.c("TC-10f.2", "disponible", v[1], origen="TC-10f", usuario="guest", actividad="Pgn", nota="isempty(city) bajo NOR para invitado")
    caso("TC-10f", "Perfil: invitado", ent([act("Pg", nodo("AND", [perfil("city", "isempty")], [True])), act("Pgn", nodo("NOR", [perfil("city", "isempty")], [True]))],
                                           usuarios_extra=[{"id": "guest", "rol": "guest", "grupos": []}]), s,
         notas=["La nota original decia false para el caso bajo NOT; observado: false normal, true bajo NOT."])
    # ---------------------------------------------------------------- TC-11
    um = {"perm_sin": "sIn", "perm_sout": "sOut", "perm_tch": "tch"}
    lst = lambda rid: [um[x] for x in P.obs(rid).split(",")]
    s = S()
    s.c("TC-11a", "usuarios_con_acceso_en_lista", lst("TC-11a"), actividad="P", candidatos=["sIn", "sOut", "tch"], nota="filtrado de listado (p. ej. participantes con acceso)")
    s.p("reemplazar_restriccion", actividad="P", restriccion=nodo("OR", [fecha(">=", T("T_FUT")), grupo("G1")], True))
    s.c("TC-11b", "usuarios_con_acceso_en_lista", lst("TC-11b"), actividad="P", candidatos=["sIn", "sOut", "tch"])
    caso("TC-11", "Filtrado de usuarios por restriccion (AND filtra, OR con hijo no filtrable => todos)",
         ent([act("P", nodo("AND", [fecha(">=", T("T_FUT")), grupo("G1")], [True, True]))]), s, fuentes=["TC-11a", "TC-11b"],
         notas=["Se evalua con usuario 0 (sin contexto de usuario): las fechas no restringen listas, los grupos si; el docente aparece por bypass."])
    # ---------------------------------------------------------------- TC-X
    a, b = P.parts("TC-X1", 2, sep="; ") if False else P.obs("TC-X1").split("; ")
    s = S()
    s.c("TC-X1.1", "estado_acceso", a, origen="TC-X1", usuario="tch", actividad="P")
    s.p("cambio_rol", usuario="tch", rol="student", contexto="curso")
    s.c("TC-X1.2", "uservisible", conv(b), origen="TC-X1", usuario="tch", actividad="P", nota="durante el switch role")
    caso("TC-X1", "Docente con bypass: al cambiar de rol a Student se evaluan las restricciones como alumno",
         ent([act("P", nodo("AND", [fecha(">=", T("T_FUT"))], [True]))]), s)
    v = P.parts("TC-X2", 2)
    s = S()
    s.c("TC-X2.1", "disponible", v[0], origen="TC-X2", usuario="u6", actividad="A")
    s.c("TC-X2.2", "disponible", v[1], origen="TC-X2", usuario="u6", actividad="B")
    caso("TC-X2", "Ciclo A requiere B y B requiere A",
         ent([act("A", nodo("AND", [finalizacion("B")], [True])), act("B", nodo("AND", [finalizacion("A")], [True]))], usuarios_extra=[{"id": "u6", "rol": "student", "grupos": []}],
              nota_entrada="escrito directamente en BD: Moodle no valida ciclos al guardar"), s,
         div=divergencia("NO_COPIAR", "alta", "Moodle permite guardar un ciclo de condiciones de finalizacion; ambas actividades quedan inaccesibles para alumnos para siempre (el docente solo las ve por bypass).",
                         "Detectar ciclos al guardar (grafo de dependencias entre actividades) y rechazar con 422 indicando el ciclo.",
                         "Un ciclo silencioso bloquea contenido sin ningun aviso.",
                         esperado_recomendado={"guardar": "rechazado_422_ciclo"}))
    s = S()
    payloads = [("t_float", {"op": "AND", "c": [{"type": "date", "d": ">=", "t": 1.5}], "showc": [True]}, "TC-X3", 0),
                ("grade_min_string", {"op": "AND", "c": [{"type": "grade", "id": 5, "min": "50"}], "showc": [True]}, "TC-X3", 1),
                ("showc_no_bool", {"op": "AND", "c": [], "showc": ["x"]}, "TC-X3", 2),
                ("t_string_numerico", {"op": "AND", "c": [{"type": "date", "d": ">=", "t": "123"}], "showc": [True]}, "TC-X3b", None)]
    v3 = P.obs("TC-X3").split("; ")
    v3b = P.obs("TC-X3b")
    for nm, pl, rid, ix in payloads:
        val = v3[ix] if ix is not None else v3b
        s.c(f"{rid}.{nm}", "validacion_json", {"rechazado": val == "exception"}, origen=rid, json_crudo=pl)
    caso("TC-X3", "JSON de restricciones laxo: tipos incorrectos lanzan excepcion", ent([]), s, fuentes=["TC-X3", "TC-X3b"],
         notas=["Neutral: el servidor debe rechazar con 422 cualquier payload con tipos incorrectos (t float/string, min string, showc no booleano)."], tipo="restriccion")
    v = P.parts("TC-X4", 2)
    s = S()
    s.p("borrar_item_nota", item="del")
    s.c("TC-X4.1", "disponible", v[0], origen="TC-X4", usuario="u6", actividad="Pplain", nota="item de nota borrado, sin NOT")
    s.c("TC-X4.2", "disponible", v[1], origen="TC-X4", usuario="u6", actividad="Pnot", nota="item de nota borrado, bajo NAND")
    caso("TC-X4", "Condicion de nota con item borrado", ent([act("Pplain", nodo("AND", [nota("del", 50, None)], [True])), act("Pnot", nodo("NAND", [nota("del", 50, None)], True))],
                                                          items_nota=[{"id": "del", "min": 0, "max": 100}], usuarios_extra=[{"id": "u6", "rol": "student", "grupos": []}]), s,
         div={**div_dangling, "comprobaciones_afectadas": ["TC-X4.2"]})
    v = P.parts("TC-X5", 2)
    s = S()
    s.c("TC-X5.1", "disponible", v[0], origen="TC-X5", usuario="u6", actividad="Pplain", nota="grupo inexistente, sin NOT")
    s.c("TC-X5.2", "disponible", v[1], origen="TC-X5", usuario="u6", actividad="Pnot", nota="grupo inexistente, bajo NOR")
    caso("TC-X5", "Condicion de grupo con id inexistente", ent([act("Pplain", nodo("AND", [grupo("inexistente")], [True])), act("Pnot", nodo("NOR", [grupo("inexistente")], [True]))],
                                                              usuarios_extra=[{"id": "u6", "rol": "student", "grupos": []}]), s,
         div={**div_dangling, "comprobaciones_afectadas": ["TC-X5.2"]})
    # ---------------------------------------------------------------- TC-12
    s = S()
    ents = ent([act("A", seguimiento="automatico", reglas={"ver": True}),
                act("B", nodo("AND", [grupo("G1"), finalizacion("A"), fecha(">=", T("T_FUT"))], [False, True, True]), seguimiento="automatico", reglas={"ver": True}),
                act("C", nodo("AND", [finalizacion("B")], [True]), seguimiento="automatico", reglas={"ver": True})])
    s.c("TC-12-1", "estado_acceso", P.O("TC-12-1"), usuario="sOut", actividad="B")
    e2, m2 = P.obs("TC-12-2").split("|")
    s.c("TC-12-2.1", "estado_acceso", e2, origen="TC-12-2", usuario="sIn", actividad="B")
    s.c("TC-12-2.2", "motivo", {"menciona": ["finalizacion", "fecha"]} if m2 == "both" else None, origen="TC-12-2", usuario="sIn", actividad="B")
    s.p("ver_actividad", usuario="sIn", actividad="A")
    a3, e3, m3 = P.obs("TC-12-3").split("|")
    s.c("TC-12-3.1", "estado_finalizacion", ST[int(a3)], origen="TC-12-3", usuario="sIn", actividad="A")
    s.c("TC-12-3.2", "estado_acceso", e3, origen="TC-12-3", usuario="sIn", actividad="B")
    s.c("TC-12-3.3", "motivo", {"menciona": ["fecha"], "no_menciona": ["finalizacion"]} if m3 == "date-only" else None, origen="TC-12-3", usuario="sIn", actividad="B")
    s.p("fijar_reloj", valor=T("T_FUT", 60))
    s.c("TC-12-4", "estado_acceso", P.O("TC-12-4"), usuario="sIn", actividad="B")
    c0, b1, c1 = P.obs("TC-12-5").split("|")
    s.c("TC-12-5.1", "estado_acceso", c0, origen="TC-12-5", usuario="sIn", actividad="C", nota="antes de ver B")
    s.p("ver_actividad", usuario="sIn", actividad="B")
    s.c("TC-12-5.2", "estado_finalizacion", ST[int(b1)], origen="TC-12-5", usuario="sIn", actividad="B")
    s.c("TC-12-5.3", "estado_acceso", c1, origen="TC-12-5", usuario="sIn", actividad="C", nota="despues de ver B")
    s.p("override_finalizacion", usuario="sIn", actividad="A", estado="INCOMPLETE", por="docente")
    a6, r6, b6 = P.obs("TC-12-6").split("|")
    s.c("TC-12-6.1", "estado_finalizacion", ST[int(a6)], origen="TC-12-6", usuario="sIn", actividad="A")
    s.c("TC-12-6.2", "estado_acceso", r6, origen="TC-12-6", usuario="sIn", actividad="B")
    s.c("TC-12-6.3", "estado_finalizacion", ST[int(b6)], origen="TC-12-6", usuario="sIn", actividad="B", nota="la finalizacion ya concedida de B no se revoca (no recursiva)")
    caso("TC-12", "Cadena A -> B (grupo/fecha/finalizacion) -> C con override docente", ents, s, tipo="finalizacion",
         fuentes=["TC-12-1", "TC-12-2", "TC-12-3", "TC-12-4", "TC-12-5", "TC-12-6"])
    # ---------------------------------------------------------------- TC-13
    asg = lambda pid, reglas, ap=50: act(pid, seguimiento="automatico", reglas=reglas, tipo="assign", nota_aprobado=ap)
    s = S()
    v = P.parts("TC-13-a", 3)
    s.c("TC-13-a.1", "estado_finalizacion", ST[v[0]], origen="TC-13-a", usuario="s13", actividad="ASG", nota="sin vista ni nota")
    s.p("ver_actividad", usuario="s13", actividad="ASG")
    s.c("TC-13-a.2", "estado_finalizacion", ST[v[1]], origen="TC-13-a", usuario="s13", actividad="ASG", nota="vista sin nota")
    s.p("publicar_nota", usuario="s13", actividad="ASG", valor=40)
    s.c("TC-13-a.3", "estado_finalizacion", ST[v[2]], origen="TC-13-a", usuario="s13", actividad="ASG", nota="vista + nota 40 (<50)")
    s.p("publicar_nota", usuario="s13", actividad="ASG", valor=60)
    s.c("TC-13-b", "estado_finalizacion", ST[P.O("TC-13-b")], usuario="s13", actividad="ASG", nota="nota 60")
    s.p("publicar_nota", usuario="s13", actividad="ASG", valor=40)
    s.c("TC-13-c", "estado_finalizacion", ST[P.O("TC-13-c")], usuario="s13", actividad="ASG", nota="vuelve a 40 desde PASS")
    r13 = {"ver": True, "usar_nota": True, "requerir_aprobado": True}
    caso("TC-13-abc", "Finalizacion automatica por vista + nota + aprobado: transiciones", ent([asg("ASG", r13)], usuarios_extra=[{"id": "s13", "rol": "student", "grupos": []}]), s,
         tipo="finalizacion", fuentes=["TC-13-a", "TC-13-b", "TC-13-c"],
         notas=["Prioridad de reduccion: INCOMPLETE > COMPLETE_FAIL > COMPLETE_PASS > COMPLETE."])
    s = S(); s.p("ocultar_item_nota", actividad="ASG").p("ver_actividad", usuario="s13", actividad="ASG").p("publicar_nota", usuario="s13", actividad="ASG", valor=40)
    s.c("TC-13-d", "estado_finalizacion", ST[P.O("TC-13-d")], usuario="s13", actividad="ASG")
    caso("TC-13-d", "Item de nota oculto + requerir aprobado + nota 40", ent([asg("ASG", r13)], usuarios_extra=[{"id": "s13", "rol": "student", "grupos": []}]), s, tipo="finalizacion",
         div=divergencia("DECIDIR", "media", "Con el item de nota OCULTO y 'requerir aprobado', la actividad queda INCOMPLETE (no FAIL) aunque haya nota 40 y vista.",
                         "La finalizacion no debe depender de la visibilidad de la nota para el alumno; evaluar siempre con la nota real. Si se conserva, documentarlo como regla de privacidad.",
                         "Es un efecto colateral de ocultar la nota (para no filtrar el resultado), pero hace distinto el comportamiento de la finalizacion segun un flag de presentacion.",
                         esperado_recomendado="COMPLETE_FAIL"))
    s = S(); s.p("ver_actividad", usuario="s13", actividad="ASG").p("publicar_nota", usuario="s13", actividad="ASG", valor=40)
    s.c("TC-13-e", "estado_finalizacion", ST[P.O("TC-13-e")], usuario="s13", actividad="ASG", nota="sin requerir aprobado; nota de aprobado 50 definida; nota 40")
    caso("TC-13-e", "Sin 'requerir aprobado' pero con nota de aprobado: nota 40 => COMPLETE_FAIL", ent([asg("ASG", {"ver": True, "usar_nota": True})], usuarios_extra=[{"id": "s13", "rol": "student", "grupos": []}]), s, tipo="finalizacion")
    s = S(); s.p("ver_actividad", usuario="s13", actividad="ASG").p("publicar_nota", usuario="s13", actividad="ASG", valor=10)
    s.c("TC-13-f", "estado_finalizacion", ST[P.O("TC-13-f")], usuario="s13", actividad="ASG", nota="vista + nota, sin nota de aprobado")
    caso("TC-13-f", "Vista + nota sin nota de aprobado => COMPLETE", ent([asg("ASG", {"ver": True, "usar_nota": True}, None)], usuarios_extra=[{"id": "s13", "rol": "student", "grupos": []}]), s, tipo="finalizacion")
    s = S(); s.p("publicar_nota", usuario="s13", actividad="ASG", valor=70)
    s.c("TC-13-g", "estado_finalizacion", ST[P.O("TC-13-g")], usuario="s13", actividad="ASG", nota="nota 70 sin vista (la vista es obligatoria)")
    s.p("ver_actividad", usuario="s13", actividad="ASG")
    s.c("TC-13-h", "estado_finalizacion", ST[P.O("TC-13-h")], usuario="s13", actividad="ASG", nota="tras la vista")
    caso("TC-13-gh", "Nota aprobada sin vista: INCOMPLETE hasta que se vea", ent([asg("ASG", r13)], usuarios_extra=[{"id": "s13", "rol": "student", "grupos": []}]), s, tipo="finalizacion", fuentes=["TC-13-g", "TC-13-h"])
    # ---------------------------------------------------------------- TC-14
    r14 = {"usar_nota": True, "requerir_aprobado": True}
    s = S(); s.p("override_finalizacion", usuario="s14", actividad="ASG", estado="COMPLETE", por="admin").p("publicar_nota", usuario="s14", actividad="ASG", valor=0)
    o = P.obs("TC-14a")
    assert o.startswith("1 (overrideby=")
    s.c("TC-14a", "estado_finalizacion_con_override", {"estado": "COMPLETE", "override_activo": True}, usuario="s14", actividad="ASG", nota="override COMPLETE congelado frente a nota 0")
    s.p("override_finalizacion", usuario="s14", actividad="ASG", estado="INCOMPLETE", por="admin")
    x, y = P.obs("TC-14b").split(" -> ")
    s.c("TC-14b.1", "estado_finalizacion", ST[int(x)], origen="TC-14b", usuario="s14", actividad="ASG", nota="tras override INCOMPLETE")
    s.p("publicar_nota", usuario="s14", actividad="ASG", valor=60)
    s.c("TC-14b.2", "estado_finalizacion", ST[int(y)], origen="TC-14b", usuario="s14", actividad="ASG", nota="override INCOMPLETE se recalcula con una nota valida")
    caso("TC-14ab", "Override docente: COMPLETE se congela; INCOMPLETE se recalcula", ent([asg("ASG", r14)], usuarios_extra=[{"id": "s14", "rol": "student", "grupos": []}]), s,
         tipo="finalizacion", fuentes=["TC-14a", "TC-14b"])
    s = S(); s.p("override_finalizacion", usuario="s14", actividad="ASG", estado="COMPLETE", por="s14")
    s.c("TC-14c", "rechazo_por_permiso", {"rechazado": must("TC-14c", "exception"), "capability_requerida": "moodle/course:overridecompletion"}, usuario="s14")
    caso("TC-14c", "Un alumno no puede hacer override de finalizacion", ent([asg("ASG", r14)], usuarios_extra=[{"id": "s14", "rol": "student", "grupos": []}]), s, tipo="finalizacion")
    s = S(); s.p("fijar_estado_finalizacion", usuario="s14", actividad="M", estado="COMPLETE", por="admin")
    s.c("TC-14d", "estado_finalizacion", ST[P.O("TC-14d")], usuario="s14", actividad="M", nota="modo manual, fijado por el docente/admin")
    caso("TC-14d", "Modo manual: el docente fija COMPLETE directamente", ent([act("M", seguimiento="manual")], usuarios_extra=[{"id": "s14", "rol": "student", "grupos": []}]), s, tipo="finalizacion")
    s = S(); vv = [int(x) for x in P.obs("TC-14g").split(" | ")]
    s.p("override_finalizacion", usuario="s9", actividad="PV", estado="COMPLETE", por="admin")
    s.c("TC-14g.1", "estado_finalizacion", ST[vv[0]], origen="TC-14g", usuario="s9", actividad="PV")
    s.p("recalcular_finalizacion", usuario="s9", actividad="PV", pista="UNKNOWN")
    s.c("TC-14g.2", "estado_finalizacion", ST[vv[1]], origen="TC-14g", usuario="s9", actividad="PV", nota="el recalculo normal NO descongela un override COMPLETE")
    s.p("override_finalizacion", usuario="s9", actividad="PV", estado="INCOMPLETE", por="admin")
    s.c("TC-14g.3", "estado_finalizacion", ST[vv[2]], origen="TC-14g", usuario="s9", actividad="PV")
    s.p("ver_actividad", usuario="s9", actividad="PV")
    s.c("TC-14g.4", "estado_finalizacion", ST[vv[3]], origen="TC-14g", usuario="s9", actividad="PV", nota="la vista recalcula un override INCOMPLETE")
    caso("TC-14g", "Automatica + vista: override COMPLETE congelado, override INCOMPLETE recalculable", ent([act("PV", seguimiento="automatico", reglas={"ver": True})], usuarios_extra=[{"id": "s9", "rol": "student", "grupos": []}]), s, tipo="finalizacion")
    s = S(); z = [int(x) for x in P.obs("TC-14e").split(" | ")]
    s.p("publicar_nota", usuario="s7", actividad="ASG", valor=10)
    s.c("TC-14e.1", "estado_finalizacion", ST[z[0]], origen="TC-14e", usuario="s7", actividad="ASG")
    s.p("eliminar_nota_sin_recalculo", usuario="s7", actividad="ASG").p("recalcular_finalizacion", usuario="s7", actividad="ASG", pista="INCOMPLETE")
    s.c("TC-14e.2", "estado_finalizacion", ST[z[1]], origen="TC-14e", usuario="s7", actividad="ASG", nota="la pista se ignora: se recalcula desde los datos")
    s.p("recalcular_finalizacion", usuario="s7", actividad="ASG", pista="UNKNOWN")
    s.c("TC-14e.3", "estado_finalizacion", ST[z[2]], origen="TC-14e", usuario="s7", actividad="ASG")
    caso("TC-14e", "Recalculo de finalizacion tras borrar la nota por debajo (dato inconsistente)", ent([asg("ASG", {"usar_nota": True}, None)], usuarios_extra=[{"id": "s7", "rol": "student", "grupos": []}]), s, tipo="finalizacion", conf="media",
         notas=["Escenario de implementacion (borrado SQL de la nota). Util solo como prueba de que el recalculo parte de los datos y no de la pista."])
    s = S(); b0, b1 = P.obs("TC-14f").split("; ")
    s.p("fijar_estado_masivo", usuario="s8", actividad="M", estado="COMPLETE", masivo=True)
    s.c("TC-14f.1", "eventos_emitidos", int(b0), origen="TC-14f", evento="course_module_completion_updated", nota="actualizacion masiva")
    s.p("fijar_estado_finalizacion", usuario="s8", actividad="M", estado="INCOMPLETE", masivo=False)
    s.c("TC-14f.2", "eventos_emitidos", int(b1), origen="TC-14f", evento="course_module_completion_updated", nota="actualizacion individual")
    caso("TC-14f", "La actualizacion masiva no emite evento de dominio; la individual si", ent([act("M", seguimiento="manual")], usuarios_extra=[{"id": "s8", "rol": "student", "grupos": []}]), s, tipo="finalizacion", conf="media",
         notas=["Depende de tener el log de eventos habilitado en el laboratorio; el contrato util es 'recalculo masivo por job, sin eventos por fila'."])
    # ---------------------------------------------------------------- TC-15
    crit = {"criterios": [{"tipo": "actividad", "actividades": ["A", "B"], "agregacion": "ANY"}, {"tipo": "nota_curso", "minimo": 70}], "agregacion_global": "ALL"}
    e15 = ent([asg("A", {"usar_nota": True}), asg("B", {"usar_nota": True, "requerir_aprobado": True})], usuarios_extra=[{"id": "s15", "rol": "student", "grupos": []}], criterios_curso=crit,
              nota_curso={"max": 100})
    s = S(); s.p("publicar_nota", usuario="s15", actividad="A", valor=40).p("publicar_nota", usuario="s15", actividad="B", valor=40)
    e1, c1 = P.obs("TC-15-1").split("|")
    st1 = e1.split(","); cc1 = [x == "true" for x in c1.split(",")]
    s.c("TC-15-1.1", "estado_finalizacion", ST[int(st1[0])], origen="TC-15-1", usuario="s15", actividad="A", nota="sin requerir aprobado")
    s.c("TC-15-1.2", "estado_finalizacion", ST[int(st1[1])], origen="TC-15-1", usuario="s15", actividad="B", nota="requiriendo aprobado")
    s.c("TC-15-1.3", "criterio_cumplido", cc1[0], origen="TC-15-1", usuario="s15", criterio="actividad A")
    s.c("TC-15-1.4", "criterio_cumplido", cc1[1], origen="TC-15-1", usuario="s15", criterio="actividad B")
    s.p("fijar_nota_curso", usuario="s15", valor=65).p("agregar_finalizacion_curso", usuario="s15")
    s.c("TC-15-2", "curso_completado", P.O("TC-15-2") is not None and False if P.O("TC-15-2") is None else True, usuario="s15", nota="nota de curso 65 < 70")
    s.p("fijar_nota_curso", usuario="s15", valor=70).p("agregar_finalizacion_curso", usuario="s15")
    a3, b3 = P.obs("TC-15-3").split("|")
    s.c("TC-15-3.1", "curso_completado", a3 == "true", origen="TC-15-3", usuario="s15")
    s.c("TC-15-3.2", "fecha_completado_igual_max_criterios", b3 == "true", origen="TC-15-3", usuario="s15")
    s.c("TC-15-3b", "eventos_emitidos", P.O("TC-15-3b"), usuario="s15", evento="course_completed", nota="tras 2 agregaciones")
    s.p("fijar_nota_curso", usuario="s15", valor=50).p("override_finalizacion", usuario="s15", actividad="A", estado="INCOMPLETE", por="admin").p("agregar_finalizacion_curso", usuario="s15")
    s.c("TC-15-4b", "eventos_emitidos", P.O("TC-15-4b"), usuario="s15", evento="course_completed", nota="tras bajar nota y re-agregar")
    s.c("TC-15-4", "curso_completado", P.O("TC-15-4"), usuario="s15", nota="monotonia: un curso completado no se reabre")
    caso("TC-15", "Finalizacion de curso: ANY(actividad) AND nota>=70; monotonia y evento unico", e15, s, tipo="finalizacion",
         fuentes=["TC-15-1", "TC-15-2", "TC-15-3", "TC-15-3b", "TC-15-4b", "TC-15-4"])
    # TC-15-2: valor 'null' => curso no completado (False)
    cases[-1]["esperado"]["comprobaciones"][4]["valor"] = False if P.O("TC-15-2") is None else True
    s = S(); s.p("completar_curso_prerrequisito", curso="pre", usuario="s15", hace_s=86400).p("revisar_criterio_curso", via="cron")
    s.c("TC-15-5", "fecha_criterio_igual_fecha_prerrequisito", P.O("TC-15-5"), usuario="s15", via="cron")
    caso("TC-15-5", "Criterio COURSE por el camino cron: toma la fecha de completado del prerrequisito",
         ent([], criterios_curso={"criterios": [{"tipo": "curso_prerrequisito", "curso": "pre"}]}), s, tipo="finalizacion", estado="corregido_tras_observar", fuentes=["TC-15-5"],
         div=divergencia("NO_COPIAR", "media", "El instante de cumplimiento del criterio COURSE depende del camino: cron => fecha en que se completo el prerrequisito; review() bajo demanda => ahora (TC-15-5b).",
                         "Un unico camino y un unico valor: la fecha de cumplimiento es siempre la del prerrequisito.", "Resultados distintos segun quien dispare la revision son un no determinismo evitable.",
                         esperado_recomendado={"TC-15-5b": True}, afecta=["TC-15-5b"]))
    s = S(); s.p("completar_curso_prerrequisito", curso="pre", usuario="s15", hace_s=86400).p("revisar_criterio_curso", via="bajo_demanda")
    s.c("TC-15-5b", "fecha_criterio", P.O("TC-15-5b").upper(), usuario="s15", via="bajo_demanda", nota="AHORA en Moodle (no la fecha del prerrequisito)")
    caso("TC-15-5b", "Criterio COURSE por revision bajo demanda: fecha = ahora", ent([], criterios_curso={"criterios": [{"tipo": "curso_prerrequisito", "curso": "pre"}]}), s, tipo="finalizacion",
         estado="corregido_tras_observar", div=cases[-1]["divergencia_moodle"] | {"comprobaciones_afectadas": ["TC-15-5b"]})
    return cases


def main():
    P = Perms()
    cases = build(P)
    unused = [i for i in P.unused() if i.startswith("TC")]
    return {"esquema_version": SCHEMA_VERSION, "dominio": "availability-completion", "instancia": INSTANCIA, "escenarios": ESCENARIOS,
            "casos": cases}, {"filas_no_usadas": unused}
