import { getLocale, getTranslations } from 'next-intl/server';
import { notFound, redirect } from 'next/navigation';
import { Brand } from '@/components/app/brand';
import { getMe, getSession, requireCapability } from '@/lib/auth/server';
import type { ProfileData, ProfileListing, ProfileScope } from '@/lib/billing-profiles/types';
import { checkoutOptionsPath, type CheckoutMethod, type CheckoutOptions, type CheckoutSummary } from '@/lib/billing/checkout-options';
import type { BillingOverview, CreditKind, SubscriptionSource } from '@/lib/billing/types';
import { getPublicMembership } from '@/lib/membership/server';
import type { PublicMembership } from '@/lib/membership/types';
import { checkoutUrl, safeReturn } from '@/lib/pagoplux/checkout-url';
import { PAYMENT_PURPOSES, type PaymentPurpose } from '@/lib/pagoplux/types';
import { tenantRequest } from '@/lib/tenant/request';
import { fetchBackend, getTenant, getTheme } from '@/lib/tenant/server';
import type { MeResponse } from '@/lib/tenant/types';
import { LazyCheckoutView } from './lazy-checkout-view';

/**
 * File: tenant/pagar/page.tsx
 *
 * Página de servidor de `/pagar`, el checkout único de planes, paquetes y membresía. Valida los parámetros de la URL, lee del backend lo que
 * necesita cada propósito y entrega todo a <LazyCheckoutView>.
 */

/**
 * Constant: dynamic
 *
 * Lleva datos de facturación: nunca se cachea (el proxy añade además `Cache-Control: no-store`).
 */
export const dynamic = 'force-dynamic';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
/**
 * Constant: CODE_REF
 *
 * `<plan>:<MONTHLY|ANNUAL>` o código de paquete (el backend lo valida al cotizar); solo caracteres de código, ≤ 200 como `IntentBody`.
 */
const CODE_REF = /^[A-Za-z0-9_.:-]{1,200}$/;
/**
 * Constant: DEFAULT_RETURN
 *
 * Regreso por defecto si la URL no trae `return` (las URL que arma la aplicación siempre lo traen).
 */
const DEFAULT_RETURN: Record<PaymentPurpose, string> = { PLAN: '/admin/billing', PACK: '/admin/billing', MEMBERSHIP: '/profile/membership' };
/**
 * Function: membershipMethods
 *
 * La membresía solo se paga con PagoPlux en `/pagar` (el medio quedó fijado al crear la suscripción); disponible si la oferta está activa y
 * PagoPlux también: si no, la página lo dice antes de pedir los datos (el pedido lo rechazaría igual).
 */
function membershipMethods(offer: PublicMembership): CheckoutMethod[] {
  return [{ provider: 'PAGOPLUX', available: offer.enabled && offer.pagoPluxEnabled, reason: null, periodEnd: null }];
}

type Params = { purpose?: string | string[]; ref?: string | string[]; return?: string | string[]; intent?: string | string[] };
type T = Awaited<ReturnType<typeof getTranslations<'pagar'>>>;
const first = (v: string | string[] | undefined) => (Array.isArray(v) ? v[0] : v);
const isPurpose = (v: string | undefined): v is PaymentPurpose => (PAYMENT_PURPOSES as readonly (string | undefined)[]).includes(v);

/**
 * Function: loadOptions
 *
 * Opciones del checkout: cualquier 4xx (producto desconocido, no a la venta, `ref` mal formada) ⇒ 404; un 5xx cae en error.tsx.
 */
async function loadOptions(host: string, access: string, purpose: 'PLAN' | 'PACK', ref: string): Promise<CheckoutOptions> {
  const res = await fetchBackend(checkoutOptionsPath(purpose, ref), { host, accessToken: access, cache: 'no-store' });
  if (res.status >= 400 && res.status < 500) notFound();
  if (!res.ok) throw new Error(`checkout options → ${res.status}`);
  return (await res.json()) as CheckoutOptions;
}

