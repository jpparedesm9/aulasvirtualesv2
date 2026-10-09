'use client';
import { useLocale, useTranslations } from 'next-intl';
import { useState } from 'react';
import { Button, useToast } from '@/components/ui';
import type { SiteContent, SiteHomeAdmin } from '@/lib/site/types';
import { lazyPiece } from './lazy-piece';
import type { AutosaveStatus } from './use-autosave';

// Los diálogos se descargan al abrirlos: el chunk del editor no los paga.
const PublishDialog = lazyPiece(() => import('./publish-dialogs').then((m) => m.PublishDialog));
const ShowToSignedInSwitch = lazyPiece(() => import('./settings-switch').then((m) => m.ShowToSignedInSwitch), null);
const DiscardDialog = lazyPiece(() => import('./publish-dialogs').then((m) => m.DiscardDialog));

export interface PublishBarProps {
  /** El borrador difiere de lo publicado. */
  dirty: boolean;
  /** El documento entero pasa el esquema. */
  valid: boolean;
  status: AutosaveStatus;
  publishedAt: string | null;
  showToSignedIn: boolean;
  /** Guarda lo pendiente y devuelve el contenido guardado (rechaza si no se puede). */
  flush: () => Promise<SiteContent>;
  /** Espera al guardado en vuelo sin empezar otro. */
  settle: () => Promise<void>;
  onPublished: (view: SiteHomeAdmin, published: SiteContent) => void;
  onDiscarded: (view: SiteHomeAdmin) => void;
  onShowToSignedInChange: (value: boolean) => void;
}

/** Publicar, descartar, estado de publicación y «mostrar a quien ya ingresó». */
export function PublishBar({ dirty, valid, status, publishedAt, showToSignedIn, flush, settle, onPublished, onDiscarded, onShowToSignedInChange }: PublishBarProps) {
  const t = useTranslations('admin.site.publish');
  const locale = useLocale();
  const { toast } = useToast();
  const [dialog, setDialog] = useState<'publish' | 'discard' | null>(null);
  const [settingBusy, setSettingBusy] = useState(false);
  const canPublish = dirty && valid && status !== 'saving' && status !== 'conflict';

  // Las acciones se descargan al usarlas (ver `publish-actions`).
  const publish = async (note: string) => {
    const actions = await import('./publish-actions');
    try {
      const { view, published } = await actions.runPublish(flush, note);
      onPublished(view, published);
      setDialog(null);
      toast({ title: t('published'), tone: 'success' });
    } catch (e) {
      if (e instanceof actions.PublishFailure) throw new Error(e.kind === 'needsSave' ? t('needsSave') : e.kind === 'server' ? e.message : t('error'));
      throw e;
    }
  };

  const discard = async () => {
    const view = await (await import('./publish-actions')).runDiscard(settle);
    onDiscarded(view);
    setDialog(null);
    toast({ title: t('discard.done'), tone: 'success' });
  };

  const changeSetting = async (next: boolean) => {
    onShowToSignedInChange(next);
    setSettingBusy(true);
    try {
      await (await import('./publish-actions')).runSetting(next);
    } catch {
      onShowToSignedInChange(!next);
      toast({ title: t('settingError'), tone: 'danger' });
    } finally {
      setSettingBusy(false);
    }
  };

  return (
    <>
      <div className="flex flex-wrap items-center gap-x-5 gap-y-3">
        <Button size="sm" disabled={!canPublish} onClick={() => setDialog('publish')}>{t('button')}</Button>
        <Button size="sm" variant="secondary" disabled={!dirty} onClick={() => setDialog('discard')}>{t('discard.button')}</Button>
        <p className="text-sm text-fg-muted">
          {publishedAt ? t('publishedAt', { date: new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(publishedAt)) }) : t('unpublished')}
        </p>
        <ShowToSignedInSwitch checked={showToSignedIn} disabled={settingBusy} onChange={changeSetting} />
      </div>
      {dialog === 'publish' ? <PublishDialog onClose={() => setDialog(null)} onConfirm={publish} /> : null}
      {dialog === 'discard' ? <DiscardDialog onClose={() => setDialog(null)} onConfirm={discard} onError={() => toast({ title: t('discard.error'), tone: 'danger' })} /> : null}
    </>
  );
}
