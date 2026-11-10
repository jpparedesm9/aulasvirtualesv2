'use client';
import { useTranslations } from 'next-intl';
import { useMemo, useState } from 'react';
import { PageHeader } from '@/components/app/page-header';
import { Button, CourseCard, EmptyState, Input, Pagination, Select } from '@/components/ui';
import { useApiQuery } from '@/lib/api/hooks';
import type { CategoryDto, CourseDto, MyCourse, PageResponse } from '@/lib/api/types';
import { coverFor } from '@/lib/courses/cover';
import { cn } from '@/lib/utils/cn';
import { LazyCreateCourseDialog } from './lazy';

const SIZE = 24;
const ALL = '__all';

type Scope = 'mine' | 'all';

/** Sin tildes ni mayúsculas: «matematica» encuentra «Matemática». */
const fold = (s: string) => s.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase();

/**
 * Catálogo de cursos: UNA sola lista. Quien tiene cursos propios empieza en «Mis cursos» (todos, filtrados aquí mismo) y pasa a «Todos»
 * (el catálogo de la institución, paginado en el servidor); la búsqueda y la categoría valen para las dos vistas y un curso propio lleva su
 * rol como etiqueta en cualquiera de ellas, así que nunca aparece repetido.
 */
export function CoursesView({ initial, categories, mine, canCreate }: { initial: PageResponse<CourseDto>; categories: CategoryDto[]; mine: MyCourse[]; canCreate: boolean }) {
  const t = useTranslations('courses');
  const tc = useTranslations('common');
  const [scope, setScope] = useState<Scope>(mine.length > 0 ? 'mine' : 'all');
  const [query, setQuery] = useState('');
  const [category, setCategory] = useState(ALL);
  const [page, setPage] = useState(0);
  const [creating, setCreating] = useState(false);
  const [mounted, setMounted] = useState(false);
  const q = query.trim();
  const path = `tenant/courses?page=${page}&size=${SIZE}${q ? `&query=${encodeURIComponent(q)}` : ''}${category !== ALL ? `&categoryId=${category}` : ''}`;
  const pristine = page === 0 && !q && category === ALL;
  const { data = initial } = useApiQuery<PageResponse<CourseDto>>(['courses', page, q, category], path, { enabled: scope === 'all', ...(pristine ? { initialData: initial } : {}) });
  const catName = (id: string | null) => categories.find((c) => c.id === id)?.name ?? t('noCategory');
  const mineById = useMemo(() => new Map(mine.map((m) => [m.course.id, m])), [mine]);
  const mineShown = useMemo(() => {
    const needle = fold(q);
    return mine.filter((m) => (category === ALL || m.course.categoryId === category) && (!needle || fold(`${m.course.fullName} ${m.course.shortName}`).includes(needle)));
  }, [mine, q, category]);

  const cards = scope === 'mine'
    ? mineShown.map((m) => ({ id: m.course.id, title: m.course.fullName, meta: `${m.course.shortName} · ${catName(m.course.categoryId)}`, tag: m.roles.join(' · ') }))
    : data.content.map((c) => ({ id: c.id, title: c.fullName, meta: `${c.shortName} · ${catName(c.categoryId)}`, tag: mineById.get(c.id)?.roles.join(' · ') ?? (c.visible ? t('viewCourse') : t('hidden')) }));
  const choose = (next: Scope) => { setScope(next); setPage(0); };
  const scopes: { value: Scope; label: string }[] = [{ value: 'mine', label: t('scopeMine', { count: mine.length }) }, { value: 'all', label: t('scopeAll') }];

  return (
    <div className="flex flex-col gap-8">
      <PageHeader title={t('title')} description={t('description')}
        actions={canCreate ? <Button onClick={() => { setMounted(true); setCreating(true); }}>{t('create')}</Button> : null} />

      <section aria-labelledby="courses-list" className="flex flex-col gap-6">
        <h2 id="courses-list" className="sr-only">{scope === 'mine' ? t('myCourses') : t('scopeAll')}</h2>
        <div className="flex flex-col gap-4 lg:flex-row lg:items-center">
          {mine.length > 0 ? (
            <div role="group" aria-label={t('scopeLabel')} className="flex h-control w-fit max-w-full items-center gap-2 rounded-md bg-fill-subtle p-2">
              {scopes.map((s) => (
                <button key={s.value} type="button" aria-pressed={scope === s.value} onClick={() => choose(s.value)}
                  className={cn('inline-flex min-h-control-sm shrink-0 items-center whitespace-nowrap rounded-sm px-5 text-sm font-medium transition-colors duration-150 focus-visible:focus-ring',
                    scope === s.value ? 'bg-bg-surface text-fg-primary shadow-xs' : 'text-fg-muted hover:text-fg-primary')}>{s.label}</button>
              ))}
            </div>
          ) : null}
          <Input aria-label={t('search')} placeholder={t('search')} value={query} onChange={(e) => { setQuery(e.target.value); setPage(0); }} className="lg:max-w-sm" />
          {categories.length > 0 ? (
            <Select aria-label={t('category')} value={category} onValueChange={(v) => { setCategory(v); setPage(0); }} className="lg:max-w-xs"
              options={[{ value: ALL, label: t('allCategories') }, ...categories.map((c) => ({ value: c.id, label: c.name }))]} />
          ) : null}
        </div>
        {cards.length === 0 ? <EmptyState title={t('empty')} description={t('emptyBody')} /> : (
          <ul className="grid gap-6 sm:grid-cols-2 lg:grid-cols-3">
            {cards.map((c) => (
              <li key={c.id}>
                <CourseCard href={`/courses/${c.id}`} title={c.title} meta={c.meta} tag={c.tag} cover={coverFor(c.id)} />
              </li>
            ))}
          </ul>
        )}
        {scope === 'all' && data.totalElements > data.size ? (
          <Pagination page={data.page} size={data.size} total={data.totalElements} onPageChange={setPage}
            labels={{ previous: tc('previous'), next: tc('next'), navigation: tc('pagination'), status: (from, to, total) => tc('paginationStatus', { from, to, total }) }} />
        ) : null}
      </section>
      {canCreate && mounted ? <LazyCreateCourseDialog open={creating} onOpenChange={setCreating} categories={categories} /> : null}
    </div>
  );
}
