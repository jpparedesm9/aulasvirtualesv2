# PagoPlux como procesador principal junto a PayPal — diseño

Fecha: 2026-11-18 · Estado: **borrador para revisión** · Decisión asociada: ADR-0125 (propuesta) · Estudio de la documentación: `memory/knowledge/pagoplux-estudio-de-integracion.md` · Plan: `docs/superpowers/plans/2026-11-18-pagoplux.md`.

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
| `description` | text | saneada: sin `&` ni `=`, ≤ 120 |
| `payer_id_hash` | text | HMAC-SHA256 (con pimienta del servidor) de la identificación normalizada |
| `status` | text | `PENDING`, `CLAIMED`, `SETTLING`, `PAID`, `REVIEW`, `EXPIRED` |
| `transaction_id` | text null | `id_transaccion`; UNIQUE parcial donde no es nulo |
| `payment_ref` | uuid null | `billing_payment.id` resultante |
| `expires_at` | timestamptz | `created_at + 2 h` |
| `claimed_at`, `paid_at`, `created_at`, `updated_at` | timestamptz | |
| `note` | text null | motivo de `REVIEW` o último error |

Índices: `(tenant_id, created_at DESC)`; parcial `(status, updated_at) WHERE status IN ('PENDING','CLAIMED','SETTLING','REVIEW')`.

**Los datos personales del pagador (nombre, teléfono, dirección, correo) no se guardan.** Se piden en la propia página de pago (§7), viajan en la respuesta de creación del pedido y el navegador los pasa al Paybox. Solo se guarda el HMAC de la identificación.

### 4.3 Aviso recibido `pagoplux_event`

Tabla global sin `tenant_id`. `id` uuid, `transaction_id` text, `state` text, `amount_cents` int, `client_id_hash` text, `card_issuer`, `card_type`, `tipo_pago`, `voucher` (`token`), `paid_at` timestamptz (de `fecha`, zona `America/Guayaquil`), `received_at`, `intent_id` uuid null, `processed_at` null, `note` null. **UNIQUE `(transaction_id, state)`** = idempotencia (el aviso no trae id de evento). No se guarda el cuerpo crudo ni nombre/identificación en claro.

### 4.4 Flujo

```
1 UI → navegación completa a /pagar?purpose=…&ref=…&return=…   (CSP de pago solo en /pagar)
2 /pagar: formulario de datos de facturación (prellenado) → POST /api/tenant/pagoplux/intents
          (o /api/public/pagoplux/intents para el alta pública de membresía)
   Servidor: autoriza, cotiza vía PaymentPurposeHandler.quote, crea payment_intent PENDING,
             devuelve {intentId, data: PayboxData, scripts, environment}
3 Navegador: carga jQuery + Paybox con el nonce → Data.init(data + onAuthorize) → el pagador paga en el modal
4 onAuthorize('succeeded') → POST /api/public/pagoplux/claim {intentId, transactionId}
   (ruta exacta, sin variable de ruta, para poder limitarla en RateLimitFilter)
5 PagoPlux → POST /api/webhooks/pagoplux (Basic Auth): registra pagoplux_event (idempotente);
   si algún pedido tiene ese transaction_id → liquida; si no, intenta casar; si no, queda sin casar
6 Liquidar (§4.5) → handler.fulfill(...) → pedido PAID
7 /pagar consulta GET /api/public/pagoplux/intents/{id} hasta PAID/REVIEW/EXPIRED y ofrece «Volver»
```

El reclamo (4) y el aviso (5) pueden llegar en cualquier orden: **liquida el segundo que llega**.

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

## 5. Seguridad

