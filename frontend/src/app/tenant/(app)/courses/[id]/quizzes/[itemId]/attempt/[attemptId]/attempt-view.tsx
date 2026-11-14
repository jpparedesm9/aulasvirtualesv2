'use client';
import { useQueryClient } from '@tanstack/react-query';
import { Flag } from 'lucide-react';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { useEffect, useId, useMemo, useRef, useState } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Button, Skeleton } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { quizApi } from '@/lib/quiz/api';
import { browserStorage, clearAttemptStorage, createAutosave, pruneQuizStorage, type AutosaveStatus, type ClosedCode } from '@/lib/quiz/autosave';
import { quizErrorMessage } from '@/lib/quiz/errors';
import { attemptKey, useAttempt, useSubmitAttempt } from '@/lib/quiz/hooks';
import type { AttemptDto, AttemptQuestion, QuizResponse } from '@/lib/quiz/types';
import { Markdown } from '@/lib/site/markdown';
import { cn } from '@/lib/utils/cn';
import { NavPanel, type NavItem } from './nav-panel';
import { isAnswered, QuestionImages, QuestionInput, questionNumbers } from './question-renderers';
import { ReviewView, type AttemptNotice } from './review-view';
import { SaveStatus, saveStateOf } from './save-status';
import { Timer } from './timer';

const CLOSED = new Set<string>(['QUIZ_ATTEMPT_CLOSED', 'COURSE_READ_ONLY']);

/**
 * La pantalla del intento (spec frente E entrega 2 §7 y §10): en curso, las preguntas de la página con autoguardado, el contador del
 * servidor, el panel de navegación y «Terminar intento»; enviado, la revisión. Un intento vencido llega ya enviado (el servidor lo envía
 * al leerlo). Las vistas previas del personal usan la misma pantalla.
 */
export function AttemptView({ courseId, itemId, attemptId }: { courseId: string; itemId: string; attemptId: string }) {
  const te = useTranslations('quiz.errors');
  const tc = useTranslations('common');
  const qc = useQueryClient();
  const query = useAttempt(courseId, itemId, attemptId);
  // Por qué cambió la pantalla (enviado, se acabó el tiempo, el servidor ya lo había cerrado…): encabeza la revisión.
  const [notice, setNotice] = useState<AttemptNotice | null>(null);
  // Privacidad (equipos compartidos): al abrir la pantalla se barren las respuestas sin confirmar de más de 24 h de cualquier intento, y
  // las de este intento en cuanto se ve que ya no está en curso (p. ej. lo envió el servidor al vencer mientras no había nadie).
  useEffect(() => { pruneQuizStorage(browserStorage()); }, []);
  const state = query.data?.state;
  useEffect(() => { if (state && state !== 'IN_PROGRESS') clearAttemptStorage(browserStorage(), attemptId); }, [state, attemptId]);

  // Nunca desde una copia vieja en caché: el contador (serverNow), las respuestas y los seq salen de la lectura de este montaje.
  if (query.isPending || !query.isFetchedAfterMount) return <div className="grid gap-5" aria-busy="true"><Skeleton className="h-10 w-64" /><Skeleton className="h-64" /></div>;
  if (query.isError || !query.data) {
    return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void query.refetch()}>{tc('retry')}</Button>}>{quizErrorMessage(query.error, te, 'quiz')}</Alert>;
  }
  const attempt = query.data;
  if (attempt.state !== 'IN_PROGRESS') return <ReviewView courseId={courseId} itemId={itemId} attempt={attempt} notice={notice} focusHeading={notice != null} />;
  return (
    <InProgress key={attempt.id} courseId={courseId} itemId={itemId} attempt={attempt} notice={notice} onNotice={setNotice}
      onSubmitted={(view, reason) => {
        // «closed» explica además que lo no guardado se descartó: no se cambia por el aviso del envío.
        setNotice((n) => (n === 'closed' ? n : reason));
        qc.setQueryData(attemptKey(courseId, itemId, attemptId), view);
      }}
      onClosed={(code) => {
        setNotice(code === 'COURSE_READ_ONLY' ? 'readOnly' : 'closed');
        void query.refetch();
      }} />
  );
}

interface InProgressProps {
  courseId: string; itemId: string; attempt: AttemptDto; notice: AttemptNotice | null;
  onNotice: (n: AttemptNotice) => void; onSubmitted: (view: AttemptDto, reason: 'submitted' | 'timeUp') => void; onClosed: (code: ClosedCode) => void;
}

