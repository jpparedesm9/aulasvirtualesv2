---
tipo: adr
estado: aceptada
fecha: 2026-11-19
tags: [decision, cobros, pagoplux, bandeja, cuarentena, conciliacion, migracion, saneado, operacion, frontend]
---

# ADR-0132: PagoPlux, ola 2: reconciliar desde la bandeja («Registrar aviso» y «Enviar a revisión»), `PAGADO` fijados arriba y datos del pagador

Segunda ola de correcciones de PagoPlux. Continúa [[0131-pagoplux-cuarentena-y-pago-en-curso]] (que a su vez parte de [[0125-pagoplux-procesador-principal-junto-a-paypal]], todavía «propuesta» hasta el sandbox, y de [[0009-integracion-pagoplux]]; el contrato del proveedor está en [[pagoplux-estudio-de-integracion]]). Rama `claude/pagoplux-ola2-bandeja` (desde `main` `e770e49f`; **fusionada y desplegada en producción como `v2.15.0` el 2026-11-19**, con PagoPlux apagado; al escribirse este ADR producción seguía en `v2.14.0`), plan `docs/superpowers/plans/2026-11-19-pagoplux-ola2.md`, despliegue en `docs/deploy.md` §54 (**V62**, §54.9), próxima etiqueta **`v2.15.0`** (Y: funciones nuevas y migración aditiva, `CONTRIBUTING.md`). Las decisiones R1 a R10 las fijó el controlador del plan antes de empezar y P1 a P8 durante la ola y tras su revisión final; **no se reabren sin evidencia nueva del sandbox**.

> [!note] Ola 3 (2026-11-19, rama `claude/pagoplux-ola3-bandeja`, sin fusionar ni desplegar)
> [[0134-pagoplux-anular-registro-y-descartar-cuarentena]] cierra, cuando se despliegue como `v2.16.0`, el Ruling P6 y los límites 8 y 10 de este ADR (las acciones «Anular registro» y «Descartar» una fila de cuarentena, con V63) y el camino que envenenaba la transacción del límite 9 (el backend rechaza «Descartar» sobre un aviso registrado). Lo que sigue describe la ola 2 tal como está desplegada en `v2.15.0`.

## Contexto

La revisión final de la ola 1 dejó en [[backlog]] («PagoPlux, ola 1: seguimientos») dos acciones de **prioridad alta antes de habilitar PagoPlux en producción**, más M6 y cuatro menores baratos de los datos del pagador. Ninguno depende de las llaves del sandbox:

- **I-1 c:** una fila de cuarentena `PAGADO` (dinero cobrado que el webhook no pudo leer) solo podía aplicarse **a mano** (conceder el paquete, el plan o la membresía por las vías manuales), sin dejar la traza `billing_payment` ni el asiento del libro mayor. Con el 500 del Ruling 6 de la ola 1 PagoPlux reintenta, pero si el reintento no llega, no había otra salida.
- **I-2:** un pedido `CLAIMED` atascado (pagó en el navegador, el aviso nunca llega) **bloquea su referencia 24 h** con el 409 `PAYMENT_IN_PROGRESS` y la bandeja no podía liberarlo ni cerrarlo.
- **M6:** con el tope de 100 filas de «Avisos con otro estado», una ráfaga de basura autenticada más nueva podía sacar de la lista un «Posible pago sin aplicar».
- **Menores de los datos del pagador:** el nombre del establecimiento podía quedar vacío tras sanear y la configuración seguía «lista»; el saneado cambiaba el correo en silencio (`o&brien@x.com` llegaba como `obrien@x.com`); los caracteres Unicode de formato (ancho cero, direccionales, BOM) pasaban el saneador; `Reason.valueOf` rompía la lectura de toda la cuarentena ante un motivo desconocido.

## Decisión

