# Cobros · Subproyecto B — Membresía de la institución, alta pública de miembros y libro mayor

Fecha: 2026-10-14 · Estado: spec para revisión · ADR: [[0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]] · Migración prevista: `V30__membership.sql` · Base: `main` en `a01a451` (última migración V27) · Depende de: A (`billing`, PayPal Subscriptions, derecho) · Habilita: C (retiros) en [[2026-10-14-cobros-c-retiros-diseno]].

## 1. Qué entrega B

Una institución en **modo comunidad** (plan `COMMUNITY`, $20/mes, sin tope de usuarios, definido en [[0060-modelo-de-negocio-dos-modos-de-institucion]]) puede **vender una membresía mensual de toda la institución** a personas que se inscriben solas desde su página pública. Cada pago entra a la cuenta PayPal de la plataforma y se **acredita a la institución en un libro mayor**; el administrador ve su panel de ingresos. Retirar el dinero es C.

**Éxito de B:** (1) el administrador de una institución con plan `COMMUNITY` fija el precio de la membresía (≥ 0) y activa la venta; (2) un visitante abre `/unirse` en la página de la institución, crea su cuenta, aprueba la suscripción en PayPal y al volver inicia sesión con acceso a todos los cursos visibles; (3) PayPal cobra cada mes, un pago fallido da gracia y después suspende la matrícula sin borrar progreso; (4) cada pago cobrado, reembolsado o disputado queda en el libro mayor de la institución; (5) el administrador ve saldo, ingresos por mes, miembros y pagos; (6) una institución sin plan `COMMUNITY` vigente no puede abrir ventas.

## 2. Decisiones (y qué se descartó)

| Tema | Decisión | Descartado |
|---|---|---|
| Qué se compra | Membresía **mensual recurrente de toda la institución** (ya decidido con el dueño): acceso a todos los cursos visibles, presentes y futuros | precio por curso; pago único; membresía anual (no pedido; el modelo de A ya soporta añadirlo) |
| Precio | Lo fija el administrador, en centavos USD, **≥ 0**. Con 0 la comunidad es gratuita: no hay PayPal, solo alta con correo confirmado | precio mínimo obligatorio |
| Recurrencia | **PayPal Subscriptions** igual que A: un *billing plan* por (institución, precio) creado perezosamente; la suscripción del miembro con `custom_id = member_subscription.id`; webhook verificado e idempotente de A, ampliado para enrutar por `paypal_subscription_id` en dos tablas | Orders API; cobros fuera de PayPal |
| Dinero | Todo entra a la cuenta de la plataforma. Cada pago cobrado crea un asiento **`SALE`** en el libro mayor de la institución por el **importe bruto**. La comisión del 10 % se resta **al retirar** (C), no al vender ([[0060-modelo-de-negocio-dos-modos-de-institucion]]) | comisión al vender; PayPal Commerce Platform (split automático; exige onboarding de cada institución) |
| Acceso | Nuevo tipo de método de matrícula **`MEMBERSHIP`**: un método por curso, activo solo en modo comunidad. Una membresía vigente matricula al miembro como `student` en todos los cursos visibles; al crearse o hacerse visible un curso se sincroniza; al vencer, las matrículas pasan a suspendidas (se conserva el progreso). Es el mismo patrón que `COHORT` | rol en el nodo raíz (abre cursos ocultos y borradores); matrícula manual curso a curso |
| Alta pública | Ruta `/unirse` y endpoint público. No existe alta pública de usuarios hoy: se añade **solo** para instituciones con venta abierta y se limita por tasa y por institución | abrir el alta en todas las instituciones |
| Verificación de correo | No existe. La cuenta nace **PENDING** (no puede iniciar sesión) y pasa a ACTIVE con la **primera aprobación de PayPal** (precio > 0) o al **confirmar el enlace del correo** (precio 0). El enlace reutiliza el mecanismo de token de restablecimiento | cuenta ACTIVE sin verificar |
| Quién puede vender | `sellingEnabled` del derecho de A (hoy solo se expone, nadie lo consulta). Sin plan `COMMUNITY` vigente: no se abre venta ni se aceptan altas nuevas; **los miembros existentes siguen** (nadie pierde acceso por vencer el plan de la institución) | cortar a los miembros al vencer la institución |
| Reembolsos y disputas | `PAYMENT.SALE.REFUNDED` y `PAYMENT.SALE.REVERSED` crean un asiento negativo; la membresía **no** se cancela sola (decisión manual del administrador). El saldo puede quedar negativo | reembolso automático desde la plataforma |
| Retención | Un cobro queda **no disponible** `billing.hold_days` días (por defecto 7, parametrizable) por reembolsos y disputas; C solo deja retirar lo disponible | disponible al instante |
| Alcance de `COMMUNITY` | B pone `COMMUNITY` en `active=true` y el administrador de una institución `FREE` lo contrata desde «Plan y pagos» con el checkout de A (mensual) | mantenerlo oculto |

