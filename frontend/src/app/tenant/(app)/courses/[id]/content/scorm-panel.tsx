'use client';
import { CircleCheck, Clock, Lock, PackageX, PlayCircle } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { lazy, Suspense, useEffect, useId } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { Alert, Badge, Button, Link, Skeleton } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import type { MaterialItemDto } from '@/lib/api/types';
import { scormMeKey, useScormMe } from '@/lib/scorm/hooks';
import { scormPlayerHref } from '@/lib/scorm/routes';
import type { ScormMe } from '@/lib/scorm/types';

// El panel del personal (configuración, paquete, resultados) va en su propio chunk: el estudiante nunca lo descarga.
const StaffScormPanel = lazy(() => import('./scorm-staff-panel').then((m) => ({ default: m.StaffScormPanel })));

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
const loading = <div className="grid gap-4" aria-busy="true"><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;

/**
 * La actividad SCORM (ítem `SCORM`) en el aula. Quien edita el curso ve el panel del personal; el estudiante, los datos de `GET /me` y
 * «Comenzar», «Continuar», «Nuevo intento» o «Revisar». Quien solo califica recibe 403 en `/me` y ve también el del personal.
 */
export function ScormPanel({ courseId, item, canEdit = false }: { courseId: string; item: MaterialItemDto; canEdit?: boolean }) {
  return canEdit ? <Suspense fallback={loading}><StaffScormPanel courseId={courseId} itemId={item.id} /></Suspense> : <StudentOrGrader courseId={courseId} itemId={item.id} />;
}

function StudentOrGrader({ courseId, itemId }: { courseId: string; itemId: string }) {
  const t = useTranslations('scorm.student');
  const tc = useTranslations('common');
  const me = useScormMe(courseId, itemId);
  // Quien solo califica: si tampoco puede leer la configuración, no tiene acceso (sin «Reintentar»).
  if (me.isError && isApiError(me.error) && me.error.code === 'FORBIDDEN') return <Suspense fallback={loading}><StaffScormPanel courseId={courseId} itemId={itemId} noAccessOnError /></Suspense>;
  if (me.isPending) return loading;
  if (!me.data) return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void me.refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>;
  return <StudentScormPanel courseId={courseId} itemId={itemId} me={me.data} fetchedAt={me.dataUpdatedAt} />;
}

const MIN_REFETCH_MS = 5_000;
const MAX_REFETCH_MS = 24 * 3_600_000;

/** La ventana la decide el servidor: se relee la vista una vez poco después de la próxima frontera (apertura o cierre), no con el reloj local. */
function useBoundaryRefetch(courseId: string, itemId: string, me: ScormMe, fetchedAt: number) {
  const qc = useQueryClient();
  const boundary = me.window === 'NOT_OPEN' ? me.opensAt : me.window === 'OPEN' ? me.closesAt : null;
  useEffect(() => {
    if (!boundary) return;
    const delay = Math.min(MAX_REFETCH_MS, Math.max(MIN_REFETCH_MS, new Date(boundary).getTime() - Date.now() + 2_000));
    const timer = setTimeout(() => void qc.invalidateQueries({ queryKey: scormMeKey(courseId, itemId) }), delay);
    return () => clearTimeout(timer);
  }, [boundary, fetchedAt, qc, courseId, itemId]);
}

