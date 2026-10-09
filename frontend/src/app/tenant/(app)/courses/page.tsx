import type { CategoryDto, CourseDto, MyCourse, PageResponse } from '@/lib/api/types';
import { hasCapability, requireSession, serverApi } from '@/lib/auth/server';
import { CoursesView } from './courses-view';

export default async function CoursesPage() {
  const { me, data: [courses, categories, mine] } = await requireSession('/courses', (access) => Promise.all([
    serverApi<PageResponse<CourseDto>>('/api/tenant/courses?page=0&size=24', access),
    serverApi<CategoryDto[]>('/api/tenant/categories', access),
    serverApi<MyCourse[]>('/api/tenant/me/courses', access),
  ]));
  return <CoursesView initial={courses} categories={categories} mine={mine} canCreate={hasCapability(me, 'course:create')} />;
}
