# Cobros: dinero correcto (proyecto 1 de 4) — diseño

Fecha: 2026-11-09 · Estado: pendiente de aprobación · Enmienda a ADR-0060, 0067, 0068 y 0101.

## 1. Por qué

La revisión integral de pagos del 2026-11-09 encontró que la ingeniería del cobro es sólida, pero el modelo pierde dinero en cinco puntos:

1. El libro mayor acredita a la institución el importe **bruto** de cada venta. La tarifa de PayPal (≈5,4 % + $0,30 por cobro) la absorbe la plataforma, y la comisión (10 / 8 / 5 / 3 % según plan) no la cubre en Pro ni en Campus, ni en ventas pequeñas en los demás.
2. La comisión se calcula **al retirar**, con el plan vigente ese día, sobre todo el saldo acumulado. Una institución acumula en Gratis (10 %), sube un mes a Campus (3 %) y retira todo al 3 %.
3. **Subir de plan** aplica al instante, pero la nueva suscripción empieza a cobrar al final del periodo ya pagado. De Básico anual a Campus en el primer mes son once meses de Campus al precio de Básico.
4. **Aprobar y pagar un retiro no vuelve a mirar el saldo.** Un reembolso que llega después de la solicitud deja el saldo negativo y el retiro se paga igual.
5. Un reembolso y una reversión del mismo pago pueden debitar **más que el pago**; un segundo reembolso parcial **se pierde** (queda una nota) y el remedio documentado, un asiento de ajuste, no tiene ningún camino en la aplicación.

No hay instituciones reales vendiendo todavía: es el momento de corregirlo sin migrar saldos.

Este es el primero de cuatro proyectos acordados con el dueño del producto: **(1) dinero correcto**, (2) cancelación de suscripciones, (3) curso de pago único, (4) alta pública y pulido de flujos. Cada uno tiene su propio diseño y plan.

## 2. Objetivos

- Ninguna venta de membresía deja margen negativo a la plataforma, en ningún plan.
- La comisión de cada venta queda fijada en el momento de la venta y no cambia después.
- Subir de plan nunca regala más de lo que la institución ya pagó.
- Nunca se paga un retiro con el saldo disponible en negativo.
- El libro mayor refleja exactamente lo reembolsado, sea uno o varios reembolsos parciales, sin pasar del importe del pago.
- El superadministrador puede corregir el libro mayor desde el portal, con nota y auditoría.

## 3. Fuera de alcance

- Curso de pago único y acceso por curso (proyecto 3).
- Huecos de cancelación (proyecto 2) y del alta pública (proyecto 4).
- Segunda pasarela de pago o abstracción de proveedor.
- Pagos automáticos a la institución (PayPal Payouts).
- Eventos de disputa de PayPal (`CUSTOMER.DISPUTE.*`) y devolución de una reversión ganada: se corrigen con el ajuste manual del §4.6.
- Reserva porcentual por institución.
- Reembolsos iniciados por la institución.

## 4. Diseño

### 4.1 Venta neta: tarifa del procesador y comisión al vender

Decidido con el dueño: la tarifa del procesador la paga la institución y la comisión de la plataforma se cobra al vender.

Cada cobro de membresía (`PAYMENT.SALE.COMPLETED` de una suscripción de miembro) escribe **tres** asientos en la misma transacción que inserta el pago, todos con el mismo `available_at` (fecha del cobro + días de retención):

| Asiento | Importe |
|---|---|
| `SALE` | + bruto |
| `PROCESSOR_FEE` | − tarifa del procesador |
| `SALE_COMMISSION` | − comisión de la plataforma |

- **Tarifa**: `resource.transaction_fee.value` del evento de PayPal. Si el evento no la trae o no es un número válido, se **estima** con dos ajustes de plataforma nuevos, `billing.processor_fee_bp` (puntos básicos, por defecto 540) y `billing.processor_fee_fixed_cents` (por defecto 30), y el pago queda marcado como estimado. La tarifa nunca supera el bruto.
- **Comisión**: porcentaje del plan vigente de la institución **en el instante de la venta** (`BillingTerms.commissionPct`, que ya resuelve plan, ajuste global y exención), aplicado sobre el **bruto**, redondeo al centavo más cercano (mitad hacia arriba). Tarifa + comisión nunca superan el bruto: si lo hicieran, la comisión se recorta.
- **Institución exenta** (ADR-0103): comisión 0; la tarifa del procesador se le descuenta igual.
- `billing_payment` guarda para cada pago de membresía `fee_cents`, `fee_estimated`, `commission_pct` y `commission_cents`. Son la referencia para reembolsos e informes.
- `PayPalSubscriptionHandler.Sale` lleva la tarifa (nula si no vino).
- Una membresía de precio 0 no genera pago ni asientos, como hoy.

Los asientos de venta siguen siendo únicos por (pago, tipo): un webhook repetido no duplica nada.

