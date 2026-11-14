'use client';
import { ClipboardCheck, FileUp, Link2, ListChecks, MessagesSquare, Plus, Video } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useRef, useState } from 'react';
import { Button, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger } from '@/components/ui';
import type { ItemBlock, MaterialSectionDto } from '@/lib/api/types';
import type { MaterialActions } from '@/lib/material/hooks';
import { useRevealSection } from './section-fold-context';
import { LazyAddAssignmentDialog, LazyAddFileDialog, LazyAddForumDialog, LazyAddLinkDialog, LazyAddQuizDialog } from './lazy';

type DialogKind = 'file' | 'video' | 'link' | 'forum' | 'assignment' | 'quiz';
const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

export interface AddMenuProps {
  courseId: string;
  section: MaterialSectionDto;
  /** Apartado donde se crea lo agregado: el de la lista del apartado o, en la cabecera de la unidad, Recursos. */
  block: ItemBlock;
  actions: MaterialActions;
  /** Nombre accesible del botón; por defecto «Agregar a «unidad»» (el de la cabecera). */
  label?: string;
}

/** Menú «Agregar» de una unidad o de uno de sus apartados (spec §6.1). Los diálogos se montan al abrirlos por primera vez. */
export function AddMenu({ courseId, section, block, actions, label }: AddMenuProps) {
  const t = useTranslations('material');
  const trigger = useRef<HTMLButtonElement>(null);
  const [dialog, setDialog] = useState<DialogKind | null>(null);
  const [mounted, setMounted] = useState({ file: false, video: false, link: false, forum: false, assignment: false, quiz: false });
  const reveal = useRevealSection();
  const show = (kind: DialogKind) => { reveal(section.id); setMounted((m) => ({ ...m, [kind]: true })); setDialog(kind); };
  const back = (e: Event) => { e.preventDefault(); trigger.current?.focus(); };
  return (
    <>
      <DropdownMenu>
        <DropdownMenuTrigger asChild>
          <Button ref={trigger} variant="secondary" size="sm" aria-label={label ?? t('addMenuLabel', { section: section.title })} leading={<Plus {...ICON} />}>{t('add')}</Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end">
          <DropdownMenuItem onSelect={() => show('file')}><FileUp {...ICON} />{t('addFile')}</DropdownMenuItem>
          <DropdownMenuItem onSelect={() => show('video')}><Video {...ICON} />{t('addVideo')}</DropdownMenuItem>
          <DropdownMenuItem onSelect={() => show('link')}><Link2 {...ICON} />{t('addLink')}</DropdownMenuItem>
          <DropdownMenuItem onSelect={() => show('forum')}><MessagesSquare {...ICON} />{t('addForum')}</DropdownMenuItem>
          <DropdownMenuItem onSelect={() => show('assignment')}><ClipboardCheck {...ICON} />{t('addAssignment')}</DropdownMenuItem>
          <DropdownMenuItem onSelect={() => show('quiz')}><ListChecks {...ICON} />{t('addQuiz')}</DropdownMenuItem>
        </DropdownMenuContent>
      </DropdownMenu>
      {/* Los diálogos se abren desde un ítem de menú sin disparador propio: el foco vuelve explícitamente a «Agregar» (WCAG 2.4.3). */}
      {mounted.file ? <LazyAddFileDialog open={dialog === 'file'} onOpenChange={(o) => setDialog(o ? 'file' : null)} courseId={courseId} sectionId={section.id} block={block} actions={actions} onCloseAutoFocus={back} /> : null}
      {mounted.video ? <LazyAddFileDialog mode="video" open={dialog === 'video'} onOpenChange={(o) => setDialog(o ? 'video' : null)} courseId={courseId} sectionId={section.id} block={block} actions={actions} onCloseAutoFocus={back} /> : null}
      {mounted.link ? <LazyAddLinkDialog open={dialog === 'link'} onOpenChange={(o) => setDialog(o ? 'link' : null)} sectionId={section.id} block={block} actions={actions} onCloseAutoFocus={back} /> : null}
      {mounted.forum ? <LazyAddForumDialog open={dialog === 'forum'} onOpenChange={(o) => setDialog(o ? 'forum' : null)} courseId={courseId} sectionId={section.id} block={block} onCloseAutoFocus={back} /> : null}
      {mounted.assignment ? <LazyAddAssignmentDialog open={dialog === 'assignment'} onOpenChange={(o) => setDialog(o ? 'assignment' : null)} courseId={courseId} sectionId={section.id} block={block} onCloseAutoFocus={back} /> : null}
      {/* Desde la cabecera de la unidad (sin `label`) el cuestionario propone «Evaluación»; desde un apartado, ese apartado. */}
      {mounted.quiz ? <LazyAddQuizDialog open={dialog === 'quiz'} onOpenChange={(o) => setDialog(o ? 'quiz' : null)} courseId={courseId} sectionId={section.id} block={label ? block : undefined} onCloseAutoFocus={back} /> : null}
    </>
  );
}
