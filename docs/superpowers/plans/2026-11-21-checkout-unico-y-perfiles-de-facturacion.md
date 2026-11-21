# Checkout único y perfiles de facturación — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** «Comprar» lleva directo a un checkout único (`/pagar`) con resumen, medio de pago y datos de facturación guardados, y de ahí a la pasarela con un solo botón.

**Architecture:** `/pagar` deja de ser «la página de PagoPlux» y pasa a ser el checkout de los dos medios; el servidor de la página pide a un endpoint nuevo de solo lectura el producto y los medios disponibles. Los perfiles de facturación viven en una tabla nueva con RLS y cifrado `SecretBox`; el contrato de creación de pedidos no cambia. Liquidación, webhooks y PayPal no se tocan.

**Tech Stack:** Spring Boot 4 / Java 21 / `JdbcClient` / Flyway / PostgreSQL 17 con RLS · Next.js 16 / React / TanStack Query / next-intl / Tailwind v4 / vitest / Playwright.

**Spec:** `docs/superpowers/specs/2026-11-21-checkout-unico-y-perfiles-de-facturacion-diseno.md`

## Global Constraints

- Rama `claude/checkout-unico-perfiles-facturacion` (sale de `origin/main` `ed384286`). El dueño eligió la ejecución con subagentes (2026-11-21): **un commit local por tarea en esta rama, sin `push`** ni fusión hasta que él lo pida.
- Nunca se guarda nada de la tarjeta. El navegador nunca decide que un pago está hecho.
- La CSP relajada sigue solo en `/pagar`; a `/pagar` y desde `/pagar` se navega siempre con navegación completa (`goToCheckout`, `<a href>`).
- Una compra sin guardar datos siempre es posible (también sin `SETTINGS_MASTER_KEY`).
- Errores y logs nombran el campo, nunca el valor de un dato personal.
- Topes del pagador: identificación 20, nombre 100, teléfono 20, dirección 200, correo 254; etiqueta del perfil 40; **máximo 5 perfiles por ámbito**.
- Migración aditiva `V64__billing_profile.sql`; ninguna variable de entorno nueva.
- Textos en `frontend/messages/es.json` y `en.json`; todo espacio de nombres nuevo usado en cliente se añade a `src/i18n/zones.ts` con lo que diga `zones.test.ts`.
- Sin cambios en tarifas, planes, créditos, renovaciones, `SettlementService`, webhooks ni PayPal.

## Review Focus

1. **Perfil guardado que ya no pasa la validación** (reglas cambiadas, dato corrupto): el checkout abre ese perfil en edición con el error en su campo; no falla al pagar con un mensaje genérico. → Tarea 6.
2. **Perfil borrado o editado por otro administrador con el checkout abierto** (`PUT` responde 404): el pago sigue con los datos de la pantalla como «solo esta vez» y se avisa. → Tarea 6.
3. **Doble clic o Enter repetido mientras se guarda el perfil**: un solo perfil creado y un solo pedido. → Tarea 6.
4. **Fila que no se puede descifrar** (clave maestra distinta, valor alterado): la lista la omite y lo registra solo con su id; el resto de perfiles y el checkout siguen. → Tarea 2.
5. **`localStorage` o `sessionStorage` bloqueados** (modo privado): el checkout funciona con el medio por defecto y sin «Volver al checkout»; ninguna excepción llega a la pantalla. → Tareas 6 y 7.

---

### Task 1: API pública de `pagoplux`: `EcuadorId` ampliado y `PayerRules`

**Files:**
- Move: `backend/src/main/java/cloud/aulasvirtuales/lms/pagoplux/internal/EcuadorId.java` → `…/pagoplux/EcuadorId.java`
- Create: `…/pagoplux/PayerData.java`, `…/pagoplux/PayerRules.java`
- Modify: `…/pagoplux/internal/IntentService.java` (usa `PayerRules`; mismo comportamiento), usos de `EcuadorId` en el módulo
- Test: mover `…/pagoplux/internal/EcuadorIdTest.java` → `…/pagoplux/EcuadorIdTest.java`; crear `…/pagoplux/PayerRulesTest.java`

