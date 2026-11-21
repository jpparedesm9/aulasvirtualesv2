# PagoPlux como procesador principal junto a PayPal — diseño

Fecha: 2026-11-18 · Estado: **borrador para revisión** · Decisión asociada: ADR-0125 (propuesta) · Estudio de la documentación: `memory/knowledge/pagoplux-estudio-de-integracion.md` · Plan: `docs/superpowers/plans/2026-11-18-pagoplux.md`. **Enmienda 2026-11-19 (ola 1 de correcciones de la revisión independiente, ADR-0131):** saneador común de los datos libres del Paybox, cuarentena de avisos ilegibles (V61), cuarta lista de la bandeja y 409 `PAYMENT_IN_PROGRESS`; ver §4.2, §4.3, §4.4, §4.9, §5, §7, §8 y §10. **Enmienda de la revisión final de la ola 1 (Ruling 6):** un aviso ilegible cuyo `state` legible es `PAGADO` va a cuarentena **y responde 500** para que PagoPlux reintente (§5).

## 1. Objetivo

Que la plataforma cobre en Ecuador con **PagoPlux** (Botón de pagos «Paybox») además de PayPal, **sin cambiar el comportamiento de PayPal**. Modalidad declarada a PagoPlux: **ambas** (pagos únicos y recurrentes; confirmado por el usuario el 2026-11-18).

Se cobra lo mismo que hoy con PayPal, con la cuenta de la plataforma como único establecimiento:

1. **Planes de la plataforma** (institución → plataforma).
2. **Membresías** de miembros (dinero al libro mayor de la institución; retiro manual).
3. **Paquetes** de pago único (IA, reuniones).

## 2. Decisiones de partida

- PagoPlux principal, PayPal en paralelo e intacto (ADR-0125).
- **El navegador nunca concede acceso**: solo el webhook autenticado (o, si existe, una consulta a la API) liquida.
- Sin credenciales ni sandbox hoy: todo se construye contra un **doble de prueba** (`FakePagoPlux`, que solo fabrica avisos) y un **script falso** del Paybox en el navegador; el contrato real se valida cuando haya sandbox.
- Rama `claude/pagoplux-integration-3f6602` (nacida de `main` 6db8466e), un commit pequeño por tarea; integración con `git merge --no-ff` solo tras sandbox y revisión.

## 3. Fases y planes

| Fase | Entrega | Necesita de PagoPlux | Plan |
|---|---|---|---|
| **1. Núcleo y pagos únicos** | Módulo `pagoplux`, pedido, webhook, paquetes, planes y membresías **por periodo prepago**, portal, botón y CSP, bandeja de revisión, reembolso manual de membresías | Nada | **Plan 1** |
| **2. Sandbox y certificación** | Contrastar el contrato real, descubrir orígenes de la CSP, matriz de 25 tarjetas, checklist web de 16 requisitos | Usuarios y credenciales sandbox | Plan 1 (últimas tareas) |
| **3. Recurrentes automáticos** | Cobro automático de planes y membresías | API REST y respuestas P0 del estudio §10.2 | **Plan 2 (se escribe al llegar las respuestas)** |

Hasta el Plan 2, planes y membresías se **renuevan pagando otra vez**, con los avisos de vencimiento que ya existen.

## 4. Arquitectura

### 4.1 Módulo `cloud.aulasvirtuales.lms.pagoplux` (Spring Modulith)

- Dueño de: pedido de pago, avisos recibidos, receptor del webhook, correlación, ajustes de portal `pagoplux.*` y bandeja de revisión.
- **No importa `billing` ni `membership`**. Su raíz expone la SPI `PaymentPurposeHandler` (§4.6) y `PagoPluxStatus`; `billing` y `membership` las implementan o consumen (mismo patrón que `billing.PayPalSubscriptionHandler`), sin ciclos. Solo los tipos de la raíz son API del módulo.
- Las claves de ajustes (`SettingKeys`, `SettingRegistry`) viven en el módulo `settings` y se añaden allí.

### 4.2 Pedido de pago `payment_intent`

Tabla **global sin RLS ni GRANT** (dinero; fuera del respaldo de la institución), con `tenant_id` y cascada; hay que añadirla a la exclusión de `RlsInvariantTest`.

