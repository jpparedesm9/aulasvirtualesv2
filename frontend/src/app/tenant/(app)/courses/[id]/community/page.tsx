import { redirect } from 'next/navigation';
import { communityHref } from '@/lib/community/constants';
import { firstParam } from '@/lib/material/classroom';

/**
 * El muro vive ahora en la pestaña Comunidad de la ficha del curso. Esta dirección se conserva para los enlaces antiguos (avisos, marcadores)
 * y manda allí sin pedir sesión (la ficha ya la exige), conservando el tema abierto (`?tema=`).
 */
export default async function CommunityPage({ params, searchParams }: { params: Promise<{ id: string }>; searchParams: Promise<Record<string, string | string[] | undefined>> }) {
  const { id } = await params;
  const sp = await searchParams;
  redirect(communityHref(id, firstParam(sp.tema)));
}
