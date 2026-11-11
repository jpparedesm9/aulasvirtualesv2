'use client';
import { useLocale, useTranslations } from 'next-intl';
import { useState } from 'react';
import { useDataSaver } from '@/components/app/data-saver';
import { Alert, Button, ClickToLoad, Dialog, DialogContent, Skeleton } from '@/components/ui';
import { useEvent } from '@/lib/calendar/hooks';
import { isoToZonedLocal } from '@/lib/calendar/zoned';
import { LazyForumMarkdown } from '@/lib/community/lazy-forum-markdown';
import { AttendanceButtons } from './attendance';
import { AddMenu, JoinLink, OwnerActions } from './event-actions';
import { EventOrigin, EventPlace, EventRepeat } from './event-card';
import { formatTime } from './format';
import { LazyAttendeesPanel, LazyRecordingsPanel } from './lazy';

/**
 * Detalle de un evento sobre la lista (`?evento=ID`): fecha completa en la zona del usuario y, si allí la hora es otra, la del evento en su
 * zona; descripción con el Markdown restringido del foro, lugar, «Unirse», «Añadir» y, para quien puede editarlo, «Editar»/«Borrar».
 */
export function EventDetailDialog({ id, timezone, now, showCourseName, meetingsEnabled = false, onClose }: { id: string; timezone: string; now: number; showCourseName: boolean; meetingsEnabled?: boolean; onClose: () => void }) {
  const t = useTranslations('calendar');
  const tc = useTranslations('common');
  const tds = useTranslations('common.dataSaver');
  // Con el ahorro de datos la portada espera al clic; se decide al montar para no desmontar una imagen ya mostrada.
  const { active } = useDataSaver();
  const [saver] = useState(() => active);
  const locale = useLocale();
  const { data: event, isPending, isError } = useEvent(id);
  const [showAttendees, setShowAttendees] = useState(false);
  const [showRecordings, setShowRecordings] = useState(false);
  const elsewhere = !!event && isoToZonedLocal(event.startsAt, event.timezone) !== isoToZonedLocal(event.startsAt, timezone);
  return (
    <Dialog open onOpenChange={(open) => { if (!open) onClose(); }}>
      <DialogContent size="lg" title={event?.title ?? t('title')} closeLabel={tc('close')}>
        {isPending ? (
          <div className="grid gap-5" role="status" aria-label={tc('loading')}><Skeleton className="h-6 w-64" /><Skeleton className="h-24" /></div>
        ) : isError || !event ? (
          <Alert tone="danger">{t('detailMissing')}</Alert>
        ) : (
          <div className="grid gap-6">
            {event.coverUrl ? (() => {
              const cover = <img src={event.coverUrl} alt="" className="aspect-[3/1] w-full rounded-lg border border-border-subtle object-cover" />;
              return saver ? <ClickToLoad label={tds('viewImage')} title={event.title} className="aspect-[3/1] w-full">{cover}</ClickToLoad> : cover;
            })() : null}
            <div className="grid gap-2 text-sm">
              <p className="font-medium text-fg-primary">
                <time dateTime={event.startsAt}>{new Intl.DateTimeFormat(locale, { timeZone: timezone, dateStyle: 'full', timeStyle: 'short' }).format(new Date(event.startsAt))}</time>
                {' – '}
                <time dateTime={event.endsAt}>{formatTime(event.endsAt, locale, timezone)}</time>
              </p>
              {elsewhere ? (
                <p className="text-fg-muted">{t('eventTime', { time: new Intl.DateTimeFormat(locale, { timeZone: event.timezone, dateStyle: 'medium', timeStyle: 'short' }).format(new Date(event.startsAt)), zone: event.timezone })}</p>
              ) : null}
            </div>
            <div className="grid gap-2">
              <EventPlace event={event} />
              <EventRepeat event={event} />
              <div className="flex flex-wrap items-center gap-3">
                <span className="text-xs text-fg-muted">{t('by', { name: event.createdBy.name })}</span>
                <EventOrigin event={event} showCourseName={showCourseName} />
              </div>
            </div>
            {event.description ? <LazyForumMarkdown source={event.description} className="text-sm text-fg-default" /> : null}
            <AttendanceButtons event={event} />
            {/* Asistentes y grabaciones son lecturas: siguen al permiso real (`canViewAsEditor`), no al `canEdit` que baja con el periodo cerrado. */}
            {event.canViewAsEditor ? (
              <div className="grid gap-3">
                <Button variant="ghost" size="sm" className="justify-self-start" aria-expanded={showAttendees} onClick={() => setShowAttendees((v) => !v)}>
                  {showAttendees ? t('attendance.hide') : t('attendance.show')}
                </Button>
                {showAttendees ? <LazyAttendeesPanel eventId={event.id} /> : null}
              </div>
            ) : null}
            {/* Solo las reuniones en la plataforma se graban; la lista se pide al desplegarla. */}
            {event.canViewAsEditor && event.meeting ? (
              <div className="grid gap-3">
                <Button variant="ghost" size="sm" className="justify-self-start" aria-expanded={showRecordings} onClick={() => setShowRecordings((v) => !v)}>
                  {showRecordings ? t('recordings.hide') : t('recordings.show')}
                </Button>
                {showRecordings ? <LazyRecordingsPanel eventId={event.id} courseId={event.courseId} eventTitle={event.title} timezone={timezone} defaultSectionId={event.section?.id} readOnly={!event.canEdit} /> : null}
              </div>
            ) : null}
            <div className="flex flex-wrap items-center gap-3">
              <JoinLink event={event} now={now} timezone={timezone} />
              <AddMenu event={event} />
              <OwnerActions event={event} timezone={timezone} meetingsEnabled={meetingsEnabled} onDeleted={onClose} />
            </div>
          </div>
        )}
      </DialogContent>
    </Dialog>
  );
}
