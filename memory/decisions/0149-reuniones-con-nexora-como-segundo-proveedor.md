---
tipo: adr
estado: aceptada
fecha: 2026-12-06
tags: [decision, calendario, reuniones, nexora, computehub, realtimekit]
---

# ADR-0149: Reuniones con Nexora como segundo proveedor, sin grabar primero

## Contexto
[[0095-reuniones-realtimekit-grabadas-a-r2]] dejó las reuniones en la plataforma con Cloudflare RealtimeKit (0,002 USD por minuto-participante), desplegadas con el interruptor apagado en todas las instituciones y sin probar contra RealtimeKit real. El usuario decidió (2026-12-04, ADR 0019 de ComputeHub) usar **Nexora**, una videoconferencia propia sobre el SFU de Cloudflare que ComputeHub ofrece como servicio «Reuniones» (0,001 USD por minuto-participante). Nexora está desplegado solo en staging (`nexora-staging.kiwikoders.com`); producción de Nexora y del hub no existen.

Spec: `docs/superpowers/specs/2026-12-06-reuniones-con-nexora-diseno.md` (aprobada el 2026-12-06). Plan: `docs/superpowers/plans/2026-12-06-reuniones-con-nexora.md` (9 tareas, sin ejecutar).

## Decisión
Del usuario:
1. **Primero clases en vivo sin grabar** («Sin grabar primero»). La grabación llega con el diseño 4 de Nexora; mientras tanto, los eventos que necesiten grabar siguen con RealtimeKit.
2. **Tope de personas por sala:** 100 por defecto; si hacen falta más, **lo configura el operador en Nexora** (tarea `0017` del backlog de Nexora). AulasVirtuales no envía `maxParticipants` ni lo configura.

Mías, a revisar (con su costo si fallan, en la spec §9):
3. **Proveedor por evento** (`event.meeting_provider` admite `NEXORA`), con proveedor por defecto de la plataforma y anulador por institución, para empezar en `testing` y volver atrás cambiando un valor. Se descartaron sustituir de golpe (pierde la grabación sin vuelta atrás) y un interruptor global (no permite probar en una sola institución).
4. Interfaz `MeetingBackend` con dos implementaciones; id de Nexora en `event.meeting_ref` (no es uuid) y `event.meeting_id = event.id` para eventos Nexora.
5. Medición de minutos con `participantMinutes` de `meeting.ended` (dato real), idempotente por sesión (`event_meeting_session`); la asistencia de certificados sigue contando la entrada.
6. Conexión con solo la clave `nx_` (como el servicio de vídeo), webhook firmado con HMAC y recogida del secreto cada 10 minutos.

## Consecuencias
- Dos clientes conviven hasta que la grabación esté resuelta; después se retira RealtimeKit (código, ajustes, kit de ~585 KB y orígenes de la CSP).
- La sala con Nexora pesa ~39 KB frente a ~585 KB del kit.
- **Sin verificar:** nada contra Nexora real desde AulasVirtuales; en Nexora faltan el cobro en el hub, la prueba de corte, 100 personas, cámara real, Safari y móviles.
- No se despliega a producción hasta que existan el hub y Nexora de producción (claves nuevas); cada paso lo aprueba el usuario.

Relacionado: [[0095-reuniones-realtimekit-grabadas-a-r2]] · [[0099-grabaciones-se-publican-solas]] · [[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]] · [[0146-video-service-errores-de-computehub]] · [[estado-actual]]
