'use client';
import { Check, CircleDot } from 'lucide-react';
import { useRouter } from 'next/navigation';
import { useLocale, useTranslations } from 'next-intl';
import { useId, type ReactNode } from 'react';
import type { ItemBlock, MaterialItemDto } from '@/lib/api/types';
import type { Deadline } from '@/lib/calendar/types';
import { COVER_CLASSES } from '@/lib/courses/cover';
import { BLOCK_META } from '@/lib/material/blocks';
import { itemState, learnHref } from '@/lib/material/classroom';
import type { CourseProgress } from '@/lib/progress/types';
import { cn } from '@/lib/utils/cn';
import { KIND_ICONS, itemMeta } from '../../content/item-meta';

/** Tinte de la cabecera de cada apartado: tokens suaves del tema (nunca colores literales), a juego con su color de `BLOCK_META`. */
const TINT: Record<ItemBlock, string> = {
  RESOURCES: 'bg-accent-soft',
  ACTIVITIES: 'bg-status-warning-soft',
  ASSESSMENT: 'bg-status-info-soft',
  PROJECT: 'bg-status-success-soft',
  LIVE: 'bg-status-danger-soft',
};

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/** Marco común de las cinco tarjetas: `section` con su `h2` (icono + nombre del apartado) en una cabecera teñida. */
export function BlockShell({ block, className, children }: { block: ItemBlock; className?: string; children: ReactNode }) {
  const t = useTranslations('units');
  const id = useId();
  const { icon: Icon, cover, labelKey } = BLOCK_META[block];
  return (
    <section aria-labelledby={id} className={cn('flex flex-col overflow-hidden rounded-xl bg-bg-surface shadow-xs ring-1 ring-inset ring-border-subtle', className)}>
      <div aria-hidden className={cn('h-1 bg-gradient-to-r', COVER_CLASSES[cover])} />
      <div className={cn('flex items-center gap-3 px-5 py-4', TINT[block])}>
        <span className="grid size-8 shrink-0 place-items-center rounded-lg bg-bg-surface text-fg-primary shadow-xs"><Icon className="size-icon" {...ICON} /></span>
        <h2 id={id} className="text-sm font-semibold tracking-tight text-fg-primary">{t(labelKey)}</h2>
      </div>
      <div className="flex flex-1 flex-col p-3">{children}</div>
    </section>
  );
}

export interface BlockCardProps {
  /** Los apartados de ítems; las clases síncronas tienen su propia tarjeta (`LiveBlock`). */
  block: Exclude<ItemBlock, 'LIVE'>;
  /** Ítems del apartado, en su orden. */
  items: readonly MaterialItemDto[];
  courseId: string;
  progress: CourseProgress | undefined;
  /** Entregas del calendario del curso: la fila de una tarea o un foro con fecha muestra «Entrega: …». */
  deadlines: readonly Deadline[];
  /** Quien edita abre el aula en vista previa. */
  preview: boolean;
  /** Elige la copia del vacío de Evaluación (estudiante o quien edita). */
  canEdit: boolean;
  /** Zona del usuario para la fecha de entrega. */
  timezone: string;
  className?: string;
}

/**
 * Tarjeta de un apartado de la unidad: una fila por ítem con icono por tipo, título, meta (tamaño, host, duración), «Entrega: …» si la tiene
 * y el estado (solo con seguimiento, como en el índice del aula). Tocar la fila abre el aula en ese ítem.
 */
export function BlockCard({ block, items, courseId, progress, deadlines, preview, canEdit, timezone, className }: BlockCardProps) {
  const t = useTranslations('units');
  const tm = useTranslations('material');
  const locale = useLocale();
  const router = useRouter();
  const dueDate = new Intl.DateTimeFormat(locale, { timeZone: timezone, day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
  const empty = block === 'ASSESSMENT' ? t(canEdit ? 'empty.ASSESSMENT.editor' : 'empty.ASSESSMENT.student') : t(`empty.${block}`);

  return (
    <BlockShell block={block} className={className}>
      {items.length === 0 ? <p className="px-2 py-3 text-sm text-fg-muted">{empty}</p> : (
        <ul role="list" className="grid gap-1">
          {items.map((item) => {
            const Icon = KIND_ICONS[item.kind];
            const state = itemState(item.id, progress);
            const meta = itemMeta(item);
            const due = deadlines.find((d) => d.itemId === item.id);
            return (
              <li key={item.id}>
                <button type="button" onClick={() => router.push(learnHref(courseId, { item: item.id, preview }))}
                  className="flex w-full items-center gap-3 rounded-lg px-2 py-2 text-left transition-colors duration-150 hover:bg-fill-subtle focus-visible:focus-ring">
                  <span className="grid size-8 shrink-0 place-items-center rounded-md bg-fill-subtle text-fg-muted"><Icon className="size-icon-sm" {...ICON} /></span>
                  <span className="grid min-w-0 flex-1 gap-0.5">
                    {/* `relative`: el `sr-only` (absoluto) tiene aquí su bloque contenedor y el recorte lo alcanza; si no, con un título
                        largo se coloca tras el texto sin cortar y ensancha la página a 320 px. */}
                    <span className="relative truncate text-sm font-medium text-fg-primary">{item.title}<span className="sr-only">{`. ${tm(`kind${item.kind}`)}`}</span></span>
                    {meta ? <span className="truncate text-xs text-fg-muted">{meta}</span> : null}
                    {due ? <span className="text-xs font-medium text-fg-default">{t('due', { date: dueDate.format(new Date(due.at)) })}</span> : null}
                  </span>
                  {progress?.tracked ? (
                    <span className="inline-flex shrink-0 items-center text-xs text-fg-muted">
                      {state === 'done' ? <Check aria-hidden strokeWidth={2} className="size-4 text-status-success-fg" /> : state === 'inProgress' ? <CircleDot aria-hidden strokeWidth={2} className="size-4 text-fg-link" /> : null}
                      <span className="sr-only">{tm(state === 'done' ? 'stateDone' : state === 'inProgress' ? 'stateInProgress' : 'statePending')}</span>
                    </span>
                  ) : null}
                </button>
              </li>
            );
          })}
        </ul>
      )}
    </BlockShell>
  );
}
