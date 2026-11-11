'use client';
import { useTranslations } from 'next-intl';
import { AlertDialog, AlertDialogContent, useToast } from '@/components/ui';
import { groupErrorMessage } from '@/lib/groups/errors';
import { useDeleteGroup, useGroups } from '@/lib/groups/hooks';

export interface DeleteGroupDialogProps {
  courseId: string; groupId: string;
  /** `deleted`: el paralelo se borró (la fila que abrió el diálogo ya no existe). */
  onClose: (deleted?: boolean) => void;
  /** Se avisa en cuanto el servidor lo borra, antes de refrescar las listas. */
  onDeleted: (groupId: string) => void;
}

/** Confirmación de borrado: dice cuántos miembros pierden el paralelo (según la lista al día) y que sus eventos pasan a verlos todos. */
export function DeleteGroupDialog({ courseId, groupId, onClose, onDeleted }: DeleteGroupDialogProps) {
  const t = useTranslations('groups');
  const te = useTranslations('groups.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const { data: groups } = useGroups(courseId);
  const remove = useDeleteGroup(courseId, onDeleted);
  const group = groups?.find((g) => g.id === groupId);
  if (!group) return null;
  return (
    <AlertDialog open onOpenChange={(o) => { if (!o) onClose(); }}>
      <AlertDialogContent title={t('deleteTitle', { name: group.name })} confirmLabel={tc('delete')} cancelLabel={tc('cancel')} tone="danger"
        description={<><span className="block">{t('deleteBody', { count: group.students + group.teachers })}</span><span className="mt-3 block">{t('deleteEvents')}</span></>}
        onConfirm={async () => { await remove.mutateAsync(group.id); toast({ title: t('deleted'), tone: 'success' }); onClose(true); }}
        onError={(e) => toast({ title: groupErrorMessage(e, te, te('generic')), tone: 'danger' })} />
    </AlertDialog>
  );
}
