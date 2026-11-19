# PagoPlux, ola 2 de correcciones: plan de implementación

> **Para agentes:** SUB-HABILIDAD OBLIGATORIA: usar `superpowers:subagent-driven-development` para ejecutar este plan tarea por tarea. Cada tarea: TDD (prueba que falla primero), commit propio.

**Meta:** cerrar lo que la ola 1 dejó como «antes de habilitar PagoPlux en producción» y que **no** depende de las llaves del sandbox: dos acciones de bandeja («Registrar aviso» sobre una fila de cuarentena `PAGADO` y «Enviar a revisión» para un pedido `CLAIMED` atascado), fijar arriba los avisos en cuarentena `PAGADO` (M6) y cuatro menores baratos (nombre del establecimiento vacío tras sanear, correo alterado por el saneado, caracteres Unicode de formato, lectura tolerante del motivo de cuarentena).

**Arquitectura:** cambios acotados sobre el módulo `cloud.aulasvirtuales.lms.pagoplux` (backend) y la bandeja del portal (frontend). Una migración **aditiva** (V62: `resolved_at` en `pagoplux_rejected_notice`). El webhook, la liquidación y el casado automático no cambian salvo una guarda (Ruling R1).

**Tecnología:** Spring Boot 4 / Java 21 / Flyway / Postgres con RLS / Testcontainers; Next 16 / React 19 / vitest / next-intl.

**Spec:** `docs/superpowers/specs/2026-11-18-pagoplux-diseno.md` (autoridad §4.5 y §8); plan anterior: `docs/superpowers/plans/2026-11-19-pagoplux-ola1.md`; decisiones de la ola 1: `memory/decisions/0131-pagoplux-cuarentena-y-pago-en-curso.md`; origen de cada punto: `memory/tasks/backlog.md`, grupo «PagoPlux, ola 1: seguimientos» (prioridad ALTA, M6 y «Datos del pagador»).

**Fuera de alcance (esperan las llaves del sandbox o una decisión):** I2 (importe distinto), I4 (colisión de `id_transaccion` entre entornos), I7 (reembolso manual y fin del acceso), I8 (script de tercero con sesión de administrador), M5 (conjunto de caracteres del `id_transaccion` en cuarentena), reintentos sin fin de un `PAGADO` ilegible, retención e índices de la cuarentena, métricas y alertas, y todo el Plan 2.

## Global Constraints

- El navegador nunca es prueba de pago; solo un aviso `PAGADO` liquida. Ninguna acción nueva concede acceso por sí sola: «Registrar aviso» solo **crea un aviso sin casar**; liquidar sigue exigiendo «Vincular a pedido».
- Sin PII en logs, notas ni auditoría: la auditoría (`platform_audit`) lleva solo ids y desenlace, **nunca la nota ni importes**; los valores que vienen del procesador se sanean (`[A-Za-z0-9_ -]`, tope de longitud) antes de registrarse.
- Migración **aditiva** (`-- compat: additive` en la primera línea), siguiente número libre (`ls backend/src/main/resources/db/migration | sort -V | tail -1`; hoy V61 ⇒ **V62**). Tabla global, sin RLS, como `pagoplux_rejected_notice` (V61). La imagen anterior (N-1) debe seguir funcionando con la tabla ya migrada.
- Todas las rutas nuevas son solo `PLATFORM_ADMIN` con `actor()` exigiendo `Kind.PLATFORM`, con el mismo cableado condicional que la bandeja actual.
- Frontend: i18n es/en con paridad; presupuesto de bundle ≤ 300 KB (la bandeja ya se carga de forma perezosa; sin dependencias nuevas); componentes del sistema `@/components/ui`.
- Código y comentarios en español (convención del proyecto). No debilitar aserciones existentes.
- Commits en español, terminan con la línea `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`. Sin push ni merge.
- Comandos: backend `cd backend && ./mvnw -B test -Dtest='<Clases>'`; frontend con Node 24 (`export PATH="$HOME/.nvm/versions/node/v24.14.0/bin:$PATH"`) `cd frontend && pnpm test <ruta>`, `pnpm lint`, `pnpm typecheck`.

## Rulings (decisiones ya tomadas; no reabrir)

