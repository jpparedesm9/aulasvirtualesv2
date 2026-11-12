'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Badge, Button, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow } from '@/components/ui';
import { useTemplates } from '@/lib/certificates/admin-hooks';
import type { TemplateView } from '@/lib/certificates/types';
import { LazyDeleteTemplateDialog, LazyTemplateEditor } from './lazy';

/** `template` nula = «Nueva plantilla»; `duplicate`: se parte de una plantilla existente pero se crea otra. */
interface EditorState { template: TemplateView | null; duplicate: boolean }

export function TemplatesList({ initial }: { initial: TemplateView[] }) {
  const t = useTranslations('certificates.admin.templates');
  const tc = useTranslations('common');
  const { data = initial } = useTemplates({ initialData: initial });
  const [editor, setEditor] = useState<EditorState | null>(null);
  const [deleting, setDeleting] = useState<TemplateView | null>(null);

  if (editor) {
    return <LazyTemplateEditor key={editor.template?.id ?? 'new'} template={editor.template} duplicate={editor.duplicate} onClose={() => setEditor(null)} />;
  }
  return (
    <div className="grid gap-6">
      <div className="flex justify-end"><Button onClick={() => setEditor({ template: null, duplicate: false })}>{t('new')}</Button></div>
      <Table stack>
        <TableHeader><TableRow>
          <TableHead>{t('name')}</TableHead><TableHead>{t('style')}</TableHead><TableHead>{t('usage')}</TableHead><TableHead>{tc('actions')}</TableHead>
        </TableRow></TableHeader>
        <TableBody>
          {data.length === 0 ? <TableEmpty colSpan={4}>{t('empty')}</TableEmpty> : data.map((tpl) => (
            <TableRow key={tpl.id}>
              <TableCell primary className="font-medium">
                <span className="inline-flex flex-wrap items-center gap-3"><span>{tpl.name}</span>{tpl.isDefault ? <Badge tone="accent">{t('default')}</Badge> : null}</span>
              </TableCell>
              <TableCell label={t('style')}>{t(`styles.${tpl.style}`)}</TableCell>
              <TableCell label={t('usage')}>{t('usedBy', { count: tpl.usedBy })}</TableCell>
              <TableCell label={tc('actions')}>
                <div className="flex flex-wrap gap-3">
                  <Button size="sm" variant="secondary" aria-label={`${tc('edit')} ${tpl.name}`} onClick={() => setEditor({ template: tpl, duplicate: false })}>{tc('edit')}</Button>
                  <Button size="sm" variant="secondary" aria-label={`${t('duplicate')} ${tpl.name}`} onClick={() => setEditor({ template: tpl, duplicate: true })}>{t('duplicate')}</Button>
                  <Button size="sm" variant="secondary" aria-label={`${tc('delete')} ${tpl.name}`} onClick={() => setDeleting(tpl)}>{tc('delete')}</Button>
                </div>
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      {deleting ? <LazyDeleteTemplateDialog template={deleting} onClose={() => setDeleting(null)} /> : null}
    </div>
  );
}
