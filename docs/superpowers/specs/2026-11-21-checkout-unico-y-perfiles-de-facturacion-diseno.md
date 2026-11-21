# Checkout único y perfiles de facturación — diseño

Fecha: 2026-11-21 · Estado: **aprobado por el dueño el 2026-11-21 (con perfiles personales incluidos) e implementado en la rama** (`ed384286..e84cc00b`, 20 commits, sin fusionar ni desplegar; ADR-0136 y ADR-0137; enmiendas al final) · Rama: `claude/checkout-unico-perfiles-facturacion` (sale de `origin/main` `ed384286`, v2.16.3)

Sigue a `2026-11-18-pagoplux-diseno.md` (pedidos, Paybox, liquidación por aviso) y **enmienda su §4.2** («los datos personales del pagador no se guardan»).

## 1. Intención

Comprar un paquete o un plan hoy pide hasta cuatro clics y cinco campos antes de llegar a la pasarela, y repite los cinco campos en cada compra. El pedido del dueño: **producto → checkout → pasarela → resultado**, sin confirmar dos veces lo mismo, sin volver a teclear los datos de facturación y sin tocar la ventana segura del proveedor.

## 2. Qué hay hoy (inspección de `origin/main`)

Recorrido de un paquete con PagoPlux (`/admin/billing` → `/pagar`):

| # | Paso | Dónde |
|---|------|-------|
| 1 | «Comprar» | `billing-view.tsx` (tarjeta del paquete) |
| 2 | Diálogo de confirmación que además elige el medio («Pagar con PagoPlux» / «Pagar con PayPal») | `AlertDialog` de `billing-view.tsx` |
| 3 | Navegación completa a `/pagar`: formulario de 5 campos, «Continuar al pago» | `pagar/checkout-view.tsx` |
| 4 | Pantalla «Todo listo», botón «Pagar» | fase `ready` de `usePagoPluxCheckout` |
| 5 | Ventana del Paybox | PagoPlux |

Problemas encontrados:

1. **Confirmación redundante.** El diálogo del paso 2 confirma un importe que el checkout vuelve a mostrar, y la elección del medio está escondida en los botones «confirmar» y «secundario» de un diálogo de alerta.
2. **Pantalla intermedia sin contenido** (paso 4): solo existe para que alguien pulse `#pay`, el botón oculto que vigila el Paybox.
3. **`/pagar` no dice qué se compra.** Muestra «Paquete de la institución» o «Plan de la institución»: ni nombre, ni unidades, ni precio, ni si es pago único. El importe aparece por primera vez dentro de la ventana de PagoPlux.
4. **Los datos de facturación se piden enteros cada vez.** Solo se prellenan nombre, correo y cédula del perfil del usuario; teléfono y dirección, nunca. Decisión explícita de la spec anterior («No los guardamos»).
5. **Solo cédula y RUC de persona natural** (`EcuadorId`, backend y frontend): una institución con RUC de sociedad no puede facturar a su nombre.
6. **PayPal y PagoPlux viven en sitios distintos.** PayPal sale del diálogo; PagoPlux, de `/pagar`. El texto de cambio de plan (crédito, fecha del primer cobro) solo existe en el diálogo.
7. **Tras cancelar en PayPal** se vuelve a `/admin/billing?pack=cancel` con un aviso y hay que buscar el paquete otra vez.
8. **Formulario largo:** cinco campos apilados a todo el ancho, sin agrupar.

Lo que ya está bien y **no se toca**: el importe lo fija el servidor al cotizar (`PaymentPurposeHandler.quote`); el pago solo se da por hecho con el aviso autenticado de PagoPlux o la captura/webhook de PayPal, nunca por el navegador; idempotencia por `(provider, external_ref)`, `UNIQUE (transaction_id, state)` y el almacén de eventos de PayPal; 409 `PAYMENT_IN_PROGRESS` que reanuda en vez de cobrar dos veces; topes por hora; reanudación con `?intent=`; historial de pagos en `/admin/billing`.

## 3. Objetivos, no objetivos y lo que sería un fracaso

**Objetivos**
- Compra de paquete o plan en **dos clics** hasta la pasarela («Comprar» → botón del checkout), y **sin teclear nada** en la recompra.
- Un solo checkout para PayPal y PagoPlux, con resumen real del producto y una única acción principal.
- Perfiles de facturación guardados con consentimiento, por institución, cifrados y aislados por institución.
- RUC de sociedades y entidades públicas admitido.

