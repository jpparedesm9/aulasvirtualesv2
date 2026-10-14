import { useTranslations } from 'next-intl';
import { coverFor } from '@/lib/courses/cover';
import { CourseCard } from '@/components/ui';
import type { SiteCourse } from '@/lib/site/types';
import { cn } from '@/lib/utils/cn';
import { Section, TITLE_FONT, type BlockContext, styleOf } from './shared';

/** Cursos a mostrar: los de `courseIds` que tienen dato, en ese orden. */
export function resolveFeatured(courseIds: string[], courses: SiteCourse[]): SiteCourse[] {
  const byId = new Map(courses.map((c) => [c.id, c]));
  return courseIds.flatMap((id) => {
    const c = byId.get(id);
    return c ? [c] : [];
  });
}

/** Recibe los cursos ya resueltos con `resolveFeatured` (existentes y visibles, en el orden de `courseIds`). */
export function FeaturedCourses({ courses, ctx }: { courses: SiteCourse[]; ctx?: Pick<BlockContext, 'style'> }) {
  const t = useTranslations('site');
  if (courses.length === 0) return null;
  return (
    <Section>
      <h2 className={cn('mb-9 text-[clamp(1.75rem,3.6cqi,2.75rem)] leading-[1.1] text-fg-primary', TITLE_FONT[styleOf(ctx ?? {})])}>{t('featuredCourses')}</h2>
      <ul className="grid grid-cols-1 gap-6 @md:grid-cols-2 @lg:grid-cols-3">
        {courses.map((c) => (
          <li key={c.id}>
            <CourseCard title={c.fullName} meta={c.summary ?? undefined} tag={t('course')} cover={coverFor(c.id)} href={`/courses/${c.id}`} className="h-full" />
          </li>
        ))}
      </ul>
    </Section>
  );
}
