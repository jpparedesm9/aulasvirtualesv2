'use client';
import { FileUp, Link2, Plus } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Button, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger } from '@/components/ui';
import type { MaterialSectionDto } from '@/lib/api/types';
import type { MaterialActions } from '@/lib/material/hooks';
import { LazyAddFileDialog, LazyAddLinkDialog } from './lazy';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/** Un solo botón «Agregar» por sección (spec §6). Los diálogos se montan al abrirlos por primera vez. */
export function AddMenu({ courseId, section, actions }: { courseId: string; section: MaterialSectionDto; actions: MaterialActions }) {
  const t = useTranslations('material');
  const [dialog, setDialog] = useState<'file' | 'link' | null>(null);
  const [mounted, setMounted] = useState({ file: false, link: false });
  const show = (kind: 'file' | 'link') => { setMounted((m) => ({ ...m, [kind]: true })); setDialog(kind); };
  return (
    <>
      <DropdownMenu>
        <DropdownMenuTrigger asChild>
          <Button variant="secondary" size="sm" aria-label={t('addMenuLabel', { section: section.title })} leading={<Plus {...ICON} />}>{t('add')}</Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end">
          <DropdownMenuItem onSelect={() => show('file')}><FileUp {...ICON} />{t('addFile')}</DropdownMenuItem>
          <DropdownMenuItem onSelect={() => show('link')}><Link2 {...ICON} />{t('addLink')}</DropdownMenuItem>
        </DropdownMenuContent>
      </DropdownMenu>
      {mounted.file ? <LazyAddFileDialog open={dialog === 'file'} onOpenChange={(o) => setDialog(o ? 'file' : null)} courseId={courseId} sectionId={section.id} actions={actions} /> : null}
      {mounted.link ? <LazyAddLinkDialog open={dialog === 'link'} onOpenChange={(o) => setDialog(o ? 'link' : null)} sectionId={section.id} actions={actions} /> : null}
    </>
  );
}
