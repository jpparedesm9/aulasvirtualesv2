'use client';
import { useTranslations } from 'next-intl';
import { useMemo } from 'react';
import type { SortableLabels } from '@/components/ui';

/** Etiquetas i18n de `SortableList` (asa, botones Subir/Bajar y anuncios de arrastre). */
export function useSortLabels(): SortableLabels {
  const t = useTranslations('material');
  return useMemo(() => ({
    handle: (title: string) => t('dragHandle', { title }),
    moveUp: (title: string) => t('moveUp', { title }),
    moveDown: (title: string) => t('moveDown', { title }),
    grabbed: (title: string, position: number, total: number) => t('dndGrabbed', { title, position, total }),
    moved: (title: string, position: number, total: number) => t('dndMoved', { title, position, total }),
    dropped: (title: string, position: number, total: number) => t('dndDropped', { title, position, total }),
    cancelled: (title: string) => t('dndCancelled', { title }),
    instructions: t('dndInstructions'),
  }), [t]);
}