## 3. Datos (`V30__membership.sql`)

Tablas **globales sin RLS** (registros de dinero fuera del respaldo, como V27) salvo la oferta, que es de configuración y también global por simplicidad y consulta del portal.

```sql
CREATE TABLE membership_offer (            -- una fila por institución
  tenant_id            uuid PRIMARY KEY REFERENCES tenant(id),
  enabled              boolean NOT NULL DEFAULT false,
  price_cents          int NOT NULL DEFAULT 0 CHECK (price_cents BETWEEN 0 AND 100000),
  title                text CHECK (length(title) <= 80),
  benefits             text CHECK (length(benefits) <= 600),
  paypal_plan_id       text,                -- plan PayPal del precio actual (NULL si precio 0 o sin crear)
  paypal_plan_price    int,                 -- precio con el que se creó ese plan
  updated_at           timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE member_subscription (
  id                      uuid PRIMARY KEY,
  tenant_id               uuid NOT NULL REFERENCES tenant(id),
  user_id                 uuid NOT NULL,                 -- app_user de la institución (sin FK: tabla con RLS)
  price_cents             int NOT NULL CHECK (price_cents >= 0),   -- precio vigente al contratar (se respeta)
  status                  text NOT NULL CHECK (status IN ('PENDING','ACTIVE','PAST_DUE','CANCELLED','EXPIRED')),
  source                  text NOT NULL CHECK (source IN ('PAYPAL','FREE','MANUAL')),
  paypal_subscription_id  text UNIQUE,
  paypal_plan_id          text,
  current_period_start    timestamptz,
  current_period_end      timestamptz,
  cancel_at_period_end    boolean NOT NULL DEFAULT false,
  created_at              timestamptz NOT NULL DEFAULT now(),
  updated_at              timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX member_sub_one_open ON member_subscription (tenant_id, user_id)
  WHERE status IN ('PENDING','ACTIVE','PAST_DUE');

ALTER TABLE billing_payment DROP CONSTRAINT billing_payment_kind_check;
ALTER TABLE billing_payment ADD CONSTRAINT billing_payment_kind_check CHECK (kind IN ('PLATFORM_PLAN','MEMBERSHIP'));
ALTER TABLE billing_payment ADD COLUMN member_subscription_id uuid REFERENCES member_subscription(id);

CREATE TABLE ledger_entry (
  id             uuid PRIMARY KEY,
  tenant_id      uuid NOT NULL REFERENCES tenant(id),
  kind           text NOT NULL CHECK (kind IN ('SALE','REFUND','REVERSAL','WITHDRAWAL','COMMISSION','ADJUSTMENT')),
  amount_cents   bigint NOT NULL,            -- con signo: SALE +, REFUND/REVERSAL/WITHDRAWAL/COMMISSION −
  available_at   timestamptz NOT NULL,       -- cuándo cuenta como disponible
  payment_id     uuid REFERENCES billing_payment(id),
  withdrawal_id  uuid,                       -- lo rellena C
  note           text,
  created_at     timestamptz NOT NULL DEFAULT now(),
  UNIQUE (payment_id, kind)                  -- un asiento por pago y tipo: idempotencia ante webhooks repetidos
);
CREATE INDEX ledger_entry_tenant ON ledger_entry (tenant_id, created_at DESC);
```

