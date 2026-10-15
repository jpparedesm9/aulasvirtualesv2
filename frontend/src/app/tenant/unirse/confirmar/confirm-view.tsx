'use client';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState } from 'react';
import { Alert, Spinner } from '@/components/ui';
import { Link } from '@/components/ui/link';
import { isApiError } from '@/lib/api/problem';
import { membershipApi } from '@/lib/membership/api';

type State = 'confirming' | 'ready' | 'invalid' | 'error';

/** Enlace del correo de una membresía gratuita: confirma una sola vez al montar. */
export function ConfirmView({ token }: { token: string | null }) {
  const t = useTranslations('membership.confirm');
  const [state, setState] = useState<State>(token ? 'confirming' : 'invalid');
  const started = useRef(false);
  useEffect(() => {
    if (!token || started.current) return;
    started.current = true;
    membershipApi.confirm(token)
      .then((r) => setState(r.accountReady ? 'ready' : 'error'))
      .catch((e: unknown) => setState(isApiError(e) && e.code === 'TOKEN_INVALID' ? 'invalid' : 'error'));
  }, [token]);
  // Sin role="status": el único `status` de esta vista es el resultado (Alert de éxito), que es el que anuncia el lector de pantalla.
  if (state === 'confirming') return <p aria-live="polite" aria-busy="true" className="flex items-center gap-4 text-sm text-fg-muted"><Spinner />{t('confirming')}</p>;
  if (state === 'ready') return (
    <div className="grid gap-6">
      <Alert tone="success" title={t('readyTitle')}>{t('ready')}</Alert>
      <Link href="/login" variant="button" size="lg">{t('signIn')}</Link>
    </div>
  );
  return (
    <div className="grid gap-6">
      <Alert tone="danger">{state === 'invalid' ? t('invalid') : t('error')}</Alert>
      <Link href="/unirse">{t('again')}</Link>
    </div>
  );
}
