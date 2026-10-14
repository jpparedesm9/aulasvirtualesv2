---
tipo: adr
estado: propuesta
fecha: 2026-10-14
tags: [decision, cobros, retiros, comision, cifrado]
---

# ADR-0065 — Retiros con comisión, aprobación manual y datos bancarios cifrados

## Contexto
[[0064-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]] acredita las ventas en un libro mayor por institución. El dueño pidió retiros por PayPal o transferencia, aprobados por el superadmin, con aviso de 24 h y comisión del 10 % parametrizable. Spec: `docs/superpowers/specs/2026-10-14-cobros-c-retiros-diseno.md`.

## Decisión
- **El superadmin paga a mano** y marca la solicitud pagada con una referencia única; los Payouts de PayPal quedan para después sobre la misma máquina de estados.
- **La comisión se cobra al retirar** (10 % por defecto) y se **congela en la solicitud**; no hay comisión al vender.
- El dinero se **reserva al solicitar** con asientos de solo añadir; rechazar o cancelar lo devuelve con un ajuste. Una sola solicitud abierta por institución, bajo el bloqueo asesor de la institución.
- Los **datos bancarios se cifran** con la primitiva de los ajustes de plataforma; la API del tenant solo ve los últimos 4 dígitos y cada lectura en claro del portal se audita.
- Capacidad propia `withdrawal:manage` para el administrador principal.

## Alternativas descartadas
- Descontar solo al pagar (permitiría pedir dos veces el mismo saldo).
- Perfil de pago permanente de la institución (más superficie de datos sensibles).
- Bloquear reembolsos tras un retiro.

## Consecuencias
- Riesgo operativo de doble pago humano (mitigado con referencia única) y riesgo legal por custodia de fondos de terceros: requiere revisión legal fuera del código.
- El saldo puede quedar negativo tras reembolsos posteriores al retiro.

Relacionado: [[0064-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]] · [[0060-modelo-de-negocio-dos-modos-de-institucion]] · [[0022-portal-superadmin-separado]]
