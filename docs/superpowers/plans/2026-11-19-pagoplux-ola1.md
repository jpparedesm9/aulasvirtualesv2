# PagoPlux, ola 1 de correcciones: plan de implementación

> **Para agentes:** SUB-HABILIDAD OBLIGATORIA: usar `superpowers:subagent-driven-development` para ejecutar este plan tarea por tarea. Cada tarea: TDD (prueba que falla primero), commit propio.

**Meta:** cerrar los hallazgos I1, I3, I5 e I6 y los menores baratos de la revisión independiente de `main` (`memory/tasks/backlog.md`, sección «PagoPlux, revisión independiente de `main` tras el merge», 2026-11-19), sin esperar al sandbox.

**Arquitectura:** cambios acotados sobre el módulo `cloud.aulasvirtuales.lms.pagoplux` (backend), la ruta `/pagar` y la bandeja del portal (frontend). Una migración aditiva (V61, tabla de cuarentena). Nada cambia para despliegues solo-PayPal ni con PagoPlux apagado.

**Tecnología:** Spring Boot 4 / Java 21 / Flyway / Postgres con RLS / Testcontainers; Next 16 / React 19 / vitest 5 / next-intl.

**Spec:** `docs/superpowers/specs/2026-11-18-pagoplux-diseno.md` (autoridad); plan anterior: `docs/superpowers/plans/2026-11-18-pagoplux.md`. Hallazgos y propuestas de origen: `memory/tasks/backlog.md` (revisión independiente, I1–I8, menores).

**Fuera de alcance (pendientes del sandbox o de decisión):** I2 (importe distinto), I4 (colisión de `id_transaccion` entre entornos), I7 (reembolso manual y fin del acceso), I8 (script de tercero con sesión de administrador, Plan 2), preguntas a PagoPlux. No tocarlos.

## Global Constraints

- El navegador nunca es prueba de pago; solo el aviso autenticado liquida. Ningún cambio puede conceder acceso sin aviso `PAGADO`.
- Sin PII en logs, notas ni tablas: la identificación solo como HMAC; el cuerpo del webhook no se guarda; los valores que se registran se sanean (solo `[A-Za-z0-9_ -]`, tope de longitud).
- Migración **aditiva** (`-- compat: additive`), siguiente número libre tras la última (`ls backend/src/main/resources/db/migration | sort -V | tail -1`; hoy V60 ⇒ V61); RLS/permisos como el resto de tablas de `pagoplux`.
- Frontend: i18n es/en con paridad; presupuesto de bundle ≤ 300 KB (algunas rutas están en 299 KB: componentes nuevos cargados de forma perezosa, sin dependencias nuevas).
- No debilitar aserciones existentes. El resto de comportamiento de webhook, liquidación, tope por referencia (C6) y bandeja no cambia.
- Commits en español, terminan con la línea `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`. Sin push ni merge.

## Rulings (decisiones ya tomadas; no reabrir)

- **R1 (I5):** un aviso **autenticado pero inaceptable** (cuerpo vacío o mayor que el tope, no JSON, no objeto, campo obligatorio ausente o de tipo erróneo) se guarda como fila de cuarentena y se responde **200** (hoy 401 que no se guarda y gasta el cupo por IP). Un reintento de PagoPlux no arreglaría un cuerpo ilegible, y el 200 no cuenta contra el cupo por IP. La cuarentena guarda solo: motivo (código fijo), nombres de los campos que fallan, `id_transaccion` y `state` si se pudieron leer (saneados), importe en centavos si se pudo leer, tamaño del cuerpo. Nunca el cuerpo ni valores libres. La falta de credencial o credencial errónea sigue siendo 401 y sigue contando.
- **R2 (I6):** la bandeja gana una cuarta lista, «Avisos con otro estado», de solo lectura: avisos guardados con `state` distinto de `PAGADO` (canónico) de los últimos 14 días, más las filas de cuarentena, máximo 100, más nuevos primero; cada fila marca si su pedido ligado está `PAID` o `SETTLING` (resaltado). Sin acciones nuevas.
- **R3 (I3):** `IntentService.create` responde **409 `PAYMENT_IN_PROGRESS`** (con el `intentId` del pedido existente en las propiedades del problema) cuando ya existe un pedido en `CLAIMED` o `SETTLING` de la misma `(institución, propósito, referencia canónica)` creado en las últimas 24 h (la ventana de casado). `PENDING` no bloquea (un Paybox cerrado sin pagar debe poder reintentarse). La comprobación va **después** de canonicalizar la referencia y **antes** de los topes (no gasta cupo). El frontend lleva `intent=<id>` en la URL de `/pagar` y reanuda el sondeo al recargar o al recibir el 409.
- **R4 (I1):** todos los datos libres que viajan al Paybox como parámetro (nombre, dirección, teléfono, correo y descripción) pasan por un saneador común que quita `&`, `=`, `{`, `}`, `<`, `>` y caracteres de control, colapsa espacios y respeta los topes actuales. El correo con esos caracteres se sanea igual (prima no romper la integración).

