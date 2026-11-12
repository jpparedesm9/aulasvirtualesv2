---
tipo: adr
estado: aceptada
fecha: 2026-11-12
tags: [decision, frente-c, certificados, emision, cola, fechas, verificacion]
---

# ADR-0113: Certificados: emisión por una cola de actos de la persona y un solo día impreso

## Contexto
La entrega 2 del frente C ([[0111-certificados-dos-tipos-plantillas-listas-y-foto-al-emitir]]) emite, regenera, revoca y verifica certificados. Varias decisiones de la ejecución las ve una persona y no estaban escritas fuera del libro de la ejecución ni de `docs/deploy.md` §43. La revisión final pidió dejarlas en un ADR.

## Decisión
- **Emisión automática solo por actos de la persona.** Cada acto suyo (completar un ítem, entregar, entrar a una sesión) encola una revisión en la misma transacción del acto. Un trabajo procesa la cola cada 30 s. Los cambios del personal nunca emiten solos: dejan a los nuevos en «Cumple» para «Emitir a todos».
- **Quien ya cumplía recibe el suyo al hacer algo en el curso**, sin esperar a «Emitir a todos».
- **Un certificado revocado no se reemite solo**, ni con «Emitir a todos». Solo se emite de nuevo a mano, con código nuevo.
- **La cola reintenta con espera creciente.** Un fallo (por ejemplo, el almacenamiento caído) aplaza el reintento de forma exponencial y la cola se rinde solo pasado un plazo de al menos 24 h. Cinco intentos seguidos se gastaban en unos 2,5 minutos.
- **Un solo día impreso.** La fecha de un certificado es el día en la zona de la plataforma (`app.certificate.zone`, America/Guayaquil). El PDF, la verificación pública, «Mis certificados», la lista de la institución y LinkedIn muestran ese mismo día (`issuedOn`, `revokedOn`). El navegador nunca convierte la zona.
- **La verificación pública funciona con la institución suspendida**: también la página `/verificar`, no solo la API. El límite de 30 consultas por minuto se cuenta por visitante.
- **«Emitir a todos los que cumplen» actúa sobre las filas que se ven** (la lista no está paginada) y cuenta solo a quien no tiene ningún certificado de ese tipo.
- **Las fechas y la marca de la página pública salen de la respuesta de verificación**, no del tema de la institución.

## Alternativas descartadas
- Revisar a todos los participantes en cada cambio del personal: emitía por actos ajenos a la persona, contra la spec §4.6.
- Formatear las fechas en el navegador con la zona del perfil: el día podía no coincidir con el del PDF.
- Rendirse tras 5 intentos sin espera: una caída corta del almacenamiento dejaba a estudiantes sin su certificado automático, sin aviso.

## Consecuencias
- El despliegue conjunto aplica V51 y V52 (y V53 si la ronda final la añade) en orden. Ver `docs/deploy.md` §42 y §43.
- La lista de participantes sigue sin paginar. Paginarla queda para después.
- El correo del aviso enlaza a «Mis certificados» y no adjunta el PDF.

Relacionadas: [[0112-tarea-cerrada-sin-entrega-resuelve-la-aprobacion-no-la-participacion]].