/**
 * Function: loadProfiles
 *
 * Perfiles guardados del ámbito; si la lectura falla, el checkout sigue sin perfiles (nunca es un error de la página).
 */
async function loadProfiles(host: string, access: string, scope: ProfileScope): Promise<ProfileListing | null> {
  try {
    const res = await fetchBackend(`/api/tenant/billing-profiles?scope=${scope}`, { host, accessToken: access, cache: 'no-store' });
    return res.ok ? ((await res.json()) as ProfileListing) : null;
  } catch {
    return null;
  }
}

/**
 * Function: loadCurrentPlanSource
 *
 * Fuente del plan de pago vigente (solo para explicar un cambio de plan con PayPal); sin él o si falla, `null` (texto neutro). El plan
 * `FREE` o sin suscripción vigente también da `null`.
 */
async function loadCurrentPlanSource(host: string, access: string): Promise<SubscriptionSource | null> {
  try {
    const res = await fetchBackend('/api/tenant/billing', { host, accessToken: access, cache: 'no-store' });
    if (!res.ok) return null;
    const ov = (await res.json()) as BillingOverview;
    return ov.entitlement.planCode !== 'FREE' && ov.current ? ov.current.source : null;
  } catch {
    return null;
  }
}

function units(t: T, kind: CreditKind, n: number): string {
  return t(`summary.lines.${kind}`, { n });
}

/**
 * Function: summaryOf
 *
 * Resumen de un plan o paquete con lo que incluye (spec §5.2), ya en el idioma de la persona. Un paquete es `ONE_TIME`; un plan es un
 * prepago de un año (`PREPAID_YEAR`) o de un mes (`PREPAID_MONTH`) según su periodo.
 */
function summaryOf(t: T, o: CheckoutOptions): CheckoutSummary {
  const lines: string[] = [];
  if (o.pack) {
    lines.push(units(t, o.pack.kind, o.pack.units));
    if (o.pack.bonusKind && o.pack.bonusUnits) lines.push(t('summary.lines.bonus', { units: units(t, o.pack.bonusKind, o.pack.bonusUnits) }));
  }
  if (o.plan) {
    lines.push(o.plan.maxUsers === null ? t('summary.lines.usersUnlimited') : t('summary.lines.users', { n: o.plan.maxUsers }));
    if (o.plan.aiCallsMonth) lines.push(t('summary.lines.aiMonth', { n: o.plan.aiCallsMonth }));
    if (o.plan.meetingMinutesMonth) lines.push(t('summary.lines.meetingMonth', { n: o.plan.meetingMinutesMonth }));
  }
  const recurrence = o.purpose === 'PACK' ? 'ONE_TIME' : o.period === 'ANNUAL' ? 'PREPAID_YEAR' : 'PREPAID_MONTH';
  return { title: o.title, lines, amountCents: o.amountCents, taxIncluded: o.taxIncluded, recurrence };
}

/**
 * Function: PagarPage
 *
 * Checkout único (spec §5.2): resumen, medio de pago, datos de facturación y un botón. Se llega con navegación completa (`goToCheckout`):
 * solo este documento lleva la CSP que admite el Paybox. `PLAN`/`PACK` exigen `billing:manage`; `MEMBERSHIP` admite el alta pública sin
 * sesión y, con sesión, prellena los datos y ofrece los perfiles personales.
 *
 * Responde 404 si `purpose` o `ref` no son válidos (en `MEMBERSHIP`, `ref` debe ser un UUID) o si la institución no existe; redirige a
 * `/forbidden` si paga una sesión que no es de usuario de la institución. El parámetro `intent` solo se admite con forma de UUID.
 */
