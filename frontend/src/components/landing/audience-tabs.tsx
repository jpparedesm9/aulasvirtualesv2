'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { cn } from '@/lib/utils/cn';

const IDS = ['school', 'higher', 'company', 'academy'] as const;
type Id = (typeof IDS)[number];

/** «Hecho para quien enseña»: pestañas por tipo de institución. Botones con `aria-pressed`; el panel se anuncia con `aria-live`. */
export function AudienceTabs() {
  const t = useTranslations('landing');
  const [active, setActive] = useState<Id>('school');

  return (
    <div className="grid gap-9 lg:grid-cols-[minmax(0,5fr)_minmax(0,7fr)] lg:gap-13">
      <div className="grid content-start gap-8">
        <h2 className="font-display text-3xl font-semibold tracking-tighter text-fg-primary sm:text-4xl lg:text-display">{t('audienceTitle')}</h2>
        <div className="flex flex-wrap gap-4" role="group" aria-label={t('audienceTitle')}>
          {IDS.map((id) => (
            <button key={id} type="button" aria-pressed={active === id} onClick={() => setActive(id)}
              className={cn(
                'h-control-lg rounded-full px-7 text-base font-medium ring-1 ring-inset transition-[background-color,transform] duration-150 ease-out focus-visible:focus-ring active:scale-[0.97]',
                active === id ? 'bg-fill-strong text-fg-on-strong ring-transparent' : 'bg-bg-surface text-fg-default ring-border-default hover:bg-fill-subtle',
              )}>
              {t(`a_${id}_label`)}
            </button>
          ))}
        </div>
      </div>

      <div aria-live="polite" className="grid gap-8 rounded-2xl border border-border-subtle bg-bg-surface p-8 sm:p-10">
        <h3 className="font-display text-2xl font-semibold tracking-tight text-fg-primary sm:text-3xl">{t(`a_${active}_title`)}</h3>
        <p className="max-w-[52ch] text-base leading-relaxed text-fg-muted sm:text-lg">{t(`a_${active}_body`)}</p>
        <ul className="grid gap-5">
          {(['p1', 'p2', 'p3'] as const).map((p) => (
            <li key={p} className="flex items-start gap-5">
              <span aria-hidden className="mt-1 grid size-7 shrink-0 place-items-center rounded-full bg-accent text-fg-on-brand">
                <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="3" strokeLinecap="round" strokeLinejoin="round"><path d="M5 12.5l4.5 4.5L19 7.5" /></svg>
              </span>
              <span className="font-medium text-fg-primary">{t(`a_${active}_${p}`)}</span>
            </li>
          ))}
        </ul>
      </div>
    </div>
  );
}
