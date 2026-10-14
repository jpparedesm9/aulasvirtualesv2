# Cobros · Subproyecto C — Retiros, comisión y panel de pagos del portal

Fecha: 2026-10-14 · Estado: spec para revisión · ADR: [[0065-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]] · Migración prevista: `V29__withdrawals.sql` · Depende de: B ([[2026-10-14-cobros-b-membresias-de-institucion-diseno]], libro mayor `ledger_entry`) y A (portal, ajustes cifrados).

## 1. Qué entrega C

El administrador de una institución con saldo **disponible** en el libro mayor solicita un retiro (PayPal o transferencia bancaria); el superadmin lo revisa en el portal, lo paga **a mano fuera de la plataforma** y lo marca como pagado con su referencia. La plataforma retiene su **comisión del 10 %** (parametrizable) al retirar. La institución ve el estado y el historial; el superadmin ve solicitudes, historial y cobros de todas las instituciones. Como en Fiverr, se avisa que **el pago no es instantáneo: se procesa en hasta 24 h**.

**Éxito de C:** (1) un administrador con $100 disponibles solicita retirar $100 por PayPal y ve «Recibirás $90,00 (comisión 10 %). Se procesa en hasta 24 h»; (2) el saldo disponible baja al instante y el dinero queda reservado; (3) el superadmin ve la solicitud, la aprueba y la marca pagada con una referencia; la institución recibe un aviso; (4) si el superadmin la rechaza, el dinero vuelve al saldo; (5) los datos bancarios no se leen en claro fuera del portal; (6) dos solicitudes simultáneas nunca superan el saldo.

## 2. Decisiones

| Tema | Decisión | Descartado |
|---|---|---|
| Quién paga | **El superadmin, a mano** (PayPal o banco) y marca «pagada» con referencia. «Los pagos son manuales y no instantáneos» es requisito del dueño | PayPal Payouts API automática (se puede añadir después sobre la misma máquina de estados) |
| Comisión | `billing.withdrawal_commission_pct`, **10 % por defecto**, parametrizable por el superadmin; se calcula **al solicitar** y se congela en la solicitud (cambiar el porcentaje no afecta a solicitudes ya hechas) | comisión al vender (decidido en [[0060-modelo-de-negocio-dos-modos-de-institucion]]) |
| Reserva del dinero | Al solicitar se crea el asiento **`WITHDRAWAL`** por el importe bruto (negativo) y **`COMMISSION`** como parte de ese bruto: el saldo baja de inmediato. Si se rechaza o cancela, un `ADJUSTMENT` positivo lo devuelve. Nada se edita | descontar solo al pagar (permite pedir dos veces el mismo saldo) |
| Mínimo | `billing.withdrawal_min_cents` (por defecto 2 000 = $20) y máximo = saldo disponible | sin mínimo |
| Métodos | `PAYPAL` (correo de PayPal) y `BANK` (titular, banco, país, tipo y número de cuenta, documento). El administrador guarda **un método por solicitud** (dato de la solicitud, no un perfil permanente) | monedero con perfil de pago reutilizable |
| Datos bancarios | Cifrados en reposo con la misma clave y primitiva que los ajustes de plataforma (`SETTINGS_MASTER_KEY`); la API del tenant solo devuelve **los últimos 4 dígitos**; el portal los descifra para pagar y cada lectura se audita | texto plano |
| Quién retira | Capacidad nueva **`withdrawal:manage`** (separada de `membership:manage`), solo para el administrador principal por defecto | cualquier administrador |
| Una a la vez | Una solicitud **abierta** (SOLICITADA/APROBADA) por institución | varias abiertas |
| Reembolsos tras retirar | El saldo puede quedar **negativo**: el siguiente retiro exige saldo positivo y el portal lo ve marcado. No se recupera dinero ya pagado | bloquear reembolsos |

## 3. Estados de la solicitud

