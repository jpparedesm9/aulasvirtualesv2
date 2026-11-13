'use client';
import { useLocale, useTranslations } from 'next-intl';
import { Alert, Button, EmptyState, Skeleton, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui';
import { AppLink } from '@/components/ui/app-link';
import { formatPoints, NO_GRADE } from '@/lib/gradebook/format';
import { useMyCoursesGrades } from '@/lib/gradebook/hooks';
import type { MyCourseGrade } from '@/lib/gradebook/types';
import { GradeFacts } from '../../courses/[id]/grades/my-grades-view';

/**
 * Todos los cursos en los que la persona es estudiante (cualquier estado de matrícula), con su nota oficial en la escala de cada curso:
 * al día o definitiva, si alcanza la mínima, la equivalencia y lo pendiente. «Sin nota» es «—», nunca 0. Cada curso enlaza a su «Mis notas».
 */
export function MyCoursesGrades() {
  const t = useTranslations('gradebook.myCourses');
  const tc = useTranslations('common');
  const { data, isPending, isError, refetch } = useMyCoursesGrades();
  if (isError && !data) return <Alert tone="danger" action={<Button size="sm" variant="secondary" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('loadFailed')}</Alert>;
  if (isPending) return <div className="grid gap-4" aria-hidden><Skeleton className="h-12" /><Skeleton className="h-12" /><Skeleton className="h-12" /></div>;
  if (data.length === 0) return <EmptyState title={t('empty')} />;
  return (
    <Table stack>
      <TableHeader><TableRow><TableHead>{t('course')}</TableHead><TableHead>{t('grade')}</TableHead><TableHead>{t('status')}</TableHead></TableRow></TableHeader>
      <TableBody>{data.map((c) => <CourseRow key={c.courseId} course={c} />)}</TableBody>
    </Table>
  );
}

function CourseRow({ course: c }: { course: MyCourseGrade }) {
  const t = useTranslations('gradebook.myCourses');
  const tm = useTranslations('gradebook.mine');
  const locale = useLocale();
  const graded = c.official.value !== null;
  return (
    <TableRow>
      <TableCell primary rowHeader>
        <AppLink href={`/courses/${encodeURIComponent(c.courseId)}/grades`} className="font-medium text-accent underline-offset-2 hover:underline">{c.fullName}</AppLink>
        <span className="mt-1 block text-xs font-normal text-fg-muted">{c.shortName}</span>
      </TableCell>
      <TableCell label={t('grade')} className="tabular-nums">
        {graded ? `${formatPoints(c.official.value, locale)} ${tm('outOf', { scale: c.scale })}` : <>{NO_GRADE} <span className="text-fg-muted">{tm('noGrade')}</span></>}
      </TableCell>
      <TableCell label={t('status')}><GradeFacts grade={c.official} ungraded={c.ungradedSubmissions} /></TableCell>
    </TableRow>
  );
}
