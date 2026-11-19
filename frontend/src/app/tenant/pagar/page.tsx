import { getTranslations } from 'next-intl/server';
import { notFound, redirect } from 'next/navigation';
import { Brand } from '@/components/app/brand';
import { getMe, requireCapability } from '@/lib/auth/server';
import { checkoutUrl, safeReturn } from '@/lib/pagoplux/checkout-url';
import { PAYMENT_PURPOSES, type Payer, type PaymentPurpose } from '@/lib/pagoplux/types';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import type { MeResponse } from '@/lib/tenant/types';
import { LazyCheckoutView } from './lazy-checkout-view';

/** Lleva datos de facturación: nunca se cachea (el proxy añade además `Cache-Control: no-store`). */
export const dynamic = 'force-dynamic';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
/** `<plan>:<MONTHLY|ANNUAL>` o código de paquete (el backend lo valida al cotizar); solo caracteres de código, ≤ 200 como `IntentBody`. */
const CODE_REF = /^[A-Za-z0-9_.:-]{1,200}$/;
/** Regreso por defecto si la URL no trae `return` (las URL que arma la aplicación siempre lo traen). */
const DEFAULT_RETURN: Record<PaymentPurpose, string> = { PLAN: '/admin/billing', PACK: '/admin/billing', MEMBERSHIP: '/profile/membership' };

type Params = { purpose?: string | string[]; ref?: string | string[]; return?: string | string[]; intent?: string | string[] };
const first = (v: string | string[] | undefined) => (Array.isArray(v) ? v[0] : v);
const isPurpose = (v: string | undefined): v is PaymentPurpose => (PAYMENT_PURPOSES as readonly (string | undefined)[]).includes(v);

/**
 * Página de pago con PagoPlux (spec §4.4, §5 y §7). Se llega con navegación completa (`goToCheckout`): solo este documento lleva la CSP que
 * admite el Paybox. `PLAN`/`PACK` exigen `billing:manage`; `MEMBERSHIP` admite el alta pública sin sesión y, con sesión, prellena los datos.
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

  let me: MeResponse | null;
  if (purpose === 'MEMBERSHIP') {
    me = await getMe().catch(() => null);
  } else {
    ({ me } = await requireCapability(checkoutUrl(purpose, ref, returnTo), 'billing:manage'));
    // paga un usuario de la institución: una sesión de plataforma no cobra aquí (el backend respondería 403)
    if (me.kind !== 'USER') redirect('/forbidden');
  }

  const { host, nonce } = await tenantRequest();
  const [tenant, theme, t] = await Promise.all([getTenant(host), getTheme(host), getTranslations('pagar')]);
  if (!tenant) notFound();
  const signedIn = me?.kind === 'USER';
  const prefill: Partial<Payer> | undefined = signedIn && me ? { identification: me.nationalId ?? '', name: me.displayName, email: me.email } : undefined;

  return (
    <main className="flex min-h-dvh items-center justify-center bg-bg-app p-6">
      <div className="w-full max-w-xl">
        {/* Sin enlace: salir de /pagar es siempre una navegación completa (el «Volver» de la vista), así la CSP de pago no se queda en la app. */}
        <div className="mb-8 flex justify-center"><Brand name={tenant.name} logoUrl={theme.logoUrl} size={40} /></div>
        <section className="rounded-2xl bg-bg-surface p-9 shadow-sm ring-1 ring-inset ring-border-subtle">
          <h1 className="text-xl font-semibold tracking-tight text-fg-primary">{t('title')}</h1>
          <p className="mt-2 text-sm text-fg-muted">{t(`purpose.${purpose}`)}</p>
          <div className="mt-8">
            <LazyCheckoutView purpose={purpose} purposeRef={ref} returnTo={returnTo} nonce={nonce} signedIn={signedIn} prefill={prefill} resumeIntent={resumeIntent} />
          </div>
        </section>
      </div>
    </main>
  );
}
