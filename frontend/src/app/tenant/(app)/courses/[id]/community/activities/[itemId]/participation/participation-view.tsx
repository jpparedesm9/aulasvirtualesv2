'use client';
import { Download } from 'lucide-react';
import { useMemo, useState } from 'react';
import { useFormatter, useTranslations } from 'next-intl';
import { Alert, Badge, Button, Skeleton, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, TableRowToggle, buttonVariants } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { participationCsvUrl } from '@/lib/community/api';
import { useParticipation } from '@/lib/community/participation';
import type { ActivityDto, ParticipationRow } from '@/lib/community/types';
import { useCourseBadges } from '@/lib/gamification/students';
import { cn } from '@/lib/utils/cn';
import { GroupFilter } from '../../../../group-filter';
import { sortRows, type SortKey } from './participation';

const SORTS: readonly SortKey[] = ['name', 'participation', 'late'];
const SORT_LABEL = { name: 'sortName', participation: 'sortParticipation', late: 'sortLate' } as const;

/**
 * Informe de participación de una actividad (solo docentes): TODOS los estudiantes matriculados, también los de participación cero.
 * El servidor ordena y pagina por nombre; ordenar por participación o tardíos reordena únicamente las filas cargadas (y se dice).
 * El CSV es un enlace de descarga al BFF: el navegador baja el archivo sin que la página lo cargue en memoria.
 */
export function ParticipationView({ courseId, activity }: { courseId: string; activity: ActivityDto }) {
  const t = useTranslations('community.participation');
  const format = useFormatter();
  const tBadge = useTranslations('gamification');
  const tc = useTranslations('common');
  const [group, setGroup] = useState<string | null>(null);
  const report = useParticipation(courseId, activity.spaceId, group);
  // Una sola petición por pantalla para todo el curso; si falla o carga, la tabla sale igual (celdas «—»).
  const courseBadges = useCourseBadges(courseId);
  const badgesByUser = useMemo(() => new Map((courseBadges.data?.items ?? []).map((s) => [s.userId, s.badges])), [courseBadges.data]);
  const badgeName = (code: string) => (tBadge.has(`badges.${code}.name`) ? tBadge(`badges.${code}.name`) : code);
  const [sort, setSort] = useState<SortKey>('name');

  // El filtro va también en la carga y el error: al cambiar de paralelo la consulta nueva aún no tiene datos y el selector no debe desmontarse (perdería el foco).
  const filter = <GroupFilter courseId={courseId} value={group} onChange={setGroup} />;

  // `isError` puede convivir con datos (la página siguiente falló): solo sin datos se sustituye la tabla por el error.
  if (!report.data) {
    if (!report.isError) return <div className="grid gap-5">{filter}<div className="grid gap-5" role="status" aria-label={t('loading')}><Skeleton className="h-10 w-64" /><Skeleton className="h-48" /></div></div>;
    const code = isApiError(report.error) ? report.error.code : null;
    const denied = code === 'FORBIDDEN';
    const gone = code === 'NOT_FOUND';
    return (
      <div className="grid gap-5">
        {filter}
        <Alert tone="danger" action={denied || gone ? undefined : <Button size="sm" variant="secondary" onClick={() => void report.refetch()}>{t('retry')}</Button>}>
          {denied ? t('denied') : gone ? t('notFound') : t('loadError')}
        </Alert>
      </div>
    );
  }

  const seen = new Set<string>();
  const rows = report.data.pages.flatMap((p) => p.items).filter((r) => !seen.has(r.userId) && !!seen.add(r.userId));
  const sorted = sortRows(rows, sort);
  const labels = { topics: t('topics'), replies: t('replies'), firstAt: t('firstAt'), lastAt: t('lastAt'), late: t('late'), accepted: t('accepted'), badges: t('badges') };
  const dateCell = (iso: string | null) => (iso ? <time dateTime={iso}>{format.dateTime(new Date(iso), { dateStyle: 'medium', timeStyle: 'short' })}</time> : <><span aria-hidden>—</span><span className="sr-only">{t('noDate')}</span></>);

  return (
    <div className="grid gap-7">
      <header className="grid gap-4">
        <h1 className="break-words text-2xl font-semibold tracking-tight text-fg-primary">{t('heading', { title: activity.title })}</h1>
        <div className="flex flex-wrap items-center gap-x-6 gap-y-3">
          <a href={participationCsvUrl(courseId, activity.spaceId, group)} download className={cn(buttonVariants({ variant: 'secondary' }))}>
            <Download className="size-icon" aria-hidden strokeWidth={1.75} />{t('csv')}
          </a>
          <p className="text-xs text-fg-muted">{t('csvHelp')}</p>
        </div>
      </header>

      {filter}
      <div role="group" aria-label={t('sortLabel')} className="flex flex-wrap items-center gap-3">
        {SORTS.map((key) => (
          <Button key={key} size="sm" variant={sort === key ? 'primary' : 'secondary'} aria-pressed={sort === key} onClick={() => setSort(key)}>{t(SORT_LABEL[key])}</Button>
        ))}
        <span className="text-xs text-fg-muted">{t('loaded', { count: rows.length })}</span>
      </div>
      {courseBadges.isError && !courseBadges.data ? <p role="status" className="text-xs text-fg-muted">{t('badgesUnavailable')}</p> : null}
      {sort !== 'name' && report.hasNextPage ? <p className="text-xs text-fg-muted">{t('sortNote')}</p> : null}

      {rows.length === 0 ? <p className="text-sm text-fg-muted">{t('empty')}</p> : (
        <Table stack>
          <caption className="sr-only">{t('caption', { title: activity.title })}</caption>
          <TableHeader>
            <TableRow>
              <TableHead>{t('name')}</TableHead>
              <TableHead>{t('topics')}</TableHead>
              <TableHead>{t('replies')}</TableHead>
              <TableHead>{t('firstAt')}</TableHead>
              <TableHead>{t('lastAt')}</TableHead>
              <TableHead>{t('late')}</TableHead>
              <TableHead>{t('accepted')}</TableHead>
              <TableHead>{t('badges')}</TableHead>
              <TableHead className="sm:hidden"><span className="sr-only">{tc('showMore')}</span></TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {sorted.map((r) => <Row key={r.userId} row={r} labels={labels} moreLabel={tc('showMore')} lessLabel={tc('showLess')} noBadges={t('noBadges')} badges={(badgesByUser.get(r.userId) ?? []).map(badgeName)} dateCell={dateCell} lateLabel={t('lateCount', { count: r.late })} />)}
          </TableBody>
        </Table>
      )}

      {report.isError ? (
        <Alert tone="danger" action={<Button size="sm" variant="secondary" onClick={() => void (report.hasNextPage ? report.fetchNextPage() : report.refetch())}>{t('retry')}</Button>}>{t('loadMoreError')}</Alert>
      ) : null}
      {report.hasNextPage && !report.isError ? <div className="flex justify-center"><Button variant="secondary" loading={report.isFetchingNextPage} onClick={() => void report.fetchNextPage()}>{t('loadMore')}</Button></div> : null}
    </div>
  );
}