**Ninguna acción nueva concede acceso por sí sola.** «Registrar aviso» solo **crea un aviso sin casar**; liquidar sigue exigiendo «Vincular». El navegador sigue sin ser prueba de pago. Las rutas son solo `PLATFORM_ADMIN` (principal `Kind.PLATFORM`), con el cableado condicional de la bandeja, y la auditoría (`platform_audit`) lleva **solo ids y desenlace**: nunca la nota ni el importe.

- **«Registrar aviso»**: `POST /api/platform/pagoplux/inbox/quarantine/{id}/register`, cuerpo `{transactionId, amountCents, note}`, respuesta `{eventId, created}`. Auditoría `pagoplux.inbox.register` con `quarantine=<id> event=<id> created=<bool>`.
- **«Enviar a revisión»**: `POST /api/platform/pagoplux/inbox/intents/{intentId}/review`, cuerpo `{note}`, 200 sin cuerpo. Auditoría `pagoplux.inbox.review` con `intent=<id>`.
- **V62** (`-- compat: additive`): `pagoplux_rejected_notice.resolved_at timestamptz`, nula = sin resolver. Sin índice nuevo: con el orden fijado (R7) la consulta de la bandeja es un top-N sobre las filas sin resolver, y con el volumen esperado (la tabla solo crece con avisos autenticados ilegibles) un índice no se justifica; si crece, va con la retención en otra migración ([[backlog]]).

### R1: el aviso registrado no se auto-liquida; solo «Vincular» lo liquida

- El aviso que crea la acción lleva la nota `REGISTRADO: <nota>` (`PagoPluxEventStore.REGISTERED_PREFIX`) y `SettlementService.process` **lo ignora mientras siga abierto** (`Event.registeredManually()`: sin cerrar y con ese prefijo). El aviso no trae `client_id_hash` (es nulo): sin `clientID` no hay cómo comprobar la identificación, y el reintento programado (`retryStuck`) o un reclamo posterior lo dejarían en `REVIEW`, o liquidarían a un pedido que reclamó la transacción sin que una persona lo vea.
- Solo «Vincular» (el diálogo «Vincular el aviso a un pedido») lo liquida (esa vía no exige identificación: la decide el superadministrador y revalida el importe). El pedido que ya reclamó esa transacción sale entre los candidatos (`LINKABLE` admite `transaction_id = :tx`).
- **Coste si estamos equivocados:** un clic más del operador por cada aviso registrado. El riesgo opuesto (liquidar sin mirar) era de dinero.

### R2: `paid_at` es la hora de recepción de la fila de cuarentena

- El aviso registrado toma como `paid_at` la hora a la que llegó la fila (la mejor aproximación del pago); `received_at` es ahora.
- **Coste si estamos equivocados:** los candidatos del diálogo se calculan con `paid_at` (creados antes del pago y no más de 24 h antes). Un pedido creado más de 24 h antes de la recepción de la fila no se ofrecería como candidato; el importe que teclea el operador debe ser exactamente el del pedido.

### R3: si el aviso `PAGADO` ya existía, no se duplica; la fila se resuelve igualmente

- Si ya hay un aviso `(id_transaccion, PAGADO)` (la primera entrega sí llegó, o se registró desde otra fila de la misma transacción), no se inserta otro: la fila de cuarentena queda resuelta, la respuesta es **200 con `created=false`** y el `eventId` del aviso existente.
- **Por qué:** una fila sin resolver con un pago ya contabilizado ensuciaría la lista fijada arriba (R7) sin que el operador pudiera cerrarla.
- **Coste si estamos equivocados:** el operador no ve un error sino el aviso «ya estaba registrado»; si de verdad hacía falta otro aviso, no se puede crear (la clave única `(transaction_id, state)` lo impide de todos modos).

### R4: qué se puede registrar y la carrera de dos operadores

- Solo una fila de cuarentena **sin resolver** cuyo `state` sea exactamente `PAGADO` (un estado nulo o cualquier otro no vale). Otra cosa: **409**; fila inexistente: **404**.
- La fila se bloquea con `SELECT … FOR UPDATE` y se resuelve en la misma transacción que crea el aviso: dos operadores a la vez (o un doble clic) crean exactamente un aviso y el segundo recibe 409.
- **Coste si estamos equivocados:** una fila no `PAGADO` no se puede registrar y se sigue tratando a mano; no hay otra consecuencia.

