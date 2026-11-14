'use client';
import { Download, Trash2 } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { lazy, Suspense, useId, useMemo, useState } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Badge, Button, LoadMore, Skeleton, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow, useToast } from '@/components/ui';
import { buttonVariants } from '@/components/ui/button';
import { scormCsvUrl } from '@/lib/scorm/api';
import { scormErrorMessage } from '@/lib/scorm/errors';
import { useDeleteScormAttempts, useScormResults } from '@/lib/scorm/hooks';
import { PERSON_STATES, type PersonRow, type PersonState, type ScormActivity } from '@/lib/scorm/types';
import { GroupFilter } from '../group-filter';

// El detalle de una persona solo se descarga al abrirlo.
const ScormPersonDialog = lazy(() => import('./scorm-person-dialog').then((m) => ({ default: m.ScormPersonDialog })));

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
const FILTERS: readonly (PersonState | null)[] = [null, ...PERSON_STATES];
const TONE: Record<PersonState, 'neutral' | 'info' | 'success'> = { NOT_STARTED: 'neutral', IN_PROGRESS: 'info', FINISHED: 'success' };

/**
 * Pestaña «Resultados» (`assignment:grade`, limitada a los paralelos de quien mira): la tabla de personas con filtros por estado y
 * paralelo y paginación por cursor, el detalle de cada una, «Exportar CSV» y «Borrar intentos» (`course:update`, con el periodo abierto).
 */
export function ScormResults({ courseId, activity }: { courseId: string; activity: ScormActivity }) {
  const t = useTranslations('scorm.results');
  if (!activity.canGrade) return <p className="text-sm text-fg-muted">{t('noAccess')}</p>;
  return <Report courseId={courseId} activity={activity} />;
}