- **R1 («Registrar aviso» no se auto-liquida):** el aviso que crea la acción lleva la nota `REGISTRADO: <nota>` (prefijo `PagoPluxEventStore.REGISTERED_PREFIX`) y `SettlementService.process` **lo ignora mientras siga abierto**: sin `clientID` no hay cómo comprobar la identificación, y el reintento programado o un reclamo posterior lo dejarían en `REVIEW` o liquidarían a un pedido que reclamó la transacción sin que una persona lo vea. Solo «Vincular a pedido» lo liquida (esa vía no exige identificación: la decide el superadministrador). El pedido que ya reclamó esa transacción sale entre los candidatos (`LINKABLE` admite `transaction_id = :tx`). Si es erróneo, cuesta un clic más del operador.
- **R2 (`paid_at`):** el aviso registrado toma como `paid_at` la hora de recepción de la fila de cuarentena (la mejor aproximación del pago); `received_at` es ahora.
- **R3 (ya registrado):** si ya existe un aviso `(id_transaccion, PAGADO)`, **no se duplica**: la fila de cuarentena se resuelve igualmente, la respuesta es 200 con `created=false` y el `eventId` del aviso existente. Una fila sin resolver con un pago ya contabilizado ensuciaría la lista fijada arriba (M6).
- **R4 (qué se puede registrar):** solo una fila de cuarentena **sin resolver** cuyo `state` sea `PAGADO`. Otra cosa: 409; fila inexistente: 404. Dos operadores a la vez: el segundo recibe 409 (la fila se bloquea con `FOR UPDATE` y se resuelve en la misma transacción que crea el aviso).
- **R5 (datos que teclea el operador):** `transactionId` con `TransactionIds.normalize` y sin caracteres de control ni de formato Unicode; `amountCents` entero de 1 a `Integer.MAX_VALUE`; `note` con el validador `clean` de la bandeja (1..500). 422 con la propiedad `field` (`transactionId`, `amountCents`, `note`), nunca el valor.
- **R6 («Enviar a revisión»):** solo un pedido `CLAIMED` **reclamado hace más de `app.pagoplux.stuck-claimed-after`** (la misma condición con que aparece en «atascados»), con `UPDATE … WHERE status = 'CLAIMED'`: nunca degrada un `SETTLING` o `PAID` (409). Conserva la transacción (un aviso `PAGADO` posterior aún lo liquida: `startSettling` admite `REVIEW`). La nota va en `payment_intent.note` como `REVISIÓN MANUAL: <nota>`; esa nota no llega al navegador del pagador (la vista pública de estado no la incluye).
- **R7 (orden M6):** en «Avisos con otro estado» van **primero** las filas de cuarentena con `state = PAGADO` sin resolver (la más reciente primero) y después el resto, la más reciente primero; el tope de 100 recorta desde el final. La consulta de cuarentena ya trae esas filas primero para que el tope por fuente no las pierda.
- **R8 (resueltas):** las filas con `resolved_at` salen de la lista y de su conteo; la tabla las conserva.
- **R9 (correo):** el correo del pagador **no se corrige en silencio**: si el saneado difiere del valor recortado (quitó o cortó algo), 422 `payer.email`.
- **R10 (`Reason.UNKNOWN`):** el enum gana `UNKNOWN`, **solo de lectura** (un motivo desconocido en la tabla); `quarantine(UNKNOWN, …)` lanza `IllegalArgumentException` y la tabla no lo admite (su `CHECK` no cambia).

## Review Focus

- Dos operadores registran la misma fila de cuarentena a la vez, o el mismo operador hace doble clic: exactamente un aviso, el segundo recibe 409.
- Registrar con un `id_transaccion` que ya tiene aviso `PAGADO` (la primera entrega sí llegó): sin duplicado, fila resuelta, 200 `created=false`.
- Aviso registrado cuyo `id_transaccion` ya reclamó un pedido `CLAIMED`: ni `retryStuck` ni un reclamo repetido lo liquidan ni mandan el pedido a `REVIEW`; sale entre los candidatos y «Vincular» lo liquida con el importe revalidado.
- «Enviar a revisión» mientras el aviso real llega y el pedido pasa a `SETTLING`/`PAID`: 409, el pedido no retrocede.
- 150 filas de cuarentena con un `PAGADO` antiguo: sigue dentro de las 100 y arriba. Una fila con `state` nulo no se confunde con `PAGADO` al ordenar (`NULL` ordena primero en `DESC`).
- Datos del pagador: `o&brien@x.com` ⇒ 422 `payer.email` (antes llegaba como `obrien@…`); `Ana​Pérez` ⇒ el nombre queda `AnaPérez` sin el carácter invisible; establecimiento `&&&` ⇒ la configuración no queda «lista».