**No objetivos**
- La ventana del Paybox y las páginas de PayPal (son del proveedor).
- Tarifas, reglas de planes, créditos, renovaciones, comisión, liquidación, bandeja de PagoPlux.
- Factura electrónica del SRI; cobros recurrentes de PagoPlux (Plan 2 de la spec anterior).
- El alta de membresía (`/unirse`): ya elige medio y actúa con un solo botón, y el medio queda ligado a la suscripción que crea el alta. Solo hereda el `/pagar` nuevo (ver §5.6).

**Sería un fracaso** aunque funcione: guardar algo de la tarjeta; que el navegador decida que un pago está hecho; que un administrador de otra institución lea un perfil; relajar la CSP fuera de `/pagar`; que una compra sin guardar datos deje de ser posible.

## 4. Enfoques considerados

- **A. `/pagar` como checkout único (elegido).** «Comprar» navega directo a `/pagar`, que muestra resumen, medio de pago, facturación y un botón. Reutiliza la página, el hook, la CSP y las pruebas que ya existen; PayPal entra como un medio más que llama a los endpoints de siempre.
- **B. Checkout en un panel o diálogo sobre `/admin/billing`.** Se sentiría más inmediato, pero el Paybox exige una CSP relajada (scripts de PagoPlux, jQuery, marcos de 3DS) y la CSP se fija por documento: habría que relajarla en toda la aplicación o meter `/pagar` en un iframe (marcos anidados de 3DS, foco y lectores de pantalla). Deshace la decisión de seguridad que aisló el pago en una ruta propia. Descartado.
- **C. Dejar el diálogo y solo acortar `/pagar`.** Menos cambio, pero conserva justo el paso que el pedido quiere quitar y deja PayPal sin resumen. Descartado.

## 5. Diseño

### 5.1 Recorrido nuevo

```
/admin/billing ──«Comprar» / «Elegir plan»──▶ /pagar (checkout) ──▶ Paybox de PagoPlux  ─┐
   (sin diálogo, navegación completa)             │                                      ├─▶ resultado
                                                  └──────────────▶ PayPal ───────────────┘
```

- **«Comprar» y «Elegir plan» ya no abren diálogo:** llevan a `/pagar?purpose=…&ref=…&return=/admin/billing` con `goToCheckout`, también cuando solo PayPal está configurado. Sin ningún medio configurado, el botón sigue deshabilitado como hoy. El plan gratuito, «Contactar ventas» y el bloqueo por cambio programado no cambian. Los diálogos de **cancelar** y **mantener** plan se quedan: no son compras.
- **Clics:** PagoPlux pasa de 4 a 2 (primera vez, más los campos; recompra, sin teclear). PayPal se queda en 2 cuando es el único medio o el último usado; 3 si hay que cambiar de medio.

### 5.2 La página `/pagar`

Una columna en móvil; en escritorio, dos (formulario a la izquierda, resumen fijo a la derecha). Contenedor `max-w-4xl`.

```
┌ Logo de la institución ──────────────────────────────────────────────┐
│ Finalizar compra                                    ┌ Resumen ─────┐ │
│                                                     │ Paquete IA   │ │
│ Método de pago                                      │ 1 000 consul-│ │
│ (●) [PagoPlux] Tarjeta de crédito o débito          │ tas de IA    │ │
│ ( ) [PayPal]   Cuenta PayPal                        │ Pago único   │ │
│                                                     │──────────────│ │
│ Datos de facturación                                │ Total        │ │
│ ┌ Unidad Educativa Demo · RUC ••••••••9001 ───────┐ │ US$ 7,00     │ │
│ │ facturacion@demo.edu.ec        Cambiar · Editar │ │ IVA incluido │ │
│ └─────────────────────────────────────────────────┘ └──────────────┘ │
│ [ 🔒 Pagar US$ 7,00 con PagoPlux ]                                    │
│ El pago se hace en la ventana segura de PagoPlux. Aulas Virtuales     │
│ no ve ni guarda los datos de tu tarjeta.                  ← Volver    │
└──────────────────────────────────────────────────────────────────────┘
```

