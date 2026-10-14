---
tipo: adr
estado: aceptada
fecha: 2026-10-14
tags: [decision, correo, notificaciones, html, plantilla]
---

# ADR-0059 — Correo en HTML con una plantilla común (y su versión en texto plano)

## Contexto
Todos los correos salían en texto plano (`textContent` en Brevo, `text` en Cloudflare): llegaban sin formato, con los enlaces largos de restablecimiento en crudo. [[0051-cloudflare-email-sending-por-defecto]] dejaba el correo HTML fuera. Se pidió una plantilla elegante pero sencilla para todos los correos.

Correos revisados: restablecer contraseña, bienvenida a cuenta creada por un administrador, aviso de cambio de contraseña, bienvenida al administrador de una institución nueva, todos los avisos (`notification.*`: anuncios, respuestas, moderación, plazos, cierre de actividades, respuesta aceptada, insignias, tareas calificadas y recordatorios, aviso de prueba) y el correo de prueba del portal.

## Decisión
- `EmailMessage` gana el campo opcional `html` (constructor de tres argumentos conservado). Brevo lo envía como `htmlContent` y Cloudflare como `html`, **siempre junto al texto plano** (multipart/alternative: mejor entregabilidad y clientes sin HTML). El proveedor log sigue registrando solo el texto.
- `shared.mail.EmailLayout`: constructor fluido (marca, idioma, preheader, título, párrafos, datos «etiqueta: valor», botón con enlace de respaldo, notas, pie) que produce **las dos versiones a la vez**, así que nunca dicen cosas distintas. HTML con tablas y estilos en línea (lo que respetan Gmail/Outlook), máximo 560 px, una media query solo para estrechar márgenes en móvil.
- Estilo: lienzo hueso `#f4f3ef`, tarjeta blanca con filete superior `#1f1f1d` (el color primario del tema por defecto «aulas»), marca y título en Georgia, cuerpo en la pila de sistema sans, botón oscuro. Neutro a propósito: **no** usa el color ni el logo del tema de la institución (evita depender de `theming` y validar colores arbitrarios en CSS); la marca es el nombre de la institución.
- Seguridad: todo el texto se escapa (los parámetros nunca son HTML), las URL de los párrafos se convierten en enlaces ya escapados, el botón solo admite `http(s)`, `lang` debe ser una etiqueta de idioma y el asunto pierde los caracteres de control.
- Textos: las claves `mail.*` se reparten en `subject`, `preheader`, `heading`, `body`, `action`, `note` (y etiquetas); comunes `mail.layout.fallback` y `mail.layout.footer`. Los avisos usan su `title` como encabezado, su `body` corto como preheader y `notification.email.action` como botón; sus `email.body` no cambian. El correo de prueba del portal pasa a `mail.test.*` (en español).

## Consecuencias
- Sin migración ni cambio de configuración: basta desplegar el backend.
- El texto plano cambia de forma (bloques, «Acción:\nURL», pie tras «—»), pero conserva enlaces y datos.
- Personalizar por institución (color, logo) queda como posible mejora; exigiría URL públicas del logo y validar el color.

Relacionado: [[0035-correo-proveedor-intercambiable]], [[0037-aviso-persistido-correo-derivado]], [[0051-cloudflare-email-sending-por-defecto]], [[0052-bienvenida-con-enlace-y-aviso-de-cambio]]