```
SOLICITADA ──aprobar──▶ APROBADA ──marcar pagada──▶ PAGADA   (terminal)
    │                       │
    ├──rechazar (motivo)──▶ RECHAZADA                          (terminal, devuelve el saldo)
    └──cancelar (admin)───▶ CANCELADA                          (terminal, devuelve el saldo; solo desde SOLICITADA)
APROBADA ──rechazar/fallo de pago──▶ RECHAZADA                 (devuelve el saldo)
```
Cada transición se hace **bajo el bloqueo asesor de la institución** con relectura del estado, escribe su asiento del libro mayor en la misma transacción y se audita (`platform_audit`/`audit_log`). Una transición repetida es un no-op (idempotente), una inválida responde 409.

## 4. Datos (`V29__withdrawals.sql`)

```sql
CREATE TABLE withdrawal (
  id               uuid PRIMARY KEY,
  tenant_id        uuid NOT NULL REFERENCES tenant(id),
  requested_by     uuid NOT NULL,                       -- usuario de la institución
  status           text NOT NULL CHECK (status IN ('REQUESTED','APPROVED','PAID','REJECTED','CANCELLED')),
  gross_cents      bigint NOT NULL CHECK (gross_cents > 0),
  commission_pct   numeric(5,2) NOT NULL CHECK (commission_pct BETWEEN 0 AND 100),
  commission_cents bigint NOT NULL CHECK (commission_cents >= 0),
  net_cents        bigint NOT NULL CHECK (net_cents >= 0),
  CHECK (gross_cents = commission_cents + net_cents),
  method           text NOT NULL CHECK (method IN ('PAYPAL','BANK')),
  destination_enc  bytea NOT NULL,                      -- JSON cifrado con los datos del método
  destination_hint text NOT NULL,                       -- «pa***@correo.com» / «···· 1234»
  requested_at     timestamptz NOT NULL DEFAULT now(),
  decided_by       uuid,                                -- platform_user
  decided_at       timestamptz,
  paid_reference   text,                                -- referencia del pago externo
  reject_reason    text,
  updated_at       timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX withdrawal_one_open ON withdrawal (tenant_id) WHERE status IN ('REQUESTED','APPROVED');
ALTER TABLE ledger_entry ADD CONSTRAINT ledger_entry_withdrawal_fk FOREIGN KEY (withdrawal_id) REFERENCES withdrawal(id);
```
La comisión y el neto se calculan en **enteros**: `commission = round(gross × pct / 100)` y `net = gross − commission` (sin desbordamiento: `long`).

## 5. API

**Institución** (`withdrawal:manage`), bajo `/api/tenant/withdrawals`:
- `GET /summary` → saldo disponible, pendiente, mínimo, porcentaje vigente y aviso de 24 h.
- `POST /` `{amountCents, method, destination}` → valida mínimo y saldo bajo bloqueo, congela comisión, cifra el destino, crea la solicitud y los asientos. Rate limit por institución.
- `GET /` historial (paginado); `POST /{id}/cancel` (solo SOLICITADA).

**Portal** (`platform-app`, capacidad `billing:manage` de plataforma), bajo `/api/platform/withdrawals`:
- `GET /` con filtro por estado e institución; `GET /{id}` con destino descifrado (auditado).
- `POST /{id}/approve`, `POST /{id}/reject {reason}`, `POST /{id}/paid {reference}`.
- `GET /api/platform/payments` historial unificado: cobros de planes (`PLATFORM_PLAN`), cobros de membresía (`MEMBERSHIP`), reembolsos y retiros, filtrable por institución, tipo y fechas, con totales.
- `GET /api/platform/ledger/{tenantId}` asientos de una institución.
- Ajustes de plataforma (`SettingKeys`): `billing.withdrawal_commission_pct`, `billing.withdrawal_min_cents`, ya editables en la pantalla de planes de A.

## 6. Frontend

- **Administrador:** «Retiros» bajo «Ingresos»: tarjeta de saldo, formulario con vista previa de comisión y neto, aviso de 24 h, historial con estados. El formulario enmascara el número de cuenta y no lo vuelve a mostrar completo.
- **Portal:** «Retiros» (cola por estado, detalle con los datos para pagar y botones aprobar, rechazar con motivo, marcar pagada con referencia) y «Pagos» (historial y totales). Conserva el patrón de tablas y filtros de las pantallas de A.
- i18n es/en; presupuesto de bundle ≤ 300 KB; axe.

