import { getTranslations } from 'next-intl/server';
import { AuthLayout } from '@/components/app/auth-layout';
import { env } from '@/lib/env';
import { RegisterWizard } from './register-wizard';

type Search = Promise<{ name?: string | string[]; slug?: string | string[]; listed?: string | string[]; cupon?: string | string[] }>;
const first = (v: string | string[] | undefined) => (Array.isArray(v) ? v[0] : v) ?? '';

export default async function RegisterPage({ searchParams }: { searchParams: Search }) {
  const t = await getTranslations('register');
  const q = await searchParams;
  // Datos precargados por el lanzador de la landing. Son solo valores iniciales: el asistente los valida igual que si se escribieran.
  // `cupon` llega del correo de invitación (ADR-0102): precarga el código, que el asistente envía al registrar.
  const initial = { institutionName: first(q.name).slice(0, 200), slug: first(q.slug).slice(0, 63), listed: first(q.listed) === '1', couponCode: first(q.cupon).slice(0, 64) };
  return (
    <AuthLayout width="xl" brand={{ name: 'Aulas Virtuales' }} title={t('title')} subtitle={t('subtitle')}>
      <RegisterWizard baseDomain={env().APP_BASE_DOMAIN} initial={initial} />
    </AuthLayout>
  );
}
