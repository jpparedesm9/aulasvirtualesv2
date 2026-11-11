'use client';
import { useTranslations } from 'next-intl';
import { AlertDialog, AlertDialogContent, useToast } from '@/components/ui';
import { groupErrorMessage } from '@/lib/groups/errors';
import { useDeleteGroup } from '@/lib/groups/hooks';
import type { GroupDto } from '@/lib/groups/types';

export interface DeleteGroupDialogProps { courseId: string; group: GroupDto; onClose: () => void; onDeleted: (groupId: string) => void }

/** Confirmación de borrado: dice cuántos miembros pierden el paralelo y que sus eventos pasan a verlos todos. */
export function DeleteGroupDialog({ courseId, group, onClose, onDeleted }: DeleteGroupDialogProps) {
  const t = useTranslations('groups');
  const te = useTranslations('groups.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const remove = useDeleteGroup(courseId);
  return (
    <AlertDialog open onOpenChange={(o) => { if (!o) onClose(); }}>
      <AlertDialogContent title={t('deleteTitle', { name: group.name })} confirmLabel={tc('delete')} cancelLabel={tc('cancel')} tone="danger"
        description={<><span className="block">{t('deleteBody', { count: group.students + group.teachers })}</span><span className="mt-3 block">{t('deleteEvents')}</span></>}
        onConfirm={async () => { await remove.mutateAsync(group.id); toast({ title: t('deleted'), tone: 'success' }); onDeleted(group.id); onClose(); }}
        onError={(e) => toast({ title: groupErrorMessage(e, te, te('generic')), tone: 'danger' })} />
    </AlertDialog>
  );
}
