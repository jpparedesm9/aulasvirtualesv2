'use client';
import { useTranslations } from 'next-intl';
import { useId, useState, type FormEvent } from 'react';
import { Button, Dialog, DialogContent, DialogFooter, Field, Input, useToast } from '@/components/ui';
import { materialErrorMessage } from '@/lib/material/errors';
import { classifyUrl } from '@/lib/material/files';
import type { ItemBlock } from '@/lib/api/types';
import type { MaterialActions } from '@/lib/material/hooks';

/** `block`: apartado donde se crea (el del menú «Agregar» que lo abrió); ausente = el que decide el backend. */
export function AddLinkDialog({ open, onOpenChange, sectionId, block, actions, onCloseAutoFocus }: { open: boolean; onOpenChange: (open: boolean) => void; sectionId: string; block?: ItemBlock; actions: MaterialActions; onCloseAutoFocus?: (e: Event) => void }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('linkTitle')} description={t('linkBody')} closeLabel={tc('close')} onCloseAutoFocus={onCloseAutoFocus}>
        <LinkForm sectionId={sectionId} block={block} actions={actions} onClose={() => onOpenChange(false)} />
      </DialogContent>
    </Dialog>
  );
}

function LinkForm({ sectionId, block, actions, onClose }: { sectionId: string; block?: ItemBlock; actions: MaterialActions; onClose: () => void }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const urlId = useId();
  const titleId = useId();
  const [url, setUrl] = useState('');
  const [title, setTitle] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const kind = url.trim() ? classifyUrl(url) : null;

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (kind === null || kind === 'invalid') { setError(t('linkInvalid')); return; }
    setPending(true);
    setError(null);
    try {
      const name = title.trim() || undefined;
      if (kind === 'youtube') await actions.createYouTube(sectionId, url.trim(), name, block);
      else await actions.createLink(sectionId, url.trim(), name, block);
      toast({ title: t('created'), tone: 'success' });
      onClose();
    } catch (err) {
      setError(materialErrorMessage(err, t, te('generic')));
    } finally {
      setPending(false);
    }
  };

  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      <Field htmlFor={urlId} label={t('linkUrl')} error={error ?? undefined} required requiredLabel={tc('required')}
        help={kind === 'youtube' || kind === 'link' ? <span aria-live="polite">{kind === 'youtube' ? t('linkDetectedYouTube') : t('linkDetectedLink')}</span> : undefined}>
        <Input id={urlId} type="url" inputMode="url" autoComplete="off" value={url} onChange={(e) => { setUrl(e.target.value); setError(null); }} invalid={Boolean(error)} />
      </Field>
      <Field htmlFor={titleId} label={t('titleLabel')} help={t('titleHelp')}>
        <Input id={titleId} value={title} maxLength={255} onChange={(e) => setTitle(e.target.value)} />
      </Field>
      <DialogFooter className="mt-0">
        <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
        <Button type="submit" loading={pending}>{t('add')}</Button>
      </DialogFooter>
    </form>
  );
}