- **Resumen** (lo arma el servidor de la página, no el cliente): nombre real del paquete o plan; lo que incluye (unidades y bono del paquete; usuarios y cupos del plan); recurrencia en palabras («Pago único», «Prepago de un mes, no se renueva solo», «Suscripción mensual, se renueva hasta que la canceles» para PayPal); total en USD. Si el modo de impuesto de PagoPlux es `BASE12`, la línea «IVA incluido»; no se calcula un desglose porque los precios del catálogo son finales. Con PayPal y cambio de plan, el texto de crédito y primer cobro que hoy vive en el diálogo (`checkout/preview`).
  - Fuente para `PLAN`/`PACK`: un endpoint nuevo de solo lectura, **`GET /api/tenant/billing/checkout/options?purpose=&ref=`** (`billing:manage`), que la página llama en el servidor. Devuelve el producto (nombre, lo que incluye, importe del catálogo), `taxIncluded` y **los medios con su disponibilidad**: `methods: [{ provider, available, reason?, periodEnd? }]`. No escribe nada, no gasta el tope de pedidos por hora y no pide datos del pagador. 404 si el paquete o el plan no existe o no está a la venta.
  - Las reglas de disponibilidad son **las mismas funciones que ya rechazan al pagar**, no una copia en el frontend: `SubscriptionService.checkPrepaidAllowed` (PagoPlux no disponible con un plan de PayPal vigente o aprobado, `PAYPAL_ACTIVE`, o con un prepago de PagoPlux de **otro** plan, `PAGOPLUX_OTHER_PLAN`) y `checkPayPalAllowed` (PayPal no disponible mientras a un prepago de PagoPlux le queda periodo, `PAGOPLUX_PREPAID` con `periodEnd`), más `NOT_CONFIGURED` y el cambio programado (`SCHEDULED_CHANGE`). Los paquetes no tienen reglas: solo cuenta qué medios están configurados.
  - Fuente para `MEMBERSHIP`: la oferta pública de membresía (título y precio), que gana el campo `pagoPluxTaxIncluded`; `PagoPluxStatus` (API pública del módulo) expone `taxIncluded()` para `billing` y `membership`.
  - El resumen es informativo. **El importe que se cobra lo sigue fijando el servidor** al crear el pedido o la orden, y esas mismas reglas se vuelven a comprobar ahí (el estado pudo cambiar entre cargar y pagar: el 409 se muestra en la página sin perder los datos).
- **Método de pago:** `RadioGroup` de tarjetas con logotipo y nombre (activos locales en `public/`, nada remoto). Se pintan los medios configurados; uno **no disponible** para ese producto sale deshabilitado con su motivo en una línea («No disponible: tu plan prepago sigue vigente hasta el 3 dic» · «Cancela antes tu suscripción de PayPal» · «Ya tienes un prepago de otro plan: escribe a soporte para cambiarlo»). Con un solo medio configurado no hay radios, solo la tarjeta. **Si ninguno está disponible**, la página muestra el resumen, el motivo y «Volver», sin formulario ni botón de pago. Preselección: el último medio usado en este navegador (`localStorage`, solo la palabra `PAGOPLUX` o `PAYPAL`) si está disponible; si no, el primero disponible, con PagoPlux por delante.
- **Datos de facturación:** solo con PagoPlux seleccionado (PayPal pide los suyos). Ver §5.3.
- **Botón único y contextual:** «Pagar US$ 7,00 con PagoPlux» o «Continuar con PayPal». Deshabilitado y con indicador mientras hay una petición; se mantiene ocupado unos segundos tras navegar a PayPal, como hoy.
- **PagoPlux, un solo clic:** valida → guarda el perfil si se marcó → crea el pedido → carga el Paybox → **abre la ventana sin pantalla intermedia** (clic programado en `#pay` tras `Data.init`). Si la ventana no llega a abrirse o se cierra sin pagar, la página queda como estaba, con los datos intactos, y el mismo botón vuelve a abrirla (mismo pedido si nada cambió; `Data.reload` con un pedido nuevo si cambió algún dato).
  - **Riesgo a comprobar en el sandbox:** no está documentado que el Paybox enganche `#pay` de forma síncrona en `Data.init`. Si el clic programado no abre la ventana de forma fiable, se reintenta unos cuadros después y, a los 2 s sin ventana, el botón principal pasa a decir «Abrir la ventana de pago» (el comportamiento de hoy, como respaldo). Es el único paso que podría quedarse por obligación técnica del proveedor.
