'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { PageHeader } from '@/components/app/page-header';
import { Button, CourseCard, EmptyState, Input, Pagination, Select } from '@/components/ui';
import { useApiQuery } from '@/lib/api/hooks';
import type { CategoryDto, CourseDto, MyCourse, PageResponse } from '@/lib/api/types';
import { coverFor } from '@/lib/courses/cover';
import { LazyCreateCourseDialog } from './lazy';

const SIZE = 24;
const ALL = '__all';

export function CoursesView({ initial, categories, mine, canCreate }: { initial: PageResponse<CourseDto>; categories: CategoryDto[]; mine: MyCourse[]; canCreate: boolean }) {
  const t = useTranslations('courses');
  const tc = useTranslations('common');
  const [query, setQuery] = useState('');
  const [category, setCategory] = useState(ALL);
  const [page, setPage] = useState(0);
  const [creating, setCreating] = useState(false);
  const [mounted, setMounted] = useState(false);
  const q = query.trim();
  const path = `tenant/courses?page=${page}&size=${SIZE}${q ? `&query=${encodeURIComponent(q)}` : ''}${category !== ALL ? `&categoryId=${category}` : ''}`;
  const pristine = page === 0 && !q && category === ALL;
  const { data = initial } = useApiQuery<PageResponse<CourseDto>>(['courses', page, q, category], path, pristine ? { initialData: initial } : {});
  const catName = (id: string | null) => categories.find((c) => c.id === id)?.name ?? t('noCategory');

  return (
    <div className="flex flex-col gap-8">
      <PageHeader title={t('title')} description={t('description')}
        actions={canCreate ? <Button onClick={() => { setMounted(true); setCreating(true); }}>{t('create')}</Button> : null} />

      {mine.length > 0 ? (
        <section aria-labelledby="my-courses">
          <h2 id="my-courses" className="ds-overline mb-5">{t('myCourses')}</h2>
          <ul className="grid gap-6 sm:grid-cols-2 lg:grid-cols-3">
            {mine.map((m) => (
              <li key={m.course.id}>
                <CourseCard href={`/courses/${m.course.id}`} title={m.course.fullName} meta={m.course.shortName} tag={m.roles.join(' · ')} cover={coverFor(m.course.id)} />
              </li>
            ))}
          </ul>
        </section>
      ) : null}

      <section aria-labelledby="catalog" className="flex flex-col gap-6">
        <h2 id="catalog" className="ds-overline">{t('title')}</h2>
        <div className="flex flex-col gap-4 sm:flex-row">
          <Input aria-label={t('search')} placeholder={t('search')} value={query} onChange={(e) => { setQuery(e.target.value); setPage(0); }} className="sm:max-w-sm" />
          {categories.length > 0 ? (
            <Select aria-label={t('category')} value={category} onValueChange={(v) => { setCategory(v); setPage(0); }} className="sm:max-w-xs"
              options={[{ value: ALL, label: t('allCategories') }, ...categories.map((c) => ({ value: c.id, label: c.name }))]} />
          ) : null}
        </div>
        {data.content.length === 0 ? <EmptyState title={t('empty')} description={t('emptyBody')} /> : (
          <ul className="grid gap-6 sm:grid-cols-2 lg:grid-cols-3">
            {data.content.map((c) => (
              <li key={c.id}>
                <CourseCard href={`/courses/${c.id}`} title={c.fullName} meta={`${c.shortName} · ${catName(c.categoryId)}`} tag={c.visible ? t('viewCourse') : t('hidden')} cover={coverFor(c.id)} />
              </li>
            ))}
          </ul>
        )}
        {data.totalElements > data.size ? (
          <Pagination page={data.page} size={data.size} total={data.totalElements} onPageChange={setPage}
            labels={{ previous: tc('previous'), next: tc('next'), navigation: tc('pagination'), status: (from, to, total) => tc('paginationStatus', { from, to, total }) }} />
        ) : null}
      </section>
      {canCreate && mounted ? <LazyCreateCourseDialog open={creating} onOpenChange={setCreating} categories={categories} /> : null}
    </div>
  );
}
