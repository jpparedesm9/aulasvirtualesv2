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
 * Server page for `/pagar`, the single checkout for plans, packages and membership. It validates the URL parameters, reads from the backend what
 * each purpose needs and hands everything to <LazyCheckoutView>.
 */

/**
 * Constant: dynamic
 *
 * It carries billing data: it is never cached (the proxy also adds `Cache-Control: no-store`).
 */
export const dynamic = 'force-dynamic';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
/**
 * Constant: CODE_REF
 *
 * `<plan>:<MONTHLY|ANNUAL>` or package code (the backend validates it when quoting); code characters only, ≤ 200 like `IntentBody`.
 */
const CODE_REF = /^[A-Za-z0-9_.:-]{1,200}$/;
/**
 * Constant: DEFAULT_RETURN
 *
 * Default return if the URL carries no `return` (the URLs the application builds always carry it).
 */
const DEFAULT_RETURN: Record<PaymentPurpose, string> = { PLAN: '/admin/billing', PACK: '/admin/billing', MEMBERSHIP: '/profile/membership' };
/**
 * Function: membershipMethods
 *
 * Membership is paid only with PagoPlux at `/pagar` (the method was fixed when the subscription was created); available if the offer is active and
 * PagoPlux is too: otherwise the page says so before asking for the data (the order would reject it anyway).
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
 * Checkout options: any 4xx (unknown product, not for sale, malformed `ref`) ⇒ 404; a 5xx falls into error.tsx.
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
 * Saved profiles of the scope; if the read fails, the checkout continues without profiles (it is never a page error).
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
 * Source of the current payment plan (only to explain a plan change with PayPal); without it or if it fails, `null` (neutral text). The `FREE`
 * plan or no current subscription also gives `null`.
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
 * Summary of a plan or package with what it includes (spec §5.2), already in the person's language. A package is `ONE_TIME`; a plan is a
 * one-year prepaid (`PREPAID_YEAR`) or one-month prepaid (`PREPAID_MONTH`) according to its period.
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
 * Single checkout (spec §5.2): summary, payment method, billing data and a button. It is reached with a full navigation (`goToCheckout`):
 * only this document carries the CSP that admits the Paybox. `PLAN`/`PACK` require `billing:manage`; `MEMBERSHIP` allows public sign-up without a
 * session and, with a session, prefills the data and offers the personal profiles.
 *
 * Responds 404 if `purpose` or `ref` are not valid (in `MEMBERSHIP`, `ref` must be a UUID) or if the institution does not exist; redirects to
 * `/forbidden` if the payer is a session that is not an institution user. The `intent` parameter is only accepted in UUID form.
 */
export default async function PagarPage({ searchParams }: { searchParams: Promise<Params> }) {
  const sp = await searchParams;
  const purpose = first(sp.purpose);
  const ref = first(sp.ref) ?? '';
  if (!isPurpose(purpose) || !CODE_REF.test(ref) || (purpose === 'MEMBERSHIP' && !UUID.test(ref))) notFound();
  const returnTo = safeReturn(first(sp.return) ?? DEFAULT_RETURN[purpose]);
  // the order the page itself put in the URL after creating it: only a UUID (the server decides whether it exists and belongs to this institution)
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
  /** The reference that travels with the order and is remembered: the server's canonical one for `PLAN`/`PACK` (not the URL's as-is). */
  let purposeRef = ref;
  let membershipPayPal = false;
  if (purpose === 'MEMBERSHIP') {
    const [user, session] = await Promise.all([getMe().catch(() => null), getSession()]);
    me = user;
    // with a user session: their personal profiles in this institution (without a session, a form with no save checkbox)
    const access = me?.kind === 'USER' ? session?.access ?? null : null;
    if (access) scope = 'PERSONAL';
    // no cache: the summary price and whether it can be paid must not lag behind what the order will charge
    const [offer, listing] = await Promise.all([getPublicMembership(host, { fresh: true }), access ? loadProfiles(host, access, 'PERSONAL') : null]);
    if (!offer) throw new Error('membership offer unavailable');
    profiles = listing;
    summary = { title: offer.title ?? t('purpose.MEMBERSHIP'), lines: [], amountCents: offer.priceCents, taxIncluded: offer.pagoPluxTaxIncluded, recurrence: 'MEMBERSHIP' };
    methods = membershipMethods(offer);
    membershipPayPal = offer.paypalConfigured;
  } else {
    // the three reads go out at the same time as /me; the permission is still checked with /me
    const { me: user, data } = await requireCapability(checkoutUrl(purpose, ref, returnTo), 'billing:manage', (access) => Promise.all([
      loadOptions(host, access, purpose, ref), loadProfiles(host, access, 'INSTITUTION'), purpose === 'PLAN' ? loadCurrentPlanSource(host, access) : null,
    ]));
    // an institution user pays: a platform session does not charge here (the backend would answer 403)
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
