import { getTimeZone, getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { hasCapability, requireSession } from '@/lib/auth/server';
import { LazyCalendarView } from './lazy';

/** Calendario de todos mis cursos y de la institución; la zona del usuario se lee aquí para pintar las horas bien desde el primer render. */
export default async function CalendarPage() {
  const t = await getTranslations('calendar');
  const { me } = await requireSession('/calendar');
  // La zona de next-intl (src/i18n/request.ts), ya validada: una vacía o desconocida en el perfil haría fallar a Intl (RangeError).
  const timezone = await getTimeZone();
  return (
    <>
      <PageHeader title={t('title')} description={t('pageDescription')} />
      <LazyCalendarView canManage={hasCapability(me, 'event:manage')} canEditProfile={hasCapability(me, 'users:manage')} timezone={timezone} />
    </>
  );
}