**Interfaces — Produces:**
```java
public final class EcuadorId {
    public enum Kind { CEDULA, RUC_NATURAL, RUC_COMPANY, RUC_PUBLIC }
    public static String normalize(String raw);            // como hoy
    public static Optional<Kind> kind(String raw);         // vacío = no válida
    public static boolean isValid(String raw);             // kind(raw).isPresent()
    public static boolean matches(String idType, String raw);   // idType "CEDULA" ⇒ CEDULA; "RUC" ⇒ cualquiera de los tres RUC
}
public record PayerData(String identification, String name, String phone, String address, String email) { }
public final class PayerRules {
    public static final int IDENTIFICATION_MAX = 20, NAME_MAX = 100, PHONE_MAX = 20, ADDRESS_MAX = 200, EMAIL_MAX = 254;
    /** Identificación normalizada y datos saneados; 422 VALIDATION con la propiedad field = "payer.<campo>" como hoy. */
    public static PayerData validated(PayerData raw);
}
```

Reglas de `kind` (spec §5.4): cédula como hoy; RUC natural = cédula válida + 3 dígitos ≠ `000`; sociedad = 13 dígitos, provincia válida, tercer dígito `9`, módulo 11 con coeficientes `4 3 2 7 6 5 4 3 2` sobre los 9 primeros, verificador en el dígito 10 (resto 0 ⇒ 0; verificador 10 ⇒ inválido), establecimiento ≠ `000`; pública = tercer dígito `6`, coeficientes `3 2 7 6 5 4 3 2` sobre los 8 primeros, verificador en el dígito 9, últimos cuatro ≠ `0000`.

- [ ] **Step 1: pruebas que fallan** en `EcuadorIdTest`:
```java
assertThat(EcuadorId.kind("1710034065")).contains(Kind.CEDULA);
assertThat(EcuadorId.kind("1710034065001")).contains(Kind.RUC_NATURAL);
assertThat(EcuadorId.kind("1710034065002")).contains(Kind.RUC_NATURAL);   // hoy se rechaza
assertThat(EcuadorId.kind("1710034065000")).isEmpty();
assertThat(EcuadorId.kind("1791234561001")).contains(Kind.RUC_COMPANY);
assertThat(EcuadorId.kind("1791234562001")).isEmpty();                    // verificador erróneo
assertThat(EcuadorId.kind("1791234561000")).isEmpty();
assertThat(EcuadorId.kind("1760001200001")).contains(Kind.RUC_PUBLIC);
assertThat(EcuadorId.kind("1760001200000")).isEmpty();
assertThat(EcuadorId.matches("CEDULA", "1791234561001")).isFalse();
assertThat(EcuadorId.matches("RUC", "1791234561001")).isTrue();
assertThat(EcuadorId.matches("RUC", "1710034065")).isFalse();
```
  y en `PayerRulesTest`: nombre `"&="` ⇒ 422 con `field = payer.name`; correo `o&brien@x.com` ⇒ 422 `payer.email`; identificación `17-1003406 5` ⇒ devuelta como `1710034065`; identificación inválida ⇒ 422 `payer.identification`.
- [ ] **Step 2:** `cd backend && ./mvnw -q test -Dtest='EcuadorIdTest,PayerRulesTest'` → FALLA (no compila).
- [ ] **Step 3:** implementar; `IntentService.create` delega la validación del pagador en `PayerRules.validated` (el orden y los códigos de error no cambian).
- [ ] **Step 4:** `./mvnw -q test -Dtest='EcuadorIdTest,PayerRulesTest,IntentServiceTest,IntentControllerTest,PayboxDataBuilderTest'` → PASA sin tocar las pruebas existentes (salvo imports).
- [ ] **Step 5: Commit** — `feat(pagoplux): EcuadorId público con RUC de sociedades y validador del pagador compartido`

### Task 2: Perfiles de facturación (V64, almacén, servicio, API)

