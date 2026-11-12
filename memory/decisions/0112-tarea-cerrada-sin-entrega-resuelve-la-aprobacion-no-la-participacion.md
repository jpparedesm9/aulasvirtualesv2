---
tipo: adr
estado: aceptada
fecha: 2026-11-12
tags: [decision, frente-c, certificados, criterios, nota, tareas]
---

# ADR-0112: Una tarea obligatoria cerrada sin entrega resuelve la aprobación, no la participación

## Contexto
La spec del frente C (§4.3) dice que una tarea obligatoria sin entrega pasada su fecha de cierre cuenta **0** en la nota provisional y queda «resuelta». Pero la misma tarea es un ítem obligatorio del criterio común (§4.2.1, «una sola marca»), y una tarea solo se completa al entregar. La revisión final de la entrega 1 encontró que, así, quien no entrega una tarea obligatoria se queda «En curso» en los dos certificados para siempre: el 0 de §4.3 no cambiaba ningún resultado. Esto amplía [[0111-certificados-dos-tipos-plantillas-listas-y-foto-al-emitir]].

## Decisión
- **Aprobación:** una tarea obligatoria cerrada sin entrega (la fecha de corte si la tiene; si no, la de entrega) cuenta como **hecha** en el criterio común. Vale 0 en la nota: quien llega a la nota mínima con ese 0 cumple; quien no llega queda en «No alcanza la nota mínima».
- **Participación:** esa tarea sigue **pendiente**. La participación exige completar lo obligatorio, y quien no entregó no lo completó.
- **Cómo:** `CourseGrades.Grade` lleva el conjunto `missedClosed` de cada usuario (el mismo criterio que ya sumaba el 0). `CertificateRules` suma a los completados de la aprobación los obligatorios no completados que están en ese conjunto. Lo que lista el recuadro («Te falta completar») sigue siendo lo pendiente de la participación.

## Alternativas descartadas
- **Dejarla pendiente para los dos:** hace letra muerta el 0 de §4.3 y bloquea para siempre a quien olvidó una tarea pequeña.
- **Darla por hecha para los dos:** daría el certificado de participación a quien no entregó.

## Consecuencias
- Quien no entrega una tarea puede tener el de aprobación (si llega a la nota) sin el de participación. Si se quiere lo contrario, basta con cambiar una línea del evaluador.
- **Un corte de tarea que vence puede ahora hacer que alguien califique.** La entrega 2 lo tendrá en cuenta en los disparadores de §4.6 (repaso periódico).
- Prueba que cruza puertas y evaluador: `MyCertificateStatusFlowTest.closedUnsubmittedAssignmentCountsZeroForApprovalOnly` (por `/me` y por la lista).

Relacionadas: [[0111-certificados-dos-tipos-plantillas-listas-y-foto-al-emitir]].
