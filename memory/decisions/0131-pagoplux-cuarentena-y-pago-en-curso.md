---
tipo: adr
estado: aceptada
fecha: 2026-11-19
tags: [decision, cobros, pagoplux, webhook, cuarentena, saneado, pago-en-curso, bandeja, seguridad, frontend]
---

# ADR-0131: PagoPlux, ola 1 de correcciones: cuarentena con 200, pago en curso con 409, lista de avisos y un solo saneador

Decisiones de la primera ola de correcciones de la revisión independiente de `main` ([[backlog]], «PagoPlux, revisión independiente de `main` tras el merge», hallazgos I1, I3, I5 e I6). Parte de [[0125-pagoplux-procesador-principal-junto-a-paypal]] (que sigue en «propuesta» hasta el sandbox) y de [[0009-integracion-pagoplux]]; el contrato del proveedor, su vocabulario y sus reintentos están en [[pagoplux-estudio-de-integracion]]. Rama `claude/pagoplux-ola1-correcciones` (sin fusionar ni desplegar), plan `docs/superpowers/plans/2026-11-19-pagoplux-ola1.md`, despliegue en `docs/deploy.md` §54 (V61) y diseño en `docs/superpowers/specs/2026-11-18-pagoplux-diseno.md` (§4.3, §4.4, §4.9, §5, §7, §8).

## Contexto

La revisión de solo lectura de `main` no encontró críticos (ninguna ruta acredita sin un aviso `PAGADO` autenticado), pero sí cuatro importantes que se podían cerrar **sin esperar al sandbox**:

- **I5:** un aviso autenticado pero ilegible daba 401, no se guardaba y gastaba el cupo de rechazos por IP: 60 avisos raros por minuto dejaban en 429 a los `PAGADO` legítimos.
- **I6:** un estado distinto de `PAGADO` (un reverso, «Aprobada») solo dejaba un `WARN`: ninguna persona lo veía.
- **I3:** recargar `/pagar` perdía el `intentId` (vivía en el estado de React) y el usuario podía pagar dos veces.
- **I1:** nombre, dirección, teléfono y correo del pagador viajaban al Paybox sin quitar `&`, `=` ni llaves; el estudio pedía sanearlos todos y solo se saneaba la descripción.

El usuario decidió el 2026-11-19 que **I2 (importe distinto), I4 (colisión de `id_transaccion` entre entornos), I7 (reembolso manual y fin del acceso), I8 (script del Paybox en el origen de la institución) y las preguntas a PagoPlux esperan al sandbox** (las llaves vienen en camino). Las cuatro decisiones de abajo las tomó el controlador del plan (R1 a R4) y no se reabren sin evidencia nueva del sandbox.

## Decisión

### R1 (I5): un aviso autenticado pero inaceptable va a cuarentena y se responde 200, no 401