**Files:**
- Create: `backend/src/main/resources/db/migration/V64__billing_profile.sql` (tabla de la spec §5.3; FK `owner_user_id → app_user(id) ON DELETE CASCADE`; índice `(tenant_id, owner_user_id)`; índices únicos parciales del predeterminado: uno `WHERE is_default AND owner_user_id IS NULL` sobre `(tenant_id)` y otro `WHERE is_default AND owner_user_id IS NOT NULL` sobre `(tenant_id, owner_user_id)`; RLS `ENABLE` + `FORCE` + política `tenant_isolation`)
- Create: `…/billing/internal/BillingProfileStore.java`, `BillingProfileService.java`, `web/TenantBillingProfileController.java`, `web/BillingProfileDtos.java`
- Modify: `…/shared/error/ErrorCode.java` (+ `BILLING_PROFILE_LIMIT` 409, `BILLING_PROFILE_UNAVAILABLE` 503), `messages.properties`, `messages_en.properties`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java` (añadir `billing_profile` a `EXPECTED`)
- Test: `…/billing/internal/web/BillingProfileApiTest.java` (extiende `BillingTestSupport`), `…/billing/internal/BillingProfileServiceTest.java`

La tabla tiene RLS forzada, al contrario que las demás de cobros: el almacén sigue el patrón de un almacén con institución (p. ej. `calendar/internal/FeedStore.java`) y además filtra siempre por `tenant_id` y por dueño. No se añade exportador al respaldo nativo.

**Interfaces — Produces:**
```java
public enum Scope { INSTITUTION, PERSONAL }
public record ProfileData(String idType, String identification, String name, String address, String phone, String email) { }
public record Profile(UUID id, String label, boolean isDefault, ProfileData data, Instant updatedAt) { }
public record Listing(List<Profile> profiles, boolean canSave, int max) { }          // max = 5

Listing list(UUID tenantId, UUID userId, Scope scope);
Profile create(UUID tenantId, UUID userId, Scope scope, String label, ProfileData data, boolean makeDefault, boolean consent);
Profile update(UUID tenantId, UUID userId, UUID id, String label, ProfileData data, boolean makeDefault);
void delete(UUID tenantId, UUID userId, UUID id);
```
HTTP (`/api/tenant/billing-profiles`): `GET ?scope=INSTITUTION|PERSONAL` → `Listing`; `POST` cuerpo `{scope, label?, idType, identification, name, address, phone, email, isDefault?, consent}` → `Profile`; `PUT /{id}` igual sin `scope` ni `consent`; `DELETE /{id}` → 204.

Reglas: solo `Kind.USER` de la institución del host (403 si no); `INSTITUTION` exige `billing:manage` (la misma expresión que `TenantIntentController.canManageBilling`), `PERSONAL` cualquier usuario y siempre con `owner_user_id = yo`; en `PUT`/`DELETE` una fila de otra institución o personal de otro usuario ⇒ 404, y una de institución sin `billing:manage` ⇒ 403. Datos validados con `PayerRules.validated` + `EcuadorId.matches(idType, identification)` (422 `field = identification`). El primer perfil de un ámbito nace predeterminado; marcar uno desmarca el anterior en la misma transacción; borrar el predeterminado promueve el de `updated_at` más reciente. `data_enc = box.seal("billing-profile:<tenant>:<id>", json)`. Sin `box.available()`: `list` responde `canSave=false` y lista vacía, `create`/`update` ⇒ 503 `BILLING_PROFILE_UNAVAILABLE`.

- [ ] **Step 1: pruebas que fallan** (`BillingProfileApiTest`), una por línea:
  - `listIsEmptyAndCanSave` — 200, `profiles=[]`, `canSave=true`, `max=5`
  - `createWithoutConsentIs422` — `field = consent`, ninguna fila
  - `createStoresEncryptedAndReturnsData` — 200; `GET` devuelve los seis datos; `SELECT encode(data_enc,'escape')` no contiene `1710034065` ni el correo
  - `firstProfileIsDefaultAndSecondDefaultMovesIt`
  - `sixthProfileIs409` — `BILLING_PROFILE_LIMIT`
  - `companyRucIsAcceptedAndTypeMustMatch` — `RUC` + `1791234561001` 200; `CEDULA` + ese valor 422
  - `institutionScopeNeedsBillingManage` — usuario llano: 403 en `GET`, `POST`, `PUT`, `DELETE`
  - `personalProfilesAreInvisibleToOtherUsers` — otro usuario: lista vacía, `PUT`/`DELETE` 404
  - `otherTenantSeesNothing` — admin de una segunda institución: lista vacía, `PUT`/`DELETE` 404, y `SELECT` con el contexto de la otra institución devuelve 0 filas
  - `deleteDefaultPromotesNewest`
  - `updateChangesDataAndKeepsConsent`
  - en `BillingProfileServiceTest`: `unreadableRowIsSkipped` (se altera `data_enc` por SQL: `list` devuelve el resto y no lanza) y `withoutMasterKeyCannotSave` (`SecretBox` con `available()=false`)
- [ ] **Step 2:** `./mvnw -q test -Dtest='BillingProfileApiTest,BillingProfileServiceTest,RlsInvariantTest'` → FALLA.
- [ ] **Step 3:** implementar.
- [ ] **Step 4:** el mismo comando → PASA; `./mvnw -q test -Dtest='*Schema*Test,ModularityTest*'` → PASA (la frontera de módulos acepta `billing → pagoplux`).
- [ ] **Step 5: Commit** — `feat(billing): perfiles de facturación cifrados por institución y por usuario (V64)`

### Task 3: `checkout/options` y «IVA incluido»

**Files:**
- Modify: `…/pagoplux/PagoPluxStatus.java` (+ `boolean taxIncluded()`), `…/pagoplux/internal/PagoPluxStatusImpl.java`
- Modify: `…/billing/internal/SubscriptionService.java` (extraer `static Optional<String> prepaidBlock(List<Sub> open, Plan plan)` → `"PAYPAL_ACTIVE"` | `"PAGOPLUX_OTHER_PLAN"`; `checkPrepaidAllowed` lanza si hay bloqueo, igual que hoy), `web/TenantBillingController.java`, `web/BillingDtos.java`
- Modify: `…/membership/internal/MembershipJoinService.java` (`PublicView` + `boolean pagoPluxTaxIncluded`) y quien lo construye
- Test: `…/billing/internal/web/CheckoutOptionsApiTest.java`; ajustar la prueba de la vista pública de membresía

**Interfaces — Produces:** `GET /api/tenant/billing/checkout/options?purpose=PLAN|PACK&ref=<ref>` (`billing:manage`):
```java
record CheckoutMethod(String provider /* PAGOPLUX | PAYPAL */, boolean available, String reason, Instant periodEnd) { }
record CheckoutOptions(String purpose, String ref /* canónica */, String title, int amountCents, String currency /* "USD" */, boolean taxIncluded,
                       PackView pack, PlanCatalogService.PriceView plan, SubscriptionPeriod period, List<CheckoutMethod> methods) { }
