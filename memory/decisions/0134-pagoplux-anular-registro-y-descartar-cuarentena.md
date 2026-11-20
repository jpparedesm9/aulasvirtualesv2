---
tipo: adr
estado: aceptada
fecha: 2026-11-19
tags: [decision, cobros, pagoplux, bandeja, cuarentena, conciliacion, migracion, operacion, frontend]
---

# ADR-0134: PagoPlux, ola 3: «Anular registro» y «Descartar» una fila de cuarentena (V63)

Tercera ola de correcciones de PagoPlux. Continúa [[0132-pagoplux-reconciliacion-desde-la-bandeja]], cuyo Ruling P6 y cuyos límites 8 a 10 son el origen de esta ola (y, antes, [[0131-pagoplux-cuarentena-y-pago-en-curso]], [[0125-pagoplux-procesador-principal-junto-a-paypal]], todavía «propuesta» hasta el sandbox, y [[0009-integracion-pagoplux]]; el contrato del proveedor está en [[pagoplux-estudio-de-integracion]]). Rama `claude/pagoplux-ola3-bandeja` (desde `main` `55f3c5ef`, tras `v2.15.1`; **sin fusionar, empujar ni desplegar: el backend de producción sigue en `v2.15.0` (los Workers ya están en `v2.15.1`) y PagoPlux apagado**), plan `docs/superpowers/plans/2026-11-19-pagoplux-ola3.md`, despliegue en `docs/deploy.md` §54 (**V63**, procedimientos en §54.9 y despliegue en §54.10), próxima etiqueta **`v2.16.0`** (Y: funciones nuevas y migración aditiva, `CONTRIBUTING.md`). Las decisiones R1 a R10 las fijó el controlador del plan antes de empezar y L1, L2 y L5 durante la ola, tras la revisión de las tareas; **no se reabren sin evidencia nueva del sandbox**.

**Por qué este ADR es el 0134:** el 0133 ya está ocupado en `origin/main` por `0133-la-guardia-primero-sin-rondas-en-serie` (otra sesión, publicada como `v2.15.1`, solo Workers, mientras corría esta ola).

## Contexto

La ola 2 dejó en [[backlog]] («PagoPlux, ola 2: seguimientos») dos acciones de **prioridad alta antes de habilitar PagoPlux en producción**, mitigadas solo con documentación y con el texto del diálogo (P6, límites 8 a 10 del 0132). Ninguna depende de las llaves del sandbox:

- **I-1: un aviso registrado con el `id_transaccion` o el importe equivocados no se podía deshacer en la aplicación.** Solo la receta SQL de `docs/deploy.md` §54.9, a mano y sin rastro en la auditoría del portal. Y «Descartar» sobre él **envenenaba la transacción**: el aviso quedaba cerrado con su clave `(id_transaccion, PAGADO)` ocupada y sin cobro aplicado, así que la entrega real de PagoPlux se deduplicaba contra él (200, sin acceso ni liquidación) y ninguna pantalla lo reparaba.
- **I-3: una fila de cuarentena que no corresponde a un cobro real solo se cerraba por SQL.** Las pruebas del sandbox pegan a la base de producción (§54.2) y dejarían filas `PAGADO` fijadas arriba (M6 del 0132) sin cobro real.

Hasta V62, además, una fila resuelta no decía **cómo** se resolvió (la registró un aviso, ya existía uno, la cerró el SQL), y por eso no se podía reabrir con seguridad.

## Decisión

**Ninguna acción nueva concede acceso:** «Anular registro» y «Descartar» (fila) **solo deshacen o cierran** y nunca liquidan, acreditan ni tocan un pedido. Las rutas son solo `PLATFORM_ADMIN` (principal `Kind.PLATFORM`), con el cableado condicional de la bandeja; la auditoría (`platform_audit`) lleva **solo ids y desenlace, nunca la nota**; un 4xx sale antes de tocar nada y no se audita (como «Vincular»).

