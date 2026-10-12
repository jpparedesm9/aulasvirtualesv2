'use client';
import { useTranslations } from 'next-intl';
import { SortableList } from '@/components/ui';
import type { MaterialSectionDto } from '@/lib/api/types';
import type { MaterialActions } from '@/lib/material/hooks';
import { ItemRow } from './item-row';
import { useSortLabels } from './sort-labels';

export interface SectionItemsProps {
  courseId: string;
  section: MaterialSectionDto;
  sections: MaterialSectionDto[];
  actions: MaterialActions;
  onError: (e: unknown) => void;
  readOnly?: boolean;
}

/** Ítems de una sección: lista reordenable; se pueden arrastrar a otra sección (grupo `items`). */
export function SectionItems({ courseId, section, sections, actions, onError, readOnly }: SectionItemsProps) {
  const t = useTranslations('material');
  const labels = useSortLabels();
  // El identificador del arrastre puede venir de otra pestaña o de una página ajena: solo se aceptan ítems y secciones de este curso.
  const onMove = (id: string, toList: string, to: number) => {
    if (!sections.some((s) => s.id === toList) || !sections.some((s) => s.items.some((i) => i.id === id))) return;
    actions.moveItem(id, toList, to).catch(onError);
  };
  return (
    <SortableList listId={section.id} group="items" items={section.items} getTitle={(i) => i.title} labels={labels} disabled={readOnly}
      ariaLabel={t('itemsLabel', { section: section.title })} onMove={onMove}
      empty={readOnly
        ? <p className="text-sm text-fg-muted">{t('itemCount', { count: 0 })}</p>
        : <p className="rounded-lg border border-dashed border-border-default px-5 py-5 text-sm text-fg-muted">{t('sectionEmpty')}</p>}
      renderItem={(item, handle, moveButtons) => <ItemRow courseId={courseId} item={item} sections={sections} handle={handle} moveButtons={moveButtons} actions={actions} onError={onError} readOnly={readOnly} />} />
  );
}