```
Solo se listan los medios configurados (PagoPlux primero). `reason` ∈ `PAYPAL_ACTIVE`, `PAGOPLUX_OTHER_PLAN` (PagoPlux), `PAGOPLUX_PREPAID` con `periodEnd` (PayPal), `SCHEDULED_CHANGE` (los dos, plan con cambio programado). Paquetes: siempre disponibles. 404 `PACK_NOT_FOUND` o el error de `purchasable` si no se vende; 422 con `purpose` o `ref` mal formados. `taxIncluded` = PagoPlux activo y modo `BASE12`. No escribe en `payment_intent` ni consulta topes.

- [ ] **Step 1: pruebas que fallan:** `packOffersBothMethods`, `unknownPackIs404`, `planWithActivePayPalDisablesPagoPlux` (`PAYPAL_ACTIVE`), `prepaidOtherPlanDisablesBoth` (`PAGOPLUX_OTHER_PLAN` y `PAGOPLUX_PREPAID` con `periodEnd`), `prepaidSamePlanDisablesOnlyPayPal`, `scheduledChangeDisablesBoth`, `onlyConfiguredMethodsAreListed`, `needsBillingManage` (403), `writesNothing` (el número de filas de `payment_intent` no cambia), `taxIncludedFollowsMode`.
- [ ] **Step 2:** `./mvnw -q test -Dtest=CheckoutOptionsApiTest` → FALLA.
- [ ] **Step 3:** implementar.
- [ ] **Step 4:** `./mvnw -q test -Dtest='CheckoutOptionsApiTest,PagoPluxPlanPurposeTest,SubscriptionFlowTest,SubscriptionServiceTest,Membership*Test'` → PASA.
- [ ] **Step 5: Commit** — `feat(billing): opciones de checkout con disponibilidad de medios desde el servidor`

### Task 4: Frontend base: identificación, perfiles y formulario de facturación

**Files:**
- Modify: `frontend/src/lib/pagoplux/ecuador-id.ts` (+ test)
- Create: `frontend/src/lib/billing-profiles/{types,api,keys,hooks}.ts`
- Create: `frontend/src/components/billing/billing-fields.tsx` (+ test), `profiles-dialog.tsx`, `lazy-profiles-dialog.tsx` (+ test)
- Modify: `frontend/messages/es.json`, `en.json` (espacio de nombres `billingProfiles`), `frontend/src/i18n/zones.ts`

**Interfaces — Produces:**
```ts
export type EcuadorIdKind = 'CEDULA' | 'RUC_NATURAL' | 'RUC_COMPANY' | 'RUC_PUBLIC';
export function ecuadorIdKind(raw: string): EcuadorIdKind | null;
export function isValidEcuadorId(raw: string): boolean;
export function matchesIdType(type: IdType, raw: string): boolean;

