import type { Metadata } from 'next';
import { getLocale, getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { AuthLayout } from '@/components/app/auth-layout';
import { Link } from '@/components/ui';
import { KeyValue } from '@/components/ui/key-value';
import { publicPdfHref } from '@/lib/certificates/code';
import { fetchVerification } from '@/lib/certificates/verify-server';
import { tenantRequest } from '@/lib/tenant/request';

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations('certificates.verify');
  return { title: t('metaTitle'), robots: { index: false, follow: false } };
}

/**
 * Verificación pública de un certificado (spec frente C §7): datos de la foto, leídos en el servidor sin caché. Vigente o revocado (con
 * su fecha); la cédula solo si viene (enmascarada) y el PDF solo si es vigente. Un código inexistente da el 404.
 */
export default async function VerificationPage({ params }: { params: Promise<{ codigo: string }> }) {
  const { codigo } = await params;
  const { host } = await tenantRequest();
  const v = await fetchVerification(host, codigo);
  if (!v) notFound();
  const [t, locale] = await Promise.all([getTranslations('certificates.verify'), getLocale()]);
  // Instante y fechas del periodo en UTC: así se guardan y ninguna zona del servidor mueve el día.
  const day = (iso: string) => new Date(iso.length === 10 ? `${iso}T00:00:00Z` : iso).toLocaleDateString(locale, { dateStyle: 'long', timeZone: 'UTC' });
  const valid = v.status === 'VALID';
  const items = [
    { label: t('participant'), value: v.participantName },
    ...(v.nationalIdMasked ? [{ label: t('nationalId'), value: v.nationalIdMasked }] : []),
    { label: t('course'), value: v.courseName },
    { label: t('type'), value: t(`types.${v.type}` as never) },
    ...(v.hours != null ? [{ label: t('hours'), value: t('hoursValue', { hours: v.hours }) }] : []),
    ...(v.start && v.end ? [{ label: t('period'), value: t('periodValue', { start: day(v.start), end: day(v.end) }) }] : []),
    { label: t('issuedAt'), value: day(v.issuedAt) },
    { label: t('codeLabel'), value: <span className="font-mono">{v.code}</span> },
    { label: t('institution'), value: v.institution.name },
  ];
  const title = valid ? t('valid') : t('revokedOn', { date: day(v.revokedAt ?? v.issuedAt) });
  return (
    <AuthLayout width="xl" brand={{ name: v.institution.name, logoUrl: v.institution.logoUrl }}
      title={<span className={valid ? 'text-status-success-fg' : 'text-status-danger-fg'}><span aria-hidden>{valid ? '✓' : '✕'} </span>{title}</span>}
      subtitle={valid ? undefined : t('revokedHelp')}
      footer={<Link href="/verificar">{t('tryAgain')}</Link>}>
      <div className="grid gap-7">
        <KeyValue columns={2} items={items} />
        {valid ? <Link variant="button" buttonVariant="secondary" href={publicPdfHref(v.code)} target="_blank" rel="noopener noreferrer" prefetch={false}>{t('viewPdf')}</Link> : null}
      </div>
    </AuthLayout>
  );
}
