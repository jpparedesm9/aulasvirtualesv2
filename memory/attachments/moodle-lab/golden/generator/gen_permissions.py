"""Genera golden/permissions.json a partir de los resultados de validacion-permisos-restricciones.php (Parte A)."""
from common import INSTANCIA, Perms, divergencia

SCHEMA_VERSION = "1.0.0"
RP, VD, CU, QA = "mod/forum:replypost", "mod/forum:viewdiscussion", "moodle/course:update", "mod/quiz:attempt"
EP, MC, CV = "moodle/user:editownprofile", "moodle/site:managecontextlocks", "moodle/course:view"

MUNDOS = {
    "W1": {
        "descripcion": "Arbol: sistema > catA > {c45 > {f212 (foro), q213 (quiz)}, c46 > f214 (foro)}; sistema > catB > c50.",
        "contextos": [
            {"id": "S", "tipo": "sistema", "padre": None},
            {"id": "catA", "tipo": "categoria", "padre": "S"}, {"id": "catB", "tipo": "categoria", "padre": "S"},
            {"id": "c45", "tipo": "curso", "padre": "catA"}, {"id": "c46", "tipo": "curso", "padre": "catA"},
            {"id": "c50", "tipo": "curso", "padre": "catB"},
            {"id": "f212", "tipo": "modulo", "modulo": "forum", "padre": "c45"},
            {"id": "q213", "tipo": "modulo", "modulo": "quiz", "padre": "c45"},
            {"id": "f214", "tipo": "modulo", "modulo": "forum", "padre": "c46"},
        ],
        "roles": [
            {"id": "student", "arquetipo": "student"}, {"id": "editingteacher", "arquetipo": "editingteacher"},
            {"id": "manager", "arquetipo": "manager"},
            {"id": "user", "arquetipo": "user", "implicito": True, "nota": "todo usuario autenticado, sin asignacion"},
            {"id": "guest", "arquetipo": "guest", "implicito": True, "nota": "cuenta de invitado"},
        ],
        "permisos_base": [  # role_capabilities en el contexto sistema (leidos de la BD de la instancia, 2026-10-06)
            {"rol": "student", "capability": RP, "contexto": "S", "permiso": "ALLOW"},
            {"rol": "student", "capability": VD, "contexto": "S", "permiso": "ALLOW"},
            {"rol": "student", "capability": QA, "contexto": "S", "permiso": "ALLOW"},
            {"rol": "editingteacher", "capability": RP, "contexto": "S", "permiso": "ALLOW"},
            {"rol": "editingteacher", "capability": VD, "contexto": "S", "permiso": "ALLOW"},
            {"rol": "editingteacher", "capability": CU, "contexto": "S", "permiso": "ALLOW"},
            {"rol": "manager", "capability": RP, "contexto": "S", "permiso": "ALLOW"},
            {"rol": "manager", "capability": VD, "contexto": "S", "permiso": "ALLOW"},
            {"rol": "manager", "capability": CU, "contexto": "S", "permiso": "ALLOW"},
            {"rol": "manager", "capability": CV, "contexto": "S", "permiso": "ALLOW"},
            {"rol": "manager", "capability": EP, "contexto": "S", "permiso": "ALLOW"},
            {"rol": "user", "capability": EP, "contexto": "S", "permiso": "ALLOW"},
            {"rol": "guest", "capability": VD, "contexto": "S", "permiso": "ALLOW"},
            {"rol": "guest", "capability": EP, "contexto": "S", "permiso": "PROHIBIT"},
        ],
        "usuarios": [
            {"id": "u10", "tipo": "normal"}, {"id": "u11", "tipo": "normal"}, {"id": "u12", "tipo": "normal"},
            {"id": "u13", "tipo": "normal", "nota": "sin asignaciones ni matriculas"},
            {"id": "guest", "tipo": "invitado"}, {"id": "admin", "tipo": "administrador_sitio"},
            {"id": "anonimo", "tipo": "anonimo", "nota": "userid 0 / sin sesion"},
        ],
        "asignaciones": [
            {"usuario": "u10", "rol": "student", "contexto": "c45", "origen": "matricula"},
            {"usuario": "u11", "rol": "editingteacher", "contexto": "c45", "origen": "matricula"},
            {"usuario": "u12", "rol": "manager", "contexto": "catA", "origen": "asignacion_directa"},
        ],
        "matriculas": [
            {"usuario": "u10", "curso": "c45", "estado": "active"}, {"usuario": "u11", "curso": "c45", "estado": "active"},
        ],
    }
}