export type IdType = 'CEDULA' | 'RUC';
export type ProfileScope = 'INSTITUTION' | 'PERSONAL';
export interface ProfileData { idType: IdType; identification: string; name: string; address: string; phone: string; email: string }
export interface BillingProfile { id: string; label: string | null; isDefault: boolean; data: ProfileData; updatedAt: string }
export interface ProfileListing { profiles: BillingProfile[]; canSave: boolean; max: number }
export const billingProfilesApi: { list(scope): Promise<ProfileListing>; create(body): Promise<BillingProfile>; update(id, body): Promise<BillingProfile>; remove(id): Promise<void> };
export function useBillingProfiles(scope: ProfileScope, initialData?: ProfileListing);

// components/billing/billing-fields.tsx
export type ProfileErrors = Partial<Record<keyof ProfileData, 'required' | 'tooLong' | 'emailInvalid' | 'identification' | 'idTypeMismatch'>>;
export function validateProfileData(v: ProfileData): ProfileErrors;      // recorta antes de validar; mismos topes que el backend
export function maskIdentification(id: string): string;                  // todo «•» salvo los 4 últimos
export function BillingFields(p: { idPrefix: string; values: ProfileData; errors: ProfileErrors; disabled?: boolean; onChange(v: ProfileData): void }): JSX.Element;
export function ProfilesDialog(p: { scope: ProfileScope; open: boolean; onOpenChange(o: boolean): void }): JSX.Element;
```
`BillingFields`: rejilla `sm:grid-cols-2` — tipo (`Select`) + identificación; nombre o razón social a todo el ancho; teléfono + correo; dirección a todo el ancho; `autoComplete` como hoy; la etiqueta del nombre cambia a «Razón social» con un RUC de sociedad o público reconocido.

- [ ] **Step 1: pruebas que fallan:** `ecuador-id.test.ts` con los mismos valores de la Tarea 1; `billing-fields.test.tsx`: `validateProfileData` marca `idTypeMismatch` con `CEDULA` + RUC, `maskIdentification('1791234561001') === '•••••••••1001'`, cada campo tiene su `label` y su error asociado, sin violaciones de accesibilidad; `profiles-dialog.test.tsx`: lista, editar (`PUT`), borrar con confirmación (`DELETE`), estado vacío.
- [ ] **Step 2:** `cd frontend && npx vitest run src/lib/pagoplux/ecuador-id.test.ts src/components/billing` → FALLA.
- [ ] **Step 3:** implementar.
- [ ] **Step 4:** el mismo comando + `npx vitest run src/i18n/zones.test.ts` → PASA; `npm run typecheck` limpio.
- [ ] **Step 5: Commit** — `feat(frontend): formulario compacto y perfiles de facturación reutilizables`

### Task 5: Hook del Paybox: apertura directa y reintento sin perder datos

**Files:**
- Modify: `frontend/src/lib/pagoplux/hooks.ts`
- Test: `frontend/src/lib/pagoplux/hooks.test.tsx` (nuevo)

**Interfaces — Produces:** `usePagoPluxCheckout` devuelve además `manualOpen: boolean`. Cambios de comportamiento:
- Tras `Data.init`/`Data.reload`, `submit` llama a `open()` solo: clic en `#pay` en el siguiente cuadro de animación; se da la ventana por abierta cuando `#modalPaybox` tiene contenido; si a los **2000 ms** (`openTimeoutMs`, opción nueva) no lo tiene, `manualOpen = true`. La fase sigue siendo `ready` mientras hay un pedido listo.
- `submit(payer)` con un pedido `ready` y **el mismo pagador** no crea otro pedido: solo `open()`. Con otro pagador crea uno nuevo y usa `Data.reload`.
- `restart()` también vale desde `expired`.
- Un `onAuthorize` sin `succeeded` deja la fase en `ready` con `error.kind = 'callback'` (hoy pasa a `error`), para que el mismo botón reintente.

