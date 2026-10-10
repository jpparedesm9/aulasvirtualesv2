'use client';
import { CalendarClock, Ellipsis, Eye, EyeOff } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState, type ReactNode } from 'react';
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuSeparator, DropdownMenuTrigger, IconButton, useToast } from '@/components/ui';
import type { PublicationStatus } from '@/lib/api/types';
import { ScheduleDialog } from './schedule-dialog';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
const TOAST: Record<PublicationStatus, string> = { PUBLISHED: 'toastPublished', DRAFT: 'toastDraft', SCHEDULED: 'toastScheduled' };

export interface PublicationMenuProps {
  label: string;
  status: PublicationStatus;
  publishAt: string | null;
  onChange: (status: PublicationStatus, publishAt: string | null) => Promise<unknown>;
  /** `context` es `'schedule'` cuando el fallo ocurrió al programar (un VALIDATION allí significa fecha no futura). */
  onError: (e: unknown, context?: 'schedule') => void;
  children?: ReactNode;
  /** Aviso propio al publicar (p. ej. una sección que aún tiene ítems en borrador); por defecto el genérico. */
  publishedMessage?: string;
  /** Al cerrarse el menú; permite llevar el foco a un sitio estable si la fila cambió de lugar (WCAG 2.4.3). */
  onCloseAutoFocus?: (e: Event) => void;
}

/** Menú «…» de una sección o un ítem: publicar, pasar a borrador, programar y acciones extra (mover, eliminar). */
export function PublicationMenu({ label, status, publishAt, onChange, onError, children, publishedMessage, onCloseAutoFocus }: PublicationMenuProps) {
  const t = useTranslations('material');
  const { toast } = useToast();
  const [scheduling, setScheduling] = useState(false);
  const change = async (next: PublicationStatus, at: string | null = null) => {
    try {
      await onChange(next, at);
      toast({ title: next === 'PUBLISHED' && publishedMessage ? publishedMessage : t(TOAST[next]), tone: next === 'PUBLISHED' && publishedMessage ? 'info' : 'success' });
    } catch (e) {
      onError(e, next === 'SCHEDULED' ? 'schedule' : undefined);
      throw e;
    }
  };
  const fireAndForget = (next: PublicationStatus) => { change(next).catch(() => undefined); };
  return (
    <>
      <DropdownMenu>
        <DropdownMenuTrigger asChild>
          <IconButton label={label} variant="ghost" size="sm"><Ellipsis {...ICON} /></IconButton>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end" onCloseAutoFocus={onCloseAutoFocus}>
          {status !== 'PUBLISHED' ? <DropdownMenuItem onSelect={() => fireAndForget('PUBLISHED')}><Eye {...ICON} />{t('publish')}</DropdownMenuItem> : null}
          {status !== 'DRAFT' ? <DropdownMenuItem onSelect={() => fireAndForget('DRAFT')}><EyeOff {...ICON} />{t('unpublish')}</DropdownMenuItem> : null}
          <DropdownMenuItem onSelect={() => setScheduling(true)}><CalendarClock {...ICON} />{t('schedule')}</DropdownMenuItem>
          {children ? <><DropdownMenuSeparator />{children}</> : null}
        </DropdownMenuContent>
      </DropdownMenu>
      <ScheduleDialog open={scheduling} onOpenChange={setScheduling} initial={status === 'SCHEDULED' ? publishAt : null} onSubmit={(iso) => change('SCHEDULED', iso)} />
    </>
  );
}