def pe(rol, cap, ctx, perm):
    return {"rol": rol, "capability": cap, "contexto": ctx, "permiso": perm, "es_override": ctx != "S"}


def hc(cid, usuario, cap, ctx, esperado, **kw):
    d = {"id": cid, "tipo": "has_capability", "usuario": usuario, "capability": cap, "contexto": ctx, "esperado": esperado}
    d.update(kw)
    return d


def build(P):
    cases = []

    def caso(cid, titulo, consultas, delta=None, div=None, notas=None, conf="alta", fuente=None):
        row = P.row(cid)
        cases.append({
            "id": cid, "fuente": fuente or cid, "grupo": "permisos", "titulo": titulo, "ejecutado": True,
            "verificacion": {"estado": "observado_coincide" if row["ok"] == "OK" else "divergente", "instancia": "Moodle 5.0.11"},
            "confianza": conf, "confianza_original": None, "divergencia_moodle": div,
            "notas": ([row["why"]] if row["why"] else []) + (notas or []),
            "entrada": {"mundo": "W1", "delta": delta or {}}, "consultas": consultas, "descripcion_original": row["scen"]})

    def q1(cid, titulo, ctx, usuario, cap, delta=None, **kw):
        caso(cid, titulo, [hc(cid + ".1", usuario, cap, ctx, P.O(cid))], delta, **kw)

    q1("G01", "Alumno matriculado: permiso heredado del rol en el sistema", "f212", "u10", RP)
    q1("G02", "Contexto fuera de la rama del usuario: sin rol aplicable", "f214", "u10", RP)
    q1("G03", "Override PREVENT del rol en el modulo anula el ALLOW heredado", "f212", "u10", RP,
       {"permisos_extra": [pe("student", RP, "f212", "PREVENT")]})
    q1("G04", "Override en un modulo no afecta al modulo hermano", "q213", "u10", RP,
       {"permisos_extra": [pe("student", RP, "f212", "PREVENT")]},
       notas=["La consulta se hace sobre q213 (hermano de f212 en c45); el override esta solo en f212."])
    v = P.parts("G05", 3)
    caso("G05", "Override ALLOW en el curso se hereda a sus modulos y no a otros cursos",
         [hc("G05.1", "u10", CU, "c45", v[0]), hc("G05.2", "u10", CU, "f212", v[1]), hc("G05.3", "u10", CU, "c46", v[2])],
         {"permisos_extra": [pe("student", CU, "c45", "ALLOW")]})
    v = P.parts("G06", 2)
    caso("G06", "PROHIBIT del rol en categoria no se levanta con ALLOW en el modulo; otro rol no se ve afectado",
         [hc("G06.1", "u10", RP, "f212", v[0]), hc("G06.2", "u12", RP, "f212", v[1])],
         {"permisos_extra": [pe("student", RP, "catA", "PROHIBIT"), pe("student", RP, "f212", "ALLOW")]})
    q1("G07", "Un PREVENT sobre un rol no afecta a otro rol del mismo usuario que si tiene ALLOW", "f212", "u11", RP,
       {"asignaciones_extra": [{"usuario": "u11", "rol": "student", "contexto": "c45"}],
        "permisos_extra": [pe("editingteacher", RP, "f212", "PREVENT")]})
    q1("G08", "PROHIBIT de uno de los roles del usuario domina sobre el ALLOW de otro", "f212", "u11", RP,
       {"asignaciones_extra": [{"usuario": "u11", "rol": "student", "contexto": "c45"}],
        "permisos_extra": [pe("student", RP, "c45", "PROHIBIT")]})
    # G09: cursos accesibles
    v = P.parts("G09", 3)
    caso("G09", "Manager en categoria: capacidad en cursos hijos y lista de cursos accesibles",
         [hc("G09.1", "u12", CU, "c46", v[0]), hc("G09.2", "u12", CU, "c50", v[1]),
          {"id": "G09.3", "tipo": "cursos_accesibles", "usuario": "u12", "capability": CU,
           "esperado": {"incluye": ["c45", "c46"], "excluye": ["c50"]}}],
         notas=["Observado: " + P.obs("G09").split("; ")[2]])
    v = P.parts("G10", 4)
    sw = {"rol": "student", "contexto": "c45"}
    caso("G10", "Cambio de rol (switch role) sustituye los roles reales dentro de su rama",
         [hc("G10.1", "u11", QA, "q213", v[0]),
          hc("G10.2", "u11", QA, "q213", v[1], cambio_rol=sw), hc("G10.3", "u11", CU, "c45", v[2], cambio_rol=sw),
          hc("G10.4", "u11", CU, "c46", v[3], cambio_rol=sw)],
         notas=["Sin switch: editingteacher no tiene mod/quiz:attempt. Con switch a student en c45: lo tiene y pierde course:update."])
    v = P.parts("G11", 5)
    caso("G11", "Administrador del sitio: bypass, doanything=false y switch role",
         [hc("G11.1", "admin", CU, "c46", v[0]), hc("G11.2", "admin", CU, "c46", v[1], doanything=False),
          hc("G11.3", "admin", CU, "c45", v[2], cambio_rol=sw), hc("G11.4", "admin", CU, "c46", v[3], cambio_rol=sw),
          hc("G11.5", "admin", CU, "c46", v[4], sesion_de="u10", nota="consulta hecha desde la sesion de otro usuario (el switch no se comparte)")],
         notas=["El switch role del admin solo afecta a la rama c45; en c46 sigue siendo siteadmin."])
    v = P.parts("G12", 3)
    caso("G12", "Invitado: solo lectura",
         [hc("G12.1", "guest", RP, "f212", v[0]), hc("G12.2", "guest", EP, "S", v[1]), hc("G12.3", "guest", VD, "f212", v[2])])
    v = P.parts("G13", 3)
    caso("G13", "Usuario autenticado sin asignaciones (rol implicito 'user') y usuario anonimo",
         [hc("G13.1", "u13", EP, "f212", v[0]), hc("G13.2", "u13", RP, "f212", v[1]), hc("G13.3", "anonimo", EP, "S", v[2])])
    v = P.parts("G14", 7)
    lock = {"bloqueos_contexto": [{"contexto": "c45", "aplica_a_admin": False}]}
    caso("G14", "Contexto bloqueado: solo lectura salvo gestores de bloqueo",
         [hc("G14.1", "u10", RP, "f212", v[0]), hc("G14.2", "u10", VD, "f212", v[1]), hc("G14.3", "u12", RP, "f212", v[2]),
          hc("G14.4", "admin", RP, "f212", v[3]), hc("G14.5", "admin", RP, "f212", v[4], opciones={"bloqueo_aplica_a_admin": True}),
          hc("G14.6", "u10", MC, "c45", v[5]),
          hc("G14.7", "u10", MC, "c45", v[6], delta={"permisos_extra": [pe("student", MC, "c45", "ALLOW")]})],
         lock, notas=["contextlocking y contextlockappliestoadmin se activaron solo en memoria (ajustes de sitio no tocados)."])
    v = P.parts("G15", 6)
    caso("G15", "Matricula suspendida: las asignaciones de rol siguen y has_capability sigue true; el acceso lo corta is_enrolled(solo activas)",
         [hc("G15.1", "u10", RP, "f212", v[0]),
          {"id": "G15.2", "tipo": "is_enrolled", "usuario": "u10", "curso": "c45", "solo_activas": True, "esperado": v[1]},
          {"id": "G15.3", "tipo": "is_enrolled", "usuario": "u10", "curso": "c45", "solo_activas": False, "esperado": v[2]},
          {"id": "G15.4", "tipo": "usuarios_matriculados_con_capability", "contiene": "u10", "curso": "c45", "capability": RP, "solo_activas": True, "esperado": v[3]},
          {"id": "G15.5", "tipo": "usuarios_matriculados_con_capability", "contiene": "u10", "curso": "c45", "capability": RP, "solo_activas": False, "esperado": v[4]},
          {"id": "G15.6", "tipo": "asignacion_rol_existe", "usuario": "u10", "rol": "student", "contexto": "c45", "esperado": v[5]}],
         {"matriculas_cambios": [{"usuario": "u10", "curso": "c45", "estado": "suspended"}]},
         div=divergencia("NO_COPIAR", "alta",
                         "has_capability(replypost) devuelve TRUE para un alumno con matricula suspendida (la asignacion de rol persiste); el corte lo hace require_login/is_enrolled en cada pagina.",
                         "Un unico punto de autorizacion que incluya el estado de la matricula: suspendida => ninguna capability de contexto de curso (salvo las de lectura propias definidas explicitamente).",
                         "Separar 'permiso' de 'acceso' obliga a recordar ambas comprobaciones en cada endpoint; olvidarla es una fuga de acceso.",
                         esperado_recomendado={"G15.1": False}, afecta=["G15.1"]),
         notas=["Para el test neutral se congelan los 6 valores de Moodle; el esperado_recomendado solo cambia G15.1 si el motor de autorizacion se unifica."])
    v = P.parts("G16x", 2)
    caso("G16x", "Manager de categoria: no matriculado en el curso pero con course:view",
         [{"id": "G16x.1", "tipo": "is_enrolled", "usuario": "u12", "curso": "c45", "solo_activas": True, "esperado": v[0]},
          hc("G16x.2", "u12", CV, "c45", v[1])])
    q1("G17x", "Docente de c45 no tiene permisos en otro curso", "c46", "u11", CU)
    # G17x usa CU en c46 (la consulta real); corregimos el contexto de la consulta
    cases[-1]["consultas"][0]["contexto"] = "c46"
    q1("G18x", "ALLOW en el curso + PREVENT en el modulo: gana el mas cercano", "f212", "u10", RP,
       {"permisos_extra": [pe("student", RP, "c45", "ALLOW"), pe("student", RP, "f212", "PREVENT")]})
    q1("G19x", "PREVENT en el curso + ALLOW en el modulo: gana el mas cercano (reabre)", "f212", "u10", RP,
       {"permisos_extra": [pe("student", RP, "c45", "PREVENT"), pe("student", RP, "f212", "ALLOW")]})
    q1("G20x", "PREVENT en la categoria anula el ALLOW de la definicion del rol en el sistema", "f212", "u10", RP,
       {"permisos_extra": [pe("student", RP, "catA", "PREVENT")]})
    v = P.parts("G21x", 2)
    caso("G21x", "Override ALLOW del rol implicito 'user' en un curso concede la capability a no matriculados",
         [hc("G21x.1", "u13", RP, "f212", v[0]), hc("G21x.2", "u12", RP, "f212", v[1])],
         {"permisos_extra": [pe("user", RP, "c45", "ALLOW")]},
         div=divergencia("NO_COPIAR", "media",
                         "Un override en el contexto del curso sobre el rol implicito 'user' concede la capability a CUALQUIER usuario autenticado, matriculado o no (u13 obtiene replypost).",
                         "Las capabilities de contexto de curso exigen matricula activa o un rol asignado explicitamente; los permisos publicos se modelan con un flag explicito, no con el rol implicito.",
                         "Evita concesiones involuntarias a todo el sitio por un override hecho 'para el curso'.",
                         esperado_recomendado={"G21x.1": False}, afecta=["G21x.1"]))
    q1("G22x", "Cuenta suspendida (user.suspended=1): has_capability no la mira", "f212", "u10", RP,
       {"usuarios_cambios": [{"usuario": "u10", "cuenta_suspendida": True}]},
       div=divergencia("DECIDIR", "media",
                       "El motor de capabilities ignora user.suspended; el bloqueo ocurre en autenticacion/sesion.",
                       "Mantener el motor puro, pero garantizar (con test de integracion) que una cuenta suspendida no obtiene sesion ni tokens validos; o que la autorizacion la compruebe.",
                       "Evita depender de que ninguna ruta salte la capa de autenticacion (p. ej. servicios web con token previo).",
                       esperado_recomendado={"G22x.1": False}, afecta=["G22x.1"]))
    return cases


def main():
    P = Perms()
    cases = build(P)
    unused = [i for i in P.unused() if i.startswith("G")]
    return {"esquema_version": SCHEMA_VERSION, "dominio": "permissions", "instancia": INSTANCIA, "mundos": MUNDOS,
            "casos": cases}, {"filas_no_usadas": unused}
