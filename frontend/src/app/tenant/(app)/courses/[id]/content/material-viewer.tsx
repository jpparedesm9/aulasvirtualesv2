'use client';
import { Search } from 'lucide-react';
import { useSearchParams } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useEffect, useMemo, useRef, useState } from 'react';
import { Alert, Button, CollapsibleSection, EmptyState, Input, Skeleton } from '@/components/ui';
import { useCourseMaterial } from '@/lib/material/hooks';
import { parseSecond } from '@/lib/video-comments/time';
import { filterByTitle, flattenItems } from '@/lib/material/outline';
import { ItemViewer } from './item-viewer';
import { itemMeta, KindIcon } from './item-meta';

/** Visor del estudiante (spec §6): solo lo publicado, secciones plegables, buscador por título y anterior/siguiente. */
export function MaterialViewer({ courseId }: { courseId: string }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { data, isPending, refetch } = useCourseMaterial(courseId, 'student');
  const [query, setQuery] = useState('');
  const [currentId, setCurrentId] = useState<string | null>(null);
  const lastOpened = useRef<string | null>(null);
  // Enlace al minuto (`?item=&t=`, p. ej. desde una notificación): abre el ítem mientras no se navegue; cualquier navegación lo descarta (volver a la lista no lo reabre).
  const params = useSearchParams();
  const linkedItem = params.get('item');
  const [dismissedLink, setDismissedLink] = useState<string | null>(null);
  const sections = useMemo(() => (data ? filterByTitle(data.sections, query) : []), [data, query]);
  const flat = useMemo(() => (data ? flattenItems(data.sections) : []), [data]);
  // Un `item` desconocido (o no visible) se ignora sin avisar; un `t` no válido, también (el vídeo empieza en 0).
  const linkActive = linkedItem !== null && dismissedLink !== linkedItem && flat.some((f) => f.item.id === linkedItem);
  const shownId = linkActive ? linkedItem : currentId;
  const startAt = linkActive ? (parseSecond(params.get('t')) ?? undefined) : undefined;
  const navigate = (id: string | null) => { if (linkedItem) setDismissedLink(linkedItem); lastOpened.current = id ?? shownId; setCurrentId(id); };

  useEffect(() => {
    if (shownId === null && lastOpened.current) document.getElementById(`material-item-${lastOpened.current}`)?.focus();
  }, [shownId]);

  if (isPending) return <div className="grid gap-5" aria-busy="true"><Skeleton className="h-control" /><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;
  if (!data) {
    return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>;
  }
  if (data.sections.length === 0) return <EmptyState title={t('emptyStudentTitle')} description={t('emptyStudent')} />;

  const index = flat.findIndex((f) => f.item.id === shownId);
  if (index >= 0) {
    const go = (i: number) => navigate(flat[i]!.item.id);
    return (
      <ItemViewer courseId={courseId} entry={flat[index]!} position={index + 1} total={flat.length} onBack={() => navigate(null)} initialTime={startAt}
        onPrevious={index > 0 ? () => go(index - 1) : undefined} onNext={index < flat.length - 1 ? () => go(index + 1) : undefined} />
    );
  }

  const open = (id: string) => navigate(id);
  return (
    <div className="grid gap-6">
      <Input type="search" aria-label={t('search')} placeholder={t('search')} value={query} onChange={(e) => setQuery(e.target.value)}
        leadingIcon={<Search aria-hidden strokeWidth={1.75} />} />
      {sections.length === 0 ? <EmptyState illustration="search" title={t('searchEmpty', { query: query.trim() })} /> : sections.map((s) => (
        <CollapsibleSection key={s.id} title={s.title} meta={t('itemCount', { count: s.items.length })} open={query.trim() ? true : undefined}>
          {s.summary ? <p className="mb-5 whitespace-pre-line text-sm text-fg-muted">{s.summary}</p> : null}
          <ul className="grid gap-2">
            {s.items.map((item) => (
              <li key={item.id}>
                <button type="button" id={`material-item-${item.id}`} onClick={() => open(item.id)}
                  className="flex w-full items-center gap-4 rounded-lg px-3 py-3 text-left transition-colors duration-150 hover:bg-fill-subtle focus-visible:focus-ring">
                  <KindIcon kind={item.kind} />
                  <span className="min-w-0 flex-1 truncate text-sm font-medium text-fg-primary">{item.title}</span>
                  <span className="shrink-0 text-xs text-fg-muted">{itemMeta(item)}</span>
                </button>
              </li>
            ))}
          </ul>
        </CollapsibleSection>
      ))}
    </div>
  );
}