| Columna | Tipo | Notas |
|---|---|---|
| `id` | uuid PK | |
| `tenant_id` | uuid → `tenant` ON DELETE CASCADE | |
| `payer_user_id` | uuid null | usuario de la institución (sin FK); nulo en el alta pública |
| `purpose` | text CHECK `PLAN`,`PACK`,`MEMBERSHIP` | |
| `purpose_ref` | text | `PLAN`: `<código>:<MONTHLY\|ANNUAL>`; `PACK`: código; `MEMBERSHIP`: id de la `member_subscription` PagoPlux |
| `amount_cents` | int > 0 | total cobrado, USD, fijado por el servidor |
| `base0_cents`, `base12_cents` | int | desglose del Paybox (suman `amount_cents`) |
| `description` | text | saneada por el saneador común (§5): sin `& = { } < >` ni caracteres de control, ≤ 120 |
| `payer_id_hash` | text | HMAC-SHA256 (con pimienta del servidor) de la identificación normalizada |
| `status` | text | `PENDING`, `CLAIMED`, `SETTLING`, `PAID`, `REVIEW`, `EXPIRED` |
| `transaction_id` | text null | `id_transaccion`; UNIQUE parcial donde no es nulo |
| `payment_ref` | uuid null | `billing_payment.id` resultante |
| `expires_at` | timestamptz | `created_at + 2 h` |
| `claimed_at`, `paid_at`, `created_at`, `updated_at` | timestamptz | |
| `note` | text null | motivo de `REVIEW` o último error |

Índices: `(tenant_id, created_at DESC)`; parcial `(status, updated_at) WHERE status IN ('PENDING','CLAIMED','SETTLING','REVIEW')`.

**Los datos personales del pagador (nombre, teléfono, dirección, correo) no se guardan.** Se piden en la propia página de pago (§7), viajan en la respuesta de creación del pedido y el navegador los pasa al Paybox. Solo se guarda el HMAC de la identificación.

> **Enmienda 2026-11-21 ([[0137-perfiles-de-facturacion-guardados-con-consentimiento]]):** el pedido sigue sin guardarlos, pero con consentimiento expreso se pueden guardar cifrados como perfiles de facturación (`billing_profile`, V64; spec `2026-11-21-checkout-unico-y-perfiles-de-facturacion-diseno.md` §5.3).

### 4.3 Aviso recibido `pagoplux_event`

Tabla global sin `tenant_id`. `id` uuid, `transaction_id` text, `state` text, `amount_cents` int, `client_id_hash` text, `card_issuer`, `card_type`, `tipo_pago`, `voucher` (`token`), `paid_at` timestamptz (de `fecha`, zona `America/Guayaquil`), `received_at`, `intent_id` uuid null, `processed_at` null, `note` null. **UNIQUE `(transaction_id, state)`** = idempotencia (el aviso no trae id de evento). No se guarda el cuerpo crudo ni nombre/identificación en claro.

**Cuarentena `pagoplux_rejected_notice`** (V61, ola 1). Tabla global sin `tenant_id` ni RLS, para los avisos **autenticados pero inaceptables** (§5). Columnas: `id`, `received_at`, `reason` (`EMPTY_BODY`, `BODY_TOO_LARGE`, `NOT_JSON`, `NOT_AN_OBJECT`, `INVALID_FIELDS`), `failing_fields` (solo los **nombres** de los campos que fallan), `transaction_id` y `state` (saneados a `[A-Za-z0-9_ -]`, ≤ 128 y ≤ 32, solo si se pudieron leer), `amount_cents` (si era un número válido) y `body_size`. Un `id_transaccion` que llegó como número JSON se guarda como texto (solo aquí: la liquidación no lo acepta). **Nunca guarda el cuerpo ni valores libres**, y no tiene índice único (un reenvío es otra fila; cada reintento de un `PAGADO` ilegible, también). No es un aviso: **no liquida, no casa pedidos ni crea pagos**, y no tiene cierre ni purga en la ola 1.

### 4.4 Flujo

