'use client';
import { CircleCheck, Clock, Lock, PlayCircle } from 'lucide-react';
import { useRouter } from 'next/navigation';
import { useFormatter, useTranslations } from 'next-intl';
import { lazy, Suspense, useEffect, useId, useRef, useState } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Badge, Button, Field, Input, Link, Skeleton } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import type { MaterialItemDto } from '@/lib/api/types';
import { quizErrorMessage } from '@/lib/quiz/errors';
import { quizMeKey, useQuizMe, useStartAttempt } from '@/lib/quiz/hooks';
import { attemptHref } from '@/lib/quiz/routes';
import type { QuizMe } from '@/lib/quiz/types';
import { useQueryClient } from '@tanstack/react-query';

// El panel del personal (configuración, preguntas, resultados) va en su propio chunk: el estudiante nunca lo descarga.
const StaffQuizPanel = lazy(() => import('./quiz-staff-panel').then((m) => ({ default: m.StaffQuizPanel })));

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
const loading = <div className="grid gap-4" aria-busy="true"><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;

/**
 * El cuestionario (ítem `QUIZ`) en el aula. Quien edita el curso ve el panel del personal (configuración, preguntas y resultados); el
 * estudiante, los datos de `GET /me` y «Comenzar» o «Continuar». Quien solo califica recibe 403 en `/me` y ve también el del personal.
 */
export function QuizPanel({ courseId, item, canEdit = false }: { courseId: string; item: MaterialItemDto; canEdit?: boolean }) {
  return canEdit ? <Suspense fallback={loading}><StaffQuizPanel courseId={courseId} itemId={item.id} /></Suspense> : <StudentOrGrader courseId={courseId} itemId={item.id} />;
}

function StudentOrGrader({ courseId, itemId }: { courseId: string; itemId: string }) {
  const t = useTranslations('quiz.panel');
  const tc = useTranslations('common');
  const me = useQuizMe(courseId, itemId);
  // Quien solo califica: si tampoco puede leer la configuración, no tiene acceso (sin «Reintentar»).
  if (me.isError && isApiError(me.error) && me.error.code === 'FORBIDDEN') return <Suspense fallback={loading}><StaffQuizPanel courseId={courseId} itemId={itemId} noAccessOnError /></Suspense>;
  if (me.isPending) return loading;
  if (!me.data) return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void me.refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>;
  return <StudentQuizPanel courseId={courseId} itemId={itemId} me={me.data} fetchedAt={me.dataUpdatedAt} />;
}


const MIN_REFETCH_MS = 5_000;
const MAX_REFETCH_MS = 24 * 3_600_000;

/** La ventana la decide el servidor: se relee la vista una vez poco después de la próxima frontera (apertura o cierre), no con el reloj local. */
function useBoundaryRefetch(courseId: string, itemId: string, me: QuizMe, fetchedAt: number) {
  const qc = useQueryClient();
  const boundary = me.window === 'NOT_OPEN' ? me.opensAt : me.window === 'OPEN' ? me.closesAt : null;
  useEffect(() => {
    if (!boundary) return;
    const delay = Math.min(MAX_REFETCH_MS, Math.max(MIN_REFETCH_MS, new Date(boundary).getTime() - Date.now() + 2_000));
    const timer = setTimeout(() => void qc.invalidateQueries({ queryKey: quizMeKey(courseId, itemId) }), delay);
    return () => clearTimeout(timer);
  }, [boundary, fetchedAt, qc, courseId, itemId]);
}

