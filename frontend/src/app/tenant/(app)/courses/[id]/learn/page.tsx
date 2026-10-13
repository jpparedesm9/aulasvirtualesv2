import { notFound, redirect } from 'next/navigation';
import type { CourseAccess, CourseDto, MyCourse } from '@/lib/api/types';
import { requireSession, serverApi, serverApiOrNull } from '@/lib/auth/server';
import { ClassroomView } from '../content/classroom-view';

type Query = Record<string, string | string[] | undefined>;
const first = (v: string | string[] | undefined) => (Array.isArray(v) ? v[0] : v);

export default async function LearnPage({ params, searchParams }: { params: Promise<{ id: string }>; searchParams: Promise<Query> }) {
  const { id } = await params;
  const sp = await searchParams;
  // Conserva ?item=&t=&preview= para que el enlace profundo sobreviva al inicio de sesión.
  const q = new URLSearchParams();
  for (const k of ['item', 't', 'preview'] as const) { const v = first(sp[k]); if (v) q.set(k, v); }
  const qs = q.toString();
  const { access } = await requireSession(`/courses/${id}/learn${qs ? `?${qs}` : ''}`);
  const enc = encodeURIComponent(id);
  const course = await serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc}`, access);
  if (!course) notFound();
  const [caps, mine] = await Promise.all([
    serverApi<CourseAccess>(`/api/tenant/courses/${enc}/access`, access),
    serverApi<MyCourse[]>('/api/tenant/me/courses', access),
  ]);
  const roles = mine.find((m) => m.course.id === id)?.roles ?? [];
  // Mismo criterio que la pestaña Contenido de la ficha: quien no ve contenido vuelve a la ficha.
  if (!caps.canUpdate && roles.length === 0) redirect(`/courses/${enc}`);
  return <ClassroomView courseId={course.id} courseTitle={course.fullName} />;
}
