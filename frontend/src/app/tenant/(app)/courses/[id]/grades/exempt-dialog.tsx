'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Textarea } from '@/components/ui';
import { errorKey, fieldProblems } from '@/lib/gradebook/errors';
import { useExemptCell } from '@/lib/gradebook/hooks';
import type { GridCell, GridColumn, GridRow } from '@/lib/gradebook/types';

/** El motivo de exonerar va de 1 a 500 caracteres (spec frente E). */
export const MAX_REASON = 500;

/**
 * Exonerar una celda (cualquier ítem, también una tarea) con su motivo, o quitar la exoneración (sin motivo). Va con la versión de la celda
 * que se vio; la tarea se identifica por su id de actividad y el resto por la fila del ítem.
 */
export function ExemptDialog({ courseId, row, column, cell, open, onOpenChange, onDone }: {
  courseId: string; row: GridRow; column: GridColumn; cell: GridCell | undefined; open: boolean; onOpenChange: (o: boolean) => void; onDone: () => void;
}) {
  const t = useTranslations('gradebook');
  const tc = useTranslations('common');
  const exempting = cell?.state !== 'EXEMPT';
  const [reason, setReason] = useState('');
  const [invalid, setInvalid] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const mutation = useExemptCell(courseId);
  const names = { name: row.name, item: column.name };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const text = reason.trim();
    if (exempting && text.length === 0) { setInvalid(t('reasonRequired')); return; }
    if (exempting && [...text].length > MAX_REASON) { setInvalid(t('reasonTooLong', { max: MAX_REASON })); return; }
    setInvalid(null); setError(null);
    const target = column.source === 'ACTIVITY' ? { activityItemId: column.activityItemId ?? column.ref } : { itemId: column.itemId! };
    try {
      await mutation.mutateAsync({ ...target, userId: row.userId, exempt: exempting, ...(exempting ? { reason: text } : {}), version: cell?.version ?? 0 });
      onDone();
      onOpenChange(false);
    } catch (err) {
      const field = fieldProblems(err).find((p) => p.field === 'reason');
      if (field) setInvalid(t(field.reason === 'too_long' ? 'reasonTooLong' : 'reasonRequired', { max: MAX_REASON }));
      else setError(t(errorKey(err) as 'errors.generic'));
    }
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t(exempting ? 'exemptTitle' : 'unexemptTitle', names)} description={exempting ? t('exemptBody') : undefined} closeLabel={tc('close')}>
        <form onSubmit={submit} noValidate className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          {exempting ? (
            <Field htmlFor="gb-exempt-reason" label={t('reason')} error={invalid} help={t('reasonHelp', { max: MAX_REASON })}>
              <Textarea id="gb-exempt-reason" rows={3} maxLength={MAX_REASON} value={reason} invalid={!!invalid} onChange={(e) => { setReason(e.target.value); setInvalid(null); }} />
            </Field>
          ) : cell?.exemptReason ? <p className="text-sm text-fg-default">{t('reasonWas', { reason: cell.exemptReason })}</p> : null}
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button type="submit" loading={mutation.isPending}>{exempting ? t('exemptAction') : t('unexempt')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
