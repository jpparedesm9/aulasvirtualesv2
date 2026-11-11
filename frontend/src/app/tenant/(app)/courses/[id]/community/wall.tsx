'use client';
import dynamic from 'next/dynamic';
import { useState } from 'react';
import { useTranslations } from 'next-intl';
import { Avatar, Link } from '@/components/ui';
import { useMe } from '@/lib/api/hooks';
import { COMMUNITY_CATEGORIES } from '@/lib/community/constants';
import { useSpace } from '@/lib/community/hooks';
import type { ForumCategory, SpaceInfo } from '@/lib/community/types';
import { cn } from '@/lib/utils/cn';
import { COMPOSER_SHELL } from './composer-shell';
import { ReadOnlyBanner } from './read-only-banner';
import { TopicDialog, TopicModalLoading } from './topic-dialog';
import { TopicList } from './topic-list';
import { useOpenTopic } from './use-open-topic';

/** El formulario de tema (con su caja de escritura) se descarga al pulsar la píldora «Escribe algo…». */
const NewTopic = dynamic(() => import('./new-topic').then((m) => m.NewTopic));
/** El tema abierto (hilo, reacciones y caja de comentario) se descarga al abrir el primero. */
const LazyTopic = dynamic(() => import('./topic-modal').then((m) => m.TopicModalBody), { loading: () => <TopicModalLoading /> });

type Filter = 'ALL' | ForumCategory;
const FILTERS: readonly Filter[] = ['ALL', ...COMMUNITY_CATEGORIES];

/**
 * Píldora «Escribe algo…» con el avatar de quien escribe (como en Skool): un botón con la misma piel que la caja de escritura
 * ({@link COMPOSER_SHELL}) que abre el formulario de tema. Es un botón y no una caja real: pasar por él con el teclado no abre nada;
 * Enter, espacio o un clic sí.
 */
function WriteSomething({ onOpen }: { onOpen: () => void }) {
  const t = useTranslations('community.wall');
  const me = useMe().data;
  return (
    <div className="flex items-center gap-4">
      {me?.displayName ? <Avatar name={me.displayName} size="md" /> : null}
      <button type="button" onClick={onOpen}
        className={cn(COMPOSER_SHELL, 'h-control min-w-0 flex-1 border-border-default text-start text-sm text-fg-muted hover:border-border-strong focus-visible:focus-ring')}>
        {t('writeSomething')}
      </button>
    </div>
  );
}

/** Chips de categoría desplazables en horizontal; «Todos» es la ausencia de categoría. */
function CategoryChips({ value, onChange }: { value: Filter; onChange: (next: Filter) => void }) {
  const t = useTranslations('community');
  return (
    <div role="group" aria-label={t('wall.filterLabel')} className="-mx-1 flex gap-2 overflow-x-auto px-1 py-1 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden">
      {FILTERS.map((c) => (
        <button key={c} type="button" aria-pressed={value === c} onClick={() => onChange(c)}
          className={cn('inline-flex min-h-control-sm shrink-0 items-center whitespace-nowrap rounded-full border px-5 text-sm font-medium transition-colors duration-150 focus-visible:focus-ring focus-visible:-outline-offset-2',
            value === c ? 'border-fill-strong bg-fill-strong text-fg-on-strong' : 'border-border-default bg-bg-surface text-fg-muted hover:bg-fill-subtle hover:text-fg-primary')}>
          {t(c === 'ALL' ? 'categories.all' : `categories.${c}`)}
        </button>
      ))}
    </div>
  );
}

/** Sección «Comunidad» de la ficha del curso (h2 oculto: el h1 es el del curso). */
export function Wall({ courseId, initialSpace }: { courseId: string; initialSpace?: SpaceInfo }) {
  const t = useTranslations('community');
  const space = useSpace(courseId, { initialData: initialSpace });
  const [filter, setFilter] = useState<Filter>('ALL');
  const [composing, setComposing] = useState(false);
  const topic = useOpenTopic();
  const info = space.data;
  const canCompose = !!info && info.canPost && info.writable;

  return (
    <div className="grid gap-6">
      <header className="flex flex-wrap items-center justify-end gap-4">
        <h2 className="sr-only">{t('title')}</h2>
        <div className="flex flex-wrap items-center gap-4">
          <Link variant="button" buttonVariant="secondary" href={`/courses/${encodeURIComponent(courseId)}/community/search`}>{t('wall.searchLink')}</Link>
          {info?.canModerate ? <Link variant="button" buttonVariant="secondary" href={`/courses/${encodeURIComponent(courseId)}/community/moderation`}>{t('wall.moderationLink')}</Link> : null}
        </div>
      </header>
      {/* Con el periodo cerrado la ficha del curso ya pinta su aviso sobre las pestañas: aquí no se repite. */}
      {info && !info.courseReadOnly ? <ReadOnlyBanner courseId={courseId} info={info} /> : null}
      {canCompose ? <WriteSomething onOpen={() => setComposing(true)} /> : null}
      {composing && info && canCompose ? <NewTopic courseId={courseId} space={info} onClose={() => setComposing(false)} onCreated={(id) => { setComposing(false); topic.open(id); }} /> : null}
      <CategoryChips value={filter} onChange={setFilter} />
      <TopicList key={filter} courseId={courseId} category={filter === 'ALL' ? null : filter} onOpen={topic.open} />
      {topic.openId ? <TopicDialog onClose={topic.close}><LazyTopic courseId={courseId} topicId={topic.openId} initialSpace={info} onClose={topic.close} /></TopicDialog> : null}
    </div>
  );
}