## Task 1: V62 y «Registrar aviso» (backend)

**Files:**
- Create: `backend/src/main/resources/db/migration/V62__pagoplux_rejected_notice_resolved.sql` (`ALTER TABLE pagoplux_rejected_notice ADD COLUMN resolved_at timestamptz;` más un índice parcial por `received_at DESC WHERE resolved_at IS NULL` si el plan de consulta lo justifica; `-- compat: additive`).
- Modify: `internal/PagoPluxEventStore.java`, `internal/SettlementService.java`, `internal/web/PlatformPagoPluxInboxController.java`, `internal/web/PagoPluxInboxDtos.java`.
- Test: `PagoPluxEventStoreTest`, `SettlementServiceTest`, `PlatformPagoPluxInboxControllerTest`, `PagoPluxSchemaTest` (o la prueba de migraciones que ya cubra V61).

**Interfaces:**
- Produces (store): `public static final String REGISTERED_PREFIX = "REGISTRADO: "`; `public enum RegisterOutcome { REGISTERED, ALREADY_RECORDED, NOT_FOUND, NOT_REGISTRABLE }`; `public record Registration(RegisterOutcome outcome, UUID eventId)`; `@Transactional(propagation = REQUIRES_NEW) public Registration registerFromQuarantine(UUID quarantineId, String transactionId, int amountCents, String note)`; en `Event`, `public boolean registeredManually()` (`processedAt == null` y la nota empieza por el prefijo).
- Produces (servicio): `public Registration registerFromQuarantine(UUID quarantineId, String transactionId, int amountCents, String note, UUID actor)`: 404 `NOT_FOUND` / 409 `CONFLICT` según `NOT_FOUND` / `NOT_REGISTRABLE`; registra en el log solo ids.
- Produces (HTTP): `POST /api/platform/pagoplux/inbox/quarantine/{id}/register` con cuerpo `RegisterBody(String transactionId, Integer amountCents, String note)`; respuesta `RegisterResult(UUID eventId, boolean created)`; auditoría `pagoplux.inbox.register` con `quarantine=<id> event=<id> created=<bool>`.

- [ ] **Step 1: pruebas que fallan**
  - `PagoPluxEventStoreTest`: `registerFromQuarantineCreatesAnOpenUnmatchedPaidNoticeAndResolvesTheRow` (aviso `PAGADO`, importe y `id_transaccion` tecleados, `intent_id` y `processed_at` nulos, `client_id_hash` nulo, nota con el prefijo, `paid_at` = recepción de la fila, fila con `resolved_at`); `registerIsRefusedForAResolvedRowOrOneWhoseStateIsNotPaid` (incluye `state` nulo); `registerWithAnExistingPaidNoticeDoesNotDuplicateAndStillResolvesTheRow` (`ALREADY_RECORDED` con el id existente); `twoConcurrentRegistrationsOfTheSameRowCreateOneNotice` (dos hilos; uno `REGISTERED`, el otro `NOT_REGISTRABLE`).
  - `SettlementServiceTest`: `aRegisteredNoticeIsNeverProcessedAutomatically` (con un pedido `CLAIMED` que ya reclamó esa transacción: `onEvent`, `retryStuck` y un reclamo repetido no lo tocan; el pedido sigue `CLAIMED`, el aviso abierto); `linkingARegisteredNoticeSettlesTheClaimingOrderWithoutIdentification` (`linkFromInbox` ⇒ `PAID`, el aviso cerrado).
  - `PlatformPagoPluxInboxControllerTest`: `registerCreatesTheNoticeAndAuditsOnlyIds` (200, `created=true`; la fila de auditoría no contiene la nota ni el importe); `registerValidationsAre422WithTheFieldName` (`transactionId` en blanco o con carácter de control, `amountCents` 0, negativo o ausente, `note` vacía o de 501); `registerOfAnUnknownRowIs404AndOfAResolvedOrNonPaidOneIs409`; `registerRequiresAPlatformPrincipal`; la fila registrada sale del apartado «otro estado» y el aviso aparece en `events` con sus candidatos.
  - Prueba de migración: la columna existe, es nula por defecto y las filas de V61 siguen leyéndose.
