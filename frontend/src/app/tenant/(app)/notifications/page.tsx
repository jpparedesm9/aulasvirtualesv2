import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireSession } from '@/lib/auth/server';
import { NotificationsList } from './notifications-list';

export default async function NotificationsPage() {
  const t = await getTranslations('notifications');
  await requireSession('/notifications');
  return (
    <>
      <PageHeader title={t('listTitle')} description={t('listDescription')} />
      <NotificationsList />
    </>
  );
}
