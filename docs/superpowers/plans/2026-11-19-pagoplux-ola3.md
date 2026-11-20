# PagoPlux, ola 3 de correcciones: plan de implementación

> **Para agentes:** SUB-HABILIDAD OBLIGATORIA: usar `superpowers:subagent-driven-development` para ejecutar este plan tarea por tarea. Cada tarea: TDD (prueba que falla primero), commit propio.

**Meta:** cerrar las dos acciones de bandeja de **prioridad alta antes de habilitar PagoPlux en producción** que la ola 2 dejó mitigadas solo con documentación (ADR 0132, Ruling P6 y límites 8 a 10): «**Anular registro**» (deshace un aviso registrado a mano con el id o el importe equivocados y reabre su fila de cuarentena para volver a registrarla) y «**Descartar fila de cuarentena**» (cierra con nota una fila que no corresponde a un cobro real). Ninguna depende de las llaves del sandbox.

**Arquitectura:** cambios acotados sobre el módulo `cloud.aulasvirtuales.lms.pagoplux` (backend) y la bandeja del portal (frontend). Una migración **aditiva** (V63: dos columnas nulas en `pagoplux_rejected_notice`). El webhook, la liquidación y el casado automático no cambian. Una guarda en «Descartar» (un aviso registrado ya no se descarta) y una comprobación en «Vincular» (si el aviso desapareció, 409).

**Tecnología:** Spring Boot 4 / Java 21 / Flyway / Postgres con RLS / Testcontainers; Next 16 / React 19 / vitest / next-intl.

**Spec:** `docs/superpowers/specs/2026-11-18-pagoplux-diseno.md` (autoridad §4.5 y §8); decisiones de la ola 2: `memory/decisions/0132-pagoplux-reconciliacion-desde-la-bandeja.md` (límites 8, 9 y 10 y Ruling P6: el origen de esta ola); procedimiento actual del operador: `docs/deploy.md` §54.9; origen de cada punto: `memory/tasks/backlog.md`, grupo «PagoPlux, ola 2: seguimientos» (prioridad ALTA, I-1 e I-3).

**Fuera de alcance:** el huérfano del cobro tardío de PayPal (la siguiente pieza, con su propio plan), I2, I4, I7, I8, M5, los reintentos sin fin de un `PAGADO` ilegible, la retención e índices de la cuarentena, métricas y alertas, y el Plan 2. Tampoco «corregir en el sitio» un aviso registrado (R1: corregir es anular y registrar de nuevo) ni reabrir una fila descartada (se hace por SQL, `docs/deploy.md` §54.9).

## Global Constraints

- El navegador nunca es prueba de pago; solo un aviso `PAGADO` liquida. Ninguna acción nueva concede acceso: «Anular registro» y «Descartar fila» **solo cierran o deshacen** y nunca liquidan, acreditan ni tocan un pedido.
- Sin PII en logs, notas ni auditoría: `platform_audit` lleva solo ids y desenlace, **nunca la nota**. La nota del descarte es texto libre de una persona de la plataforma: se guarda en la tabla y solo se ve por SQL (no se expone en la API ni en la bandeja).
- Migración **aditiva** (`-- compat: additive` en la primera línea), siguiente número libre (`ls backend/src/main/resources/db/migration | sort -V | tail -1`; hoy V62 ⇒ **V63**; ningún otro worktree ni rama remota usa V63 a esta fecha). Tabla global, sin RLS. La imagen anterior (N-1 = `v2.15.0`) debe seguir funcionando con la tabla ya migrada.
- Rutas nuevas solo `PLATFORM_ADMIN`, con `actor()` exigiendo `Kind.PLATFORM` y el mismo cableado condicional de la bandeja.
- Frontend: i18n es/en con paridad; presupuesto de bundle ≤ 300 KB (la bandeja ya es perezosa; sin dependencias nuevas); componentes del sistema `@/components/ui`; el patrón de diálogo de nota que ya usan «Descartar» y «Enviar a revisión» (`NoteDialogContent`).
- Código y comentarios en español (convención del proyecto). No debilitar aserciones existentes.
- Commits en español, terminan con la línea `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`. Sin push ni merge.
- Comandos: backend `cd backend && ./mvnw -B test -Dtest='<Clases>'`; frontend con Node 24 (`export PATH="$HOME/.nvm/versions/node/v24.14.0/bin:$PATH"`) `cd frontend && pnpm test <ruta>`, `pnpm lint`, `pnpm typecheck`.

