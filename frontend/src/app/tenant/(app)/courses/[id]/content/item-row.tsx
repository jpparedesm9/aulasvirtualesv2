'use client';
import { FolderInput, Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState, type ReactNode } from 'react';
import { AlertDialog, AlertDialogContent, Badge, DropdownMenuItem, InlineEditableText, useToast } from '@/components/ui';
import type { MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import type { MaterialActions } from '@/lib/material/hooks';
import { itemMeta, KindIcon } from './item-meta';
import { PublicationMenu } from './publication-menu';
import { StatusBadge } from './status-badge';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

export interface ItemRowProps {
  item: MaterialItemDto;
  sections: MaterialSectionDto[];
  /** Asa de arrastre y botones Subir/Bajar de `SortableList` (`null` si no se puede reordenar). */
  handle: ReactNode;
  moveButtons?: ReactNode;
  actions: MaterialActions;
  onError: (e: unknown) => void;
  /** Sin permiso de edición: solo icono, título (texto) y datos, sin ningún control. */
  readOnly?: boolean;
}

export function ItemRow({ item, sections, handle, moveButtons, actions, onError, readOnly }: ItemRowProps) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const [confirm, setConfirm] = useState(false);
  const hiddenBySection = item.status === 'PUBLISHED' && !item.visibleToStudents;
  return (
    <div className="flex flex-wrap items-center gap-4 rounded-lg px-3 py-3 transition-colors duration-150 hover:bg-fill-subtle">
      {readOnly ? null : handle}
      <KindIcon kind={item.kind} />
      <div className="grid min-w-0 flex-1 gap-1">
        {readOnly ? <span className="truncate text-sm font-medium">{item.title}</span> : (
          <InlineEditableText value={item.title} editLabel={t('rename', { title: item.title })} inputLabel={t('titleLabel')} savingLabel={t('saving')} errorLabel={t('renameFailed')} textClassName="text-sm font-medium"
            onSave={async (title) => { try { await actions.renameItem(item.id, title); } catch (e) { onError(e); throw e; } }} />
        )}
        <span className="truncate text-xs text-fg-muted">{itemMeta(item)}</span>
      </div>
      {readOnly ? null : (
        <>
          <StatusBadge status={item.status} publishAt={item.publishAt} />
          {hiddenBySection ? <Badge tone="warning">{t('hiddenBySection')}</Badge> : null}
          {moveButtons}
          <PublicationMenu label={t('itemActions', { title: item.title })} status={item.status} publishAt={item.publishAt}
            onChange={(status, at) => actions.setItemPublication(item.id, status, at)} onError={onError}>
            {sections.filter((s) => s.id !== item.sectionId).map((s) => (
              <DropdownMenuItem key={s.id} onSelect={() => { actions.moveItem(item.id, s.id, s.items.length).catch(onError); }}>
                <FolderInput {...ICON} />{t('moveTo', { section: s.title })}
              </DropdownMenuItem>
            ))}
            <DropdownMenuItem tone="danger" onSelect={() => setConfirm(true)}><Trash2 {...ICON} />{tc('delete')}</DropdownMenuItem>
          </PublicationMenu>
          <AlertDialog open={confirm} onOpenChange={setConfirm}>
            <AlertDialogContent tone="danger" title={t('deleteItemConfirm', { title: item.title })} description={t('deleteItemBody')}
              confirmLabel={tc('delete')} cancelLabel={tc('cancel')} onError={onError}
              onConfirm={async () => { await actions.deleteItem(item.id); setConfirm(false); toast({ title: t('deleted'), tone: 'success' }); }} />
          </AlertDialog>
        </>
      )}
    </div>
  );
}
