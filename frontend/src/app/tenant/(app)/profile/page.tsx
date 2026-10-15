import { getLocale, getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { PageHeader } from '@/components/app/page-header';
import { Alert } from '@/components/ui/alert';
import { Card } from '@/components/ui/card';
import { Link } from '@/components/ui/link';
import { KeyValue } from '@/components/ui/key-value';
import { Widget } from '@/components/ui/widget';
import { hasCapability, requireSession, serverApi } from '@/lib/auth/server';
import { isLocale, LOCALE_NAMES, SUPPORTED_LOCALES } from '@/lib/i18n/locale';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant } from '@/lib/tenant/server';
import { BadgesSection, ChangePasswordForm, ProfileForm } from './lazy-forms';

/** `GET /api/tenant/users/{id}` (UserWithRoles): `/auth/me` no incluye la zona horaria. */
interface UserDetail { user: { timezone: string | null } }

export default async function ProfilePage() {
  const t = await getTranslations('profile');
  const ta = await getTranslations('auth');
  const tn = await getTranslations('notifications');
  const tc = await getTranslations('common');
  const locale = await getLocale();
  const { me, access } = await requireSession('/profile');
  const { host } = await tenantRequest();
  const tenant = await getTenant(host);
  if (!tenant) notFound();
  const canEdit = hasCapability(me, 'users:manage');
  const detail = canEdit ? await serverApi<UserDetail>(`/api/tenant/users/${me.id}`, access).catch(() => null) : null;
  const timezone = detail?.user.timezone ?? '';
  const meLocale = isLocale(me.locale) ? me.locale : null;
  const locales = SUPPORTED_LOCALES.filter((l) => tenant.supportedLocales.includes(l)).map((l) => ({ value: l, label: LOCALE_NAMES[l] }));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <div className="flex flex-col gap-7">
        <Card>
          <KeyValue columns={2} items={[
            { label: t('displayName'), value: me.displayName },
            { label: ta('email'), value: me.email },
            { label: t('locale'), value: meLocale ? LOCALE_NAMES[meLocale] : me.locale },
            { label: t('timezone'), value: timezone || '—' },
          ]} />
        </Card>
        {canEdit ? (
          <Widget title={tc('edit')}>
            <ProfileForm userId={me.id} displayName={me.displayName} locale={meLocale ?? (isLocale(locale) ? locale : 'es')} timezone={timezone} locales={locales} />
          </Widget>
        ) : (
          <Alert tone="info">{t('readOnly')}</Alert>
        )}
        <div id="badges" className="scroll-mt-24"><BadgesSection /></div>
        <Link href="/profile/notifications">{tn('preferencesLink')}</Link>
        <Link href="/profile/membership">{t('membershipLink')}</Link>
        <Widget title={ta('changePassword')}>
          <ChangePasswordForm />
        </Widget>
      </div>
    </>
  );
}
