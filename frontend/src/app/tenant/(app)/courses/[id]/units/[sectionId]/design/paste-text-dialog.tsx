'use client';
import { useTranslations } from 'next-intl';
import { useId, useRef, useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Input, Textarea } from '@/components/ui';
import { useAddSource } from '@/lib/designer/hooks';
import { SOURCE_BODY_MAX, SOURCE_TITLE_MAX } from '@/lib/designer/types';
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
 * Focus goes back to whoever opened it (the "Paste text" button) through the shared dialog focus return.
 */
export function PasteTextDialog({ open, onOpenChange, sectionId }: PasteTextDialogProps) {
  const t = useTranslations('designer.sources');
  const tc = useTranslations('common');
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('dialogTitle')} description={t('dialogBody')} closeLabel={tc('close')}>
        <PasteForm sectionId={sectionId} onClose={() => onOpenChange(false)} />
      </DialogContent>
    </Dialog>
  );
}

/** Type: FormErrors - Inline errors of the form (a missing title or text). */
type FormErrors = { title?: boolean; body?: boolean };

function PasteForm({ sectionId, onClose }: { sectionId: string; onClose: () => void }) {
  const t = useTranslations('designer.sources');
  const tc = useTranslations('common');
  const tm = useTranslations('material');
  const te = useTranslations('errors');
  const add = useAddSource(sectionId);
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
      setServerError(materialErrorMessage(err, tm, te('generic')));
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
        <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
        <Button type="submit" loading={add.isPending}>{t('add')}</Button>
      </DialogFooter>
    </form>
  );
}
