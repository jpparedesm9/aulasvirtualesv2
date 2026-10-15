'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState } from 'react';
import { Alert, Button } from '@/components/ui';
import { Link } from '@/components/ui/link';
import { isApiError } from '@/lib/api/problem';
import { goToPayPal } from '@/lib/membership/approval';
import { useJoinSignedIn } from '@/lib/membership/hooks';

/** Alta de una persona que ya tiene sesión: sin formulario; gratuita queda activa al instante (R15). */
export function SignedInJoin({ name, free, navigate = goToPayPal }: { name: string; free: boolean; navigate?: (url: string) => void }) {
  const t = useTranslations('membership.join');
  const te = useTranslations('errors');
  const router = useRouter();
  const join = useJoinSignedIn();
  const [error, setError] = useState<string | null>(null);
  const go = async () => {
    setError(null);
    try {
      const r = await join.mutateAsync();
      if (r.approvalUrl) navigate(r.approvalUrl);
      else router.push('/profile/membership');
    } catch (e) {
      setError(isApiError(e) && e.code === 'BILLING_STATE' ? t('alreadyMember') : isApiError(e) && e.code === 'MEMBERSHIP_CLOSED' ? t('closed') : te('generic'));
    }
  };
  return (
    <div className="grid gap-6">
      <p className="text-sm text-fg-default">{t('signedInAs', { name })}</p>
      {error ? <Alert tone="danger" action={<Link href="/profile/membership">{t('seeMine')}</Link>}>{error}</Alert> : null}
      <Button size="lg" loading={join.isPending} onClick={go} className="w-full">{free ? t('submitFree') : t('submitPaid')}</Button>
    </div>
  );
}
