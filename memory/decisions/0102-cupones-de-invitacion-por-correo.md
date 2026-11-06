---
tipo: adr
estado: aceptada
fecha: 2026-11-06
tags: [decision, cobros, cupones, correo, registro, prueba]
---

# ADR-0102: Cupones de invitación por correo (un solo uso, duración en días, canje al registrarse)

## Contexto
El usuario quiere una herramienta para que prospectos **prueben la plataforma**: enviar cupones a una lista de correos, de un solo uso y que cubran el rango de tiempo que se configure. Los cupones existentes (ADR-0060, spec A §9) regalan **un periodo entero** del plan (mes o año), se crean uno a uno y solo los canjea el administrador de una institución **ya creada** desde su panel. Para un prospecto eso son tres pasos (recibir código por fuera, registrarse, buscar «Plan» y pegar el código) y la duración no se puede ajustar.

## Decisión
La manera más sencilla, apoyada en lo que ya existe (tabla `billing_coupon`, `CouponService.redeem`, `EmailLayout`, registro público):

1. **Migración V41 (aditiva)**: `billing_coupon` gana `recipient_email`, `grant_days` (1–730), `sent_at` y `batch_id`. Un cupón con `grant_days` regala ese número de días en lugar de un periodo; todo lo demás (activo, caducidad, máximo de canjes, canje atómico) no cambia. Los cupones antiguos siguen igual.
2. **Envío por lote** desde el portal (`POST /api/platform/billing/coupons/send`): lista de correos (limpiados, en minúsculas, sin repetidos, hasta 200), plan, duración en días, «canjeable hasta» opcional, mensaje opcional e idioma. Por cada correo se crea **un cupón de un solo uso** (`max_redemptions = 1`) y se envía al momento un correo con el código, el plan, la duración, la fecha límite y un botón a `https://<dominio base>/register?cupon=<código>`. El resultado devuelve creados, enviados, fallidos y correos no válidos; un fallo de correo deja el cupón creado sin `sent_at` para **reenviarlo** (`POST /coupons/{id}/send`) o copiar el código.
3. **Canje al registrarse**: `TenantRegistration` acepta `couponCode` opcional. Tras activar la institución, `TenantProvisioningService` llama a la SPI **`tenancy.RegistrationCoupons`** (implementada en `billing`, patrón de `identity.UserSlotGuard`, ADR-0062) que canjea con el mismo `CouponService.redeem`. Es **de mejor esfuerzo**: un código inválido, usado o caducado nunca impide el registro; el resultado trae `coupon` (plan y fecha de fin) o nulo, y la pantalla final lo muestra. El asistente precarga el código desde `?cupon=` y lo ofrece como campo opcional en el paso del administrador.
4. El cupón **no está ligado al correo del destinatario**: el código es secreto, de un solo uso y personal por convención; quien lo reciba reenviado puede usarlo. Se acepta a cambio de no complicar el registro con validaciones de correo.
5. La duración se cuenta desde el canje (`now + grant_days`), no desde el envío; «canjeable hasta» es la única fecha fija.

## Alternativas descartadas
- Enlace mágico que cree la institución sola: exigiría un flujo de registro paralelo; el asistente actual con el código precargado hace lo mismo con un campo.
- Tabla de campañas aparte: `batch_id` y la nota bastan para agrupar; la lista del portal muestra destinatario, estado de envío y canje.
- Cupón ligado al correo del administrador: complica el registro (el prospecto puede registrarse con otro correo) sin ganar seguridad real.
- Envío por el carril masivo de `EmailSender.sendBulk`: es por institución y descarta si falta sitio; los lotes son pequeños (≤ 200) y van por el carril transaccional.

## Consecuencias
- Un prospecto pasa de correo a institución con plan de prueba activo en un solo formulario.
- El superadmin ve por cupón a quién se envió, cuándo y si se canjeó, y puede reenviar.
- `grant_days` también sirve en el cupón manual (campo opcional «Duración (días)»).
- Código nuevo de error `MAIL_FAILED` (503) para el reenvío fallido; `BILLING_STATE` (409) al reenviar un cupón sin destinatario, canjeado o inactivo.
- Pruebas: `CouponFlowTest` (5 casos nuevos: lote, validación, fallo y reenvío, registro con cupón válido/inválido/usado, cupón manual por días); frontend `coupons-view`, `register-wizard` y `done-view`.
- Despliegue: `docs/deploy.md` §35 (V41 aditiva, sin variables ni ajustes nuevos).

Relacionado: [[0060-modelo-de-negocio-dos-modos-de-institucion]] · [[0062-derecho-derivado-tope-de-usuarios-y-puerta-de-ia]] · [[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]] · [[0059-correo-html-con-plantilla-comun]]
