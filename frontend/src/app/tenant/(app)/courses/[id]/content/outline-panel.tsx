'use client';
import { Check, ChevronDown, CircleDot, LayoutGrid } from 'lucide-react';
import { AppLink } from '@/components/ui/app-link';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import type { MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import { BLOCK_META, BLOCKS, groupByBlock, isLockedSection, unitTitle } from '@/lib/material/blocks';
import { itemState } from '@/lib/material/classroom';
import type { CourseProgress } from '@/lib/progress/types';
import { cn } from '@/lib/utils/cn';
import { itemMeta } from './item-meta';
import { ItemThumb } from './item-thumb';

export interface OutlinePanelProps {
  sections: readonly MaterialSectionDto[];
  progress?: CourseProgress;
  currentId?: string | null;
  onSelect: (itemId: string) => void;
  /** Todas las secciones abiertas (p. ej. mientras se busca por título). */
  forceOpen?: boolean;
  /** Con esta función cada unidad lleva, junto a su título, un enlace a su página (el aula del estudiante). */
  unitHref?: (sectionId: string) => string;
}

/** Porcentaje visto de un vídeo con duración conocida; 0 (sin barra) si no hay seguimiento, duración o posición. */
function watchedPercent(item: MaterialItemDto, progress: CourseProgress | undefined): number {
  const duration = item.video?.durationSeconds;
  const mine = progress?.tracked ? progress.items.find((x) => x.itemId === item.id) : undefined;
  if (duration && mine?.completed) return 100;
  const position = mine?.position;
  return duration && position ? Math.min(100, Math.max(1, Math.round((position / duration) * 100))) : 0;
}

/** Índice del curso: unidades plegables (las programadas, que solo son marcador, no se pintan) con las filas agrupadas por apartado (la del ítem actual abierta), filas con miniatura, duración y estado en texto. */
export function OutlinePanel({ sections: all, progress, currentId, onSelect, forceOpen = false, unitHref }: OutlinePanelProps) {
  const t = useTranslations('material');
  const tu = useTranslations('units');
  const base = useId();
  const [manual, setManual] = useState<Record<string, boolean>>({});
  // Las unidades bloqueadas son solo un marcador sin ítems: no entran en el índice.
  const sections = all.filter((s) => !isLockedSection(s));
  const currentSectionId = sections.find((s) => s.items.some((i) => i.id === currentId))?.id;
  const defaultOpen = currentSectionId ?? sections[0]?.id;
  // Derivar de props (sin efecto): al cambiar el ítem actual, se descarta el pliegue manual de su sección para que se abra.
  const [prevCurrentId, setPrevCurrentId] = useState(currentId);
  if (prevCurrentId !== currentId) {
    setPrevCurrentId(currentId);
    if (currentSectionId) {
      setManual((m) => {
        const { [currentSectionId]: _dropped, ...rest } = m;
        return rest;
      });
    }
  }
  const isOpen = (id: string) => forceOpen || (manual[id] ?? id === defaultOpen);
  return (
    <div className="grid gap-3">
      {sections.map((s) => {
        const open = isOpen(s.id);
        const counts = progress?.tracked ? progress.sections.find((x) => x.sectionId === s.id)?.counts : undefined;
        const listId = `${base}-${s.id}`;
        return (
          <section key={s.id} className="min-w-0">
            <h3 className="flex items-center gap-1">
              <button type="button" aria-expanded={open} aria-controls={listId} onClick={() => setManual((m) => ({ ...m, [s.id]: !open }))}
                className="flex min-w-0 flex-1 items-center gap-3 rounded-md px-2 py-2 text-left text-sm font-semibold text-fg-primary focus-visible:focus-ring">
                <ChevronDown aria-hidden strokeWidth={1.75} className={cn('size-icon shrink-0 text-fg-muted transition-transform duration-200 motion-reduce:transition-none', open ? 'rotate-0' : '-rotate-90')} />
                <span className="min-w-0 flex-1 truncate">{unitTitle(s, tu).heading}</span>
                {counts ? <span className="shrink-0 text-xs font-normal tabular-nums text-fg-muted">{t('sectionProgress', { done: counts.done, total: counts.total })}</span> : null}
              </button>
              {unitHref ? (
                <AppLink href={unitHref(s.id)} title={tu('openUnit')} className="inline-flex size-control-sm shrink-0 items-center justify-center rounded-md text-fg-muted hover:bg-fill-subtle hover:text-fg-primary focus-visible:focus-ring">
                  <LayoutGrid aria-hidden strokeWidth={1.75} className="size-icon-sm" /><span className="sr-only">{tu('openUnitNamed', { unit: unitTitle(s, tu).heading })}</span>
                </AppLink>
              ) : null}
            </h3>
            <ul id={listId} aria-label={s.title} hidden={!open} className="grid gap-1">
              {BLOCKS.flatMap((block) => {
                const items = groupByBlock(s.items)[block];
                if (items.length === 0) return [];
                return [
                  <li key={`block-${block}`}><p className="ds-overline px-2 pt-2">{tu(BLOCK_META[block].labelKey)}</p></li>,
                  ...items.map((item) => {
                const state = itemState(item.id, progress);
                const current = item.id === currentId;
                const percent = watchedPercent(item, progress);
                return (
                  <li key={item.id}>
                    <button type="button" aria-current={current ? 'true' : undefined} onClick={() => onSelect(item.id)}
                      className={cn('flex w-full items-center gap-3 rounded-lg px-2 py-2 text-left transition-colors duration-150 hover:bg-fill-subtle focus-visible:focus-ring', current && 'bg-fill-subtle')}>
                      <ItemThumb item={item} />
                      <span className="grid min-w-0 flex-1 gap-0.5">
                        <span className="truncate text-sm font-medium text-fg-primary">{item.title}<span className="sr-only">{`. ${t(`kind${item.kind}`)}`}</span></span>
                        <span className="truncate text-xs text-fg-muted">{itemMeta(item)}{current && item.kind === 'VIDEO' ? <span className="ml-1.5 font-medium text-fg-link">{t('nowWatching')}</span> : null}</span>
                        {percent > 0 ? (
                          <>
                            <span aria-hidden className="mt-0.5 block h-1 overflow-hidden rounded-full bg-fill-subtle"><span data-testid="watched-bar" className="block h-full bg-fg-link" style={{ width: `${percent}%` }} /></span>
                            <span className="sr-only">{t('watchedPercent', { percent })}</span>
                          </>
                        ) : null}
                      </span>
                      {progress?.tracked ? (
                        <span className="inline-flex shrink-0 items-center gap-1 text-xs text-fg-muted">
                          {state === 'done' ? <Check aria-hidden strokeWidth={2} className="size-4 text-status-success-fg" /> : state === 'inProgress' ? <CircleDot aria-hidden strokeWidth={2} className="size-4 text-fg-link" /> : null}
                          <span className="sr-only">{t(state === 'done' ? 'stateDone' : state === 'inProgress' ? 'stateInProgress' : 'statePending')}</span>
                        </span>
                      ) : null}
                    </button>
                  </li>
                );
              }),
                ];
              })}
            </ul>
          </section>
        );
      })}
    </div>
  );
}
