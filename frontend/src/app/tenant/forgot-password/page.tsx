import { getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { AuthLayout } from '@/components/app/auth-layout';
import { Link } from '@/components/ui';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import { ForgotForm } from './forgot-form';

export default async function ForgotPasswordPage() {
  const t = await getTranslations('auth');
  const { host } = await tenantRequest();
  const [tenant, theme] = await Promise.all([getTenant(host), getTheme(host)]);
  if (!tenant) notFound();
  return (
    <AuthLayout brand={{ name: tenant.name, logoUrl: theme.logoUrl }} title={t('forgotTitle')} subtitle={t('forgotSubtitle')} footer={<Link href="/login">{t('backToLogin')}</Link>}>
      <ForgotForm />
    </AuthLayout>
  );
}