### R5: los datos que teclea el operador

- `transactionId`: `TransactionIds.normalize` (sin espacios alrededor, 1 a 128 caracteres) y **sin caracteres de control ni de formato Unicode** (P3). `amountCents`: entero de 1 a `Integer.MAX_VALUE` (un decimal como `12.9`, o un valor fuera de ese rango, es 422 `amountCents`: no se trunca ni da el 400 del framework, P8). `note`: el validador `clean` de la bandeja (1 a 500, sin control ni marcas de dirección). **422** con la propiedad `field` (`transactionId`, `amountCents`, `note`), nunca el valor; la validación va **antes** de buscar la fila (un dato inválido da 422 aunque la fila no exista).
- **Coste si estamos equivocados:** un `id_transaccion` legítimo con un carácter de formato (improbable) no se podría teclear.

### R6: «Enviar a revisión» solo para un `CLAIMED` atascado, y conserva la transacción

- Solo un pedido `CLAIMED` **reclamado hace más de `app.pagoplux.stuck-claimed-after`** (por defecto `PT15M`, la misma condición con que aparece en «Pedidos atascados»), con un único `UPDATE … WHERE status = 'CLAIMED' AND COALESCE(claimed_at, created_at) < :before`: nunca degrada un `SETTLING` ni un `PAID`. Pedido inexistente: 404; no es un `CLAIMED` atascado (incluye uno ya en `REVIEW`): **409**.
- **Conserva la transacción**: un aviso `PAGADO` posterior aún lo liquida (`startSettling` admite `REVIEW`) y «Liberar» funciona después. Al salir de `CLAIMED` deja de bloquear nuevos pagos de su referencia (el 409 `PAYMENT_IN_PROGRESS` solo mira `CLAIMED` y `SETTLING`).
- La nota va en `payment_intent.note` como `REVISIÓN MANUAL: <nota>` (`PaymentIntentStore.MANUAL_REVIEW_PREFIX`), texto libre de una persona de la plataforma: solo llega a la bandeja; la vista pública del estado del pedido (`IntentStatusView`) no lleva `note`.
- **Coste si estamos equivocados:** si el operador lo usa sin comprobar el panel y el pago en realidad se estaba completando, el usuario puede pagar otra vez (el aviso del primer pago aún liquida el pedido original y el del segundo, otro pedido: un cobro doble que se reembolsa a mano). El diálogo lo advierte.

### R7: orden de «Avisos con otro estado» (M6)

- Primero las filas de cuarentena con `state = PAGADO` sin resolver (la más reciente primero) y después todo lo demás (la más reciente primero); el tope de 100 recorta desde el final. La consulta de cuarentena ordena `COALESCE(state = 'PAGADO', false) DESC, received_at DESC, id`, así que el tope por fuente tampoco las pierde.
- **Por qué `COALESCE`:** en PostgreSQL `state = 'PAGADO'` vale `NULL` para una fila sin estado y `ORDER BY … DESC` pone los `NULL` **primero**; sin el `COALESCE` una fila ilegible sin estado se fijaría arriba como si fuera un pago.
- **Coste si estamos equivocados:** las `PAGADO` sin resolver ocupan arriba el sitio que el resto de la lista no tiene; si PagoPlux reintenta sin fin un mismo `PAGADO` ilegible (cada reintento es otra fila), más de 100 filas fijadas desplazarían de la lista lo demás. Se acota con la evidencia del sandbox (política de reintentos).

### R8: las filas resueltas salen de la lista y de su conteo

- Las filas con `resolved_at` no se listan; la tabla las conserva (consulta en `docs/deploy.md` §54.9).
- **Coste si estamos equivocados:** ver una fila ya resuelta exige una consulta SQL.

### R9: el correo del pagador no se corrige en silencio

