'use client';
import { useTranslations } from 'next-intl';
import { useId, useState, type FormEvent } from 'react';
import { Button, Dialog, DialogContent, DialogFooter, Field, Input } from '@/components/ui';
import { toIsoOrNull, toLocalInput } from '@/lib/utils/datetime';

export function ScheduleDialog({ open, onOpenChange, onSubmit, initial }: { open: boolean; onOpenChange: (open: boolean) => void; onSubmit: (iso: string) => Promise<unknown>; initial: string | null }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('scheduleTitle')} description={t('scheduleBody')} closeLabel={tc('close')}>
        <ScheduleForm initial={initial} onSubmit={onSubmit} onClose={() => onOpenChange(false)} />
      </DialogContent>
    </Dialog>
  );
}

// El formulario se monta al abrir: su estado empieza siempre desde `initial`.
function ScheduleForm({ initial, onSubmit, onClose }: { initial: string | null; onSubmit: (iso: string) => Promise<unknown>; onClose: () => void }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const id = useId();
  const [value, setValue] = useState(toLocalInput(initial));
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const iso = toIsoOrNull(value);
    if (!iso || new Date(iso).getTime() <= Date.now()) { setError(t('scheduleInvalid')); return; }
    setPending(true);
    setError(null);
    try {
      await onSubmit(iso);
      onClose();
    } catch {
      // el menú ya avisó con un toast; el diálogo sigue abierto para reintentar
    } finally {
      setPending(false);
    }
  };
  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      <Field htmlFor={id} label={t('scheduleAt')} error={error ?? undefined} required requiredLabel={tc('required')}>
        <Input id={id} type="datetime-local" value={value} onChange={(e) => setValue(e.target.value)} invalid={Boolean(error)} />
      </Field>
      <DialogFooter className="mt-0">
        <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
        <Button type="submit" loading={pending}>{t('scheduleConfirm')}</Button>
      </DialogFooter>
    </form>
  );
}