- **«Anular registro»**: `POST /api/platform/pagoplux/inbox/events/{eventId}/annul`, sin cuerpo, 200 sin cuerpo. Auditoría `pagoplux.inbox.annul` con `event=<id> quarantine=<id>`. Desenlaces del almacén (`PagoPluxEventStore.annulRegistered`): `AnnulOutcome` = `ANNULLED`, `NOT_FOUND` (404), `NOT_ANNULLABLE` y `NO_SOURCE` (los dos, 409).
- **«Descartar» una fila de cuarentena** (en el plan, «Descartar fila de cuarentena»; en la interfaz, el botón «Descartar» de la fila): `POST /api/platform/pagoplux/inbox/quarantine/{quarantineId}/discard`, cuerpo `{note}`, 200 sin cuerpo. Auditoría `pagoplux.inbox.discard-quarantine` con `quarantine=<id>`. Desenlaces (`PagoPluxEventStore.discardQuarantine`): `QuarantineDiscard` = `DISCARDED`, `NOT_FOUND` (404) y `ALREADY_RESOLVED` (409).
- **«Descartar» un aviso** (`POST …/events/{eventId}/discard`, sin cambio de ruta) rechaza un aviso registrado a mano y abierto con 409 (R3). **«Vincular»** responde 404 si el aviso ya no existe cuando lo lee y 409 si desaparece entre esa lectura y el vínculo (R6, L1).
- **DTO:** `UnmatchedEvent.registered` (de `Event.registeredManually()`), para que la interfaz decida «Anular registro» o «Descartar» sin leer el prefijo de la nota.
- **V63** (`-- compat: additive`): dos columnas nuevas y nulas en `pagoplux_rejected_notice`, sin índice y sin RLS (tabla global, como V61): `registered_event_id uuid REFERENCES pagoplux_event (id) ON DELETE SET NULL` y `discard_note text CHECK (discard_note IS NULL OR length(discard_note) BETWEEN 1 AND 500)`. Solo «Registrar aviso» escribe la primera (cuando **crea** el aviso, en la misma transacción que bloquea la fila); solo «Descartar» la segunda.
- **Cómo se lee una fila resuelta** (`resolved_at` no nulo):

  | La fila tiene | Se resolvió porque |
  |---|---|
  | `registered_event_id` | «Registrar aviso» la registró y ese es su aviso (mientras exista: si se borra queda nulo) |
  | `discard_note` | se descartó desde la bandeja (la nota solo se lee por SQL) |
  | ninguna de las dos | ya existía el aviso de esa transacción (`ALREADY_RECORDED`) o la cerró a mano el SQL de la ola 2 |

- **Interfaz** (`/console/billing/pagoplux`, es/en con paridad): en «Avisos sin casar», un aviso registrado a mano ofrece «Vincular» y **«Anular registro»** (una confirmación sin campo de nota) y no «Descartar»; uno real conserva «Vincular» y «Descartar». En «Avisos con otro estado», **toda fila de cuarentena** (cualquier estado o motivo) ofrece «Descartar» (diálogo con nota obligatoria y, si es `PAGADO`, una advertencia fuerte: solo si el panel de PagoPlux confirma que **no** hubo cobro; si lo hubo, «Registrar aviso»); «Registrar aviso» sigue solo en la `PAGADO`; un aviso guardado no tiene acción. El diálogo de «Registrar aviso» ya no dice que no se corrige: dice que se comprueben el id y el importe dos veces y que un error se deshace con «Anular registro». Un backend que no manda `registered` se trata como «no registrado».

### R1: «Anular registro» borra y reabre; corregir es anular y registrar de nuevo

- Solo un aviso **abierto y sin casar** (`Event.registeredManually()` e `intent_id IS NULL`) que creó «Registrar aviso» desde una fila de cuarentena **enlazada** (`registered_event_id`, R9). Borra el aviso y **reabre su fila** (`resolved_at = NULL`, `registered_event_id = NULL`) en una sola transacción; la fila vuelve a salir fijada arriba con su fecha de recepción original y se puede registrar de nuevo con los datos correctos.
- **No hay edición en el sitio** del `id_transaccion` ni del importe: son la clave de idempotencia `(id_transaccion, PAGADO)` y lo que decide los pedidos candidatos.
- **Coste si estamos equivocados:** un clic más del operador por cada corrección.

### R2: sin enlace, 409 y la receta SQL de siempre

- Un aviso registrado cuya fila de origen no se encuentra (se registró con la imagen anterior a V63, que no guarda el enlace) **no se anula en la aplicación**: 409 (`NO_SOURCE`) y sigue valiendo la receta SQL de `docs/deploy.md` §54.9. Se espera que no haya ninguno en producción (PagoPlux está apagado). El aviso no se toca.
- **Coste si estamos equivocados:** un operador con un aviso sin enlace depende del SQL, como antes de esta ola.

### R3: «Descartar» no vale para un aviso registrado