```
1 UI → navegación completa a /pagar?purpose=…&ref=…&return=…   (CSP de pago solo en /pagar)
2 /pagar: formulario de datos de facturación (prellenado) → POST /api/tenant/pagoplux/intents
          (o /api/public/pagoplux/intents para el alta pública de membresía)
   Servidor: autoriza, canonicaliza la referencia, responde 409 PAYMENT_IN_PROGRESS {intentId} si ya hay un pedido
             CLAIMED o SETTLING de la misma (institución, propósito, referencia) creado en las últimas 24 h (antes de los topes),
             cotiza vía PaymentPurposeHandler.quote, crea payment_intent PENDING,
             devuelve {intentId, data: PayboxData, scripts, environment}
   /pagar pone ?intent=<intentId> en la URL (history.replaceState)
3 Navegador: carga jQuery + Paybox con el nonce → Data.init(data + onAuthorize) → el pagador paga en el modal
4 onAuthorize('succeeded') → guarda el id_transaccion en sessionStorage (pagoplux:claim:<intentId>)
   → POST /api/public/pagoplux/claim {intentId, transactionId}
   (ruta exacta, sin variable de ruta, para poder limitarla en RateLimitFilter)
5 PagoPlux → POST /api/webhooks/pagoplux (Basic Auth): registra pagoplux_event (idempotente);
   si algún pedido tiene ese transaction_id → liquida; si no, intenta casar; si no, queda sin casar;
   si el aviso es autenticado pero ilegible → fila de cuarentena y 200 (no liquida nada);
   si además su state legible es PAGADO → fila de cuarentena y 500 (PagoPlux reintenta)
6 Liquidar (§4.5) → handler.fulfill(...) → pedido PAID
7 /pagar consulta GET /api/public/pagoplux/intents/{id} hasta PAID/REVIEW/EXPIRED y ofrece «Volver»
8 Recargar /pagar con ?intent=, o recibir el 409 del paso 2, solo reanuda la consulta del paso 7: no vuelve a reclamar
  (salvo con un id_transaccion guardado en sessionStorage, que se reclama otra vez) ni carga el Paybox
```

El reclamo (4) y el aviso (5) pueden llegar en cualquier orden: **liquida el segundo que llega**.

**Pago en curso (ola 1).** Crear un pedido responde **409 `PAYMENT_IN_PROGRESS`** (con `intentId` en las propiedades del problema) si existe un pedido `CLAIMED` o `SETTLING` de la misma `(institución, propósito, referencia canónica)` creado en las últimas **24 h** (la ventana de casado de §4.5). `PENDING` **no** bloquea: un Paybox cerrado sin pagar debe poder reintentarse. La comprobación va después de canonicalizar y antes de los topes, así que no gasta cupo. Un `CLAIMED` de más de 24 h no bloquea y sigue en la lista de atascados de la bandeja; uno atascado **bloquea su referencia 24 h** y la bandeja no puede liberarlo (solo libera `REVIEW`). El 409 revela el `intentId` del pedido existente a quien ya está autorizado para crear pedidos de esa referencia (aceptado).

### 4.5 Correlación y liquidación

- Un `transaction_id` pertenece a **un solo pedido** (índice único). Reclamarlo para un segundo pedido ⇒ 409 y ese pedido queda `REVIEW`.
- Condiciones para liquidar: aviso con `state == 'PAGADO'`, `amount_cents` igual al del pedido y, con `app.pagoplux.require-identification-match = true`, `client_id_hash` igual al `payer_id_hash`. Desajuste ⇒ `REVIEW` con `note`, **sin acceso**.
- **Casar sin reclamo** (pestaña cerrada tras pagar): solo si hay **exactamente un** candidato: pedido con mismo monto e identificación, creado antes de `fecha` y de menos de 24 h, aún **sin otra transacción** (`transaction_id` nulo o igual al del aviso) y en estado `PENDING`, `CLAIMED`, `EXPIRED` o `REVIEW` (nunca `SETTLING` ni `PAID`). El conjunto es **monótono**: caducar o pasar a revisión no saca a un pedido del conjunto (solo lo saca tomar otra transacción), así un reintento o una reentrega no convierte un aviso ambiguo en casable. Más de uno ⇒ el aviso queda sin casar para la bandeja.
- **El dinero recibido siempre se asienta:** un aviso válido que casa con un pedido `EXPIRED` o `REVIEW` (por reclamo) sigue liquidando.
- **Sin transacción exterior** (en `membership` el contexto de RLS se fija al abrir la transacción): (1) transacción corta `UPDATE … SET status='SETTLING' WHERE status IN (…)` (el que obtiene 1 fila continúa); (2) `fulfill` **fuera de transacción**, cada consumidor abre la suya y escribe pago y efecto juntos; (3) transacción corta `SETTLING → PAID` con `payment_ref`. Si `fulfill` falla, el pedido queda `SETTLING` con `note`, el webhook responde 500 y la tarea programada reintenta los `SETTLING` de más de 2 min.
- `fulfill` es **idempotente por `(provider, external_ref)`** del pago: si ya existe, devuelve su id sin repetir efectos.
- Pedido `PENDING` sin aviso a las 2 h ⇒ `EXPIRED` (tarea programada bajo `SessionTryLock`, como el repaso de PayPal).
- Estados de aviso distintos de `PAGADO` se guardan con nota y **no liquidan**.