### 4.2 Retiros sin comisión

Como la comisión ya se cobró al vender, un retiro nuevo tiene comisión 0: bruto = neto. Las columnas `commission_pct` y `commission_cents` de `withdrawal` se conservan (retiros ya existentes y restricción `gross = commission + net`) y se escriben a 0. El ajuste `billing.withdrawal_commission_pct` deja de aplicarse a los retiros y pasa a ser solo la comisión global **de venta** para los planes que no fijan la suya; su texto en el portal se actualiza. La pantalla de retiros de la institución y la del portal dejan de mostrar la línea de comisión cuando es 0.

Ventas anteriores a este cambio (solo datos de prueba): quedan sin `SALE_COMMISSION` y no se rellenan. Es una decisión del autor del diseño, sostenida en que no hay instituciones reales; si hiciera falta, se corrige con un ajuste manual.

### 4.3 Reembolsos y reversiones

- Cada reembolso o reversión se identifica por una referencia externa guardada en una columna nueva `ledger_entry.external_ref`, única por tipo. Para un reembolso (`PAYMENT.SALE.REFUNDED`) es el id del reembolso (`resource.id`, distinto de `sale_id`). Para una reversión (`PAYMENT.SALE.REVERSED`), cuyo recurso es la propia venta, es el **id del evento** de PayPal (los reintentos de PayPal repiten el id del evento). Así entran **varios reembolsos parciales** del mismo pago, y un evento repetido no duplica. Si PayPal emitiera dos eventos distintos por la misma reversión, el tope del punto siguiente impide debitar de más. (Decisión del autor; no se pudo comprobar con un evento real de sandbox: quien lo construya debe verificar la forma del evento de reversión en sandbox antes de fijar la clave.)
- Bajo el bloqueo de la fila del pago (ya existe), el débito se limita a lo que **queda por reembolsar**: bruto del pago menos la suma de `REFUND` y `REVERSAL` ya asentados de ese pago. Si no queda nada, no se asienta y el evento guarda una nota.
- Por cada débito se devuelve a la institución la parte proporcional de la comisión con un asiento `COMMISSION_REFUND` positivo: `comisión del pago × importe reembolsado / bruto`, redondeado, sin superar la comisión aún no devuelta. La tarifa del procesador **no** se devuelve (PayPal no la devuelve).
- Estos asientos cuentan como disponibles de inmediato y se fechan con la misma constante de época que ya usan las reservas de retiros, no con el reloj de la aplicación: un desfase entre el reloj de la JVM y el de la base de datos no puede dejar un reembolso como «pendiente».
- El pago pasa a `REFUNDED` cuando lo reembolsado alcanza el bruto; con un reembolso parcial sigue `COMPLETED`. (Decisión del autor: hoy pasa a `REFUNDED` con cualquier reembolso.)
- El acceso del miembro no se toca por un reembolso, como hoy.

### 4.4 Subir de plan

Hoy una subida fija el inicio de cobro de la nueva suscripción al final del periodo pagado y aplica el plan nuevo al instante. Pasa a ser:

- Se calcula el **crédito** por lo no consumido del plan actual: `días hasta el próximo cobro de la suscripción vigente × (precio de catálogo de su plan y periodo / días del periodo)`. Solo si la suscripción vigente es de PayPal y tiene periodo por delante; una de cupón o manual no da crédito. No depende del último cobro: una suscripción que aún no ha cobrado porque ella misma nació de una subida con crédito conserva así el valor de sus días gratis en una segunda subida, sin columnas nuevas. Si el último cobro de la suscripción vigente está reembolsado, el crédito es 0. (Decisión del autor.)
- El crédito se calcula **al crear el checkout**, que es donde se fija el `start_time` de PayPal.
- El crédito se convierte en **días del plan nuevo**: `crédito / (precio del periodo nuevo / días del periodo)`, con 30 días por mes y 365 por año, redondeado hacia abajo.
- La nueva suscripción empieza a cobrar en `ahora + esos días`. Con menos de un día, cobra de inmediato.
- El plan nuevo sigue aplicando al instante y la suscripción anterior se cancela al activarse la nueva, como hoy.
- El diálogo de confirmación muestra el crédito y la fecha del primer cobro.

Bajar de plan o cambiar de periodo sin subir no cambia: aplica al final del periodo.

Ejemplo: Básico anual ($250) con once meses por delante ≈ $229 de crédito; Campus anual ($1 690) ⇒ 49 días; el primer cobro de Campus llega en 49 días, no en once meses.

### 4.5 Retiros: saldo revalidado y retención