- `PagoPluxEventStore.discard` rechaza un aviso abierto con la nota `REGISTRADO: …` (devuelve `false`; el servicio responde 409 y el aviso queda intacto y abierto). Cierra el camino que **envenenaba la transacción** (límite 9 del 0132). La interfaz ofrece «Anular registro» en su lugar; para cerrar sin cobro real: anular y después «Descartar» la fila.
- **Coste si estamos equivocados:** un clic más.

### R4: «Descartar» una fila de cuarentena

- Cualquier fila **sin resolver**, de cualquier estado (`PAGADO`, otro, nulo) y de cualquier motivo. Un único `UPDATE … SET resolved_at = now(), discard_note = :nota WHERE id = :id AND resolved_at IS NULL`: nunca crea un aviso ni toca pedidos. Si no actualizó nada, una lectura distingue 404 (no existe) de 409 (ya resuelta: dos operadores o un doble clic; no pisa la nota del primero).
- **Nota obligatoria**, el validador `clean` de la bandeja (1 a 500 caracteres, sin saltos de línea ni caracteres de control o de dirección), validada **antes de buscar la fila** (422 `note` aunque la fila no exista; el valor nunca vuelve). El almacén rechaza además una nota nula o vacía con `IllegalArgumentException` antes de ejecutar SQL (el `CHECK` admite nulo y la fila quedaría resuelta sin rastro); desde HTTP no se alcanza.
- **Coste si estamos equivocados:** si se descarta una `PAGADO` cuyo cobro sí existe, el dinero queda sin traza en el portal. El diálogo lo advierte, la auditoría guarda el id de la fila y la nota está en la tabla; se recupera por SQL (reabrir la fila, §54.9) y se registra.

### R5: una fila descartada no se registra

- Está resuelta, así que «Registrar aviso» responde 409 (`NOT_REGISTRABLE`), como con cualquier fila resuelta.
- **Coste si estamos equivocados:** registrar una fila descartada por error exige reabrirla por SQL.

### R6: la carrera con «Vincular»

- Anular y vincular se serializan en el bloqueo de la fila del aviso. `PagoPluxEventStore.link` devuelve `boolean` (`UPDATE … WHERE id = :id` afectó una fila) y `linkFromInbox` responde 404 si el aviso ya no existe cuando lo lee y 409 si una anulación lo borra entre esa lectura y el `link` (el `UPDATE` no afecta ninguna fila), **sin liquidar nunca desde un aviso borrado**. Si el vínculo gana, la anulación ve `intent_id` y responde 409 (`NOT_ANNULLABLE`).
- **Residual aceptado:** si la anulación gana **después** de `assignTransaction`, el pedido queda `CLAIMED` con su transacción (aparece en «Pedidos atascados»; «Enviar a revisión» y «Liberar» lo resuelven). No hay dinero en juego: no se liquidó nada.
- **Coste si estamos equivocados:** un pedido atascado más, que se resuelve con las acciones de la ola 2.

### R7: solo la fila que creó el aviso

- Anular reabre únicamente la fila enlazada. Las filas de reintentos resueltas como `ALREADY_RECORDED` siguen resueltas (son duplicados de la misma transacción y no guardan enlace).
- **Coste si estamos equivocados:** si una fila duplicada tuviera que volver a la lista, se reabre por SQL.

### R8: auditoría

- `pagoplux.inbox.annul` con `event=<id> quarantine=<id>` y `pagoplux.inbox.discard-quarantine` con `quarantine=<id>`; nunca la nota. El texto de la acción cabe (`platform_audit.action` es `text` sin tope). Solo se audita el éxito.
- **Coste si estamos equivocados:** un intento rechazado (404, 409, 422) no deja rastro en la auditoría, como «Vincular»; si hiciera falta saber quién lo intentó, habría que auditar también los rechazos.

### R9: V63

- Dos columnas aditivas y nulas (arriba). `ON DELETE SET NULL`: borrar el aviso (lo hace «Anular registro», y también la receta SQL) ni se bloquea por la fila ni la borra; solo se pierde el enlace, y por eso «Anular registro» reabre la fila **antes** de borrar (L2). Sin índice nuevo: la tabla solo crece con avisos autenticados ilegibles y la bandeja las lista con un escaneo filtrado; si crece, va con la retención en otra migración ([[backlog]]).
- **Coste si estamos equivocados:** una migración más si el volumen exigiera un índice.

### R10: orden de bloqueos

