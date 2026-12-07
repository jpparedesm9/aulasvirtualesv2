'use client';
import dynamic from 'next/dynamic';
import { useRouter } from 'next/navigation';
import { useLocale, useTimeZone, useTranslations } from 'next-intl';
import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { formatTime } from '@/app/tenant/(app)/courses/[id]/calendar/format';
import { useDataSaver } from '@/components/app/data-saver';
import { Button } from '@/components/ui/button';
import { Link } from '@/components/ui/link';
import { isApiError } from '@/lib/api/problem';
import { calendarApi } from '@/lib/calendar/api';
import { useEvent } from '@/lib/calendar/hooks';
import type { MeetingJoin } from '@/lib/calendar/types';
import { MeetLoading } from './meet-loading';

// The kit only on the client and in its own chunk: neither the server nor the rest of the pages load it.
const RtkMeetingLazy = dynamic(() => import('./rtk-meeting'), { ssr: false, loading: () => <MeetLoading /> });
// Nexora's element also only on the client (it uses `customElements` and `document`); its chunk is tiny: the weight is Nexora's own script.
const NexoraMeetingLazy = dynamic(() => import('./nexora-meeting'), { ssr: false, loading: () => <MeetLoading /> });

type Phase =
  | { kind: 'loading' }
  | { kind: 'ready'; join: MeetingJoin }
  | { kind: 'closed'; opensAt?: string; ended: boolean }
  | { kind: 'notAvailable' }
  | { kind: 'forbidden' }
  | { kind: 'notFound' }
  | { kind: 'serviceSuspended' | 'serviceDisabled' | 'serviceBudgetExceeded' }
  | { kind: 'providerError' };

const NOT_AVAILABLE = new Set(['MEETING_NOT_AVAILABLE', 'MEETINGS_NOT_ENABLED', 'MEETINGS_NOT_CONFIGURED']);
/** States of the institution's Nexora service (409): each one has its own text. */
const SERVICE_STATE = {
  MEETING_SERVICE_SUSPENDED: 'serviceSuspended',
  MEETING_SERVICE_DISABLED: 'serviceDisabled',
  MEETING_SERVICE_BUDGET_EXCEEDED: 'serviceBudgetExceeded',
} as const;
/** Nexora leave reasons other than «Salir» (`left`), each with its own text (`meet.leave.*`). */
const LEAVE_REASONS = ['ended', 'kicked', 'suspended', 'replaced', 'error'] as const;
type LeaveReason = (typeof LEAVE_REASONS)[number];

function phaseOf(err: unknown): Phase {
  if (!isApiError(err)) return { kind: 'providerError' };
  if (err.status === 404) return { kind: 'notFound' };
  if (err.status === 403) return { kind: 'forbidden' };
  if (err.status === 409 && err.code === 'MEETING_CLOSED') {
    const { opensAt, closesAt } = err.problem ?? {};
    // «Already over» is decided when the response arrives (not when painting): the clock never enters the render.
    return { kind: 'closed', opensAt, ended: !!closesAt && Date.parse(closesAt) <= Date.now() };
  }
  if (err.status === 409 && NOT_AVAILABLE.has(err.code)) return { kind: 'notAvailable' };
  if (err.status === 409 && err.code in SERVICE_STATE) return { kind: SERVICE_STATE[err.code as keyof typeof SERVICE_STATE] };
  return { kind: 'providerError' };
}

/**
 * Meeting screen: our header (title, recording notice, «Volver») and below it the room: the RealtimeKit kit or the `<nexora-meeting>` element,
 * according to `join.provider`. With Nexora, leaving with «Salir» goes straight back to the event; with any other reason (the meeting ended, the
 * person was removed, the service was suspended…) the element's own final screen stays visible and below it appears the reason with «Volver al evento».
 * The participant token lives only in this state: it never goes to the URL, storage, the query cache or any log.
 */
