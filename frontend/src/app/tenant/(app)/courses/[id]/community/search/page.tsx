import { notFound } from 'next/navigation';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import type { SpaceInfo } from '@/lib/community/types';
import { LazySearch } from './lazy';

export default async function CommunitySearchPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  const { access } = await requireSession(`/courses/${id}/community/search`);
  // 404 si no puede ver la comunidad de este curso (el servidor vuelve a comprobarlo en cada consulta).
  const space = await serverApiOrNull<SpaceInfo>(`/api/tenant/courses/${encodeURIComponent(id)}/forum/space`, access);
  if (!space) notFound();
  return <div className="mx-auto w-full max-w-4xl px-5 py-8"><LazySearch courseId={id} /></div>;
}
