import { Search } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { cn } from '@/lib/utils/cn';
import { CHIP, H2, SECTION, SELECTION_ON_GREEN, WRAP } from './tokens';

/**
 * Inteligencia artificial: sección propia sobre verde oscuro. Solo describe lo que el producto hace hoy: la búsqueda por significado en la
 * comunidad de cada curso (alterna con la búsqueda por palabras), el panel de resumen, capítulos y conceptos de un vídeo transcrito con su búsqueda
 * interna, y el cupo mensual de «consultas» (una consulta = una búsqueda por significado). No hay tutor conversacional ni generación de
 * evaluaciones, y por eso no se mencionan. Las dos piezas de la derecha son ilustraciones con datos de muestra, rotuladas como tales.
 */
export function AiSection() {
  const t = useTranslations('landing');
  const points = [
    { title: t('ai1Title'), body: t('ai1Body') },
    { title: t('ai2Title'), body: t('ai2Body') },
    { title: t('ai3Title'), body: t('ai3Body') },
  ];
  const chapters = [['00:00', t('aiMockC1')], ['04:20', t('aiMockC2')], ['11:05', t('aiMockC3')]] as const;
  const results = [{ title: t('aiMockR1'), text: t('aiMockR1Text') }, { title: t('aiMockR2'), text: t('aiMockR2Text') }];

  return (
    <section id="ia" aria-labelledby="ia-title" className={cn('scroll-mt-16 bg-forest-900 text-white', SECTION, SELECTION_ON_GREEN)}>
      <div className={`${WRAP} grid grid-cols-[minmax(0,1fr)] items-start gap-11 lg:grid-cols-12 lg:gap-12`}>
        <div className="grid min-w-0 grid-cols-[minmax(0,1fr)] content-start gap-8 lg:col-span-5">
          <div className="grid gap-4">
            <h2 id="ia-title" className={cn(H2, 'text-white')}>{t('aiTitle')}</h2>
            <p className="text-lg leading-relaxed text-forest-200 text-pretty">{t('aiLead')}</p>
          </div>
          <ul className="grid gap-6">
            {points.map((p) => (
              <li key={p.title} className="grid gap-2 border-t border-white/15 pt-5">
                <h3 className="text-lg font-semibold tracking-tight text-white">{p.title}</h3>
                <p className="text-base leading-relaxed text-forest-200 text-pretty">{p.body}</p>
              </li>
            ))}
          </ul>
        </div>

        {/* Ilustración: lo que ve un estudiante. Decorativa para el lector de pantalla (el texto de al lado dice lo mismo). */}
        <div className="grid min-w-0 grid-cols-[minmax(0,1fr)] gap-5 lg:col-span-7">
          <div aria-hidden className="grid grid-cols-[minmax(0,1fr)] gap-5 rounded-xl bg-bg-surface p-6 text-fg-default shadow-xl ring-1 ring-black/5 sm:p-7">
            <div className="flex flex-wrap items-center justify-between gap-x-4 gap-y-3">
              <span className="text-sm font-semibold text-fg-primary">{t('aiMockSearch')}</span>
              <span className="flex rounded-md bg-fill-subtle p-1 text-xs font-medium">
                <span className="rounded-sm px-4 py-2 text-fg-muted">{t('aiMockWords')}</span>
                <span className="rounded-sm bg-bg-surface px-4 py-2 text-fg-primary shadow-xs">{t('aiMockMeaning')}</span>
              </span>
            </div>
            <div className="flex h-control items-center gap-4 rounded-md border border-border-default bg-bg-surface px-5 text-sm text-fg-primary">
              <Search aria-hidden className="size-icon shrink-0 text-fg-muted" />
              <span className="truncate">{t('aiMockQuery')}</span>
            </div>
            <ul className="grid gap-3">
              {results.map((r) => (
                <li key={r.title} className="grid gap-1 rounded-md bg-bg-sunken px-5 py-4">
                  <span className="text-sm font-medium text-fg-primary">{r.title}</span>
                  <span className="text-xs leading-relaxed text-fg-muted">{r.text}</span>
                </li>
              ))}
            </ul>
          </div>

          <div aria-hidden className="grid grid-cols-[minmax(0,1fr)] gap-5 rounded-xl bg-bg-surface p-6 text-fg-default shadow-xl ring-1 ring-black/5 sm:p-7">
            <div className="flex items-baseline justify-between gap-4">
              <span className="text-sm font-semibold text-fg-primary">{t('aiMockVideo')}</span>
              <span className={cn(CHIP, 'bg-accent-soft text-fg-link')}>{t('aiMockSummary')}</span>
            </div>
            <p className="text-sm leading-relaxed text-fg-default">{t('aiMockSummaryText')}</p>
            <div className="grid gap-5 sm:grid-cols-[minmax(0,3fr)_minmax(0,2fr)]">
              <div className="grid gap-2">
                <span className="text-xs font-semibold uppercase tracking-caps text-fg-muted">{t('aiMockChapters')}</span>
                <ul className="grid">
                  {chapters.map(([time, label]) => (
                    <li key={time} className="flex items-baseline gap-4 border-b border-border-subtle py-3 text-sm last:border-b-0">
                      <span className="font-mono text-xs tabular-nums text-fg-muted">{time}</span>
                      <span className="text-fg-primary">{label}</span>
                    </li>
                  ))}
                </ul>
              </div>
              <div className="grid content-start gap-2">
                <span className="text-xs font-semibold uppercase tracking-caps text-fg-muted">{t('aiMockConcepts')}</span>
                <ul className="flex flex-wrap gap-2">
                  {[t('aiMockK1'), t('aiMockK2'), t('aiMockK3')].map((k) => (
                    <li key={k} className={cn(CHIP, 'bg-fill-subtle text-fg-default')}>{k}</li>
                  ))}
                </ul>
              </div>
            </div>
          </div>
          <p className="text-xs text-forest-300">{t('aiNote')}</p>
        </div>
      </div>
    </section>
  );
}
