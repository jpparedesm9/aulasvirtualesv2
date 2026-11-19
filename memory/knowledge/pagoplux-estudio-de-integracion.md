---
tipo: conocimiento
estado: vigente
fecha: 2026-11-18
actualizado: 2026-11-18
tags: [conocimiento, cobros, pagoplux, paybox, webhook, recurrentes, certificacion, ecuador, pasarela-local, investigacion]
---

# PagoPlux: estudio de la documentación y de lo que hace falta para integrarlo

Investigación (2026-11-18), **solo lectura: no hay código ni se probó nada contra el sandbox**. Pedido del usuario: añadir un procesador de pagos **paralelo a PayPal**, con **PagoPlux como principal**. Fuentes: los PDF y Excel que envió el equipo técnico de PagoPlux (carpeta local `~/PagoPlux/`, lista en §1) y el código de cobros de `main` (módulos `billing`, `membership`, `withdrawal`). Decisión asociada: [[0125-pagoplux-procesador-principal-junto-a-paypal]] (propuesta). Trabajo pendiente: [[0009-integracion-pagoplux]].

> [!abstract] Resumen
> - **PagoPlux** (PLUX S.A., Ecuador) es la «pasarela local» que [[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]] (§8, punto 4) dejó como requisito previo del lanzamiento en Ecuador.
> - La integración web es el **Botón de pagos «Paybox»**: dos scripts externos (jQuery y el de PagoPlux), un objeto `data` y un callback `onAuthorize`. El navegador abre el modal de PagoPlux; **no hay redirección ni orden creada por API**. El resultado llega por el callback (cliente, no fiable) y por **webhook** (servidor, con Basic Auth).
> - Cubre tarjeta crédito/débito (con diferidos), efectivo (Facilito), BIMO y transferencia, en USD, pidiendo **cédula/RUC, teléfono y dirección** del pagador.
> - Lo documentado cubre bien el **pago único**. El **pago recurrente** está documentado solo del lado del botón y del panel; **falta la API REST** (consulta de estado, planes, suscripciones, reversos), que hay que pedir.
> - El modelo de PayPal (crear suscripción por API → aprobar en una página de PayPal → volver → webhook firmado) **no se parece** al de PagoPlux. No es cambiar un cliente HTTP: hay que decidir arquitectura (§9).
> - Cinco bloqueantes de diseño: documentación de la API, referencia del comercio en el webhook, recurrentes con importe por suscripción, reembolsos pasado el corte de las 17:30 y modelo de establecimiento (la plataforma cobra por cuenta de instituciones). Detalle en §10.

---

## 1. Material recibido

| Archivo | Versión / fecha | Qué contiene |
|---|---|---|
| `PLUX Guia de implementación de Botón de pagos - React 1.2.pdf` | 1.2 · feb 2026 (nuevo: «control de pago recurrente») | Guía web para React/Next.js: scripts, objeto `data`, componente, respuesta, tarjetas de prueba |
| `PLUX Guia de implementacion de Boton de pagos Movil 1.3.pdf` | 1.3 · abr 2025 (historial hasta 1.4, 24-09-2025) | Plugins Ionic, React Native, Flutter, Android (Kotlin/Java) e iOS; tabla de atributos `PagoPluxModel` |
| `Manual de desarrolladores actualizado PLUX.docx.pdf` (hay copia idéntica «(1)») | 1.7 · jun 2025 | Claves de API (acceso y pago), **webhook** («Hook para Pago») y su registro de invocaciones |
| `Manual de usuario PLUX.pdf` | 1.7 · jun 2025 · 74 págs | Panel del comercio: transacciones, QR/links de pago, planes y suscripciones, reversos, financiamiento, perfil, MFA |
| `Checklist Web.xlsx` | — | 16 requisitos técnicos de certificación + casos adicionales (hojas «Establecimiento» y «Plux») |
| `Checklist Movil.xlsx` (hay copia idéntica «(1)») | — | 17 requisitos para app móvil |
| `Formulario PagoPlux_V1_23_TEST.xlsx` | v1.23 | Alta de comercio y usuarios en el **sandbox** |
| Vídeo de apoyo Flutter (enlace de Drive en el correo) | — | No revisado |

> [!note] Lo que **no** vino
> Ninguna especificación de **API REST** (estado de transacción, planes, suscripciones, reversos, registro de tarjeta). El manual de desarrolladores solo dice que «el comercio debe tener activo el permiso de manejo de API’s» y que existen API para «registro y control de tarjetas, suscripciones, reversos, pagos normales, recurrentes y estado de una transacción»; remite al asesor.

---

## 2. Cómo funciona el Botón de pagos (web, guía React 1.2)

**Fuente de verdad del flujo: el navegador.** PagoPlux no expone (en lo recibido) un endpoint para crear un pedido ni una URL de pago: el comercio le pasa los datos en JavaScript y PagoPlux pinta el modal.

### 2.1 Pasos de la guía

1. En `<head>`: **jQuery 3.4.1** (`code.jquery.com/jquery-3.4.1.min.js`) y el script del Paybox:
   - Sandbox: `https://sandbox-paybox.pagoplux.com/paybox/index_angular.js`
   - Producción: `https://paybox.pagoplux.com/paybox/index_angular.js`
   - Si el sitio ya trae jQuery no hace falta cargarlo otra vez.
