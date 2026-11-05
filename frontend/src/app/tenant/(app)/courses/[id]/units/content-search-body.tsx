'use client';
import { Search } from 'lucide-react';
import { useRouter } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useMemo, useState } from 'react';
import { EmptyState, Input } from '@/components/ui';
import { isLockedSection } from '@/lib/material/blocks';
import { learnHref } from '@/lib/material/classroom';
import { filterByTitle, flattenItems } from '@/lib/material/outline';
import { VideoPostersProvider } from '@/lib/material/posters';
import { LazyVideoSearch } from '../content/lazy-video-knowledge-panel';
import { OutlinePanel } from '../content/outline-panel';
import type { ContentSearchProps } from './content-search';

/** Cuerpo desplegado de «Buscar en el contenido»: campo por título, búsqueda en los vídeos (si hay alguno transcrito) e índice filtrado. */
export function ContentSearchBody({ id, courseId, sections, progress, preview }: ContentSearchProps & { id: string }) {
  const t = useTranslations('material');
  const router = useRouter();
  const [query, setQuery] = useState('');
  // Los marcadores de unidades bloqueadas no tienen ítems que buscar.
  const visible = useMemo(() => sections.filter((s) => !isLockedSection(s)), [sections]);
  const filtered = useMemo(() => filterByTitle(visible, query), [visible, query]);
  // La búsqueda en los vídeos solo tiene sentido si algún vídeo visible está transcrito (si no, el servidor responde siempre 503).
  const transcribed = useMemo(() => flattenItems(visible).some((f) => f.item.video?.hasKnowledge === true), [visible]);
  const material = useMemo(() => ({ courseId, canEdit: false, sections: visible }), [courseId, visible]);
  const open = (itemId: string) => router.push(learnHref(courseId, { item: itemId, preview }));
  return (
    <VideoPostersProvider courseId={courseId} material={material}>
      <div id={id} className="grid gap-5">
        <Input type="search" aria-label={t('search')} placeholder={t('search')} value={query} onChange={(e) => setQuery(e.target.value)}
          leadingIcon={<Search aria-hidden strokeWidth={1.75} />} />
        {transcribed ? <LazyVideoSearch courseId={courseId} preview={preview} /> : null}
        {filtered.length === 0
          ? <EmptyState illustration="search" title={t('searchEmpty', { query: query.trim() })} />
          : <OutlinePanel sections={filtered} progress={progress} currentId={null} onSelect={open} forceOpen={query.trim() !== ''} />}
      </div>
    </VideoPostersProvider>
  );
}