export default async function PagarPage({ searchParams }: { searchParams: Promise<Params> }) {
  const sp = await searchParams;
  const purpose = first(sp.purpose);
  const ref = first(sp.ref) ?? '';
  if (!isPurpose(purpose) || !CODE_REF.test(ref) || (purpose === 'MEMBERSHIP' && !UUID.test(ref))) notFound();
  const returnTo = safeReturn(first(sp.return) ?? DEFAULT_RETURN[purpose]);
  // el pedido que la propia página puso en la URL tras crearlo: solo un UUID (el servidor decide si existe y es de esta institución)
  const intent = first(sp.intent);
  const resumeIntent = intent && UUID.test(intent) ? intent : undefined;

  const { host, nonce } = await tenantRequest();
  const [tenant, theme, t, locale] = await Promise.all([getTenant(host), getTheme(host), getTranslations('pagar'), getLocale()]);
  if (!tenant) notFound();

  let me: MeResponse | null;
  let summary: CheckoutSummary;
  let methods: CheckoutMethod[];
  let profiles: ProfileListing | null = null;
  let scope: ProfileScope | null = null;
  let currentPlanSource: SubscriptionSource | null = null;
  /** La referencia que viaja al pedido y se recuerda: la canónica del servidor para `PLAN`/`PACK` (no la de la URL tal cual). */
  let purposeRef = ref;
  let membershipPayPal = false;
  if (purpose === 'MEMBERSHIP') {
    const [user, session] = await Promise.all([getMe().catch(() => null), getSession()]);
    me = user;
    // con sesión de usuario: sus perfiles personales en esta institución (sin sesión, formulario sin casilla de guardar)
    const access = me?.kind === 'USER' ? session?.access ?? null : null;
    if (access) scope = 'PERSONAL';
    // sin caché: el precio del resumen y si se puede pagar no pueden ir atrasados respecto de lo que cobrará el pedido
    const [offer, listing] = await Promise.all([getPublicMembership(host, { fresh: true }), access ? loadProfiles(host, access, 'PERSONAL') : null]);
    if (!offer) throw new Error('membership offer unavailable');
    profiles = listing;
    summary = { title: offer.title ?? t('purpose.MEMBERSHIP'), lines: [], amountCents: offer.priceCents, taxIncluded: offer.pagoPluxTaxIncluded, recurrence: 'MEMBERSHIP' };
    methods = membershipMethods(offer);
    membershipPayPal = offer.paypalConfigured;
  } else {
    // las tres lecturas salen a la vez que /me; el permiso se sigue comprobando con /me
    const { me: user, data } = await requireCapability(checkoutUrl(purpose, ref, returnTo), 'billing:manage', (access) => Promise.all([
      loadOptions(host, access, purpose, ref), loadProfiles(host, access, 'INSTITUTION'), purpose === 'PLAN' ? loadCurrentPlanSource(host, access) : null,
    ]));
    // paga un usuario de la institución: una sesión de plataforma no cobra aquí (el backend respondería 403)
    if (user.kind !== 'USER') redirect('/forbidden');
    me = user;
    const [options, listing, source] = data;
    summary = summaryOf(t, options);
    methods = options.methods;
    purposeRef = options.ref;
    profiles = listing;
    scope = 'INSTITUTION';
    currentPlanSource = source;
  }
  const signedIn = me?.kind === 'USER';
  const prefill: Partial<ProfileData> | undefined = signedIn && me ? { identification: me.nationalId ?? '', name: me.displayName, email: me.email } : undefined;

  return (
    <main className="min-h-dvh bg-bg-app px-6 py-9 sm:px-9 sm:py-11">
      <div className="mx-auto grid w-full max-w-4xl gap-9">
        {/* Sin enlace: salir de /pagar es siempre una navegación completa (el «Volver» de la vista), así la CSP de pago no se queda en la app. */}
        <Brand name={tenant.name} logoUrl={theme.logoUrl} size={36} />
        <h1 className="text-2xl font-semibold tracking-tight text-fg-primary">{t('title')}</h1>
        <LazyCheckoutView purpose={purpose} purposeRef={purposeRef} returnTo={returnTo} nonce={nonce} signedIn={signedIn} locale={locale} tenantName={tenant.name}
          summary={summary} methods={methods} profiles={profiles} scope={scope} prefill={prefill} resumeIntent={resumeIntent} currentPlanSource={currentPlanSource}
          membershipPayPal={membershipPayPal} />
      </div>
    </main>
  );
}