2. Un objeto `data` con los datos del pago (§2.2).
3. `Data.init(data)` al montar (global `Data` que crea el script) y `Data.reload(data)` si cambian los datos.
4. Dos elementos en el DOM: `<div id="modalPaybox">` y `<button id="pay" type="submit">`. El botón va oculto (`display:none`) en el ejemplo y lleva como fondo `…/img/pagar.png` de PagoPlux; el estilo es libre («los estilos varían según el comercio»).
5. Al pulsar «Pagar ahora» se abre el **Paybox** (popup/modal) con los datos del JSON. El pagador elige medio (Tarjeta, Efectivo, Billetera, Transferencia), escribe tarjeta, nombre y cédula/RUC, cuotas (corriente/diferido) y «Completar Pago».
6. Si el pago sale bien se ejecuta `onAuthorize(response)`. **Si el usuario cierra el popup o cancela, no se ejecuta nada.**

### 2.2 Campos de `data`

| Campo | Oblig. | Significado y notas |
|---|---|---|
| `PayboxRemail` | sí | Correo de la **cuenta PagoPlux del establecimiento**. PagoPlux valida que exista y de ahí saca MID y TID |
| `PayboxSendmail` | sí | Correo del pagador (recibe la notificación) |
| `PayboxRename` | sí | Nombre del establecimiento (se muestra en el botón) |
| `PayboxSendname` | sí | Nombre del pagador |
| `PayboxBase0` | sí | Total de productos **sin IVA**, 2 decimales |
| `PayboxBase12` | sí | Total de productos **con IVA, impuesto incluido**, 2 decimales. Ejemplo de la guía móvil: 60,00 + IVA 12 % (7,20) = 67,20 |
| `PayboxDescription` | sí | Descripción del pago |
| `PayboxProduction` | sí | `true` producción · `false` sandbox |
| `PayboxEnvironment` | sí (web) / no (móvil) | `sandbox` · `prod` (móvil admite además `development`, `product`) |
| `PayboxLanguage` | sí | `es` (único valor documentado) |
| `PayboxPagoPlux` | sí | `true` (tipo de iframe por defecto) |
| `PayboxDirection` | sí | Dirección del tarjetahabiente |
| `PayBoxClientPhone` | sí | Teléfono del tarjetahabiente |
| `PayBoxClientIdentification` | sí | Identificación (cédula/RUC) del tarjetahabiente |
| `PayBoxClientName` | móvil | Nombre del cliente; si no es editable se muestra fijo |
| `onAuthorize` | sí | Callback de resultado |
| **Solo pagos recurrentes** | | |
| `PayboxRecurrent` | sí | `true` pago recurrente · `false` pago normal |
| `PayboxIdPlan` | si recurrente | **Id o nombre exacto del plan registrado en el comercio** (el plan se crea en el panel) |
| `PayboxPermitirCalendarizar` | si recurrente | `true` cobros automáticos según la frecuencia del plan · `false` cobros **por solicitud** |
| `PayboxPagoInmediato` | si recurrente | `true` debita al pagar · `false` debita en la fecha de corte del plan |
| `PayboxCobroPrueba` | si recurrente | `true` cobra 1 $ de prueba y lo reversa solo (exige `PagoInmediato = false`) |
| **Solo móvil (opcionales)** | | |
| `payboxOnlyDebit` / `payboxOnlyCredit` | no | Restringe a débito o a crédito |
| `payboxPermitirBloquearDiferimientos` | no | Bloquea la opción de diferir |

> [!warning] Reglas sueltas que salen de las guías
> - **No usar `&` ni `=` en ningún parámetro** (en navegadores móviles rompen la integración web). Hay que sanear `PayboxDescription`, nombres y direcciones.
> - La guía llama **«IVA 12»** al campo `Base12`. La tasa vigente en Ecuador debe confirmarse con PagoPlux y con contabilidad antes de decidir cómo se parten los importes (§10.1).
> - Las pruebas piden una **cédula ecuatoriana válida**.
> - El sitio del manual no es compatible con Internet Explorer.

### 2.3 Respuesta de `onAuthorize`

Éxito = `response.status === 'succeeded'`. Campos: `amount`, `deferred`, `interest`, `interestValue`, `amountWoTaxes`, `cardInfo` (tarjeta enmascarada), `cardIssuer`, `cardType`, `clientID`, `clientName`, `fecha`, **`id_transaccion`** (id de PagoPlux), `state`, **`token`** (voucher), `tipoPago`.

> [!danger] El callback es del navegador
> Cualquiera puede llamar a la función propia con un objeto inventado. **Nunca** se concede acceso ni se marca un cobro como pagado por lo que diga `onAuthorize`: solo por el webhook (o por una consulta a la API de PagoPlux si resulta existir).

### 2.4 Móvil (guía 1.3) — hoy no aplica

El plugin es un **WebView** que abre `https://paybox.pagoplux.com/movil.html` (producción) o `https://sandbox-paybox.pagoplux.com/movil.html` (sandbox) con los mismos atributos. Requisitos: Flutter `flutter_inappwebview ^6.0.0` + `provider ^6.0.5`; Android `targetSdkVersion ≥ 30` y Java ≥ 1.8; iOS con `NSAllowsArbitraryLoads` en `Info.plist`. **La plataforma no tiene app nativa** (frontend Next.js), así que el checklist móvil y el plugin Flutter no se usan; solo habría que comprobar que el Paybox web funcione bien en navegadores móviles.

---

## 3. Webhook («Hook para Pago»)

Se configura **a mano en el panel** (Developers → Web Hook): URL del comercio, **credencial** (un par Id Cliente / Clave Secreta de «Claves de API de acceso»), tipo de pago (en la captura: «Pago Tarjeta») y un interruptor de estado. El mismo panel tiene «Ver respuestas»: registro de invocaciones con fecha, **código de respuesta HTTP**, mensaje enviado y respuesta recibida.

**Petición que hará PagoPlux:** `POST`, `Content-Type: application/json`, autenticación **Basic** con `IdCliente:ClaveSecreta` en base64.

