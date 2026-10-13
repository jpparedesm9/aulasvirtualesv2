---
tipo: adr
estado: aceptada
fecha: 2026-10-13
tags: [decision, correo, cloudflare, proveedor, reintentos, concurrencia]
---

# ADR-0051 — Cloudflare Email Sending como proveedor de correo por defecto, con reintentos ante 429 y 5xx

## Contexto
El correo saliente se diseñó con Brevo ([[0035-correo-proveedor-intercambiable]]) y un despachador en memoria sin reintentos ([[0036-envio-asincrono-acotado-sin-cola-duradera]]). Brevo nunca llegó a configurarse en producción. El producto cambia de decisión: el envío principal será **Cloudflare Email Sending** (API REST `POST /accounts/{id}/email/sending/send`, token Bearer), con Brevo como alternativa elegible por el superadmin, y el remitente configurable (por defecto `noreply@aulasvirtuales.cloud`). Se pidió además el método de envío más eficiente: en paralelo si la API lo admite, o con cola.

Lo que dice la documentación de Cloudflare (2026-10): un mensaje por petición (hasta 50 destinatarios en `to`/`cc`/`bcc`, pero visibles entre sí, así que no sirve para correos personales); sin envío por lotes de mensajes distintos; sin límite por segundo publicado, solo una cuota diaria por cuenta que crece con la reputación; 429 con código `10004` cuando limita la tasa; la guía oficial recomienda reintentar solo 429 y 500 con espera exponencial. La respuesta 2xx agrupa destinatarios en `delivered`, `queued` y `permanent_bounces`. El producto está en beta pública.

## Decisión
- Nuevo `CloudflareEmailProvider` (id `cloudflare`) junto a `BrevoEmailProvider` y `LogEmailProvider`, detrás del mismo `EmailSender`. Ajustes nuevos: `mail.cloudflare.account_id` (32 hex, va en la URL) y `mail.cloudflare.api_token` (secreto, cifrado). `mail.provider` admite `cloudflare|brevo|log`.
- **Por defecto Cloudflare:** sin `mail.provider` guardado, el proveedor efectivo es `cloudflare` si tiene cuenta, token y remitente; si no, `log` (la plataforma sin configurar sigue arrancando y no pierde correos con errores). El formulario del portal preselecciona Cloudflare y propone `noreply@aulasvirtuales.cloud`.
- **Paralelo, no lotes:** cada correo es una petición; el paralelismo lo dan los 8 trabajadores del `MailDispatcher` (hilos virtuales) y HTTP/2 multiplexa las peticiones en una conexión. Se mantiene la cola acotada en memoria (2000).
- **Reintentos acotados** (cambia [[0036-envio-asincrono-acotado-sin-cola-duradera]]): `MailException.retryable()` = 429 o 5xx. El trabajador reintenta hasta `app.mail.send.max-attempts` (3) con espera `retry-backoff` (2 s) doblada en cada intento, ±20 %, tope `max-retry-backoff` (30 s), o la de `Retry-After`. Mientras espera no toma otro correo: la presión del proveedor reduce el ritmo sola. **No** se reintenta sin respuesta (tiempo agotado, red): el correo pudo haber salido y se duplicaría. Tampoco un 4xx.
- `verify` sin enviar: `GET /accounts/{id}/tokens/verify` y, si falla, `GET /user/tokens/verify` (ambos tipos de token sirven). El permiso «Email Sending: Edit» y el alta del dominio solo se comprueban al enviar: el portal lo dice y pide el correo de prueba.
- Un destinatario en `permanent_bounces` es un fallo permanente.
- El cliente HTTP común (`ProviderHttp`: sin redirecciones, plazo total, tope de 64 KiB de respuesta, `Retry-After`) se extrae de Brevo y lo usan ambos proveedores.

## Consecuencias
- Sin migración: desplegar no cambia nada hasta guardar las credenciales de Cloudflare en el portal.
- Un correo puede tardar hasta ~6 s más en salir si el proveedor limita la tasa; con 429 sostenidos hay que bajar `send.workers`.
- Correos en espera de reintento se pierden al apagar (igual que los encolados).
- Sigue fuera: cola duradera, eventos de entrega de Cloudflare (Queues), correo HTML.

Relacionado: [[0035-correo-proveedor-intercambiable]], [[0036-envio-asincrono-acotado-sin-cola-duradera]], [[0037-aviso-persistido-correo-derivado]]