- [ ] **Step 2: implementar** — `registerFromQuarantine` en una sola transacción: `SELECT … FROM pagoplux_rejected_notice WHERE id = :id FOR UPDATE`; decide `NOT_FOUND` / `NOT_REGISTRABLE` (R4); inserta con `ON CONFLICT (transaction_id, state) DO NOTHING`; si no insertó, lee el id existente (`ALREADY_RECORDED`); en ambos casos marca `resolved_at = now()`. `SettlementService.process` empieza con `if (e.registeredManually()) return;` (R1, con el porqué en un comentario). El controlador valida R5 antes de llamar y reutiliza `clean` para la nota (extraer el rechazo de caracteres de control/formato a un método común).
- [ ] **Step 3: verificar** — `./mvnw -B test -Dtest='PagoPluxEventStoreTest,SettlementServiceTest,PlatformPagoPluxInboxControllerTest,PagoPluxSchemaTest,PagoPluxWebhookTest'` ⇒ verde (el webhook no debe cambiar).
- [ ] **Step 4: commit** — `feat(pagoplux): «Registrar aviso» sobre un PAGADO en cuarentena (V62, aditiva)`

## Task 2: «Enviar a revisión» para un pedido `CLAIMED` atascado (backend)

**Files:**
- Modify: `internal/PaymentIntentStore.java`, `internal/SettlementService.java`, `internal/web/PlatformPagoPluxInboxController.java`, `internal/web/PagoPluxInboxDtos.java` (el comentario de `ReviewIntent.note` ya no puede decir «nunca lleva texto libre»: ahora puede llevar el de una persona de la plataforma).
- Test: `PaymentIntentStoreTest`, `SettlementServiceTest`, `PlatformPagoPluxInboxControllerTest`, `IntentServiceTest` (el 409 `PAYMENT_IN_PROGRESS` deja de aplicar).

**Interfaces:**
- Produces (store): `public static final String MANUAL_REVIEW_PREFIX = "REVISIÓN MANUAL: "`; `@Transactional(propagation = REQUIRES_NEW) public boolean sendClaimedToReview(UUID id, Instant claimedBefore, String note)` (`UPDATE … SET status='REVIEW', note=…, updated_at=now() WHERE id=:id AND status='CLAIMED' AND COALESCE(claimed_at, created_at) < :before`).
- Produces (servicio): `public void sendToReviewFromInbox(UUID intentId, String note, UUID actor)`: 404 si el pedido no existe; 409 si no es un `CLAIMED` atascado (R6); usa `props.stuckClaimedAfter()`.
- Produces (HTTP): `POST /api/platform/pagoplux/inbox/intents/{intentId}/review` con cuerpo `ReviewBody(String note)`, respuesta 200 sin cuerpo; auditoría `pagoplux.inbox.review` con `intent=<id>`.

- [ ] **Step 1: pruebas que fallan**
  - `PaymentIntentStoreTest`: `sendClaimedToReviewOnlyMovesAStuckClaimedOrder` (un `CLAIMED` antiguo pasa a `REVIEW` con la nota y conserva su transacción; uno reciente, o `PENDING`, `SETTLING`, `PAID`, `EXPIRED`, no cambia y devuelve `false`).
  - `SettlementServiceTest`: `aLaterPaidNoticeStillSettlesAnOrderSentToReview` (tras la acción, un aviso `PAGADO` con ese `id_transaccion` lo liquida: `PAID`); `sendToReviewIs404ForAMissingOrderAnd409ForOneThatIsNotStuckClaimed`.
  - `IntentServiceTest`: `anOrderSentToReviewNoLongerBlocksTheSameReference` (crear otro pedido de la misma referencia ya no da `PAYMENT_IN_PROGRESS`).
  - `PlatformPagoPluxInboxControllerTest`: `sendToReviewMovesTheOrderAndAuditsOnlyTheId` (la nota no está en la auditoría); validaciones de la nota (vacía, 501, caracteres de control) ⇒ 422 `note`; 404/409; el pedido sale de «atascados» y entra en `intents` con la nota.
- [ ] **Step 2: implementar** según las interfaces; la nota se guarda con el prefijo; el controlador reutiliza `clean`.
- [ ] **Step 3: verificar** — `./mvnw -B test -Dtest='PaymentIntentStoreTest,SettlementServiceTest,IntentServiceTest,PlatformPagoPluxInboxControllerTest'` ⇒ verde.
- [ ] **Step 4: commit** — `feat(pagoplux): «Enviar a revisión» para un pedido reclamado y atascado`

## Task 3: Cuarentena `PAGADO` fijada arriba (M6) y lectura tolerante

