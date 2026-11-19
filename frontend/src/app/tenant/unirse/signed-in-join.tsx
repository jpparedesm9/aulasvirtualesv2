'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState } from 'react';
import { Alert, Button } from '@/components/ui';
import { Link } from '@/components/ui/link';
import { isApiError } from '@/lib/api/problem';
import { goToPayPal } from '@/lib/membership/approval';
import { useJoinSignedIn } from '@/lib/membership/hooks';
import type { JoinProvider } from '@/lib/membership/types';
import { goToCheckout } from '@/lib/pagoplux/checkout-url';

/**
 * Alta de una persona que ya tiene sesión: sin formulario; gratuita queda activa al instante (R15). Con PagoPlux activo (de pago) ofrece
 * «Pagar con PagoPlux» (principal, `payUrl` → `checkout`) y «Pagar con PayPal» (`approvalUrl` → `navigate`), y manda el medio elegido; si la
 * respuesta trae solo `payUrl` (alta retomada) se sigue ese enlace aunque se eligiera PayPal.
 */
export function SignedInJoin({ name, free, pagoPluxEnabled = false, navigate = goToPayPal, checkout = goToCheckout }:
  { name: string; free: boolean; pagoPluxEnabled?: boolean; navigate?: (url: string) => void; checkout?: (url: string) => void }) {
  const t = useTranslations('membership.join');
  const te = useTranslations('errors');
  const router = useRouter();
  const join = useJoinSignedIn();
  const [error, setError] = useState<string | null>(null);
  const choice = !free && pagoPluxEnabled;
  const [chosen, setChosen] = useState<JoinProvider | null>(null);
  const go = async (provider?: JoinProvider) => {
    setError(null);
    setChosen(provider ?? null);
    try {
      const r = await join.mutateAsync(provider);
      if (r.payUrl) checkout(r.payUrl);
      else if (r.approvalUrl) navigate(r.approvalUrl);
      else router.push('/profile/membership');
    } catch (e) {
      // Con PagoPlux elegido, el 409 puede ser también un alta de PayPal en curso de menos de 15 minutos: se explica qué hacer.
      const conflict = isApiError(e) && e.code === 'BILLING_STATE' ? (provider === 'PAGOPLUX' ? t('inProgress') : t('alreadyMember')) : null;
      setError(conflict ?? (isApiError(e) && e.code === 'MEMBERSHIP_CLOSED' ? t('closed') : te('generic')));
    }
  };
  return (
    <div className="grid gap-6">
      <p className="text-sm text-fg-default">{t('signedInAs', { name })}</p>
      {error ? <Alert tone="danger" action={<Link href="/profile/membership">{t('seeMine')}</Link>}>{error}</Alert> : null}
      {choice ? (
        <div className="grid gap-4">
          <Button size="lg" loading={join.isPending && chosen === 'PAGOPLUX'} disabled={join.isPending} onClick={() => void go('PAGOPLUX')} className="w-full">{t('payWithPagoPlux')}</Button>
          <Button size="lg" variant="secondary" loading={join.isPending && chosen === 'PAYPAL'} disabled={join.isPending} onClick={() => void go('PAYPAL')} className="w-full">{t('payWithPaypal')}</Button>
          <p className="text-xs text-fg-muted">{t('choiceNote')}</p>
        </div>
      ) : <Button size="lg" loading={join.isPending} onClick={() => void go()} className="w-full">{free ? t('submitFree') : t('submitPaid')}</Button>}
    </div>
  );
}
