---
tipo: adr
estado: aceptada
fecha: 2026-10-11
tags: [decision, correo, brevo, proveedor, ajustes]
---

# ADR-0035 — Correo saliente con proveedor intercambiable por ajuste (Brevo por API, sin SMTP)

## Contexto
El único `EmailSender` era `LoggingEmailSender`: escribía el correo en el log y no enviaba nada, así que recuperar contraseña y el alta de instituciones «funcionaban» sin entregar correo. Hace falta correo real (Brevo) y poder pasar a Amazon SES u otro sin tocar a los llamadores ni redesplegar.

## Decisión
- `EmailSender` (en `shared.mail`) no cambia. Detrás, la interfaz `EmailProvider` con una clase por proveedor (`log`, `brevo`) y `RoutingEmailSender`, que elige el proveedor en cada envío.
- El proveedor se elige con el ajuste de plataforma `mail.provider` (vacío = `log`), no con una variable de entorno; remitente, `reply_to` y la clave API (cifrada con AES-GCM) se editan en el portal superadmin (`/console/settings/mail`), igual que R2, Bunny y la IA.
- Brevo por su API HTTP (`POST /smtp/email`, `GET /account`), no por SMTP: errores precisos y verificación de la clave sin enviar nada.
- Proveedor elegido pero incompleto: el envío falla con mensaje claro; nunca cae al log. Un guardado que lo dejara incompleto se rechaza (422) y no guarda nada.
- Añadir otro proveedor = una clase `@Component`, sus claves en `SettingKeys.MAIL` y el valor permitido de `mail.provider`.

## Consecuencias
- Sin migración y valor por defecto `log`: desplegar no cambia nada hasta configurar Brevo.
- `LoggingEmailSender` desaparece; su lógica pasa a `LogEmailProvider`.
- Una sola configuración para toda la plataforma (el dominio remitente se autentica una vez); remitente por institución queda en el backlog.
- Brevo devuelve 401 con una clave correcta si hay Authorized IPs activas: el mensaje del portal lo menciona.

Relacionado: [[0036-envio-asincrono-acotado-sin-cola-duradera]] · [[0034-cache-de-ia-en-postgres]]