`UNIQUE (payment_id, kind)` con `payment_id` nulo permite varios `WITHDRAWAL`/`ADJUSTMENT`. **Saldo disponible** = suma de asientos con `available_at <= now()`; **pendiente** = el resto. El libro mayor es **de solo añadir**: una corrección es un `ADJUSTMENT`, nunca un `UPDATE`.

Se amplía `EnrolMethod.Type` con `MEMBERSHIP` (columna `type` de `enrol_method`; si tiene CHECK, V30 lo reescribe) y la capacidad nueva **`membership:manage`** (administrador: ofrecer, ver miembros e ingresos) con relleno para los roles MANAGER, como `billing:manage` en V27.

## 4. Backend

**Módulo nuevo `membership`** (`cloud.aulasvirtuales.lms.membership`, Spring Modulith). Depende de `billing` (cliente PayPal, derecho, pagos), `identity` (crear/activar usuarios), `enrollment` (tipo `MEMBERSHIP`), `notification`, `tenancy`, `settings`. `billing` no depende de `membership`: al recibir un evento de PayPal que no es de una suscripción de plataforma, lo **publica** (`PayPalSubscriptionEvent(subscriptionId, type, resource)`) y `membership` lo atiende con un `@ApplicationModuleListener`. Así se evita el ciclo y A queda intacto salvo el despacho.

API pública del módulo: `Memberships.isActiveMember(tenantId, userId)`, `Ledger.balance(tenantId)` (para C), evento `MembershipChanged(tenantId, userId)`.

### 4.1 Oferta y catálogo (administrador)
`GET/PUT /api/tenant/membership/offer` (`membership:manage`): título, beneficios, precio, `enabled`. Reglas: `enabled=true` exige `Entitlement.sellingEnabled`; un precio > 0 crea **perezosamente** un *billing plan* en PayPal (reutiliza `PayPalClient.createPlan` bajo bloqueo asesor por institución, igual que A); cambiar el precio crea otro plan y **solo afecta a miembros nuevos** (cada `member_subscription` conserva su precio). Desactivar cierra altas nuevas y deja a los miembros.

### 4.2 Alta pública
`GET /api/public/membership` → `{enabled, priceCents, title, benefits, courses[]}` (cursos visibles, nombre y portada; sin contenido).
`POST /api/public/membership/join` `{displayName, email, password, locale}` (límite por IP y por institución, mismo mensaje de error uniforme que el canje de cupones):
1. exige oferta `enabled` y `sellingEnabled`; email nuevo en la institución (si existe, 409 con mensaje «Ya tienes cuenta: inicia sesión»);
2. crea el usuario **PENDING** con `UserAccounts.create` saltando el aviso de bienvenida y **sin** pasar por el tope (modo comunidad sin límite; `UserSlotGuard` ya lo permite);
3. precio > 0: crea `member_subscription(PENDING, PAYPAL)` y la suscripción en PayPal (`custom_id = id`, retorno `https://<host>/unirse/retorno?sub=<id>`); responde `{approvalUrl}`. Precio 0: crea `member_subscription(PENDING, FREE)` y envía el correo de confirmación; responde `{confirmationSent:true}`.
`POST /api/public/membership/return` `{subscriptionId}`: concilia con PayPal (como `/return` de A) y devuelve el estado; es idempotente.
`POST /api/public/membership/confirm` `{token}`: activa la cuenta FREE.
Una persona **ya con sesión** y sin membresía puede contratar con `POST /api/tenant/membership/join` (sin crear usuario).