function StudentQuizPanel({ courseId, itemId, me, fetchedAt }: { courseId: string; itemId: string; me: QuizMe; fetchedAt: number }) {
  const t = useTranslations('quiz.student');
  const tm = useTranslations('quiz.methods');
  const te = useTranslations('quiz.errors');
  const tc = useTranslations('common');
  const f = useFormatter();
  const router = useRouter();
  const uid = useId();
  const start = useStartAttempt(courseId, itemId);
  const passwordRef = useRef<HTMLInputElement>(null);
  const [password, setPassword] = useState('');
  const [passwordError, setPasswordError] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [confirming, setConfirming] = useState(false);
  // Clave incorrecta desde el aviso del tiempo: el foco va a la clave cuando el aviso termine de cerrarse (si no, lo devolvería a «Comenzar»).
  const focusPasswordOnClose = useRef(false);
  useBoundaryRefetch(courseId, itemId, me, fetchedAt);
  const date = (iso: string) => f.dateTime(new Date(iso), { dateStyle: 'long', timeStyle: 'short' });
  const points = (n: number) => f.number(n, { maximumFractionDigits: 2 });

  const inProgress = me.inProgressAttemptId ?? null;
  const noAttemptsLeft = me.attemptsAllowed != null && me.attemptsUsed >= me.attemptsAllowed;
  const canStart = !inProgress && me.window === 'OPEN' && !noAttemptsLeft;

  let status: { Icon: typeof Clock; tone: string; title: string; detail: string | null };
  if (inProgress) status = { Icon: PlayCircle, tone: 'text-status-info-fg', title: t('inProgress'), detail: t(me.timeLimitMinutes ? 'inProgressTimed' : 'inProgressDetail') };
  else if (me.window === 'NOT_OPEN') status = { Icon: Clock, tone: 'text-fg-muted', title: t('notOpen'), detail: me.opensAt ? t('notOpenDetail', { date: date(me.opensAt) }) : null };
  else if (me.window === 'CLOSED') status = { Icon: Lock, tone: 'text-status-danger-fg', title: t('closed'), detail: t('closedDetail') };
  else if (noAttemptsLeft) status = { Icon: CircleCheck, tone: 'text-status-success-fg', title: t('noAttempts'), detail: t('noAttemptsDetail') };
  else status = { Icon: Clock, tone: 'text-status-info-fg', title: t('open'), detail: me.closesAt ? t('openUntil', { date: date(me.closesAt) }) : t('openNoClose') };
  const { Icon } = status;

  const details: Array<[string, string]> = [];
  if (me.opensAt) details.push([t('opensAt'), date(me.opensAt)]);
  if (me.closesAt) details.push([t('closesAt'), date(me.closesAt)]);
  details.push([t('timeLimit'), me.timeLimitMinutes ? t('minutes', { minutes: me.timeLimitMinutes }) : t('noTimeLimit')]);
  details.push([t('attempts'), me.attemptsAllowed != null ? t('attemptsOf', { used: me.attemptsUsed, allowed: me.attemptsAllowed }) : t('attemptsUnlimited', { used: me.attemptsUsed })]);
  details.push([t('method'), tm(me.gradeMethod)]);
  if (me.bestGrade != null) details.push([t('bestGrade'), t('gradeOf', { grade: points(me.bestGrade), max: points(me.maxPoints) })]);

  const begin = async () => {
    setError(null);
    try {
      const { attemptId } = await start.mutateAsync(me.passwordRequired ? password.trim() : undefined);
      router.push(attemptHref(courseId, itemId, attemptId));
    } catch (e) {
      if (isApiError(e) && e.code === 'QUIZ_PASSWORD') {
        setPasswordError(t('passwordWrong'));
        if (confirming) focusPasswordOnClose.current = true;
        else passwordRef.current?.focus();
      }
      else setError(quizErrorMessage(e, te, 'quiz'));
    } finally {
      setConfirming(false);
    }
  };
  const onStart = () => {
    if (me.passwordRequired && !password.trim()) { setPasswordError(t('passwordRequired')); passwordRef.current?.focus(); return; }
    setPasswordError(null);
    if (me.timeLimitMinutes) setConfirming(true);
    else void begin();
  };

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

      {error ? <Alert tone="danger" onDismiss={() => setError(null)} dismissLabel={tc('close')}>{error}</Alert> : null}

      {inProgress ? <div><Link href={attemptHref(courseId, itemId, inProgress)} variant="button" buttonVariant="primary">{t('continue')}</Link></div> : null}
      {canStart ? (
        <div className="grid gap-5 sm:max-w-sm">
          {me.passwordRequired ? (
            <Field htmlFor={`${uid}-password`} label={t('password')} help={t('passwordHelp')} error={passwordError} required requiredLabel={tc('required')}>
              <Input ref={passwordRef} id={`${uid}-password`} type="password" autoComplete="off" value={password} invalid={Boolean(passwordError)}
                onChange={(e) => { setPassword(e.target.value); setPasswordError(null); }} onKeyDown={(e) => { if (e.key === 'Enter') { e.preventDefault(); onStart(); } }} />
            </Field>
          ) : null}
          <div><Button loading={start.isPending && !confirming} onClick={onStart}>{t('start')}</Button></div>
        </div>
      ) : null}

      {me.attempts.length > 0 ? (
        <section aria-labelledby={`${uid}-attempts`} className="grid gap-3">
          <h3 id={`${uid}-attempts`} className="text-sm font-semibold text-fg-primary">{t('yourAttempts')}</h3>
          <ul aria-labelledby={`${uid}-attempts`} className="grid gap-2">
            {me.attempts.map((a) => (
              <li key={a.id} className="flex flex-wrap items-center gap-x-4 gap-y-2 rounded-lg border border-border-subtle p-4 text-sm">
                <span className="font-medium text-fg-primary">{t('attempt', { number: a.number })}</span>
                <Badge size="sm" tone={a.state === 'GRADED' ? 'success' : a.state === 'IN_PROGRESS' ? 'info' : 'neutral'}>{t(`state.${a.state}`)}</Badge>
                <span className="text-fg-muted">{a.submittedAt ? t('submittedAt', { date: date(a.submittedAt) }) : t('startedAt', { date: date(a.startedAt) })}</span>
                {a.grade != null ? <span className="font-semibold tabular-nums text-fg-primary">{t('gradeOf', { grade: points(a.grade), max: points(me.maxPoints) })}</span> : null}
                {a.state !== 'IN_PROGRESS' ? (
                  <Link href={attemptHref(courseId, itemId, a.id)} aria-label={t('reviewOf', { number: a.number })} className="ml-auto">{t('review')}</Link>
                ) : null}
              </li>
            ))}
          </ul>
        </section>
      ) : null}

      <AlertDialog open={confirming} onOpenChange={(o) => { if (!o && !start.isPending) setConfirming(false); }}>
        {confirming && me.timeLimitMinutes ? (
          <AlertDialogContent title={t('timeTitle', { minutes: me.timeLimitMinutes })} description={t('timeBody')} confirmLabel={t('timeConfirm')} cancelLabel={tc('cancel')}
            onConfirm={begin} onCloseAutoFocus={(e) => {
              if (!focusPasswordOnClose.current) return;
              focusPasswordOnClose.current = false;
              e.preventDefault();
              passwordRef.current?.focus();
            }} />
        ) : null}
      </AlertDialog>
    </div>
  );
}
