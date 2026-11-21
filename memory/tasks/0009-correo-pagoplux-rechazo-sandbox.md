---
tipo: tarea
estado: pendiente
fecha: 2026-11-21
tags: [tarea, cobros, pagoplux, sandbox, certificacion, soporte, ecuador]
---

# Correo a PagoPlux: tarjetas de «Éxito» rechazadas en el sandbox (versión técnica)

Parte de [[0009-integracion-pagoplux]] (tarea 17, certificación) y de [[estado-actual]]. **Borrador, NO enviado.** Segunda versión (2026-11-21, a pedido del usuario: «dame nuevamente el correo y adjunta evidencia de que se envia en el request y que se recibe»): incluye lo que enviamos, lo que PagoPlux registró y lo que observamos. Pendiente: que el usuario lo revise, ponga su correo y teléfono y adjunte las capturas (detalle de las transacciones del panel y mensaje de error).

> [!example] Para revisar antes de enviar
> **Asunto:** Sandbox — pagos con tarjetas de «Éxito» pasan el 3DS y el Paybox responde «Transacción no permitida» (establecimiento 1221 · KIWIKODERS S.A.S.)
>
> Estimados:
>
> Somos **KIWIKODERS S.A.S.** (RUC 1793212218001, id de establecimiento **1221**, sandbox). Integramos el Paybox según la *Guía de implementación de Botón de pagos - React 1.2* (febrero de 2026). Las tarjetas que la guía lista como «Éxito - Pago exitoso» completan el desafío 3DS pero terminan con *«Error: Transacción no permitida. El emisor de la tarjeta ha rechazado la transacción, por favor, revise los datos de la tarjeta, si el problema persiste contáctese con el banco para determinar el porque del rechazo.»* Les detallamos qué enviamos, qué se registra de su lado y qué vemos, para que puedan ubicar el rechazo.
>
> ## 1. Qué enviamos
>
> **a) Objeto de datos que pasamos a `Data.init`.** Las claves son las de la guía; los datos del pagador van con valores ficticios (los reales están en sus registros). Hemos probado dos configuraciones de impuesto:
>
> ```js
> { PayboxRemail: "<correo del establecimiento registrado en PagoPlux>",
>   PayboxSendmail: "<correo del pagador>",
>   PayboxRename: "KIWIKODERS",
>   PayboxSendname: "<nombre del pagador>",
>   PayboxBase0:  "6.00",   // pruebas 07:36 y 07:47 → en las de Base 12: "0.00"
>   PayboxBase12: "0.00",   // pruebas 07:36 y 07:47 → en las de Base 12: "6.00" (IVA incluido)
>   PayboxDescription: "Aulas Virtuales · Paquete de reuniones",
>   PayboxProduction: false,
>   PayboxEnvironment: "sandbox",
>   PayboxLanguage: "es",
>   PayboxPagoPlux: true,
>   PayboxDirection: "<dirección>",
>   PayBoxClientPhone: "<teléfono>",
>   PayBoxClientIdentification: "<cédula ecuatoriana válida>",
>   PayboxRecurrent: false }
> ```
>
> **b) Scripts.** `https://code.jquery.com/jquery-3.4.1.min.js` y `https://sandbox-paybox.pagoplux.com/paybox/index_angular.js` (200). La página abre el iframe `https://sandbox-paybox.pagoplux.com/paybox.html`.
>
> **c) Llamadas que el Paybox hace desde nuestra página** (medidas en el navegador, sin bloqueos de CSP):
>
> | Petición | Resultado | Tiempo |
> |---|---|---|
> | `POST https://apipre.pagoplux.com/secv1/session/token` | 200 | 5,3 s |
> | `GET https://apipre.pagoplux.com/estv1/establishment/getEstablishmentByEmailPayboxResource` | 200 | 1,1 s |
>
> Las llamadas que hace el iframe (Kount, 3DS, autorización) pertenecen a su origen y no las vemos desde nuestra página; si nos indican qué respuesta devuelven, podemos contrastarla.
>
> **d) Datos de la prueba.** Titular `John doe`, vencimiento 04/29, CVV 123 (tipo de documento CC, cédula ecuatoriana válida del representante legal, forma de pago «Corriente»), pago único de 6,00 USD.
>
> ## 2. Qué se registra de su lado (panel, «Historial de Transacciones»)
>
> | Fecha (GMT-5) | Tarjeta (enmascarada) | Impuesto enviado | Id de transacción | Estado en el panel |
> |---|---|---|---|---|
> | 2026-11-21 07:36 | Visa 4540 63XX XXXX 8783 | Base 0 | (ver panel) | Pendiente |
> | 2026-11-21 07:47 | Mastercard 5230 42XX XXXX 2129 | Base 0 | f5a99693-15af-4b4b-93da-86a28817c5f7 | Pendiente |
> | 2026-11-21 08:02 | Visa 4540 63XX XXXX 8783 | Base 12 | (ver panel) | Pendiente |
> | 2026-11-21 08:06 | Visa 4540 63XX XXXX 8783 | Base 12 | f3c1c8db-1faa-4acf-bf51-439d973d73d4 | Pendiente |
>
> (Los registros del 2026-11-20 a las 10:26 y 10:31 son intentos nuestros interrumpidos por un bloqueo de CSP de nuestra propia página; pueden ignorarlos.)
>
> El detalle confirma que **sí reciben nuestros datos**: descripción «Aulas Virtuales · Paquete de reuniones», cliente, identificación, teléfono y correo, banco emisor «Banco Guayaquil», tipo «Crédito», **Kount: Sí, ClearSale: No, Validación OTP de Diners: No, Validación 3D Secure: Sí**, sin cuotas ni diferido. Con **Base 0** muestran «Tarifa no grava IMP» 6.00 y «Tarifa grava IMP» 0.00. Con **Base 12** (id f3c1c8db…) muestran «Tarifa no grava IMP» 0.00, «Tarifa grava IMP» 5.22, «Impuesto» 0.78 y Total 6.00 (desglose al 15 %). **Ninguna de las seis queda en Aprobada ni en Rechazada: todas siguen en «Pendiente».**
>
> ## 3. Qué observamos
>
> 1. «Completar Pago» deja el modal procesando entre 35 y 90 segundos y aparece el desafío 3DS de Cardinal (banco de prueba «AnyBank», «Purchase Authentication», código de prueba `1234` indicado en la propia página).
> 2. Se envía el código y el Paybox vuelve a un formulario vacío con el mensaje de rechazo de arriba. No se ejecuta `onAuthorize` con `status === "succeeded"` y no llega ningún aviso al webhook registrado (Pago Tarjeta) para estas transacciones.
> 3. El comportamiento es **el mismo con Visa y con Mastercard** y **con Base 0 y con Base 12**; la transacción llega a 3DS y a Kount, por lo que el rechazo parece producirse **después del 3DS, en la autorización**. El texto «Transacción no permitida» se parece a un código de respuesta del tipo «transacción no permitida al titular o al terminal» (ISO 8583 57) o a la respuesta 800.100.170 del gateway; es una hipótesis nuestra, no una certeza.
> 4. El desafío 3DS de prueba muestra otro nombre y la tarjeta `************2503` en lugar de la usada (…8783 / …2129). Entendemos que son datos fijos del ACS de prueba; ¿es así, o podría esa diferencia influir en la autorización posterior?
>
> ## 4. Qué les pedimos
>
> 1. Con los ids de transacción de la tabla, ¿cuál es el **código de respuesta exacto del adquirente o del gateway** y por qué las transacciones quedan en «Pendiente»?
> 2. La guía indica que `PayboxRemail` «se valida … para identificar los datos MID y TID asignados». ¿Tiene el establecimiento 1221 **MID, TID, adquirente y categoría de comercio** habilitados en el sandbox para Visa y Mastercard, con 3D Secure y Kount activos y **pagos únicos en base 0 y en base 12**?
> 3. ¿El simulador decide el resultado solo por el número de tarjeta o también por el importe, la identificación, el titular, la hora o el día par o impar (la guía tiene una fila «Día par OK / impar error»; hoy es día 21)?
> 4. Los scripts del Paybox leen parámetros que la guía no documenta (`PayboxTypeIdentification`, `PayboxAmountIva`, `PayboxControlTransacciones`, `PayboxValidacionExternaPayment`, `PayboxEstablecimiento` y `PayboxPuntoEmision`). ¿Hace falta enviar alguno para este establecimiento? ¿Hay una guía posterior a la 1.2?
> 5. ¿Qué prueba mínima (tarjeta, importe y datos) recomiendan para obtener un pago aprobado? Con eso completaremos la matriz de pruebas y el checklist de certificación.
>
> **Adjuntos:** capturas del detalle de las transacciones de las 07:47 y 08:06 en su panel y del mensaje de error del Paybox. Si lo prefieren, podemos enviar un archivo HAR de una prueba.
>
> Quedamos atentos.
>
> Saludos cordiales,
> Juan Pablo Paredes Muñoz — KIWIKODERS S.A.S.
> [correo y teléfono de contacto]

