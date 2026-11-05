---
tipo: adr
estado: aceptada
fecha: 2026-11-05
tags: [decision, calendario, reuniones, grabaciones, material]
---

# ADR-0099: Las grabaciones de reuniones se publican solas en la unidad

## Contexto
[[0095-reuniones-realtimekit-grabadas-a-r2]] dejaba la publicación al docente («Publicar» en la sección «Grabaciones») y el ítem nacía en borrador. El usuario quiere que los estudiantes vean las reuniones grabadas después, en la sección «Clases síncronas» de la unidad ([[0097-curso-por-unidades-y-apartados]]), sin pasos manuales.

## Decisión
Al quedar `READY`, `RecordingImportJob` publica la grabación si el evento tiene curso y unidad (`event.section_id`): `Materials.publishRecordingAsSystem` (sin comprobar permiso de edición, porque no hay usuario en sesión) crea el vídeo S3 y el ítem `PUBLISHED` en el apartado `LIVE`; después anota `published_item_id`. Es de cortesía y va aparte (como el aviso): un fallo (cuota de vídeo, unidad borrada) se registra y la grabación queda `READY` para publicarla a mano. Eventos sin unidad no se publican solos.

## Consecuencias
- Cada grabación (incluidas las de 3 segundos de una prueba) aparece a los estudiantes; el docente puede ocultarla o borrarla desde el curso. Varias grabaciones por reunión = varios ítems.
- La cuota de vídeo de la institución cuenta desde que se publica sola.
