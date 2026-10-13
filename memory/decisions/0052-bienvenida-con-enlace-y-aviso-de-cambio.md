---
tipo: adr
estado: aceptada
fecha: 2026-10-13
tags: [decision, correo, autenticacion, bienvenida, contrasena, seguridad]
---

# ADR-0052 — Bienvenida con enlace «crear contraseña» y aviso de cambio de contraseña

## Contexto
Revisión del ciclo de autenticación antes de activar el correo real ([[0051-cloudflare-email-sending-por-defecto]]). Ya funcionaban: recuperación de contraseña (enlace de 1 h, un solo uso, cierra sesiones, silenciosa ante cuentas inexistentes) y bienvenida al administrador de una institución nueva. Faltaban: un correo para las cuentas que crea un administrador (había que pasarle la contraseña temporal a mano) y un aviso cuando cambia la contraseña de una cuenta.

## Decisión
- `identity` publica `UserCreated(userId, sendWelcome)` tras el alta en `POST /api/tenant/users` (`sendWelcome` ausente = true). `auth` lo escucha (sin ciclo de módulos: `auth` ya dependía de `identity`).
- **Bienvenida:** reutiliza el token de recuperación (`password_reset_token`, solo el hash) con validez `app.auth.welcome-link-ttl` (7 días) y la misma página `/reset-password`. Lleva usuario, correo, enlace y la URL de acceso, **nunca la contraseña temporal**, en el idioma de la cuenta (no en el del administrador). Sale tras el commit y un fallo de correo no deshace el alta.
- **Aviso de cambio:** tras `password-reset/confirm` y `password/change` (cuentas de institución), con el enlace a `/forgot-password`, sin token.
- La bienvenida al administrador de la institución añade su correo de acceso y la pista de «¿Olvidó su contraseña?».
- El diálogo de alta de usuarios tiene la casilla «Enviar correo de bienvenida» marcada por defecto.

## Consecuencias
- Pedir una recuperación invalida el enlace de bienvenida pendiente (mismo almacén de tokens): es lo deseable.
- Sin migración.
- Pendiente: recuperación de contraseña del superadmin ([[backlog]]).

Relacionado: [[0015-auth-jwt-stateless]], [[0051-cloudflare-email-sending-por-defecto]], [[0035-correo-proveedor-intercambiable]]