- Primero la fila de cuarentena y después el aviso (`FOR UPDATE` en ese orden), igual que `registerFromQuarantine`, para no cruzar bloqueos con un registro concurrente.
- **Coste si estamos equivocados:** ninguno de dinero; el orden contrario podría cruzar bloqueos con un registro concurrente y Postgres abortaría una de las dos transacciones (el operador reintenta).

### L1 a L5 (decisiones del controlador durante la ola)

- **L1:** `PagoPluxEventStore.link` pasa a devolver `boolean`; **solo `linkFromInbox` lo comprueba** (409 si es `false`, antes de liquidar nada). Los dos llamadores del casado automático (`SettlementService.process`: la constancia de un aviso que no es `PAGADO` y el casado del `PAGADO` con el pedido que reclamó su transacción o que el casado automático eligió) lo **ignoran**: el aviso que casan acaba de leerse y `process` sale antes de tocar un aviso registrado a mano (R1 del 0132). *Coste si es erróneo:* un `link` ignorado sobre un aviso borrado solo deja una constancia que no existe.
- **L2:** orden de las comprobaciones dentro de `annulRegistered`: (1) bloquear la fila de origen por `registered_event_id` (puede no haber); (2) bloquear el aviso (`NOT_FOUND` si no existe); (3) si no está abierto, sin pedido y registrado ⇒ `NOT_ANNULLABLE`; (4) si no hay fila de origen ⇒ `NO_SOURCE`; (5) **reabrir la fila antes de borrar el aviso** (el `ON DELETE SET NULL` borraría el enlace que dice qué fila reabrir) y borrar con un `DELETE` condicional que repite las condiciones (si no afecta una fila lanza `IllegalStateException` y se deshace la reapertura; con el aviso bloqueado no puede ocurrir). *Coste si es erróneo:* un código de desenlace distinto con el mismo 409.
- **L5:** dos anulaciones simultáneas del mismo aviso (dos operadores, un doble clic): la perdedora ve el aviso ya borrado y recibe **404, no 409**. Es veraz («el aviso ya no existe») y se acepta; el frontend trata 404 y 409 igual (cierra el diálogo y relee la bandeja). *Coste si es erróneo:* un código HTTP distinto para la segunda persona.

(L3 y L4 del controlador son de proceso, no de producto: el huérfano del cobro tardío de PayPal va **después** de esta ola con su propio plan, y los modelos de los implementadores y revisores. L6, la prueba intermitente que se arregló con una cadena exacta, está en [[aprendizajes]].)

## Límites conocidos

