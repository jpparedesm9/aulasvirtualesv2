---
tipo: adr
estado: aceptada
fecha: 2026-10-11
tags: [decision, notificaciones, frontend, sondeo, rendimiento]
---

# ADR-0038 — La campana sondea el contador cada 60 s en lugar de usar tiempo real

## Contexto
La campana debe mostrar avisos nuevos sin recargar. El tiempo real (SSE o WebSocket) exige conexiones largas por usuario y un canal de difusión entre las dos instancias de `app`, sin Redis ni cola de mensajes en la plataforma.

## Decisión
- El frontend pide `GET /api/tenant/notifications/unread-count` al montar y cada 60 s, **en pausa con la pestaña oculta**, y una vez más al volver a verla o enfocar la ventana, al abrir el panel y al marcar avisos. La constante vive en un único módulo (`POLL_MS`).
- La consulta es acotada (tope `unread-cap`, 100) y usa el índice parcial de no leídos.
- La lista y la campana comparten estado mediante el evento del navegador `NOTIFICATIONS_CHANGED`: marcar en una pide el contador al instante en la otra.
- Estimación de carga: con 5000 usuarios conectados, unas 80 peticiones por segundo.

## Consecuencias
- Un aviso nuevo tarda hasta 60 s en aparecer.
- No hay conexiones abiertas ni estado compartido entre instancias.
- Mover a SSE cuando el sondeo se vea en las métricas (cerca de ese orden de carga, o cuando el foro exija inmediatez): el contrato del hook `useUnreadCount` y el evento `NOTIFICATIONS_CHANGED` se conservan; solo cambiaría el origen de los avisos de cambio, con difusión entre instancias (p. ej. `LISTEN/NOTIFY`, como en [[0033-cupo-global-de-concurrencia-en-postgres]]).

Relacionado: [[0037-aviso-persistido-correo-derivado]]
