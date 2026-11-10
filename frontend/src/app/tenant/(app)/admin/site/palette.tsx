'use client';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { cn } from '@/lib/utils/cn';
import type { SiteBlockType } from '@/lib/site/types';
import { BLOCK_ICONS, BLOCK_TYPES, NEEDS_SEED } from './block-meta';
import { MAX_BLOCKS, type NewBlockSeed } from './editor-state';
import { SEED_DIALOGS } from './seed-dialogs';

/** Tipos que la paleta ofrece hoy: los que se crean sin dato previo y los que tienen su diálogo registrado. */
export const PALETTE_TYPES: readonly SiteBlockType[] = BLOCK_TYPES.filter((type) => !NEEDS_SEED.has(type) || type in SEED_DIALOGS);

export interface PaletteProps {
  /** Bloques que tiene la página: con `MAX_BLOCKS` la paleta se desactiva. */
  count: number;
  onAdd: (type: SiteBlockType, seed?: NewBlockSeed) => void;
}

/** Botones (no un menú) para añadir bloques tras el seleccionado; los que piden un dato abren su diálogo de `SEED_DIALOGS`. */
export function Palette({ count, onAdd }: PaletteProps) {
  const t = useTranslations('admin.site');
  const headingId = useId();
  const noteId = useId();
  const [seeding, setSeeding] = useState<SiteBlockType | null>(null);
  const full = count >= MAX_BLOCKS;
  const SeedDialog = seeding ? SEED_DIALOGS[seeding] : undefined;

  return (
    <section aria-labelledby={headingId} data-focus-fallback className="grid grid-cols-1 gap-4">
      <h2 id={headingId} className="text-sm font-semibold text-fg-primary">{t('palette.title')}</h2>
      {full ? <p id={noteId} className="text-xs text-status-warning-fg">{t('palette.full', { max: MAX_BLOCKS })}</p> : null}
      <ul className="grid grid-cols-1 gap-2 sm:grid-cols-2 lg:grid-cols-1">
        {PALETTE_TYPES.map((type) => {
          const Icon = BLOCK_ICONS[type];
          return (
            <li key={type}>
              <button type="button" disabled={full} aria-describedby={full ? noteId : undefined}
                onClick={() => { if (type in SEED_DIALOGS) setSeeding(type); else onAdd(type); }}
                className={cn('flex w-full items-start gap-4 rounded-lg border border-border-subtle bg-bg-surface p-4 text-left transition-colors duration-150 hover:border-border-default hover:bg-fill-subtle focus-visible:focus-ring focus-visible:-outline-offset-2 disabled:pointer-events-none disabled:opacity-50')}>
                <Icon aria-hidden strokeWidth={1.75} className="mt-0.5 size-icon shrink-0 text-fg-muted" />
                <span className="grid gap-0.5">
                  <span className="text-sm font-medium text-fg-primary">{t(`blocks.${type}.name`)}</span>{' '}
                  <span className="text-xs text-fg-muted">{t(`blocks.${type}.description`)}</span>
                </span>
              </button>
            </li>
          );
        })}
      </ul>
      {seeding && SeedDialog ? (
        <SeedDialog onClose={() => setSeeding(null)} onSeed={(seed) => { onAdd(seeding, seed); setSeeding(null); }} />
      ) : null}
    </section>
  );
}
