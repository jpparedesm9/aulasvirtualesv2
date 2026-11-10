import type { Metadata } from 'next';
import { getLocale, getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { AuthLayout } from '@/components/app/auth-layout';
import { Link } from '@/components/ui';
import { getAccessibilityContact } from '@/lib/accessibility/contact';
import { STATEMENT } from '@/lib/accessibility/statement';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations('accessibility');
  return { title: t('title') };
}

const EXCEPTIONS = ['exceptionMeetings', 'exceptionUploads', 'exceptionCss', 'exceptionVideos'] as const;

/** Declaración pública de accesibilidad de la institución. Sin correo de contacto configurado por la plataforma no existe (404). */
export default async function AccessibilityStatementPage() {
  const { host } = await tenantRequest();
  const [tenant, theme, contact] = await Promise.all([getTenant(host), getTheme(host), getAccessibilityContact(host)]);
  if (!tenant || !contact) notFound();
  const [t, locale] = await Promise.all([getTranslations('accessibility'), getLocale()]);
  const evaluatedOn = new Date(`${STATEMENT.evaluatedOn}T00:00:00Z`);
  const readers = new Intl.ListFormat(locale, { style: 'long', type: 'conjunction' }).format(STATEMENT.screenReaders);
  // Sin lectores de pantalla registrados la declaración no afirma que se hayan usado: dice qué se revisó y que esa revisión está pendiente.
  const manual = STATEMENT.screenReaders.length > 0 ? t('methodManual', { readers }) : t('methodManualPending');
  const h2 = 'text-base font-semibold text-fg-primary';
  const body = 'mt-2 text-sm text-fg-muted';
  return (
    <AuthLayout width="xl" brand={{ name: tenant.name, logoUrl: theme.logoUrl }} title={t('title')} subtitle={t('subtitle', { tenant: tenant.name })}>
      <div className="grid gap-7">
        <section aria-labelledby="a11y-standard">
          <h2 id="a11y-standard" className={h2}>{t('standardTitle')}</h2>
          <p className={body}>{t('standardBody', { standard: STATEMENT.standard })}</p>
          <p className="mt-2 text-sm font-medium text-fg-primary">{t('status')}</p>
        </section>
        <section aria-labelledby="a11y-method">
          <h2 id="a11y-method" className={h2}>{t('methodTitle')}</h2>
          <ul className="mt-2 grid list-disc gap-1 pl-5 text-sm text-fg-muted">
            <li>{t('methodAxe')}</li>
            <li>{manual}</li>
            <li>{t('methodDate', { date: evaluatedOn.toLocaleDateString(locale, { dateStyle: 'long', timeZone: 'UTC' }) })}</li>
          </ul>
        </section>
        <section aria-labelledby="a11y-exceptions">
          <h2 id="a11y-exceptions" className={h2}>{t('exceptionsTitle')}</h2>
          <ul className="mt-2 grid list-disc gap-1 pl-5 text-sm text-fg-muted">
            {EXCEPTIONS.map((k) => <li key={k}>{t(k)}</li>)}
            {STATEMENT.reflowExcluded.map((route) => <li key={route}>{t('exceptionReflow', { route })}</li>)}
          </ul>
        </section>
        <section aria-labelledby="a11y-contact">
          <h2 id="a11y-contact" className={h2}>{t('contactTitle')}</h2>
          <p className={body}>{t('contactBody')}</p>
          <p className="mt-2 text-sm"><Link href={`mailto:${contact}`}>{contact}</Link></p>
        </section>
        <section aria-labelledby="a11y-maintainer">
          <h2 id="a11y-maintainer" className={h2}>{t('maintainerTitle')}</h2>
          <p className={body}>{t('maintainerBody')}</p>
        </section>
      </div>
    </AuthLayout>
  );
}
