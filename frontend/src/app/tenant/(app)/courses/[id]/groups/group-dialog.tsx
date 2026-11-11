'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Input, Textarea, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { groupErrorMessage } from '@/lib/groups/errors';
import { useCreateGroup, useUpdateGroup } from '@/lib/groups/hooks';
import type { GroupDto } from '@/lib/groups/types';

export interface GroupDialogProps { courseId: string; /** `null`: crear. */ group: GroupDto | null; onClose: () => void }

/** Crea o edita un paralelo. Los nombres e identificadores repetidos se señalan junto a su campo. */
export function GroupDialog({ courseId, group, onClose }: GroupDialogProps) {
  const t = useTranslations('groups');
  const te = useTranslations('groups.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const create = useCreateGroup(courseId);
  const update = useUpdateGroup(courseId);
  const [name, setName] = useState(group?.name ?? '');
  const [idNumber, setIdNumber] = useState(group?.idNumber ?? '');
  const [description, setDescription] = useState(group?.description ?? '');
  const [fieldErrors, setFieldErrors] = useState<{ name?: string; idNumber?: string }>({});
  const [error, setError] = useState<string | null>(null);
  const pending = create.isPending || update.isPending;

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    const trimmed = name.trim();
    if (!trimmed) { setFieldErrors({ name: tc('required') }); return; }
    setFieldErrors({}); setError(null);
    const input = { name: trimmed, idNumber: idNumber.trim() || null, description: description.trim() };
    try {
      if (group) await update.mutateAsync({ groupId: group.id, input }); else await create.mutateAsync(input);
      toast({ title: t('saved'), tone: 'success' });
      onClose();
    } catch (e) {
      const code = isApiError(e) ? e.code : null;
      if (code === 'GROUP_NAME_TAKEN') setFieldErrors({ name: groupErrorMessage(e, te, te('generic')) });
      else if (code === 'GROUP_ID_NUMBER_TAKEN') setFieldErrors({ idNumber: groupErrorMessage(e, te, te('generic')) });
      else setError(groupErrorMessage(e, te, te('generic')));
    }
  };

  return (
    <Dialog open onOpenChange={(o) => { if (!o) onClose(); }}>
      <DialogContent title={group ? t('editTitle') : t('createTitle')} closeLabel={tc('close')} className="max-h-[calc(100dvh-2rem)] overflow-y-auto">
        <form onSubmit={submit} noValidate className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <Field htmlFor="grp-name" label={t('fieldName')} required requiredLabel={tc('required')} error={fieldErrors.name}>
            <Input id="grp-name" value={name} onChange={(e) => setName(e.target.value)} maxLength={120} autoComplete="off" />
          </Field>
          <Field htmlFor="grp-id" label={t('fieldIdNumber')} help={t('idNumberHelp')} error={fieldErrors.idNumber}>
            <Input id="grp-id" value={idNumber} onChange={(e) => setIdNumber(e.target.value)} maxLength={100} autoComplete="off" />
          </Field>
          <Field htmlFor="grp-desc" label={t('fieldDescription')}>
            <Textarea id="grp-desc" value={description} onChange={(e) => setDescription(e.target.value)} />
          </Field>
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
            <Button type="submit" loading={pending}>{group ? tc('save') : tc('create')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