## 7. Avisos

Institución: solicitud recibida, aprobada, pagada (con referencia), rechazada (con motivo). Superadmin: solicitud nueva (correo al contacto de plataforma `billing.contact_email` si existe, y contador en el portal).

## 8. Invariantes y riesgos

- El saldo nunca supera lo que hay: toda solicitud toma el bloqueo asesor de la institución, calcula saldo disponible desde `ledger_entry` y solo entonces inserta (prueba de dos solicitudes concurrentes).
- Los asientos son de solo añadir; la reserva y su devolución son asientos distintos.
- Sin lectura en claro de datos bancarios fuera del portal; el cifrado reutiliza el servicio existente (no se inventa criptografía) y las lecturas descifradas quedan en auditoría.
- Cambiar el porcentaje o el mínimo no altera solicitudes ya creadas.
- **Riesgo operativo:** el superadmin paga fuera del sistema; un doble pago por error humano no lo impide el código. Mitigación: `paid_reference` obligatorio y único por solicitud.
- **Riesgo legal:** retener y transferir fondos de terceros puede requerir licencia o contrato según la jurisdicción; este diseño no sustituye asesoría legal y no cubre impuestos ni KYC.

## 9. Supuestos y preguntas abiertas

1. **Mínimo de retiro $20** y **una solicitud abierta a la vez** (supuestos).
2. **Sin KYC** ni verificación de titularidad más allá del criterio manual del superadmin.
3. **Comisión calculada sobre el bruto retirado**, no sobre el total vendido.
4. **El pago se hace fuera**; Payouts de PayPal queda para una fase posterior.
5. **Moneda única USD**; una transferencia internacional puede tener costos del banco que no se cargan a la institución (supuesto: los asume la plataforma).

## 10. Enmiendas surgidas al escribir el plan (2026-10-14)

Detectadas al contrastar la spec con el código real; el plan [[2026-10-14-cobros-c-retiros]] las aplica y prevalecen sobre el texto anterior.

- **E1 · Asientos de la reserva.** La frase «`WITHDRAWAL` por el bruto y `COMMISSION` como parte de ese bruto» descuenta la comisión dos veces. Correcto: `WITHDRAWAL = −neto` y `COMMISSION = −comisión`; el saldo baja en el bruto exacto.
- **E2 · Fecha de los débitos.** Un débito con `available_at = now()` puede no ser visible para una solicitud concurrente y reservar dos veces el mismo saldo. Los débitos llevan `available_at` en 1970 para contar siempre como ya disponibles.
- **E3 · Claves foráneas.** `ledger_entry.withdrawal_id` y las nuevas tablas llevan cascada hacia `tenant` donde la limpieza de pruebas lo exige; los registros de dinero siguen sin borrarse en producción (no hay borrado de instituciones).
- **E4 · Módulo propio.** C es el módulo `withdrawal`: alojarlo en `billing` crearía un ciclo de módulos. Escribe sus propios asientos en el libro mayor.
- **E5 · Nombres reales.** A ya define `billing.payout_fee_pct`; V29 lo renombra a `billing.withdrawal_commission_pct`. `billing.contact_email` no existe y C lo añade. El portal no tiene capacidades propias (todo es `PLATFORM_ADMIN`) ni `audit_log`: C añade la tabla `withdrawal_event` como bitácora de transiciones y lecturas en claro.
- **E6 · Cifrado.** La clase de cifrado es privada de `settings`: C expone un `SecretBox` público sobre la misma clave maestra, sin criptografía nueva.
- **E7 · Referencia de pago.** `paid_reference` es única entre todos los retiros (no solo por solicitud); se añaden `paid_at` y `paid_by`.
- **E8 · «Pagos» del portal** reutiliza la ruta ya existente de A en vez de crear otra.
- **E9 · Concurrencia.** La regla de una solicitud abierta ya impide dos solicitudes simultáneas; la prueba de saldo se hace con la restricción relajada de forma controlada para aislar la comprobación del saldo bajo el bloqueo.
