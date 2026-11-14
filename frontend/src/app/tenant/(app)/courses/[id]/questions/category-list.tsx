'use client';
import { MoreHorizontal, Plus } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useId, useRef, useState, type FormEvent } from 'react';
import {
  Alert, AlertDialog, AlertDialogContent, Button, Dialog, DialogContent, DialogFooter, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger, Field, IconButton, Input,
  Skeleton, useToast,
} from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { fieldErrorMessage, fieldProblems, quizErrorMessage } from '@/lib/quiz/errors';
import { useDeleteCategory, useSaveCategory } from '@/lib/quiz/hooks';
import type { BankCategory } from '@/lib/quiz/types';
import { cn } from '@/lib/utils/cn';

const MAX_NAME = 100;

/**
 * Categorías del banco a la izquierda: «Todas las preguntas» y cada categoría con su número de preguntas activas (un botón con
 * `aria-pressed` filtra la lista). Quien puede editar crea, renombra y elimina (solo vacías: el servidor lo explica si no).
 */
export function CategoryList({ courseId, categories, loading, selected, onSelect, canManage }: {
  courseId: string; categories: BankCategory[]; loading: boolean; selected: string | null; onSelect: (id: string | null) => void; canManage: boolean;
}) {
  const t = useTranslations('quiz.bank');
  const te = useTranslations('quiz.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const [editing, setEditing] = useState<BankCategory | 'new' | null>(null);
  const [deleting, setDeleting] = useState<BankCategory | null>(null);
  const remove = useDeleteCategory(courseId);
  // Tras un borrado confirmado: la categoría que recibe el foco al cerrarse el diálogo (null: «Todas las preguntas»).
  const focusAfter = useRef<{ id: string | null } | null>(null);
  const navRef = useRef<HTMLElement>(null);
  const total = categories.reduce((sum, c) => sum + c.questionCount, 0);

  const confirmDelete = async () => {
    if (!deleting) return;
    const i = categories.findIndex((c) => c.id === deleting.id);
    const neighbor = categories[i + 1]?.id ?? categories[i - 1]?.id ?? null;
    try {
      await remove.mutateAsync(deleting.id);
      focusAfter.current = { id: neighbor };
      toast({ title: t('categoryDeleted'), tone: 'success' });
      if (selected === deleting.id) onSelect(null);
    } catch (e) {
      const p = fieldProblems(e)[0];
      toast({ title: p ? fieldErrorMessage(p, te, 'category') : quizErrorMessage(e, te), tone: 'danger' });
    }
    setDeleting(null);
  };

  const item = (id: string | null, name: string, count: number) => (
    <Button data-category-id={id ?? ''} variant={selected === id ? 'strong' : 'ghost'} aria-pressed={selected === id} onClick={() => onSelect(id)} className="h-auto min-h-control w-full min-w-0 justify-between py-3 text-left">
      <span className="min-w-0 truncate">{name}</span>{' '}
      <span className={cn('shrink-0 text-xs', selected === id ? 'opacity-80' : 'text-fg-muted')}>{t('questionCount', { count })}</span>
    </Button>
  );

  return (
    <nav ref={navRef} aria-label={t('categories')} className="grid gap-4">
      <div className="flex items-center justify-between gap-4">
        <h2 className="text-sm font-semibold text-fg-primary">{t('categories')}</h2>
        {canManage ? <IconButton label={t('newCategory')} variant="ghost" size="sm" onClick={() => setEditing('new')}><Plus className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton> : null}
      </div>
      {loading ? <Skeleton className="h-40" aria-hidden /> : (
        <ul className="grid gap-2">
          <li>{item(null, t('allQuestions'), total)}</li>
          {categories.map((c) => (
            <li key={c.id} className="flex items-center gap-2">
              <div className="min-w-0 flex-1">{item(c.id, c.name, c.questionCount)}</div>
              {canManage ? (
                <DropdownMenu>
                  <DropdownMenuTrigger asChild>
                    <IconButton label={t('categoryActions', { name: c.name })} variant="ghost" size="sm"><MoreHorizontal className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
                  </DropdownMenuTrigger>
                  <DropdownMenuContent align="end">
                    <DropdownMenuItem onSelect={() => setEditing(c)}>{t('renameCategory')}</DropdownMenuItem>
                    <DropdownMenuItem tone="danger" onSelect={() => setDeleting(c)}>{t('deleteCategory')}</DropdownMenuItem>
                  </DropdownMenuContent>
                </DropdownMenu>
              ) : null}
            </li>
          ))}
        </ul>
      )}
      <Dialog open={editing !== null} onOpenChange={(o) => { if (!o) setEditing(null); }}>
        <DialogContent title={editing === 'new' || editing === null ? t('newCategory') : t('renameTitle', { name: editing.name })} closeLabel={tc('close')} size="sm">
          {editing !== null ? <CategoryForm courseId={courseId} category={editing === 'new' ? null : editing} onClose={() => setEditing(null)} /> : null}
        </DialogContent>
      </Dialog>
      <AlertDialog open={deleting !== null} onOpenChange={(o) => { if (!o) setDeleting(null); }}>
        {deleting ? (
          <AlertDialogContent title={t('deleteCategoryTitle', { name: deleting.name })} description={t('deleteCategoryBody')} confirmLabel={t('deleteConfirm')} cancelLabel={tc('cancel')}
            tone="danger" loading={remove.isPending} onConfirm={confirmDelete} onCloseAutoFocus={(e) => {
              // La categoría borrada (y su menú, que abrió el diálogo) ya no está: el foco va a la siguiente, o a «Todas las preguntas».
              const after = focusAfter.current;
              focusAfter.current = null;
              if (!after) return;
              e.preventDefault();
              const nav = navRef.current;
              (nav?.querySelector<HTMLElement>(`[data-category-id="${CSS.escape(after.id ?? '')}"]`) ?? nav?.querySelector<HTMLElement>('[data-category-id=""]'))?.focus();
            }} />
        ) : null}
      </AlertDialog>
    </nav>
  );
}

/** Nombre de una categoría nueva o renombrada (1–100 caracteres, único en el curso). */
function CategoryForm({ courseId, category, onClose }: { courseId: string; category: BankCategory | null; onClose: () => void }) {
  const t = useTranslations('quiz.bank');
  const te = useTranslations('quiz.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const id = useId();
  const save = useSaveCategory(courseId);
  const [name, setName] = useState(category?.name ?? '');
  const [error, setError] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const clean = name.trim();
    if (clean.length === 0 || clean.length > MAX_NAME) { setError(fieldErrorMessage({ field: 'name', reason: 'length' }, te, 'category')); return; }
    try {
      await save.mutateAsync({ id: category?.id, name: clean });
      toast({ title: t('categorySaved'), tone: 'success' });
      onClose();
    } catch (err) {
      const p = fieldProblems(err)[0];
      if (isApiError(err) && p) setError(fieldErrorMessage(p, te, 'category'));
      else setFormError(quizErrorMessage(err, te));
    }
  };

  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor={id} label={t('categoryName')} error={error ?? undefined}>
        <Input id={id} value={name} maxLength={MAX_NAME} autoComplete="off" invalid={!!error} onChange={(e) => { setName(e.target.value); setError(null); }} />
      </Field>
      <DialogFooter className="mt-0">
        <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
        <Button type="submit" loading={save.isPending}>{tc('save')}</Button>
      </DialogFooter>
    </form>
  );
}
