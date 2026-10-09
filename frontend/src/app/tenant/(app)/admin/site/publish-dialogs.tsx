'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { AlertDialog, AlertDialogContent, Button, Dialog, DialogContent, DialogFooter, Field, FormMessage, Textarea } from '@/components/ui';

export const MAX_NOTE = 200;

/** Diálogo de publicación con nota opcional. `onConfirm` lanza un `Error` con el texto a mostrar si no se pudo publicar. */
export function PublishDialog({ onClose, onConfirm, onCloseFocus }: { onClose: () => void; onConfirm: (note: string) => Promise<void>; onCloseFocus: (e: Event) => void }) {
  const t = useTranslations('admin.site.publish');
  const tc = useTranslations('common');
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try { await onConfirm(note.trim()); } catch (err) { setError(err instanceof Error ? err.message : t('error')); } finally { setBusy(false); }
  };
  return (
    <Dialog open onOpenChange={(open) => { if (!open && !busy) onClose(); }}>
      <DialogContent title={t('dialog.title')} description={t('dialog.description')} closeLabel={tc('close')} onCloseAutoFocus={onCloseFocus}>
        <form onSubmit={submit} className="grid gap-6">
          <Field htmlFor="publish-note" label={t('dialog.note')} help={t('dialog.noteHint', { max: MAX_NOTE })}>
            <Textarea id="publish-note" value={note} maxLength={MAX_NOTE} onChange={(e) => setNote(e.target.value)} />
          </Field>
          {error ? <FormMessage tone="error" role="alert">{error}</FormMessage> : null}
          <DialogFooter>
            <Button variant="secondary" disabled={busy} onClick={onClose}>{tc('cancel')}</Button>
            <Button type="submit" loading={busy}>{t('dialog.confirm')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}

/** Confirmación de «Descartar cambios». Si `onConfirm` falla, el diálogo sigue abierto y se avisa por `onError`. */
export function DiscardDialog({ onClose, onConfirm, onError }: { onClose: () => void; onConfirm: () => Promise<void>; onError: (error: unknown) => void }) {
  const t = useTranslations('admin.site.publish.discard');
  const tc = useTranslations('common');
  return (
    <AlertDialog open onOpenChange={(open) => { if (!open) onClose(); }}>
      <AlertDialogContent title={t('title')} description={t('description')} confirmLabel={t('confirm')} cancelLabel={tc('cancel')} tone="danger" onConfirm={onConfirm} onError={onError} />
    </AlertDialog>
  );
}

/** Salir de la página con cambios que no están en el servidor. «Seguir editando» es la opción por defecto (Radix enfoca Cancelar). */
export function LeaveDialog({ onStay, onLeave }: { onStay: () => void; onLeave: () => Promise<void> | void }) {
  const t = useTranslations('admin.site.leave');
  return (
    <AlertDialog open onOpenChange={(open) => { if (!open) onStay(); }}>
      <AlertDialogContent title={t('title')} description={t('description')} confirmLabel={t('confirm')} cancelLabel={t('cancel')} tone="danger" onConfirm={onLeave} />
    </AlertDialog>
  );
}