- «Inaceptable» = cuerpo vacío o mayor de 16 KiB, no JSON, no un objeto, campo obligatorio ausente o de tipo erróneo, `id_transaccion` de más de 128 caracteres o `state` de más de 64. Se guarda una fila en `pagoplux_rejected_notice` (**V61**, aditiva) y se responde **200**.
- La fila guarda **solo** el motivo (código fijo), los **nombres** de los campos que fallan, `id_transaccion` y `state` saneados si se pudieron leer (`[A-Za-z0-9_ -]`, 128 y 32 caracteres), el importe en centavos si era un número válido y el tamaño del cuerpo. **Nunca el cuerpo ni valores libres**; los `CHECK` de la tabla lo impiden. El log lleva solo motivo, nombres de campo y id de la fila.
- **Ninguna ruta de cuarentena liquida, acredita ni cierra un pedido** (la prueba integrada crea un pedido `CLAIMED` con la misma transacción y comprueba que sigue igual y que no hay `billing_payment` ni `tenant_credit`).
- **Credencial ausente o errónea sigue siendo 401 y sigue contando** contra el cupo por IP; un fallo recuperable (base de datos, ajustes, pimienta, **o no poder guardar la cuarentena**) sigue siendo **500** para que PagoPlux reintente.
- **Por qué 200 y no 401:** un reintento de PagoPlux no arreglaría un cuerpo ilegible; el 401 perdía el aviso sin rastro y gastaba cupo; un 4xx que no cuente exigiría una excepción en `RateLimitFilter` y PagoPlux quizá tampoco reintente un 4xx. Con 200 el aviso queda visible y los buenos no se quedan en 429.
- **Coste si estamos equivocados:** si PagoPlux sí reintenta ante 4xx o 5xx y el fallo era **transitorio** (cuerpo truncado por la red, un cambio de formato corregido después), con el 200 dejamos de recibir ese reintento y el aviso queda solo en cuarentena, sin los datos para liquidarlo (por ejemplo, sin el HMAC de la identificación). Lo mitigan la lista de la bandeja (R2), el `WARN` y que el reclamo del navegador deja el pedido `CLAIMED`, visible en «Pedidos atascados». Revertirlo es un cambio de código en `WebhookService.rejected` (responder un no 200 a los motivos transitorios); la tabla V61 queda y no hay migración. **Se confirma en el sandbox** (política de reintentos de PagoPlux; [[0009-integracion-pagoplux]], Fase 4).
- **Contrapartida deliberada:** el 200 convierte «perdido» en «visible solo si la bandeja lo muestra»; por eso la cuarentena y su lista (R2) se entregan juntas.

### Enmienda a R1 (Ruling 6, revisión final de la ola): un `PAGADO` ilegible se guarda en cuarentena y se responde 500

- La revisión final (hallazgo I-1) vio que el 200 dejaba **sin vía de recuperación** el caso más grave: un aviso `PAGADO` legítimo con un campo mal formado (p. ej. un importe `"7,00"`) no se reintenta, y la entrega manual no deja la traza `billing_payment` ni el asiento del libro mayor.
- **Regla nueva:** si el aviso autenticado es inaceptable **y** su `state` legible es `PAGADO` (canónico, cualquier forma de mayúsculas o espacios), se guarda la fila de cuarentena **igual que antes** y se responde **500** para que PagoPlux reintente; si entretanto se corrige el analizador, el reintento se liquida solo. Todos los demás avisos ilegibles (otro estado, estado ilegible, cuerpo vacío, no JSON, no objeto o demasiado grande) **siguen con 200**. Si no se puede guardar la fila, sigue siendo 500.
- Cada reintento añade **otra fila** (no hay índice único: aceptado; la consulta de `docs/deploy.md` §54.5 agrupa por `id_transaccion`) y **ninguna liquidación**. Un 500 **no gasta el cupo por IP** (`RateLimitFilter` solo cuenta 4xx; probado con 70 seguidos).
- Un `id_transaccion` que llega como **número JSON** se guarda como **texto** en la fila de cuarentena (saneado y con tope), para que la bandeja lo muestre y se pueda cotejar con el panel; la liquidación **sigue sin aceptarlo** (hallazgo I-1 b).
- **Coste si estamos equivocados:** si PagoPlux reintenta **sin fin** un `PAGADO` que nunca se podrá leer, la cuarentena se llena de filas duplicadas y el log de `WARN`. Se confirma en el sandbox (política de reintentos ante 5xx, [[0009-integracion-pagoplux]] Fase 4); si fuera así, se acota (p. ej. 200 a partir de N filas del mismo `id_transaccion`) sin migración.
- **Alternativa descartada: «siempre 200»** (R1 tal cual): deja un pago real sin reintento ni rastro contable; solo la conciliación manual lo recupera. La acción de bandeja «Registrar aviso» sobre una fila `PAGADO` (I-1 c, con V62) sigue siendo necesaria antes de producción para el caso en que el reintento no llegue.

