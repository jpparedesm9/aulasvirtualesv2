'use client';
import { ChevronDown, Copy, Plus, Search, Upload } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { lazy, Suspense, useRef, useState } from 'react';
import { ReadOnlyNotice } from '@/components/app/read-only-notice';
import { Button, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger, Input, Select } from '@/components/ui';
import { useBankCategories } from '@/lib/quiz/hooks';
import { QUESTION_TYPES, type QuestionType } from '@/lib/quiz/types';
import { useDebounced } from '../use-debounced';
import { CategoryList } from './category-list';
import type { EditorTarget } from './question-editor';
import { QuestionList } from './question-list';

// Los diálogos solo se montan al abrirlos: van en su propio chunk y no cuentan en el presupuesto de la ruta.
const QuestionEditorDialog = lazy(() => import('./question-editor').then((m) => ({ default: m.QuestionEditorDialog })));
const ImportDialog = lazy(() => import('./import-dialog').then((m) => ({ default: m.ImportDialog })));
const CopyDialog = lazy(() => import('./copy-dialog').then((m) => ({ default: m.CopyDialog })));

const ALL = 'ALL';

/**
 * Banco de preguntas del curso (spec §10): categorías a la izquierda; lista con búsqueda y filtro por tipo; crear (eligiendo el tipo),
 * importar de Moodle (XML o GIFT) y copiar desde otro curso. Sin `canManage` (periodo cerrado) solo se consulta.
 */
export function BankView({ courseId, canManage, readOnly }: { courseId: string; canManage: boolean; readOnly: boolean }) {
  const t = useTranslations('quiz.bank');
  const categories = useBankCategories(courseId);
  const heading = useRef<HTMLHeadingElement>(null);
  const [category, setCategory] = useState<string | null>(null);
  const [type, setType] = useState<QuestionType | null>(null);
  const [search, setSearch] = useState('');
  const q = useDebounced(search.trim(), 300);
  const [editor, setEditor] = useState<EditorTarget | null>(null);
  const [dialog, setDialog] = useState<'import' | 'copy' | null>(null);
  const cats = categories.data ?? [];
  // Una pregunta nueva nace en la categoría que se está mirando (o en la primera, la por omisión).
  const newIn = category ?? cats[0]?.id ?? null;
  const closeEditor = (open: boolean) => { if (!open) setEditor(null); };

  return (
    <div className="grid gap-7">
      <div className="flex flex-wrap items-end justify-between gap-6">
        <div className="grid gap-2">
          <h1 ref={heading} tabIndex={-1} className="text-2xl font-semibold tracking-tight text-fg-primary focus:outline-none">{t('title')}</h1>
          <p className="max-w-prose text-sm text-fg-muted">{t('description')}</p>
        </div>
        {canManage ? (
          <div className="flex flex-wrap gap-4">
            <Button variant="secondary" leading={<Upload className="size-icon" strokeWidth={1.75} aria-hidden />} onClick={() => setDialog('import')}>{t('import')}</Button>
            <Button variant="secondary" leading={<Copy className="size-icon" strokeWidth={1.75} aria-hidden />} onClick={() => setDialog('copy')}>{t('copy')}</Button>
            <DropdownMenu>
              <DropdownMenuTrigger asChild>
                <Button leading={<Plus className="size-icon" strokeWidth={1.75} aria-hidden />} trailing={<ChevronDown className="size-icon-sm" strokeWidth={1.75} aria-hidden />}>{t('newQuestion')}</Button>
              </DropdownMenuTrigger>
              <DropdownMenuContent align="end">
                {QUESTION_TYPES.map((qt) => <DropdownMenuItem key={qt} onSelect={() => setEditor({ create: qt, categoryId: newIn })}>{t(`types.${qt}`)}</DropdownMenuItem>)}
              </DropdownMenuContent>
            </DropdownMenu>
          </div>
        ) : null}
      </div>
      {readOnly ? <ReadOnlyNotice /> : null}
      <div className="grid gap-7 lg:grid-cols-[16rem_minmax(0,1fr)] lg:items-start">
        <CategoryList courseId={courseId} categories={cats} loading={categories.isPending} selected={category} onSelect={setCategory} canManage={canManage} />
        <div className="grid min-w-0 gap-5">
          <div className="grid gap-4 sm:grid-cols-[minmax(0,1fr)_14rem]">
            <Input type="search" aria-label={t('search')} placeholder={t('search')} value={search} onChange={(e) => setSearch(e.target.value)}
              leadingIcon={<Search strokeWidth={1.75} />} />
            <Select aria-label={t('typeFilter')} value={type ?? ALL} onValueChange={(v) => setType(v === ALL ? null : (v as QuestionType))}
              options={[{ value: ALL, label: t('allTypes') }, ...QUESTION_TYPES.map((qt) => ({ value: qt, label: t(`types.${qt}`) }))]} />
          </div>
          <QuestionList courseId={courseId} filter={{ category, type, q }} canManage={canManage} onOpen={(id) => setEditor({ edit: id })} onFocusLost={() => heading.current?.focus()} />
        </div>
      </div>
      <Suspense fallback={null}>
        {editor ? <QuestionEditorDialog courseId={courseId} open onOpenChange={closeEditor} target={editor} readOnly={!canManage} /> : null}
        {dialog === 'import' ? <ImportDialog courseId={courseId} open onOpenChange={(o) => { if (!o) setDialog(null); }} /> : null}
        {dialog === 'copy' ? <CopyDialog courseId={courseId} open onOpenChange={(o) => { if (!o) setDialog(null); }} targetCategoryId={category} /> : null}
      </Suspense>
    </div>
  );
}
