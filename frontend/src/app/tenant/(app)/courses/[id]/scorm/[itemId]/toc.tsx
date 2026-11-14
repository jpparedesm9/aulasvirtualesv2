'use client';
import { ChevronDown, CircleCheck, CircleDashed, CircleDot, CircleX, FileText, Folder, ListTree } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useId, useMemo, useState } from 'react';
import type { LaunchTocNode, ScoStatus } from '@/lib/scorm/types';
import { cn } from '@/lib/utils/cn';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
const STATUS_ICON: Record<ScoStatus, typeof CircleCheck> = {
  NOT_STARTED: CircleDashed, IN_PROGRESS: CircleDot, COMPLETED: CircleCheck, PASSED: CircleCheck, FAILED: CircleX,
};

export interface TocProps {
  nodes: LaunchTocNode[];
  /** Estado de cada módulo con seguimiento; los recursos (`ASSET`) no tienen. */
  statuses: Record<string, ScoStatus>;
  current: string | null;
  onSelect: (id: string) => void;
  /** Pantalla pequeña: el índice empieza plegado (queda arriba del contenido). */
  small: boolean;
}

/**
 * El índice de módulos del paquete, en árbol (`parentId`). Cada módulo dice su estado con texto, no solo con color ni icono; las carpetas
 * son títulos y lo que tiene inicio (módulo o recurso) se puede abrir. Plegable: en pantallas pequeñas empieza plegado; lo que la persona
 * elija manda después.
 */
export function Toc({ nodes, statuses, current, onSelect, small }: TocProps) {
  const t = useTranslations('scorm.player');
  const listId = useId();
  const [open, setOpen] = useState<boolean | null>(null);
  const expanded = open ?? !small;
  const children = useMemo(() => {
    const ids = new Set(nodes.map((n) => n.id));
    const out = new Map<string | null, LaunchTocNode[]>();
    for (const n of [...nodes].sort((a, b) => a.position - b.position)) {
      const parent = n.parentId && ids.has(n.parentId) ? n.parentId : null;
      out.set(parent, [...(out.get(parent) ?? []), n]);
    }
    return out;
  }, [nodes]);

  const branch = (parent: string | null, depth: number) => (
    <ul className={cn('grid gap-1', depth > 0 && 'mt-1 border-l border-border-subtle pl-3')}>
      {(children.get(parent) ?? []).map((n) => {
        const status = n.kind === 'SCO' ? statuses[n.id] ?? 'NOT_STARTED' : null;
        const Icon = status ? STATUS_ICON[status] : n.kind === 'FOLDER' ? Folder : FileText;
        const isCurrent = n.id === current;
        return (
          <li key={n.id}>
            {n.launchPath != null ? (
              <button type="button" onClick={() => onSelect(n.id)} aria-current={isCurrent ? 'true' : undefined}
                className={cn('flex w-full items-start gap-3 rounded-md px-3 py-2 text-left text-sm focus-visible:focus-ring',
                  isCurrent ? 'bg-accent-soft text-fg-primary' : 'text-fg-default hover:bg-fill-subtle')}>
                <Icon {...ICON} className={cn('mt-0.5 size-icon shrink-0', status === 'FAILED' ? 'text-status-danger-fg' : status === 'COMPLETED' || status === 'PASSED' ? 'text-status-success-fg' : 'text-fg-muted')} />
                <span className="grid min-w-0 gap-0.5">
                  <span className={cn('break-words', isCurrent && 'font-semibold')}>{n.title}</span>
                  {status ? <span className="text-xs text-fg-muted">{t(`status.${status}`)}</span> : null}
                </span>
              </button>
            ) : (
              <span className="flex items-start gap-3 px-3 py-2 text-sm font-medium text-fg-muted">
                <Icon {...ICON} className="mt-0.5 size-icon shrink-0" /><span className="break-words">{n.title}</span>
              </span>
            )}
            {children.has(n.id) ? branch(n.id, depth + 1) : null}
          </li>
        );
      })}
    </ul>
  );

  return (
    <nav aria-label={t('tocLabel')} className="border-b border-border-subtle bg-bg-surface md:w-72 md:shrink-0 md:overflow-y-auto md:border-b-0 md:border-r">
      <button type="button" aria-expanded={expanded} aria-controls={listId} onClick={() => setOpen(!expanded)}
        className="flex w-full items-center gap-3 px-4 py-3 text-sm font-semibold text-fg-primary hover:bg-fill-subtle focus-visible:focus-ring">
        <ListTree {...ICON} className="size-icon shrink-0 text-fg-muted" />
        <span className="flex-1 text-left">{t('toc')}</span>
        <ChevronDown {...ICON} className={cn('size-icon shrink-0 text-fg-muted transition-transform', expanded && 'rotate-180')} />
      </button>
      <div id={listId} hidden={!expanded} className="px-2 pb-4">{branch(null, 0)}</div>
    </nav>
  );
}
