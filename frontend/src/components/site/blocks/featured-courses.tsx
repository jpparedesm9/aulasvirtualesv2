import { useTranslations } from 'next-intl';
import { coverFor } from '@/lib/courses/cover';
import { CourseCard } from '@/components/ui';
import type { SiteCourse } from '@/lib/site/types';

/** Cursos a mostrar: los de `courseIds` que tienen dato, en ese orden. */
export function resolveFeatured(courseIds: string[], courses: SiteCourse[]): SiteCourse[] {
  const byId = new Map(courses.map((c) => [c.id, c]));
  return courseIds.flatMap((id) => {
    const c = byId.get(id);
    return c ? [c] : [];
  });
}

/** Recibe los cursos ya resueltos con `resolveFeatured` (existentes y visibles, en el orden de `courseIds`). */
export function FeaturedCourses({ courses }: { courses: SiteCourse[] }) {
  const t = useTranslations('site');
  if (courses.length === 0) return null;
  return (
    <section className="flex flex-col gap-6">
      <h2 className="text-xl font-semibold tracking-tight text-fg-primary">{t('featuredCourses')}</h2>
      <ul className="grid grid-cols-1 gap-6 @md:grid-cols-2 @lg:grid-cols-3">
        {courses.map((c) => (
          <li key={c.id}>
            <CourseCard title={c.fullName} meta={c.summary ?? undefined} tag={t('course')} cover={coverFor(c.id)} href={`/courses/${c.id}`} className="h-full" />
          </li>
        ))}
      </ul>
    </section>
  );
}
