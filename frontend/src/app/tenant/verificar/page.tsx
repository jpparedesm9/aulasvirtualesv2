import type { Metadata } from 'next';
import { getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { AuthLayout } from '@/components/app/auth-layout';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import { VerifyForm } from './verify-form';

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations('certificates.verify');
  return { title: t('metaTitle'), robots: { index: false, follow: false } };
}

/** Verificación pública de certificados (sin sesión): pide el código y lleva a `/verificar/<código>`. */
export default async function VerifyPage() {
  const t = await getTranslations('certificates.verify');
  const { host } = await tenantRequest();
  const [tenant, theme] = await Promise.all([getTenant(host), getTheme(host)]);
  if (!tenant) notFound();
  return (
    <AuthLayout brand={{ name: tenant.name, logoUrl: theme.logoUrl }} title={t('title')} subtitle={t('subtitle')}>
      <VerifyForm />
    </AuthLayout>
  );
}
