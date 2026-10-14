---
tipo: adr
estado: aceptada
fecha: 2026-10-14
tags: [decision, cobros, planes, paypal, negocio, skool]
---

# ADR-0060 — Modelo de negocio: dos modos de institución (planes por tramo y comunidad estilo Skool)

## Contexto
La plataforma no cobraba nada: cualquier institución se registraba, creaba usuarios sin límite y la IA (configurada globalmente en el portal) no tenía puerta por institución. Se pidió una pasarela de pago (PayPal), planes por número de usuarios, membresías de contenido al estilo Skool, retiros con comisión y cupones. Había que fijar primero **cómo gana dinero la plataforma** y qué significa cada plan para el producto.

## Decisión
Dos fuentes de ingreso y dos **modos** de institución, determinados por el plan contratado:

- **Modo institución (cerrado):** el administrador crea y matricula a sus usuarios. Planes por tramo de usuarios: `FREE` ≤5 ($0), `BASIC` 6–20 ($20/mes), `STANDARD` 21–50 ($50/mes), `PRO` 51–100 ($100/mes); más de 100, «contactar ventas» (el superadmin crea un plan a medida y asigna una suscripción manual). Mensual o anual con descuento (15 % por defecto). El tope cuenta **todos** los usuarios activos o pendientes (admins, docentes y estudiantes).
- **Modo comunidad (abierto, estilo Skool):** plan `COMMUNITY` a $20/mes, **solo mensual**, **sin tope de usuarios**. Los estudiantes se inscriben solos desde la página pública pagando la membresía mensual que fija la institución (precio ≥ 0; una comunidad gratuita es válida). El administrador conserva el alta manual para becados y personal. La plataforma gana una **comisión del 10 %** (parametrizable) al **retirar** fondos; no hay segunda comisión al vender.
- **IA solo con plan pagado.** El plan gratuito muestra «la plataforma incluye IA; se activa con un plan de pago».
- **Vencer no quita acceso:** la institución cae a `FREE`, no puede crear usuarios por encima del tope y pierde la IA; nadie es desmatriculado.
- **Cupones** del superadmin regalan un plan (mensual o anual) durante un periodo.
- Todo es **parametrizable por el superadmin**: planes (precio, tope, activo), descuento anual, días de gracia, comisión de retiro, contacto de ventas, credenciales de PayPal.
- USD único; sin facturas fiscales ni reembolsos automáticos.

Se implementa en tres subproyectos con spec y plan propios: **A** planes de plataforma, PayPal, tope y cupones (`docs/superpowers/specs/2026-10-14-cobros-a-planes-de-plataforma-diseno.md`); **B** membresía de la institución, alta pública y libro mayor; **C** retiros y panel de pagos del portal.

## Alternativas descartadas
- Tope solo de estudiantes (difícil de medir: un usuario cambia de rol).
- Precio por curso en lugar de membresía de toda la institución (más tablas y checkouts; Skool cobra por comunidad).
- Membresía de pago único (sin recurrencia; no es el modelo de Skool).
- Comisión al vender además de la de retiro (doble cobro, difícil de explicar).

## Consecuencias
- Los compradores de membresía son usuarios de la institución; en `COMMUNITY` no cuentan porque no hay tope. Una institución `FREE` que quiera vender debe pasar a `COMMUNITY`: el modelo se sostiene por tramos **o** por comisiones.
- `COMMUNITY` se siembra en A con `active=false` hasta que B entregue la venta.
- Los registros de dinero son tablas globales fuera del respaldo de la institución.

Relacionado: [[0061-paypal-subscriptions-y-webhook]] · [[0035-landing-del-apex-y-directorio-publico]] · [[0023-matricula-metodos-roles-con-origen]] · [[0032-gateway-ia-un-solo-punto-de-entrada]]
