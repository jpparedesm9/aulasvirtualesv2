import type { CategoryDto, CourseDto, PageResponse } from '@/lib/api/types';
import type { PeriodDto } from '@/lib/periods/types';
import { hasCapability, requireCapability, serverApi } from '@/lib/auth/server';
import { CoursesAdminView } from './courses-admin-view';

export default async function CoursesAdminPage() {
  const { me, data: [courses, categories, periods] } = await requireCapability('/admin/courses', 'course:update', (access) => Promise.all([
    serverApi<PageResponse<CourseDto>>('/api/tenant/courses?page=0&size=25&includeHidden=true&period=all', access),
    serverApi<CategoryDto[]>('/api/tenant/categories', access),
    // Feeds the period filter and column; if it fails they just show no period names.
    serverApi<PeriodDto[]>('/api/tenant/periods', access).catch(() => [] as PeriodDto[]),
  ]));
  return <CoursesAdminView initial={courses} categories={categories} periods={periods} canCreate={hasCapability(me, 'course:create')} canDelete={hasCapability(me, 'course:delete')} />;
}
