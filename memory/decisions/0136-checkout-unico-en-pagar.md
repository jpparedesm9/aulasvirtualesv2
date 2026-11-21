---
tipo: adr
estado: aceptada
fecha: 2026-11-21
tags: [decision, cobros, checkout, pagoplux, paypal, paybox, csp, paquetes, planes, membresia, frontend]
---

# ADR-0136: `/pagar` como checkout único de PayPal y PagoPlux

Spec `docs/superpowers/specs/2026-11-21-checkout-unico-y-perfiles-de-facturacion-diseno.md` (§4, §5.1, §5.2, §5.5, §5.6) y plan `docs/superpowers/plans/2026-11-21-checkout-unico-y-perfiles-de-facturacion.md`. Va con [[0137-perfiles-de-facturacion-guardados-con-consentimiento]] (los datos del pagador guardados). Sigue a [[0125-pagoplux-procesador-principal-junto-a-paypal]] y [[0131-pagoplux-cuarentena-y-pago-en-curso]] (pedido, Paybox, 409 `PAYMENT_IN_PROGRESS`); PayPal sigue como en [[0061-paypal-subscriptions-y-webhook]]. Rama `claude/checkout-unico-perfiles-facturacion` (sale de `origin/main` `ed384286`, `v2.16.3`), commits `ed384286..e84cc00b` (20). **Sin empujar, fusionar ni desplegar.** Migración V64 (la de los perfiles, ver el 0137); ninguna variable de entorno nueva; despliegue en `docs/deploy.md` §57.

## Contexto

Comprar un paquete o un plan pedía hasta cuatro clics y cinco campos antes de llegar a la pasarela, y repetía los cinco campos en cada compra. Los ocho problemas del flujo anterior (spec §2):

1. **Confirmación redundante:** el diálogo de «Comprar» en `/admin/billing` confirmaba un importe que el checkout volvía a mostrar, y la elección del medio iba escondida en los botones «confirmar» y «secundario» de un diálogo de alerta.
2. **Pantalla intermedia sin contenido** («Todo listo», botón «Pagar»): solo existía para pulsar `#pay`, el botón oculto que vigila el Paybox.
3. **`/pagar` no decía qué se compra** («Paquete de la institución»): ni nombre, ni unidades, ni precio; el importe aparecía por primera vez dentro de la ventana de PagoPlux.
4. **Los datos de facturación se pedían enteros cada vez** (decisión «no se guardan» de la spec de PagoPlux §4.2; la cambia el [[0137-perfiles-de-facturacion-guardados-con-consentimiento]]).
5. **Solo cédula y RUC de persona natural:** una institución con RUC de sociedad no podía facturar a su nombre.
6. **PayPal y PagoPlux en sitios distintos:** PayPal salía del diálogo, PagoPlux de `/pagar`; el texto de cambio de plan (crédito, primer cobro) solo existía en el diálogo.
7. **Tras cancelar en PayPal** se volvía a `/admin/billing?pack=cancel` y había que buscar el producto otra vez.
8. **Formulario largo:** cinco campos apilados a todo el ancho.

## Decisión

**`/pagar` es el único checkout de paquetes, planes y membresías, para los dos proveedores.**

