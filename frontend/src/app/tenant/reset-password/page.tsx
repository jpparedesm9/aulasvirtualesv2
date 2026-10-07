import { getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { AuthLayout } from '@/components/app/auth-layout';
import { Alert } from '@/components/ui/alert';
import { Link } from '@/components/ui/link';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import { ResetForm } from './reset-form';

export default async function ResetPasswordPage({ searchParams }: { searchParams: Promise<{ token?: string }> }) {
  const { token } = await searchParams;
  const t = await getTranslations('auth');
  const { host } = await tenantRequest();
  const [tenant, theme] = await Promise.all([getTenant(host), getTheme(host)]);
  if (!tenant) notFound();
  return (
    <AuthLayout brand={{ name: tenant.name, logoUrl: theme.logoUrl }} title={t('resetTitle')} footer={<Link href="/login">{t('backToLogin')}</Link>}>
      {token ? <ResetForm token={token} /> : <Alert tone="danger">{t('resetInvalid')}</Alert>}
    </AuthLayout>
  );
}
