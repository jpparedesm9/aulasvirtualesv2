'use client';
import { useTranslations } from 'next-intl';
import type { ReactNode } from 'react';
import { Alert, Button, Spinner } from '@/components/ui';
import { buttonVariants } from '@/components/ui/button';
import type { CheckoutPhase } from '@/lib/pagoplux/hooks';
import type { PaymentPurpose } from '@/lib/pagoplux/types';

/** Historial de pagos de la institución (sección de `/admin/billing`). */
const HISTORY = '/admin/billing#billing-payments-title';

export interface PaymentResultProps {
  phase: CheckoutPhase;
  purpose: PaymentPurpose;
  /** Ruta de regreso ya saneada. */
  back: string;
  /** Nombre de lo comprado (el del resumen). */
  title: string;
  /** Aviso del error que dejó sin formulario (tiempo agotado), con su «Empezar de nuevo» si procede. */
  errorAlert: ReactNode;
  onRestart: () => void;
}

/**
 * Lo que la página dice del pago cuando el formulario ya no está (spec §5.5). Todo lo decide el servidor: «Pago confirmado» solo con su
 * `PAID`. Los enlaces salen con navegación completa (`<a href>`): la CSP de `/pagar` no debe acompañar al resto de la aplicación.
 */
export function PaymentResult({ phase, purpose, back, title, errorAlert, onRestart }: PaymentResultProps) {
  const t = useTranslations('pagar');
  const waiting = (text: string) => (
    <div role="status" className="flex items-start gap-4 text-sm text-fg-default">
      <Spinner className="mt-0.5" />
      <p>{text}</p>
    </div>
  );
  return (
    <>
      {errorAlert}
      {phase === 'resuming' ? waiting(t('resuming')) : null}
      {phase === 'processing' ? waiting(t('processing')) : null}
      {phase === 'paid' ? (
        <div className="grid gap-6">
          <Alert tone="success" title={t('paidTitle')}>{t('paid', { title })}</Alert>
          <div className="flex flex-wrap gap-4">
            <a href={back} className={buttonVariants({ variant: 'primary', size: 'md' })}>{t('paidBack', { purpose })}</a>
            {purpose !== 'MEMBERSHIP' ? <a href={HISTORY} className={buttonVariants({ variant: 'secondary', size: 'md' })}>{t('history')}</a> : null}
          </div>
        </div>
      ) : null}
      {phase === 'review' ? <Alert tone="warning" title={t('reviewTitle')}>{t('review')}</Alert> : null}
      {phase === 'expired' ? (
        <Alert tone="warning" title={t('expiredTitle')} action={<Button type="button" variant="secondary" size="md" onClick={onRestart}>{t('restart')}</Button>}>
          {t('expired')}
        </Alert>
      ) : null}
      {phase === 'verifying' ? <Alert tone="warning" title={t('verifyingTitle')}>{t('verifying')}</Alert> : null}
    </>
  );
}
