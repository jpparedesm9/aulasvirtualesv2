'use client';
import { useTranslations } from 'next-intl';
import { useId, useRef, useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Input, Textarea } from '@/components/ui';
import { designerApi } from '@/lib/designer/api';
import { designKey, useAddSource } from '@/lib/designer/hooks';
import type { DesignDraft } from '@/lib/designer/types';
import { useQueryClient, type UseMutationResult } from '@tanstack/react-query';
import { SOURCE_BODY_MAX, SOURCE_TITLE_MAX } from '@/lib/designer/types';
import { isApiError } from '@/lib/api/problem';
import { materialErrorMessage } from '@/lib/material/errors';

/**
 * File: paste-text-dialog.tsx
 *
 * Dialog of the "Paste text" source of the class designer: a title and a text, saved on the server right away.
 */

/** Interface: PasteTextDialogProps - What the sources field hands to the dialog. */
export interface PasteTextDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  sectionId: string;
}

/**
 * Function: PasteTextDialog
 *
 * Controlled dialog. The form lives inside the content, so closing the dialog unmounts it and the next opening starts empty.
 * While the source is being saved the dialog cannot be dismissed (Escape, the close button and Cancel are ignored).
 * Focus goes back to whoever opened it (the "Paste text" button) through the shared dialog focus return.
 */
export function PasteTextDialog({ open, onOpenChange, sectionId }: PasteTextDialogProps) {
  const t = useTranslations('designer.sources');
  const tc = useTranslations('common');
  const add = useAddSource(sectionId);
  return (
    <Dialog open={open} onOpenChange={(next) => { if (next || !add.isPending) onOpenChange(next); }}>
      <DialogContent title={t('dialogTitle')} description={t('dialogBody')} closeLabel={tc('close')}>
        <PasteForm add={add} sectionId={sectionId} onClose={() => onOpenChange(false)} />
      </DialogContent>
    </Dialog>
  );
}

/** Type: FormErrors - Inline errors of the form (a missing title or text). */
type FormErrors = { title?: boolean; body?: boolean };

function PasteForm({ add, sectionId, onClose }: { add: UseMutationResult<DesignDraft, Error, { title: string; body: string }>; sectionId: string; onClose: () => void }) {
  const qc = useQueryClient();
  const t = useTranslations('designer.sources');
  const tc = useTranslations('common');
  const tm = useTranslations('material');
  const te = useTranslations('errors');
  const uid = useId();
  const titleRef = useRef<HTMLInputElement>(null);
  const bodyRef = useRef<HTMLTextAreaElement>(null);
  const [title, setTitle] = useState('');
  const [body, setBody] = useState('');
  const [errors, setErrors] = useState<FormErrors>({});
  const [serverError, setServerError] = useState<string | null>(null);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const found: FormErrors = { title: !title.trim() || undefined, body: !body.trim() || undefined };
    setErrors(found);
    if (found.title) { titleRef.current?.focus(); return; }
    if (found.body) { bodyRef.current?.focus(); return; }
    setServerError(null);
    try {
      await add.mutateAsync({ title: title.trim(), body: body.trim() });
      onClose();
    } catch (err) {
      if (isApiError(err) && (err.status === 404 || (err.code === 'VALIDATION' && err.problem?.field === 'sources'))) {
        // The list on screen is stale (a source was added from another tab, or the draft is gone): re-read it from the server.
        void designerApi.get(sectionId).then((fresh) => qc.setQueryData(designKey(sectionId), fresh)).catch(() => undefined);
      }
      setServerError(isApiError(err) && err.code === 'VALIDATION' && err.problem?.field === 'sources'
        ? t('limit')
        : materialErrorMessage(err, tm, te('generic')));
    }
  };

  return (
    <form onSubmit={(e) => void submit(e)} noValidate className="grid gap-7">
      <Field htmlFor={`${uid}-title`} label={t('titleLabel')} required requiredLabel={tc('required')} error={errors.title ? t('titleRequired') : undefined}>
        <Input ref={titleRef} id={`${uid}-title`} autoComplete="off" maxLength={SOURCE_TITLE_MAX} value={title}
          onChange={(e) => { setTitle(e.target.value); if (e.target.value.trim()) setErrors((p) => ({ ...p, title: undefined })); }} />
      </Field>
      <Field htmlFor={`${uid}-body`} label={t('bodyLabel')} required requiredLabel={tc('required')} error={errors.body ? t('bodyRequired') : undefined}
        help={t('bodyCount', { count: body.length, max: SOURCE_BODY_MAX })}>
        <Textarea ref={bodyRef} id={`${uid}-body`} rows={8} maxLength={SOURCE_BODY_MAX} value={body}
          onChange={(e) => { setBody(e.target.value); if (e.target.value.trim()) setErrors((p) => ({ ...p, body: undefined })); }} />
      </Field>
      {serverError ? <Alert tone="danger">{serverError}</Alert> : null}
      <DialogFooter className="mt-0">
        <Button variant="secondary" disabled={add.isPending} onClick={onClose}>{tc('cancel')}</Button>
        <Button type="submit" loading={add.isPending}>{t('add')}</Button>
      </DialogFooter>
    </form>
  );
}
