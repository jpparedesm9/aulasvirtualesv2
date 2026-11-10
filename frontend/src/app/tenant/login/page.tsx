import { useTranslations } from 'next-intl';
import { getTranslations } from 'next-intl/server';
import { notFound, redirect } from 'next/navigation';
import { AuthLayout } from '@/components/app/auth-layout';
import { LoginForm } from '@/components/auth/login-form';
import { Link } from '@/components/ui';
import { getAccessibilityContact } from '@/lib/accessibility/contact';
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
  const [tenant, theme, a11yContact] = await Promise.all([getTenant(host), getTheme(host), getAccessibilityContact(host)]);
  if (!tenant) notFound();
  return (
    <AuthLayout brand={{ name: tenant.name, logoUrl: theme.logoUrl }} title={t('loginTitle', { tenant: tenant.name })} subtitle={t('loginSubtitle')} footer={<LoginFooter accessibility={a11yContact !== null} />}>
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