```json
{
  "amount": 7.00,
  "cardInfo": "XXXX XXXX XXXX 0000",
  "cardIssuer": "VISA",
  "cardType": "credit",
  "clientID": "1003088679",
  "clientName": "CRISTIAN BASTIDAS",
  "fecha": "2020-08-26 09:40:46",
  "id_transaccion": "6a574ae6-1",
  "state": "PAGADO",
  "token": "088021-200826-000019",
  "tipoPago": "TARJETA"
}
```

> [!bug] Lo que el webhook **no** trae (y es lo que más condiciona el diseño)
> - **Ninguna referencia del comercio**: ni pedido, ni descripción, ni correo del pagador, ni plan, ni id de suscripción. Solo `clientID` (cédula) y `amount`.
> - **Ni firma ni id de evento ni tipo de evento.** La autenticación es un secreto compartido; la idempotencia solo puede apoyarse en `id_transaccion` (+ `state`).
> - **Ni tarifa del procesador** (PayPal sí manda `transaction_fee`, y [[0104-venta-neta-comision-al-vender-y-credito-de-subida]] la usa; aquí habría que estimarla siempre).
> - No se documentan **reintentos**, **código de respuesta esperado**, **tiempo máximo**, **IP de origen** ni **otros estados** además de `PAGADO`.
> - **Cabecera ambigua:** el texto del manual dice `Authentication: Basic …` en el ejemplo de `curl`, la captura dice `Authorization: Basic …`. El receptor debe aceptar ambas (y preguntar cuál es la real).

---

## 4. API REST y claves (lo poco que se sabe)

- **Claves de API de acceso:** par `Id Cliente` + `Clave Secreta` que se crea con «Nuevo», se regenera o se elimina en el panel. Sirven para el webhook (Basic) y para llamar a las API **si el comercio tiene el permiso de API activo** (lo activa el asesor).
- **Claves de API de pago:** una **clave pública** (PEM, botón «Generar») para **cifrar los datos de tarjeta** al usar la «API de pago». Esa vía manda datos de tarjeta desde nuestro servidor o nuestro navegador y **amplía el alcance PCI**: se recomienda **no usarla** y quedarse con el botón (la tarjeta se escribe en el modal de PagoPlux, que muestra sello PCI/SSL; el alcance exacto es una inferencia a confirmar).
- Del formulario sandbox: el servicio «Permiso Api de Pago» es una casilla aparte de «Botón de pagos».

---

## 5. Panel y operación (manual de usuario)

### 5.1 Estados de una transacción
`Abierta` (se abrió un link) · `Anulada` · `Aprobada` (pagada) · `Depositada` (el adquirente emitió comprobante) · `Pendiente` (se generó código CIP/efectivo y falta el pago) · `Rechazada` · `Reverso fuera de horario` · `Solicitada` (link generado). Anular solo existe para `Solicitada`/`Abierta`.

### 5.2 Reversos (devoluciones)
- **Solo pagos con tarjeta, el mismo día y hasta las 17:30** (corte diario de los bancos).
- Se hace **desde el panel**, a mano, y pide un **código de verificación** que llega al correo del establecimiento.
- **Reversar un pago recurrente no cancela la suscripción**; eso se hace aparte en «Administrar suscripciones».
- No se documenta ningún reembolso pasado el corte ni parcial. **Para nosotros cambia mucho** (§9.2).

### 5.3 Recurrentes (planes y suscripciones)
- **Plan** (Tus Negocios → Recurrentes): nombre, **frecuencia (el manual dice «diario o mensual»; no menciona anual)**, valor con o sin IVA, fecha fin, activo. Se crea **en el panel**; no se documenta crearlo por API.
- **Pago recurrente** (Transacciones → Cobros → Pago recurrente): se elige plan y si se **calendariza**:
  - *No* → suscripción permanente, el comercio **solicita cada cobro a mano**.
  - *Sí* → cobros automáticos en **cuotas** (ejemplo: plan diario de 10 cuotas = 10 días); sin número de cuotas, sigue hasta que caduque el plan o se anule.
- **El pago inicial es variable; desde el segundo se cobra el monto del plan.** Hay «Cobro de prueba» de 1 $.
- El cliente debe **aceptar los términos y condiciones del establecimiento** (se configuran en Perfil; si faltan, el flujo avisa). Además hay una **URL de anulación de suscripción** que el comercio publica para sus clientes.
- **Administrar suscripciones:** cancelar, **registrar nueva tarjeta** (abre una pestaña de PagoPlux), **modificar** valor o fecha de cobro («permanente, no afecta al plan original»). Una suscripción nace al primer pago recurrente exitoso, por tarjeta o por efectivo.
- **Cobros masivos** por CSV (normales o recurrentes; columnas con base 0/12, correo, identificación, dirección, teléfono, descripción, tipo, plan, duración del link, referencia, **número y frecuencia de reintentos**, calendarizar) y **Registrar tarjeta** (asocia una tarjeta a un cliente sin cobrar).
- Un **cliente** (tabla «Clientes») queda registrado por identificación; **cada link nuevo actualiza nombre, teléfono, correo y dirección** de esa identificación y de sus transacciones anteriores.

### 5.4 Medios de pago y otros
- Tarjeta crédito/débito; **diferidos** (3 a 36 meses) solo con ciertos adquirentes (Guayaquil, Diners, Internacional, Produbanco) y según el plan de financiamiento del comercio.
- **Efectivo** en cadenas Facilito (código con fecha máxima, se activa con el asesor). **BIMO** y **transferencia** (esta exige crear una cuenta bancaria en «Cuentas»).
- **Links de pago** (Pago normal): QR + enlace + correo; vida **30 minutos** por defecto (se cambia con el asesor). El QR del dashboard **no caduca**.
- Reportes: exportación Excel con rango máximo de **31 días**; más de 3.000 filas va por correo; más de 6.000, a soporte.
- Seguridad de la cuenta del comercio: MFA opcional, caducidad y repetición de contraseñas, bloqueo por intentos, sesión de 15 min de inactividad, cierre al cerrar pestaña.
- Notificación por correo al comprador y al establecimiento, con alertas si el nombre no corresponde a la cédula o si el correo no existe.

