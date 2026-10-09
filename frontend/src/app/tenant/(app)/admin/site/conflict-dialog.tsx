'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Button, Dialog, DialogContent, DialogFooter, FormMessage } from '@/components/ui';
import type { SiteHomeAdmin } from '@/lib/site/types';
import { fetchHome } from './home-api';

type Choice = 'reload' | 'overwrite';

/**
 * Otra sesión guardó el borrador: nunca se pisa en silencio. «Recargar» descarta lo local y trae el servidor (`onReload` recibe la vista
 * nueva; si hay cambios locales sin guardar pide una segunda confirmación); «Sobrescribir» mantiene lo local sobre la versión actual del
 * servidor (`onOverwrite` recibe esa versión). Cancelar deja seguir editando con el autoguardado en pausa.
 */
export function ConflictDialog({ onCancel, onReload, onOverwrite, hasLocalEdits }: {
  onCancel: () => void; onReload: (current: SiteHomeAdmin) => void; onOverwrite: (currentVersion: number) => void; hasLocalEdits: () => boolean;
}) {
  const t = useTranslations('admin.site.conflict');
  const tc = useTranslations('common');
  const [busy, setBusy] = useState<Choice | null>(null);
  const [failed, setFailed] = useState(false);
  const [confirming, setConfirming] = useState(false);
  const run = async (choice: Choice, action: () => Promise<void>) => {
    setBusy(choice);
    setFailed(false);
    try { await action(); } catch { setFailed(true); } finally { setBusy(null); }
  };
  const reload = () => run('reload', async () => onReload(await fetchHome()));
  return (
    <Dialog open onOpenChange={(open) => { if (!open && busy === null) onCancel(); }}>
      <DialogContent title={t('title')} description={t('description')} closeLabel={tc('close')}>
        {confirming ? <FormMessage tone="error" role="alert">{t('reloadConfirm')}</FormMessage> : null}
        {failed ? <FormMessage tone="error" role="alert">{t('error')}</FormMessage> : null}
        <DialogFooter className="flex-wrap">
          {confirming ? (
            <>
              <Button variant="secondary" disabled={busy !== null} onClick={() => setConfirming(false)}>{t('back')}</Button>
              <Button variant="danger" loading={busy === 'reload'} onClick={reload}>{t('reloadConfirmYes')}</Button>
            </>
          ) : (
            <>
              <Button variant="secondary" disabled={busy !== null} onClick={onCancel}>{tc('cancel')}</Button>
              <Button variant="danger" loading={busy === 'overwrite'} disabled={busy === 'reload'} onClick={() => run('overwrite', async () => onOverwrite((await fetchHome()).draftVersion))}>{t('overwrite')}</Button>
              <Button loading={busy === 'reload'} disabled={busy === 'overwrite'} onClick={() => (hasLocalEdits() ? setConfirming(true) : reload())}>{t('reload')}</Button>
            </>
          )}
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