**Files:**
- Modify: `internal/PagoPluxEventStore.java` (`quarantined`, `Reason`, lectura), `internal/web/PlatformPagoPluxInboxController.java` (`otherStates`).
- Test: `PagoPluxEventStoreTest`, `PlatformPagoPluxInboxControllerTest`.

**Interfaces:**
- Consumes: `resolved_at` (Task 1).
- Produces: `Reason.UNKNOWN` (solo lectura, R10); `quarantined(int limit)` devuelve solo filas sin resolver, con las de `state = 'PAGADO'` primero (`ORDER BY COALESCE(state = 'PAGADO', false) DESC, received_at DESC, id`); la lista conjunta de la bandeja ordena las de cuarentena `PAGADO` primero (R7).

- [ ] **Step 1: pruebas que fallan**
  - `PagoPluxEventStoreTest`: `quarantinedExcludesResolvedRowsAndListsPaidFirst`; `aNullStateIsNotTreatedAsPaid`; `anUnknownStoredReasonIsReadAsUnknownInsteadOfBreakingTheList` (el `CHECK` de la tabla impide insertar un motivo nuevo: probar el mapeo con una función extraída, p. ej. `Reason.read(String)`, sin tocar la tabla); `quarantineRefusesTheUnknownReason`.
  - `PlatformPagoPluxInboxControllerTest`: `pinnedPaidQuarantineSurvivesTheCapAndComesFirst` (150 filas de cuarentena, la `PAGADO` la más antigua ⇒ está en `otherStates` y es la primera; el total no pasa de 100); `registeredRowsLeaveTheOtherStatesList`.
- [ ] **Step 2: implementar** según las interfaces y R7/R8.
- [ ] **Step 3: verificar** — `./mvnw -B test -Dtest='PagoPluxEventStoreTest,PlatformPagoPluxInboxControllerTest'` ⇒ verde.
- [ ] **Step 4: commit** — `feat(pagoplux): los PAGADO en cuarentena van fijados arriba de «Avisos con otro estado»`

## Task 4: Menores de los datos del pagador (backend)

**Files:**
- Modify: `internal/ParamSanitizer.java`, `internal/IntentService.java`, `internal/PagoPluxConfig.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/settings/internal/SettingRegistry.java` (validador del nombre del establecimiento).
- Test: `PayboxDataBuilderTest` o la de `ParamSanitizer` (nombre real), `IntentServiceTest`, `PagoPluxConfigProviderTest`, la prueba de ajustes del registro (`SettingRegistryTest` o el nombre real).

**Interfaces:**
- Produces: `ParamSanitizer.clean` además descarta los caracteres de formato Unicode (`Character.FORMAT`: ancho cero, direccionales, BOM) sin dejar hueco; `IntentService.create` responde 422 `payer.email` si el correo saneado difiere del recortado (R9); `PagoPluxConfig.ready()` exige que el nombre del establecimiento **saneado** no quede vacío; el registro de ajustes rechaza un nombre sin ninguna letra ni dígito (422 con la clave del ajuste, como el resto de validadores).

- [ ] **Step 1: pruebas que fallan** — `zeroWidthAndDirectionalCharactersAreDropped` (`Ana​Pérez`, `‮abc`, `﻿x`); `anEmailThatSanitizingWouldAlterIsRejectedWith422PayerEmail` (`o&brien@x.com`, `a=b@x.com`, `a@x.com​`, y un correo válido que pasa igual); `anEstablishmentNameThatSanitizesToNothingMakesTheConfigNotReady` (`&&&`, `{}`); `settingRegistryRejectsAnEstablishmentNameWithoutLettersOrDigits` (y acepta `Academia Ñandú 2`).
- [ ] **Step 2: implementar** según las interfaces; los topes y los mensajes no cambian.
- [ ] **Step 3: verificar** — `./mvnw -B test -Dtest='PayboxDataBuilderTest,IntentServiceTest,PagoPluxConfigProviderTest,*SettingRegistry*,PlatformPagoPluxControllerTest'` ⇒ verde.
- [ ] **Step 4: commit** — `fix(pagoplux): el saneado ya no altera el correo en silencio y quita los caracteres de formato`

## Task 5: Bandeja del portal: «Registrar aviso» y «Enviar a revisión» (frontend)

**Files:**
- Modify: `frontend/src/lib/platform-pagoplux/types.ts`, `api.ts`, `hooks.ts`, `frontend/src/app/platform/console/billing/pagoplux/inbox-view.tsx`, los archivos de mensajes es/en (espacio `platformPagoPluxInbox`; ubicar los reales).
- Test: `frontend/src/app/platform/console/billing/pagoplux/inbox-view.test.tsx`.

