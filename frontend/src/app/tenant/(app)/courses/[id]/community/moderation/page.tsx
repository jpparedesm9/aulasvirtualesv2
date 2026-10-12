import { notFound } from 'next/navigation';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import type { SpaceInfo } from '@/lib/community/types';
import { LazyReports } from './lazy';

export default async function CommunityModerationPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  const { access } = await requireSession(`/courses/${id}/community/moderation`);
  const space = await serverApiOrNull<SpaceInfo>(`/api/tenant/courses/${encodeURIComponent(id)}/forum/space`, access);
  if (!space) notFound();
  // Quien no modera ve el estado «sin permiso» (la vista no pide la cola); el servidor responde 403 igualmente a esa cola.
  return <div className="mx-auto w-full max-w-4xl px-5 py-8"><LazyReports courseId={id} initialSpace={space} /></div>;
}