## Notas para quien lo envíe
- No incluir la cédula, el correo ni el teléfono reales en el cuerpo; en las capturas del panel salen la cédula y el teléfono: difuminarlos o recortarlos si no hace falta que los vean.
- Faltan los ids de las transacciones de las 07:36 y las 08:02; se leen en el detalle del panel (clic en la fila) y se pegan en la tabla.
- El desglose «5,22 + 0,78» sale del propio panel de PagoPlux, no de nosotros (nosotros enviamos `PayboxBase12: "6.00"`).
- El borrador general de preguntas de integración sigue **sin enviarse** en [[0009-integracion-pagoplux]].
- Evidencia reunida el 2026-11-21 con Claude in Chrome en el Chrome del usuario: tiempos con `performance.getEntriesByType('resource')` de la página de pago, lectura del detalle de las transacciones del panel y de los scripts públicos del Paybox. No se capturó la respuesta de la autorización: ocurre dentro del iframe de otro origen y solo la ve la pestaña Network del navegador.

- **Evidencia en documento:** `docs/integration/pagoplux/evidencia-rechazo-sandbox-2026-11-21.docx` (4 páginas: resumen, intentos, qué enviamos, qué hace el Paybox, qué registra PagoPlux, hipótesis descartadas, indicios del lado de PagoPlux, preguntas y dos capturas del panel recortadas sin datos personales). **Sin confirmar en git** (carpeta nueva `docs/integration/pagoplux/`). Se generó con `docx` (Node) desde un guion temporal; si cambia algo, se regenera.

## Relacionado
[[0009-integracion-pagoplux]] · [[estado-actual]] · [[pagoplux-estudio-de-integracion]]