**Interfaces:**
- Consumes: los endpoints de las tareas 1 y 2; `parseUsdToCents` y `formatUsd` de `@/lib/billing/money`; `checkFreeText` de `@/lib/platform-withdrawals/validate`.
- Produces: tipos `RegisterResult { eventId: string; created: boolean }`; `QuarantineReason` con `'UNKNOWN'`; `platformPagoPluxApi.registerNotice(noticeId, { transactionId, amountCents, note })` y `.sendToReview(intentId, note)`; hooks `useRegisterQuarantineNotice` y `useSendIntentToReview` (releen la bandeja al terminar bien).

- [ ] **Step 1: pruebas que fallan** (en `inbox-view.test.tsx`)
  - `showsRegisterOnlyOnPaidQuarantineRows` (botón «Registrar aviso» en filas `QUARANTINE` con `state='PAGADO'`; ni en otras de cuarentena ni en avisos guardados).
  - `registerDialogPrefillsAndPostsCents` (se abre con el `transactionId` y el importe de la fila; al enviar con `12,50` o `12.50` publica `amountCents: 1250` y la nota recortada; toast de éxito; si `created=false`, el toast de «ya estaba registrado»).
  - `registerDialogValidatesBeforeCalling` (importe vacío, `0`, `1,234`, texto; `transactionId` vacío; nota vacía o de más de 500 caracteres: mensajes por campo y sin llamada).
  - `registerDialogShowsConflictOn409And404` (mensaje en el propio diálogo y la bandeja se relee).
  - `showsSendToReviewOnlyOnClaimedStuckRows` (en `SETTLING` no; en `CLAIMED` sí) y `sendToReviewPostsTheNote` / `sendToReviewConflictClosesAndRefreshes`.
  - `anUnknownQuarantineReasonStillRenders` (etiqueta genérica traducida, no la clave en bruto).
- [ ] **Step 2: implementar** — nueva columna de acciones (con `sr-only` en el encabezado) en «atascados» y en «Avisos con otro estado»; diálogos con el mismo patrón que «Descartar» (el estado se reinicia al abrir; bloquea Escape y clic fuera mientras envía); extraer el diálogo de nota si evita duplicar; el enfoque vuelve al botón que abrió el diálogo. Textos es/en con paridad; los del diálogo de revisión explican que el pedido deja de bloquear nuevos pagos de la misma referencia y que un aviso `PAGADO` posterior aún lo liquida.
- [ ] **Step 3: verificar** — `pnpm test src/app/platform/console/billing/pagoplux`, `pnpm lint`, `pnpm typecheck` ⇒ verde (y la prueba de paridad de i18n del repositorio).
- [ ] **Step 4: commit** — `feat(pagoplux): acciones «Registrar aviso» y «Enviar a revisión» en la bandeja del portal`

## Task 6: Documentación y memoria del proyecto

**Files:**
- Modify: `docs/deploy.md` (§54: V62, las dos acciones nuevas y el orden fijado; cómo reconciliar un `PAGADO` en cuarentena paso a paso), `CHANGELOG.md` (sección **v2.15.0**, Y por función nueva y migración aditiva), `memory/tasks/backlog.md` (marcar hechos los dos de prioridad ALTA, M6 y los cuatro menores, con fecha; el resto sigue), `memory/context/estado-actual.md` (campo `actualizado` y qué cambió), `memory/00-index.md`, `memory/knowledge/aprendizajes.md`.
- Create: `memory/decisions/<siguiente número libre>-pagoplux-reconciliacion-desde-la-bandeja.md` (ADR con R1–R10 y su costo si son erróneos; frontmatter `tipo`, `estado`, `fecha`, `tags`; wikilinks; añadirlo a `memory/decisions/README.md`).

- [ ] **Step 1:** leer `docs/deploy.md` §54, el ADR 0131 y el estilo de `CHANGELOG.md`; confirmar el número libre de ADR con `ls memory/decisions | sort | tail -3`.
- [ ] **Step 2:** escribir los cambios; sin cifras ni nombres que no estén en el código (verificarlos contra el diff de la rama).
- [ ] **Step 3: verificar** — todos los enlaces `[[…]]` nuevos resuelven a una nota existente; el frontmatter conserva las propiedades de `dashboard.base`.
- [ ] **Step 4: commit** — `docs(pagoplux): ola 2 (V62, acciones de bandeja, decisiones y despliegue)`
