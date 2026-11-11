'use client';
import { Plus } from 'lucide-react';
import dynamic from 'next/dynamic';
import { useState } from 'react';
import { useTranslations } from 'next-intl';
import { Alert, Button, Skeleton } from '@/components/ui';
import { useActivityByItem } from '@/lib/community/activity';
import { activityRules } from '@/lib/community/activity-rules';
import { useSpace } from '@/lib/community/hooks';
import type { ActivityDto } from '@/lib/community/types';
import { ReadOnlyBanner } from '../../read-only-banner';
import { TopicDialog, TopicModalLoading } from '../../topic-dialog';
import { TopicList } from '../../topic-list';
import { useOpenTopic } from '../../use-open-topic';
import { ActivityHeader } from './activity-header';

/** El formulario de tema (con su caja de escritura) se descarga al pulsar «Nuevo tema». */
const NewTopic = dynamic(() => import('../../new-topic').then((m) => m.NewTopic));
/** El tema abierto sobre la lista se descarga al abrir el primero. */
const LazyThread = dynamic(() => import('./[topicId]/activity-topic').then((m) => m.ActivityThreadModal), { loading: () => <TopicModalLoading /> });

/** Los enlaces de la actividad no salen de su ruta. */
export const activityBase = (courseId: string, itemId: string) => `/courses/${encodeURIComponent(courseId)}/community/activities/${encodeURIComponent(itemId)}`;

function Body({ courseId, activity, canEdit, viewAsEditor }: { courseId: string; activity: ActivityDto; canEdit: boolean; viewAsEditor: boolean }) {
  const t = useTranslations('community');
  // El espacio se refresca aparte (cambiar fechas o política altera `writable`): manda sobre el que viene dentro de la actividad.
  const space = useSpace(courseId, { spaceId: activity.spaceId, initialData: activity.space }).data ?? activity.space;
  const [composing, setComposing] = useState(false);
  const topic = useOpenTopic();
  const { canCompose } = activityRules(activity, space);
  // Derivado, sin tocar el estado al renderizar: al crear el tema la actividad se refresca (`myTopics`) y, si ya no puede
  // componer, el formulario deja de mostrarse.
  const showComposer = composing && canCompose;

  return (
    <div className="grid gap-7">
      <ActivityHeader activity={activity} space={space} canEdit={canEdit} viewAsEditor={viewAsEditor} />
      <ReadOnlyBanner courseId={courseId} info={space} activity />
      <div className="flex flex-wrap items-center justify-between gap-4">
        <h2 className="text-lg font-semibold text-fg-primary">{t('activity.topicsHeading')}</h2>
        {canCompose && !showComposer ? <Button leading={<Plus className="size-icon" aria-hidden strokeWidth={1.75} />} onClick={() => setComposing(true)}>{t('wall.newTopic')}</Button> : null}
      </div>
      {showComposer ? <NewTopic courseId={courseId} space={space} spaceId={activity.spaceId} onClose={() => setComposing(false)} onCreated={(id) => { setComposing(false); topic.open(id); }} /> : null}
      <TopicList courseId={courseId} category={null} spaceId={activity.spaceId} basePath={activityBase(courseId, activity.itemId)} emptyBody={t('activity.emptyBody')} onOpen={topic.open} />
      {topic.openId ? <TopicDialog onClose={topic.close}><LazyThread courseId={courseId} topicId={topic.openId} activity={activity} onClose={topic.close} /></TopicDialog> : null}
    </div>
  );
}

/** Página de una actividad: encabezado (consigna, estado, política, lo que falta) y la lista de temas del espacio. */
export function ActivityView({ courseId, itemId, initialActivity, canEdit = false, viewAsEditor = canEdit }: {
  courseId: string; itemId: string; initialActivity?: ActivityDto;
  /** Edita el curso (`course:update`, rebajado en un curso de solo lectura): lo resuelve la página en el servidor. */ canEdit?: boolean;
  /** Ve el curso como editor (`CourseAccess.canViewAsEditor`: también con el periodo cerrado); decide solo lecturas. */ viewAsEditor?: boolean;
}) {
  const t = useTranslations('community');
  const activity = useActivityByItem(courseId, itemId, initialActivity);
  // `isError` puede convivir con datos (un refresco fallido): solo sin datos se sustituye la página por el error.
  if (!activity.data) {
    if (!activity.isError) return <div className="grid gap-5" role="status" aria-label={t('topic.loading')}><Skeleton className="h-10 w-64" /><Skeleton className="h-32" /><Skeleton className="h-24" /></div>;
    return <Alert tone="danger" action={<Button size="sm" variant="secondary" onClick={() => void activity.refetch()}>{t('wall.retry')}</Button>}>{t('errors.load')}</Alert>;
  }
  return <Body courseId={courseId} activity={activity.data} canEdit={canEdit} viewAsEditor={viewAsEditor} />;
}