---

## 6. Entornos y pruebas

| Entorno | Script | Panel / datos |
|---|---|---|
| Sandbox | `sandbox-paybox.pagoplux.com/paybox/index_angular.js` · `PayboxProduction:false` · `PayboxEnvironment:'sandbox'` | Usuarios sandbox por el formulario (§7) |
| Producción | `paybox.pagoplux.com/paybox/index_angular.js` · `true` · `'prod'` | Credenciales distintas tras la certificación |

**Tarjetas de prueba (solo sandbox; «no son válidas en producción»).** Titular `John doe`, vencimiento **abr-29** (04/2029), CVV 123 (Amex **1234**), OTP **123456** para Diners y Discover. Transcritas del texto del PDF; contrastar con el original antes de usarlas.

| Resultado | Visa | Amex | Mastercard | Diners | Discover |
|---|---|---|---|---|---|
| Éxito | 4540639936908783 | 376651861404404 | 5230428590692129 | 36417200103608 | 6011761603370843 |
| Cupo no disponible | 4540633357674263 | 376651681114324 | 5230426513413979 | 36707777533427 | 6011635662534327 |
| Tarjeta expirada | 4540636579673146 | 376651373069836 | 5230422993522090 | 36899627890729 | 6011584522711685 |
| Tarjeta bloqueada | 4540632093612050 | 376651198045250 | 5230424748383364 | 30513704308648 | 6011550021804842 |
| Día par OK / impar error | 4540639405966494 | 376651368448755 | 5230424845336083 | 38164167149624 | 6011994276172051 |

La fila «día par/impar» sirve para probar reintentos de cobros recurrentes (dependen del día del mes en que se pruebe). El checklist exige además ver el flujo **OTP (Diners)** y **3DS (Visa)**.

---

## 7. Proceso de integración y certificación (lo que pide PagoPlux)

1. **Integración en sandbox** con la documentación y usuarios de prueba.
2. **Enviar requisitos**: el checklist completado (pestaña *Establecimiento*) + **enlace** (o APK) de la aplicación + **credenciales de un usuario temporal** si hace falta para probar.
3. **Pruebas y certificación** por Soporte de PagoPlux → certificado previo a producción.
4. **Configurar producción** y reenviar enlace/credenciales: pruebas finales por **Operaciones**.
5. **Habilitación** del establecimiento.

Además piden **confirmar la modalidad**: pagos únicos · recurrentes · ambas (define el alcance de la certificación) y devolver el **formulario de usuarios sandbox**.

**Formulario sandbox (`Formulario PagoPlux_V1_23_TEST.xlsx`):**
- Servicio requerido: viene marcado «Botón de pagos» y «Smart Links»; sin marcar: *Cobros internacionales*, *Cobros recurrentes*, *Permiso Api de Pago*, *Uso recurrente QR de pago*.
- Datos del comercio: razón social, **RUC**, tipo de industria, teléfono, correo de notificaciones, dirección matriz.
- Usuario administrador (incluye reverso de pagos): nombres, cédula, **correo** con el que entra al panel, teléfono con WhatsApp. «Todos los datos de usuarios deben ser únicos».

**Checklist web (16 requisitos)** y cómo lo cubriríamos:

| # | Requisito de PagoPlux | Con nuestra arquitectura |
|---|---|---|
| 1 | Librería jQuery | `next/script` con nonce (o copia propia 3.4.1: confirmar que PagoPlux lo acepta) |
| 2 | Variables de entorno / librería PagoPlux | Ajustes de plataforma `pagoplux.*` (entorno, correo del establecimiento, credencial) en el portal |
| 3-4 | Objeto `data` y su mapeo dinámico | Constructor **en el servidor** a partir del pedido local; el navegador solo lo recibe |
| 5 | Callback `onAuthorize` | Solo avisa al backend y muestra «procesando»; no concede nada |
| 6 | Certificado SSL activo | Ya hay HTTPS (Cloudflare); el sitio de pruebas que se les dé también debe tenerlo |
| 7 | Conecta al sandbox | Entorno configurable por portal |
| 8-9 | Pago OK con crédito y con débito | Prueba manual en sandbox |
| 10-11 | Flujo OTP (Diners) y 3DS (Visa) | Prueba manual; **posible choque con la CSP** (§9.3) |
| 12 | Rechazos (caducada, bloqueada, sin cupo) | Pantalla de error + pedido en `FAILED` |
| 13 | Conciliar con el panel (datos del comprador) | Cotejar `clientID`, nombre y monto contra «Clientes» del panel |
| 14 | Estado de respuesta | Mapeo de `state` y `status` |
| 15 | Página de agradecimiento / alerta | Pantalla de retorno propia |
| 16 | **Webhook** asíncrono | Endpoint nuevo (§10.3) |

**Casos adicionales** (a marcar SÍ/NO en la hoja del comercio): pasaporte como documento predeterminado · solicitar identificación (**sí, obligatorio**) · suscripciones/recurrentes · modal en inglés (`PayboxLanguage` solo documenta `es`) · cupones · promociones · preventas y descuentos por banco · propina · mostrar valor sin impuesto · otros. Los cupones de [[0102-cupones-de-invitacion-por-correo]] regalan días y no cambian el importe cobrado, así que «cupones de descuento» sería NO.

