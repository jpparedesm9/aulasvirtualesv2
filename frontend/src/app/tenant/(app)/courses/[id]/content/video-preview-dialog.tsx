'use client';
import { useTranslations } from 'next-intl';
import { Dialog, DialogContent } from '@/components/ui';
import { BunnyPlayer } from './bunny-player';

/** Vista previa del docente (también de borradores): el backend firma para quien tiene course:update. El iframe se desmonta al cerrar. */
export function VideoPreviewDialog({ itemId, title, open, onOpenChange, onCloseAutoFocus }: { itemId: string; title: string; open: boolean; onOpenChange: (open: boolean) => void; onCloseAutoFocus?: (e: Event) => void }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent size="lg" title={t('previewVideoTitle', { title })} closeLabel={tc('close')} onCloseAutoFocus={onCloseAutoFocus}>
        {open ? <BunnyPlayer itemId={itemId} title={title} status="READY" /> : null}
      </DialogContent>
    </Dialog>
  );
}