### 4.3 Ciclo de vida
Reutiliza las reglas de A, de las que se factoriza un núcleo común (`PayPalStatusMapper`): PayPal `ACTIVE` → ACTIVE (activa la cuenta y matricula); `SUSPENDED`/pago fallido → PAST_DUE con gracia `billing.grace_days`; sin pago en gracia → EXPIRED (matrículas suspendidas); `CANCELLED` por el miembro → sigue ACTIVE hasta `current_period_end` y entonces EXPIRED. La conciliación periódica y el barrido de A se amplían a `member_subscription` con **el mismo bloqueo de sesión del repaso** y sin transacción exterior ([[0063-ciclo-de-vida-paypal-un-solo-plan-vivo-y-bajas-confirmadas]]). Un PENDING de PayPal sin aprobar a las 24 h se cierra y su usuario PENDING se borra (nunca llegó a ser miembro).

### 4.4 Matrícula por membresía
`MembershipEnrollmentSync` (en `enrollment`, invocado por `MembershipChanged`, `CourseCreated` y el cambio de `visible`): para cada miembro vigente asegura matrícula `student` por el método `MEMBERSHIP` del curso; al vencer, la pasa a `SUSPENDED`. Es un barrido idempotente por curso y por miembro, ordenado por id; en el repaso periódico también se repara. No toca matrículas `MANUAL`/`SELF`/`COHORT` del mismo usuario.

### 4.5 Libro mayor
`LedgerService.recordSale(payment)` se llama dentro de la misma transacción que `PaymentStore.insertIfAbsent` del pago de membresía; `UNIQUE(payment_id, kind)` hace seguro el reintento. `REFUNDED`/`REVERSED` añaden el asiento negativo. `GET /api/tenant/membership/income` (`membership:manage`): saldo disponible y pendiente, ingresos por mes (12), miembros activos y MRR; `GET .../payments` y `GET .../members` paginados.

## 5. Frontend

- **Público:** `/unirse` (formulario, resumen del precio, lista de cursos) y `/unirse/retorno` (espera la conciliación hasta 30 s, luego «Inicia sesión»). Bloque nuevo de portada **`membership`** (precio, beneficios, botón a `/unirse`); el bloque `loginCard` gana un enlace «Crear cuenta» cuando la venta está abierta (activa el `registrationOpen` hoy sin uso).
- **Administrador:** «Membresía» en `admin/` con la oferta, y «Ingresos» con el panel (saldo, gráfico mensual, miembros, pagos). Aviso a una institución sin `COMMUNITY`: enlace a «Plan y pagos».
- **Miembro:** «Mi membresía» (estado, próximo cobro, cancelar al fin del periodo).
- i18n es/en con paridad; presupuesto de bundle ≤ 300 KB por ruta; los gráficos con el esquema de `dataviz` ya usado en el proyecto.

## 6. Avisos

Al miembro: bienvenida con acceso, pago fallido, a punto de vencer, vencida, cancelada. Al administrador: nueva alta, baja, reembolso. Mismo mecanismo (`notification`, correo derivado, ADR-0037); los tipos se registran como los de A.

## 7. Seguridad e invariantes

- El alta pública crea cuentas anónimas: límite por IP y por institución, mensaje uniforme, contraseña con la política de la institución, sin enumerar correos más allá del 409 inevitable (se evalúa responder igual y enviar un correo, ver pregunta 3 del §9).
- `custom_id` no se usa para enrutar: se enruta por `paypal_subscription_id` verificado por firma, como en A.
- El libro mayor es de solo añadir y todo asiento cuelga de un pago o de una operación auditada.
- Tablas globales: nada de tenant del miembro se cree a partir del cuerpo de la petición; el `tenant_id` sale del host y de la fila.
- Todo lo que toca PayPal ocurre fuera de transacciones de base de datos; los avisos, tras el commit; orden de bloqueo: institución → suscripción por id ([[0062-derecho-derivado-tope-de-usuarios-y-puerta-de-ia]]).

