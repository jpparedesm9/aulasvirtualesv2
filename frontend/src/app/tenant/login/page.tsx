import { useTranslations } from 'next-intl';
import { getTranslations } from 'next-intl/server';
import { notFound, redirect } from 'next/navigation';
import { AuthLayout } from '@/components/app/auth-layout';
import { LoginForm } from '@/components/auth/login-form';
import { ProviderButtons, SsoErrorAlert } from '@/components/auth/provider-buttons';
import { Link } from '@/components/ui';
import { getAccessibilityContact } from '@/lib/accessibility/contact';
import { getAuthMethods } from '@/lib/auth/auth-methods';
import { safeNext } from '@/lib/auth/safe-next';
import { getSession } from '@/lib/auth/server';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';

export default async function LoginPage({ searchParams }: { searchParams: Promise<{ next?: string; sso_error?: string }> }) {
  const { next = '/', sso_error: ssoError } = await searchParams;
  const session = await getSession();
  if (session?.kind === 'USER') redirect(safeNext(next));
  const t = await getTranslations('auth');
  const { host } = await tenantRequest();
  const [tenant, theme, a11yContact, methods] = await Promise.all([getTenant(host), getTheme(host), getAccessibilityContact(host), getAuthMethods(host)]);
  if (!tenant) notFound();
  return (
    <AuthLayout brand={{ name: tenant.name, logoUrl: theme.logoUrl }} title={t('loginTitle', { tenant: tenant.name })} subtitle={t('loginSubtitle')} footer={<LoginFooter accessibility={a11yContact !== null} />}>
      <SsoErrorAlert code={ssoError} institution={tenant.name} />
      <ProviderButtons methods={methods} next={next} />
      <LoginForm next={next} />
    </AuthLayout>
  );
}

/** «¿Olvidaste tu contraseña?» y, solo si la plataforma configuró un contacto, el enlace a la declaración de accesibilidad. */
function LoginFooter({ accessibility }: { accessibility: boolean }) {
  const t = useTranslations('auth');
  const ta = useTranslations('accessibility');
  return (
    <div className="flex flex-wrap justify-center gap-x-6 gap-y-2">
      <Link href="/forgot-password">{t('forgot')}</Link>
      {accessibility ? <Link href="/accesibilidad">{ta('title')}</Link> : null}
    </div>
  );
}