- [ ] **Step 1: pruebas que fallan:** `opensThePayboxWithoutASecondClick` (un `#pay` de prueba recibe un clic tras `submit`), `fallsBackToManualOpenAfterTimeout`, `samePayerReopensWithoutNewIntent` (un solo `POST …/intents`), `changedPayerCreatesNewIntentAndReloads`, `rejectedCallbackKeepsReady`, `restartFromExpired`.
- [ ] **Step 2:** `npx vitest run src/lib/pagoplux/hooks.test.tsx` → FALLA.
- [ ] **Step 3:** implementar.
- [ ] **Step 4:** PASA.
- [ ] **Step 5: Commit** — `feat(pagoplux): el Paybox se abre en el mismo clic y reintenta sin repetir el pedido`

### Task 6: `/pagar` como checkout único

**Files:**
- Modify: `frontend/src/app/tenant/pagar/page.tsx`, `checkout-view.tsx`, `checkout-view.test.tsx`, `lazy-checkout-view.tsx`
- Create: `frontend/src/app/tenant/pagar/{order-summary,method-picker,billing-section,payment-result}.tsx`
- Create: `frontend/src/lib/billing/checkout-options.ts` (tipos de la Tarea 3), `frontend/src/lib/billing/checkout-memory.ts`, `frontend/src/lib/billing/checkout-errors.ts` (el `checkoutMessage` que hoy vive en `billing-view.tsx`)
- Create: `frontend/public/payments/pagoplux.svg`, `paypal.svg`
- Modify: `frontend/messages/es.json`, `en.json` (`pagar`), `frontend/src/lib/membership/types.ts` (`pagoPluxTaxIncluded`)

**Interfaces — Consumes:** Tareas 3, 4 y 5. **Produces:**
```ts
// lib/billing/checkout-memory.ts — todo con try/catch: almacenamiento bloqueado = sin memoria
export function lastProvider(): 'PAGOPLUX' | 'PAYPAL' | null;            // localStorage 'checkout:provider'
export function rememberProvider(p: 'PAGOPLUX' | 'PAYPAL'): void;
export function rememberCheckout(c: { purpose: PaymentPurpose; ref: string }): void;   // sessionStorage 'checkout:last'
export function lastCheckout(): { purpose: PaymentPurpose; ref: string } | null;
export function forgetCheckout(): void;

export interface CheckoutSummary { title: string; lines: string[]; amountCents: number; taxIncluded: boolean; recurrence: 'ONE_TIME' | 'PREPAID_MONTH' | 'PREPAID_YEAR' | 'MEMBERSHIP' }
export interface CheckoutViewProps {
  purpose: PaymentPurpose; purposeRef: string; returnTo: string; nonce: string; signedIn: boolean; locale: string; tenantName: string;
  summary: CheckoutSummary; methods: CheckoutMethod[]; profiles: ProfileListing | null; scope: ProfileScope | null;
  prefill?: Partial<ProfileData>; resumeIntent?: string; pollMs?: number; pollTimeoutMs?: number;
}
```
Servidor (`page.tsx`): `PLAN`/`PACK` ⇒ `serverApi('/api/tenant/billing/checkout/options?…')` y `…/billing-profiles?scope=INSTITUTION` en paralelo; `MEMBERSHIP` ⇒ oferta pública, un solo medio `PAGOPLUX` y, con sesión, `…?scope=PERSONAL`. 404 de opciones ⇒ `notFound()`. Fallo al leer perfiles ⇒ `profiles = null` (checkout sin perfiles, no error). Contenedor `max-w-4xl`, dos columnas desde `lg`.