### 4.6 SPI y consumidores

```java
// cloud.aulasvirtuales.lms.pagoplux (raíz)
public interface PaymentPurposeHandler {
    boolean supports(String purpose);
    /** Valida (409/404 con DomainException) y fija el importe. Sin efectos. */
    Quote quote(QuoteRequest request);
    /** Idempotente por (provider, externalRef). Cada implementación abre su propia transacción. Devuelve billing_payment.id. */
    UUID fulfill(PaidIntent paid);
    record QuoteRequest(UUID tenantId, UUID userId, String purpose, String ref) { }
    record Quote(int amountCents, String description) { }
    record PaidIntent(UUID intentId, UUID tenantId, UUID payerUserId, String purpose, String ref,
                      int amountCents, String transactionId, String voucher, Instant paidAt) { }
}
public interface PagoPluxStatus { boolean enabled(); }
```

- **Contrato de `fulfill` (decisión de implementación, «Ruling 9»):** corre fuera de toda transacción y es idempotente por `(provider, externalRef)` garantizada por el índice único (nunca SELECT y luego INSERT: un reintento puede solaparse con una llamada lenta). Un **conflicto de negocio permanente** (p. ej. una suscripción PayPal aprobada entre la cotización y la liquidación) se señala lanzando una `DomainException` con estado **4xx** y **sin efectos parciales** (su transacción se deshace); el motor deja el pedido en `REVIEW` con la **clave del error** como nota (nunca el mensaje), cierra el aviso y el webhook responde 200 (el dinero queda registrado y un humano decide desde la bandeja). Cualquier otro fallo (5xx, base de datos, desconocido) deja el pedido en `SETTLING`, el webhook responde 500 y la tarea programada reintenta. Un consumidor no debe propagar desde `fulfill` errores 4xx transitorios (límites de tasa, bloqueos).
- **`PLAN`** (`billing`, `SubscriptionService.activatePrepaid`): crea o extiende una `tenant_subscription` con `source = 'PAGOPLUX'`, `ACTIVE`, sin id remoto, periodo `[max(now, fin), +1 mes|+1 año)`, reiniciando `expiring_notified_at`. Reglas: sin suscripción viva ⇒ crea; viva `PAGOPLUX` del mismo plan ⇒ extiende en el mismo registro; viva `COUPON`/`MANUAL` ⇒ se sustituye (se marca `CANCELLED` como en `grantManual`, sin llamadas remotas); viva `PAYPAL` ⇒ 409 `BILLING_STATE` en `quote`; viva `PAGOPLUX` de otro plan ⇒ 409 (limitación del Plan 1; el superadmin concede a mano). `EntitlementService.inForce` ya trata las fuentes no PayPal como parada dura al fin del periodo y `BillingReconciler` ya vence y avisa (7 días antes) las fuentes no PayPal: no hacen falta cambios allí.
- **`PACK`** (`billing`): acredita las unidades con una `tenant_credit` (`source = 'PAGOPLUX'`, referencia `PAGOPLUX <transaction_id>`) y registra el `billing_payment` `ADDON_PACK` en la misma transacción; **no usa `tenant_pack_order`**; invalida `Entitlements`.
- **`MEMBERSHIP`** (`membership`, `MemberSubscriptionService.activatePrepaid`): el `ref` es una `member_subscription` de fuente `PAGOPLUX` creada antes (alta pública, alta con sesión o «Renovar»). Una `PENDING` pasa a `ACTIVE` con periodo `[now, +1 mes)` y activa la cuenta; una `ACTIVE` se extiende `+1 mes` desde `max(fin, now)`. En la misma transacción: pago (`billing`, vía `MembershipPayments.recordExternalSale`), asientos del libro mayor (venta, tarifa estimada, comisión) y `MembershipChanged`. Cambios de comportamiento solo para `PAGOPLUX`: el barrido las vence al fin del periodo (hoy solo barre las `PAYPAL`, `PENDING` y marcadas), «cancelar» marca `cancel_at_period_end` sin cortar el acceso ya pagado, y el MRR no las cuenta.

### 4.7 Dinero

