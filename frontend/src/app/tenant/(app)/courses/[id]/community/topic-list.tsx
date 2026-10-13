'use client';
import { useTranslations } from 'next-intl';
import { Alert, Button, EmptyState, Skeleton } from '@/components/ui';
import { useTopics } from '@/lib/community/hooks';
import type { ForumCategory } from '@/lib/community/types';
import { TopicCard } from './topic-card';

/** Lista paginada de temas del muro (`spaceId` ausente) o de una actividad. Un fallo con temas ya cargados no los oculta. */
export function TopicList({ courseId, category, spaceId, basePath, emptyBody, onOpen }: { courseId: string; category: ForumCategory | null; spaceId?: string; basePath?: string; emptyBody?: string; /** Abre el tema en un diálogo en vez de navegar. */ onOpen?: (topicId: string) => void }) {
  const t = useTranslations('community');
  const topics = useTopics(courseId, category, spaceId);
  const items = topics.data?.pages.flatMap((p) => p.items) ?? [];
  const retry = <Button size="sm" variant="secondary" onClick={() => void topics.refetch()}>{t('wall.retry')}</Button>;
  if (topics.isPending) return <div className="grid gap-4" role="status" aria-label={t('wall.loading')}><Skeleton className="h-24" /><Skeleton className="h-24" /><Skeleton className="h-24" /></div>;
  if (topics.isError && items.length === 0) return <Alert tone="danger" action={retry}>{t('errors.load')}</Alert>;
  if (items.length === 0) return <EmptyState title={t('wall.empty')} description={emptyBody ?? t('wall.emptyBody')} />;
  return (
    <div className="grid gap-5">
      {topics.isError ? <Alert tone="danger" action={retry}>{t('topic.refreshError')}</Alert> : null}
      <ul className="grid gap-4">{items.map((topic) => <TopicCard key={topic.id} courseId={courseId} topic={topic} basePath={basePath} hideCategory={!!spaceId} onOpen={onOpen} />)}</ul>
      {topics.hasNextPage ? <div className="flex justify-center"><Button variant="secondary" loading={topics.isFetchingNextPage} onClick={() => void topics.fetchNextPage()}>{t('wall.loadMore')}</Button></div> : null}
    </div>
  );
}