- **PayPal:** el botón llama a los endpoints de hoy (`tenant/billing/checkout`, `…/packs/{code}/checkout`) y navega a la `approveUrl` https. Sin pasos nuevos. El regreso sigue llegando a `/admin/billing?…` y lo procesa la pantalla de cobros como hoy.
- El aviso «la ventana de PagoPlux solo está en español» pasa de alerta azul a una línea bajo el botón, visible solo con PagoPlux y con la interfaz en inglés.

### 5.3 Perfiles de facturación

**Qué se guarda:** tipo de identificación (`CEDULA` | `RUC`), identificación, nombre o razón social, dirección, teléfono, correo y una etiqueta opcional («Institución», «Personal»). **Nunca** nada de la tarjeta.

**De quién son (aislamiento):**

| Ámbito | Para | Quién lee y escribe |
|--------|------|---------------------|
| `INSTITUTION` (`owner_user_id` nulo) | `PLAN`, `PACK` | quien tenga `billing:manage` en esa institución |
| `PERSONAL` (`owner_user_id` = usuario) | `MEMBERSHIP` con sesión | solo ese usuario, en esa institución |

Un perfil de otra institución, o personal de otro usuario, responde **404** igual que uno inexistente. Hasta **5 perfiles por ámbito**; uno marcado como predeterminado.

**Persistencia** — migración aditiva `V64__billing_profile.sql`:

```sql
CREATE TABLE billing_profile (
  id             uuid PRIMARY KEY,
  tenant_id      uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  owner_user_id  uuid,                    -- NULL = de la institución; FK al usuario con borrado en cascada
  label          text CHECK (label IS NULL OR length(label) BETWEEN 1 AND 40),
  data_enc       bytea NOT NULL,          -- JSON de los seis datos, SecretBox (AES-256-GCM)
  is_default     boolean NOT NULL DEFAULT false,
  consent_at     timestamptz NOT NULL,    -- cuándo se aceptó guardar
  consent_by     uuid NOT NULL,           -- quién lo aceptó
  created_at     timestamptz NOT NULL DEFAULT now(),
  updated_at     timestamptz NOT NULL DEFAULT now(),
  updated_by     uuid
);
-- índice único parcial: un predeterminado por (institución, ámbito/usuario); RLS como el resto del esquema
ALTER TABLE billing_profile ENABLE ROW LEVEL SECURITY;
ALTER TABLE billing_profile FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON billing_profile
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
```

- Los seis datos van cifrados juntos con `SecretBox` (la clave maestra de los ajustes, como el destino de un retiro), con el contexto `billing-profile:<tenant>:<id>`: un valor copiado a otra fila no se abre. Sin `SETTINGS_MASTER_KEY`, guardar se rechaza y la lista responde `canSave: false`: el checkout funciona igual, sin la casilla.
- Queda **fuera del respaldo nativo de la institución** (como el feed del calendario): es dato personal cifrado con una clave de la plataforma, y restaurarlo en otra instalación no lo abriría.
- Ningún log lleva los datos; los errores de validación nombran el campo, nunca el valor (como hoy).

**API** (módulo `billing`, controlador propio porque el permiso depende del ámbito):

| Método | Ruta | Qué hace |
|--------|------|----------|
| GET | `/api/tenant/billing-profiles?scope=` | lista del ámbito con los datos completos (hacen falta para editar y para el Paybox) y `canSave` |
| POST | `/api/tenant/billing-profiles` | crea; exige `consent: true` (422 sin él); 409 al pasar de 5 |
| PUT | `/api/tenant/billing-profiles/{id}` | edita datos, etiqueta y predeterminado |
| DELETE | `/api/tenant/billing-profiles/{id}` | borra de verdad; si era el predeterminado, lo hereda el más reciente |

Validación en servidor: **exactamente la del pago**, no una parecida. Los topes de `PayerBody`, el saneado (`ParamSanitizer`) y las reglas de `IntentService` (campo vacío tras sanear, correo que el saneado altera) se extraen a un validador público del módulo `pagoplux` (junto a `EcuadorId`), que usan `IntentService` y los perfiles: un perfil que se guarda no puede fallar luego al pagar por su forma. **La creación del pedido no cambia de contrato:** el navegador sigue mandando `payer` con los datos (los del perfil elegido o los del formulario), así `IntentService`, el saneado y el HMAC de la identificación quedan como están.