## Review Focus

- Datos del pagador con `&`, `=`, `{{7*7}}`, `<script>`, saltos de línea, Unicode y suplentes (emoji) en el corte por longitud.
- Aviso autenticado con cuerpo de tipos raros: `state` como número o array, `id_transaccion` de 10 000 caracteres, `amount` negativo o ausente, JSON anidado enorme, cuerpo vacío: nunca 500 en bucle, nunca valores libres en el log o la cuarentena.
- Un 200 de cuarentena no debe dejar pasar una liquidación: ninguna ruta de cuarentena crea `billing_payment`, acredita ni cierra pedidos.
- Recargar `/pagar` en cada fase (formulario, Paybox abierto, tras `onAuthorize`, procesando, final); doble clic; 409 con pedido ajeno de otra referencia.
- Pedido `CLAIMED` antiguo (> 24 h): no bloquea nuevos pedidos y aparece en la lista de atascados existente.

## Task 1: Saneador común de parámetros y comprobación de actor

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/pagoplux/internal/DescriptionSanitizer.java` (o extraer a un `ParamSanitizer` del mismo paquete; si se extrae, `DescriptionSanitizer` delega), `.../internal/PayboxDataBuilder.java`, `.../internal/web/PlatformPagoPluxController.java` (`actor()`).
- Test: `PayboxDataBuilderTest` / `DescriptionSanitizerTest` (o el nombre real de sus pruebas), `PlatformPagoPluxControllerTest`.

**Interfaces:**
- Produces: `static String clean(String raw, int maxLength)` del saneador común (sin `&=`, `{}<>`, control); `DescriptionSanitizer.clean(raw)` conserva su firma y su tope de 120.

- [ ] **Step 1: pruebas que fallan** — `payerNameAddressPhoneEmailAreSanitizedBeforeTheyReachThePaybox` (entradas: `Av. Amazonas & Colón`, `a=b`, `{{7*7}}`, `<script>`, saltos de línea, emoji en el límite de longitud; esperado: sin esos caracteres, espacios colapsados, no corta un par suplente), `descriptionAlsoDropsBracesAndAngleBrackets`, `actorMustBeAPlatformPrincipal` (un principal que no es de plataforma ⇒ 403 en las rutas de ajustes; igual que la bandeja).
- [ ] **Step 2: implementar** — el constructor de `data` aplica el saneador a nombre, dirección, teléfono y correo (topes actuales de `PayerBody`); `actor()` comprueba `Kind.PLATFORM` como lo hace `PlatformPagoPluxInboxController`.
- [ ] **Step 3: verificar** — `./mvnw -B test -Dtest='*PagoPlux*,*Sanitizer*,PayboxData*'` (ajustar a los nombres reales) ⇒ verde.
- [ ] **Step 4: commit** — `fix(pagoplux): sanea los datos del pagador y exige un principal de plataforma en los ajustes`

## Task 2: Aviso autenticado e ilegible va a cuarentena

**Files:**
- Create: `backend/src/main/resources/db/migration/V61__pagoplux_rejected_notice.sql` (tabla `pagoplux_rejected_notice`: `id uuid pk`, `received_at timestamptz default now()`, `reason text not null`, `failing_fields text`, `transaction_id text`, `state text`, `amount_cents int`, `body_size int not null`; CHECKs de longitud; mismos permisos/RLS que `pagoplux_event`).
- Modify: `internal/WebhookService.java` (`rejected`, `text()`), `internal/PagoPluxEventStore.java` (insertar y leer cuarentena) o un store propio, `application.yml` si hay propiedad nueva.
- Test: `WebhookServiceTest`, `PagoPluxEventStoreTest`, `PagoPluxWebhookControllerTest` (nombres reales).

**Interfaces:**
- Produces: `PagoPluxEventStore.quarantine(reason, failingFields, transactionId, state, amountCents, bodySize)` y una lectura `quarantined(limit)` que consumirá la Tarea 3 (cada fila: `id, receivedAt, reason, failingFields, transactionId, state, amountCents, bodySize`).
- Consumes: `SettlementService.forLog`/saneador de valores para `transactionId` y `state` (≤ 128 y ≤ 32; solo `[A-Za-z0-9_ -]`).

- [ ] **Step 1: pruebas que fallan** — `anAuthenticatedUnreadableNoticeIsQuarantinedAnd200` (cuerpo no JSON; no objeto; falta `id_transaccion`; `state` numérico; cuerpo mayor que el tope): 200, una fila de cuarentena con el motivo y los nombres de campo, sin valores libres, **ningún** `payment_intent`/`billing_payment` tocado; `unauthenticatedStill401AndCounts`; `aNoticeThatFailsAuthIsNeverQuarantined`; `longStateAndTransactionIdAreCappedAndSanitizedInTheQuarantineAndTheLog` (10 000 caracteres: nunca 500, la fila guarda el valor cortado); `repeatedUnreadableNoticesDoNotConsumeTheIpBudget` (60+ avisos ilegibles no producen 429 a un `PAGADO` posterior).
- [ ] **Step 2: implementar** — `rejected(...)` pasa a registrar la cuarentena y devolver 200; el log del 500 y del WARN usa `forLog` para `state`/`id_transaccion`; límite de longitud de `state` y `id_transaccion` antes de tocar el índice único (un valor largo se trata como inaceptable, no como 500).
- [ ] **Step 3: verificar** — clases tocadas + `RateLimitFilterTest` + `./mvnw -B test -Dtest='*PagoPlux*'`.
- [ ] **Step 4: commit** — `fix(pagoplux): un aviso autenticado e ilegible se guarda en cuarentena y no gasta el cupo por IP`

## Task 3: Bandeja, cuarta lista «Avisos con otro estado»

**Files:**
- Modify: `internal/PagoPluxEventStore.java` (consulta de avisos con otro estado), `internal/web/PagoPluxInboxDtos.java`, `internal/web/PlatformPagoPluxInboxController.java`, `frontend/src/lib/platform-pagoplux/types.ts`, `frontend/src/app/platform/console/billing/pagoplux/inbox-view.tsx` (+ i18n es/en), pruebas existentes de bandeja.
- Test: `PlatformPagoPluxInboxControllerTest`, `PagoPluxEventStoreTest`, `inbox-view.test.tsx`.

**Interfaces:**
- Consumes: `PagoPluxEventStore.quarantined(limit)` (Tarea 2).
- Produces: campo `otherStates` en la respuesta de la bandeja: lista de `{ kind: 'EVENT'|'QUARANTINE', id, receivedAt, transactionId, state, amountCents, reason?, failingFields?, intentStatus? , intentPaid }`; sin hash ni identificación del pagador.

- [ ] **Step 1: pruebas que fallan** — backend: `otherStatesListsNonPaidNoticesAndQuarantineNewestFirstCapped100`, `itFlagsNoticesWhoseIntentIsPaidOrSettling`, `itExcludesPaidNoticesAndAnythingOlderThan14Days`, `theBodyHasNoPayerHashOrIdentification`; frontend: `rendersTheOtherStatesTableWithHighlightForPaidIntents`, `emptyStateForOtherStates`, axe de la vista.
- [ ] **Step 2: implementar** — consulta y DTO; tabla en la bandeja con el estilo de las otras (encabezados con `aria-labelledby`, vacío, resaltado accesible: texto + insignia, no solo color); sin acciones.
- [ ] **Step 3: verificar** — clases backend tocadas; `pnpm vitest run "src/app/platform/console/billing"` + paridad i18n; `pnpm lint && pnpm typecheck && pnpm build` (presupuesto OK).
- [ ] **Step 4: commit** — `feat(pagoplux): la bandeja lista los avisos con otro estado y los de cuarentena`

## Task 4: Reanudar un pago en curso al recargar `/pagar`

**Files:**
- Modify: `internal/IntentService.java` (+ `PaymentIntentStore` para la consulta), `internal/web/*` si el problema necesita propiedades, `frontend/src/lib/pagoplux/hooks.ts`, `frontend/src/app/tenant/pagar/*` (URL con `intent=`), i18n es/en, `frontend/src/lib/pagoplux/api.ts` si hace falta mapear el 409.
- Test: `IntentServiceTest`, hooks/vista de `pagar` (nombres reales).

**Interfaces:**
- Produces: 409 `PAYMENT_IN_PROGRESS` con propiedad `intentId` (R3); en el frontend, `intent=<uuid>` en la URL tras crear el pedido, y reanudación del sondeo al cargar con `intent` válido (el servidor decide: 404 ⇒ se limpia el parámetro y se muestra el formulario).

- [ ] **Step 1: pruebas que fallan** — backend: `aClaimedOrSettlingIntentOfTheSameCanonicalRefBlocksANewOneWith409AndItsId`, `aPendingIntentDoesNotBlock`, `anIntentOlderThan24hDoesNotBlock`, `anotherRefOrAnotherTenantDoesNotBlock`, `theCheckRunsBeforeTheCapsAndSpendsNothing`; frontend: `reloadingWithIntentInTheUrlResumesPolling`, `a409ResumesTheReportedIntent`, `unknownIntentInTheUrlFallsBackToTheForm`, `noPayerDataIsPutInTheUrl`.
- [ ] **Step 2: implementar** — según R3; la URL solo lleva el UUID del pedido (nunca datos del pagador); `history.replaceState`/`router.replace` sin recargar.
- [ ] **Step 3: verificar** — backend: `IntentServiceTest`, `PublicIntentControllerTest`, `RateLimitFilterTest`, tests del módulo; frontend: vitest de `pagar` + paridad i18n + lint/typecheck/build.
- [ ] **Step 4: commit(s)** — `feat(pagoplux): un pago en curso se reanuda al recargar y no se duplica`

## Task 5: Menores del frontend de pago

**Files:**
- Modify: `frontend/src/lib/pagoplux/hooks.ts`, `frontend/src/app/tenant/pagar/checkout-view.tsx` (o sus vistas), i18n es/en.
- Test: pruebas existentes de hooks/vista.

- [ ] **Step 1: pruebas que fallan** — `expiredAfterASuccessfulAuthorizeShowsVerifyingNotRestart` (tras `onAuthorize` con `succeeded` y dos reclamos fallidos, si el pedido caduca la página dice que se está verificando el pago y que no vuelva a pagar, con enlace al soporte/ayuda según el patrón existente, no «inícialo de nuevo»), `focusMovesToTheResultWhenTheFormUnmounts`, `warnsBeforeUnloadWhileProcessing` (y no en otras fases).
- [ ] **Step 2: implementar** — sin dependencias nuevas; el aviso `beforeunload` solo mientras hay un pago reclamado sin resultado final.
- [ ] **Step 3: verificar** — vitest de `pagar`, paridad i18n, lint, typecheck y build.
- [ ] **Step 4: commit** — `fix(pagoplux): al caducar tras pagar no se invita a pagar de nuevo; foco y aviso al salir`

## Task 6: Documentación y memoria

**Files:**
- Modify: `docs/deploy.md` §54 (webhook responde 200 a un aviso ilegible y lo guarda en cuarentena; V61 aditiva y su efecto en el retroceso; nueva lista en la bandeja; 409 `PAYMENT_IN_PROGRESS`), `memory/tasks/backlog.md` (marcar I1, I3, I5, I6 y los menores hechos con fecha; I2, I4, I7, I8 y las preguntas siguen pendientes **hasta el sandbox**), `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/tasks/0009-integracion-pagoplux.md` (checklist de la Task 17: probar el 200 de cuarentena y el comportamiento de PagoPlux ante respuestas no 200).

- [ ] **Step 1:** actualizar documentos (leer antes de editar, wikilinks y propiedades intactas, sin duplicar notas).
- [ ] **Step 2:** `make check` completo ⇒ verde (backend `verify`, tests, lint, tipos, build y Worker SCORM).
- [ ] **Step 3: commit** — `docs(pagoplux): ola 1 de correcciones, despliegue y memoria`
