'use client';
import { Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState, type ReactNode } from 'react';
import { AlertDialog, AlertDialogContent, Card, DropdownMenuItem, InlineEditableText, useToast } from '@/components/ui';
import type { MaterialSectionDto } from '@/lib/api/types';
import type { MaterialActions } from '@/lib/material/hooks';
import { uploadForItem } from '@/lib/material/video-uploads';
import { PublicationMenu } from './publication-menu';
import { StatusBadge } from './status-badge';

export interface SectionPanelProps {
  section: MaterialSectionDto;
  /** Asa de arrastre de `SortableList` (`null` si no se puede reordenar). */
  handle: ReactNode;
  /** Botones «Subir/Bajar» de `SortableList`: alternativa de un solo clic o toque al arrastre (WCAG 2.5.7). */
  moveButtons?: ReactNode;
  actions: MaterialActions;
  onError: (e: unknown) => void;
  /** Sin permiso de edición: solo título y estado, sin ningún control. */
  readOnly?: boolean;
  headerExtra?: ReactNode;
  children: ReactNode;
}

export function SectionPanel({ section, handle, moveButtons, actions, onError, readOnly, headerExtra, children }: SectionPanelProps) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const [confirm, setConfirm] = useState(false);
  // Publicar la sección no publica sus ítems: si quedan en borrador, el aviso lo dice en vez de prometer que ya se ven.
  const draftItems = section.items.filter((it) => it.status !== 'PUBLISHED').length;
  return (
    <Card padding="none">
      <div className="flex flex-wrap items-center gap-4 border-b border-border-subtle px-5 py-4">
        {readOnly ? null : handle}
        <h3 className="min-w-0 flex-1 text-base font-semibold tracking-tight">
          {readOnly ? section.title : (
            <InlineEditableText value={section.title} editLabel={t('rename', { title: section.title })} inputLabel={t('titleLabel')} savingLabel={t('saving')} errorLabel={t('renameFailed')}
              onSave={async (title) => { try { await actions.renameSection(section.id, title); } catch (e) { onError(e); throw e; } }} />
          )}
        </h3>
        <StatusBadge status={section.status} publishAt={section.publishAt} />
        {headerExtra}
        {readOnly ? null : (
          <>
            {moveButtons}
            <PublicationMenu label={t('sectionActions', { title: section.title })} status={section.status} publishAt={section.publishAt}
              onChange={(status, at) => actions.setSectionPublication(section.id, status, at)} onError={onError}
              publishedMessage={draftItems > 0 ? t('toastSectionPublishedDrafts', { count: draftItems }) : undefined}>
              <DropdownMenuItem tone="danger" onSelect={() => setConfirm(true)}><Trash2 aria-hidden strokeWidth={1.75} />{tc('delete')}</DropdownMenuItem>
            </PublicationMenu>
          </>
        )}
      </div>
      <div className="px-5 py-4">{children}</div>
      {readOnly ? null : (
        <AlertDialog open={confirm} onOpenChange={setConfirm}>
          <AlertDialogContent tone="danger" title={t('deleteSectionConfirm', { title: section.title })}
            description={t('deleteSectionBody', { count: section.items.length })} confirmLabel={tc('delete')} cancelLabel={tc('cancel')} onError={onError}
            onConfirm={async () => { await actions.deleteSection(section.id);
              for (const it of section.items) uploadForItem(it.id)?.cancel();   // se detienen las subidas de los ítems ya borrados
              setConfirm(false); toast({ title: t('deleted'), tone: 'success' }); }} />
        </AlertDialog>
      )}
    </Card>
  );
}