**En el checkout:**
- **Sin perfiles:** formulario compacto en rejilla de dos columnas (tipo + identificación; nombre a todo el ancho; teléfono + correo; dirección), prellenado con lo que se sabe del usuario. Debajo, la casilla **sin marcar**: «Guardar estos datos para futuras compras» y la explicación: *«Los guardamos cifrados para rellenar este formulario la próxima vez. Los verán quienes administran los cobros de {institución}. Puedes editarlos o borrarlos cuando quieras. No guardamos datos de tu tarjeta.»* (para `PERSONAL`: «Solo tú los verás.»)
- **Con perfiles:** tarjeta compacta del predeterminado (nombre, identificación enmascarada salvo los 4 últimos, correo) con «Cambiar» (lista de perfiles y «Añadir otro») y «Editar» (el mismo formulario en línea, con «Guardar cambios» y «Borrar»). Pagar con datos distintos sin guardarlos también es posible («Usar otros datos solo esta vez»).
- Guardar o editar ocurre en el mismo clic del pago, antes de crear el pedido. Si guardar falla, **el pago sigue** y se avisa de que los datos no quedaron guardados.
- Alta pública de membresía (sin sesión): formulario sin casilla. El texto actual «No los guardamos» se cambia por «Solo se usan para este pago» ahí y se retira del resto.
- En `/admin/billing` se añade una línea «Datos de facturación guardados: N · Gestionar», que abre un diálogo de carga perezosa con la lista, editar y borrar: se pueden consultar y borrar sin comprar nada.
- **Perfiles `PERSONAL` (aprobado):** la misma línea y el mismo diálogo en «Mi membresía» (`/profile/membership`), visible solo si el usuario tiene alguno guardado. Sin eso, quien guardó sus datos al pagar una membresía solo podría verlos o borrarlos iniciando otra renovación, y el texto del consentimiento promete lo contrario.

### 5.4 Identificación ecuatoriana

`EcuadorId` (backend) y `ecuador-id.ts` (frontend) pasan a devolver el tipo reconocido y admiten:

| Tipo | Forma | Verificador |
|------|-------|-------------|
| Cédula | 10 dígitos, provincia 01–24 o 30, tercer dígito 0–5 | módulo 10 (hoy) |
| RUC persona natural | cédula + establecimiento ≠ `000` | el de la cédula (hoy exige `001`; se acepta cualquier establecimiento) |
| RUC sociedad privada | 13 dígitos, tercer dígito 9, establecimiento ≠ `000` | módulo 11, coeficientes 4 3 2 7 6 5 4 3 2, dígito 10 |
| RUC entidad pública | 13 dígitos, tercer dígito 6, establecimiento ≠ `0000` | módulo 11, coeficientes 3 2 7 6 5 4 3 2, dígito 9 |

El tipo elegido en el formulario debe coincidir con el reconocido. `EcuadorId` se mueve a la API pública del módulo (lo usan `pagoplux` y `billing`).

**Sale activado, sin interruptor:** el dueño pidió admitir el RUC de persona jurídica. **Limitaciones a avisar:** (1) el SRI ha advertido que algunos RUC nuevos pueden no cumplir el dígito verificador; si aparece un caso real, la validación de sociedades se relaja a solo la forma con un cambio de código (no hay ajuste de plataforma para esto). (2) La liquidación exige que la identificación que devuelve PagoPlux en el aviso coincida con la del pedido (`require-identification-match`); con un RUC de sociedad no está probado qué devuelve PagoPlux, y si difiere el pago cae en «en revisión» (no se pierde, se concilia en la bandeja). No es un riesgo nuevo de este tipo de identificación: con el sandbox rechazando todo, la coincidencia tampoco está probada todavía con una cédula. Se prueba con cédula y con RUC de sociedad en cuanto el sandbox cobre, y antes de activar PagoPlux en producción.

### 5.5 Después del pago

