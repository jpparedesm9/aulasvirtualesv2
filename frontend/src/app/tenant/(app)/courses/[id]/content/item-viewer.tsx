'use client';
import { ChevronLeft, ChevronRight } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useRef } from 'react';
import { Button } from '@/components/ui';
import type { FlatItem } from '@/lib/material/outline';
import { ICON, ItemContent } from './item-content';

export interface ItemViewerProps { courseId: string; entry: FlatItem; position: number; total: number; onPrevious?: () => void; onNext?: () => void; onBack: () => void;
  /** Segundo inicial del vídeo (enlace `?t=`), ya validado; solo aplica al <video> nativo. */
  initialTime?: number }

export function ItemViewer({ courseId, entry, position, total, onPrevious, onNext, onBack, initialTime }: ItemViewerProps) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { item, section } = entry;
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => { heading.current?.focus(); }, [item.id]);
  const titleId = `viewer-title-${item.id}`;
  return (
    <article key={item.id} aria-labelledby={titleId} className="grid animate-in gap-6 fade-in-0 slide-in-from-bottom-1 duration-200 ease-out motion-reduce:animate-none">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <Button variant="ghost" size="sm" onClick={onBack} leading={<ChevronLeft {...ICON} />}>{t('backToList')}</Button>
        <span className="text-sm tabular-nums text-fg-muted">{t('viewerPosition', { position, total })}</span>
      </div>
      <header className="grid gap-2">
        <p className="ds-overline">{section.title}</p>
        <h3 id={titleId} ref={heading} tabIndex={-1} className="text-xl font-semibold tracking-tight text-fg-primary focus:outline-none">{item.title}</h3>
      </header>
      <ItemContent courseId={courseId} item={item} initialTime={initialTime} />
      <nav aria-label={t('viewerNav')} className="flex items-center justify-between gap-4 border-t border-border-subtle pt-6">
        <Button variant="secondary" onClick={onPrevious} disabled={!onPrevious} leading={<ChevronLeft {...ICON} />}>{tc('previous')}</Button>
        <Button variant="secondary" onClick={onNext} disabled={!onNext} trailing={<ChevronRight {...ICON} />}>{tc('next')}</Button>
      </nav>
    </article>
  );
}

