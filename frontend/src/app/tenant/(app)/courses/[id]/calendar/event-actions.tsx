'use client';
import { CalendarPlus, ExternalLink, Video } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { useState } from 'react';
import { AlertDialog, AlertDialogContent, Badge, Button, buttonVariants, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger, Link, RadioGroup, useToast } from '@/components/ui';
import { calendarApi } from '@/lib/calendar/api';
import { useDeleteEvent } from '@/lib/calendar/hooks';
import { googleCalendarHref } from '@/lib/calendar/links';
import type { EditScope, EventView } from '@/lib/calendar/types';
import { canEnterMeeting, canJoin, formatTime } from './format';
import { LazyEventDialog } from './lazy';

// Acciones de un evento compartidas por la tarjeta y el diálogo de detalle.

/**
 * Entrada a la reunión en la plataforma: «Entrar a la reunión» (pestaña nueva, `/meet/<id>`) dentro de su ventana; antes, un botón
 * desactivado con la hora de apertura y, después, «La reunión ya terminó». Con alguien dentro, la marca «En curso».
 */
function MeetingJoin({ event, now, timezone }: { event: EventView; now: number; timezone: string }) {
  const t = useTranslations('calendar');
  const locale = useLocale();
  const meeting = event.meeting;
  if (!meeting) return null;
  const live = meeting.live ? <Badge size="sm" tone="success" dot>{t('live')}</Badge> : null;
  if (canEnterMeeting(event, now)) {
    return (
      <>
        {/* <a> y no Link: la sala necesita su propia CSP (orígenes del kit) y Permissions-Policy, que solo llegan con una carga completa del documento; una navegación suave conserva las de esta página y el kit queda bloqueado. */}
        <a href={`/meet/${event.id}`} target="_blank" rel="noopener" className={buttonVariants({ variant: 'primary', size: 'sm' })}>
          <Video className="size-icon-sm" aria-hidden strokeWidth={1.75} />{t('joinMeeting')}
        </a>
        {live}
      </>
    );
  }
  if (now < Date.parse(meeting.opensAt)) {
    return <Button variant="secondary" size="sm" disabled leading={<Video className="size-icon-sm" aria-hidden strokeWidth={1.75} />}>{t('joinOpensAt', { time: formatTime(meeting.opensAt, locale, timezone) })}</Button>;
  }
  return <span className="text-sm text-fg-muted">{t('joinClosed')}</span>;
}

/** «Unirse» (pestaña nueva) solo dentro de la ventana de la sesión en línea; fuera de ella, nada. Con reunión en la plataforma, ver `MeetingJoin`. */
export function JoinLink({ event, now, timezone }: { event: EventView; now: number; timezone: string }) {
  const t = useTranslations('calendar');
  if (event.meeting) return <MeetingJoin event={event} now={now} timezone={timezone} />;
  if (!canJoin(event, now) || !event.locationUrl) return null;
  return (
    <Link variant="button" size="sm" href={event.locationUrl} target="_blank" rel="noopener">
      <Video className="size-icon-sm" aria-hidden strokeWidth={1.75} />{t('join')}
    </Link>
  );
}

/** Menú «Añadir»: descarga `.ics` y plantilla de Google Calendar. */
export function AddMenu({ event }: { event: EventView }) {
  const t = useTranslations('calendar');
  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <Button variant="secondary" size="sm" leading={<CalendarPlus className="size-icon-sm" aria-hidden strokeWidth={1.75} />}>{t('add')}</Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end">
        <DropdownMenuItem asChild><a href={calendarApi.icsHref(event.id)} download>{t('addIcs')}</a></DropdownMenuItem>
        {event.series ? <DropdownMenuItem asChild><a href={calendarApi.icsHref(event.id, 'ALL')} download>{t('recurrence.addSeriesIcs')}</a></DropdownMenuItem> : null}
        <DropdownMenuItem asChild>
          <a href={googleCalendarHref(event)} target="_blank" rel="noopener">{t('addGoogle')}<ExternalLink aria-hidden strokeWidth={1.75} /></a>
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}

/** «Editar» (abre el diálogo del evento) y «Borrar» (con confirmación), solo si el evento es editable por quien lo ve. */
export function OwnerActions({ event, timezone, meetingsEnabled = false, onDeleted }: { event: EventView; timezone: string; meetingsEnabled?: boolean; onDeleted?: () => void }) {
  const t = useTranslations('calendar');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const remove = useDeleteEvent();
  const [editing, setEditing] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const [scope, setScope] = useState<EditScope>('THIS');
  if (!event.canEdit) return null;
  const confirmDelete = async () => {
    await remove.mutateAsync({ id: event.id, scope: event.series ? scope : 'THIS' });
    setDeleting(false);
    onDeleted?.();
  };
  return (
    <>
      <Button variant="ghost" size="sm" onClick={() => setEditing(true)}>{t('edit')}</Button>
      <Button variant="ghost" size="sm" className="text-status-danger-fg" onClick={() => { setScope('THIS'); setDeleting(true); }}>{t('delete')}</Button>
      {editing ? <LazyEventDialog courseId={event.courseId} event={event} defaultTimezone={timezone} meetingsEnabled={meetingsEnabled} onClose={() => setEditing(false)} onSaved={() => setEditing(false)} /> : null}
      <AlertDialog open={deleting} onOpenChange={setDeleting}>
        {deleting ? <AlertDialogContent title={t('deleteConfirm', { title: event.title })} confirmLabel={t('delete')} cancelLabel={tc('cancel')} tone="danger"
          description={event.series ? (
            <div className="grid gap-4">
              <RadioGroup aria-label={t('recurrence.scope')} value={scope} onValueChange={(v) => setScope(v as EditScope)}
                options={[{ value: 'THIS', label: t('recurrence.scopeThis') }, { value: 'ALL', label: t('recurrence.deleteScopeAll') }]} />
              <p>{t('recurrence.pastKept')}</p>
            </div>
          ) : undefined}
          onConfirm={confirmDelete} onError={() => toast({ title: te('generic'), tone: 'danger' })} /> : null}
      </AlertDialog>
    </>
  );
}