---

## 8. Lo que ya tenemos: cobros con PayPal hoy

Dos usos del procesador más uno de pago único, todos con **la cuenta de PayPal de la plataforma** (credenciales cifradas en `platform_setting`, [[0022-portal-superadmin-separado]]):

1. **Planes de la plataforma** (institución → plataforma): Gratis, Básico $25, Pro $59, Campus $169, mensual y anual ([[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]]). Subida con crédito, bajada al fin del periodo, una sola suscripción viva ([[0063-ciclo-de-vida-paypal-un-solo-plan-vivo-y-bajas-confirmadas]]).
2. **Membresías** (miembro → institución, cobradas por la plataforma): un *billing plan* por (institución, precio) creado perezosamente; el dinero entra en el **libro mayor** de la institución y ella lo retira por **PayPal o banco** con aprobación manual ([[0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]], [[0068-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]]).
3. **Paquetes** de pago único (IA, reuniones) con PayPal **Orders**.

Alrededor hay mucho comportamiento ganado con dinero real: bajas con la intención primero y sucesora ([[0107-baja-con-intencion-primero-y-sucesora]]), cobros tardíos reembolsados solos, venta neta con tarifa y comisión fijadas al vender ([[0104-venta-neta-comision-al-vender-y-credito-de-subida]]), repaso cada 6 h, relleno de ventas perdidas ([[0121-relleno-de-ventas-perdidas-de-paypal-en-el-repaso]]) y de reembolsos perdidos ([[0122-repaso-de-reembolsos-perdidos-de-membresias]]).

### 8.1 Dónde vive PayPal en el código (superficie a tocar)

| Capa | Dónde | Qué depende de PayPal |
|---|---|---|
| API pública de `billing` | `billing/PayPalGateway`, `PayPalSubscriptionHandler`, `PayPalStatus`, `MembershipPayments`, `SaleCharges` | Nombres y semántica de PayPal (`approveUrl`, `ACTIVE/SUSPENDED`, `sale id`, `custom_id`, `next_billing_time`) |
| Cliente y ajustes | `billing/internal/paypal/*` (`PayPalClient`, `PayPalConfigProvider`), `settings/SettingKeys` (`paypal.*`), portal `/platform/console/settings/paypal` | Credenciales, modo sandbox/live, producto y webhook ids |
| Planes de plataforma | `billing/internal/SubscriptionService` (≈940 líneas), `BillingReconciler`, `PlanCatalogService`, `BillingPlanStore` | Checkout, retorno, conciliación, cancelación |
| Paquetes | `billing/internal/PackService` | PayPal Orders v2 (aprobar, capturar) |
| Webhook | `billing/internal/web/PayPalWebhookController` (`/api/webhooks/paypal`), `PayPalWebhookService`, `PayPalEventStore` | Firma verificada contra PayPal, idempotencia por id de evento |
| Recuperación | `SaleRecoveryImpl`, `LostRefundRecovery`, `LateChargeRefunds` | Leen transacciones y ventas de PayPal por API |
| Membresías | `membership/internal/MembershipJoinService`, `MemberSubscriptionService`, `MembershipPayPalHandler`, `MembershipOfferService`, `MemberCancellationService` | Alta pública, sucesora, plan por precio |
| Seguridad | `auth/internal/SecurityConfig` (`permitAll` del webhook), `RateLimitFilter`/`RateLimitProperties` (topes de checkout, alta pública y webhook) | Rutas y topes nombrados por PayPal |
| Base de datos | V27 (`billing_plan.paypal_plan_*_id`, `tenant_subscription.paypal_subscription_id`, `billing_payment.paypal_sale_id`, `paypal_event`), V30 (`membership_offer.paypal_plan_*`, `member_subscription.paypal_*`), V42 (`tenant_pack_order.paypal_order_id`), `source IN ('PAYPAL',…)` | Columnas y `CHECK` con el nombre del proveedor |
| Frontend | `lib/billing/api.ts` (`approveUrl`), `billing-view`, `plan-grid`, `profile/membership/my-membership` (`goToPayPal`), `/unirse` y `/unirse/retorno`, `admin/membership/offer-form`, `admin/income`, vistas de cobros del portal, ≈77 líneas con «paypal» en `messages/es.json` | Todo el flujo es «redirigir a una URL de aprobación y volver» |
| Pruebas | `FakePayPal`, `PayPalTestSettings`, `RecordingPayPalHandler` y decenas de clases en `billing`, `membership`, `withdrawal` | Doble de prueba del proveedor |

La spec «dinero correcto» (`docs/superpowers/specs/2026-11-09-cobros-dinero-correcto-diseno.md`, §3) dejó **fuera de alcance** «segunda pasarela de pago o abstracción de proveedor». Este trabajo es justo eso, así que ese punto pasa a estar dentro.

---

## 9. Cómo encaja con lo que ya tenemos

### 9.1 Diferencias de fondo PayPal ↔ PagoPlux