- `IntentService.create` responde **422 `payer.email`** si el correo saneado difiere del recibido (sin contar los espacios de los extremos): `o&brien@x.com` ya no llega como `obrien@x.com`. Para nombre, dirección y teléfono sigue rigiendo el saneado por borrado (solo un resultado vacío es 422).
- **Coste si estamos equivocados:** un correo legítimo con un carácter que el saneador quita no se puede usar para pagar; el usuario ha de usar otro (seguimiento del backlog: un correo pegado con un carácter invisible da 422 sin nada visible que corregir).

### R10: `Reason.UNKNOWN`, solo de lectura

- El enum de motivos gana `UNKNOWN`: `Reason.read(String)` lo devuelve para un texto nulo o desconocido en lugar de lanzar y romper toda la lista; `quarantine(UNKNOWN, …)` lanza `IllegalArgumentException` antes de escribir y el `CHECK` de la tabla no cambia. El portal lo muestra como «Motivo no reconocido».
- **Coste si estamos equivocados:** un motivo desconocido se ve genérico; el código real sigue en la tabla.

### P1 a P8 (decisiones del controlador durante la ola y tras su revisión final)

- **P1:** el filtro `resolved_at IS NULL` de `quarantined(limit)` se implementa en la tarea 1 (la prueba «la fila registrada sale de otro estado» lo necesita); la tarea 3 solo añade el orden fijado y `UNKNOWN`. *Coste si es erróneo:* un commit más en la tarea 3.
- **P2:** un aviso real `PAGADO` que llegue **después** de «Registrar aviso» para la misma `(id_transaccion, PAGADO)` se trata como repetido (`insertIfAbsent` devuelve falso, el webhook responde 200 y R1 lo ignora); no se reescribe el aviso manual con los datos del real. *Coste si es erróneo:* un clic más (el operador vincula el aviso registrado a mano).
- **P3:** R5 prohíbe también los caracteres de formato en el `transactionId` (la prueba incluye el espacio de ancho cero U+200B). *Coste:* mínimo.
- **P4:** el comentario de `InboxIntent.note` en `types.ts` ya no dice «un código, no texto de una persona»: puede llevar el texto libre `REVISIÓN MANUAL: …`. *Coste:* ninguno de dinero; es documentación del contrato.
- **P5:** se acepta que un pedido ya enviado a revisión que se vuelve a revisar (reclamo ajeno, importe o identificación distintos del aviso) **reemplace** la nota `REVISIÓN MANUAL: …` por la del sistema (`markReview` admite `REVIEW`→`REVIEW`). El pedido conserva transacción y estado y la auditoría guarda el id. *Coste si es erróneo:* se pierde un texto libre del operador, sin riesgo de dinero. No se añade guarda.
- **P6:** un aviso registrado con el id o el importe equivocados no se puede corregir en la aplicación y «Descartar» sobre él envenena la transacción (límites 9 y 10). En esta ola se **mitiga con documentación y con el texto del diálogo** (advertir que no se corrigen, receta SQL de corrección en `docs/deploy.md` §54.9) y las acciones «Corregir/anular aviso registrado» y «Descartar fila de cuarentena» pasan a [[backlog]] con **prioridad alta antes de habilitar PagoPlux en producción**. No se cambia el contrato (R3). *Coste si es erróneo:* un operador que se equivoca depende de SQL manual hasta que exista la acción.
- **P7:** el comentario del índice de `V62__pagoplux_rejected_notice_resolved.sql` se corrige en su sitio (con el orden fijado la consulta es un escaneo filtrado con top-N y no se justifica un índice). V62 se desplegó ya con el comentario corregido (producción, 2026-11-19), así que su checksum es el definitivo; solo una base local que aplicó V62 antes del cambio necesita `flyway repair`. *Coste si es erróneo:* un `flyway repair` en una base local.
- **P8:** `RegisterBody.amountCents` pasa de `Integer` a `BigDecimal` y el controlador rechaza con 422 `amountCents` un valor nulo, no positivo, con parte decimal o mayor que `Integer.MAX_VALUE` (R5): antes `12.9` se truncaba a 12 (dinero tecleado por una persona) y `3000000000` daba el 400 del framework. El frontend envía enteros y no cambia.