## 8. Pruebas (resumen)

Flujo feliz con `FakePayPal` (alta → aprobación → retorno → matrícula en todos los cursos → cobro → asiento); pago fallido y gracia; vencimiento suspende matrícula y conserva progreso; curso nuevo y curso que pasa a visible sincronizan; reembolso crea asiento negativo e idempotencia de webhooks repetidos; institución sin `COMMUNITY` rechaza oferta y alta; precio 0 sin PayPal con confirmación por correo; límites de tasa; RLS/modularidad (`ModularityTest`, `RlsInvariantTest` excluye las tablas globales); frontend con axe y paridad i18n.

## 9. Supuestos y preguntas abiertas

Marcados como **supuestos** porque la petición original no los fijó; cada uno cambia poco código si se rechaza:

1. **Retención de 7 días** antes de que un cobro cuente como disponible (§2). Alternativa: 0 días.
2. **Una sola membresía por institución** (no niveles ni planes). Niveles serían un subproyecto posterior.
3. **Correo ya registrado** responde 409 explícito. Alternativa más privada: respuesta uniforme y correo «ya tienes cuenta».
4. **El miembro conserva su precio** al cambiar el administrador el precio.
5. **Sin periodo de prueba** ni cupones de membresía en B.
6. **Sin anual**: solo mensual, como fija el modelo.

## 10. Enmiendas surgidas al escribir el plan (2026-10-14)

Detectadas al contrastar la spec con el código real; el plan [[2026-10-14-cobros-b-membresias-de-institucion]] las aplica (sus rulings R1–R16 detallan cada una) y prevalecen sobre el texto anterior.

- **E1 · Despacho de eventos.** No existe la tabla `event_publication`, así que `@ApplicationModuleListener` no es viable. `billing` expone una SPI síncrona `PayPalSubscriptionHandler` (eventos de webhook, reembolsos y barrido) que implementa `membership`; el resto de §4 no cambia.
- **E2 · Acceso a `billing`.** `membership` no puede alcanzar `billing.internal`: `billing` publica `PayPalGateway`, `BillingTerms`, `MembershipPayments` y un enum `PayPalStatus` en su API pública (en lugar del `PayPalStatusMapper` interno).
- **E3 · Sentido de la dependencia con `enrollment`.** `membership → enrollment` y la sincronización viviendo en `enrollment` formaría un ciclo: la dependencia es solo `enrollment → membership`.
- **E4 · Bloqueo.** «Bloqueo asesor como en A» choca con «sin HTTP a PayPal dentro de una transacción»: se usa un bloqueo de sesión.
- **E5 · Lo que no existe y se añade.** `UserAccounts` no crea cuentas PENDING ni las borra; no hay portadas de curso ni evento de cambio de visibilidad. Se añaden de forma mínima.
- **E6 · Correo ya registrado.** Un 409 llano dejaría fuera 24 h a quien abandonó el alta de PayPal: mismo correo y misma contraseña **retoman** el alta pendiente; en otro caso, 409.
- **E7 · Reembolsos parciales.** `UNIQUE(payment_id, kind)` solo admite un reembolso por pago; varios parciales no caben. Se anota la limitación y se registra el primero (resto manual con `ADJUSTMENT`).
- **E8 · Pagos de membresía fuera de las vistas de A.** No aparecen en la lista de pagos de plataforma ni se pueden reembolsar a mano desde el portal de A.
- **E9 · Gráfico.** El proyecto no tiene librería de gráficos: el gráfico mensual es SVG en línea.
- **E10 · Libro mayor.** El trigger rechaza `UPDATE` (no `DELETE`, para que la cascada de `tenant` siga limpiando); el saldo usa sumas en `bigint`; `LedgerBalance(availableCents, pendingCents)` es la API que consume C.
