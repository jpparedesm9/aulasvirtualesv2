'use client';
import { AlertCircle } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useMemo } from 'react';
import { Badge, SortableList, type SortableLabels } from '@/components/ui';
import type { SiteBlock } from '@/lib/site/types';
import { cn } from '@/lib/utils/cn';
import { BLOCK_ICONS } from './block-meta';
import { useBlockLabels } from './use-block-labels';

function useSortLabels(): SortableLabels {
  const t = useTranslations('admin.site.sort');
  return useMemo(() => ({
    handle: (title: string) => t('dragHandle', { title }),
    moveUp: (title: string) => t('moveUp', { title }),
    moveDown: (title: string) => t('moveDown', { title }),
    grabbed: (title: string, position: number, total: number) => t('grabbed', { title, position, total }),
    moved: (title: string, position: number, total: number) => t('moved', { title, position, total }),
    dropped: (title: string, position: number, total: number) => t('dropped', { title, position, total }),
    cancelled: (title: string) => t('cancelled', { title }),
    instructions: t('instructions'),
  }), [t]);
}

export interface OutlineProps {
  blocks: readonly SiteBlock[];
  selectedId: string | null;
  locale: string;
  defaultLocale: string;
  /** Bloques con errores de validación: la fila lleva un icono y un texto «tiene errores». */
  invalidIds?: ReadonlySet<string>;
  onSelect: (id: string) => void;
  onMove: (id: string, toIndex: number) => void;
}

/** Lista reordenable de bloques (arrastre, asa de teclado y botones Subir/Bajar); seleccionar una fila selecciona el bloque. */
export function Outline({ blocks, selectedId, locale, defaultLocale, invalidIds, onSelect, onMove }: OutlineProps) {
  const t = useTranslations('admin.site');
  const labels = useSortLabels();
  const { typeName, snippet, title } = useBlockLabels(locale, defaultLocale);
  return (
    <section aria-labelledby="site-outline-title" className="grid grid-cols-1 gap-4">
      <h2 id="site-outline-title" className="text-sm font-semibold text-fg-primary">{t('outline.title')}</h2>
      <SortableList listId="site-blocks" group="site-blocks" items={blocks} getTitle={title} labels={labels} ariaLabel={t('outline.title')}
        empty={<p className="text-xs text-fg-muted">{t('outline.empty')}</p>}
        // `SortableList` ya ignora lo que no esté en la lista al arrastrar entre listas del mismo grupo; aquí se descarta un id ajeno.
        onMove={(id, toListId, toIndex) => { if (toListId === 'site-blocks' && blocks.some((b) => b.id === id)) onMove(id, toIndex); }}
        renderItem={(block, handle, moveButtons) => {
          const Icon = BLOCK_ICONS[block.type];
          const selected = block.id === selectedId;
          return (
            <div className={cn('flex items-center gap-1 rounded-lg border bg-bg-surface pr-1', selected ? 'border-accent bg-accent-soft' : 'border-border-subtle')}>
              {handle}
              <button type="button" data-outline-select={block.id} aria-label={title(block)} aria-current={selected ? 'true' : undefined} onClick={() => onSelect(block.id)}
                className="flex min-w-0 flex-1 items-center gap-3 rounded-md py-3 text-left text-sm text-fg-primary focus-visible:focus-ring focus-visible:-outline-offset-2">
                <Icon aria-hidden strokeWidth={1.75} className="size-icon shrink-0 text-fg-muted" />
                <span className={cn('truncate', block.hidden && 'text-fg-muted')}>{snippet(block) || typeName(block.type)}</span>
              </button>
              {invalidIds?.has(block.id) ? <span className="inline-flex shrink-0 items-center text-status-danger-fg"><AlertCircle aria-hidden strokeWidth={1.75} className="size-icon" /><span className="sr-only">{t('outline.invalid')}</span></span> : null}
              {block.hidden ? <Badge size="sm">{t('outline.hidden')}</Badge> : null}
              {moveButtons}
            </div>
          );
        }} />
    </section>
  );
}