## Rulings (decisiones ya tomadas; no reabrir)

- **R1 («Anular registro» borra y reabre; corregir = anular y registrar de nuevo):** solo un aviso **abierto y sin casar** (`Event.registeredManually()` y `intent_id IS NULL`) creado por «Registrar aviso» desde una fila de cuarentena **enlazada** (`registered_event_id`, R9). Borra el aviso y **reabre su fila** (`resolved_at = NULL`, `registered_event_id = NULL`) en una sola transacción; la fila vuelve a salir fijada arriba con su fecha original y se puede registrar de nuevo con los datos correctos. No hay edición en el sitio del `id_transaccion` ni del importe: son la clave de idempotencia. Si es erróneo, cuesta un clic más.
- **R2 (sin enlace, 409):** un aviso registrado cuya fila de origen no se puede encontrar (se registró con la imagen anterior a V63, que no guarda el enlace) **no se anula en la aplicación**: 409 y sigue valiendo la receta SQL de `docs/deploy.md` §54.9. Esperado: ninguno en producción (PagoPlux está apagado). Una fila resuelta por `ALREADY_RECORDED` tampoco se reabre al anular el aviso que ya existía (R7).
- **R3 («Descartar» no vale para un aviso registrado):** `PagoPluxEventStore.discard` rechaza un aviso abierto con la nota `REGISTRADO: …` (el servicio responde 409). Cierra el camino que **envenenaba la transacción** (ADR 0132, límite 9). La interfaz ofrece «Anular registro» en su lugar; para cerrar sin cobro real: anular y después «Descartar fila». Si es erróneo, un clic más.
- **R4 («Descartar fila de cuarentena»):** cualquier fila **sin resolver**, de cualquier estado (`PAGADO`, otro, nulo) y de cualquier motivo (incluido `UNKNOWN`). Un único `UPDATE … SET resolved_at = now(), discard_note = :nota WHERE id = :id AND resolved_at IS NULL`: nunca crea un aviso ni toca pedidos. Nota obligatoria (el validador `clean` de la bandeja). 404 si la fila no existe; 409 si ya estaba resuelta (dos operadores o doble clic: el segundo recibe 409). La validación de la nota va **antes** de buscar la fila (422 aunque no exista). Si es erróneo (se descarta una `PAGADO` cuyo cobro sí existe), el dinero queda sin traza: el diálogo lo advierte, la auditoría guarda el id y la recuperación es por SQL.
- **R5 (una fila descartada no se registra):** está resuelta, así que «Registrar aviso» responde 409 (`NOT_REGISTRABLE`), como hoy.
- **R6 (carrera con «Vincular»):** anular y vincular se serializan en el bloqueo de la fila del aviso. `PagoPluxEventStore.link` devuelve `boolean` (`UPDATE … WHERE id = :id` afectó una fila) y `linkFromInbox` responde 409 si el aviso ya no existe, **sin liquidar nunca desde un aviso borrado**. Residual aceptado: si la anulación gana después de `assignTransaction`, el pedido queda `CLAIMED` con su transacción (aparece en «Pedidos atascados»; «Enviar a revisión» y «Liberar» lo resuelven). Si el vínculo gana, la anulación ve `intent_id` y responde 409.
- **R7 (solo la fila que creó el aviso):** anular reabre únicamente la fila enlazada. Las filas de reintentos resueltas como `ALREADY_RECORDED` siguen resueltas (son duplicados de la misma transacción).
- **R8 (auditoría):** `pagoplux.inbox.annul` con `event=<id> quarantine=<id>` y `pagoplux.inbox.discard-quarantine` con `quarantine=<id>`; nunca la nota. Un 4xx sale antes de tocar nada y no se audita (como «Vincular»).
- **R9 (V63):** `ALTER TABLE pagoplux_rejected_notice ADD COLUMN registered_event_id uuid REFERENCES pagoplux_event(id) ON DELETE SET NULL` y `ADD COLUMN discard_note text CHECK (discard_note IS NULL OR length(discard_note) BETWEEN 1 AND 500)`. Cómo se lee una fila resuelta: con `registered_event_id` ⇒ la registró «Registrar aviso»; con `discard_note` ⇒ se descartó; sin ninguno ⇒ ya existía el aviso (`ALREADY_RECORDED`) o la cerró el SQL de la ola 2. Sin índice nuevo.
- **R10 (orden de bloqueos):** primero la fila de cuarentena y después el aviso, como `registerFromQuarantine` (`FOR UPDATE` en ese orden), para no cruzar bloqueos con un registro concurrente.

