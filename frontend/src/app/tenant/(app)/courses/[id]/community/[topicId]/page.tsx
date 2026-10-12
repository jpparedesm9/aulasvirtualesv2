import { notFound } from 'next/navigation';
import type { SpaceInfo } from '@/lib/community/types';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import { LazyTopic } from './lazy';

export default async function TopicPage({ params }: { params: Promise<{ id: string; topicId: string }> }) {
  const { id, topicId } = await params;
  const { access } = await requireSession(`/courses/${id}/community/${topicId}`);
  // El espacio trae el estado (solo lectura) y los permisos; 404 si no puede ver la comunidad de este curso.
  const space = await serverApiOrNull<SpaceInfo>(`/api/tenant/courses/${encodeURIComponent(id)}/forum/space`, access);
  if (!space) notFound();
  return <div className="mx-auto w-full max-w-4xl px-5 py-8"><LazyTopic courseId={id} topicId={topicId} initialSpace={space} /></div>;
}
