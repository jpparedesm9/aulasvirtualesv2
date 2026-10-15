'use client';
import { useTranslations } from 'next-intl';
import { Button, Dialog, DialogContent, DialogFooter } from '@/components/ui';
import type { EventView } from '@/lib/calendar/types';

export interface EventDialogProps {
  /** Curso del evento; `null` = evento de la institución. */
  courseId: string | null;
  /** Sin `event`, crea uno nuevo. */
  event?: EventView;
  /** Zona con la que arranca el formulario (la del usuario). */
  defaultTimezone: string;
  onClose(): void;
  onSaved(e: EventView): void;
}

/** Diálogo de crear o editar un evento. Marcador provisional: el formulario llega en la siguiente tarea. */
export function EventDialog({ event, onClose }: EventDialogProps) {
  const t = useTranslations('calendar');
  const tc = useTranslations('common');
  return (
    <Dialog open onOpenChange={(open) => { if (!open) onClose(); }}>
      <DialogContent title={event ? t('editEvent') : t('newEvent')} closeLabel={tc('close')}>
        <DialogFooter><Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button></DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
