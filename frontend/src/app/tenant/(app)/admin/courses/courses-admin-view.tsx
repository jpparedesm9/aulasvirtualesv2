'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { PageHeader } from '@/components/app/page-header';
import { AppLink } from '@/components/ui/app-link';
import { Alert, Badge, Button, EmptyState, Input, Pagination, Select, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui';
import { useApiQuery } from '@/lib/api/hooks';
import type { CategoryDto, CourseDto, PageResponse } from '@/lib/api/types';
import { usePeriods } from '@/lib/periods/hooks';
import type { PeriodDto } from '@/lib/periods/types';
import { cn } from '@/lib/utils/cn';
import { LazyCreateCourseDialog } from '../../courses/lazy';

const SIZE = 25;
/** "No filter" value of the category and status selects. It never travels in the request. */
const ALL = '__all';
/** Default period filter: unlike the catalogue, the admin table starts with every period (closed ones included). */
const ALL_PERIODS = 'all';

type Status = 'visible' | 'hidden' | 'readonly';

/**
 * Function: CoursesAdminView
 *
 * Course management table (`/admin/courses`): paginated rows with search, category, period and status filters. Hidden courses always
 * show (`includeHidden=true`). The "Actions" column is filled in by the edit/delete work; `canDelete` is reserved for it.
 *
 * Parameters:
 *
 *    initial    - First page of courses, loaded on the server with the default filters.
 *    categories - Category tree, for the filter and the category column.
 *    periods    - Periods, for the filter and the period column.
 *    canCreate  - Whether the user has `course:create` (shows "New course").
 */
export function CoursesAdminView({ initial, categories, periods: initialPeriods, canCreate }: { initial: PageResponse<CourseDto>; categories: CategoryDto[]; periods: PeriodDto[]; canCreate: boolean; canDelete: boolean }) {
  const t = useTranslations('coursesAdmin');
  const tc = useTranslations('common');
  const tp = useTranslations('periods');
  const [query, setQuery] = useState('');
  const [category, setCategory] = useState(ALL);
  const [period, setPeriod] = useState(ALL_PERIODS);
  const [status, setStatus] = useState(ALL);
  const [page, setPage] = useState(0);
  const [creating, setCreating] = useState(false);
  const [mounted, setMounted] = useState(false);
  const { data: periods = initialPeriods } = usePeriods({ initialData: initialPeriods });
  const q = query.trim();
  const filtered = q !== '' || category !== ALL || period !== ALL_PERIODS || status !== ALL;
  // `status` is omitted for "all": the server rejects blank or upper-case values.
  const path = `tenant/courses?page=${page}&size=${SIZE}&includeHidden=true&period=${encodeURIComponent(period)}${q ? `&query=${encodeURIComponent(q)}` : ''}${category !== ALL ? `&categoryId=${category}` : ''}${status !== ALL ? `&status=${status}` : ''}`;
  // Only the pristine first page falls back to `initial`. When just the page changes the previous page stays up while the next one loads
  // (filters at key positions 3..6 must match); when a filter changes there is nothing to show yet, never the unfiltered rows.
  const { data, isFetching, isError } = useApiQuery<PageResponse<CourseDto>>(['courses', 'admin', page, q, category, period, status], path, {
    ...(!filtered && page === 0 ? { initialData: initial } : {}),
    placeholderData: (previous, previousQuery) => previousQuery?.queryKey.slice(3).join('\u0000') === [q, category, period, status].join('\u0000') ? previous : undefined,
  });

  /** Applies a filter change and goes back to the first page. */
  const filter = <T,>(set: (v: T) => void) => (v: T) => { set(v); setPage(0); };
  const clear = () => { setQuery(''); setCategory(ALL); setPeriod(ALL_PERIODS); setStatus(ALL); setPage(0); };
  const categoryName = (id: string | null) => categories.find((c) => c.id === id)?.name ?? '—';
  const periodName = (id: string | null) => periods.find((p) => p.id === id)?.name ?? '—';
  const badge = (c: CourseDto) => c.readOnly ? <Badge tone="neutral">{t('badgeReadonly')}</Badge>
    : c.visible ? <Badge tone="success">{t('badgeVisible')}</Badge> : <Badge tone="warning">{t('badgeHidden')}</Badge>;
  const statuses: { value: Status; label: string }[] = [{ value: 'visible', label: t('statusVisible') }, { value: 'hidden', label: t('statusHidden') }, { value: 'readonly', label: t('statusReadonly') }];

  return (
    <div className="flex flex-col gap-8">
      <PageHeader title={t('title')} description={t('description')}
        actions={canCreate ? <Button onClick={() => { setMounted(true); setCreating(true); }}>{t('create')}</Button> : null} />

      <section aria-label={t('listLabel')} aria-busy={isFetching} className="flex flex-col gap-6">
        <div className="flex flex-col gap-4 lg:flex-row lg:items-center">
          <Input aria-label={t('search')} placeholder={t('search')} value={query} onChange={(e) => filter(setQuery)(e.target.value)} className="lg:max-w-sm" />
          {categories.length > 0 ? (
            <Select aria-label={t('category')} value={category} onValueChange={filter(setCategory)} className="lg:max-w-xs"
              options={[{ value: ALL, label: t('allCategories') }, ...categories.map((c) => ({ value: c.id, label: c.name }))]} />
          ) : null}
          {periods.length > 0 ? (
            <Select aria-label={t('period')} value={period} onValueChange={filter(setPeriod)} className="lg:max-w-xs"
              options={[{ value: ALL_PERIODS, label: t('allPeriods') }, { value: 'none', label: tp('none') },
                ...periods.map((p) => ({ value: p.id, label: `${p.name} · ${tp(`status.${p.status}`)}` }))]} />
          ) : null}
          <Select aria-label={t('status')} value={status} onValueChange={filter(setStatus)} className="lg:max-w-xs"
            options={[{ value: ALL, label: t('statusAll') }, ...statuses]} />
          {filtered ? <Button variant="secondary" onClick={clear}>{t('clearFilters')}</Button> : null}
        </div>
        {data ? <p role="status" className="text-sm text-fg-muted">{t('found', { count: data.totalElements })}</p> : null}

        {isError ? <Alert tone="danger">{t('loadError')}</Alert> : !data ? <p className="text-sm text-fg-muted">{tc('loading')}</p> : data.content.length === 0 ? <EmptyState title={t('empty')} description={t('emptyBody')} /> : (
          <div className={cn('transition-opacity', isFetching && 'opacity-60')}>
            <Table stack>
              <TableHeader><TableRow>
                <TableHead>{t('colCourse')}</TableHead><TableHead>{t('colCategory')}</TableHead><TableHead>{t('colPeriod')}</TableHead><TableHead>{t('colStatus')}</TableHead><TableHead>{tc('actions')}</TableHead>
              </TableRow></TableHeader>
              <TableBody>
                {data.content.map((c) => (
                  <TableRow key={c.id}>
                    <TableCell primary>
                      <AppLink href={`/courses/${c.id}`} className="font-medium text-fg-link hover:underline focus-visible:focus-ring rounded-sm">{c.fullName}</AppLink>
                      <div className="font-mono text-xs text-fg-muted">{c.shortName}</div>
                    </TableCell>
                    <TableCell label={t('colCategory')}>{categoryName(c.categoryId)}</TableCell>
                    <TableCell label={t('colPeriod')}>{periodName(c.periodId)}</TableCell>
                    <TableCell label={t('colStatus')}>{badge(c)}</TableCell>
                    <TableCell label={tc('actions')} />
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </div>
        )}
        {data && data.totalElements > SIZE ? (
          <Pagination page={page} size={SIZE} total={data.totalElements} onPageChange={setPage}
            labels={{ previous: tc('previous'), next: tc('next'), navigation: tc('pagination'), status: (from, to, total) => tc('paginationStatus', { from, to, total }) }} />
        ) : null}
      </section>
      {canCreate && mounted ? <LazyCreateCourseDialog open={creating} onOpenChange={setCreating} categories={categories} /> : null}
    </div>
  );
}
