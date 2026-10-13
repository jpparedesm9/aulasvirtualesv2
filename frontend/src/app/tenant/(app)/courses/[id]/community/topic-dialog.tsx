'use client';
import { X } from 'lucide-react';
import { Dialog as D } from 'radix-ui';
import type { ReactNode } from 'react';
import { useTranslations } from 'next-intl';
import { IconButton, Skeleton } from '@/components/ui';
import { overlayClassName, panelClassName } from '@/components/ui/dialog';
import { cn } from '@/lib/utils/cn';

/**
 * El tema abierto sobre el muro (o la actividad), como en Skool: un diálogo ancho con el mensaje, los comentarios y la caja de comentario.
 * El contenido es un `TopicView` con `modal` (que aporta el título accesible del diálogo). Escape, la equis y un clic fuera lo cierran.
 */
export function TopicDialog({ onClose, children }: { onClose: () => void; children: ReactNode }) {
  const t = useTranslations('community');
  return (
    <D.Root open onOpenChange={(open) => { if (!open) onClose(); }}>
      <D.Portal>
        <D.Overlay className={overlayClassName} />
        <D.Content aria-describedby={undefined}
          className={cn('fixed left-1/2 top-1/2 max-h-[calc(100dvh-2rem)] w-[calc(100%-2rem)] max-w-3xl -translate-x-1/2 -translate-y-1/2 overflow-y-auto overscroll-contain p-6 sm:p-9', panelClassName)}>
          <D.Close asChild>
            <IconButton label={t('topic.close')} variant="ghost" size="sm" className="absolute end-4 top-4"><X className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
          </D.Close>
          {children}
        </D.Content>
      </D.Portal>
    </D.Root>
  );
}

/** Mientras el chunk del tema baja: el diálogo ya tiene su título accesible. */
export function TopicModalLoading() {
  const t = useTranslations('community');
  return <div className="grid gap-5" role="status" aria-label={t('topic.loading')}><D.Title className="sr-only">{t('topic.loading')}</D.Title><Skeleton className="h-10 w-64" /><Skeleton className="h-32" /><Skeleton className="h-24" /></div>;
}
