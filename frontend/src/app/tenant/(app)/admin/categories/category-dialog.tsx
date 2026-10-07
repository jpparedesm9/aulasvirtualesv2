'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Checkbox, Dialog, DialogContent, DialogFooter, Field, Input, Select, Textarea, useToast } from '@/components/ui';
import { api } from '@/lib/api/hooks';
import { isApiError } from '@/lib/api/problem';
import type { CategoryDto } from '@/lib/api/types';
import { descendantIds, flattenTree } from './tree';

const ROOT = '__root';

export interface CategoryDialogProps { category: CategoryDto | null; categories: CategoryDto[]; open: boolean; onOpenChange: (o: boolean) => void; onDone: () => void | Promise<unknown> }

export function CategoryDialog({ category, categories, open, onOpenChange, onDone }: CategoryDialogProps) {
  const t = useTranslations('categories');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const ta = useTranslations('auth');
  const { toast } = useToast();
  const [name, setName] = useState(category?.name ?? '');
  const [idNumber, setIdNumber] = useState(category?.idNumber ?? '');
  const [description, setDescription] = useState(category?.description ?? '');
  const [visible, setVisible] = useState(category?.visible ?? true);
  const [parent, setParent] = useState(category?.parentId ?? ROOT);
  const [nameError, setNameError] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const blocked = category ? descendantIds(categories, category.id) : new Set<string>();
  const parents = flattenTree(categories).filter((r) => !blocked.has(r.category.id))
    .map((r) => ({ value: r.category.id, label: `${'— '.repeat(r.depth)}${r.category.name}` }));

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!name.trim()) { setNameError(ta('fieldRequired')); return; }
    setNameError(null); setPending(true); setError(null);
    try {
      const body = { name: name.trim(), idNumber, description, visible };
      if (category) {
        await api.patch(`tenant/categories/${category.id}`, body);
        if (parent !== (category.parentId ?? ROOT)) await api.post(`tenant/categories/${category.id}/move`, { parentId: parent === ROOT ? null : parent });
      } else {
        await api.post('tenant/categories', { ...body, parentId: parent === ROOT ? null : parent });
      }
      toast({ title: category ? t('saved') : t('created'), tone: 'success' });
      await onDone();
      onOpenChange(false);
    } catch (e) { setError(isApiError(e) && e.code === 'CONFLICT' ? t('duplicate') : te('generic')); } finally { setPending(false); }
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={category ? category.name : t('create')} closeLabel={tc('close')}>
        <form onSubmit={submit} noValidate className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <Field htmlFor="ca-name" label={t('name')} error={nameError} required requiredLabel={tc('required')}><Input id="ca-name" value={name} onChange={(e) => setName(e.target.value)} maxLength={200} autoComplete="off" /></Field>
          <Field htmlFor="ca-parent" label={t('parent')}><Select id="ca-parent" value={parent} onValueChange={setParent} options={[{ value: ROOT, label: t('root') }, ...parents]} /></Field>
          <Field htmlFor="ca-id" label={t('idNumber')} help={t('idNumberHelp')}><Input id="ca-id" value={idNumber} onChange={(e) => setIdNumber(e.target.value)} maxLength={100} autoComplete="off" /></Field>
          <Field htmlFor="ca-desc" label={t('descriptionLabel')}><Textarea id="ca-desc" rows={3} value={description} onChange={(e) => setDescription(e.target.value)} /></Field>
          <Checkbox id="ca-visible" checked={visible} onCheckedChange={setVisible} label={t('visibleLabel')} description={t('visibleHelp')} />
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button type="submit" loading={pending}>{category ? tc('save') : tc('create')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
