---
tipo: adr
estado: aceptada
fecha: 2026-10-11
tags: [decision, correo, asincrono, cola, concurrencia]
---

# ADR-0036 — Envío de correo asíncrono con cola en memoria acotada y sin cola duradera

## Contexto
`PasswordResetService` envía tras el commit y solo si la cuenta existe y está activa. Con un proveedor real, un envío síncrono haría la respuesta de «olvidé mi contraseña» más lenta para cuentas existentes que para inexistentes (enumeración de cuentas por tiempo), y el alta de una institución quedaría retenida hasta 10 s esperando a Brevo. Además, un lote grande no debe provocar 429 ni cientos de conexiones. Decisión del producto: si un correo falla, no se envía.

## Decisión
- `RoutingEmailSender.send` valida la configuración y entrega al `MailDispatcher`, volviendo de inmediato.
- `MailDispatcher`: cola en memoria de `app.mail.send.queue-capacity` (2000) y `app.mail.send.workers` (8) trabajadores sobre hilos virtuales; espera de apagado `send.shutdown-wait` (10 s).
- Los correos que superan a los trabajadores esperan en la cola: un lote de hasta `queue-capacity` no se pierde. Solo con la cola llena el correo se descarta con un aviso.
- Un fallo (4xx, 5xx, 429, tiempo agotado) se registra una vez con el destinatario enmascarado (`a***@dominio`) y no se reintenta.
- Sin cola duradera ni reintentos. «Probar conexión» y «Enviar correo de prueba» son síncronos y no pasan por el despachador.

## Consecuencias
- Los correos pendientes se pierden al apagar, salvo los que terminen dentro de `shutdown-wait`.
- Cada instancia tiene su propia cola: con 2 instancias el paralelismo hacia Brevo es el doble.
- Si Brevo da 429, se baja `send.workers`.
- Si el foro necesita garantías, se añadirá una cola duradera como pieza aparte detrás del mismo `EmailSender`.

Relacionado: [[0035-correo-proveedor-intercambiable]]