- **Importe**: total visible = precio de catálogo. Desglose Paybox según `billing.pagoplux_tax_mode` (`BASE0` por defecto: todo en `base0`; `BASE12`: todo en `base12`, impuesto incluido). **Supuesto a confirmar** (§10).
- **Tarifa del procesador**: el aviso no la trae ⇒ siempre estimada con `billing.pagoplux_fee_bp` y `billing.pagoplux_fee_fixed_cents` (**sin valor por defecto**: activar exige configurarlos); `SaleCharges.of(gross, null, estimada, comisión)` ⇒ `fee_estimated = true`.
- **Comisión**: la del plan vigente, fijada al vender (`BillingTerms.commissionPct`), como hoy.
- **Reembolsos**: solo **manuales y solo de membresías** en el Plan 1: acción de portal que asienta `REFUND` (con comisión devuelta) por el mismo camino del libro mayor y marca el pago `REFUNDED` si se completa. Reembolsos de planes y paquetes PagoPlux: procedimiento manual del superadmin fuera de la aplicación.

### 4.8 Migración `V60__pagoplux.sql` (`-- compat: additive`)

- Tablas `payment_intent` y `pagoplux_event` (§4.2, §4.3).
- `billing_payment`: `provider text NOT NULL DEFAULT 'PAYPAL'`, `external_ref text`, índice único parcial `(provider, external_ref) WHERE external_ref IS NOT NULL`. **Los pagos PagoPlux dejan `paypal_sale_id` en NULL**: así los repasos de PayPal (`LostRefundRecovery`, `LateChargeRefunds`, `MemberCancellationService`) los saltan solos por sus filtros `IS NOT NULL`.
- Ampliar los `CHECK` de `source` de `tenant_subscription` y `member_subscription` con `'PAGOPLUX'`, y el de `tenant_credit.source` con `'PAGOPLUX'` (buscar los nombres reales en el catálogo, como hace V43).
- Cabecera de compatibilidad: la fila `PAGOPLUX` solo existe cuando `pagoplux.enabled = true` (apagado por defecto); mientras esté apagado, el retroceso a la versión anterior es seguro (el `valueOf` de las enums la rechazaría después).
- Sin cambios en `tenant_pack_order` ni en las columnas de PayPal.

### 4.9 Migración `V61__pagoplux_rejected_notice.sql` (`-- compat: additive`, ola 1)

- Una sola tabla nueva, `pagoplux_rejected_notice` (§4.3), con un índice por `received_at DESC`. Aditiva: el backend anterior no la conoce, no la lee ni la escribe. **El retroceso de imagen sigue regido por la comprobación de `docs/deploy.md` §54.7** (la cuarentena no es dinero y no entra en ella); la tabla y sus filas **persisten** tras un retroceso y con la imagen anterior un aviso ilegible vuelve a perderse con un 401. La enmienda del Ruling 6 (500 a un `PAGADO` ilegible) no cambia la tabla.

## 5. Seguridad