| Tema | PayPal (hoy) | PagoPlux (según lo recibido) | Consecuencia |
|---|---|---|---|
| Inicio del cobro | Servidor crea suscripción/orden por API y recibe `approveUrl` | El navegador inicializa el Paybox con un objeto `data`; no hay objeto remoto previo | Hay que crear **nuestro propio pedido local** (`PENDING`) antes de pintar el botón |
| Vuelta | Redirección a `/unirse/retorno` + `afterReturn` | Callback JS `onAuthorize`, sin redirección | Pantalla de retorno propia, pero **nada de conceder por el callback** |
| Fuente de verdad | `GET` de la suscripción + webhook **firmado** (verificado contra PayPal) | Webhook con **Basic Auth** y sin firma; API de consulta **sin documentar** | Seguridad más débil: compensar con montos, ids únicos, límite de tasa y (si existe) consulta a la API |
| Correlación | `custom_id` y id de suscripción en cada evento | **Nada** del comercio en el webhook | El navegador debe «reclamar» el `id_transaccion` para su pedido; riesgo si hay dos pedidos con misma cédula y monto |
| Recurrentes | Plan por (institución, precio) **creado por API** | Plan creado **en el panel**; el monto de plan es igual para todas las suscripciones salvo el primer pago | Las membresías a precio libre (0–$1.000 por institución) **no caben** sin API de planes o sin importe por suscripción |
| Periodos | Mensual y anual | «Diario o mensual» | El **anual** necesita confirmación |
| Reembolso | API, total o parcial, cualquier día | Reverso del panel, **mismo día hasta las 17:30**, con código por correo | Cobros tardíos ([[0107-baja-con-intencion-primero-y-sucesora]]) y reembolsos de la institución **dejan de ser automáticos** |
| Baja de suscripción | `cancelSubscription` por API, con reintento | Panel («Cancelar suscripción»); API sin documentar | Idem |
| Cobro fallido | `PAST_DUE`, gracia de 7 días, reintentos de PayPal | Solo se sabe de «número y frecuencia de reintentos» en cobros masivos | Sin documentar |
| Tarifa del procesador | Viene en el evento | No viene | Estimar con tarifa del contrato; hoy `billing.processor_fee_bp` = 540 + 30 ¢ es de PayPal |
| Impuestos | Sin desglose | Base 0 / Base 12 | Decidir cómo se parten los precios |
| Datos del pagador | Los captura PayPal | **Los pedimos nosotros**: cédula/RUC, teléfono, dirección | Pantalla y almacenamiento de datos personales nuevos (cédula ya existe para certificados) |
| Idioma | PayPal localiza | Solo `es` documentado | Modal en español aunque la UI esté en inglés |
| Reintentos del aviso | PayPal reintenta días; hay relleno por API | No documentado | Repaso propio **imprescindible** si hay API de consulta; si no, bandeja de revisión manual |

### 9.2 Qué desaparece o se degrada si PagoPlux es el principal

- **Cobros tardíos reembolsados solos** y **reembolso del último pago por la institución** ([[0107-baja-con-intencion-primero-y-sucesora]]): dependen de un reembolso por API. Con PagoPlux serían tareas manuales del superadmin (con la ventana de 17:30 en contra) hasta que PagoPlux diga otra cosa. Habría que mantener el asiento `REFUND` del libro mayor igual, pero con origen manual.
- **Relleno de ventas y reembolsos perdidos** ([[0121-relleno-de-ventas-perdidas-de-paypal-en-el-repaso]], [[0122-repaso-de-reembolsos-perdidos-de-membresias]]): requieren una API de consulta; si no existe, un webhook perdido es un pago sin acceso.
- **Subida con crédito**: el modelo «PayPal empieza a cobrar al terminar esos días» no tiene equivalente documentado (sí el «pago inicial variable»).

### 9.3 Frontend: la CSP estricta choca con un script de terceros

`frontend/src/proxy.ts` + `lib/security/csp.ts` fijan por respuesta: `script-src 'self' 'nonce-…' 'strict-dynamic'`, `style-src 'self' 'nonce-…'`, `connect-src`/`frame-src`/`img-src` con orígenes explícitos, `form-action 'self'` y `frame-ancestors 'none'`. El Paybox necesita, como mínimo:
- cargar **dos scripts externos** (con nonce y `strict-dynamic` los scripts que cargue nuestro script autorizado pasan; el `<script src>` inicial debe llevar el nonce);
- su **iframe/popup** (`frame-src`), sus llamadas XHR (`connect-src`), la imagen del botón (`img-src`) y posibles estilos inyectados;
- el flujo **3DS/OTP**, que puede redirigir o postear a dominios del banco (`form-action`).

No sabemos qué orígenes usa. Hay que **descubrirlos en el sandbox** y abrir la CSP **solo en la ruta de pago** (el proxy ya hace ajustes por ruta: `/meet/*`, `/design`, `/admin/certificates`).

### 9.4 Multitenencia

Los pagos ocurren en el host de cada institución (`<inst>.aulasvirtuales.cloud` o dominio propio, [[0014-resolucion-host-dominios]]). El webhook, en cambio, es **uno solo** (host de la app pública, fuera de la resolución de tenant, como el de PayPal). Hay que preguntar si PagoPlux **valida el origen/Referer** del botón o exige registrar dominios.

---

## 10. Qué hace falta para integrar

### 10.1 Trámites y negocio (no son código)

- [ ] **Confirmar a PagoPlux la modalidad**: lo que la plataforma vende son planes recurrentes, membresías recurrentes y paquetes de pago único ⇒ **«Ambas»**.
- [ ] **Devolver el formulario sandbox** completo; marcar además *Cobros recurrentes* y *Permiso Api de Pago* (y decidir *Cobros internacionales*).
- [ ] **Decidir quién es «el establecimiento»**: hoy el dinero de todas las instituciones lo recibe la plataforma y luego lo paga con retiros ([[0068-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]] ya avisa de «riesgo legal por custodia de fondos de terceros»). Un único RUC como establecimiento mantiene el modelo, pero PagoPlux (y el SRI) pueden tener opinión sobre agregadores/facilitadores. **Revisión legal y tributaria fuera del código.**
- [ ] **Tarifas y liquidación**: comisión por tipo de tarjeta/medio, IVA sobre la comisión, plazo y cuenta de depósito. Alimentan `billing.processor_fee_bp/fixed_cents` y `billing.hold_days`.
- [ ] **IVA y facturación**: ¿los precios de los planes incluyen IVA?, ¿cómo se parten `Base0`/`Base12`?, ¿quién emite la factura electrónica?
- [ ] Redactar los **términos y condiciones del establecimiento** y la **URL de anulación de suscripción** (obligatorios para recurrentes).
- [ ] Completar el **checklist del establecimiento** y preparar un **entorno de pruebas accesible por HTTPS** con un usuario temporal.