function Report({ courseId, activity }: { courseId: string; activity: ScormActivity }) {
  const t = useTranslations('scorm.results');
  const te = useTranslations('scorm.errors');
  const tc = useTranslations('common');
  const f = useFormatter();
  const uid = useId();
  const { toast } = useToast();
  const [state, setState] = useState<PersonState | null>(null);
  const [group, setGroup] = useState<string | null>(null);
  const [viewing, setViewing] = useState<PersonRow | null>(null);
  const [removing, setRemoving] = useState<PersonRow | null>(null);
  const list = useScormResults(courseId, activity.itemId, { group, state });
  const remove = useDeleteScormAttempts(courseId, activity.itemId);
  const rows = useMemo(() => {
    const seen = new Set<string>();
    return (list.data?.pages ?? []).flatMap((p) => p.items).filter((r) => !seen.has(r.userId) && !!seen.add(r.userId));
  }, [list.data]);
  const canDelete = activity.canEdit && !activity.readOnly;
  const n = (v: number) => f.number(v, { maximumFractionDigits: 2 });

  const duration = (seconds: number) => {
    if (seconds < 60) return t('seconds', { seconds });
    const minutes = Math.round(seconds / 60);
    return minutes < 60 ? t('minutes', { minutes }) : t('hours', { hours: Math.floor(minutes / 60), minutes: minutes % 60 });
  };
  const none = <><span aria-hidden>—</span><span className="sr-only">{t('noValue')}</span></>;
  const columns = canDelete ? 8 : 7;

  return (
    <section aria-labelledby={`${uid}-h`} className="grid gap-6">
      <div className="flex flex-wrap items-end justify-between gap-4">
        <h3 id={`${uid}-h`} className="text-base font-semibold text-fg-primary">{t('heading')}</h3>
        <a href={scormCsvUrl(courseId, activity.itemId, group)} download aria-describedby={`${uid}-csv`} className={buttonVariants({ variant: 'secondary', size: 'sm' })}>
          <Download {...ICON} className="size-icon-sm" />{t('export')}
        </a>
      </div>
      <p id={`${uid}-csv`} className="-mt-3 text-xs text-fg-muted">{t('exportHelp')}</p>

      <div className="flex flex-wrap items-end gap-x-6 gap-y-4">
        <div role="group" aria-label={t('filterLabel')} className="flex flex-wrap items-center gap-3">
          {FILTERS.map((s) => (
            <Button key={s ?? 'all'} size="sm" variant={state === s ? 'primary' : 'secondary'} aria-pressed={state === s} onClick={() => setState(s)}>{t(`filters.${s ?? 'all'}`)}</Button>
          ))}
        </div>
        <GroupFilter courseId={courseId} value={group} onChange={setGroup} />
      </div>

      <p role="status" className="sr-only">{list.isPending ? t('loading') : list.isSuccess ? t('count', { count: rows.length }) : ''}</p>
      {list.isError && rows.length === 0 ? (
        <Alert tone="danger" action={<Button size="sm" variant="secondary" onClick={() => void list.refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>
      ) : list.isPending ? (
        <div className="grid gap-3" aria-busy="true"><Skeleton className="h-10" /><Skeleton className="h-10" /><Skeleton className="h-10" /></div>
      ) : (
        <div className="grid gap-5">
          <Table stack aria-label={t('tableLabel')}>
            <TableHeader>
              <TableRow>
                <TableHead>{t('student')}</TableHead><TableHead>{t('groups')}</TableHead><TableHead>{t('state')}</TableHead><TableHead>{t('attempts')}</TableHead>
                <TableHead>{t('grade')}</TableHead><TableHead>{t('time')}</TableHead><TableHead>{t('lastActivity')}</TableHead>
                {canDelete ? <TableHead><span className="sr-only">{t('actions')}</span></TableHead> : null}
              </TableRow>
            </TableHeader>
            <TableBody>
              {rows.length === 0 ? <TableEmpty colSpan={columns}>{state || group ? t('emptyFiltered') : t('empty')}</TableEmpty> : rows.map((r) => (
                <TableRow key={r.userId}>
                  <TableCell primary rowHeader>
                    <button type="button" aria-haspopup="dialog" aria-label={t('view', { name: r.name })} onClick={() => setViewing(r)}
                      className="rounded-sm text-left text-fg-link underline-offset-2 hover:underline focus-visible:focus-ring">{r.name}</button>
                  </TableCell>
                  <TableCell label={t('groups')}>{r.groups.length ? r.groups.join(', ') : none}</TableCell>
                  <TableCell label={t('state')}><Badge tone={TONE[r.state]}>{t(`states.${r.state}`)}</Badge></TableCell>
                  <TableCell label={t('attempts')} className="tabular-nums">{r.attempts}</TableCell>
                  <TableCell label={t('grade')} className="tabular-nums">{r.grade != null ? t('gradeOf', { grade: n(r.grade), max: n(activity.settings.maxPoints) }) : none}</TableCell>
                  <TableCell label={t('time')} className="tabular-nums">{r.attempts > 0 ? duration(r.totalSeconds) : none}</TableCell>
                  <TableCell label={t('lastActivity')}>{r.lastActivityAt ? <time dateTime={r.lastActivityAt}>{f.dateTime(new Date(r.lastActivityAt), { dateStyle: 'medium', timeStyle: 'short' })}</time> : none}</TableCell>
                  {canDelete ? (
                    <TableCell>
                      {r.attempts > 0 ? (
                        <Button variant="ghost" size="sm" aria-label={t('deleteOf', { name: r.name })} leading={<Trash2 {...ICON} />} onClick={() => setRemoving(r)}>{t('delete')}</Button>
                      ) : null}
                    </TableCell>
                  ) : null}
                </TableRow>
              ))}
            </TableBody>
          </Table>
          {list.isError ? <Alert tone="warning">{t('loadMoreError')}</Alert> : null}
          <LoadMore hasNextPage={Boolean(list.hasNextPage)} isFetching={list.isFetchingNextPage} paused={list.isError} label={t('loadMore')} onLoadMore={() => void list.fetchNextPage()} />
        </div>
      )}

      <Suspense fallback={null}>
        {viewing ? <ScormPersonDialog courseId={courseId} activity={activity} person={viewing} onClose={() => setViewing(null)} /> : null}
      </Suspense>
      <AlertDialog open={removing !== null} onOpenChange={(o) => { if (!o) setRemoving(null); }}>
        {removing ? (
          <AlertDialogContent title={t('deleteTitle', { name: removing.name })} description={t('deleteBody')} confirmLabel={t('deleteConfirm')} cancelLabel={tc('cancel')} tone="danger"
            onConfirm={async () => { const { deleted } = await remove.mutateAsync(removing.userId); setRemoving(null); toast({ title: t('deleted', { count: deleted }), tone: 'success' }); }}
            onError={(e) => toast({ title: scormErrorMessage(e, te), tone: 'danger' })} />
        ) : null}
      </AlertDialog>
    </section>
  );
}
