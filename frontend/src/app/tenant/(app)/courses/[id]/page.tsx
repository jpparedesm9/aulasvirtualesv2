import { notFound } from 'next/navigation';
import type { CategoryDto, CourseAccess, CourseDto, MyCourse, SelfOption } from '@/lib/api/types';
import { requireSession, serverApi, serverApiOrNull } from '@/lib/auth/server';
import { CourseView } from './course-view';

export default async function CoursePage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  const { access } = await requireSession(`/courses/${id}`);
  const enc = encodeURIComponent(id);
  const course = await serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc}`, access);
  if (!course) notFound();
  const [caps, categories, selfOptions, mine] = await Promise.all([
    serverApi<CourseAccess>(`/api/tenant/courses/${enc}/access`, access),
    serverApi<CategoryDto[]>('/api/tenant/categories', access),
    serverApi<SelfOption[]>(`/api/tenant/courses/${enc}/self-enrol`, access),
    serverApi<MyCourse[]>('/api/tenant/me/courses', access),
  ]);
  const roles = mine.find((m) => m.course.id === id)?.roles ?? [];
  return <CourseView course={course} caps={caps} categories={categories} selfOptions={selfOptions} myRoles={roles} />;
}