## Review Focus

- Dos operadores (o un doble clic): anular el mismo aviso ⇒ exactamente una anulación y el segundo recibe 404 (el aviso ya no existe, L5); descartar la misma fila ⇒ exactamente un descarte y el segundo 409 (ya resuelta). Anular y vincular a la vez ⇒ o el aviso se borra y el vínculo da 409, o el vínculo gana y la anulación da 409; nunca una liquidación desde un aviso borrado.
- Registrar con un id equivocado, anular y volver a registrar con el correcto: el aviso viejo no existe, el nuevo sí, la fila queda resuelta una sola vez y la clave `(id_transaccion, PAGADO)` equivocada queda libre (un aviso real posterior de esa transacción se guarda y se casa con normalidad).
- «Descartar» sobre un aviso registrado: 409 y el aviso queda intacto y abierto. «Anular» sobre un aviso vinculado, cerrado, real (del webhook, con `client_id_hash`) o sin fila de origen: 409 y el aviso sigue intacto.
- Una fila de cuarentena descartada sale de la lista y de su conteo, no se puede registrar ni descartar de nuevo, y su nota no aparece en la API, la auditoría ni los logs. Una fila con estado nulo y una con motivo `UNKNOWN` se pueden descartar.
- Tras anular, la fila reaparece fijada arriba con su fecha de recepción original (no «ahora») y el tope de 100 no la pierde.
- Datos tecleados: nota vacía, de 501 o con caracteres de control ⇒ 422 `note` antes de mirar la fila; la anulación no lleva cuerpo.

## Task 1: V63 y el almacén (anular, descartar fila, enlace)

