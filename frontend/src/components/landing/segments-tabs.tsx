'use client';
import { useTranslations } from 'next-intl';
import { useRef, useState, type KeyboardEvent } from 'react';
import type { Photo } from '@/lib/landing/media';
import { cn } from '@/lib/utils/cn';

export const SEGMENT_IDS = ['Colegios', 'Universidades', 'Empresas', 'Academias'] as const;
export type SegmentId = (typeof SEGMENT_IDS)[number];

/** «Hecho para quien enseña»: pestañas por tipo de institución con navegación por flechas (patrón WAI-ARIA de tabs). */
export function SegmentsTabs({ images }: { images: Record<SegmentId, Photo | null> }) {
  const t = useTranslations('landing');
  const [active, setActive] = useState(0);
  const tabs = useRef<(HTMLButtonElement | null)[]>([]);
  const id = SEGMENT_IDS[active]!;
  const image = images[id];

  const onKey = (e: KeyboardEvent<HTMLButtonElement>, i: number) => {
    const last = SEGMENT_IDS.length - 1;
    const next = e.key === 'ArrowRight' ? (i === last ? 0 : i + 1) : e.key === 'ArrowLeft' ? (i === 0 ? last : i - 1) : e.key === 'Home' ? 0 : e.key === 'End' ? last : null;
    if (next === null) return;
    e.preventDefault();
    setActive(next);
    tabs.current[next]?.focus();
  };

  return (
    <div className="grid gap-9">
      <div role="tablist" aria-label={t('segLabel')} className="flex max-w-full flex-wrap gap-2 self-start rounded-lg bg-fill-subtle p-2">
        {SEGMENT_IDS.map((s, i) => (
          <button key={s} ref={(el) => { tabs.current[i] = el; }} type="button" role="tab" id={`seg-tab-${i}`} aria-selected={i === active} aria-controls="seg-panel"
            tabIndex={i === active ? 0 : -1} onClick={() => setActive(i)} onKeyDown={(e) => onKey(e, i)}
            className={cn('h-control rounded-md px-6 text-sm font-medium transition-[background-color,box-shadow] duration-150 focus-visible:focus-ring',
              i === active ? 'bg-bg-surface text-fg-primary shadow-sm' : 'text-fg-muted hover:text-fg-primary')}>
            {t(`seg${s}Label`)}
          </button>
        ))}
      </div>

      <div id="seg-panel" role="tabpanel" aria-labelledby={`seg-tab-${active}`} className={cn('grid items-center gap-9 lg:gap-12', image && 'lg:grid-cols-2')}>
        {image ? (
          <div className="aspect-[4/3] overflow-hidden rounded-2xl bg-fill-subtle">
            <img src={image.src} alt="" width={image.width} height={image.height} loading="lazy" className="size-full object-cover" />
          </div>
        ) : null}
        <div className="grid max-w-xl gap-5">
          <h3 className="font-display text-2xl font-semibold leading-tight tracking-tight text-fg-primary text-balance sm:text-3xl">{t(`seg${id}Title`)}</h3>
          <p className="text-base leading-relaxed text-fg-muted text-pretty">{t(`seg${id}Lead`)}</p>
          <dl className="mt-3 grid">
            {(['1', '2', '3'] as const).map((n) => (
              <div key={n} className="grid gap-4 border-t border-border-subtle py-5 sm:grid-cols-[minmax(0,1fr)_minmax(0,1.4fr)]">
                <dt className="text-sm font-semibold text-fg-primary">{t(`seg${id}K${n}`)}</dt>
                <dd className="text-sm leading-relaxed text-fg-muted">{t(`seg${id}V${n}`)}</dd>
              </div>
            ))}
          </dl>
          {id === 'Academias' ? <p className="text-sm text-fg-subtle">{t('segAcademiasNote')}</p> : null}
        </div>
      </div>
    </div>
  );
}