## Límites conocidos

1. **P2:** un `PAGADO` real que llega tras «Registrar aviso» es un repetido (200, ignorado): el operador vincula el aviso registrado a mano. No hay fusión de datos.
2. **Los avisos registrados no llevan hash de identificación**, así que nunca se auto-liquidan. Si un aviso registrado se vincula, acaba en `REVIEW` por un conflicto del consumidor y el operador usa «Liberar», **se reabre sin la marca `REGISTRADO:`** (la nota es la del cierre anterior y `registeredManually()` ya no lo reconoce). Con `require-identification-match=true` (el valor por defecto) tampoco se auto-liquidaría: el hash nulo no coincide con el del pedido y iría a `REVIEW` otra vez.
3. **Retroceso de imagen (N-1, `v2.14.0`):** la imagen anterior arranca y funciona con V62 (columna nula; no la lee ni la escribe), pero: (a) **un aviso registrado abierto pierde la guarda**: N-1 no conoce el prefijo `REGISTRADO:` y su reintento lo trata como un aviso normal sin identificación. Con `app.pagoplux.require-identification-match=true` (el valor por defecto) manda a `REVIEW` al pedido que reclamó la transacción y no liquida nada; **con `false`, N-1 liquida automáticamente a ese pedido sin que una persona decida**; si ningún pedido reclamó la transacción, deja el aviso sin casar. (b) **`rollback.sh` solo revierte el backend:** el Worker de administración conserva los botones nuevos y darían 404 (se redespliegan los Workers desde `v2.14.0` o se aceptan los 404). (c) **No se debe «vincular o descartar antes de retroceder»:** vincular y liquidar crea filas `PAGOPLUX`, que prohíben `rollback.sh`; la salida es descartar (solo si no hubo cobro) o quedarse en la imagen nueva. (d) Las filas de cuarentena ya resueltas **siguen apareciendo en la lista de N-1, resaltadas como «Posible pago sin aplicar»**, y un operador podría reaplicar a mano un cobro que el registro ya liquidó: en N-1 hay que comprobar `resolved_at` (consulta de `docs/deploy.md` §54.9) antes de actuar sobre una fila `PAGADO`. `rollback.sh` sigue admitido solo mientras no exista ninguna fila `PAGOPLUX` (`docs/deploy.md` §54.7).
4. **P5:** una nota de revisión manual puede ser reemplazada por la del sistema si el pedido se revisa de nuevo.
5. **Un 422 en el diálogo de registrar o de enviar a revisión no relee la bandeja** (un dato mal tecleado no la cambia y se corrige en el diálogo); un 404 o un 409 sí.
6. **Las notas libres del operador** (`REGISTRADO:`, `REVISIÓN MANUAL:`) solo se ven en el portal de plataforma: nunca llegan al pagador, a la institución, a la auditoría ni a los logs.
7. **Cada reintento de PagoPlux es otra fila de cuarentena y registrar una no resuelve las demás de la misma transacción:** cada fila se registra por separado y las siguientes responden `created=false` (R3).
8. **Solo una fila `PAGADO` se puede resolver en la aplicación, y solo registrándola.** No hay descarte de una fila de cuarentena: una `PAGADO` cuyo cobro no existe en el panel de PagoPlux (no se debe registrar: crearía un aviso `PAGADO` sin pago real) queda fijada arriba y **se cierra por SQL** (`docs/deploy.md` §54.9, Procedimiento C: `UPDATE pagoplux_rejected_notice SET resolved_at = now() …`, anotando el motivo); la acción «Descartar fila de cuarentena» está en [[backlog]] con prioridad alta. Las demás filas siguen sin cierre ni purga (retención e índices: backlog).
9. **«Descartar» sobre un aviso registrado (`REGISTRADO:`) es definitivo.** El aviso queda cerrado con la nota del descarte, su fila de cuarentena ya estaba resuelta y **cualquier entrega posterior de ese `id_transaccion` (el reintento real de PagoPlux) se deduplica contra el aviso descartado: 200, sin acceso ni liquidación**, y sin camino de interfaz para repararlo. Por eso «registrar y descartar» **no** es una forma de cerrar una fila sin cobro real.
10. **Un aviso registrado con el `id_transaccion` o el importe equivocados no se puede corregir en la aplicación.** El diálogo avisa de que no se corrigen después y de comprobarlos dos veces contra el panel; mientras el aviso siga abierto se corrige por SQL (`docs/deploy.md` §54.9: `UPDATE pagoplux_event SET amount_cents = … [, transaction_id = …] WHERE id = … AND processed_at IS NULL AND intent_id IS NULL AND note LIKE 'REGISTRADO: %'`), a mano y anotando quién y por qué. Backlog, prioridad alta: «Corregir/anular aviso registrado» (opción: descartar un aviso `REGISTRADO:` lo borra y reabre la fila de cuarentena, y/o corregir importe e id con auditoría).

