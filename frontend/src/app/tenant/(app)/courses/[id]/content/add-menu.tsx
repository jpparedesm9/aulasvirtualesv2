'use client';
import { FileUp, Link2, MessagesSquare, Plus } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useRef, useState } from 'react';
import { Button, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger } from '@/components/ui';
import type { MaterialSectionDto } from '@/lib/api/types';
import type { MaterialActions } from '@/lib/material/hooks';
import { useRevealSection } from './section-fold-context';
import { LazyAddFileDialog, LazyAddForumDialog, LazyAddLinkDialog } from './lazy';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/** Un solo botón «Agregar» por sección (spec §6). Los diálogos se montan al abrirlos por primera vez. */
export function AddMenu({ courseId, section, actions }: { courseId: string; section: MaterialSectionDto; actions: MaterialActions }) {
  const t = useTranslations('material');
  const trigger = useRef<HTMLButtonElement>(null);
  const [dialog, setDialog] = useState<'file' | 'link' | 'forum' | null>(null);
  const [mounted, setMounted] = useState({ file: false, link: false, forum: false });
  const reveal = useRevealSection();
  const show = (kind: 'file' | 'link' | 'forum') => { reveal(section.id); setMounted((m) => ({ ...m, [kind]: true })); setDialog(kind); };
  const back = (e: Event) => { e.preventDefault(); trigger.current?.focus(); };
  return (
    <>
      <DropdownMenu>
        <DropdownMenuTrigger asChild>
          <Button ref={trigger} variant="secondary" size="sm" aria-label={t('addMenuLabel', { section: section.title })} leading={<Plus {...ICON} />}>{t('add')}</Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end">
          <DropdownMenuItem onSelect={() => show('file')}><FileUp {...ICON} />{t('addFile')}</DropdownMenuItem>
          <DropdownMenuItem onSelect={() => show('link')}><Link2 {...ICON} />{t('addLink')}</DropdownMenuItem>
          <DropdownMenuItem onSelect={() => show('forum')}><MessagesSquare {...ICON} />{t('addForum')}</DropdownMenuItem>
        </DropdownMenuContent>
      </DropdownMenu>
      {/* Los diálogos se abren desde un ítem de menú sin disparador propio: el foco vuelve explícitamente a «Agregar» (WCAG 2.4.3). */}
      {mounted.file ? <LazyAddFileDialog open={dialog === 'file'} onOpenChange={(o) => setDialog(o ? 'file' : null)} courseId={courseId} sectionId={section.id} actions={actions} onCloseAutoFocus={back} /> : null}
      {mounted.link ? <LazyAddLinkDialog open={dialog === 'link'} onOpenChange={(o) => setDialog(o ? 'link' : null)} sectionId={section.id} actions={actions} onCloseAutoFocus={back} /> : null}
      {mounted.forum ? <LazyAddForumDialog open={dialog === 'forum'} onOpenChange={(o) => setDialog(o ? 'forum' : null)} courseId={courseId} sectionId={section.id} onCloseAutoFocus={back} /> : null}
    </>
  );
}