- **Webhook** `POST /api/webhooks/pagoplux`: `permitAll` más el emparejador del resolvedor de token de `SecurityConfig` (un `Authorization` Basic no debe romper la petición); los filtros de institución y mantenimiento ya excluyen `/api/webhooks/`. **Basic Auth** con `webhook_client_id`/`webhook_client_secret`, **comparación en tiempo constante**, aceptando la credencial en `Authorization` y en `Authentication` (el manual es ambiguo); cuerpo ≤ 16 KiB; no se registra el cuerpo. Respuestas: **401 solo sin credencial válida** (ausente o errónea; cuenta contra el cupo por IP), **200** aviso aceptado o repetido **y aviso autenticado pero inaceptable, que va a cuarentena (§4.3)**, **salvo si su `state` legible es `PAGADO`: cuarentena y 500** (punto siguiente); 500 también si falla algo recuperable (base de datos, ajustes, pimienta, o **no se puede guardar la cuarentena**).
- **Aviso autenticado pero inaceptable** (cuerpo vacío o mayor que el tope, no JSON, no un objeto, campo obligatorio ausente o de tipo erróneo, `id_transaccion` de más de 128 caracteres o `state` de más de 64): se guarda una fila de cuarentena y se responde **200**, no 401. Razón: un reintento de PagoPlux no arreglaría un cuerpo ilegible, y el 401 perdía el aviso sin rastro y gastaba el cupo por IP (60 avisos raros por minuto dejaban en 429 a los `PAGADO` legítimos). La cuarentena guarda solo el motivo (código fijo), los nombres de los campos que fallan, `id_transaccion` y `state` saneados si se pudieron leer (este cortado a 32), el importe en centavos y el tamaño del cuerpo; **nunca el cuerpo ni valores libres, y ninguna ruta de cuarentena liquida, acredita ni cierra un pedido**. El log lleva solo el motivo, los nombres de campo y el id de la fila. **Contrapartida:** con el 200, PagoPlux da el aviso por entregado y no reintenta, salvo que el estado legible sea `PAGADO`: entonces se guarda en cuarentena y se responde 500 para que PagoPlux reintente (Ruling 6, ADR 0131); lo perdido solo se recupera si una persona lo ve en la bandeja (§8) y lo concilia con el panel, por eso la cuarentena y su lista se entregan juntas. Un `state` de 33 a 64 caracteres se acepta y se guarda como aviso (solo `PAGADO` liquida).
- **Excepción `PAGADO` (Ruling 6, enmienda a R1):** si el aviso inaceptable trae un `state` legible que es `PAGADO` (canónico: cualquier forma de mayúsculas o espacios), es dinero cobrado: se guarda la fila de cuarentena igual y se responde **500**, para que PagoPlux reintente y, si se corrige el analizador, el reintento se liquide solo. Cada reintento es otra fila (sin índice único, aceptado) y nunca una liquidación; un 500 no gasta el cupo por IP (solo cuentan los 4xx). **Riesgo:** si PagoPlux reintenta sin fin un `PAGADO` que nunca se podrá leer, hay que acotarlo (pregunta 8 de §10).
- **Tope por IP contando solo fallos 4xx**, igual que el de PayPal (`RateLimitFilter`: constante, mapa de límites en 60 y rama `withFailureBudget`). Topes de creación de pedidos: 10/h por institución y por IP (nuevas entradas del mapa) y de reclamos.
- **Pedidos**: el importe lo fija el servidor. Crear exige sesión (y `billing:manage` para `PLAN`/`PACK`); el alta pública de membresía exige un `ref` de suscripción `PENDING` de esa institución, creada en las últimas 24 h. Reclamar y consultar usan el `intentId` aleatorio (UUID v4) y comprueban que el pedido es de la institución del host.
- **Parámetros libres del Paybox:** todo dato libre que viaja al Paybox como parámetro (nombre, dirección, teléfono y correo del pagador, descripción y nombre del establecimiento) pasa por **un solo saneador** (`ParamSanitizer`) que quita `& = { } < >`, trata los caracteres de control y los separadores como un espacio colapsado, descarta mitades de par suplente y corta al tope del campo sin partir un par; el correo con esos caracteres se sanea igual (prima no romper la integración). Un campo obligatorio que **queda vacío tras sanear** (o un correo sin algo a cada lado de la `@`) es **422** `payer.<campo>` antes de crear nada ni gastar cupo. Los topes (100, 200, 20, 254 y 80) tienen una prueba de paridad con `PayerBody` y con el validador de ajustes. `PlatformPagoPluxController.actor()` exige un principal de plataforma (`Kind.PLATFORM`) en `update` y `test`.
- **Pago en curso:** el 409 `PAYMENT_IN_PROGRESS` de §4.4 revela el `intentId` del pedido existente solo a quien ya puede crear pedidos de esa referencia (administradores de cobros de la institución; en membresías, quien conoce el id de la suscripción, que ya es la capacidad de esa alta). Con el `intentId` solo se puede leer el estado o intentar un reclamo, que exige un `id_transaccion` real.
- **Datos personales**: ver §4.2; el HMAC de la identificación usa `app.pagoplux.hash-pepper` (obligatoria para activar PagoPlux; variable de entorno nueva en `compose.prod.yml`). La página de pago lleva `Cache-Control: no-store`.
- **Secretos**: `pagoplux.webhook_client_secret` cifrada con el mecanismo de ajustes (como `paypal.client_secret`), nunca devuelta en claro.
- **Webhook sin firma**: se compensa con monto, hash de identificación, `transaction_id` único, ventana de casado y bandeja. Si PagoPlux ofrece consulta de transacción (Plan 2), se usa para confirmar.

## 6. Ajustes de plataforma

