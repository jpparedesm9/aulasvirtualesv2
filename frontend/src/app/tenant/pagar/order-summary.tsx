'use client';
import { useTranslations } from 'next-intl';
import { Card } from '@/components/ui';
import type { CheckoutProvider, CheckoutSummary } from '@/lib/billing/checkout-options';
import { formatUsd } from '@/lib/billing/money';
import type { PaymentPurpose } from '@/lib/pagoplux/types';

export interface OrderSummaryProps {
  purpose: PaymentPurpose;
  summary: CheckoutSummary;
  /** Medio elegido: un plan con PayPal se describe como suscripción que se renueva. `null` si no hay ninguno disponible. */
  provider: CheckoutProvider | null;
  locale: string;
}

/** Clave de la recurrencia en palabras según el medio (spec §5.2). */
function recurrenceKey(summary: CheckoutSummary, provider: CheckoutProvider | null) {
  if (provider === 'PAYPAL' && summary.recurrence === 'PREPAID_MONTH') return 'SUBSCRIPTION_MONTH' as const;
  if (provider === 'PAYPAL' && summary.recurrence === 'PREPAID_YEAR') return 'SUBSCRIPTION_YEAR' as const;
  return summary.recurrence;
}

/** Qué se compra, cuánto y cada cuánto. Informativo: el importe que se cobra lo fija el servidor al crear el pedido o la orden. */
export function OrderSummary({ purpose, summary, provider, locale }: OrderSummaryProps) {
  const t = useTranslations('pagar');
  // «IVA incluido» es el modo de impuesto de PagoPlux: con PayPal no se dice nada del impuesto
  const taxIncluded = summary.taxIncluded && provider !== 'PAYPAL';
  return (
    <Card padding="none" className="p-8">
      <section aria-labelledby="pagar-summary-title" className="grid gap-6">
        <h2 id="pagar-summary-title" className="text-sm font-medium text-fg-muted">{t('summary.title')}</h2>
        <div className="grid gap-2">
          <p className="text-2xs font-medium text-fg-subtle">{t(`purpose.${purpose}`)}</p>
          <p className="text-base font-semibold tracking-tight text-pretty text-fg-primary">{summary.title}</p>
          {summary.lines.length > 0 ? (
            <ul className="grid gap-1 text-sm text-fg-muted">
              {summary.lines.map((line) => <li key={line}>{line}</li>)}
            </ul>
          ) : null}
          <p className="text-sm text-fg-default">{t(`summary.recurrence.${recurrenceKey(summary, provider)}`)}</p>
        </div>
        <div className="grid gap-1 border-t border-border-subtle pt-6">
          <dl className="flex items-baseline justify-between gap-6">
            <dt className="text-sm text-fg-muted">{t('summary.total')}</dt>
            <dd className="text-xl font-semibold tracking-tight text-fg-primary tabular-nums">{formatUsd(summary.amountCents, locale)}</dd>
          </dl>
          {taxIncluded ? <p className="text-right text-xs text-fg-muted">{t('summary.taxIncluded')}</p> : null}
        </div>
      </section>
    </Card>
  );
}
