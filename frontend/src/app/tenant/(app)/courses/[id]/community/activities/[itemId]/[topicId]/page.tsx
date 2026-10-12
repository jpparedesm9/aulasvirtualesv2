import { notFound } from 'next/navigation';
import type { ActivityDto } from '@/lib/community/types';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import { LazyActivityTopic } from './lazy';

export default async function ActivityTopicPage({ params }: { params: Promise<{ id: string; itemId: string; topicId: string }> }) {
  const { id, itemId, topicId } = await params;
  const { access } = await requireSession(`/courses/${id}/community/activities/${itemId}/${topicId}`);
  // La actividad da el espacio del tema y sus permisos; 404 si no existe o el estudiante no la ve.
  const activity = await serverApiOrNull<ActivityDto>(`/api/tenant/courses/${encodeURIComponent(id)}/forum/activities/by-item/${encodeURIComponent(itemId)}`, access);
  if (!activity) notFound();
  return <div className="mx-auto w-full max-w-4xl px-5 py-8"><LazyActivityTopic courseId={id} itemId={itemId} topicId={topicId} initialActivity={activity} /></div>;
}