export function MeetRoom({ eventId }: { eventId: string }) {
  const t = useTranslations('meet');
  const tc = useTranslations('common');
  const { active: saver } = useDataSaver();
  const locale = useLocale();
  const zone = useTimeZone() ?? 'UTC';
  const router = useRouter();
  const [phase, setPhase] = useState<Phase>({ kind: 'loading' });
  const started = useRef<string | null>(null);
  const left = useRef(false);
  const headingRef = useRef<HTMLHeadingElement>(null);
  const exitRef = useRef<HTMLParagraphElement>(null);
  // Reason Nexora ended the participation with (other than «Salir»): shows its text under the room and does not redirect.
  const [exit, setExit] = useState<LeaveReason | null>(null);
  // The event's course decides where to go back to; until it is known (or for an institution event), the general calendar.
  const courseId = useEvent(eventId).data?.courseId ?? null;
  const backHref = courseId ? `/courses/${courseId}?tab=calendar` : '/calendar';

  const join = useCallback(() => {
    setPhase({ kind: 'loading' });
    setExit(null);
    calendarApi.join(eventId).then(
      // A Nexora room without an address cannot be opened: it is treated as a failure of the meeting service.
      (j) => setPhase(j.provider === 'NEXORA' && !j.serverUrl ? { kind: 'providerError' } : { kind: 'ready', join: j }),
      (e: unknown) => setPhase(phaseOf(e)),
    );
  }, [eventId]);

  // One token request per event: the strict mode double effect does not repeat it (the ref survives the simulated remount).
  useEffect(() => {
    if (started.current === eventId) return;
    started.current = eventId;
    join();
  }, [eventId, join]);

  // Focus on the error screen title: the screen reader announces it without the user having to look for it.
  useEffect(() => { if (phase.kind !== 'loading' && phase.kind !== 'ready') headingRef.current?.focus(); }, [phase.kind]);

  // Focus on the leave reason when it appears: the screen reader announces it and the «Volver al evento» button is one Tab away.
  useEffect(() => { if (exit) exitRef.current?.focus(); }, [exit]);

  const goBack = useCallback(() => {
    if (left.current) return;
    left.current = true;
    router.push(backHref);
  }, [router, backHref]);
  const onNexoraLeft = useCallback((reason: string) => {
    if (reason === 'left') goBack();
    else setExit((LEAVE_REASONS as readonly string[]).includes(reason) ? (reason as LeaveReason) : 'error');
  }, [goBack]);
  const onError = useCallback(() => setPhase({ kind: 'providerError' }), []);

  const back = <Link href={backHref} variant="button" buttonVariant="secondary" size="sm">{t('back')}</Link>;

  let body: ReactNode;
  if (phase.kind === 'loading') {
    body = <MeetLoading />;
  } else if (phase.kind === 'ready' && phase.join.provider === 'NEXORA') {
    // The element is never moved nor re-keyed (the person would leave the meeting): the leave notice is a later sibling under the same parent.
    body = (
      <div className="flex h-full flex-col">
        <div className="min-h-0 flex-1">
          <NexoraMeetingLazy serverUrl={phase.join.serverUrl ?? ''} token={phase.join.token} locale={locale === 'en' ? 'en' : 'es'} onLeft={onNexoraLeft} onError={onError} />
        </div>
        {exit ? (
          <div className="flex shrink-0 flex-wrap items-center justify-center gap-4 border-t border-border-subtle bg-bg-surface px-6 py-4">
            <p ref={exitRef} tabIndex={-1} className="text-sm text-fg-primary outline-none">{t(`leave.${exit}`)}</p>
            <Link href={backHref} variant="button" buttonVariant="primary" size="sm">{t('backToEvent')}</Link>
          </div>
        ) : null}
      </div>
    );
  } else if (phase.kind === 'ready') {
    body = <div className="h-full w-full"><RtkMeetingLazy authToken={phase.join.token} onLeft={goBack} onError={onError} /></div>;
  } else {
    const title = phase.kind === 'closed'
      ? phase.ended ? t('ended') : phase.opensAt ? t('opensAt', { time: formatTime(phase.opensAt, locale, zone) }) : t('closed')
      : t(phase.kind);
    body = (
      <section className="mx-auto flex h-full max-w-md flex-col items-center justify-center gap-6 px-6 text-center">
        <h1 ref={headingRef} tabIndex={-1} className="text-xl font-semibold text-fg-primary outline-none">{title}</h1>
        <div className="flex items-center gap-4">
          {phase.kind === 'providerError' ? <Button onClick={join}>{t('retry')}</Button> : null}
          {back}
        </div>
      </section>
    );
  }

  return (
    <div className="flex h-dvh flex-col bg-bg-app">
      <a href="#main" className="sr-only focus:not-sr-only focus:absolute focus:left-6 focus:top-6 focus:z-50 focus:rounded-md focus:bg-bg-surface focus:px-6 focus:py-4 focus:text-sm focus:focus-ring">{tc('skipToContent')}</a>
      <header className="flex shrink-0 items-center gap-4 border-b border-border-subtle bg-bg-surface px-6 py-3">
        <div className="min-w-0 flex-1">
          {phase.kind === 'ready'
            ? <h1 className="truncate text-sm font-semibold text-fg-primary">{phase.join.title}</h1>
            : <p className="truncate text-sm font-semibold text-fg-primary">{t('title')}</p>}
        </div>
        {saver ? <p role="status" className="shrink-0 text-xs text-fg-muted">{t('dataNotice')}</p> : null}
        {phase.kind === 'ready' && phase.join.provider === 'NEXORA' ? <p className="shrink-0 text-xs font-medium text-fg-muted">{t('noRecording')}</p> : null}
        {phase.kind === 'ready' && phase.join.provider !== 'NEXORA' ? <p className="shrink-0 text-xs font-medium text-status-danger-fg">{phase.join.recordingAllowed === false && phase.join.role === 'HOST' ? t('recordingQuota') : t('recordingNotice')}</p> : null}
        {phase.kind === 'ready' || phase.kind === 'loading' ? back : null}
      </header>
      <main id="main" tabIndex={-1} className="min-h-0 flex-1 outline-none">{body}</main>
    </div>
  );
}