function InProgress({ courseId, itemId, attempt, notice, onNotice, onSubmitted, onClosed }: InProgressProps) {
  const t = useTranslations('quiz.attempt');
  const ts = useTranslations('quiz.attempt.summary');
  const te = useTranslations('quiz.errors');
  const tc = useTranslations('common');
  const f = useFormatter();
  const locale = useLocale();
  const submit = useSubmitAttempt(courseId, itemId, attempt.id);
  const locked = notice != null;

  const numbers = useMemo(() => questionNumbers(attempt), [attempt]);
  const byPosition = useMemo(() => new Map(attempt.questions.map((q) => [q.position, q])), [attempt]);
  const pages = attempt.pages;
  // El autoguardado y lo que quedó en el navegador de una visita anterior (se muestra y se reenvía al montar).
  const [{ autosave, initial }] = useState(() => {
    const instance = createAutosave({
      attemptId: attempt.id, storage: browserStorage(),
      seqs: Object.fromEntries(attempt.questions.map((q) => [q.position, q.seq])),
      send: (position, body) => quizApi.answer(courseId, itemId, attempt.id, position, body),
    });
    const restored = instance.restore();
    return { autosave: instance, initial: { ...Object.fromEntries(attempt.questions.map((q) => [q.position, q.response ?? null])), ...restored } as Record<number, QuizResponse | null> };
  });
  const [responses, setResponses] = useState(initial);
  const [flags, setFlags] = useState<Record<number, boolean>>(() => Object.fromEntries(attempt.questions.map((q) => [q.position, q.flagged])));
  const [statuses, setStatuses] = useState<Record<number, AutosaveStatus>>({});
  const [conflicts, setConflicts] = useState<ReadonlySet<number>>(new Set());
  const [page, setPage] = useState(0);
  const [confirming, setConfirming] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const headings = useRef(new Map<number, HTMLHeadingElement>());
  const [focusRequest, setFocusRequest] = useState<{ position: number } | null>(null);
  const expiredOffline = useRef(false);
  const timeUpRetry = useRef<{ timer?: ReturnType<typeof setTimeout>; attempts: number }>({ attempts: 0 });
  // Montajes vivos de esta instancia (en desarrollo, StrictMode desmonta y vuelve a montar): solo se apaga el autoguardado si nadie volvió.
  const mounted = useRef(0);

  // Los eventos del autoguardado y de la red llegan después del montaje: leen la versión actual de estas funciones (se fija tras cada render).
  const latest = useRef<{ onClosed: (code: ClosedCode) => void; finish: (reason: 'submitted' | 'timeUp') => Promise<void> } | null>(null);
  useEffect(() => {
    const off = autosave.on((e) => {
      if (e.type === 'status') setStatuses((s) => ({ ...s, [e.position]: e.status }));
      else if (e.type === 'conflict') {
        setResponses((r) => ({ ...r, [e.position]: e.response }));
        setConflicts((c) => new Set(c).add(e.position));
      } else latest.current?.onClosed(e.code);
    });
    mounted.current += 1;
    const retry = timeUpRetry.current; // el mismo objeto durante toda la vida de la pantalla (solo cambian sus campos)
    autosave.retryNow();
    const online = () => {
      autosave.retryNow();
      if (expiredOffline.current) {
        clearTimeout(retry.timer);
        void latest.current?.finish('timeUp');
      }
    };
    const hidden = () => { if (document.visibilityState === 'hidden') void autosave.flush(); };
    window.addEventListener('online', online);
    document.addEventListener('visibilitychange', hidden);
    return () => {
      off();
      window.removeEventListener('online', online);
      document.removeEventListener('visibilitychange', hidden);
      clearTimeout(retry.timer);
      // Al salir de la pantalla no se espera a la pausa: lo pendiente sale ya. Después se apaga (sin reintentos huérfanos que pisen una
      // respuesta más nueva); lo que no se confirmó queda en el navegador y lo recupera la próxima pantalla.
      mounted.current -= 1;
      void autosave.flush().finally(() => { if (mounted.current === 0) autosave.dispose(); });
    };
  }, [autosave]);

  useEffect(() => {
    if (focusRequest) headings.current.get(focusRequest.position)?.focus();
  }, [focusRequest]);

  const finish = async (reason: 'submitted' | 'timeUp') => {
    setError(null);
    await autosave.flush();
    try {
      onSubmitted(await submit.mutateAsync(), reason);
    } catch (e) {
      if (isApiError(e) && CLOSED.has(e.code)) onClosed(e.code as ClosedCode);
      else if (reason === 'timeUp' && !(isApiError(e) && e.status < 500)) {
        // Sin conexión (o el servidor falló) al vencer: el servidor lo envía igual con lo guardado. Se vuelve a pedir con espera creciente
        // (2 s, 4 s… hasta 30 s) y enseguida al volver la red; enviar es idempotente.
        expiredOffline.current = true;
        onNotice('timeUpOffline');
        const retry = timeUpRetry.current;
        clearTimeout(retry.timer);
        retry.timer = setTimeout(() => void latest.current?.finish('timeUp'), Math.min(30_000, 2_000 * 2 ** retry.attempts++));
      } else setError(quizErrorMessage(e, te, 'quiz'));
    }
  };
  useEffect(() => { latest.current = { onClosed, finish }; });

  const change = (position: number, response: QuizResponse | null) => {
    setResponses((r) => ({ ...r, [position]: response }));
    setConflicts((c) => { if (!c.has(position)) return c; const next = new Set(c); next.delete(position); return next; });
    autosave.change(position, response);
  };

  const toggleFlag = async (position: number) => {
    const flagged = !flags[position];
    setFlags((f) => ({ ...f, [position]: flagged }));
    try {
      await quizApi.flag(courseId, itemId, attempt.id, position, flagged);
    } catch (e) {
      setFlags((f) => ({ ...f, [position]: !flagged }));
      if (isApiError(e) && CLOSED.has(e.code)) onClosed(e.code as ClosedCode);
      else setError(t('flagError'));
    }
  };

  const goTo = (pageIndex: number, position?: number) => {
    void autosave.flush();
    setPage(pageIndex);
    const target = position ?? pages[pageIndex]?.[0];
    if (target != null) setFocusRequest({ position: target });
  };

  const scored = attempt.questions.filter((q) => q.type !== 'DESCRIPTION');
  const navItems: NavItem[] = pages.flatMap((positions, pageIndex) => positions.filter((p) => numbers.has(p)).map((p) => ({
    position: p, number: numbers.get(p)!, answered: isAnswered(byPosition.get(p)!, responses[p]), flagged: Boolean(flags[p]), current: pageIndex === page,
  })));
  const unanswered = navItems.filter((i) => !i.answered).map((i) => i.number);
  const flaggedNumbers = navItems.filter((i) => i.flagged).map((i) => i.number);
  const saveState = saveStateOf(statuses);
  const list = (nums: number[]) => f.list(nums.map(String), { type: 'conjunction' });
  const lastPage = page === pages.length - 1;

  return (
    <div className="grid gap-6">
      <header className="grid gap-2">
        <h1 className="text-2xl font-semibold tracking-tight text-fg-primary">{attempt.preview ? t('previewTitle') : t('title', { number: attempt.number })}</h1>
        {attempt.preview ? <p className="text-sm text-fg-muted">{t('previewNote')}</p> : null}
      </header>

      {/* Contador y guardado: fijos bajo la barra de la aplicación, también a 320 px. */}
      <div className="sticky top-[var(--topbar-height)] z-20 -mx-5 flex flex-wrap items-start justify-between gap-x-6 gap-y-2 border-b border-border-subtle bg-bg-app px-5 py-3">
        {attempt.deadlineAt ? <Timer deadlineAt={attempt.deadlineAt} serverNow={attempt.serverNow} onExpire={() => void finish('timeUp')} /> : null}
        <SaveStatus state={saveState} />
      </div>

      {notice ? <Alert tone="warning">{t(`notice.${notice}`)}</Alert> : null}
      {error ? <Alert tone="danger" onDismiss={() => setError(null)} dismissLabel={tc('close')}>{error}</Alert> : null}

      <div className="grid gap-8 lg:grid-cols-[minmax(0,1fr)_16rem] lg:items-start">
        <aside className="lg:sticky lg:top-[calc(var(--topbar-height)+5rem)] lg:col-start-2 lg:row-start-1">
          <NavPanel items={navItems} onFinish={() => setConfirming(true)} finishDisabled={locked}
            onGo={(position) => goTo(Math.max(0, pages.findIndex((ps) => ps.includes(position))), position)} />
        </aside>

        <div className="grid min-w-0 gap-6 lg:col-start-1 lg:row-start-1">
          {pages.length > 1 ? <p className="text-sm font-medium text-fg-muted">{t('page', { page: page + 1, total: pages.length })}</p> : null}
          {(pages[page] ?? []).map((position) => {
            const q = byPosition.get(position);
            if (!q) return null;
            return (
              <QuestionBlock key={position} question={q} number={numbers.get(position)} response={responses[position] ?? null} flagged={Boolean(flags[position])}
                conflict={conflicts.has(position)} disabled={locked} locale={locale} headingRef={(el) => { if (el) headings.current.set(position, el); else headings.current.delete(position); }}
                onChange={(r) => change(position, r)} onFlag={() => void toggleFlag(position)} />
            );
          })}
          <div className="flex flex-wrap gap-4">
            {page > 0 ? <Button variant="secondary" onClick={() => goTo(page - 1)}>{t('previous')}</Button> : null}
            {!lastPage ? <Button onClick={() => goTo(page + 1)}>{t('next')}</Button> : null}
            {lastPage ? <Button onClick={() => setConfirming(true)} disabled={locked}>{t('finish')}</Button> : null}
          </div>
        </div>
      </div>

      <AlertDialog open={confirming} onOpenChange={(o) => { if (!o && !submit.isPending) setConfirming(false); }}>
        {confirming ? (
          <AlertDialogContent title={ts('title')} confirmLabel={ts('confirm')} cancelLabel={tc('cancel')} loading={submit.isPending}
            onConfirm={async () => { await finish('submitted'); setConfirming(false); }}
            description={(
              <div className="grid gap-2">
                <p>{ts('answered', { answered: scored.length - unanswered.length, total: scored.length })}</p>
                {unanswered.length ? <p>{ts('unanswered', { count: unanswered.length, numbers: list(unanswered) })}</p> : null}
                {flaggedNumbers.length ? <p>{ts('flagged', { count: flaggedNumbers.length, numbers: list(flaggedNumbers) })}</p> : null}
                {saveState === 'unsaved' || saveState === 'error' ? <p className="font-medium text-status-warning-fg">{ts('unsaved')}</p> : null}
                <p>{ts('after')}</p>
              </div>
            )} />
        ) : null}
      </AlertDialog>
    </div>
  );
}

