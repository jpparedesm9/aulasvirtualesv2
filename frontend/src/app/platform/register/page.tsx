import { getTranslations } from 'next-intl/server';
import { AuthLayout } from '@/components/app/auth-layout';
import { env } from '@/lib/env';
import { RegisterWizard } from './register-wizard';

type Search = Promise<{ name?: string | string[]; slug?: string | string[]; listed?: string | string[] }>;
const first = (v: string | string[] | undefined) => (Array.isArray(v) ? v[0] : v) ?? '';

export default async function RegisterPage({ searchParams }: { searchParams: Search }) {
  const t = await getTranslations('register');
  const q = await searchParams;
  // Datos precargados por el lanzador de la landing. Son solo valores iniciales: el asistente los valida igual que si se escribieran.
  const initial = { institutionName: first(q.name).slice(0, 200), slug: first(q.slug).slice(0, 63), listed: first(q.listed) === '1' };
  return (
    <AuthLayout width="xl" brand={{ name: 'Aulas Virtuales' }} title={t('title')} subtitle={t('subtitle')}>
      <RegisterWizard baseDomain={env().APP_BASE_DOMAIN} initial={initial} />
    </AuthLayout>
  );
}
