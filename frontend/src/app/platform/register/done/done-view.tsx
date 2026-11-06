'use client';
import { Copy } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useEffect, useSyncExternalStore, type ReactNode } from 'react';
import { Alert, Card, CardContent, CardHeader, CardTitle, EmptyState, IconButton, KeyValue, Link, useToast } from '@/components/ui';
import type { TenantRegistrationResult } from '@/lib/api/types';

const KEY = 'av_registration';
const noopSubscribe = () => () => undefined;
/** Resultado del registro más `couponTried`, que el asistente añade cuando envió un código de invitación (ADR-0102). */
type Stored = TenantRegistrationResult & { couponTried?: boolean };

function readStored(): Stored | null {
  try {
    const raw = sessionStorage.getItem(KEY);
    return raw ? (JSON.parse(raw) as Stored) : null;
  } catch {
    return null;
  }
}

/** En desarrollo (`*.localhost`) el subdominio nuevo se sirve en el mismo puerto que la plataforma; en producción vale el `loginUrl` del backend. */
function resolveLoginUrl(result: TenantRegistrationResult): string {
  const { hostname, port, protocol } = window.location;
  return hostname.endsWith('localhost') ? `${protocol}//${result.slug}.localhost${port ? `:${port}` : ''}/login` : result.loginUrl;
}

function CopyValue({ value, label, onCopy }: { value: string; label: string; onCopy: (value: string) => void }) {
  return (
    <span className="flex items-center gap-4">
      <code className="min-w-0 flex-1 break-all font-mono text-sm">{value}</code>
      <IconButton label={label} variant="ghost" size="sm" onClick={() => onCopy(value)}><Copy className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
    </span>
  );
}

export function DoneView() {
  const t = useTranslations('register');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const f = useFormatter();
  const router = useRouter();
  const { toast } = useToast();
  // El dato vive solo en el navegador (sessionStorage): en el servidor y durante la hidratación no hay nada que mostrar.
  const hydrated = useSyncExternalStore(noopSubscribe, () => true, () => false);
  const result = hydrated ? readStored() : null;
  useEffect(() => { if (hydrated && !result) router.replace('/register'); }, [hydrated, result, router]);
  if (!result) return null;

  const loginUrl = resolveLoginUrl(result);
  const copy = (value: string) => {
    navigator.clipboard.writeText(value).then(
      () => toast({ title: tc('copied'), tone: 'success' }),
      () => toast({ title: te('generic'), tone: 'danger' }),
    );
  };
  const domain = result.customDomain;
  const body: ReactNode = (
    <>
      <EmptyState illustration="success" title={t('doneTitle')} description={t('doneBody', { url: loginUrl })} action={<Link variant="button" size="lg" href={loginUrl}>{t('goToLogin')}</Link>} />
      {result.coupon ? <Alert tone="success" className="mt-8">{t('couponApplied', { plan: result.coupon.planName, date: f.dateTime(new Date(result.coupon.until), { dateStyle: 'long' }) })}</Alert> : null}
      {!result.coupon && result.couponTried ? <Alert tone="warning" className="mt-8">{t('couponNotApplied')}</Alert> : null}
      {domain ? (
        <Card className="mt-8">
          <CardHeader><CardTitle>{t('txtTitle')}</CardTitle></CardHeader>
          <CardContent className="grid gap-7">
            <p className="text-fg-muted">{t('txtBody')}</p>
            <KeyValue items={[
              { label: t('txtName'), value: <CopyValue value={domain.txtRecordName} label={`${tc('copy')}: ${t('txtName')}`} onCopy={copy} /> },
              { label: t('txtValue'), value: <CopyValue value={domain.txtRecordValue} label={`${tc('copy')}: ${t('txtValue')}`} onCopy={copy} /> },
            ]} />
            <Alert tone="info">{t('pendingNote')}</Alert>
          </CardContent>
        </Card>
      ) : null}
    </>
  );
  return (
    <main className="flex min-h-dvh items-center justify-center bg-bg-app p-6">
      <div className="w-full max-w-xl">{body}</div>
    </main>
  );
}
