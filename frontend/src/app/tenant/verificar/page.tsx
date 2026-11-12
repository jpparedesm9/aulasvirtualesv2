import type { Metadata } from 'next';
import { getTranslations } from 'next-intl/server';
import { AuthLayout } from '@/components/app/auth-layout';
import { verificationBrand } from '@/lib/certificates/verify-brand';
import { tenantRequest } from '@/lib/tenant/request';
import { VerifyForm } from './verify-form';

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations('certificates.verify');
  return { title: t('metaTitle'), robots: { index: false, follow: false } };
}

/**
 * Verificación pública de certificados (sin sesión): pide el código y lleva a `/verificar/<código>`. Funciona también con la institución
 * suspendida (spec frente C §10), con la marca neutra de la plataforma.
 */
export default async function VerifyPage() {
  const t = await getTranslations('certificates.verify');
  const { host } = await tenantRequest();
  const brand = await verificationBrand(host);
  return (
    <AuthLayout brand={brand} title={t('title')} subtitle={t('subtitle')}>
      <VerifyForm />
    </AuthLayout>
  );
}
