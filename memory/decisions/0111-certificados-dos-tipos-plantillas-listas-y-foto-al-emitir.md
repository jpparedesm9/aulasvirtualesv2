---
tipo: adr
estado: aceptada
fecha: 2026-11-11
tags: [decision, frente-c, certificados, plantillas, verificacion, criterios, asistencia, nota, permisos]
---

# ADR-0111: Certificados: dos tipos, plantillas listas, foto al emitir y verificación pública

## Contexto
Una institución de capacitaciones pidió certificados (tarjeta 7 de la hoja de ruta, [[0105-hoja-de-ruta-de-requisitos-tecnicos-y-calificador-primero]]). La plataforma no tenía «curso culminado», nota final, PDF ni verificación pública. El usuario pidió basarse en la experiencia del mercado; la investigación (`docs/superpowers/specs/2026-11-11-frente-c-certificados-investigacion-mercado.md`) comparó unas 20 plataformas y la práctica del SAE en Ecuador.

## Decisión
Spec `docs/superpowers/specs/2026-11-11-frente-c-certificados-diseno.md` (aprobada el 2026-11-11 tras la revisión de un constructor independiente):
- **Dos tipos por curso, independientes:** participación (ítems obligatorios completados, asistencia mínima opcional, visto bueno opcional) y aprobación (lo mismo más nota mínima, 70 % por defecto). Quien aprueba recibe los dos.
- **Nota provisional** hasta el calificador del frente E: suma de puntos sobre suma de máximos de las tareas obligatorias; sin entrega pasada la fecha de cierre cuenta 0.
- **Asistencia:** solo sesiones virtuales de la plataforma celebradas desde el despliegue, con la entrada ligada al evento.
- **Elegibles:** rol de estudiante con cualquier matrícula (vigente, vencida o suspendida).
- **Plantillas con diseños listos** (opción A de los bocetos): estilo, color, logo, hasta 3 firmas y datos que se encienden o apagan. Sin arte propio ni editor libre.
- **Un certificado emitido es una foto:** cambiar plantilla o criterios no lo toca; regenerar conserva código y fecha; revocar exige motivo y conserva el registro.
- **Emisión automática solo por un acto sobre la persona;** un cambio del personal deja a los nuevos en «Cumple» para «Emitir a todos».
- **Verificación pública** por código y QR, cédula enmascarada, y sigue funcionando con la institución suspendida.
- **Permisos:** `certificate:issue` (administrador, «Profesor», «Profesor sin edición») y `certificate:manage` (administrador); configurar exige `course:update`; un docente restringido solo actúa sobre sus paralelos.
- **Dos entregas:** (1) criterios y estado (`docs/superpowers/plans/2026-11-11-frente-c-entrega-1-criterios-certificado.md`, V51); (2) plantillas, emisión, PDF, verificación, «Mis certificados», avisos y respaldo. No se despliegan por separado.

## Alternativas descartadas
- Arte propio con datos encima (B) y editor libre (C): el usuario eligió A; quedan para más adelante.
- Solo un certificado para quien aprueba: obligaba a esperar a que la nota fuera definitiva para dar el de participación.
- Contar el RSVP (`event_attendance`) como asistencia: es una intención, no una asistencia.

## Consecuencias
- El completado que marca el propio estudiante cuenta; el resguardo es el visto bueno.
- Todos los ítems existentes quedan obligatorios por defecto.
- Hacen falta datos nuevos: horas del curso, cédula del usuario (la llena la institución), marca «obligatorio», sesión celebrada y entrada por evento.
- El nombre del certificado es el nombre visible que fija la institución.
- La nota cambiará de fuente cuando llegue el calificador (frente E).

Relacionadas: [[0106-paralelo-como-grupo-del-curso-periodo-y-permiso-de-calificar]], [[0109-periodo-academico-solo-lectura-por-modulo-y-foto-fija]].