### 10.2 Respuestas que hay que pedirle a PagoPlux

**Bloqueantes de diseño (P0):**
1. **Documentación de la API REST** (permiso «Manejo de API’s»): base URL sandbox/producción, autenticación, **consulta de una transacción por `id_transaccion`**, creación/modificación/baja de planes y suscripciones, reversos, registro de tarjeta.
2. **¿El webhook puede llevar una referencia nuestra?** (eco de un campo libre, de `PayboxDescription`, del correo del pagador, del plan o del id de suscripción).
3. **Webhook:** cabecera exacta (`Authorization` o `Authentication`), reintentos, código HTTP esperado y tiempo máximo, IP de origen, **catálogo de eventos y de valores de `state`** (pago, recurrente cobrado, recurrente fallido, reverso, anulación, efectivo pagado, transferencia).
4. **Recurrentes:** ¿planes por API?, ¿frecuencias disponibles (anual)?, ¿**importe distinto por suscripción** más allá del primer pago?, ¿qué pasa si un cobro falla (reintentos, estado, aviso)?, ¿cómo se cancela, se pausa y se conoce el próximo cobro?
5. **Reembolsos**: ¿hay algo fuera del reverso del mismo día antes de las 17:30?, ¿parciales?, ¿por API?, ¿contracargos y cómo se notifican?
6. **Un solo establecimiento que cobra por cuenta de varias instituciones**: ¿es aceptable contractualmente?, ¿hay subcomercios o varios MID bajo un RUC?

**Importantes (P1):**
7. **Dominios y CSP**: ¿hay que registrar dominios?, ¿se valida el origen?, lista de orígenes del Paybox (script, iframe, XHR, imágenes, estilos, 3DS/OTP).
8. **jQuery**: ¿se acepta una copia propia 3.4.1 o una versión posterior?, ¿es compatible con React 19 (el DOM del `#modalPaybox` se vuelve a pintar)?
9. **Medios**: efectivo (Facilito), BIMO y transferencia: ¿se activan por defecto o por asesor?, ¿cómo notifican el pago?, ¿caducidad del código?
10. **Cobros internacionales**: ¿tarjetas extranjeras con el mismo botón?
11. **Límites**: mínimo y máximo por transacción, topes por tarjeta, duración del popup.
12. **Producción**: ¿cambia `PayboxRemail`?, ¿credenciales distintas?, ¿el sandbox simula recurrentes y reversos?
13. **Certificación**: flujos a demostrar con recurrentes, plazos y si un cambio mayor obliga a volver a certificar.

### 10.3 Trabajo de código (a especificar cuando haya respuestas)

**Backend (`billing`, `membership`, `settings`, `auth`)**
- **Capa de procesador** mínima y neutral donde el dominio la necesita: columna `provider` en pagos y suscripciones, nombres sin «paypal» en lo que sea común (`billing_payment.paypal_sale_id` ⇒ referencia externa), `CHECK` ampliados. Migración **breaking o en dos pasos** (expand/contract), porque V43 ya mostró lo que cuesta romper la unicidad de asientos.
- **Pedido local** (`payment_intent`): importe desglosado (base 0 / base 12), descripción saneada (sin `&` ni `=`), datos del pagador, estado `PENDING → PAID/FAILED/EXPIRED`, referencia reclamada por el navegador, **único** por `id_transaccion`.
- **Endpoint de confirmación** (navegador) que solo «reclama» el `id_transaccion` para su pedido; y **receptor del webhook** nuevo (`/api/webhooks/pagoplux`): `permitAll`, Basic Auth con comparación en tiempo constante (aceptando ambas cabeceras), cuerpo acotado, idempotente por `id_transaccion`, tope por IP **contando solo fallos** (lección de [[aprendizajes]] 2026-11-16), sin registrar el cuerpo. Si llega **antes** del reclamo, se aparca y se resuelve al reclamar.
- **Validaciones al liquidar**: monto del webhook = monto del pedido, `clientID` = identificación declarada, `state` válido, `id_transaccion` sin reclamar por otro pedido. Cualquier desajuste ⇒ revisión manual, **no** acceso.
- **Reutilizar** el libro mayor, las comisiones, la matrícula por membresía y las bajas; el procesador solo cambia **cómo entra el dinero y cómo se devuelve**.
- **Ajustes de plataforma** `pagoplux.*` cifrados con `SecretBox` ([[0069-secretbox-cifrado-de-datos-de-otros-modulos]]): entorno, correo del establecimiento, Id Cliente y Clave Secreta del webhook; pantalla en el portal como la de PayPal, con prueba de conexión si hay API.
- **Repaso/bandeja**: si hay API de consulta, repaso como [[0121-relleno-de-ventas-perdidas-de-paypal-en-el-repaso]]; si no, bandeja de «pedidos sin confirmar» en el portal.
- **Reembolsos manuales** con asiento `REFUND`/`ADJUSTMENT` y su nota, hasta que haya mejor camino.

