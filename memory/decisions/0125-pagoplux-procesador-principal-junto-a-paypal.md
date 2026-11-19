---
tipo: adr
estado: propuesta
fecha: 2026-11-18
tags: [decision, cobros, pagoplux, pasarela-local, paypal, ecuador, procesador]
---

# ADR-0125: PagoPlux como procesador de pagos principal, en paralelo a PayPal

Estudio de la documentación y de los requisitos: [[pagoplux-estudio-de-integracion]]. Trabajo pendiente: [[0009-integracion-pagoplux]].

## Contexto
- [[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]] (§8, punto 4) dejó la **pasarela local** como requisito previo del lanzamiento en Ecuador. La spec «dinero correcto» ([[0104-venta-neta-comision-al-vender-y-credito-de-subida]]) dejó **fuera de alcance** «segunda pasarela de pago o abstracción de proveedor».
- Hoy todo cobro pasa por PayPal: planes de la plataforma, membresías de miembros (dinero al libro mayor de la institución, retiro manual) y paquetes de pago único ([[0061-paypal-subscriptions-y-webhook]], [[0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]]).
- **2026-11-18, pedido del usuario:** integrar un nuevo procesador **paralelo a PayPal**, con **PagoPlux como principal**. PagoPlux envió su documentación (guías React y móvil, manual de desarrolladores y de usuario, checklists y formulario sandbox) y pidió confirmar la modalidad de pago.
- El estudio muestra que el modelo de PagoPlux (botón en la página, callback del navegador, webhook con Basic Auth sin firma ni referencia del comercio, planes recurrentes creados en su panel, reverso solo el mismo día hasta las 17:30) **no equivale** al de PayPal (suscripción creada por API, aprobación en página de PayPal, webhook firmado, reembolso por API).

## Decisión (propuesta; el detalle depende de las respuestas de PagoPlux)
1. **PagoPlux es el procesador principal** para cobros en Ecuador (USD). **PayPal se mantiene en paralelo** como alternativa/internacional y **no cambia de comportamiento**.
2. **Un solo establecimiento PagoPlux: el de la plataforma.** El libro mayor por institución, la venta neta, las comisiones y los retiros ([[0068-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]]) no cambian. La revisión legal/tributaria de custodia de fondos de terceros queda fuera del código.
3. **El navegador nunca concede acceso.** El callback `onAuthorize` solo sirve para informar al backend; un cobro se liquida únicamente por el **webhook** autenticado o por una consulta a la API de PagoPlux, validando monto, identificación del pagador e `id_transaccion` único.
4. **Pedido local antes de pintar el botón**: el servidor crea el pedido (importes desglosados en base 0 y base 12, descripción saneada) y entrega al navegador el objeto `data`; no se confía en importes del cliente.
5. **No se usa la «API de pago» con cifrado de tarjetas**: solo el Botón de pagos (alcance PCI mínimo).
6. **Arquitectura provisional: módulo PagoPlux en paralelo** con una columna `provider` solo donde el dominio la necesita (pagos, suscripciones, libro mayor) y extracción de lo común **al segundo uso**; no se reescribe PayPal sobre una abstracción nueva (ver «Alternativas»).
7. **Entrega por fases**: pagos únicos primero (paquetes y periodos prepago, certificables sin la API); recurrentes cuando PagoPlux entregue su API de planes y suscripciones.
8. **Modalidad a declarar a PagoPlux: «Ambas»** (únicos y recurrentes).

## Pendiente de decidir (bloquea pasar a «aceptada»)
Respuestas de PagoPlux (detalle en [[pagoplux-estudio-de-integracion]] §10.2):
- API REST: consulta por `id_transaccion`, planes/suscripciones/reversos.
- Referencia del comercio en el webhook; reintentos, cabecera exacta, IP, estados.
- Recurrentes con importe distinto por suscripción; frecuencia anual; cobros fallidos.
- Reembolsos después del corte de las 17:30, parciales y contracargos.
- Un establecimiento que cobra por varias instituciones.
- Dominios/CSP del Paybox, tarifas y plazo de liquidación, IVA y factura electrónica.