| Situación | Qué ve la persona | Qué decide |
|-----------|-------------------|-----------|
| Procesando (PagoPlux) | indicador, «no cierres la página», aviso del navegador al salir | consulta al servidor |
| Pagado | «Pago confirmado», qué se acreditó, **«Volver a Cobros»** (principal) y «Ver historial de pagos» | `PAID` del servidor |
| En revisión | «No vuelvas a pagar, te avisaremos» | `REVIEW` |
| Rechazado en el Paybox / ventana cerrada | el checkout intacto, mensaje y el mismo botón para reintentar | sin cobro |
| Caducado | «El pedido caducó» + «Empezar de nuevo» en la misma página (hoy manda a volver atrás) | `EXPIRED` |
| Verificando | sin cambios (no invita a pagar otra vez) | — |
| PayPal cancelado | en `/admin/billing`, el aviso de hoy más **«Volver al checkout»** del mismo producto (el propósito y la referencia se guardan en `sessionStorage` al salir hacia PayPal; nunca datos personales) | — |
| PayPal pendiente / aprobado | como hoy (captura, sondeo de 30 s, «recarga más tarde») | backend |

Duplicados: botón deshabilitado durante la petición y la navegación; 409 `PAYMENT_IN_PROGRESS` reanuda el pedido; la acreditación sigue siendo idempotente en el servidor. **Sin cambios de backend en liquidación ni webhooks.**

### 5.6 Membresía

`/pagar` con `purpose=MEMBERSHIP` usa la página nueva: resumen con el título y el precio de la oferta, perfiles `PERSONAL` si hay sesión, apertura directa del Paybox. Sin selector de medio (el medio ya quedó fijado al crear la suscripción en `/unirse` o «Renovar»). `/unirse` y «Mi membresía» no cambian.

## 6. Qué se toca

**Frontend:** `tenant/pagar/page.tsx` y `checkout-view.tsx` (rediseño; se parten en resumen, selector de medio y facturación), `lib/pagoplux/hooks.ts` (apertura directa, reintento sin perder datos, «empezar de nuevo» tras caducar), `lib/pagoplux/ecuador-id.ts`, `lib/billing-profiles/*` (nuevo), `admin/billing/billing-view.tsx` y `plan-grid.tsx` (sin los dos diálogos de compra, «Volver al checkout», línea de perfiles), `profile/membership/my-membership.tsx` (solo la línea de perfiles personales, si se aprueba), mensajes `es`/`en` (`pagar`, `admin.billing`), logotipos en `public/`. La CSP no cambia: navegar a PayPal no la necesita y la API es `'self'`.

**Backend:** `V64__billing_profile.sql`; `billing.internal` (`BillingProfileStore`, `BillingProfileService`, `web/TenantBillingProfileController`); `GET …/billing/checkout/options` (lectura; reutiliza `checkPrepaidAllowed` y `checkPayPalAllowed`); `EcuadorId` y el validador del pagador públicos en `pagoplux` (y `EcuadorId` ampliado); `PagoPluxStatus.taxIncluded()` y `pagoPluxTaxIncluded` en la oferta pública de membresía; clasificación de la tabla como excluida del respaldo. `IntentService` solo cambia para llamar al validador extraído (mismo comportamiento, mismas pruebas). Nada en `SettlementService`, webhooks ni PayPal.

**Memoria:** ADR nuevo (perfiles de facturación guardados con consentimiento; enmienda la spec de PagoPlux §4.2) y ADR del checkout único; `estado-actual`, `aprendizajes`, `docs/deploy.md` (V64, sin variables nuevas).

## 7. Pruebas y criterios de aceptación

| # | Escenario | Cómo se comprueba |
|---|-----------|-------------------|
| 1 | Primera compra sin perfiles | vitest de la vista + e2e con Paybox falso |
| 2 | Compra con datos precargados | vitest + e2e: cero campos tecleados, un clic |
| 3 | Edición de un perfil | vitest + integración del `PUT` |
| 4 | Compra con PagoPlux | e2e con Paybox falso y aviso simulado contra el backend local |
| 5 | Compra con PayPal | vitest (llama al endpoint y navega a la `approveUrl`); sandbox de PayPal si hay credenciales locales |
| 6 | Cancelar y reintentar | e2e: cerrar el Paybox conserva los datos; `?pack=cancel` ofrece volver |
| 7 | Pago confirmado | integración existente de liquidación + vista `paid` |
| 8 | Pendiente o rechazado | vistas `review`, `callback`, `expired`, `verifying` |
| 9 | Sin duplicados | doble clic en vitest; 409 `PAYMENT_IN_PROGRESS`; idempotencia existente |
| 10 | Aislamiento entre instituciones | integración con dos instituciones: lista vacía, 404 en `PUT`/`DELETE`, y RLS probada con el contexto de la otra |
| 11 | Medio no disponible | integración de `checkout/options` con plan PayPal vigente, prepago de otro plan y prepago con periodo; vitest de la tarjeta deshabilitada y de «ninguno disponible» |

