import { useTranslations } from 'next-intl';
import { cn } from '@/lib/utils/cn';
import { Fragment } from './ui-fragment';
import { BODY, CHIP, H2, SECTION, WRAP } from './tokens';

/**
 * Seguridad y control, para quien compra por una institución. Solo lo verificable en el producto: aislamiento por institución (la base de
 * datos separa por fila), roles y permisos, inicio de sesión con Google o Microsoft si la institución lo activa, respaldos completos
 * descargables y restaurables, subdominio y dominio propio (en los planes que lo incluyen) y visibilidad por curso. No hay afirmaciones de
 * certificaciones, cumplimiento normativo ni disponibilidad garantizada, porque no existe respaldo para ellas.
 * `domainPlans` son los nombres de los planes con dominio propio (p. ej. «Pro y Campus»); sin ellos se omite la frase sobre planes.
 */
export function SecuritySection({ domainPlans }: { domainPlans: string | null }) {
  const t = useTranslations('landing');
  const items = [
    { title: t('sec1Title'), body: t('sec1Body') },
    { title: t('sec2Title'), body: t('sec2Body') },
    { title: t('sec3Title'), body: t('sec3Body') },
    { title: t('sec4Title'), body: domainPlans ? t('sec4BodyPlans', { plans: domainPlans }) : t('sec4Body') },
    { title: t('sec5Title'), body: t('sec5Body') },
  ];
  return (
    <section id="seguridad" aria-labelledby="sec-title" className={cn('scroll-mt-16 border-y border-border-subtle bg-bg-surface', SECTION)}>
      <div className={`${WRAP} grid gap-10`}>
        <div className="grid max-w-3xl gap-4">
          <h2 id="sec-title" className={H2}>{t('secTitle')}</h2>
          <p className={BODY}>{t('secLead')}</p>
        </div>
        <div className="grid grid-cols-[minmax(0,1fr)] items-start gap-10 lg:grid-cols-12 lg:gap-12">
          <div className="grid min-w-0 gap-8 lg:col-span-7">
            <dl className="grid gap-x-8 gap-y-7 sm:grid-cols-2">
              {items.map((it) => (
                <div key={it.title} className="grid content-start gap-2 border-t border-border-default pt-5">
                  <dt className="text-base font-semibold text-fg-primary">{it.title}</dt>
                  <dd className="text-sm leading-relaxed text-fg-muted text-pretty">{it.body}</dd>
                </div>
              ))}
            </dl>
            <p className="text-sm text-fg-muted">{t('secLang')}</p>
          </div>
          <div className="grid min-w-0 gap-6 lg:col-span-5">
            <Fragment title={t('trustFragBackup')} aside={t('trustFragBackupAside')}>
              <ul className="grid">
                {[t('trustFragUsers'), t('trustFragCourses'), t('trustFragFiles')].map((row) => (
                  <li key={row} className="flex items-center gap-4 border-b border-border-subtle py-4 text-sm text-fg-primary last:border-b-0">
                    {row}<span className={cn(CHIP, 'ml-auto bg-status-success-soft text-status-success-fg')}>{t('trustFragIncluded')}</span>
                  </li>
                ))}
              </ul>
              <span className="inline-flex h-control items-center justify-self-start rounded-md bg-fill-strong px-6 text-sm font-medium text-fg-on-strong">{t('trustFragDownload')}</span>
            </Fragment>
            <Fragment title={t('trustFragDomain')}>
              <ul className="grid">
                <li className="flex items-center gap-4 border-b border-border-subtle py-4">
                  <span className="grid min-w-0 gap-1"><span className="text-xs text-fg-muted">{t('trustFragSub')}</span><span className="truncate font-mono text-sm text-fg-primary">{t('trustFragSubHost')}</span></span>
                  <span className={cn(CHIP, 'ml-auto bg-fill-subtle text-fg-muted')}>{t('trustFragActive')}</span>
                </li>
                <li className="flex items-center gap-4 py-4">
                  <span className="grid min-w-0 gap-1"><span className="text-xs text-fg-muted">{t('trustFragCustom')}</span><span className="truncate font-mono text-sm text-fg-primary">{t('trustFragCustomHost')}</span></span>
                  <span className={cn(CHIP, 'ml-auto bg-status-success-soft text-status-success-fg')}>{t('trustFragVerified')}</span>
                </li>
              </ul>
            </Fragment>
            <p className="text-xs text-fg-muted">{t('sampleNote')}</p>
          </div>
        </div>
      </div>
    </section>
  );
}
