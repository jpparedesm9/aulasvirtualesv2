import { getTranslations } from 'next-intl/server';
import { notFound, redirect } from 'next/navigation';
import { AuthLayout } from '@/components/app/auth-layout';
import { LoginForm } from '@/components/auth/login-form';
import { Link } from '@/components/ui';
import { safeNext } from '@/lib/auth/safe-next';
import { getSession } from '@/lib/auth/server';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';

export default async function LoginPage({ searchParams }: { searchParams: Promise<{ next?: string }> }) {
  const { next = '/' } = await searchParams;
  const session = await getSession();
  if (session?.kind === 'USER') redirect(safeNext(next));
  const t = await getTranslations('auth');
  const { host } = await tenantRequest();
  const [tenant, theme] = await Promise.all([getTenant(host), getTheme(host)]);
  if (!tenant) notFound();
  return (
    <AuthLayout brand={{ name: tenant.name, logoUrl: theme.logoUrl }} title={t('loginTitle', { tenant: tenant.name })} subtitle={t('loginSubtitle')} footer={<Link href="/forgot-password">{t('forgot')}</Link>}>
      <LoginForm next={next} />
    </AuthLayout>
  );
}
