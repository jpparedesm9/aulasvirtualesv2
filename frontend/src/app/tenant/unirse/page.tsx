import { getLocale, getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { AuthLayout } from '@/components/app/auth-layout';
import { Alert } from '@/components/ui/alert';
import { Link } from '@/components/ui/link';
import { getMe } from '@/lib/auth/server';
import { formatUsd } from '@/lib/billing/money';
import { getPublicMembership } from '@/lib/membership/server';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import { JoinForm } from './join-form';
import { SignedInJoin } from './signed-in-join';

/** Alta pública en la membresía de la institución (spec B §5). `?cancelado=1` es la `cancel_url` de PayPal. */
export default async function JoinPage({ searchParams }: { searchParams: Promise<{ cancelado?: string }> }) {
  const sp = await searchParams;
  const t = await getTranslations('membership.join');
  const locale = await getLocale();
  const { host } = await tenantRequest();
  const [tenant, theme, offer, me] = await Promise.all([getTenant(host), getTheme(host), getPublicMembership(host), getMe().catch(() => null)]);
  if (!tenant) notFound();
  const open = offer?.enabled === true;
  const free = offer?.priceCents === 0;
  const price = !offer ? undefined : free ? t('free') : t('perMonth', { price: formatUsd(offer.priceCents, locale) });
  const benefits = (offer?.benefits ?? '').split('\n').map((l) => l.trim()).filter(Boolean);
  return (
    <AuthLayout brand={{ name: tenant.name, logoUrl: theme.logoUrl }} width="xl" title={offer?.title || t('title', { name: tenant.name })}
      subtitle={open ? price : undefined} footer={me ? <Link href="/">{t('goHome')}</Link> : <Link href="/login">{t('haveAccount')}</Link>}>
      {!open || !offer ? <Alert tone="info">{t('closed')}</Alert> : (
        <div className="grid gap-8">
          {sp.cancelado ? <Alert tone="info">{t('paypalCancelled')}</Alert> : null}
          {benefits.length > 0 ? (
            <section aria-labelledby="join-benefits" className="grid gap-3">
              <h2 id="join-benefits" className="text-sm font-semibold text-fg-primary">{t('benefits')}</h2>
              <ul className="list-disc space-y-1 ps-6 text-sm text-fg-default">{benefits.map((b, i) => <li key={`${i}-${b}`}>{b}</li>)}</ul>
            </section>
          ) : null}
          {offer.courses.length > 0 ? (
            <section aria-labelledby="join-courses" className="grid gap-3">
              <h2 id="join-courses" className="text-sm font-semibold text-fg-primary">{t('courses', { count: offer.courses.length })}</h2>
              <ul className="grid gap-1 text-sm text-fg-default">{offer.courses.map((c) => <li key={c.id}>{c.fullName}</li>)}</ul>
            </section>
          ) : null}
          {me ? <SignedInJoin name={me.displayName} free={free} pagoPluxEnabled={offer.pagoPluxEnabled === true} paypalConfigured={offer.paypalConfigured !== false} /> : <JoinForm free={free} pagoPluxEnabled={offer.pagoPluxEnabled === true} paypalConfigured={offer.paypalConfigured !== false} />}
        </div>
      )}
    </AuthLayout>
  );
}
