import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { Breadcrumbs } from '@/components/ui';
import type { MyCourse, NotificationPrefs } from '@/lib/api/types';
import { hasCapability, requireSession, serverApi } from '@/lib/auth/server';
import { PreferencesForm } from './preferences-form';

export default async function NotificationPreferencesPage() {
  const [t, tn, tc] = await Promise.all([getTranslations('notifications'), getTranslations('nav'), getTranslations('common')]);
  const { me, data: [prefs, mine] } = await requireSession('/profile/notifications', (access) => Promise.all([
    serverApi<NotificationPrefs>('/api/tenant/notifications/preferences', access),
    serverApi<MyCourse[]>('/api/tenant/me/courses', access),
  ]));
  const courses = mine.map(({ course }) => ({ id: course.id, name: course.fullName }));
  return (
    <>
      <PageHeader title={t('prefsTitle')} description={t('prefsDescription')}
        breadcrumbs={<Breadcrumbs ariaLabel={tc('breadcrumbs')} items={[{ label: tn('profile'), href: '/profile' }, { label: t('prefsTitle') }]} />} />
      <PreferencesForm initial={prefs} courses={courses} canSendTest={hasCapability(me, 'tenant:settings:manage')} />
    </>
  );
}
