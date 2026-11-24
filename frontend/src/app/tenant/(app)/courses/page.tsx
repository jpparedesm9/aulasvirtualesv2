import type { CategoryDto, CourseDto, MyCourse, PageResponse } from '@/lib/api/types';
import type { PeriodDto } from '@/lib/periods/types';
import { hasCapability, requireSession, serverApi } from '@/lib/auth/server';
import { CoursesView } from './courses-view';

export default async function CoursesPage() {
  const { me, data: [courses, categories, mine, periods] } = await requireSession('/courses', (access) => Promise.all([
    serverApi<PageResponse<CourseDto>>('/api/tenant/courses?page=0&size=24', access),
    serverApi<CategoryDto[]>('/api/tenant/categories', access),
    serverApi<MyCourse[]>('/api/tenant/me/courses', access),
    // Alimenta el selector de periodo sin que el navegador tenga que pedirlos al pintar; si falla, el selector no sale.
    serverApi<PeriodDto[]>('/api/tenant/periods', access).catch(() => [] as PeriodDto[]),
  ]));
  // Course managers (course:update) administer from /admin/courses; here they see only their own courses and the create button is not repeated.
  const manager = hasCapability(me, 'course:update');
  return <CoursesView initial={courses} categories={categories} mine={mine} periods={periods} canCreate={!manager && hasCapability(me, 'course:create')} mineOnly={manager} />;
}