### R3 (I3): 409 `PAYMENT_IN_PROGRESS` con ventana de 24 h

- `IntentService.create` responde **409 `PAYMENT_IN_PROGRESS`** con la propiedad `intentId` cuando existe un pedido **`CLAIMED` o `SETTLING`** de la misma `(institución, propósito, referencia canónica)` **creado en las últimas 24 h** (la ventana de casado de la spec §4.5, la constante `MATCH_WINDOW`).
- **`PENDING` no bloquea** (un Paybox cerrado sin pagar debe poder reintentarse), ni tampoco `PAID`, `REVIEW` o `EXPIRED`. Un `CLAIMED` de más de 24 h no bloquea y sigue en «Pedidos atascados».
- La comprobación va **después** de canonicalizar la referencia (C6: cualquier grafía de la misma referencia da el mismo resultado) y **antes** de los topes: no cotiza, no inserta y **no gasta cupo**; las validaciones previas (503/422 de identificación y pagador) siguen primero.
- `/pagar` lleva `?intent=<uuid>` (`history.replaceState`, solo el id) y, al recargar o al recibir el 409, **consulta el estado** sin cargar el Paybox; solo **vuelve a reclamar** el `id_transaccion` que la pestaña guardó en `sessionStorage` (más abajo), nunca otro. Un `intent` desconocido, o de otro propósito, se trata como inexistente.
- **Exposición del `intentId`, aceptada:** el 409 devuelve el id del pedido existente a quien llega a `create` con esa `(institución, propósito, referencia)` aunque su propia cotización fallara después: en PLAN y PACK, los administradores de cobros de la misma institución; en MEMBERSHIP, quien conoce el UUID de la suscripción, que ya es la capacidad de esa alta. Con el `intentId` solo se puede leer el estado o intentar un reclamo, que exige un `id_transaccion` real y un `CLAIMED` rechaza otro distinto. Riesgo bajo.
- **Límites de diseño conocidos:** dos pestañas que crean a la vez entre la comprobación y el insert pueden generar un segundo pedido (como antes, sin regresión); un `CLAIMED` atascado **bloquea su referencia 24 h** y la bandeja no puede liberar un `CLAIMED`, así que soporte espera o concilia con el panel.

### R2 (I6): cuarta lista de la bandeja, «Avisos con otro estado»

- Solo lectura, sin acciones. Contiene los avisos guardados con `state` distinto de `PAGADO` de los **últimos 14 días** y **todas las filas de cuarentena**, máximo 100, más nuevos primero.
- **La cuarentena no se ventana por fecha** (decisión de la revisión de la Tarea 3): PagoPlux no reintenta tras el 200 y la fila no se puede cerrar, así que esta lista es el **único rastro** de un aviso real no aplicado; ocultarla a los 14 días la haría desaparecer de la interfaz sin que nadie la hubiera resuelto. La ventana de 14 días acota solo los avisos guardados (la tabla puede crecer). Una fila más vieja que las 100 más nuevas sale de la lista pero sigue en la tabla (aceptado; seguimiento).
- **Resaltes** (siempre con texto visible, no solo color): **«Pedido ya cobrado»** cuando el pedido ligado a un aviso está `PAID` o `SETTLING` (un reverso o anulación de algo ya acreditado) y **«Posible pago sin aplicar»** en una fila de cuarentena con `state = PAGADO` (un pago legítimo ilegible, el caso más grave tras R1).
- No expone identificación, hash, comprobante, tarjeta ni notas. Un aviso no `PAGADO` sin casar aparece también en «Avisos sin casar» (donde se puede descartar): duplicado esperado.

### R4 (I1): un solo saneador para todo dato libre que viaja al Paybox

