import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { MyCourse, NotificationPrefs } from '@/lib/api/types';
import { hasCapability, requireSession, serverApi } from '@/lib/auth/server';
import { PreferencesForm } from './preferences-form';

export default async function NotificationPreferencesPage() {
  const t = await getTranslations('notifications');
  const { me, data: [prefs, mine] } = await requireSession('/profile/notifications', (access) => Promise.all([
    serverApi<NotificationPrefs>('/api/tenant/notifications/preferences', access),
    serverApi<MyCourse[]>('/api/tenant/me/courses', access),
  ]));
  const courses = mine.map(({ course }) => ({ id: course.id, name: course.fullName }));
  return (
    <>
      <PageHeader title={t('prefsTitle')} description={t('prefsDescription')} />
      <PreferencesForm initial={prefs} courses={courses} canSendTest={hasCapability(me, 'tenant:settings:manage')} />
    </>
  );
}
