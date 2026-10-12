import { notFound } from 'next/navigation';
import type { ActivityDto } from '@/lib/community/types';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import { LazyActivity } from './lazy';

export default async function ActivityPage({ params }: { params: Promise<{ id: string; itemId: string }> }) {
  const { id, itemId } = await params;
  const { access } = await requireSession(`/courses/${id}/community/activities/${itemId}`);
  // El servidor resuelve el ítem a su actividad (con espacio, estado y permisos); 404 si no existe o un estudiante no lo ve (sin publicar).
  const activity = await serverApiOrNull<ActivityDto>(`/api/tenant/courses/${encodeURIComponent(id)}/forum/activities/by-item/${encodeURIComponent(itemId)}`, access);
  if (!activity) notFound();
  return <div className="mx-auto w-full max-w-4xl px-5 py-8"><LazyActivity courseId={id} itemId={itemId} initialActivity={activity} /></div>;
}