1. **Registrar con un `id_transaccion` que ya pertenece a otro aviso existente resuelve la fila como `created=false` (`ALREADY_RECORDED`) y no se puede deshacer en la aplicación:** la fila queda resuelta sin enlace ni nota (R7: no hay aviso suyo que anular) y el cobro real de esa fila no tiene aviso propio. El diálogo avisa («Esa transacción ya tenía un aviso…»). Se repara por SQL: reabrir la fila (receta de `docs/deploy.md` §54.9, que empieza por un paso obligatorio: mirar el aviso de esa transacción) y registrarla con el id correcto.
2. **`discard_note` solo se ve por SQL:** ni la API, ni la bandeja, ni la auditoría ni los logs la exponen (restricción global: es texto libre de una persona de la plataforma).
3. **Un aviso registrado sin enlace no se anula en la aplicación** (R2): los registrados con la imagen anterior a V63, en producción ninguno esperado, y los que se registren mientras corra la imagen anterior tras un retroceso. Se corrigen o anulan por SQL (§54.9).
4. **Una fila reabierta conserva su fecha de recepción original:** vuelve fijada arriba con la fecha vieja (no «ahora») y el tope de 100 no la pierde; el aviso que se registre de nuevo toma otra vez esa fecha como `paid_at` (R2 del 0132), así que los pedidos candidatos y su ventana no cambian.
5. **La perdedora de dos anulaciones simultáneas recibe 404** (L5), no 409.
6. **La marca del aviso registrado sigue siendo el prefijo de la nota** (`REGISTRADO: `; `M-T1-4` del backlog): un aviso registrado que se vinculó, acabó en `REVIEW` y se reabrió con «Liberar» ya no se reconoce como registrado, así que ni se anula (409) ni lo protege la guarda de «Descartar» (límite 2 del 0132); por eso, **tras «Liberar» no se usa «Descartar» sobre ese aviso** (`docs/deploy.md` §54.9, Procedimiento A). Una columna propia exigiría otra migración.
7. **Anular y vincular a la vez:** el residual de R6 (un pedido `CLAIMED` con su transacción) se resuelve con «Enviar a revisión» o «Liberar».
8. **«Descartar» una `PAGADO` con cobro real deja el dinero sin traza en el portal** (R4): la protección es el diálogo y la nota; la recuperación es por SQL.
9. **Retroceso a N-1 (`v2.15.0`):** la imagen anterior arranca y funciona con V63 (no usa `SELECT *`: nombra las columnas), pero (a) un aviso que registre queda **sin enlace** (límite 3); (b) **`rollback.sh` solo revierte el backend:** el Worker de administración conserva «Anular registro» y «Descartar» (fila), que contra N-1 darían 404, y como N-1 no manda `registered` el Worker ofrece «Descartar» sobre un aviso registrado, **que N-1 acepta y es definitivo** (límite 9 del 0132): tras un retroceso, devolver los Workers a lo que corría antes de `v2.16.0` (`wrangler rollback` de `aulasvirtuales-admin` a su versión anterior, o redesplegarlos desde la etiqueta **`v2.15.1`**, que es lo que producción tiene en los Workers: **no desde `v2.15.0`, que revertiría también la versión de rendimiento del frontend `v2.15.1`**) o no usar «Descartar» sobre un aviso con la nota `REGISTRADO:`; (c) las filas descartadas con esta versión están resueltas, así que N-1 no las lista. `rollback.sh` sigue admitido solo mientras no exista ninguna fila `PAGOPLUX` (§54.7).
10. **Siguen sin cierre las filas de cuarentena que nadie descarta ni registra:** no hay retención ni purga (backlog).
11. **Un registro con un id equivocado que coincide con OTRO cobro real puede tragarse el aviso de ese cobro:** si la persona registra un `id_transaccion` Y que pertenece a otro cobro real y PagoPlux entrega un aviso legible `(Y, PAGADO)` mientras ese registro sigue en pie, `WebhookService` lo deduplica (`insertIfAbsent` ya tiene la clave: 200, sin guardarse ni liquidar), y **anular borra el único aviso de Y sin que PagoPlux lo reenvíe** (ya recibió su 200): el pedido de ese pagador aparece en «Pedidos atascados» y solo se liquida por SQL. Raro, pero con dinero. La protección es del operador: **antes de anular, si el id equivocado coincide con un cobro del panel de PagoPlux, comprobar el pedido de esa transacción** (`docs/deploy.md` §54.9, Procedimiento A, paso 2 de «Corregir un aviso registrado»). *Coste si es erróneo:* un pagador que pagó sin acceso hasta que alguien repare el aviso por SQL.

## Lo que se queda fuera (espera a su propio plan o al sandbox)

- **El huérfano del cobro tardío de PayPal es la SIGUIENTE pieza**, con su propio plan (decisión del usuario, L3).
- I2 (importe distinto), I4 (colisión de `id_transaccion` entre entornos), I7 (reembolso manual y fin del acceso), I8 (script de tercero con sesión de administrador en el origen de la institución), M5 (conjunto de caracteres del `id_transaccion` en cuarentena), los reintentos sin fin de un `PAGADO` ilegible, la retención y los índices de la cuarentena, las métricas y alertas y todo el Plan 2.
- Tampoco: corregir un aviso registrado **en el sitio** (R1), reabrir una fila descartada desde la interfaz (se hace por SQL), una columna propia para la marca `REGISTRADO:` (límite 6) ni los menores que la revisión de cada tarea dejó parqueados (el controlador los reúne en [[backlog]] tras la revisión final de la ola).

## Alternativas descartadas

