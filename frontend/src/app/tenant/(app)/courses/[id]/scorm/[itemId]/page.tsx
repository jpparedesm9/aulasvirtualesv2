import { notFound } from 'next/navigation';
import type { CourseDto, CourseMaterialDto } from '@/lib/api/types';
import { loadWithPrimary, requireSession, serverApiOrNull } from '@/lib/auth/server';
import { firstParam } from '@/lib/material/classroom';
import { LazyPlayerView } from './lazy';

type Query = Record<string, string | string[] | undefined>;

/**
 * El reproductor SCORM (spec frente E entrega 3 §6): ruta propia, a pantalla completa (el shell no la envuelve, como el aula) y cargada
 * aparte. Quién puede jugar (estudiante matriculado; el personal en vista previa) lo decide el lanzamiento; aquí basta con que el curso se
 * pueda leer y el ítem sea una actividad SCORM. `?newAttempt=1` pide un intento nuevo; `?preview=1` solo se conserva para el inicio de sesión.
 */
export default async function ScormPlayerPage({ params, searchParams }: { params: Promise<{ id: string; itemId: string }>; searchParams: Promise<Query> }) {
  const { id, itemId } = await params;
  const sp = await searchParams;
  const newAttempt = firstParam(sp.newAttempt) === '1';
  const preview = firstParam(sp.preview) === '1';
  const qs = [newAttempt ? 'newAttempt=1' : null, preview ? 'preview=1' : null].filter(Boolean).join('&');
  const enc = encodeURIComponent(id);
  // La ficha y el material (el título de la actividad) a la vez que /me; sin ficha, 404.
  const { data: [, material] } = await requireSession(`/courses/${id}/scorm/${itemId}${qs ? `?${qs}` : ''}`, (access) => loadWithPrimary(
    serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc}`, access),
    [serverApiOrNull<CourseMaterialDto>(`/api/tenant/courses/${enc}/material`, access)],
  ));
  const item = material?.sections.flatMap((s) => s.items).find((i) => i.id === itemId);
  if (material && item?.kind !== 'SCORM') notFound();
  return <LazyPlayerView courseId={id} itemId={itemId} title={item?.title ?? null} newAttempt={newAttempt} />;
}
