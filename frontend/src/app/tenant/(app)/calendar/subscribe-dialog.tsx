'use client';
import { Check, Copy } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { useEffect, useState } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Button, Dialog, DialogContent, Input, Skeleton } from '@/components/ui';
import { buttonVariants } from '@/components/ui/button';
import { useCreateFeed, useFeedStatus, useRevokeFeed } from '@/lib/calendar/hooks';
import type { FeedCreated } from '@/lib/calendar/types';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/**
 * Suscripción al calendario por enlace: crea, rota o desactiva el enlace secreto del usuario y explica cómo pegarlo en Google, Outlook y Apple.
 * El backend entrega el enlace una sola vez (al crear o rotar), así que vive solo en el estado de este diálogo: al cerrarlo se desmonta y se olvida
 * (no entra en la caché de TanStack Query ni en el almacenamiento del navegador); al reabrirlo solo se sabe que hay un enlace activo.
 */
export function SubscribeDialog({ onClose }: { onClose: () => void }) {
  const t = useTranslations('calendar.feed');
  const tc = useTranslations('common');
  const locale = useLocale();
  const status = useFeedStatus(true);
  const create = useCreateFeed();
  const revoke = useRevokeFeed();
  const [created, setCreated] = useState<FeedCreated | null>(null);
  const [confirm, setConfirm] = useState<'rotate' | 'revoke' | null>(null);
  const [failed, setFailed] = useState(false);
  const [copied, setCopied] = useState(false);
  useEffect(() => {
    if (!copied) return undefined;
    const timer = setTimeout(() => setCopied(false), 2000);
    return () => clearTimeout(timer);
  }, [copied]);

  const active = created !== null || status.data?.active === true;
  const date = (iso: string, withTime = false) => new Intl.DateTimeFormat(locale, withTime ? { dateStyle: 'medium', timeStyle: 'short' } : { dateStyle: 'medium' }).format(new Date(iso));

  // Crear y rotar son la misma llamada. Los errores no se propagan: el diálogo de confirmación se cierra y el aviso sale en el principal.
  const generate = async () => {
    setFailed(false); setCopied(false);
    try { setCreated(await create.mutateAsync()); } catch { setFailed(true); }
  };
  const confirmRotate = async () => { await generate(); setConfirm(null); };
  const confirmRevoke = async () => {
    setFailed(false); setCopied(false);
    try { await revoke.mutateAsync(); setCreated(null); } catch { setFailed(true); }
    setConfirm(null);
  };
  const copy = async () => {
    if (!created) return;
    try { await navigator.clipboard.writeText(created.url); setCopied(true); } catch { setCopied(false); }
  };

  return (
    <Dialog open onOpenChange={(open) => { if (!open) onClose(); }}>
      <DialogContent title={t('title')} closeLabel={tc('close')}>
        <div className="grid gap-6">
          <p className="text-sm text-fg-default">{t('intro')}</p>
          <Alert tone="warning">{t('warning')}</Alert>
          {failed || status.isError ? <Alert tone="danger">{t('error')}</Alert> : null}

          {status.isPending ? (
            <div className="grid gap-3" role="status" aria-label={tc('loading')}><Skeleton className="h-6 w-64" /><Skeleton className="h-10" /></div>
          ) : created ? (
            <div className="grid gap-4">
              <p className="text-sm text-fg-muted">{t('onlyOnce')}</p>
              <Input readOnly aria-label={t('title')} value={created.url} onFocus={(e) => e.currentTarget.select()} />
              <div className="flex flex-wrap items-center gap-4">
                <Button type="button" variant="secondary" size="sm" onClick={copy} leading={copied ? <Check {...ICON} className="size-icon-sm" /> : <Copy {...ICON} className="size-icon-sm" />}>{t('copy')}</Button>
                {/* `<a>` y no el `Link` de Next: `webcal://` lo abre la aplicación de calendario del sistema, no el enrutador. */}
                <a href={created.webcalUrl} className={buttonVariants({ variant: 'secondary', size: 'sm' })}>{t('openWebcal')}</a>
              </div>
              {/* Región viva siempre presente: la copia se anuncia a los lectores de pantalla además de verse. */}
              <p role="status" className="text-sm text-status-success-fg">{copied ? t('copied') : ''}</p>
            </div>
          ) : status.data?.active ? (
            <div className="grid gap-1 text-sm text-fg-muted">
              <p>{t('active', { date: date(status.data.createdAt as string) })}</p>
              {status.data.lastUsedAt ? <p>{t('lastUsed', { date: date(status.data.lastUsedAt, true) })}</p> : null}
            </div>
          ) : !status.isError ? (
            <div><Button type="button" onClick={generate} loading={create.isPending}>{t('create')}</Button></div>
          ) : null}

          {active ? (
            <div className="flex flex-wrap items-center gap-4">
              <Button type="button" variant="secondary" size="sm" onClick={() => setConfirm('rotate')}>{t('rotate')}</Button>
              <Button type="button" variant="ghost" size="sm" className="text-status-danger-fg" onClick={() => setConfirm('revoke')}>{t('revoke')}</Button>
            </div>
          ) : null}

          <div className="grid gap-2 text-sm text-fg-muted">
            <ul className="grid list-disc gap-1 pl-6">
              <li>{t('howGoogle')}</li>
              <li>{t('howOutlook')}</li>
              <li>{t('howApple')}</li>
            </ul>
            <p>{t('delay')}</p>
          </div>
        </div>

        <AlertDialog open={confirm !== null} onOpenChange={(open) => { if (!open) setConfirm(null); }}>
          {confirm === 'rotate' ? <AlertDialogContent title={t('rotate')} description={t('rotateConfirm')} confirmLabel={t('rotate')} cancelLabel={tc('cancel')} onConfirm={confirmRotate} /> : null}
          {confirm === 'revoke' ? <AlertDialogContent title={t('revoke')} description={t('revokeConfirm')} confirmLabel={t('revoke')} cancelLabel={tc('cancel')} tone="danger" onConfirm={confirmRevoke} /> : null}
        </AlertDialog>
      </DialogContent>
    </Dialog>
  );
}