- **Editar el aviso registrado en el sitio (id e importe):** el `id_transaccion` es la clave de idempotencia (`UNIQUE (transaction_id, state)`) y el importe decide los candidatos; editarlos bajo un aviso abierto puede chocar con la clave, cambia datos que un «Vincular» en curso ya leyó y exige otra auditoría con valores. Anular y registrar de nuevo cuesta un clic más y mantiene una sola vía de entrada.
- **Que «Descartar» sobre un aviso registrado lo borre y reabra la fila (un solo botón):** el mismo botón significaría dos cosas opuestas según el dato (cerrar conservando el aviso, o borrarlo), y un Worker nuevo contra un backend viejo (o al revés) haría lo contrario de lo que dice. Se prefiere que «Descartar» rechace (R3) y que borrar sea una acción con nombre propio.
- **Una acción combinada «Anular y descartar»:** el caso «registré una fila sin cobro real» son dos acciones (anular, después descartar la fila); una sola ocultaría el estado intermedio, ensancharía la auditoría y complicaría el 4xx parcial. Cada acción se audita por separado con sus ids.
- **Borrar de verdad la fila de cuarentena al descartarla:** es el único rastro de un aviso autenticado que PagoPlux no reintentará; borrarla pierde la evidencia y la nota. La fila se conserva con `resolved_at` y `discard_note`; la retención es otra pieza.
- **Buscar la fila de origen por `(transaction_id, received_at)` o por la nota, sin columna:** el `id_transaccion` lo teclea una persona y puede diferir del de la fila, y cada reintento de PagoPlux es otra fila de la misma transacción; solo un enlace explícito (R9) dice **cuál** reabrir.
- **Reabrir todas las filas de la misma transacción al anular:** las filas de reintentos son duplicados que ya estaban resueltos (R7).
- **Devolver 409 también a la perdedora de dos anulaciones** (L5): exigiría cambiar el orden de bloqueos o leer dos veces; 404 es veraz y el coste es un código distinto.
- **Dejar todo en documentación:** la ola 2 ya lo hizo (P6) y el coste lo paga un operador con SQL manual y sin auditoría el día que se equivoca.

## Consecuencias

- **V63 aditiva**; `rollback.sh` solo mientras no haya filas `PAGOPLUX`, y con el comportamiento de N-1 del límite 9.
- **Operación:** el Procedimiento A de `docs/deploy.md` §54.9 pasa a «anular y volver a registrar» (el SQL de corrección queda solo para un aviso sin enlace) y el Procedimiento C a la acción «Descartar» (el SQL queda de respaldo y para reabrir una fila); §54.5 y §54.7 se actualizaron; el despliegue de la ola está en §54.10. Se cierran de paso dos menores de redacción de la ola 2 (el comentario SQL «el cobro ya se aplicó» y el punto (d) del retroceso afirmaban de más: una fila resuelta solo dice que se registró un aviso —que puede seguir abierto, vinculado y liquidado o descartado— o, desde esta ola, que la fila se descartó) y el Javadoc residual de `PlatformPagoPluxInboxController.otherStates` (cerrado en la tarea 2).
- **Pruebas** (según los informes de las tareas): backend, el almacén (33), el esquema (16), el servicio (41), el webhook (24) y la bandeja (47) en verde, más `ModularityTest`; frontend, `inbox-view` 57 pruebas y la suite completa (478 archivos, 5604 pruebas), lint, tipos y la paridad de i18n. Las pruebas de carrera usan un bloqueo sostenido por una conexión aparte y esperan en `pg_stat_activity` a que cada hilo esté bloqueado (no dependen de la suerte). La revisión de cada tarea dio «aprobada» sin críticos ni importantes. La revisión final de la rama dio «con arreglos» (0 críticos, 3 importantes de redacción y 7 menores) y una tanda final los cerró (2026-11-20): con ella, la bandeja del backend tiene 48 pruebas (una nueva fija el 400 de «Descartar» una fila sin cuerpo) y `inbox-view` 58 (una nueva para el aviso de una fila sin estado legible); backend (almacén, esquema, servicio y bandeja: 138) y frontend (`pagoplux`, lint, tipos y paridad de i18n) en verde.
- El sandbox no cambia: los puntos de `docs/deploy.md` §54.5 siguen igual; el §54.10 añade las comprobaciones de las dos acciones para staging.
- Quedan en [[backlog]] los seguimientos de la ola 2 que esta no toca y los de esta («PagoPlux, ola 3: seguimientos (2026-11-20)»), con las dos recomendaciones del revisor final: proteger «Descartar» por el enlace `registered_event_id` en vez del prefijo de la nota (cierra «Liberar y luego Descartar» para todo registro posterior a V63, sin migración) y un código de error propio para `NO_SOURCE`.

Relacionado: [[0132-pagoplux-reconciliacion-desde-la-bandeja]] · [[0131-pagoplux-cuarentena-y-pago-en-curso]] · [[0125-pagoplux-procesador-principal-junto-a-paypal]] · [[0009-integracion-pagoplux]] · [[pagoplux-estudio-de-integracion]] · [[backlog]] · [[estado-actual]] · [[aprendizajes]]
