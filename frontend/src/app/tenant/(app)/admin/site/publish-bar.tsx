'use client';
import { useLocale, useTimeZone, useTranslations } from 'next-intl';
import { useRef, useState } from 'react';
import { Button, Switch, useToast } from '@/components/ui';
import type { SiteContent, SiteHomeAdmin } from '@/lib/site/types';
import { lazyPiece } from './lazy-piece';
import type { AutosaveStatus } from './use-autosave';

// Los diálogos se descargan al abrirlos: el chunk del editor no los paga.
const PublishDialog = lazyPiece(() => import('./publish-dialogs').then((m) => m.PublishDialog));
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
  /** Vuelve a permitir el autoguardado si descartar falla tras `settle`. */
  resume: () => void;
  /** Versión del borrador que conoce el servidor, leída al enviar (`expectedVersion`). */
  getVersion: () => number;
  /** El servidor rechazó la acción por `VERSION_CONFLICT`: el editor pasa al estado de conflicto. */
  onConflict: () => void;
  onPublished: (view: SiteHomeAdmin, published: SiteContent) => void;
  onDiscarded: (view: SiteHomeAdmin) => void;
  onShowToSignedInChange: (value: boolean) => void;
}

/** Publicar, descartar, estado de publicación y «mostrar a quien ya ingresó». */
export function PublishBar({ dirty, valid, status, publishedAt, showToSignedIn, flush, settle, resume, getVersion, onConflict, onPublished, onDiscarded, onShowToSignedInChange }: PublishBarProps) {
  const t = useTranslations('admin.site.publish');
  const locale = useLocale();
  const timeZone = useTimeZone(); // la del usuario (Providers), no la del navegador
  const { toast } = useToast();
  const [dialog, setDialog] = useState<'publish' | 'discard' | null>(null);
  const [settingBusy, setSettingBusy] = useState(false);
  const canPublish = dirty && valid && status !== 'saving' && status !== 'conflict';
  const lineRef = useRef<HTMLParagraphElement>(null);
  const focusLine = useRef(false);
  // Por qué no se puede publicar (lo lee el lector de pantalla en el botón desactivado).
  const reason = !dirty ? 'clean' : !valid ? 'invalid' : status === 'saving' ? 'saving' : status === 'conflict' ? 'conflict' : null;

  // Las acciones se descargan al usarlas (ver `publish-actions`).
  const publish = async (note: string) => {
    const actions = await import('./publish-actions');
    try {
      const { view, published } = await actions.runPublish(flush, note, getVersion);
      onPublished(view, published);
      focusLine.current = true;
      setDialog(null);
      toast({ title: t('published'), tone: 'success' });
    } catch (e) {
      if (e instanceof actions.PublishFailure && e.kind === 'conflict') { setDialog(null); onConflict(); return; }
      if (e instanceof actions.PublishFailure) throw new Error(e.kind === 'needsSave' ? t('needsSave') : e.kind === 'server' ? e.message : t('error'));
      throw e;
    }
  };

  const discard = async () => {
    let view: SiteHomeAdmin;
    const actions = await import('./publish-actions');
    try { view = await actions.runDiscard(settle, getVersion); } catch (e) {
      const conflict = e instanceof actions.PublishFailure && e.kind === 'conflict';
      // El conflicto se marca ANTES de reanudar: `resume` no debe arrancar un guardado con la versión vieja.
      if (conflict) onConflict();
      resume();
      if (conflict) { setDialog(null); return; }
      throw e;
    }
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
        <Button size="sm" disabled={!canPublish} aria-describedby={reason ? 'publish-reason' : undefined} onClick={() => setDialog('publish')}>{t('button')}</Button>
        <Button size="sm" variant="secondary" disabled={!dirty} aria-describedby={dirty ? undefined : 'publish-reason-clean'} onClick={() => setDialog('discard')}>{t('discard.button')}</Button>
        {reason ? <span id="publish-reason" className="sr-only">{t(`reason.${reason}`)}</span> : null}
        {dirty ? null : <span id="publish-reason-clean" className="sr-only">{t('reason.clean')}</span>}
        <p ref={lineRef} tabIndex={-1} className="text-sm text-fg-muted focus-visible:focus-ring">
          {publishedAt ? t('publishedAt', { date: new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeStyle: 'short', timeZone }).format(new Date(publishedAt)) }) : t('unpublished')}
        </p>
        <Switch id="site-show-signed-in" checked={showToSignedIn} disabled={settingBusy} onCheckedChange={changeSetting} label={t('showToSignedIn')} />
      </div>
      {dialog === 'publish' ? <PublishDialog onClose={() => setDialog(null)} onConfirm={publish}
        onCloseFocus={(e) => { if (focusLine.current) { focusLine.current = false; e.preventDefault(); lineRef.current?.focus(); } }} /> : null}
      {dialog === 'discard' ? <DiscardDialog onClose={() => setDialog(null)} onConfirm={discard} onError={() => toast({ title: t('discard.error'), tone: 'danger' })} /> : null}
    </>
  );
}
