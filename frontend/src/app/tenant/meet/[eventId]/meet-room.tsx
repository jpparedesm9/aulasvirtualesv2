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

// El kit solo en cliente y en su propio chunk: ni el servidor ni el resto de las páginas lo cargan.
const RtkMeetingLazy = dynamic(() => import('./rtk-meeting'), { ssr: false, loading: () => <MeetLoading /> });

type Phase =
  | { kind: 'loading' }
  | { kind: 'ready'; join: MeetingJoin }
  | { kind: 'closed'; opensAt?: string; ended: boolean }
  | { kind: 'notAvailable' }
  | { kind: 'forbidden' }
  | { kind: 'notFound' }
  | { kind: 'providerError' };

const NOT_AVAILABLE = new Set(['MEETING_NOT_AVAILABLE', 'MEETINGS_NOT_ENABLED', 'MEETINGS_NOT_CONFIGURED']);

function phaseOf(err: unknown): Phase {
  if (!isApiError(err)) return { kind: 'providerError' };
  if (err.status === 404) return { kind: 'notFound' };
  if (err.status === 403) return { kind: 'forbidden' };
  if (err.status === 409 && err.code === 'MEETING_CLOSED') {
    const { opensAt, closesAt } = err.problem ?? {};
    // «Ya terminó» se decide al recibir la respuesta (no al pintar): el reloj no entra en el render.
    return { kind: 'closed', opensAt, ended: !!closesAt && Date.parse(closesAt) <= Date.now() };
  }
  if (err.status === 409 && NOT_AVAILABLE.has(err.code)) return { kind: 'notAvailable' };
  return { kind: 'providerError' };
}

/**
 * Pantalla de la reunión: cabecera nuestra (título, aviso de grabación, «Volver») y debajo la sala del kit.
 * El token del participante vive solo en este estado: no va a la URL, al almacenamiento, a la caché de consultas ni a ningún registro.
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
  // El curso del evento decide a dónde volver; mientras no se conoce (o es un evento de la institución), el calendario general.
  const courseId = useEvent(eventId).data?.courseId ?? null;
  const backHref = courseId ? `/courses/${courseId}?tab=calendar` : '/calendar';

  const join = useCallback(() => {
    setPhase({ kind: 'loading' });
    calendarApi.join(eventId).then((j) => setPhase({ kind: 'ready', join: j }), (e: unknown) => setPhase(phaseOf(e)));
  }, [eventId]);

  // Una sola petición del token por evento: el doble efecto del strict mode no la repite (la ref sobrevive a la remontada simulada).
  useEffect(() => {
    if (started.current === eventId) return;
    started.current = eventId;
    join();
  }, [eventId, join]);

  // Foco en el título de la pantalla de error: el lector de pantalla la anuncia sin que el usuario la busque.
  useEffect(() => { if (phase.kind !== 'loading' && phase.kind !== 'ready') headingRef.current?.focus(); }, [phase.kind]);

  const onLeft = useCallback(() => {
    if (left.current) return;
    left.current = true;
    router.push(backHref);
  }, [router, backHref]);
  const onError = useCallback(() => setPhase({ kind: 'providerError' }), []);

  const back = <Link href={backHref} variant="button" buttonVariant="secondary" size="sm">{t('back')}</Link>;

  let body: ReactNode;
  if (phase.kind === 'loading') {
    body = <MeetLoading />;
  } else if (phase.kind === 'ready') {
    body = <div className="h-full w-full"><RtkMeetingLazy authToken={phase.join.token} onLeft={onLeft} onError={onError} /></div>;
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
        {phase.kind === 'ready' ? <p className="shrink-0 text-xs font-medium text-status-danger-fg">{phase.join.recordingAllowed === false && phase.join.role === 'HOST' ? t('recordingQuota') : t('recordingNotice')}</p> : null}
        {phase.kind === 'ready' || phase.kind === 'loading' ? back : null}
      </header>
      <main id="main" tabIndex={-1} className="min-h-0 flex-1 outline-none">{body}</main>
    </div>
  );
}
