'use client';
import { Plus } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { Button, SortableList } from '@/components/ui';
import type { ItemBlock, MaterialSectionDto } from '@/lib/api/types';
import type { EventView } from '@/lib/calendar/types';
import { BLOCK_META, BLOCKS, groupByBlock, toSectionPosition } from '@/lib/material/blocks';
import type { MaterialActions } from '@/lib/material/hooks';
import { OwnerActions } from '../calendar/event-actions';
import { EventPlace } from '../calendar/event-card';
import { formatTime } from '../calendar/format';
import { LazyEventDialog } from '../calendar/lazy';
import { AddMenu } from './add-menu';
import { ItemRow } from './item-row';
import { useSortLabels } from './sort-labels';

export interface BlockListProps {
  courseId: string;
  section: MaterialSectionDto;
  sections: MaterialSectionDto[];
  actions: MaterialActions;
  onError: (e: unknown) => void;
  readOnly?: boolean;
  /** Zona del usuario: fecha y hora de las clases síncronas. */
  timezone: string;
  /** Eventos del calendario del curso; aquí se quedan los de esta unidad. */
  events: readonly EventView[];
  meetingsEnabled: boolean;
}

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
const isBlock = (v: string | undefined): v is ItemBlock => BLOCKS.includes(v as ItemBlock);

/**
 * Ítems de una unidad agrupados en sus cinco apartados (spec §6.1): cada uno con su «Agregar» y su lista reordenable. Las listas
 * comparten el grupo `items`, así que un ítem se arrastra a otro apartado o a otra unidad; «Subir/Bajar» lo mueve dentro del apartado.
 * En «Clases síncronas» van también las clases de la unidad (con Editar/Borrar del calendario) y «Nueva clase».
 */
export function BlockList({ courseId, section, sections, actions, onError, readOnly, timezone, events, meetingsEnabled }: BlockListProps) {
  const t = useTranslations('material');
  const groups = groupByBlock(section.items);
  const classes = events.filter((e) => e.section?.id === section.id).sort((a, b) => Date.parse(a.startsAt) - Date.parse(b.startsAt));
  // La lista de destino es `{sección}:{apartado}`; el identificador puede venir de otra pestaña o de una página ajena:
  // solo se aceptan ítems, secciones y apartados de este curso.
  const onMove = (id: string, toList: string, to: number) => {
    const [sectionId, block] = toList.split(':');
    const target = sections.find((s) => s.id === sectionId);
    if (!target || !isBlock(block) || !sections.some((s) => s.items.some((i) => i.id === id))) return;
    actions.moveItem(id, target.id, toSectionPosition(target, id, block, to), block).catch(onError);
  };
  const shown = BLOCKS.filter((b) => !readOnly || groups[b].length > 0 || (b === 'LIVE' && classes.length > 0));
  if (shown.length === 0) return <p className="px-2 py-1 text-sm text-fg-muted">{t('itemCount', { count: 0 })}</p>;
  return (
    <div className="grid gap-5">
      {shown.map((block) => (
        <Block key={block} block={block} courseId={courseId} section={section} sections={sections} actions={actions} onError={onError} readOnly={readOnly}
          items={groups[block]} classes={block === 'LIVE' ? classes : []} timezone={timezone} meetingsEnabled={meetingsEnabled} onMove={onMove} />
      ))}
    </div>
  );
}

interface BlockProps extends Omit<BlockListProps, 'events'> {
  block: ItemBlock;
  items: MaterialSectionDto['items'];
  classes: readonly EventView[];
  onMove: (id: string, toList: string, to: number) => void;
}

