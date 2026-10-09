import { useTranslations } from 'next-intl';
import { coverFor } from '@/app/tenant/(app)/courses/cover';
import { CourseCard } from '@/components/ui';
import type { FeaturedCoursesBlock, SiteCourse } from '@/lib/site/types';
import type { BlockContext } from './shared';

/** Cursos a mostrar: los de `courseIds` que tienen dato, en ese orden. */
export function resolveFeatured(courseIds: string[], courses: SiteCourse[]): SiteCourse[] {
  const byId = new Map(courses.map((c) => [c.id, c]));
  return courseIds.flatMap((id) => {
    const c = byId.get(id);
    return c ? [c] : [];
  });
}

/** Cursos ya resueltos por el backend (solo existentes y visibles), en el orden de `courseIds`; los ids sin dato se omiten. */
export function FeaturedCourses({ block, courses }: { block: FeaturedCoursesBlock; ctx: BlockContext; courses: SiteCourse[] }) {
  const t = useTranslations('site');
  const shown = resolveFeatured(block.props.courseIds, courses);
  if (shown.length === 0) return null;
  return (
    <section className="flex flex-col gap-6">
      <h2 className="text-xl font-semibold tracking-tight text-fg-primary">{t('featuredCourses')}</h2>
      <ul className="grid grid-cols-1 gap-6 @md:grid-cols-2 @lg:grid-cols-3">
        {shown.map((c) => (
          <li key={c.id}>
            <CourseCard title={c.fullName} meta={c.summary ?? ''} tag={t('course')} cover={coverFor(c.id)} href={`/courses/${c.id}`} className="h-full" />
          </li>
        ))}
      </ul>
    </section>
  );
}