## Lo que se queda fuera (espera al sandbox o a una decisión)

I2 (importe distinto), I4 (colisión de `id_transaccion` entre entornos), I7 (reembolso manual y fin del acceso), I8 (script de tercero con sesión de administrador en el origen de la institución), M5 (conjunto de caracteres del `id_transaccion` en cuarentena), los reintentos sin fin de un `PAGADO` ilegible, la retención y los índices de la cuarentena, las métricas y alertas y todo el Plan 2. Las llaves del sandbox vienen en camino; el estado de cada uno sigue en [[backlog]].

## Alternativas descartadas

- **R1, que el aviso registrado se liquide solo:** sin `clientID` no se comprueba la identificación y un reintento o un reclamo posterior lo liquidaría, o lo mandaría a `REVIEW`, sin que nadie lo vea.
- **R3, responder 409 si el aviso ya existía:** dejaría la fila sin resolver y fijada arriba (M6) sin forma de cerrarla.
- **R6, admitir cualquier `CLAIMED` o también un `SETTLING`:** un pedido dentro del plazo o ya en liquidación puede estar recibiendo su aviso; el `UPDATE` condicional garantiza que nunca retrocede.
- **R7, ordenar solo por fecha:** una ráfaga de basura autenticada sacaría de las 100 filas un «Posible pago sin aplicar».
- **R9, seguir saneando el correo por borrado:** cambia el buzón sin avisar a nadie.
- **Un índice parcial `WHERE resolved_at IS NULL` en V62:** con el volumen esperado no se justifica (la tabla no tiene purga y las filas resueltas son una fracción mínima); se decide junto con la retención y los índices de la cuarentena, que siguen en el backlog.

## Consecuencias

- **V62 aditiva**; `rollback.sh` solo mientras no haya filas `PAGOPLUX`, y con el comportamiento de N-1 del límite 3.
- Operación nueva: el procedimiento paso a paso de reconciliación (un `PAGADO` en cuarentena y un `CLAIMED` atascado) está en `docs/deploy.md` §54.9; el resto de §54 (§54.4, §54.5, §54.7) se actualizó donde decía «solo lectura» o «no se puede liberar».
- El sandbox no cambia: los puntos de §54.5 siguen igual, salvo que los caracteres Unicode de formato ya los quita el saneador (`ParamSanitizer`) y no hay que verificarlos en el Paybox.
- Quedan en [[backlog]] los seguimientos de la ola 1 que esta ola no toca y, cuando el controlador cierre la ola final, los de esta.

Relacionado: [[0131-pagoplux-cuarentena-y-pago-en-curso]] · [[0125-pagoplux-procesador-principal-junto-a-paypal]] · [[0009-integracion-pagoplux]] · [[pagoplux-estudio-de-integracion]] · [[backlog]] · [[estado-actual]] · [[aprendizajes]]
