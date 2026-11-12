'use client';
import { useLocale, useTranslations } from 'next-intl';
import { useState } from 'react';
import { Alert, Badge, Button, Card, EmptyState, Skeleton, buttonVariants } from '@/components/ui';
import { formatDay } from '@/lib/certificates/dates';
import { issuedPdfHref } from '@/lib/certificates/admin-api';
import { useMyCertificates } from '@/lib/certificates/hooks';
import { linkedInUrl } from '@/lib/certificates/linkedin';
import type { MyIssuedCertificate } from '@/lib/certificates/types';

type Announce = (message: string) => void;
const actionClass = buttonVariants({ variant: 'secondary', size: 'sm' });

/** Lo emitido a la persona: PDF, enlace de verificación y LinkedIn para lo vigente; lo revocado se marca y no ofrece nada de eso. */
export function MyCertificatesView({ institution }: { institution: string }) {
  const t = useTranslations('certificates.my');
  const tc = useTranslations('common');
  const { data, isPending, isError, refetch } = useMyCertificates();
  const [message, setMessage] = useState('');
  if (isError && !data) return <Alert tone="danger" action={<Button size="sm" variant="secondary" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('loadFailed')}</Alert>;
  if (isPending) return <div className="grid gap-4" aria-hidden><Skeleton className="h-24" /><Skeleton className="h-24" /></div>;
  if (data.length === 0) return <EmptyState title={t('empty')} description={t('emptyHelp')} />;
  return (
    <>
      <ul className="grid gap-5">
        {data.map((c) => <li key={c.id}><CertificateCard cert={c} institution={institution} announce={setMessage} /></li>)}
      </ul>
      <p role="status" className="mt-4 min-h-5 text-sm text-fg-muted">{message}</p>
    </>
  );
}

function CertificateCard({ cert, institution, announce }: { cert: MyIssuedCertificate; institution: string; announce: Announce }) {
  const t = useTranslations('certificates.my');
  const locale = useLocale();
  const type = t(`types.${cert.type}`);
  const name = t('certificateName', { type, course: cert.courseName });
  const valid = cert.status === 'VALID';
  const copy = async () => {
    try { await navigator.clipboard.writeText(cert.verificationUrl); announce(t('copied')); } catch { announce(t('copyFailed')); }
  };
  return (
    <Card>
      <div className="flex flex-wrap items-start justify-between gap-x-6 gap-y-3">
        <div className="grid min-w-0 gap-1">
          <h2 className="text-base font-semibold text-fg-primary">{cert.courseName}</h2>
          <div className="flex flex-wrap gap-x-4 gap-y-1 text-sm text-fg-muted">
            <span>{type}</span>
            {cert.hours != null ? <span>{t('hours', { hours: cert.hours })}</span> : null}
            <span>{t('issuedOn', { date: formatDay(cert.issuedOn, locale) })}</span>
          </div>
          <p className="font-mono text-xs text-fg-muted">{t('code', { code: cert.code })}</p>
        </div>
        {valid ? null : <Badge tone="danger">{t('revoked')}</Badge>}
      </div>
      {valid ? (
        <div className="mt-5 flex flex-wrap gap-3">
          <a className={actionClass} href={issuedPdfHref(cert.id)} aria-label={t('downloadOf', { name })}>{t('download')}</a>
          <Button size="sm" variant="secondary" aria-label={t('copyLinkOf', { name })} onClick={() => void copy()}>{t('copyLink')}</Button>
          <a className={actionClass} target="_blank" rel="noopener noreferrer" aria-label={t('linkedInOf', { name })}
            href={linkedInUrl({ name, organization: institution, issuedOn: cert.issuedOn, verificationUrl: cert.verificationUrl, code: cert.code })}>{t('linkedIn')}</a>
        </div>
      ) : <p className="mt-4 text-sm text-fg-muted">{t('revokedHelp')}</p>}
    </Card>
  );
}
