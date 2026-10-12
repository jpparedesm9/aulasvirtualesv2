'use client';
import { Plus } from 'lucide-react';
import dynamic from 'next/dynamic';
import { useState } from 'react';
import { useTranslations } from 'next-intl';
import { Alert, Button, EmptyState, Link, Skeleton, Tabs, TabsContent, TabsList, TabsTrigger, useToast } from '@/components/ui';
import { COMMUNITY_CATEGORIES } from '@/lib/community/constants';
import { communityErrorMessage } from '@/lib/community/errors';
import { useReopen, useSpace, useTopics } from '@/lib/community/hooks';
import type { ForumCategory, SpaceInfo } from '@/lib/community/types';
import { TopicCard } from './topic-card';

/** El formulario de tema (con el editor) se descarga al pulsar «Nuevo tema». */
const NewTopic = dynamic(() => import('./new-topic').then((m) => m.NewTopic), { loading: () => <Skeleton className="h-64" /> });

type Tab = 'ALL' | ForumCategory;
const TABS: readonly Tab[] = ['ALL', ...COMMUNITY_CATEGORIES];

function TopicList({ courseId, category }: { courseId: string; category: ForumCategory | null }) {
  const t = useTranslations('community');
  const topics = useTopics(courseId, category);
  const items = topics.data?.pages.flatMap((p) => p.items) ?? [];
  if (topics.isPending) return <div className="grid gap-4" role="status" aria-label={t('wall.loading')}><Skeleton className="h-24" /><Skeleton className="h-24" /><Skeleton className="h-24" /></div>;
  if (topics.isError) return <Alert tone="danger" action={<Button size="sm" variant="secondary" onClick={() => void topics.refetch()}>{t('wall.retry')}</Button>}>{t('errors.load')}</Alert>;
  if (items.length === 0) return <EmptyState title={t('wall.empty')} description={t('wall.emptyBody')} />;
  return (
    <div className="grid gap-5">
      <ul className="grid gap-4">{items.map((topic) => <TopicCard key={topic.id} courseId={courseId} topic={topic} />)}</ul>
      {topics.hasNextPage ? <div className="flex justify-center"><Button variant="secondary" loading={topics.isFetchingNextPage} onClick={() => void topics.fetchNextPage()}>{t('wall.loadMore')}</Button></div> : null}
    </div>
  );
}

export function Wall({ courseId, initialSpace }: { courseId: string; initialSpace?: SpaceInfo }) {
  const t = useTranslations('community');
  const tErr = useTranslations('community.errors');
  const { toast } = useToast();
  const space = useSpace(courseId, initialSpace);
  const reopen = useReopen(courseId);
  const [tab, setTab] = useState<Tab>('ALL');
  const [composing, setComposing] = useState(false);
  const info = space.data;
  const canCompose = !!info && info.canPost && info.writable;

  return (
    <div className="grid gap-7">
      <header className="flex flex-wrap items-start justify-between gap-5">
        <div className="grid gap-2">
          <h1 className="text-2xl font-semibold tracking-tight text-fg-primary">{t('title')}</h1>
          <p className="text-sm text-fg-muted">{t('description')}</p>
        </div>
        <div className="flex flex-wrap items-center gap-4">
          <Link variant="button" buttonVariant="secondary" href={`/courses/${encodeURIComponent(courseId)}/community/search`}>{t('wall.searchLink')}</Link>
          {info?.canModerate ? <Link variant="button" buttonVariant="secondary" href={`/courses/${encodeURIComponent(courseId)}/community/moderation`}>{t('wall.moderationLink')}</Link> : null}
          {canCompose && !composing ? <Button leading={<Plus className="size-icon" aria-hidden strokeWidth={1.75} />} onClick={() => setComposing(true)}>{t('wall.newTopic')}</Button> : null}
        </div>
      </header>
      {info && !info.writable ? (
        <Alert tone="info" action={info.canReopen
          ? <Button size="sm" variant="secondary" loading={reopen.isPending}
              onClick={() => reopen.mutate(true, { onSuccess: () => toast({ title: t('readOnly.reopened'), tone: 'success' }), onError: (e) => toast({ title: communityErrorMessage(e, tErr), tone: 'danger' }) })}>{t('readOnly.reopen')}</Button>
          : undefined}>
          {info.canReopen ? t('readOnly.bannerStaff') : t('readOnly.banner')}
        </Alert>
      ) : null}
      {composing && info && canCompose ? <NewTopic courseId={courseId} space={info} onClose={() => setComposing(false)} /> : null}
      <Tabs value={tab} onValueChange={(v) => setTab(v as Tab)}>
        <TabsList aria-label={t('wall.filterLabel')}>
          {TABS.map((c) => <TabsTrigger key={c} value={c}>{t(c === 'ALL' ? 'categories.all' : `categories.${c}`)}</TabsTrigger>)}
        </TabsList>
        <TabsContent value={tab}><TopicList key={tab} courseId={courseId} category={tab === 'ALL' ? null : tab} /></TabsContent>
      </Tabs>
    </div>
  );
}
