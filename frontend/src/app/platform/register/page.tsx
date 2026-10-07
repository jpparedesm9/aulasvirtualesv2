import { getTranslations } from 'next-intl/server';
import { AuthLayout } from '@/components/app/auth-layout';
import { env } from '@/lib/env';
import { RegisterWizard } from './register-wizard';

export default async function RegisterPage() {
  const t = await getTranslations('register');
  return (
    <AuthLayout width="xl" brand={{ name: 'Aulas Virtuales' }} title={t('title')} subtitle={t('subtitle')}>
      <RegisterWizard baseDomain={env().APP_BASE_DOMAIN} />
    </AuthLayout>
  );
}