- `ParamSanitizer.clean(raw, max)` quita `& = { } < >`, trata los caracteres de control y los separadores como **un** espacio colapsado, descarta mitades de par suplente y corta al tope sin partir un par (un emoji en el límite se elimina entero). `DescriptionSanitizer` delega en él.
- Se aplica en el **único punto** donde el dato del pagador se convierte en parámetro del Paybox (`PayboxDataBuilder`), a nombre (100), dirección (200), teléfono (20), correo (254), descripción (120) y **también `PayboxRename`** (80, del establecimiento), que la revisión de la Tarea 1 encontró sin sanear.
- Un campo obligatorio que **queda vacío tras sanear** (o un correo sin algo a cada lado de la `@`) es **422 `payer.<campo>`** antes de crear nada ni gastar cupo: no se manda un Paybox con un campo obligatorio vacío.
- Los topes duplican los `@Size` de `PayerBody` y el del validador de ajustes: hay pruebas de paridad por reflexión y contra `SettingRegistry`.
- El correo se sanea igual por **borrado** (prima no romper la integración); puede cambiar el buzón (`o&brien@…` → `obrien@…`): seguimiento, valorar un 422.
- De paso, `PlatformPagoPluxController.actor()` exige un principal de plataforma (`Kind.PLATFORM`) en `update` y `test`, como la bandeja.

### Reclamo guardado en `sessionStorage` (cierra el hueco de recargar entre pagar y reclamar)

- En el camino de éxito de `onAuthorize`, **antes** del POST del reclamo, el navegador guarda el `id_transaccion` en `sessionStorage` bajo `pagoplux:claim:<intentId>` (solo esa cadena, nunca datos del pagador; todo acceso envuelto en `try/catch` por si el navegador lo bloquea). Se borra al aceptarse el reclamo (2xx) y al llegar a `PAID`, `REVIEW` o `EXPIRED`.
- Al reanudar un pedido en `PENDING` o `EXPIRED` con una transacción guardada, la página **reclama de nuevo** (el reclamo es idempotente: misma transacción) en lugar de mostrar el formulario; sin id guardado, formulario y advertencia. **El navegador sigue sin ser prueba de pago:** reclamar solo entrega un `id_transaccion` para que el servidor lo case; el éxito solo sale de un `PAID` del servidor.
- Excepción deliberada: la pantalla **«Estamos verificando tu pago»** (un `EXPIRED` tras un `onAuthorize` con éxito cuyo reclamo el servidor nunca aceptó) **conserva la clave**: el servidor acepta reclamos sobre `EXPIRED` y recargar debe volver a reclamar.
- Tres comprobaciones más al reanudar (revisión de la Tarea 4): el `purpose` del estado debe coincidir con el de la página (si no, se trata como inexistente: un enlace manipulado no debe mostrar «Pago confirmado» de otro concepto), el aviso `inProgress` se limpia al llegar a un estado final y, tras el tiempo máximo de una reanudación sin transacción, se ofrece **«Empezar de nuevo»**.

## Alternativas descartadas