Vista (spec §5.2, §5.3, §5.5):
- Medios: `RadioGroup` (`options[].disabled` con el motivo en `description`); con uno solo, tarjeta sin radios; sin ninguno disponible, resumen + motivo + «Volver» y nada más. Preselección `lastProvider()` si está disponible; si no, el primero disponible.
- Facturación (solo PagoPlux): sin perfiles ⇒ `BillingFields` + casilla sin marcar «Guardar estos datos para futuras compras» (solo si `profiles?.canSave`); con perfiles ⇒ tarjeta del predeterminado con «Cambiar» y «Editar», «Añadir otro» y «Usar otros datos solo esta vez».
- Botón: «Pagar {importe} con PagoPlux» / «Continuar con PayPal» / «Abrir la ventana de pago» (con `manualOpen`). Deshabilitado mientras hay algo en curso.
- Clic con PagoPlux: validar → guardar o actualizar el perfil si procede (si falla: aviso `profileNotSaved` y se sigue) → `submit(payer)`.
- Clic con PayPal: `PLAN` ⇒ `billingApi.checkout(code, period)`; `PACK` ⇒ `billingApi.packCheckout(code)`; exigir `https://`; `rememberCheckout`; `rememberProvider`; `location.assign`; mantener ocupado 5 s. Con `PLAN` y plan vigente de pago se muestra el texto de `useChangePreview` (el `confirmBody` de hoy) bajo los medios.
- Resultado: `paid` con «Volver a Cobros» (enlace principal a `returnTo`) y «Ver historial de pagos» (`/admin/billing#billing-payments-title`, solo `PLAN`/`PACK`); `expired` con «Empezar de nuevo»; `review`, `verifying`, `processing`, `resuming` como hoy.
- Línea «solo en español» bajo el botón, solo con PagoPlux y `locale !== 'es'`.

- [ ] **Step 1: pruebas que fallan** en `checkout-view.test.tsx` (se conservan las de reanudación, reclamo y estados finales, adaptadas a las props nuevas):
  - `firstPurchaseShowsSummaryMethodsAndForm` — nombre del paquete, «US$ 7,00», «Pago único», radios, formulario, casilla sin marcar
  - `savedProfilePaysWithOneClickAndNoTyping` — un clic ⇒ `POST …/intents` con los datos del perfil y `#pay` pulsado
  - `savingProfileSendsConsentThenCreatesIntent` — orden: `POST billing-profiles` (`consent: true`) y luego `POST …/intents`
  - `profileSaveFailureStillPays` — 500 al guardar ⇒ aviso y el pedido se crea
  - `editedProfileIsUpdatedBeforePaying` — `PUT`; con 404 se paga igual «solo esta vez» (Review Focus 2)
  - `invalidSavedProfileOpensInEditWithFieldError` (Review Focus 1)
  - `doubleClickCreatesOneProfileAndOneIntent` (Review Focus 3)
  - `paypalCallsCheckoutAndNavigates` — `PACK` y `PLAN`; `checkout:last` guardado; sin formulario de facturación visible
  - `unavailableMethodIsDisabledWithReason` y `noMethodAvailableShowsReasonAndBack`
  - `lastProviderIsPreselectedWhenAvailable` y `blockedStorageFallsBackToDefault` (Review Focus 5; `Storage.prototype.getItem` lanza)
  - `closedPayboxKeepsDataAndRetries` — tras `callback`, el formulario conserva los valores y el botón sigue activo
  - `expiredOffersStartAgain`, `paidLinksBackAndToHistory`
  - `noA11yViolations` en formulario, perfil guardado y resultado
- [ ] **Step 2:** `npx vitest run src/app/tenant/pagar` → FALLA.
- [ ] **Step 3:** implementar.
- [ ] **Step 4:** `npx vitest run src/app/tenant/pagar src/lib/billing src/i18n/zones.test.ts && npm run typecheck && npm run lint` → PASA.
- [ ] **Step 5: Commit** — `feat(checkout): /pagar une resumen, medio de pago y facturación en una sola pantalla`

### Task 7: `/admin/billing`, cuadrícula de planes y «Mi membresía»

**Files:**
- Modify: `frontend/src/app/tenant/(app)/admin/billing/billing-view.tsx`, `billing-view.test.tsx`, `plan-grid.tsx`, `plan-grid.test.tsx`, `page.tsx`
- Modify: `frontend/src/app/tenant/(app)/profile/membership/my-membership.tsx`, `my-membership.test.tsx`
- Modify: `frontend/messages/es.json`, `en.json` (`admin.billing`: se retiran las claves de los dos diálogos de compra)

