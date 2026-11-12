import { getTranslations } from 'next-intl/server';
import { LocaleButtons } from '@/components/landing/landing-nav';
import { LEGAL_PATHS } from '@/lib/legal/links';

interface Section { title: string; paragraphs?: Record<string, string>; items?: Record<string, string> }

/** Documento legal público del dominio principal (privacidad o términos): borrador visible, fecha, secciones y enlace al otro documento. */
export async function LegalDocument({ kind }: { kind: 'privacy' | 'terms' }) {
  const t = await getTranslations('legal');
  const sections = Object.values(t.raw(`${kind}.sections`) as Record<string, Section>);
  const contact = t('contactPlaceholder');
  const other = kind === 'privacy' ? { href: LEGAL_PATHS.terms, label: t('termsLink') } : { href: LEGAL_PATHS.privacy, label: t('privacyLink') };
  return (
    <div className="min-h-dvh overflow-x-clip bg-bg-app text-fg-default">
      <header className="border-b border-border-subtle">
        <div className="mx-auto flex w-full max-w-3xl items-center justify-between gap-4 px-6 py-4">
          <a href="/" className="rounded-sm text-sm font-semibold text-fg-primary focus-visible:focus-ring">{t('home')}</a>
          <nav aria-label={t('navLabel')} className="flex gap-5 text-sm">
            <a className="py-2 text-fg-muted hover:text-fg-primary" href={LEGAL_PATHS.privacy} aria-current={kind === 'privacy' ? 'page' : undefined}>{t('privacyLink')}</a>
            <a className="py-2 text-fg-muted hover:text-fg-primary" href={LEGAL_PATHS.terms} aria-current={kind === 'terms' ? 'page' : undefined}>{t('termsLink')}</a>
          </nav>
        </div>
      </header>
      <main className="mx-auto w-full max-w-3xl px-6 py-10">
        <div role="note" className="mb-8 rounded-lg bg-status-warning-soft p-4 text-sm text-fg-primary">
          <p className="font-semibold">{t('draftBanner')}</p>
          <p className="mt-1">{t('draftNote')}</p>
        </div>
        <h1 className="font-display text-3xl font-semibold tracking-tight text-fg-primary text-balance sm:text-4xl">{t(`${kind}.title`)}</h1>
        <p className="mt-2 text-sm text-fg-muted">{t('updated')}</p>
        <p className="mt-6 text-base leading-relaxed text-fg-muted text-pretty">{t(`${kind}.intro`)}</p>
        <div className="mt-8 grid gap-8">
          {sections.map((s, i) => (
            <section key={s.title} aria-labelledby={`legal-${i}`}>
              <h2 id={`legal-${i}`} className="text-lg font-semibold tracking-tight text-fg-primary">{s.title}</h2>
              {Object.values(s.paragraphs ?? {}).map((p) => <p key={p} className="mt-2 break-words text-base leading-relaxed text-fg-muted text-pretty">{p.replace('{contact}', contact)}</p>)}
              {s.items ? <ul className="mt-2 grid list-disc gap-1 pl-5 text-base leading-relaxed text-fg-muted">{Object.values(s.items).map((it) => <li key={it}>{it}</li>)}</ul> : null}
            </section>
          ))}
        </div>
      </main>
      <footer className="border-t border-border-subtle bg-bg-sunken">
        <div className="mx-auto flex w-full max-w-3xl flex-wrap items-center justify-between gap-4 px-6 py-6 text-sm">
          <a className="py-2 text-fg-muted hover:text-fg-primary" href={other.href}>{other.label}</a>
          <LocaleButtons />
        </div>
      </footer>
    </div>
  );
}