- **R1, 422 que no cuente contra el cupo:** exige una excepción en `RateLimitFilter` y PagoPlux quizá no reintente un 4xx; no recupera el aviso. **401 guardando una fila:** sigue gastando cupo. **Solo registrar:** es lo que había (un `WARN`) y el aviso se pierde. **Guardar el cuerpo:** puede traer datos personales y de tarjeta; la regla es no guardarlo nunca.
- **R3, reutilizar el pedido existente en lugar del 409:** devolvería datos de Paybox de un pedido que puede estar `CLAIMED` y reabriría el pago. **Bloquear también `PENDING`:** un Paybox cerrado sin pagar no se podría reintentar. **Índice único parcial en la base:** ataja la carrera de dos pestañas pero exige otra migración y cambia el contrato; el plan fija solo V61. **Ventana de 2 h (la vida de `PENDING`):** un `CLAIMED` no caduca y su aviso puede llegar a casar dentro de las 24 h.
- **R2, filtrar también la cuarentena a 14 días** (primera lectura de la Tarea 3): oculta de la interfaz lo único que nadie ha podido cerrar. **Acciones de descarte o cierre en la cuarentena:** quedan para un seguimiento (necesitan una columna más). **Índices nuevos en `pagoplux_event`:** otra migración; con el volumen esperado es despreciable.
- **R4, rechazar con 422 los caracteres prohibidos:** una dirección «Av. Amazonas & Colón» es legítima y el usuario no debería tener que reescribirla. **Escapar:** el manual del Paybox no documenta un escape. **Un saneador por campo o validar solo en el DTO:** deriva (la descripción ya lo tenía y el resto no) y deja fuera lo que no pasa por el DTO (`PayboxRename`).
- **Reclamo guardado en `localStorage`:** persiste entre pestañas y sesiones, más superficie y más tiempo de vida de un dato de pago; `sessionStorage` basta para el caso de recargar. **Consultar a PagoPlux el estado de un pedido `PENDING` al reanudar:** no hay API de consulta documentada (Plan 2).

## Consecuencias

- **V61 aditiva** (`pagoplux_rejected_notice`): el backend anterior la ignora; la comprobación de retroceso de `docs/deploy.md` §54.7 no cambia, pero la tabla persiste tras un `rollback.sh` y con la imagen anterior los avisos ilegibles vuelven a perderse con un 401.
- **El 200 hace que PagoPlux no reintente** los avisos ilegibles que no son `PAGADO`; para ellos la bandeja y la revisión diaria de la primera semana son la única red (`docs/deploy.md` §54.5). Un `PAGADO` ilegible recibe 500 y sí se reintenta (enmienda a R1). La cuarentena **no tiene purga ni cierre**: seguimiento de retención.
- **Operación nueva:** conciliar contra el panel de PagoPlux lo que aparezca en «Avisos con otro estado» y **aplicarlo a mano** si procede (ninguna acción de la bandeja liquida una fila de cuarentena).
- Un pedido `CLAIMED` atascado bloquea su referencia 24 h y no se puede liberar desde la bandeja: seguimiento de una salida de administrador («Enviar a revisión», prioridad alta antes de producción en [[backlog]]).
- «Empezar de nuevo» tras el tiempo máximo solo se ofrece si la pestaña no pagó: ni `id_transaccion` en la llamada ni guardado en `sessionStorage` (revisión final, M3). Un 422 `payer.<campo>` lleva la propiedad `field` y `/pagar` marca ese campo con un mensaje propio (M4).
- El saneado puede cambiar lo que el pagador escribió (un correo por borrado) y no cubre caracteres de formato Unicode ni se ha verificado con `#`, `%` o `+`: pendiente del sandbox.
- La comprobación de reanudación compara solo el `purpose` (la vista de estado no trae `ref`): un pedido pagado de otra referencia del mismo propósito aún mostraría «Pago confirmado» en un enlace manipulado. Las claves `pagoplux:claim:*` de pedidos abandonados no se limpian (acotadas a la pestaña).
- `history.replaceState` con `?intent=` y `beforeunload` solo están probados en jsdom: comprobarlos en un navegador real durante el sandbox.
- Cambia el contrato documentado del webhook: la spec §5 y `docs/deploy.md` §54.4 ya no dicen «401 con cuerpo ilegible», y desde la enmienda dicen «500 si el ilegible es `PAGADO`».
- Seguimientos agrupados en [[backlog]] («PagoPlux, ola 1: seguimientos»); lo que espera al sandbox (I2, I4, I7, I8 y las preguntas) sigue pendiente en la misma nota y en [[0009-integracion-pagoplux]].

Relacionado: [[0125-pagoplux-procesador-principal-junto-a-paypal]] · [[0009-integracion-pagoplux]] · [[pagoplux-estudio-de-integracion]] · [[backlog]] · [[estado-actual]] · [[aprendizajes]]
