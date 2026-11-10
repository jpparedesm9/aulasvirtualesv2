'use client';
import { useQueryClient } from '@tanstack/react-query';
import { Pencil, Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useMemo, useState } from 'react';
import { PageHeader } from '@/components/app/page-header';
import { AlertDialog, AlertDialogContent, Badge, Button, IconButton, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow, useToast } from '@/components/ui';
import { api, useApiQuery } from '@/lib/api/hooks';
import { isApiError } from '@/lib/api/problem';
import type { CategoryDto } from '@/lib/api/types';
import { LazyCategoryDialog } from './lazy';
import { flattenTree } from './tree';

export function CategoriesView({ initial }: { initial: CategoryDto[] }) {
  const t = useTranslations('categories');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const qc = useQueryClient();
  const router = useRouter();
  const { data = initial } = useApiQuery<CategoryDto[]>(['categories'], 'tenant/categories', { initialData: initial });
  const rows = useMemo(() => flattenTree(data), [data]);
  const [dialog, setDialog] = useState<{ category: CategoryDto | null } | null>(null);
  const [mounted, setMounted] = useState(false);
  const [removing, setRemoving] = useState<CategoryDto | null>(null);
  const open = (category: CategoryDto | null) => { setMounted(true); setDialog({ category }); };
  const refresh = async () => { await qc.invalidateQueries({ queryKey: ['categories'] }); router.refresh(); };

  const remove = async () => {
    if (!removing) return;
    try {
      await api.delete(`tenant/categories/${removing.id}`);
    } catch (e) {
      if (isApiError(e) && e.code === 'CONFLICT') { toast({ title: t('notEmpty'), tone: 'danger' }); setRemoving(null); return; }
      throw e;
    }
    toast({ title: t('deleted'), tone: 'success' });
    setRemoving(null);
    await refresh();
  };

  return (
    <>
      <PageHeader title={t('title')} description={t('description')} actions={<Button onClick={() => open(null)}>{t('create')}</Button>} />
      <Table stack aria-label={t('title')}>
        <TableHeader>
          <TableRow><TableHead>{t('name')}</TableHead><TableHead>{t('idNumber')}</TableHead><TableHead>{t('visibility')}</TableHead><TableHead><span className="sr-only">{tc('actions')}</span></TableHead></TableRow>
        </TableHeader>
        <TableBody>
          {rows.length === 0 ? <TableEmpty colSpan={4}>{t('empty')}</TableEmpty> : rows.map(({ category: c, depth }) => (
            <TableRow key={c.id}>
              <TableCell primary className="font-medium"><span style={{ paddingInlineStart: `${depth * 1.5}rem` }}>{depth > 0 ? '↳ ' : ''}{c.name}</span></TableCell>
              <TableCell label={t('idNumber')} className="font-mono text-xs">{c.idNumber ?? '—'}</TableCell>
              <TableCell label={t('visibility')}>{c.visible ? <Badge tone="success" dot>{t('visible')}</Badge> : <Badge tone="warning" dot>{t('hidden')}</Badge>}</TableCell>
              <TableCell>
                <div className="flex justify-end gap-2">
                  <IconButton label={`${tc('edit')}: ${c.name}`} variant="ghost" size="sm" onClick={() => open(c)}><Pencil className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
                  <IconButton label={`${tc('delete')}: ${c.name}`} variant="ghost" size="sm" onClick={() => setRemoving(c)}><Trash2 className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
                </div>
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      {mounted && dialog ? <LazyCategoryDialog category={dialog.category} categories={data} open onOpenChange={(o) => { if (!o) setDialog(null); }} onDone={refresh} /> : null}
      <AlertDialog open={removing !== null} onOpenChange={(o) => { if (!o) setRemoving(null); }}>
        {removing ? <AlertDialogContent title={t('deleteConfirm', { name: removing.name })} description={t('deleteBody')} confirmLabel={tc('delete')} cancelLabel={tc('cancel')} tone="danger" onConfirm={remove} onError={() => toast({ title: te('generic'), tone: 'danger' })} /> : null}
      </AlertDialog>
    </>
  );
}