- **Aprobar** relee el saldo bajo el bloqueo de la institución. Si el saldo disponible es negativo (la reserva del retiro ya está descontada, así que negativo significa que entró un reembolso después), responde 409 con un código nuevo `WITHDRAWAL_BALANCE_NEGATIVE` y el importe. El superadministrador rechaza la solicitud (devuelve la reserva) y la institución vuelve a pedir por lo que tenga. No hay retiro parcial.
- **Marcar pagado** registra una transferencia que ya salió, así que **nunca se bloquea** por saldo. Antes de transferir, el detalle del retiro en el portal muestra el saldo disponible actual y, si es negativo, un aviso destacado «no transfieras: rechaza la solicitud»; si aun así se marca pagado, el saldo queda negativo y se compensa con ventas futuras. (Decisión del autor.)
- `billing.hold_days` pasa de 7 a **14** por defecto y su rango de 0–30 a 0–180. Afecta solo a ventas nuevas.
- La migración **no** sobrescribe ajustes ya guardados en `platform_setting`: si producción tiene `billing.hold_days` o `billing.withdrawal_commission_pct` guardados, siguen con su valor. La sección de despliegue incluye el paso manual de revisarlos en el portal (retención a 14; la comisión guardada pasa a ser la comisión global de venta). (Decisión del autor.)

### 4.6 Ajuste manual desde el portal

En el detalle de cobros de una institución, el superadministrador puede registrar un **ajuste**: importe con signo y nota obligatoria. Escribe un asiento `ADJUSTMENT` (`LedgerService.recordAdjustment`, que ya existe sin llamador), disponible de inmediato, y se audita en `platform_audit`. Es el único camino para corregir el libro mayor y cubre lo que queda fuera de alcance (disputas ganadas, ventas antiguas).

### 4.7 Lo que se ve

- **Ingresos de la institución**: por mes y por pago, bruto, tarifa del procesador, comisión y neto. El saldo disponible y el pendiente ya son netos sin cambiar la consulta.
- **Oferta de membresía**: junto al precio, cuánto recibe la institución por cada cobro con su plan actual (estimado con los ajustes del §4.1).
- **Portal › Pagos**: los ingresos de la plataforma por comisión salen de `SALE_COMMISSION` menos `COMMISSION_REFUND`, ya no de los retiros. Los pagos `ADDON_PACK` tienen su propia categoría y filtro, y su reembolso manual produce su fila.
- Los textos que dicen «comisión al retirar» (landing, «Plan y uso», portal) pasan a «comisión por venta» y mencionan que la tarifa del procesador se descuenta.

## 5. Datos

Migración nueva (la siguiente libre, V43), aditiva:

- `ledger_entry`: tipos nuevos `PROCESSOR_FEE`, `SALE_COMMISSION`, `COMMISSION_REFUND`; columna `external_ref`; la unicidad (pago, tipo) se limita a los asientos de venta (`SALE`, `PROCESSOR_FEE`, `SALE_COMMISSION`); unicidad nueva (tipo, `external_ref`) cuando hay referencia. Los `REFUND`/`REVERSAL` existentes conservan `external_ref` nulo.
- `billing_payment`: `fee_cents`, `fee_estimated`, `commission_pct`, `commission_cents` (nulos fuera de membresías).
- Ajustes de plataforma nuevos del §4.1 y nuevo rango de `billing.hold_days`.

`ledger_entry` sigue siendo de solo añadir.

## 6. Restricciones

- Las reglas vigentes del módulo se mantienen: PayPal nunca dentro de una transacción de base de datos; dinero en centavos enteros; `billing` no depende de `membership` (la SPI `PayPalSubscriptionHandler` es el único puente); `ModularityTest` y `RlsInvariantTest` siguen en verde.
- USD único.
- El código y la documentación van en español, como el resto del módulo.

## 7. Queda a criterio de quien lo construye

Nombres de clases y métodos, forma exacta de los DTO y de las pantallas, reparto en tareas, y cómo se parte la migración.

## 8. Pruebas mínimas

- Venta con tarifa en el evento, sin tarifa (estimada) y con tarifa + comisión mayores que el bruto.
- Comisión fijada al vender: cambiar de plan después no altera asientos existentes; institución exenta.
- Webhook de venta repetido: sin duplicados.
- Dos reembolsos parciales; reembolso + reversión que juntos superan el pago (tope); evento de reembolso repetido; devolución proporcional de comisión.
- Reembolso con el reloj de la aplicación adelantado respecto a la base de datos.
- Subida con crédito (mensual y anual), subida desde cupón (sin crédito), bajada (sin cambio).
- Aprobar y pagar con saldo negativo ⇒ 409; rechazar devuelve la reserva.
- Retiro nuevo con comisión 0.
- Ajuste manual: nota obligatoria, auditoría, efecto en el saldo.
- Portal › Pagos: comisión por venta y categoría de paquetes.

## 9. Documentación al terminar

ADR nuevo que enmienda 0060, 0067, 0068 y 0101; `memory/context/estado-actual.md`; `memory/knowledge/aprendizajes.md`; sección de despliegue en `docs/deploy.md`; `CHANGELOG.md`.