En `SettingKeys`/`SettingRegistry` (módulo `settings`): `pagoplux.enabled`, `pagoplux.mode` (`sandbox`|`prod`), `pagoplux.establishment_email` (`PayboxRemail`), `pagoplux.establishment_name` (`PayboxRename`), `pagoplux.webhook_client_id`, `pagoplux.webhook_client_secret` (secreta), y en el grupo de cobros `billing.pagoplux_fee_bp`, `billing.pagoplux_fee_fixed_cents`, `billing.pagoplux_tax_mode`. Controlador de plataforma `/api/platform/settings/pagoplux` (GET/PUT/prueba de configuración) con las mismas anotaciones, enmascarado y auditoría que el de PayPal. **Activar exige** correo, nombre, credenciales, ambas tarifas y la pimienta configurada.

## 7. Frontend

- **Ruta de pago dedicada `/pagar`** (`app/tenant/pagar`), a la que se entra con **navegación completa** (`window.location.assign`), como hoy se va a PayPal: la CSP se fija por documento y la navegación suave de Next conserva la del primer documento, así que la CSP de pago queda confinada a `/pagar` y no toca el presupuesto de bundle de cobros ni de `/unirse`.
- Contenido de `/pagar`: formulario de **datos de facturación** (identificación con validación de cédula/RUC ecuatoriana, nombre, teléfono, dirección; prellenado desde el perfil), componente `PagoPluxCheckout` (carga jQuery 3.4.1 con `integrity` y el script del Paybox con el nonce de la página, `Data.init`/`Data.reload`, limpieza al desmontar), hook `usePagoPluxCheckout` (crea el pedido, reclama el `transaction_id`, consulta el estado) y estados «procesando / pagado / en revisión / expirado» con enlace «Volver» a una ruta interna permitida (`return`).
- **Reanudar y no duplicar (ola 1):** tras crear el pedido, `/pagar` lleva `?intent=<uuid>` (`history.replaceState`, solo el id) y, al cargar con un `intent` válido o al recibir el 409 `PAYMENT_IN_PROGRESS`, el hook **solo consulta el estado** del pedido (no carga el Paybox y solo **vuelve a reclamar** el `id_transaccion` que la pestaña guardó); un `intent` desconocido o de otro propósito se trata como inexistente (formulario y parámetro limpiado). Un pedido reanudado `PENDING` o `EXPIRED` sin transacción guardada muestra el formulario con una advertencia; tras el tiempo máximo sin resolver se ofrece «Empezar de nuevo» (solo si la pestaña no pagó: sin `id_transaccion` en juego ni guardado). **Si el pedido caduca tras un `onAuthorize` con éxito y el servidor nunca aceptó el reclamo**, la pantalla es «Estamos verificando tu pago» (no «inícialo de nuevo»: se acredita cuando llegue el aviso). El `id_transaccion` del Paybox se guarda en `sessionStorage` (`pagoplux:claim:<intentId>`, solo esa cadena) **antes** del POST del reclamo y se reclama de nuevo al reanudar; se borra al aceptarse el reclamo o al llegar a un estado final (salvo «verificando»). El foco pasa a la región de resultado cuando el formulario se desmonta y `beforeunload` avisa mientras la fase es «procesando». El navegador sigue sin ser prueba de pago: el éxito solo sale de un `PAID` del servidor.
- **Selector de medio de pago** (PagoPlux por defecto cuando está activo; PayPal si está configurado) en: confirmación de plan y de paquete (`billing-view`), «Renovar» en `my-membership` y alta en `/unirse` (`join-form`, `signed-in-join`). Los resúmenes de backend (`BillingOverview`, oferta, vista pública de membresía) ganan `pagoPluxEnabled`.
- **CSP**: en `proxy.ts`, `inPayment = kind === 'tenant' && pathname.startsWith('/pagar')` añade los orígenes de `PAGOPLUX_ORIGINS` (por defecto los hosts del Paybox de sandbox y producción) a `script-src`, `style-src`, `font-src`, `img-src`, `connect-src`, `frame-src` y `form-action`, **solo en esa ruta**. Los orígenes reales se afinan en sandbox; si el Paybox necesita `'unsafe-eval'` (usa AngularJS) se decide con evidencia, también solo en `/pagar`.
- Textos i18n es/en con la advertencia de que el modal de PagoPlux está solo en español.
- Pruebas: vitest con un script falso que expone `Data.init` y dispara `onAuthorize`; e2e con `page.route` sobre los dos scripts.

## 8. Portal de plataforma