Además: accesibilidad con teclado y lector (radios, foco al cambiar de estado, errores asociados al campo), reflujo en móvil (`mobile-reflow.spec.ts`), presupuesto de bundle de cobros, `zones.test.ts`.

**Limitación conocida:** el sandbox de PagoPlux rechaza hoy las transacciones («Transacción no permitida», caso abierto con su soporte). La apertura directa del Paybox sí se puede probar ahí; el pago completo con tarjeta, no, hasta que respondan. Los escenarios 4 y 7 se cierran con el aviso simulado.

## 8. Queda a criterio de quien lo construye

Nombres de componentes y de claves de traducción; forma exacta del JSON cifrado; si el diálogo de gestión de `/admin/billing` reutiliza el formulario del checkout tal cual; el arte de los logotipos; el orden de las tareas del plan.

## 9. Enmiendas durante la implementación

Decisiones del controlador durante la ejecución que cambian lo escrito arriba (una línea cada una):

- §5.3: la API de perfiles nombra los campos rechazados `payer.<campo>` (también `payer.identification` si el tipo no coincide), `label` y `consent`.
- §5.3: la casilla «Guardar estos datos para futuras compras» **nunca** nace marcada, en ningún flujo; «Añadir otro» y «Usar otros datos solo esta vez» se funden en «Usar otros datos», con la casilla sin marcar.
- §5.3: la edición en línea del checkout no tiene «Guardar cambios» ni «Borrar»: se guarda con el clic de pagar (la pantalla lo dice), se puede usar lo editado solo esa vez y borrar vive en el gestor de perfiles.
- §5.3: los perfiles que ya no se descifran (p. ej. tras rotar la clave maestra) se listan como `readable: false`, se pueden borrar y cuentan para el tope de 5.
- §5.3: las reglas de forma del pagador salen de una sola fuente: las anotaciones de Bean Validation de `PayerData` (las mismas que el cuerpo del pago) más `PayerRules`.
- §5.3: tras guardar, el checkout paga con los datos que devuelve el servidor (ya normalizados), y un guardado que falló no se reintenta en ese checkout.
- §5.3: el diálogo de gestión no recibe el nombre de la institución (texto «esta institución»).
- §5.2: un plan que no se vende responde lo que ya lanza `SubscriptionService.purchasable` (422 o 404), no siempre 404; el frontend trata todo 4xx de `checkout/options` como «no encontrado».
- §5.2: los motivos de un medio no disponible reflejan la función que de verdad rechaza: PayPal ⇒ `SCHEDULED_CHANGE` o `PAGOPLUX_PREPAID`; PagoPlux ⇒ `PAYPAL_ACTIVE` o `PAGOPLUX_OTHER_PLAN`.
- §5.2: el motivo de un medio deshabilitado se lee con contraste normal (no atenuado con la tarjeta).
- §5.2: el botón de pago queda ocupado mientras se abre el Paybox (hasta 2 s); se mantiene el segundo clic automático a los 300 ms.
- §5.2 y §5.6: pagador extranjero sin tipo «Pasaporte»: en `PLAN`/`PACK`, «¿No tienes cédula ni RUC? Paga con PayPal» si PayPal está disponible; en el alta pública de membresía, un enlace a `/unirse` para elegir PayPal; con sesión en membresía, sin pista.
- §5.6: el resumen de membresía lee la oferta sin caché y respeta `enabled` y `pagoPluxEnabled`.
- §5.4: el RUC de persona natural admite cualquier establecimiento distinto de `000` (las pruebas que codificaban «solo 001» se actualizaron).
- §7: el crecimiento de `/admin/billing` (+0,47 KB gzip) se acepta.
- §5.2 y §5.5: la pantalla de cobros de la institución se nombra como en su menú, «Plan y pagos» / "Plan and billing": «Volver a Plan y pagos» tras el pago (no «Volver a Cobros») y la nota del tope de perfiles remite a «Plan y pagos».
