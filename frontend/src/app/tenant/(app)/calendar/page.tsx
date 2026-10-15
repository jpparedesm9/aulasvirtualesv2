import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { hasCapability, requireSession } from '@/lib/auth/server';
import { LazyCalendarView } from './lazy';

/** Calendario de todos mis cursos y de la institución; la zona del usuario se lee aquí para pintar las horas bien desde el primer render. */
export default async function CalendarPage() {
  const t = await getTranslations('calendar');
  const { me } = await requireSession('/calendar');
  return (
    <>
      <PageHeader title={t('title')} description={t('pageDescription')} />
      <LazyCalendarView canManage={hasCapability(me, 'event:manage')} timezone={me.timezone ?? 'UTC'} />
    </>
  );
}
