'use client';
import { Plus } from 'lucide-react';
import dynamic from 'next/dynamic';
import { useState } from 'react';
import { useTranslations } from 'next-intl';
import { Button, Link, Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui';
import { COMMUNITY_CATEGORIES } from '@/lib/community/constants';
import { useSpace } from '@/lib/community/hooks';
import type { ForumCategory, SpaceInfo } from '@/lib/community/types';
import { ReadOnlyBanner } from './read-only-banner';
import { TopicDialog, TopicModalLoading } from './topic-dialog';
import { TopicList } from './topic-list';
import { useOpenTopic } from './use-open-topic';

/** El formulario de tema (con su caja de escritura) se descarga al pulsar «Nuevo tema». */
const NewTopic = dynamic(() => import('./new-topic').then((m) => m.NewTopic));
/** El tema abierto (hilo, reacciones y caja de comentario) se descarga al abrir el primero. */
const LazyTopic = dynamic(() => import('./topic-modal').then((m) => m.TopicModalBody), { loading: () => <TopicModalLoading /> });

type Tab = 'ALL' | ForumCategory;
const TABS: readonly Tab[] = ['ALL', ...COMMUNITY_CATEGORIES];

export function Wall({ courseId, initialSpace }: { courseId: string; initialSpace?: SpaceInfo }) {
  const t = useTranslations('community');
  const space = useSpace(courseId, { initialData: initialSpace });
  const [tab, setTab] = useState<Tab>('ALL');
  const [composing, setComposing] = useState(false);
  const topic = useOpenTopic();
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
      {info ? <ReadOnlyBanner courseId={courseId} info={info} /> : null}
      {composing && info && canCompose ? <NewTopic courseId={courseId} space={info} onClose={() => setComposing(false)} /> : null}
      <Tabs value={tab} onValueChange={(v) => setTab(v as Tab)}>
        <TabsList aria-label={t('wall.filterLabel')}>
          {TABS.map((c) => <TabsTrigger key={c} value={c}>{t(c === 'ALL' ? 'categories.all' : `categories.${c}`)}</TabsTrigger>)}
        </TabsList>
        <TabsContent value={tab}><TopicList key={tab} courseId={courseId} category={tab === 'ALL' ? null : tab} onOpen={topic.open} /></TabsContent>
      </Tabs>
      {topic.openId ? <TopicDialog onClose={topic.close}><LazyTopic courseId={courseId} topicId={topic.openId} initialSpace={info} onClose={topic.close} /></TopicDialog> : null}
    </div>
  );
}
