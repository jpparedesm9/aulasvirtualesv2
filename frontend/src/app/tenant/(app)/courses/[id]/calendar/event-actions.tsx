'use client';
import { CalendarPlus, ExternalLink, Video } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { AlertDialog, AlertDialogContent, Button, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger, Link, useToast } from '@/components/ui';
import { calendarApi } from '@/lib/calendar/api';
import { useDeleteEvent } from '@/lib/calendar/hooks';
import { googleCalendarHref } from '@/lib/calendar/links';
import type { EventView } from '@/lib/calendar/types';
import { canJoin } from './format';
import { LazyEventDialog } from './lazy';

// Acciones de un evento compartidas por la tarjeta y el diálogo de detalle.

/** «Unirse» (pestaña nueva) solo dentro de la ventana de la sesión en línea; fuera de ella, nada. */
export function JoinLink({ event, now }: { event: EventView; now: number }) {
  const t = useTranslations('calendar');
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
        <DropdownMenuItem asChild>
          <a href={googleCalendarHref(event)} target="_blank" rel="noopener">{t('addGoogle')}<ExternalLink aria-hidden strokeWidth={1.75} /></a>
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}

/** «Editar» (abre el diálogo del evento) y «Borrar» (con confirmación), solo si el evento es editable por quien lo ve. */
export function OwnerActions({ event, timezone, onDeleted }: { event: EventView; timezone: string; onDeleted?: () => void }) {
  const t = useTranslations('calendar');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const remove = useDeleteEvent();
  const [editing, setEditing] = useState(false);
  const [deleting, setDeleting] = useState(false);
  if (!event.canEdit) return null;
  const confirmDelete = async () => {
    await remove.mutateAsync({ id: event.id, scope: 'THIS' });
    setDeleting(false);
    onDeleted?.();
  };
  return (
    <>
      <Button variant="ghost" size="sm" onClick={() => setEditing(true)}>{t('edit')}</Button>
      <Button variant="ghost" size="sm" className="text-status-danger-fg" onClick={() => setDeleting(true)}>{t('delete')}</Button>
      {editing ? <LazyEventDialog courseId={event.courseId} event={event} defaultTimezone={timezone} onClose={() => setEditing(false)} onSaved={() => setEditing(false)} /> : null}
      <AlertDialog open={deleting} onOpenChange={setDeleting}>
        {deleting ? <AlertDialogContent title={t('deleteConfirm', { title: event.title })} confirmLabel={t('delete')} cancelLabel={tc('cancel')} tone="danger"
          onConfirm={confirmDelete} onError={() => toast({ title: te('generic'), tone: 'danger' })} /> : null}
      </AlertDialog>
    </>
  );
}
