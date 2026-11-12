import { getLocale, getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { DataSaverControl } from '@/components/app/data-saver-control';
import { PageHeader } from '@/components/app/page-header';
import { Alert } from '@/components/ui/alert';
import { Card } from '@/components/ui/card';
import { Link } from '@/components/ui/link';
import { KeyValue } from '@/components/ui/key-value';
import { Widget } from '@/components/ui/widget';
import { hasCapability, requireSession } from '@/lib/auth/server';
import { isLocale, LOCALE_NAMES, SUPPORTED_LOCALES } from '@/lib/i18n/locale';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant } from '@/lib/tenant/server';
import { BadgesSection, ChangePasswordForm, LinkedAccounts, PreferencesForm, ProfileForm } from './lazy-forms';

export default async function ProfilePage() {
  const t = await getTranslations('profile');
  const ta = await getTranslations('auth');
  const tn = await getTranslations('notifications');
  const tc = await getTranslations('common');
  const locale = await getLocale();
  const { me } = await requireSession('/profile');
  const { host } = await tenantRequest();
  const tenant = await getTenant(host);
  if (!tenant) notFound();
  const canEdit = hasCapability(me, 'users:manage');
  // La de /auth/me, para todos (ya es UTC si el perfil no tiene una válida); el detalle de /users/{id} solo lo lee quien administra.
  const timezone = me.timezone ?? '';
  // `UTC` a secas es «sin zona fijada» (elegirla a propósito se guarda como Etc/UTC): el formulario arranca vacío para que guardar sin
  // tocar la zona no la fije sin querer y el calendario siga avisando.
  const formZone = timezone === 'UTC' ? '' : timezone;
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
            // La llena la institución (spec frente C §9): aquí solo se ve, para que la persona avise si está mal antes de un certificado.
            ...(me.nationalId ? [{ label: t('nationalId'), value: me.nationalId }] : []),
          ]} />
        </Card>
        {canEdit ? (
          <Widget title={tc('edit')}>
            <ProfileForm userId={me.id} displayName={me.displayName} locale={meLocale ?? (isLocale(locale) ? locale : 'es')} timezone={formZone} locales={locales} />
          </Widget>
        ) : (
          // Sin `users:manage`: el nombre lo cambia un administrador; el idioma y la zona, el propio usuario (`/api/tenant/me/preferences`).
          <Widget title={t('preferences')}>
            <div className="grid gap-6">
              <Alert tone="info">{t('readOnly')}</Alert>
              <PreferencesForm locale={meLocale ?? (isLocale(locale) ? locale : 'es')} timezone={formZone} locales={locales} />
            </div>
          </Widget>
        )}
        <Widget title={tc('dataSaver.label')}>
          <div className="grid gap-5">
            <DataSaverControl />
            <p className="text-sm text-fg-muted">{tc('dataSaver.help')}</p>
          </div>
        </Widget>
        <div id="badges" className="scroll-mt-9"><BadgesSection /></div>
        <Link href="/profile/notifications">{tn('preferencesLink')}</Link>
        <Link href="/profile/membership">{t('membershipLink')}</Link>
        <LinkedAccounts />
        <Widget title={ta('changePassword')}>
          <ChangePasswordForm />
        </Widget>
      </div>
    </>
  );
}
