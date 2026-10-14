---
tipo: adr
estado: propuesta
fecha: 2026-10-14
tags: [decision, cobros, membresia, libro-mayor, matricula, paypal]
---

# ADR-0064 — Membresía de la institución: matrícula por membresía y libro mayor

## Contexto
[[0060-modelo-de-negocio-dos-modos-de-institucion]] fija que una institución en modo comunidad vende una membresía mensual de toda la institución y que la plataforma gana en el retiro. Hoy no hay alta pública de usuarios, ni matrícula institucional, ni registro del dinero por institución. Spec: `docs/superpowers/specs/2026-10-14-cobros-b-membresias-de-institucion-diseno.md`.

## Decisión
- Un módulo nuevo `membership`; `billing` publica los eventos de PayPal que no son de planes de plataforma y `membership` los atiende (sin ciclo de módulos).
- Suscripción del miembro en **PayPal Subscriptions** con un *billing plan* por (institución, precio), creado perezosamente; el miembro conserva el precio con el que contrató.
- El acceso es un **método de matrícula `MEMBERSHIP`** por curso, sincronizado con la membresía vigente (patrón de cohorte); al vencer la matrícula se suspende y se conserva el progreso. No hay rol en el nodo raíz.
- **Libro mayor de solo añadir** `ledger_entry` con asiento único por (pago, tipo); saldo disponible = asientos con `available_at <= now()`; retención `billing.hold_days` (7 por defecto) por reembolsos y disputas.
- Alta pública solo en instituciones con venta abierta: cuenta PENDING hasta la primera aprobación de PayPal (precio > 0) o la confirmación del correo (precio 0).
- El plan `COMMUNITY` pasa a `active=true`.

## Alternativas descartadas
- Rol de miembro en el nodo raíz (abre cursos ocultos y borradores).
- Comisión al vender o PayPal Commerce Platform con reparto automático (onboarding por institución).
- Tablas con RLS para los registros de dinero (el portal las lista entre instituciones).

## Consecuencias
- Reembolsos y disputas pueden dejar el saldo negativo.
- Una institución que vence su plan no corta a sus miembros: solo cierra altas nuevas.
- El alta pública abre una superficie de abuso (cuentas anónimas): límites por IP e institución.

Relacionado: [[0060-modelo-de-negocio-dos-modos-de-institucion]] · [[0061-paypal-subscriptions-y-webhook]] · [[0063-ciclo-de-vida-paypal-un-solo-plan-vivo-y-bajas-confirmadas]] · [[0023-matricula-metodos-roles-con-origen]] · [[0065-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]]
