'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { Alert, Badge, Button, Dialog, DialogContent, Skeleton, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui';
import { useScormPerson } from '@/lib/scorm/hooks';
import type { PersonRow, ScormActivity } from '@/lib/scorm/types';

/** Los intentos de una persona, módulo por módulo (estado, puntaje y tiempo). */
export function ScormPersonDialog({ courseId, activity, person, onClose }: { courseId: string; activity: ScormActivity; person: PersonRow; onClose: () => void }) {
  const t = useTranslations('scorm.results');
  const tc = useTranslations('common');
  const f = useFormatter();
  const q = useScormPerson(courseId, activity.itemId, person.userId);
  const n = (v: number) => f.number(v, { maximumFractionDigits: 2 });
  const duration = (seconds: number) => (seconds < 60 ? t('seconds', { seconds }) : t('minutes', { minutes: Math.round(seconds / 60) }));
  const date = (iso: string) => f.dateTime(new Date(iso), { dateStyle: 'medium', timeStyle: 'short' });
  return (
    <Dialog open onOpenChange={(o) => { if (!o) onClose(); }}>
      <DialogContent title={t('detailTitle', { name: person.name })} closeLabel={tc('close')} size="lg" className="max-w-3xl">
        {q.isPending ? <div className="grid gap-3" aria-busy="true"><Skeleton className="h-10" /><Skeleton className="h-10" /></div>
          : !q.data ? <Alert tone="danger" action={<Button size="sm" variant="secondary" onClick={() => void q.refetch()}>{tc('retry')}</Button>}>{t('detailLoadError')}</Alert>
          : q.data.attempts.length === 0 ? <p className="text-sm text-fg-muted">{t('detailEmpty')}</p>
          : (
            <div className="grid gap-7">
              {q.data.attempts.map((a) => (
                <section key={a.number} aria-label={t('attempt', { number: a.number })} className="grid gap-3">
                  <div className="flex flex-wrap items-center gap-x-4 gap-y-2 text-sm">
                    <h3 className="font-semibold text-fg-primary">{t('attempt', { number: a.number })}</h3>
                    <Badge size="sm" tone={a.finished ? 'success' : 'info'}>{a.finished ? t('finished') : t('inProgress')}</Badge>
                    <span className="text-fg-muted">{t('attemptMeta', { version: a.packageVersion })}</span>
                    <span className="text-fg-muted"><time dateTime={a.startedAt}>{date(a.startedAt)}</time></span>
                    {a.grade != null ? <span className="ml-auto font-semibold tabular-nums text-fg-primary">{t('gradeOf', { grade: n(a.grade), max: n(activity.settings.maxPoints) })}</span> : null}
                  </div>
                  <Table stack aria-label={t('attempt', { number: a.number })}>
                    <TableHeader><TableRow><TableHead>{t('module')}</TableHead><TableHead>{t('state')}</TableHead><TableHead>{t('score')}</TableHead><TableHead>{t('time')}</TableHead></TableRow></TableHeader>
                    <TableBody>
                      {a.scos.map((s, i) => (
                        <TableRow key={`${s.title}-${i}`}>
                          <TableCell primary rowHeader>{s.title}</TableCell>
                          <TableCell label={t('state')}>{t(`moduleStatus.${s.status}`)}</TableCell>
                          <TableCell label={t('score')} className="tabular-nums">{s.score != null ? t('scoreValue', { percent: n(s.score * 100) }) : <><span aria-hidden>—</span><span className="sr-only">{t('noValue')}</span></>}</TableCell>
                          <TableCell label={t('time')} className="tabular-nums">{duration(s.totalSeconds)}</TableCell>
                        </TableRow>
                      ))}
                    </TableBody>
                  </Table>
                </section>
              ))}
            </div>
          )}
      </DialogContent>
    </Dialog>
  );
}