- **«Comprar» y «Elegir plan» navegan directo** (`goToCheckout`, navegación completa) a `/pagar?purpose=…&ref=…&return=/admin/billing`, sin diálogo, también cuando solo PayPal está configurado. Los dos diálogos de compra de `billing-view.tsx` desaparecen (con 18 claves de mensajes sin uso); los de cancelar y mantener plan se quedan (no son compras). El botón queda ocupado mientras navega, así que un doble clic navega una vez.
- **Una sola pantalla:** resumen del producto (armado en el servidor de la página), selector de medio (tarjetas con logotipo, `RadioGroup`; con un solo medio, la tarjeta sin radios), datos de facturación (solo con PagoPlux) y **un botón contextual** («Pagar 7,00 US$ con PagoPlux» o «Continuar con PayPal»). Preselección: el último medio usado en este navegador (`localStorage`, solo la palabra) si está disponible; si no, el primero disponible, PagoPlux delante. Un medio no disponible sale deshabilitado con su motivo **legible** (fuera del elemento atenuado); si ninguno está disponible, resumen, motivo y «Volver», sin formulario ni botón.
- **PagoPlux en el mismo clic:** valida → guarda el perfil si se pidió → crea el pedido → `Data.init` → **clic programado en `#pay`** en el cuadro siguiente; se vigila `#modalPaybox` cada 100 ms, se repite el clic a los 300 ms si sigue vacío y, **a los 2 s sin ventana, el botón pasa a «Abrir la ventana de pago»** (respaldo manual, el comportamiento anterior). Mientras abre, el botón, el selector y los campos quedan ocupados (`opening`). Si la ventana se cierra sin pagar, la página queda igual y el mismo botón la reabre: **mismo pedido si el pagador no cambió**, `Data.reload` con uno nuevo si cambió.
- **PayPal** llama a los endpoints de siempre (`tenant/billing/checkout`, `…/packs/{code}/checkout`) y navega a la `approveUrl` (solo `https://`). Guarda propósito y referencia en `sessionStorage` (nunca datos personales) para que, tras cancelar, `/admin/billing` ofrezca **«Volver al checkout»**. El texto de cambio de plan (crédito y primer cobro) pasa al checkout.
- **`GET /api/tenant/billing/checkout/options?purpose=PLAN|PACK&ref=`** (`billing:manage`, solo lectura, sin gastar el tope por hora ni pedir datos del pagador) es la **fuente en el servidor** del producto (título, importe del catálogo, lo que incluye, `taxIncluded`) y de **los medios con su disponibilidad** (`methods: [{provider, available, reason, periodEnd}]`, solo los configurados). La disponibilidad **reutiliza las funciones que rechazan al pagar**, extraídas de `SubscriptionService` sin cambiar su conducta (`prepaidBlock`, `hasScheduledChange`, `prepaidPeriodAhead`): PagoPlux ⇒ `PAYPAL_ACTIVE` / `PAGOPLUX_OTHER_PLAN`; PayPal ⇒ `SCHEDULED_CHANGE` / `PAGOPLUX_PREPAID` con `periodEnd`. Los paquetes no tienen reglas. El resumen es informativo: **el importe lo sigue fijando el servidor** al crear el pedido o la orden, y las mismas reglas se vuelven a comprobar ahí.
- **Membresía:** `/pagar?purpose=MEMBERSHIP` usa la misma página, sin selector (el medio quedó fijado al unirse); el resumen sale de la oferta pública leída sin caché (`pagoPluxTaxIncluded` nuevo) y respeta `enabled`/`pagoPluxEnabled`.
- **Después del pago:** «Pago confirmado» con «Volver a Plan y pagos» y «Ver historial de pagos»; «El pedido caducó» con «Empezar de nuevo» en la misma página. Liquidación, webhooks y PayPal no cambian.

### Decisiones del controlador durante la ejecución (amplían o corrigen la spec)

- Un plan que no se vende responde lo que ya lanza `SubscriptionService.purchasable` (422 o 404), no siempre 404; el frontend trata todo 4xx de `checkout/options` como «no encontrado».
- Pagador extranjero: **sin tipo «Pasaporte»**. En `PLAN`/`PACK`, bajo el formulario, «¿No tienes cédula ni RUC? Paga con PayPal» solo si PayPal está disponible para ese producto (lo selecciona en el sitio); en el alta pública de membresía, «Vuelve y elige PayPal al unirte» con un enlace a `/unirse`; con sesión en membresía, sin pista.
- El botón de pago queda ocupado mientras se abre el Paybox (hasta 2 s). Se mantiene el segundo clic automático a los 300 ms.
- El crecimiento de `/admin/billing` (+0,47 KB gzip) se acepta.

