---
tipo: adr
estado: aceptada
fecha: 2026-10-14
tags: [decision, cobros, retiros, comision, cifrado]
---

# ADR-0068 — Retiros con comisión, aprobación manual y datos bancarios cifrados

## Contexto
[[0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]] acredita las ventas en un libro mayor por institución. El dueño pidió retiros por PayPal o transferencia, aprobados por el superadmin, con aviso de 24 h y comisión del 10 % parametrizable. Spec: `docs/superpowers/specs/2026-10-14-cobros-c-retiros-diseno.md`.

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

Relacionado: [[0069-secretbox-cifrado-de-datos-de-otros-modulos]] · [[0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]] · [[0060-modelo-de-negocio-dos-modos-de-institucion]] · [[0022-portal-superadmin-separado]]

## Desviaciones al implementar
Lo que se construyó difiere de la propuesta en estos puntos (rama `feat/cobros-b-membresias`, V31; spec §10 y §11 del diseño):

- **Módulo propio `withdrawal`**: `billing` no puede alojarlo (ciclo con `membership`). Escribe sus propios asientos en `ledger_entry` (siempre con `withdrawal_id`) desde `WithdrawalLedgerStore`; B sigue siendo dueño de las filas con `payment_id`.
- **Cifrado con `SecretBox`** sobre `SettingsCipher` ([[0069-secretbox-cifrado-de-datos-de-otros-modulos]]): el AAD enlaza **institución y retiro** (`withdrawal:{tenantId}:{withdrawalId}`), así un blob no se puede mover a otra fila. `SETTINGS_MASTER_KEY` es obligatoria en la aplicación y **no hay rotación**: cambiarla deja ilegibles los destinos guardados; sin clave, solicitar responde `WITHDRAWAL_UNAVAILABLE`.
- **Asientos:** `WITHDRAWAL = −neto` y `COMMISSION = −comisión` (el texto original descontaba la comisión dos veces); devolver es un `ADJUSTMENT +bruto`. Aprobar y pagar no escriben asiento.
- **Filas de reserva fechadas en la época** (`available_at = 1970-01-01`): una transacción que empezó antes del commit de otra solicitud sigue contando el débito como disponible. La **devolución usa la misma constante de época** (arreglo de un desajuste entre el reloj de la JVM y el de la base de datos que dejaba el dinero devuelto como «pendiente» y hacía inestable una prueba).
- **Auditoría de lecturas en claro en dos sitios:** `platform_audit` (`withdrawal.destination.read`) y `withdrawal_event.DESTINATION_READ`. Las auditorías de transición de plataforma (aprobar, rechazar, pagar) las escribe el controlador **después** del commit; `withdrawal_event` es la bitácora atómica (pendiente: moverlas dentro de la transacción, ver [[backlog]]).
- **Comisión congelada al solicitar** (porcentaje y comisión en la fila); cambiar `billing.withdrawal_commission_pct` (renombre del `billing.payout_fee_pct` de A, 0–50) no toca solicitudes existentes.
- **Reglas de solicitud:** una solicitud abierta por institución (índice único parcial como respaldo del bloqueo), **tope de 5 solicitudes por institución en 24 h** (cuentan canceladas y rechazadas) más 10/min por IP configurable (`app.rate-limit.withdrawal-request-per-minute`).
- **`paid_reference` única entre todas las instituciones** (índice único; la carrera responde 409 `error.withdrawal.reference-taken`), con `paid_at` y `paid_by`.
- **«Pagos» unificado pierde `planCode` y `refundedAt`** (Q12): el endpoint unificado no los lleva; el reembolso se ve como fila `REFUND` aparte. Pendiente en [[backlog]].
- **Detalle descifrado cargado en el servidor** (`page.tsx` del portal): los datos viajan en el HTML/RSC y pueden quedar en la caché del enrutador y en bfcache sin una nueva lectura auditada al volver con «atrás»; se mitiga sin `prefetch` ni refetch automático (ver [[aprendizajes]]).
- **Portal solo en el host de plataforma:** `PLATFORM_ADMIN_API_ENABLED_APP` debe ser `false` en `app`; el humo (`infra/smoke-withdrawals.sh`) lo sondea.
- **Limitaciones aceptadas:** los reembolsos parciales extra de B (ADJUSTMENT manual) no aparecen como `REFUND` en «Pagos»; las ventas y reembolsos de B no toman el bloqueo de retiros, así que un reembolso simultáneo puede dejar el saldo negativo.