**Frontend**
- Componente `PagoPluxButton` (carga de scripts con nonce, `Data.init/reload`, limpieza al desmontar, estados cargando/éxito/error) y un **selector de medio de pago** (PagoPlux principal, PayPal alternativa).
- Formulario de **datos de facturación** del pagador (cédula/RUC, teléfono, dirección), con validación de cédula ecuatoriana, reutilizando la cédula ya guardada.
- Pantallas de **retorno** sin redirección, estados «procesando / pendiente de confirmación / pagado / fallido».
- **CSP por ruta** solo en las pantallas de pago; textos i18n (es/en) con la advertencia de que el modal es solo en español.
- Cambios en `billing-view`, `plan-grid`, `my-membership`, `/unirse`, oferta de membresía, ingresos y vistas de cobros del portal para mostrar el proveedor.

**Seguridad e infraestructura**
- Webhook por HTTPS en el host público de `app`, sin pasar por la resolución de tenant; lista de IP si PagoPlux la da; secretos solo en el portal (cifrados).
- Datos personales nuevos (cédula, teléfono, dirección): minimización, política de privacidad (página de privacidad de plataforma), cifrado o no según la sensibilidad, y respaldo (las tablas de dinero ya quedan fuera del respaldo de la institución).
- Cola de revisión manual y alarmas para pagos sin correlación.

**Pruebas**
- `FakePagoPlux` (webhook y, si existe, API), pruebas de idempotencia, de carrera webhook/reclamo, de monto distinto, de `clientID` distinto, de Basic Auth, de saneo de parámetros.
- Matriz manual en sandbox con las 25 tarjetas (éxito, sin cupo, expirada, bloqueada, par/impar) y los flujos OTP y 3DS; comparación con el panel.
- E2E del botón (con el script real o un doble local) bajo la CSP real.

---

## 11. Riesgos

> [!warning] Los que más pesan
> 1. **Correlación pedido ↔ pago.** Sin referencia en el webhook, la seguridad depende de que el navegador reclame bien el `id_transaccion`. Con recurrentes, cada cobro llega solo con cédula y monto: **ambiguo** si una persona tiene dos membresías al mismo precio.
> 2. **Recurrentes con precio libre por institución.** Los planes se crean a mano en el panel. Sin API de planes (o importe por suscripción) hay que volver a **cobros únicos con renovación manual**, que [[0061-paypal-subscriptions-y-webhook]] descartó por abandono.
> 3. **Devoluciones.** Un reverso solo hasta las 17:30 del mismo día rompe la promesa de reembolsar cobros tardíos y de que la institución reembolse el último pago.
> 4. **Custodia de fondos de terceros** con un único establecimiento (legal/tributario).
> 5. **CSP.** Un script y un iframe de terceros en una app con CSP estricta pueden obligar a relajarla; hay que acotarlo a la ruta de pago.
> 6. **Webhook sin firma.** Un secreto filtrado permite falsear pagos si no se valida contra la API; mitigación: montos, ids, tasas y revisión.
> 7. **Dependencia de jQuery 3.4.1** (antigua) en el navegador del pagador.
> 8. **Alcance PCI** si alguien eligiera la «API de pago» en vez del botón.

---

## 12. Opciones de arquitectura (para decidir cuando haya respuestas)

| Opción | Qué es | A favor | En contra |
|---|---|---|---|
| **A. Abstraer el proveedor primero** | Extraer un puerto `PaymentProcessor` de `billing` y reescribir PayPal sobre él | Diseño limpio a largo plazo | Toca ≈40 clases con lógica de dinero ya probada y 4 ADR de ciclo de vida; riesgo alto sin necesidad inmediata |
| **B. Módulo PagoPlux en paralelo (recomendada)** | Paquete nuevo con su pedido, webhook y componente; PayPal **no se toca**; solo se añade `provider` donde el dominio lo necesita (pagos, suscripciones, libro mayor) y se extrae lo común **al segundo uso** | Riesgo acotado, entrega por fases, PayPal intacto | Duplicación temporal; cuidado con las migraciones de columnas |
| **C. Solo pago único primero** | Fase 1: paquetes, planes y membresías como **periodos prepago** por Paybox; fase 2: recurrentes cuando haya API | Se puede certificar y salir sin la API; el webhook y la correlación se prueban primero | Renovación manual (churn) hasta la fase 2; la certificación de recurrentes sería aparte |

**Recomendación provisional: B con la entrega de C**, y pedir ya a PagoPlux la API para no quedarse en la fase 1. Se convierte en ADR cuando haya respuestas de §10.2 (P0).

---

## 13. Lo que no se verificó

- Nada se probó contra el sandbox (no hay usuarios ni credenciales todavía).
- Los PDF se leyeron como imágenes y como texto extraído; las capturas del panel y la cabecera exacta del webhook (`Authorization` frente a `Authentication`) quedan por confirmar.
- No se vio el vídeo de Flutter ni las secciones Android/iOS de la guía móvil (no aplican hoy).
- «Frecuencia diaria o mensual» y «sin anual» salen del manual de usuario v1.7 (jun 2025); la guía web 1.2 es de feb 2026 y pudo cambiar cosas.
- La tasa de IVA aplicable y el tratamiento tributario son preguntas para contabilidad.

## Relacionado

[[0125-pagoplux-procesador-principal-junto-a-paypal]] · [[0009-integracion-pagoplux]] · [[estado-actual]] · [[aprendizajes]] · [[backlog]] · [[0061-paypal-subscriptions-y-webhook]] · [[0063-ciclo-de-vida-paypal-un-solo-plan-vivo-y-bajas-confirmadas]] · [[0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]] · [[0068-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]] · [[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]] · [[0102-cupones-de-invitacion-por-correo]] · [[0104-venta-neta-comision-al-vender-y-credito-de-subida]] · [[0107-baja-con-intencion-primero-y-sucesora]] · [[0121-relleno-de-ventas-perdidas-de-paypal-en-el-repaso]] · [[0122-repaso-de-reembolsos-perdidos-de-membresias]]