## Estado de implementación (2026-11-19)
El **Plan 1** (pagos únicos con periodo prepago: paquetes, planes y membresías; webhook, bandeja del portal, `/pagar` y CSP de pago) está **construido en la rama `claude/pagoplux-integration-3f6602`** (tareas 1–16, sin integrar ni desplegar; guía de despliegue en `docs/deploy.md` §54). Se hizo con un doble de prueba (`FakePagoPlux`) y un Paybox simulado: **la decisión sigue en «propuesta»** porque las preguntas P0 a PagoPlux no tienen respuesta y el contrato real (cabecera del webhook, valores de `state`, zona de `fecha`, orígenes de la CSP, IVA) no se ha contrastado con el sandbox (tarea 17). Lo construido asume lo más prudente y lo deja configurable o a la vista: solo `state = PAGADO` liquida, el aviso se acepta en `Authorization` y en `Authentication`, un solo establecimiento de la plataforma, tarifas sin valor por defecto, y todo lo ambiguo cae en la bandeja de revisión en vez de acreditarse. Pasa a «aceptada» al resolver los P0 y certificar. Ver [[aprendizajes]] (2026-11-19) y [[0009-integracion-pagoplux]].

**Decisiones de la revisión final (2026-11-19):** un checkout de PayPal sobre un plan PagoPlux prepago con periodo por delante se rechaza (409 `PAGOPLUX_PREPAID`, simétrico a la regla del prepago; el crédito de mejora desde PagoPlux queda para el Plan 2); los pedidos `CLAIMED`/`SETTLING` atascados se **muestran** en la bandeja pero no pasan solos a `REVIEW` (cerrar un `fulfill` a medias es riesgoso); los estados desconocidos del aviso se registran y no cambian de tratamiento hasta conocer el vocabulario real; no hay lista de instituciones permitidas para el sandbox: certificar en staging o con una institución dedicada (`docs/deploy.md` §54.2).

**Ola 1 de correcciones (2026-11-19):** el webhook guarda en cuarentena y responde 200 a un aviso autenticado pero ilegible (antes 401), la bandeja gana la lista «Avisos con otro estado», `/pagar` reanuda un pago en curso (409 `PAYMENT_IN_PROGRESS`) y todo dato libre del Paybox pasa por un solo saneador; el detalle, las alternativas y el coste si fallan están en [[0131-pagoplux-cuarentena-y-pago-en-curso]]. No cambia la decisión de fondo ni su estado «propuesta».

## Alternativas descartadas o no evaluadas
- **Abstraer el proveedor primero** (un puerto `PaymentProcessor` y reescribir PayPal): descartada por ahora; toca ≈40 clases de dinero con lógica ya probada y cuatro ADR de ciclo de vida ([[0063-ciclo-de-vida-paypal-un-solo-plan-vivo-y-bajas-confirmadas]], [[0107-baja-con-intencion-primero-y-sucesora]], [[0121-relleno-de-ventas-perdidas-de-paypal-en-el-repaso]], [[0122-repaso-de-reembolsos-perdidos-de-membresias]]). Se reconsidera cuando exista un segundo uso real del código común.
- **API de pago directa con cifrado de tarjetas:** descartada por alcance PCI.
- **Payphone, Kushki, PlacetoPay** (nombradas en la spec de precios): **no se compararon**; la elección de PagoPlux es del usuario.
- **Servir solo cobros únicos con renovación manual para siempre:** [[0061-paypal-subscriptions-y-webhook]] ya descartó ese modelo por abandono; solo es aceptable como fase 1.

## Consecuencias
- Los **reembolsos automáticos** (cobros tardíos, reembolso del último pago por la institución) y el **relleno de ventas/reembolsos perdidos** se degradan si PagoPlux no ofrece API: pasan a revisión manual con asientos `REFUND`/`ADJUSTMENT`.
- Hay que pedir al pagador **cédula/RUC, teléfono y dirección** (datos personales nuevos): privacidad y respaldo.
- La **CSP estricta** (`frontend/src/proxy.ts`) se abrirá solo en las rutas de pago, tras descubrir en el sandbox los orígenes del Paybox.
- El portal gana una pantalla de ajustes `pagoplux.*` (cifrados con `SecretBox`, [[0069-secretbox-cifrado-de-datos-de-otros-modulos]]) y una bandeja de pedidos sin confirmar.
- Certificación con PagoPlux (checklist de 16 requisitos, enlace de pruebas con usuario temporal) antes de producción.
- Se escribirá spec y plan cuando haya respuestas; esta decisión pasa a **aceptada** al resolver los puntos P0.

Relacionado: [[pagoplux-estudio-de-integracion]] · [[0009-integracion-pagoplux]] · [[0131-pagoplux-cuarentena-y-pago-en-curso]] · [[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]] · [[0104-venta-neta-comision-al-vender-y-credito-de-subida]] · [[0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]] · [[estado-actual]]