## Alternativas descartadas

- **Checkout en un panel o diálogo sobre `/admin/billing`.** Se sentiría más inmediato, pero el Paybox exige una CSP relajada (scripts de PagoPlux, jQuery, marcos de 3DS de Cardinal) y **la CSP se fija por documento**: habría que relajarla en toda la aplicación o meter `/pagar` en un iframe (marcos de 3DS anidados, foco y lectores de pantalla). Deshace la decisión de seguridad que aisló el pago en una ruta propia (`v2.16.1` a `v2.16.3` relajaron solo `/pagar`).
- **Conservar el diálogo y solo acortar `/pagar`.** Menos cambio, pero conserva justo el paso que se quería quitar y deja PayPal sin resumen.
- **Calcular la disponibilidad de los medios en el frontend.** Sería una copia de las reglas que divergiría de las que rechazan al pagar.

## Consecuencias

- **Clics:** PagoPlux pasa de 4 a 2 hasta la pasarela (recompra sin teclear, con perfil guardado); PayPal se queda en 2 (3 si hay que cambiar de medio).
- **Orden de despliegue obligatorio: backend antes que frontend** (`docs/deploy.md` §57): un frontend nuevo contra un backend sin `checkout/options` manda cada «Comprar» a una página no encontrada.
- Los logotipos de `frontend/public/payments/` son **provisionales** (distintivos de texto neutros) y hay que cambiarlos por los oficiales; `payments/` se excluyó del `matcher` del proxy (sin eso daban 404).
- Últimas corridas completas: backend 5234 sin fallos (563 clases) tras la ola final; frontend sobre `e84cc00b` 485 archivos / 5687 pruebas en verde, tipos limpios, lint con el único error previo de `csp.test.ts`. El e2e `pagoplux-checkout.spec.ts` (Paybox falso, dos compras, reintento sin pedido nuevo, webhook) pasó 5 veces sobre el HEAD de la tarea 8, **antes de la ola final**; se adaptó al texto «Volver a Plan y pagos» en `e84cc00b` pero no se volvió a ejecutar (pendiente). La revisión final de la rama dio 17 hallazgos (0 críticos, 2 importantes), una ola los arregló y la re-revisión los dio 17/17 por resueltos. Pendientes: repetir el e2e y medir el bundle (cifras de la tarea 8).

## Límites conocidos

1. **La conducta real del Paybox no está probada:** que enganche `#pay` de forma síncrona en `Data.init`, que pinte en `#modalPaybox` (vacío hasta abrir y vaciado al cerrar) y que el segundo clic a los 300 ms no abra dos ventanas. El Paybox falso del e2e codifica ese contrato supuesto; se verifica en el sandbox **antes de activar PagoPlux en producción** (el sandbox rechaza hoy las transacciones).
2. **Sin probar en navegador:** el sandbox de PayPal (escenario 5 y la vuelta tras cancelar) y el checkout de membresía / perfiles `PERSONAL`.
3. El tope por hora de PayPal no tiene motivo en `checkout/options`: el clic aún puede dar 429 (la vista lo traduce).
4. Los motivos de los medios no disponibles salen como líneas tras el grupo de radios, no bajo su tarjeta.
5. Un 503 `MAINTENANCE` de `checkout/options` cae en la página de error y no en `/maintenance`.
6. Doble compra entre proveedores tras 409 y caducidad («Empezar de nuevo» ofrece PayPal del mismo producto): previa a la rama, para el dueño.

Relacionado: [[0137-perfiles-de-facturacion-guardados-con-consentimiento]] · [[0125-pagoplux-procesador-principal-junto-a-paypal]] · [[0131-pagoplux-cuarentena-y-pago-en-curso]] · [[0061-paypal-subscriptions-y-webhook]] · [[estado-actual]] · [[aprendizajes]]
