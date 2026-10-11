---
tipo: adr
estado: aceptada
fecha: 2026-10-11
tags: [decision, notificaciones, correo, transacciones, preferencias]
---

# ADR-0037 — El aviso es una fila persistida en la transacción del productor; el correo es una entrega derivada y de mejor esfuerzo

## Contexto
El foro, las calificaciones y otros módulos necesitan avisar a usuarios (campana y correo). Hace falta que el aviso no exista si el hecho que lo origina se revierte, que un fallo de correo no rompa al productor, y que cada usuario controle qué recibe.

## Decisión
- `Notifications.publish` inserta una fila por destinatario en `notification` **dentro de la transacción del productor** (o en una propia si no hay): si el productor revierte, los avisos también.
- El correo es **derivado**: se pide solo a los destinatarios de modo `ALL`, se marca con `email_requested_at` y se compone y entrega **tras el commit** por `EmailSender` (asíncrono, sin reintentos, ver [[0036-envio-asincrono-acotado-sin-cola-duradera]]). Cada correo tiene su propia captura de errores.
- Modos por destinatario: `ALL` (campana y correo), `IN_APP` (solo campana) y `NONE` (no se crea fila). Precedencia: tipo obligatorio, su modo por defecto; si no, preferencia del curso, luego la del tipo, luego el modo por defecto del tipo. Solo se guardan excepciones al valor por defecto.
- Se descartan el actor, los nulos, los duplicados y las cuentas no activas.
- Tope de `app.notifications.max-email-per-publish` (1500) correos inmediatos por publicación; el resto queda solo en la campana, con un aviso en el log.
- No se usan eventos en memoria (se perderían al apagar y se ejecutarían fuera de la transacción) ni una tabla *outbox* con reenvío (complejidad que el producto no pide: si un correo falla, no se envía).

## Consecuencias
- Un fallo de correo no afecta al productor ni a los demás; los registros de fallo llevan el id de usuario, el código del tipo y la clase de la excepción, nunca la dirección, los parámetros ni el mensaje.
- El tope de 1500 deja 500 plazas libres en la cola de correo de 2000.
- Las preferencias y los avisos quedan fuera del respaldo de la institución: al restaurar, se vuelve a los valores por defecto.
- Los textos se generan al leer (el aviso guarda código y parámetros), así que cambian de idioma con la sesión y un tipo retirado se muestra con un texto genérico hasta que la retención lo borra.
- Si el foro necesita garantías de entrega, se añadirá una cola duradera detrás del mismo `EmailSender`.

Relacionado: [[0035-correo-proveedor-intercambiable]], [[0036-envio-asincrono-acotado-sin-cola-duradera]], [[0038-sondeo-en-lugar-de-tiempo-real]]
