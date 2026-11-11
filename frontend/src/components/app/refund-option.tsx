'use client';
import { useLocale, useTranslations } from 'next-intl';
import { Checkbox } from '@/components/ui';
import { formatUsd } from '@/lib/billing/money';
import type { CancelPreview } from '@/lib/membership/types';

/**
 * Casilla «Reembolsar el último pago» de la vista previa de cancelar a un miembro: con la cifra que se descuenta a la institución (`refundDebitCents`) o, si el backend
 * no lo permite (`refundBlocked`), desactivada y con su explicación.
 */
export function RefundOption({ id, preview, checked, onCheckedChange }: { id: string; preview: CancelPreview; checked: boolean; onCheckedChange: (checked: boolean) => void }) {
  const t = useTranslations('membership.refund');
  const locale = useLocale();
  const blocked = !preview.refundable;
  const help = blocked
    ? preview.refundBlocked ? t(`blocked.${preview.refundBlocked}`) : t('blocked.NO_PAYMENT')
    : preview.refundDebitCents !== null ? t('debit', { amount: formatUsd(preview.refundDebitCents, locale) }) : null;
  return (
    <div className="grid gap-2">
      <Checkbox id={id} checked={checked && !blocked} onCheckedChange={onCheckedChange} disabled={blocked} label={t('label')} aria-describedby={help ? `${id}-help` : undefined} />
      {help ? <p id={`${id}-help`} className="pl-12 text-xs text-fg-muted">{help}</p> : null}
    </div>
  );
}
