'use client';
import { useTranslations } from 'next-intl';
import { Alert } from '@/components/ui';
import { useActivityByItem } from '@/lib/community/activity';
import { activityRules } from '@/lib/community/activity-rules';
import { useSpace } from '@/lib/community/hooks';
import type { ActivityDto } from '@/lib/community/types';
import { ReadOnlyBanner } from '../../../read-only-banner';
import { TopicView } from '../../../[topicId]/topic-view';
import { activityBase } from '../activity-view';

/**
 * Un tema dentro de la actividad: el mismo `TopicView` del muro sobre el espacio de la actividad. En `RESPOND_FIRST`, mientras el
 * estudiante no haya respondido, el servidor solo le da la consigna y aquí se le avisa; al publicar, la participación y el hilo se refrescan.
 */
export function ActivityTopic({ courseId, itemId, topicId, initialActivity }: { courseId: string; itemId: string; topicId: string; initialActivity?: ActivityDto }) {
  const t = useTranslations('community');
  const activity = useActivityByItem(courseId, itemId, initialActivity).data ?? initialActivity;
  if (!activity) return null;
  return <Body courseId={courseId} topicId={topicId} activity={activity} backLabel={t('activity.back')} />;
}

/** El mismo tema de la actividad dentro de un diálogo (desde la lista de temas de la actividad): sin «volver» y cerrar vuelve a la lista. */
export function ActivityThreadModal({ courseId, topicId, activity, onClose }: { courseId: string; topicId: string; activity: ActivityDto; onClose: () => void }) {
  return <Body courseId={courseId} topicId={topicId} activity={activity} modal onClose={onClose} />;
}

function Body({ courseId, topicId, activity, backLabel, modal = false, onClose }: { courseId: string; topicId: string; activity: ActivityDto; backLabel?: string; modal?: boolean; onClose?: () => void }) {
  const t = useTranslations('community.activity');
  const tRead = useTranslations('community.readOnly');
  const space = useSpace(courseId, { spaceId: activity.spaceId, initialData: activity.space }).data ?? activity.space;
  const { respondFirstLocked } = activityRules(activity, space);
  return (
    <div className="grid gap-7">
      {modal ? null : <ReadOnlyBanner courseId={courseId} info={space} activity />}
      <TopicView modal={modal} onClose={onClose} courseId={courseId} topicId={topicId} initialSpace={activity.space} spaceId={activity.spaceId} basePath={activityBase(courseId, activity.itemId)} backLabel={backLabel} acceptAnswers={activity.acceptAnswers}
        readOnlyReason={tRead('activityBanner')}
        notice={respondFirstLocked ? <Alert tone="info">{t(space.writable ? 'respondFirstNotice' : 'respondFirstClosedNotice')}</Alert> : undefined} />
    </div>
  );
}