**Files:**
- Create: `backend/src/main/resources/db/migration/V63__pagoplux_rejected_notice_links_and_discards.sql` (R9; `-- compat: additive` primera línea; comentario con el porqué, la lectura de una fila resuelta y la nota de N-1).
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/pagoplux/internal/PagoPluxEventStore.java`.
- Test: `PagoPluxEventStoreTest` y la prueba de esquema/migraciones que ya cubra V61/V62 (ubicar el nombre real).

**Interfaces:**
- Produces: `registerFromQuarantine` guarda `registered_event_id` cuando devuelve `REGISTERED` (no en `ALREADY_RECORDED`); `public enum AnnulOutcome { ANNULLED, NOT_FOUND, NOT_ANNULLABLE, NO_SOURCE }`; `public record Annulment(AnnulOutcome outcome, UUID quarantineId)` (el id de la fila reabierta, solo con `ANNULLED`); `@Transactional(propagation = REQUIRES_NEW) public Annulment annulRegistered(UUID eventId)` (R1, R2, R7, R10); `public enum QuarantineDiscard { DISCARDED, NOT_FOUND, ALREADY_RESOLVED }`; `@Transactional(propagation = REQUIRES_NEW) public QuarantineDiscard discardQuarantine(UUID quarantineId, String note)` (R4: una sola sentencia condicional; si no actualizó, una lectura distingue `NOT_FOUND` de `ALREADY_RESOLVED`); `discard(UUID, String)` rechaza un aviso abierto con la nota `REGISTRADO: ` (R3; devuelve `false` como hoy); `@Transactional(propagation = REQUIRES_NEW) public boolean link(UUID eventId, UUID intentId)` devuelve si afectó una fila (R6; actualizar el único llamador y cualquier otro que `grep` encuentre).

- [ ] **Step 1: pruebas que fallan** (`PagoPluxEventStoreTest`, con Testcontainers como las existentes)
  - `registerRecordsTheLinkToItsSourceRowOnlyWhenItCreatesTheNotice` (`REGISTERED` ⇒ `registered_event_id` = el aviso; `ALREADY_RECORDED` ⇒ nulo).
  - `annulDeletesTheOpenRegisteredNoticeAndReopensItsSourceRow` (el aviso ya no existe: `byId` y `byTransaction` vacíos; la fila sin `resolved_at` ni enlace, es la primera de `quarantined(…)` con su `received_at` original; registrar de nuevo con otro id y otro importe crea un aviso nuevo y resuelve la fila).
  - `annulIsRefusedForNoticesThatAreLinkedClosedOrNotRegistered` (un aviso con `intent_id`; uno cerrado, p. ej. con `processed_at`; uno real del webhook con `client_id_hash`: `NOT_ANNULLABLE` y la fila de cada uno intacta) y `annulOfAnUnknownNoticeIsNotFound`.
  - `annulWithoutALinkedSourceRowIsRefusedAndKeepsTheNotice` (aviso con nota `REGISTRADO: ` insertado sin fila enlazada ⇒ `NO_SOURCE`, el aviso sigue ahí).
  - `annulDoesNotReopenARowResolvedAsAlreadyRecorded` (la fila B de un reintento de la misma transacción sigue resuelta tras anular el aviso creado por A).
  - `annulAndLinkRaceHasASingleWinner` (dos hilos con compuerta: `annulRegistered` contra `link`; o `ANNULLED` y `link == false`, o `link == true` y `NOT_ANNULLABLE`, nunca ambos ni un aviso con `intent_id` y la fila reabierta).
  - `discardQuarantineClosesAnyUnresolvedRowKeepingTheNote` (`PAGADO`, otro estado, estado nulo; `discard_note` guardada; sale de `quarantined`; `registerFromQuarantine` sobre ella da `NOT_REGISTRABLE`; descartar otra vez da `ALREADY_RESOLVED`; id inexistente `NOT_FOUND`) y `twoConcurrentDiscardsOfTheSameRowCloseItOnce`.
  - `discardRefusesAnOpenRegisteredNoticeButStillClosesAnOrdinaryOne` (R3) y `linkReturnsFalseForAMissingNotice`.
  - Esquema: las dos columnas existen y son nulas por defecto; las filas de V61/V62 siguen leyéndose; borrar un aviso enlazado deja `registered_event_id` nulo (`ON DELETE SET NULL`); `discard_note` vacía o de 501 caracteres la rechaza el `CHECK`.
- [ ] **Step 2: implementar** según las interfaces y R1 a R10: `annulRegistered` en una transacción: bloquea la fila de origen (`WHERE registered_event_id = :event FOR UPDATE`), después el aviso (`FOR UPDATE`), comprueba que sigue abierto, sin pedido y registrado, reabre la fila **antes** de borrar el aviso (el `ON DELETE SET NULL` borraría el enlace) y borra con un `DELETE` condicional.
- [ ] **Step 3: verificar** — `./mvnw -B test -Dtest='PagoPluxEventStoreTest,<prueba de esquema>,SettlementServiceTest,PagoPluxWebhookTest'` ⇒ verde (el webhook y la liquidación no deben cambiar).
- [ ] **Step 4: commit** — `feat(pagoplux): anular un aviso registrado y descartar una fila de cuarentena en el almacén (V63, aditiva)`

## Task 2: Servicio, endpoints y auditoría (backend)

**Files:**
- Modify: `internal/SettlementService.java`, `internal/web/PlatformPagoPluxInboxController.java`, `internal/web/PagoPluxInboxDtos.java` (`UnmatchedEvent.registered`, de `e.registeredManually()`, para que la interfaz no tenga que leer el prefijo de la nota; el comentario de `OtherStateNotice` y `InboxView` ya no dice que lo guardado es solo lectura sin matiz).
- Test: `SettlementServiceTest`, `PlatformPagoPluxInboxControllerTest`.

**Interfaces:**
- Consumes: Task 1.
- Produces (servicio): `public Annulment annulRegisteredFromInbox(UUID eventId, UUID actor)` (404 con `NOT_FOUND`; 409 con `NOT_ANNULLABLE` y `NO_SOURCE`; el log lleva solo ids); `public void discardQuarantineFromInbox(UUID quarantineId, String note, UUID actor)` (404 / 409 según `QuarantineDiscard`; sin la nota en el log); `linkFromInbox` responde 409 si `events.link` devuelve `false`, antes de liquidar (R6).
- Produces (HTTP): `POST /api/platform/pagoplux/inbox/events/{eventId}/annul` sin cuerpo, 200 sin cuerpo, auditoría `pagoplux.inbox.annul` con `event=<id> quarantine=<id>`; `POST /api/platform/pagoplux/inbox/quarantine/{quarantineId}/discard` con `DiscardBody(note)`, 200 sin cuerpo, auditoría `pagoplux.inbox.discard-quarantine` con `quarantine=<id>`; 422 con `field=note` antes de buscar la fila (R4).

- [ ] **Step 1: pruebas que fallan**
  - `SettlementServiceTest`: `linkingANoticeThatWasAnnulledMeanwhileIsAConflictAndSettlesNothing` (el pedido no pasa a `PAID` ni se crea `billing_payment`); `discardFromInboxRefusesARegisteredNotice` (409, el aviso sigue abierto); `annulRegisteredFromInbox` 404 / 409.
  - `PlatformPagoPluxInboxControllerTest`: `annulDeletesTheNoticeReopensTheRowAndAuditsOnlyIds`; `annulIs404ForAnUnknownNoticeAnd409ForOneThatIsLinkedRealOrWithoutASourceRow`; `annulRequiresAPlatformPrincipal`; `discardQuarantineClosesTheRowAndNeverAuditsTheNote` (la nota está en `discard_note` y no en `platform_audit`); `discardQuarantineValidatesTheNoteBeforeLookingUpTheRow` (vacía, 501, control ⇒ 422 `note` aunque la fila no exista); `discardQuarantineIs404ForAnUnknownRowAnd409ForAResolvedOne`; `aDiscardedRowLeavesTheOtherStatesList`; `theEventsListFlagsRegisteredNotices` (`registered=true` solo en los registrados abiertos); `discardOfARegisteredNoticeThroughTheOldEndpointIs409`; `anAnnulledRowComesBackPinnedAtTheTop`.
- [ ] **Step 2: implementar** según las interfaces; corregir de paso el Javadoc residual de `PlatformPagoPluxInboxController.otherStates` (hoy dice «solo lectura» para una lista que ya tiene «Registrar aviso», y ahora también «Descartar») y el de la clase.
- [ ] **Step 3: verificar** — `./mvnw -B test -Dtest='SettlementServiceTest,PlatformPagoPluxInboxControllerTest,PagoPluxEventStoreTest,PagoPluxWebhookTest'` ⇒ verde.
- [ ] **Step 4: commit** — `feat(pagoplux): endpoints «Anular registro» y «Descartar fila de cuarentena» con auditoría por ids`

## Task 3: Bandeja del portal (frontend)

**Files:**
- Modify: `frontend/src/lib/platform-pagoplux/types.ts`, `api.ts`, `hooks.ts`, `frontend/src/app/platform/console/billing/pagoplux/inbox-view.tsx`, los archivos de mensajes es/en (espacio de la bandeja; ubicar los reales).
- Test: `frontend/src/app/platform/console/billing/pagoplux/inbox-view.test.tsx`.

**Interfaces:**
- Consumes: los endpoints de la tarea 2.
- Produces: `UnmatchedEvent.registered: boolean`; `platformPagoPluxApi.discardQuarantineNotice(noticeId, note)` y `.annulRegisteredNotice(eventId)`; hooks `useDiscardQuarantineNotice` y `useAnnulRegisteredNotice` (releen la bandeja al terminar bien, como `useRegisterQuarantineNotice`).

- [ ] **Step 1: pruebas que fallan** (en `inbox-view.test.tsx`)
  - `showsDiscardOnEveryQuarantineRowButNotOnStoredNotices` («Descartar» en cada fila `QUARANTINE`, también sin estado o `UNKNOWN`; ni en los avisos guardados con otro estado).
  - `discardQuarantineDialogPostsTheTrimmedNoteAndRefreshes` (toast de éxito; la fila sale al releer) y `discardQuarantineValidatesTheNoteBeforeCalling` (vacía o de más de 500 ⇒ mensaje y sin llamada).
  - `discardOfAPaidQuarantineRowShowsTheStrongWarning` (el texto dice que solo se descarta si el panel de PagoPlux confirma que **no** hubo cobro, y que si lo hubo se usa «Registrar aviso»; una fila no `PAGADO` muestra el texto corto).
  - `discardQuarantineConflictAndNotFoundCloseAndRefresh` (409 y 404: mensaje en el diálogo y la bandeja se relee).
  - `registeredUnmatchedNoticesOfferAnnulInsteadOfDiscard` («Anular registro» y «Vincular a pedido», sin «Descartar»; un aviso no registrado conserva «Descartar»).
  - `annulConfirmsThenCallsTheApiAndRefreshes` (diálogo de confirmación sin campo de nota, con el texto de que el aviso se borra, la fila vuelve a «Avisos con otro estado» y se puede registrar de nuevo con los datos correctos) y `annulConflictClosesAndRefreshes`.
  - `theRegisterDialogNoLongerSaysNoticesCannotBeCorrected` (el aviso del diálogo «Registrar aviso» cambia: comprobar id e importe dos veces, y que un registro equivocado se deshace con «Anular registro»).
- [ ] **Step 2: implementar** con el patrón de diálogo que ya usan «Descartar» y «Enviar a revisión» (el estado se reinicia al abrir; Escape y clic fuera bloqueados mientras envía; el foco vuelve al botón que abrió). Para la anulación, un diálogo de confirmación sin campo de nota. Textos es/en con paridad. Si `inbox-view.tsx` pasa de ≈ 750 líneas, extraer los diálogos a un archivo hermano.
- [ ] **Step 3: verificar** — `pnpm test src/app/platform/console/billing/pagoplux`, `pnpm lint`, `pnpm typecheck` ⇒ verde (y la prueba de paridad de i18n del repositorio).
- [ ] **Step 4: commit** — `feat(pagoplux): «Anular registro» y «Descartar» fila de cuarentena en la bandeja del portal`

## Task 4: Documentación y memoria

**Files:**
- Modify: `docs/deploy.md` (§54.9: Procedimiento A, la receta de corrección por SQL pasa a ser «anular y volver a registrar»; Procedimiento C pasa a la acción «Descartar» con el SQL solo de respaldo; los límites 8, 9 y 10; §54.5 y §54.7: las acciones nuevas, el retroceso a N-1 con V63; la cabecera de §54 con V63 y el despliegue), `CHANGELOG.md` (sección de la próxima versión; ver `CONTRIBUTING.md`: funciones nuevas y migración aditiva ⇒ **Y**, `v2.16.0`), `memory/decisions/0133-pagoplux-anular-registro-y-descartar-cuarentena.md` (ADR nuevo, `tipo: adr`, con R1 a R10, las alternativas descartadas y los límites), `memory/decisions/README.md`, `memory/00-index.md`, `memory/context/estado-actual.md`, `memory/tasks/backlog.md` (marcar hechos «Corregir/anular aviso registrado» y «Descartar fila de cuarentena»), `memory/tasks/0009-integracion-pagoplux.md`, `memory/knowledge/aprendizajes.md`.
- Y dos menores de redacción que ya están en el backlog y viven en los mismos textos: el comentario SQL del Procedimiento C («si hay una fila con `resolved_at` no nulo, el cobro ya se aplicó») y el punto (d) del retroceso («N-1 no sabe que ya se aplicaron») afirman de más: una fila resuelta solo dice que se registró un aviso, que puede seguir abierto, vinculado y liquidado o descartado; la instrucción segura es «ya se registró: mirar el aviso y el pedido de esa transacción antes de actuar».

**Interfaces:** consume los nombres, rutas y auditoría de las tareas 1 a 3 (no inventar otros).

- [ ] **Step 1: escribir** los textos con wikilinks `[[ ]]`, las properties (`tipo`, `estado`, `fecha`, `tags`) y la skill obsidian-markdown. El ADR explica el porqué de cada ruling y el coste si es erróneo, como el 0132.
- [ ] **Step 2: verificar** que cada ruta, nombre de acción, columna y mensaje que citan los docs existe en el código (`grep`), que no quedan frases que digan que un aviso registrado «no se puede corregir» o que una fila de cuarentena «no se puede descartar» sin matiz, y que el índice y el README de decisiones listan el ADR 0133.
- [ ] **Step 3: commit** — `docs(pagoplux): ola 3 (anular registro y descartar fila de cuarentena): deploy §54.9, ADR 0133 y memoria`
