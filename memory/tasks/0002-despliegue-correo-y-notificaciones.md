---
tipo: tarea
estado: pendiente
fecha: 2026-10-12
tags: [tarea, despliegue, correo, notificaciones, cloudflare-email, brevo, produccion]
---

# Desplegar y verificar correo y notificaciones (pendiente en local/producción)

Ambos módulos están **fusionados en `main` y subidos**, pero **no desplegados**. Esta nota es el guion para retomarlo. Contexto: [[0035-correo-proveedor-intercambiable]] · [[0036-envio-asincrono-acotado-sin-cola-duradera]] · [[0037-aviso-persistido-correo-derivado]] · [[0038-sondeo-en-lugar-de-tiempo-real]] · [[estado-actual]] · [[foro-hoja-de-ruta]] · [[infra-produccion]].

- [ ] Respaldo de la base antes de migrar (como en V16: `pre-v17-<fecha>.dump`) y probar **V17** sobre una copia de producción.
- [ ] Reconstruir `app` ×2 y `platform-app`, y los Workers del frontend (`docs/deploy.md` §13 correo, §14 notificaciones).
- [ ] **Usuario:** (cambio de decisión 2026-10-13, [[0050-cloudflare-email-sending-por-defecto]]) dar de alta `aulasvirtuales.cloud` en Cloudflare → Email Service → Email Sending, crear un token con el permiso de cuenta «Email Sending: Edit» y, en el portal `/console/settings/mail`, dejar el proveedor **Cloudflare** con Account ID, token y remitente `noreply@aulasvirtuales.cloud`; pulsar «Probar conexión» y después «Enviar correo de prueba» (el permiso y el dominio solo se comprueban al enviar). Brevo queda como alternativa (si respondiera 401 con la clave correcta, revisar *Authorized IPs*).
- [ ] Ejecutar `infra/smoke-mail.sh` y `infra/smoke-notifications.sh`. El segundo **nunca se ha corrido contra un despliegue real**; si da 404 puede faltar la cabecera `X-Forwarded-Host` (resolución del tenant por host).
- [ ] Como administrador de una institución: `/profile/notifications` → «Enviar aviso de prueba»; comprobar campana (sondeo 60 s) y correo.
- [ ] Revisar el bundle tras desplegar: ruta más pesada 297 KB de 300 KB.

Volver a [[backlog]].