function Block({ block, courseId, section, sections, actions, onError, readOnly, items, classes, timezone, meetingsEnabled, onMove }: BlockProps) {
  const tu = useTranslations('units');
  const labels = useSortLabels();
  const headingId = useId();
  const [creating, setCreating] = useState(false);
  const { icon: Icon, labelKey } = BLOCK_META[block];
  const label = tu(labelKey);
  const empty = block === 'ASSESSMENT' ? tu('empty.ASSESSMENT.editor') : block === 'LIVE' ? tu('noClasses') : tu(`empty.${block}`);
  return (
    // `data-block`: al borrar el último ítem del apartado, `ItemRow` devuelve el foco a su «Agregar».
    <div role="group" aria-labelledby={headingId} data-block={block} className="grid gap-1">
      <div className="flex flex-wrap items-center gap-3 px-2">
        <h4 id={headingId} className="flex min-w-0 flex-1 items-center gap-2 text-sm font-semibold text-fg-default">
          <Icon className="size-icon-sm shrink-0 text-fg-muted" {...ICON} />{label}
        </h4>
        {readOnly ? null : (
          <>
            {block === 'LIVE' ? (
              <Button variant="ghost" size="sm" aria-label={tu('newClassIn', { section: section.title })} leading={<Plus {...ICON} />} onClick={() => setCreating(true)}>{tu('newClass')}</Button>
            ) : null}
            <AddMenu courseId={courseId} section={section} block={block} actions={actions} label={tu('addToBlock', { block: label, section: section.title })} />
          </>
        )}
      </div>
      {classes.length > 0 ? <LiveClasses classes={classes} timezone={timezone} meetingsEnabled={meetingsEnabled} readOnly={readOnly} /> : null}
      <SortableList listId={`${section.id}:${block}`} group="items" items={items} getTitle={(i) => i.title} labels={labels} disabled={readOnly}
        ariaLabel={tu('blockItems', { block: label, section: section.title })} onMove={onMove} className="min-h-4"
        // Una sola línea gris (no un recuadro): una unidad vacía no ocupa una pantalla. En «Clases síncronas» con clases ya no está vacío.
        empty={classes.length > 0 ? undefined : <p className="px-2 py-1 text-sm text-fg-muted">{empty}</p>}
        renderItem={(item, handle, moveButtons) => (
          <ItemRow courseId={courseId} item={item} section={section} sections={sections} handle={handle} moveButtons={moveButtons} actions={actions} onError={onError} readOnly={readOnly} />
        )} />
      {creating ? (
        <LazyEventDialog courseId={courseId} defaultTimezone={timezone} meetingsEnabled={meetingsEnabled} initialSection={section.id}
          onClose={() => setCreating(false)} onSaved={() => setCreating(false)} />
      ) : null}
    </div>
  );
}

/** Clases de la unidad en filas compactas: título, fecha y hora en la zona del usuario, lugar y, para quien puede, Editar/Borrar. */
function LiveClasses({ classes, timezone, meetingsEnabled, readOnly }: { classes: readonly EventView[]; timezone: string; meetingsEnabled: boolean; readOnly?: boolean }) {
  const locale = useLocale();
  const day = new Intl.DateTimeFormat(locale, { timeZone: timezone, weekday: 'short', day: 'numeric', month: 'short' });
  const time = (iso: string) => formatTime(iso, locale, timezone);
  return (
    <ul role="list" className="grid gap-1">
      {classes.map((e) => (
        <li key={e.id} className="flex flex-wrap items-center gap-x-4 gap-y-1 rounded-lg px-2 py-2">
          <span className="grid min-w-0 flex-1 gap-1">
            <span className="truncate text-sm font-medium text-fg-default">{e.title}</span>
            <span className="flex min-w-0 flex-wrap items-center gap-x-3 gap-y-1">
              <span className="text-xs tabular-nums text-fg-muted">{`${day.format(new Date(e.startsAt))} · ${time(e.startsAt)}–${time(e.endsAt)}`}</span>
              <EventPlace event={e} />
            </span>
          </span>
          {readOnly ? null : <span className="flex items-center gap-1"><OwnerActions event={e} timezone={timezone} meetingsEnabled={meetingsEnabled} /></span>}
        </li>
      ))}
    </ul>
  );
}
