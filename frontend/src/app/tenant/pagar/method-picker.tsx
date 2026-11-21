'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { Alert, RadioGroup } from '@/components/ui';
import type { CheckoutMethod, CheckoutMethodReason, CheckoutProvider } from '@/lib/billing/checkout-options';

const REASONS: readonly CheckoutMethodReason[] = ['PAYPAL_ACTIVE', 'PAGOPLUX_OTHER_PLAN', 'PAGOPLUX_PREPAID', 'SCHEDULED_CHANGE'];
/** Marcas locales (nada remoto: la CSP de `/pagar` no admite imágenes de terceros). Provisionales hasta tener los logotipos oficiales. */
const LOGO: Record<CheckoutProvider, string> = { PAGOPLUX: '/payments/pagoplux.svg', PAYPAL: '/payments/paypal.svg' };

export interface MethodPickerProps {
  methods: CheckoutMethod[];
  value: CheckoutProvider | null;
  onChange: (provider: CheckoutProvider) => void;
  disabled?: boolean;
}

/**
 * Medio de pago (spec §5.2): los medios configurados, con su motivo si no están disponibles para este producto. Con uno solo, la tarjeta
 * sin radios; sin ninguno disponible, solo los motivos (la vista no ofrece pagar).
 */
export function MethodPicker({ methods, value, onChange, disabled }: MethodPickerProps) {
  const t = useTranslations('pagar');
  const format = useFormatter();
  const reason = (m: CheckoutMethod): string => {
    const known = REASONS.find((r) => r === m.reason);
    if (known === 'PAGOPLUX_PREPAID' && m.periodEnd) return t('methods.unavailable.PAGOPLUX_PREPAID', { date: format.dateTime(new Date(m.periodEnd), { dateStyle: 'medium' }) });
    return known && known !== 'PAGOPLUX_PREPAID' ? t(`methods.unavailable.${known}`) : t('methods.unavailable.other');
  };
  const brand = (p: CheckoutProvider) => (
    <span className="flex flex-wrap items-center gap-x-5 gap-y-2">
      <img src={LOGO[p]} alt={t(`methods.${p}.name`)} width={72} height={24} className="h-8 w-auto" />
      <span>{t(`methods.${p}.detail`)}</span>
    </span>
  );
  const available = methods.filter((m) => m.available);
  const reasonId = (m: CheckoutMethod) => `pagar-method-reason-${m.provider}`;

  if (available.length === 0) {
    return (
      <Alert tone="warning" title={t('methods.noneTitle')}>
        {methods.length === 0 ? <p>{t('methods.noneNotConfigured')}</p> : (
          <ul className="grid gap-2">{methods.map((m) => <li key={m.provider}>{t(`methods.${m.provider}.name`)}: {reason(m)}</li>)}</ul>
        )}
      </Alert>
    );
  }

  return (
    <section aria-labelledby="pagar-methods-title" className="grid gap-5">
      <h2 id="pagar-methods-title" className="text-sm font-semibold text-fg-primary">{t('methods.title')}</h2>
      {methods.length === 1 ? (
        <div className="rounded-lg border border-accent bg-accent-soft p-6 text-sm font-medium text-fg-primary">{brand(methods[0]!.provider)}</div>
      ) : (
        <>
          <RadioGroup aria-labelledby="pagar-methods-title" value={value ?? ''} onValueChange={(v) => onChange(v as CheckoutProvider)}
            options={methods.map((m) => ({ value: m.provider, label: brand(m.provider), disabled: disabled || !m.available, describedBy: m.available ? undefined : reasonId(m) }))} />
          {/* el motivo va fuera de la tarjeta deshabilitada (que se atenúa) para que se lea con todo el contraste; es la descripción del radio */}
          {methods.filter((m) => !m.available).map((m) => (
            <p key={m.provider} id={reasonId(m)} className="text-xs text-fg-muted">{t(`methods.${m.provider}.name`)}: {reason(m)}</p>
          ))}
        </>
      )}
    </section>
  );
}