interface QuestionBlockProps {
  question: AttemptQuestion; number: number | undefined; response: QuizResponse | null; flagged: boolean; conflict: boolean; disabled: boolean; locale: string;
  headingRef: (el: HTMLHeadingElement | null) => void; onChange: (r: QuizResponse | null) => void; onFlag: () => void;
}

/** Una pregunta de la página: su título (destino del foco al cambiar de página), puntaje, marca, enunciado, imágenes y cómo responderla. */
function QuestionBlock({ question: q, number, response, flagged, conflict, disabled, locale, headingRef, onChange, onFlag }: QuestionBlockProps) {
  const t = useTranslations('quiz.attempt');
  const te = useTranslations('quiz.errors');
  const id = useId();
  const title = q.type === 'DESCRIPTION' ? t('info') : t('question', { number: number ?? q.position });
  const heading = 'text-base font-semibold text-fg-primary focus:outline-none';
  // Sin tapar el título con la barra fija (la de la aplicación más la del contador).
  const scroll = 'scroll-mt-[calc(var(--topbar-height)+6rem)]';
  if (q.type === 'DESCRIPTION') {
    return (
      <section aria-labelledby={`${id}-h`} className={cn('grid gap-4 rounded-lg bg-bg-sunken p-6', scroll)}>
        <h2 id={`${id}-h`} ref={headingRef} tabIndex={-1} className={heading}>{title}</h2>
        <Markdown source={q.textMd} locale={locale} className="text-sm text-fg-default" />
        <QuestionImages images={q.images} />
      </section>
    );
  }
  return (
    <section aria-labelledby={`${id}-h`} className={cn('grid gap-5 rounded-lg border border-border-subtle bg-bg-surface p-6', scroll)}>
      <div className="flex flex-wrap items-center gap-x-4 gap-y-2">
        <h2 id={`${id}-h`} ref={headingRef} tabIndex={-1} className={heading}>{title}</h2>
        <span className="text-sm text-fg-muted">{t('pointsMax', { points: q.pointsMax })}</span>
        <Button variant="ghost" size="sm" className="ml-auto" aria-pressed={flagged} disabled={disabled} onClick={onFlag}
          leading={<Flag aria-hidden strokeWidth={1.75} className={cn('size-icon-sm', flagged && 'fill-current text-status-warning-fg')} />}>{t('flag')}</Button>
      </div>
      {conflict ? <Alert tone="warning">{te('QUIZ_STALE_ANSWER')}</Alert> : null}
      <Markdown source={q.textMd} locale={locale} className="text-sm text-fg-default" />
      <QuestionImages images={q.images} />
      <QuestionInput question={q} label={title} response={response} disabled={disabled} onChange={onChange} />
    </section>
  );
}