function Row({ row, labels, moreLabel, lessLabel, badges, noBadges, dateCell, lateLabel }: { row: ParticipationRow; labels: Record<'topics' | 'replies' | 'firstAt' | 'lastAt' | 'late' | 'accepted' | 'badges', string>; moreLabel: string; lessLabel: string; badges: string[]; noBadges: string; dateCell: (iso: string | null) => React.ReactNode; lateLabel: string }) {
  return (
    <TableRow>
      <TableCell primary rowHeader className="text-fg-primary">
        <span className="break-words">{row.name}</span>
        {row.username ? <span className="block text-xs font-normal text-fg-muted">@{row.username}</span> : null}
      </TableCell>
      <TableCell label={labels.topics}>{row.topics}</TableCell>
      <TableCell label={labels.replies}>{row.replies}</TableCell>
      <TableCell detail label={labels.firstAt}>{dateCell(row.firstAt)}</TableCell>
      <TableCell detail label={labels.lastAt}>{dateCell(row.lastAt)}</TableCell>
      {/* «Tarde» va con texto, no solo con color. */}
      <TableCell detail label={labels.late}>{row.late > 0 ? <Badge tone="warning" size="sm">{lateLabel}</Badge> : 0}</TableCell>
      <TableCell detail label={labels.accepted}>{row.acceptedAnswers}</TableCell>
      {/* Insignias como texto (nombre localizado), nunca solo iconos. */}
      <TableCell detail label={labels.badges}>{badges.length === 0 ? <><span aria-hidden>—</span><span className="sr-only">{noBadges}</span></> : <ul className="flex flex-wrap gap-2">{badges.map((b) => <li key={b}><Badge tone="info" size="sm">{b}</Badge></li>)}</ul>}</TableCell>
      <TableRowToggle moreLabel={moreLabel} lessLabel={lessLabel} />
    </TableRow>
  );
}