- **Webhook** `POST /api/webhooks/pagoplux`: `permitAll` más el emparejador del resolvedor de token de `SecurityConfig` (un `Authorization` Basic no debe romper la petición); los filtros de institución y mantenimiento ya excluyen `/api/webhooks/`. **Basic Auth** con `webhook_client_id`/`webhook_client_secret`, **comparación en tiempo constante**, aceptando la credencial en `Authorization` y en `Authentication` (el manual es ambiguo); cuerpo ≤ 16 KiB; no se registra el cuerpo. Respuestas: 401 sin credencial válida o con cuerpo ilegible, 200 aviso aceptado o repetido, 500 si falla algo recuperable.
- **Tope por IP contando solo fallos 4xx**, igual que el de PayPal (`RateLimitFilter`: constante, mapa de límites en 60 y rama `withFailureBudget`). Topes de creación de pedidos: 10/h por institución y por IP (nuevas entradas del mapa) y de reclamos.
- **Pedidos**: el importe lo fija el servidor. Crear exige sesión (y `billing:manage` para `PLAN`/`PACK`); el alta pública de membresía exige un `ref` de suscripción `PENDING` de esa institución, creada en las últimas 24 h. Reclamar y consultar usan el `intentId` aleatorio (UUID v4) y comprueban que el pedido es de la institución del host.
- **Datos personales**: ver §4.2; el HMAC de la identificación usa `app.pagoplux.hash-pepper` (obligatoria para activar PagoPlux; variable de entorno nueva en `compose.prod.yml`). La página de pago lleva `Cache-Control: no-store`.
- **Secretos**: `pagoplux.webhook_client_secret` cifrada con el mecanismo de ajustes (como `paypal.client_secret`), nunca devuelta en claro.
- **Webhook sin firma**: se compensa con monto, hash de identificación, `transaction_id` único, ventana de casado y bandeja. Si PagoPlux ofrece consulta de transacción (Plan 2), se usa para confirmar.

## 6. Ajustes de plataforma

En `SettingKeys`/`SettingRegistry` (módulo `settings`): `pagoplux.enabled`, `pagoplux.mode` (`sandbox`|`prod`), `pagoplux.establishment_email` (`PayboxRemail`), `pagoplux.establishment_name` (`PayboxRename`), `pagoplux.webhook_client_id`, `pagoplux.webhook_client_secret` (secreta), y en el grupo de cobros `billing.pagoplux_fee_bp`, `billing.pagoplux_fee_fixed_cents`, `billing.pagoplux_tax_mode`. Controlador de plataforma `/api/platform/settings/pagoplux` (GET/PUT/prueba de configuración) con las mismas anotaciones, enmascarado y auditoría que el de PayPal. **Activar exige** correo, nombre, credenciales, ambas tarifas y la pimienta configurada.

## 7. Frontend

- **Ruta de pago dedicada `/pagar`** (`app/tenant/pagar`), a la que se entra con **navegación completa** (`window.location.assign`), como hoy se va a PayPal: la CSP se fija por documento y la navegación suave de Next conserva la del primer documento, así que la CSP de pago queda confinada a `/pagar` y no toca el presupuesto de bundle de cobros ni de `/unirse`.
- Contenido de `/pagar`: formulario de **datos de facturación** (identificación con validación de cédula/RUC ecuatoriana, nombre, teléfono, dirección; prellenado desde el perfil), componente `PagoPluxCheckout` (carga jQuery 3.4.1 con `integrity` y el script del Paybox con el nonce de la página, `Data.init`/`Data.reload`, limpieza al desmontar), hook `usePagoPluxCheckout` (crea el pedido, reclama el `transaction_id`, consulta el estado) y estados «procesando / pagado / en revisión / expirado» con enlace «Volver» a una ruta interna permitida (`return`).
- **Selector de medio de pago** (PagoPlux por defecto cuando está activo; PayPal si está configurado) en: confirmación de plan y de paquete (`billing-view`), «Renovar» en `my-membership` y alta en `/unirse` (`join-form`, `signed-in-join`). Los resúmenes de backend (`BillingOverview`, oferta, vista pública de membresía) ganan `pagoPluxEnabled`.
- **CSP**: en `proxy.ts`, `inPayment = kind === 'tenant' && pathname.startsWith('/pagar')` añade los orígenes de `PAGOPLUX_ORIGINS` (por defecto los hosts del Paybox de sandbox y producción) a `script-src`, `style-src`, `font-src`, `img-src`, `connect-src`, `frame-src` y `form-action`, **solo en esa ruta**. Los orígenes reales se afinan en sandbox; si el Paybox necesita `'unsafe-eval'` (usa AngularJS) se decide con evidencia, también solo en `/pagar`.
- Textos i18n es/en con la advertencia de que el modal de PagoPlux está solo en español.
- Pruebas: vitest con un script falso que expone `Data.init` y dispara `onAuthorize`; e2e con `page.route` sobre los dos scripts.

## 8. Portal de plataforma

- Pantalla de ajustes `/console/settings/pagoplux` (como la de PayPal; secreto nunca devuelto).
- **Bandeja «PagoPlux»**: avisos sin casar y pedidos en `REVIEW`; acciones **Vincular a pedido** (valida monto y liquida) y **Descartar con nota**; auditadas.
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