- Pantalla de ajustes `/console/settings/pagoplux` (como la de PayPal; secreto nunca devuelto).
- **Bandeja «PagoPlux»**: avisos sin casar y pedidos en `REVIEW`; acciones **Vincular a pedido** (valida monto y liquida) y **Descartar con nota**; auditadas. Más dos listas de solo lectura: **Pedidos atascados** (`CLAIMED` > 15 min sin aviso, `SETTLING` > 30 min) y, desde la ola 1, **«Avisos con otro estado»**: los avisos guardados con `state` distinto de `PAGADO` de los últimos 14 días **más todas las filas de cuarentena** (sin ventana de fecha: es el único rastro de un aviso real no aplicado y no se puede cerrar), máximo 100, el más nuevo primero. Resalta **«Pedido ya cobrado»** cuando el pedido ligado de un aviso está `PAID` o `SETTLING`, y **«Posible pago sin aplicar»** en una fila de cuarentena con `state = PAGADO`. No muestra identificación, hash, comprobante ni tarjeta, y no ofrece acciones.
- Columna «Proveedor» en las vistas de pagos y cobros (`PlatformPaymentsQueries` usa `COALESCE(paypal_sale_id, external_ref)` como referencia); acción **Reembolso manual** de membresías (§4.7).

## 9. Pruebas

- **`FakePagoPlux`** (solo fabrica avisos, no es servidor): JSON del webhook con `Authorization` o `Authentication` Basic, enviado al endpoint real. Casos: pago, repetición, monto distinto, identificación distinta, `state` desconocido, aviso antes del reclamo, reclamo antes del aviso, pedido expirado, dos pedidos candidatos, reclamo duplicado.
- Backend: integración con la base real extendiendo `BillingTestSupport` (un solo contexto de Spring) y `PagoPluxTestSettings`; `ModularityTest` sin ciclos; `RlsInvariantTest` con la tabla nueva; barridos de vencimiento para la fuente `PAGOPLUX`.
- Frontend: vitest, `check-bundle`, e2e con script falso.
- Sandbox (fase 2): matriz manual de 25 tarjetas, OTP (Diners) y 3DS (Visa), conciliación con el panel.

## 10. Supuestos que el sandbox o PagoPlux deben confirmar

1. Cabecera real del webhook y valores de `state` distintos de `PAGADO`.
2. Formato y zona horaria de `fecha` (`2020-08-26 09:40:46`; se asume `America/Guayaquil`).
3. Si la identificación del Paybox se puede editar (decide `require-identification-match`).
4. Tratamiento del IVA (`PayboxBase0`/`PayboxBase12`) y factura electrónica.
5. Orígenes del Paybox para la CSP y si exige `'unsafe-eval'`.
6. Si el webhook puede llevar una referencia nuestra (simplificaría la correlación).
7. Tarifa y plazo de liquidación del contrato.
8. **Política de reintentos de PagoPlux** (ola 1): qué hace ante un 5xx (cuántas veces, con qué espera, si se detiene). Desde el Ruling 6 un `PAGADO` ilegible responde 500 para que reintente: si reintenta sin fin hay que acotarlo; si no reintenta nunca, la acción de bandeja «Registrar aviso» es la única vía de aplicarlo con su traza contable.
9. Si `id_transaccion` es opaco, impredecible y único entre entornos.

## 11. Fuera de alcance

Recurrentes automáticos, planes por API y consulta de estado (Plan 2) · reembolsos por API y contracargos automáticos · reembolsos de planes y paquetes desde la aplicación · cambio de plan con crédito sobre periodos prepago · sub-establecimientos, app móvil y Smart Links · factura electrónica del SRI · refactor de PayPal a una abstracción de proveedor.

## 12. Riesgos

- Correlación sin referencia en el webhook (pedido + reclamo + candidato único + bandeja).
- Webhook sin firma (secreto compartido).
- CSP relajada solo en `/pagar`, a confirmar en sandbox.
- Renovación manual hasta el Plan 2 (abandono): avisos de vencimiento con enlace a `/pagar`.
- Reembolsos manuales (carga operativa, doble pago humano).
- Barrido de `PENDING` de membresía: verificar que cerrar una `PENDING` PagoPlux no llama a PayPal.
- Custodia de fondos de terceros (legal/tributario, fuera del código).
- Cuarentena (ola 1): sin cierre ni purga, y el 200 impide el reintento de PagoPlux: un aviso legítimo ilegible solo se recupera si alguien mira la bandeja.