function StudentScormPanel({ courseId, itemId, me, fetchedAt }: { courseId: string; itemId: string; me: ScormMe; fetchedAt: number }) {
  const t = useTranslations('scorm.student');
  const f = useFormatter();
  const uid = useId();
  useBoundaryRefetch(courseId, itemId, me, fetchedAt);
  const date = (iso: string) => f.dateTime(new Date(iso), { dateStyle: 'long', timeStyle: 'short' });
  const points = (n: number) => f.number(n, { maximumFractionDigits: 2 });

  // Sin origen de contenido o sin paquete listo (en proceso, fallido o restaurado sin archivos) no hay nada que abrir.
  if (!me.available || me.packageStatus !== 'READY') {
    return (
      <div role="status" className="grid gap-2 rounded-lg border border-border-subtle bg-bg-surface p-5">
        <div className="flex flex-wrap items-center gap-3"><PackageX {...ICON} className="size-icon text-fg-muted" /><span className="font-semibold text-fg-primary">{t('unavailable')}</span></div>
        <p className="text-sm text-fg-muted">{t('unavailableDetail')}</p>
      </div>
    );
  }

  const hasAttempts = me.attempts.length > 0;
  const running = me.inProgress && me.window === 'OPEN';
  const noAttemptsLeft = me.attemptsAllowed != null && me.attemptsUsed >= me.attemptsAllowed;

  let status: { Icon: typeof Clock; tone: string; title: string; detail: string | null };
  if (me.window === 'NOT_OPEN') status = { Icon: Clock, tone: 'text-fg-muted', title: t('notOpen'), detail: me.opensAt ? t('notOpenDetail', { date: date(me.opensAt) }) : null };
  else if (me.window === 'CLOSED') status = { Icon: Lock, tone: 'text-status-danger-fg', title: t('closed'), detail: t('closedDetail') };
  else if (me.inProgress) status = { Icon: PlayCircle, tone: 'text-status-info-fg', title: t('inProgress'), detail: t('inProgressDetail') };
  else if (hasAttempts && noAttemptsLeft) status = { Icon: CircleCheck, tone: 'text-status-success-fg', title: t('noAttempts'), detail: t('noAttemptsDetail') };
  else if (hasAttempts) status = { Icon: CircleCheck, tone: 'text-status-success-fg', title: t('finished'), detail: t('finishedDetail') };
  else status = { Icon: Clock, tone: 'text-status-info-fg', title: t('open'), detail: me.closesAt ? t('openUntil', { date: date(me.closesAt) }) : t('openNoClose') };
  const { Icon } = status;

  const details: Array<[string, string]> = [];
  if (me.opensAt) details.push([t('opensAt'), date(me.opensAt)]);
  if (me.closesAt) details.push([t('closesAt'), date(me.closesAt)]);
  details.push([t('attempts'), me.attemptsAllowed != null ? t('attemptsOf', { used: me.attemptsUsed, allowed: me.attemptsAllowed }) : t('attemptsUnlimited', { used: me.attemptsUsed })]);
  if (me.grade != null) details.push([t('grade'), t('gradeOf', { grade: points(me.grade), max: points(me.maxPoints) })]);

  const href = scormPlayerHref(courseId, itemId);
  return (
    <div className="grid gap-6">
      <ul aria-label={t('details')} className="grid gap-x-8 gap-y-2 text-sm sm:grid-cols-2">
        {details.map(([label, value]) => (
          <li key={label} className="flex flex-wrap gap-x-2"><span className="text-fg-muted">{label}:</span><span className="font-medium text-fg-primary">{value}</span></li>
        ))}
      </ul>

      <div role="status" className="grid gap-2 rounded-lg border border-border-subtle bg-bg-surface p-5">
        <div className="flex flex-wrap items-center gap-3"><Icon {...ICON} className={`size-icon ${status.tone}`} /><span className="font-semibold text-fg-primary">{status.title}</span></div>
        {status.detail ? <p className="text-sm text-fg-muted">{status.detail}</p> : null}
      </div>

      <div className="flex flex-wrap items-center gap-4">
        {running ? <Link href={href} variant="button" buttonVariant="primary">{t('continue')}</Link> : null}
        {!hasAttempts && me.canStartNew ? <Link href={href} variant="button" buttonVariant="primary">{t('start')}</Link> : null}
        {hasAttempts && !me.inProgress && me.canStartNew ? <Link href={scormPlayerHref(courseId, itemId, { newAttempt: true })} variant="button" buttonVariant="primary">{t('newAttempt')}</Link> : null}
        {hasAttempts && !running ? <Link href={href} variant="button" buttonVariant="secondary">{t('review')}</Link> : null}
      </div>

      {hasAttempts ? (
        <section aria-labelledby={`${uid}-attempts`} className="grid gap-3">
          <h3 id={`${uid}-attempts`} className="text-sm font-semibold text-fg-primary">{t('yourAttempts')}</h3>
          <ul aria-labelledby={`${uid}-attempts`} className="grid gap-2">
            {me.attempts.map((a) => (
              <li key={a.number} className="flex flex-wrap items-center gap-x-4 gap-y-2 rounded-lg border border-border-subtle p-4 text-sm">
                <span className="font-medium text-fg-primary">{t('attempt', { number: a.number })}</span>
                <Badge size="sm" tone={a.finished ? 'success' : 'info'}>{t(`state.${a.finished ? 'FINISHED' : 'IN_PROGRESS'}`)}</Badge>
                <span className="text-fg-muted">{a.lastActivityAt ? t('lastActivity', { date: date(a.lastActivityAt) }) : t('startedAt', { date: date(a.startedAt) })}</span>
                {a.grade != null ? <span className="ml-auto font-semibold tabular-nums text-fg-primary">{t('gradeOf', { grade: points(a.grade), max: points(me.maxPoints) })}</span> : null}
              </li>
            ))}
          </ul>
        </section>
      ) : null}
    </div>
  );
}
