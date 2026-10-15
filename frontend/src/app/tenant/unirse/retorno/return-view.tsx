'use client';
import { useTranslations } from 'next-intl';
import { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, Button, Spinner } from '@/components/ui';
import { Link } from '@/components/ui/link';
import { membershipApi } from '@/lib/membership/api';

type State = 'checking' | 'ready' | 'pending' | 'failed' | 'error';
const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

/** Vuelta de PayPal: concilia (POST /return) y sondea hasta 30 s mientras PayPal no confirma (spec B §5). */
export function ReturnView({ subscriptionId, pollMs = 2000, pollMaxMs = 30_000 }: { subscriptionId: string | null; pollMs?: number; pollMaxMs?: number }) {
  const t = useTranslations('membership.return');
  const tc = useTranslations('common');
  const [state, setState] = useState<State>(subscriptionId ? 'checking' : 'error');
  const mounted = useRef(true);
  const started = useRef(false);
  useEffect(() => { mounted.current = true; return () => { mounted.current = false; }; }, []);

  const check = useCallback(async () => {
    if (!subscriptionId) return;
    setState('checking');
    try {
      let r = await membershipApi.afterReturn(subscriptionId);
      for (let waited = 0; r.status === 'PENDING' && waited < pollMaxMs && mounted.current; waited += pollMs) {
        await sleep(pollMs);
        r = await membershipApi.afterReturn(subscriptionId);
      }
      if (!mounted.current) return;
      setState(r.accountReady ? 'ready' : r.status === 'PENDING' ? 'pending' : 'failed');
    } catch {
      if (mounted.current) setState('error');
    }
  }, [subscriptionId, pollMs, pollMaxMs]);

  useEffect(() => {
    if (started.current) return;   // una sola vez al montar (sobrevive al doble efecto de StrictMode)
    started.current = true;
    void check();
  }, [check]);

  if (state === 'checking') return <p role="status" aria-live="polite" className="flex items-center gap-4 text-sm text-fg-muted"><Spinner />{t('checking')}</p>;
  if (state === 'ready') return (
    <div className="grid gap-6">
      <Alert tone="success" title={t('readyTitle')}>{t('ready')}</Alert>
      <Link href="/login" variant="button" size="lg">{t('signIn')}</Link>
    </div>
  );
  if (state === 'pending') return (
    <div className="grid gap-6">
      <Alert tone="info">{t('pending')}</Alert>
      <Button variant="secondary" onClick={() => void check()}>{tc('retry')}</Button>
    </div>
  );
  if (state === 'failed') return (
    <div className="grid gap-6">
      <Alert tone="danger">{t('failed')}</Alert>
      <Link href="/unirse">{t('again')}</Link>
    </div>
  );
  return (
    <div className="grid gap-6">
      <Alert tone="danger">{t('error')}</Alert>
      {subscriptionId ? <Button variant="secondary" onClick={() => void check()}>{tc('retry')}</Button> : <Link href="/unirse">{t('again')}</Link>}
    </div>
  );
}
