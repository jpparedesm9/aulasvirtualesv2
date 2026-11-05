'use client';
import { ChevronDown, Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useId, useState, type ReactNode } from 'react';
import { AlertDialog, AlertDialogContent, Card, DropdownMenuItem, InlineEditableText, useToast } from '@/components/ui';
import type { MaterialSectionDto } from '@/lib/api/types';
import type { MaterialActions } from '@/lib/material/hooks';
import { uploadForItem } from '@/lib/material/video-uploads';
import { cn } from '@/lib/utils/cn';
import { PublicationMenu } from './publication-menu';
import { Reveal } from './reveal';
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
  /** Sección desplegada; el contenido plegado queda `inert` (fuera del foco y del árbol accesible). */
  open: boolean;
  onOpenChange: (open: boolean) => void;
  children: ReactNode;
}

export function SectionPanel({ section, handle, moveButtons, actions, onError, readOnly, headerExtra, open, onOpenChange, children }: SectionPanelProps) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const [confirm, setConfirm] = useState(false);
  const panelId = useId();
  const titleId = useId();
  // Publicar la sección no publica sus ítems: si quedan en borrador, el aviso lo dice en vez de prometer que ya se ven.
  const draftItems = section.items.filter((it) => it.status !== 'PUBLISHED').length;
  return (
    // `unit-{id}`: destino de `?unit=` (el editor la despliega y la desplaza a la vista).
    <Card id={`unit-${section.id}`} padding="none" className="scroll-mt-6">
      <div className="group/section flex flex-wrap items-center gap-3 px-4 py-3">
        <button type="button" aria-expanded={open} aria-controls={panelId} aria-label={t('sectionToggle', { title: section.title })}
          onClick={() => onOpenChange(!open)}
          className="inline-flex size-8 shrink-0 items-center justify-center rounded-md text-fg-muted hover:bg-fill-subtle focus-visible:focus-ring">
          <ChevronDown aria-hidden strokeWidth={1.75} className={cn('size-icon transition-transform duration-200 motion-reduce:transition-none', open ? 'rotate-0' : '-rotate-90')} />
        </button>
        {readOnly ? null : handle}
        <h3 id={titleId} className="min-w-0 flex-1 text-base font-semibold tracking-tight">
          {readOnly ? section.title : (
            <InlineEditableText value={section.title} editLabel={t('rename', { title: section.title })} inputLabel={t('titleLabel')} savingLabel={t('saving')} errorLabel={t('renameFailed')}
              onSave={async (title) => { try { await actions.renameSection(section.id, title); } catch (e) { onError(e); throw e; } }} />
          )}
        </h3>
        {/* Sin ítems y desplegada no se resume: «Sin elementos» ya lo dice la propia lista y se duplicaría. Plegada, el resumen es la única pista. */}
        {section.items.length > 0 || !open ? (
          <span className="min-w-0 max-w-full shrink truncate text-xs text-fg-muted">
            {t('sectionSummary', { items: section.items.length })}{draftItems > 0 ? ` · ${t('sectionDrafts', { count: draftItems })}` : ''}
          </span>
        ) : null}
        <StatusBadge status={section.status} publishAt={section.publishAt} />
        {headerExtra}
        {readOnly ? null : (
          <>
            {moveButtons ? <Reveal scope="section">{moveButtons}</Reveal> : null}
            <PublicationMenu label={t('sectionActions', { title: section.title })} status={section.status} publishAt={section.publishAt}
              onChange={(status, at) => actions.setSectionPublication(section.id, status, at)} onError={onError}
              publishedMessage={draftItems > 0 ? t('toastSectionPublishedDrafts', { count: draftItems }) : undefined}>
              <DropdownMenuItem tone="danger" onSelect={() => setConfirm(true)}><Trash2 aria-hidden strokeWidth={1.75} />{tc('delete')}</DropdownMenuItem>
            </PublicationMenu>
          </>
        )}
      </div>
      <div id={panelId} role="region" aria-labelledby={titleId} inert={!open}
        className={cn('grid transition-[grid-template-rows] duration-200 ease-out motion-reduce:transition-none', open ? 'grid-rows-[1fr]' : 'grid-rows-[0fr]')}>
        <div className="min-h-0 overflow-hidden"><div className="px-3 py-2">{children}</div></div>
      </div>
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
