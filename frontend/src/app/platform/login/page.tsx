import { getTranslations } from 'next-intl/server';
import { redirect } from 'next/navigation';
import { AuthLayout } from '@/components/app/auth-layout';
import { LoginForm } from '@/components/auth/login-form';
import { safeNext } from '@/lib/auth/safe-next';
import { getSession } from '@/lib/auth/server';

const HOME = '/console/tenants';

export default async function PlatformLoginPage({ searchParams }: { searchParams: Promise<{ next?: string }> }) {
  const { next } = await searchParams;
  const target = next ? safeNext(next) : HOME;
  if ((await getSession())?.kind === 'PLATFORM') redirect(target === '/' ? HOME : target);
  const t = await getTranslations('auth');
  return (
    <AuthLayout brand={{ name: 'Aulas Virtuales' }} title={t('platformLoginTitle')}>
      <LoginForm next={target === '/' ? HOME : target} />
    </AuthLayout>
  );
}