Cambios:
- «Comprar» ⇒ `goToCheckout(checkoutUrl('PACK', p.code, '/admin/billing'))`; «Elegir» ⇒ `goToCheckout(checkoutUrl('PLAN', `${code}:${period}`, '/admin/billing'))`. Se eliminan los dos `AlertDialog` de compra, `confirmBuy`, `confirmChoose`, `planBody`, `confirmBody`, `useCheckout`, `usePackCheckout`, `useChangePreview` y `busyCode`. Cancelar y mantener plan no cambian.
- Avisos `returnCancelled` y `packCancelled`: con `lastCheckout()` añaden la acción «Volver al checkout» (`<a href>` a `checkoutUrl(...)`). Un retorno con éxito llama a `forgetCheckout()`.
- Bajo el historial: «Datos de facturación guardados: {n} · Gestionar» ⇒ `LazyProfilesDialog scope="INSTITUTION"` (la cuenta sale de `useBillingProfiles('INSTITUTION')`; la línea no aparece si la lectura falla).
- «Mi membresía»: la misma línea con `scope="PERSONAL"`, solo si hay al menos un perfil.

- [ ] **Step 1: pruebas que fallan:** `buyNavigatesStraightToCheckout` (sin diálogo; `location.assign` con `/pagar?purpose=PACK&ref=AI_1000&return=%2Fadmin%2Fbilling`), `choosePlanNavigatesWithPeriod`, `cancelledPackOffersBackToCheckout`, `successfulReturnForgetsCheckout`, `profilesLineOpensManager`, `blockedStorageShowsPlainCancelAlert` (Review Focus 5), y en `my-membership.test.tsx` `profilesLineOnlyWithSavedProfiles`. Se borran las pruebas de los diálogos de compra.
- [ ] **Step 2:** `npx vitest run "src/app/tenant/(app)/admin/billing" "src/app/tenant/(app)/profile/membership"` → FALLA.
- [ ] **Step 3:** implementar.
- [ ] **Step 4:** el mismo comando + `npm run typecheck && npm run lint` → PASA.
- [ ] **Step 5: Commit** — `feat(billing): comprar lleva directo al checkout y se puede volver tras cancelar en PayPal`

### Task 8: e2e y verificación completa

**Files:**
- Modify: `frontend/e2e/pagoplux-checkout.spec.ts`, `frontend/e2e/support/fake-paybox.ts` (el Paybox falso abre su ventana al recibir el clic en `#pay`)

- [ ] **Step 1:** adaptar la spec: primera compra (rellena, marca «Guardar», un clic, aviso simulado ⇒ «Pago confirmado» y créditos acreditados); segunda compra (cero campos, un clic); cerrar el Paybox y reintentar conserva los datos; `expectAccessible` en el checkout; reflujo a 375 px sin desplazamiento horizontal.
- [ ] **Step 2:** `cd backend && ./mvnw -q test` → PASA entero.
- [ ] **Step 3:** `cd frontend && npm run lint && npm run typecheck && npm test` → PASA entero.
- [ ] **Step 4:** `npm run build` y comprobar el presupuesto de bundle de las rutas de cobros como lo hace el proyecto (README del frontend); `/admin/billing` no debe crecer.
- [ ] **Step 5:** levantar backend y frontend en local, recorrer con el navegador los escenarios 1, 2, 3, 5, 6, 10 y 11 de la spec §7 y guardar capturas de escritorio y móvil; `npm run e2e -- pagoplux-checkout` si el entorno e2e está disponible (si no, decirlo).
- [ ] **Step 6: Commit** — `test(e2e): checkout único con perfil guardado y reintento`

### Task 9: Memoria y documentación

**Files:**
- Create: `memory/decisions/0136-checkout-unico-en-pagar.md`, `memory/decisions/0137-perfiles-de-facturacion-guardados-con-consentimiento.md` (enmienda la spec de PagoPlux §4.2)
- Modify: `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/00-index.md`, `memory/decisions/README.md`, `docs/deploy.md` (sección nueva: V64 aditiva, sin variables), `CHANGELOG.md`, la spec (estado «aprobada e implementada») y `docs/superpowers/specs/2026-11-18-pagoplux-diseno.md` §4.2 (nota de enmienda)

- [ ] **Step 1:** escribir las notas con la skill `obsidian:obsidian-markdown` (propiedades `tipo`, `estado`, `fecha`, `tags`; wikilinks).
- [ ] **Step 2:** resumen final para el dueño: pantallas eliminadas o unidas, componentes tocados, cambios de persistencia, pruebas ejecutadas con su resultado y limitaciones (sandbox de PagoPlux, apertura directa del Paybox, RUC de sociedad sin probar contra el aviso, logotipos provisionales).
- [ ] **Step 3: Commit** — `docs(memoria): checkout único y perfiles de facturación`
