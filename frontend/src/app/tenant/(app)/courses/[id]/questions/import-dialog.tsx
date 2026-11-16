'use client';
import { useTranslations } from 'next-intl';
import { useId, useState, type ChangeEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, FormMessage, Select, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { quizErrorMessage } from '@/lib/quiz/errors';
import { useBankCategories, useImportConfirm, useImportPreview } from '@/lib/quiz/hooks';
import { QUESTION_TYPES, type ImportPreview, type ImportSkipped } from '@/lib/quiz/types';

/** Valor del selector para «la categoría por omisión» (el servidor la elige con `targetCategoryId` nulo). */
const DEFAULT = 'default';
const INVALID_FIELDS = new Set(['name', 'textMd', 'generalFeedbackMd', 'defaultPoints']);

/**
 * Importar preguntas de Moodle (XML o GIFT), en dos pasos (spec §10): la vista previa dice cuántas se importan por tipo, qué categorías del
 * archivo se crean y cuáles se omiten (con su motivo) o se simplifican; nada se escribe hasta confirmar con su token (dura 15 minutos).
 */
export function ImportDialog({ courseId, open, onOpenChange, onDone }: { courseId: string; open: boolean; onOpenChange: (open: boolean) => void; onDone?: () => void }) {
  const t = useTranslations('quiz.bank.importDialog');
  const tb = useTranslations('quiz.bank');
  const te = useTranslations('quiz.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const uid = useId();
  const [file, setFile] = useState<File | null>(null);
  const [preview, setPreview] = useState<ImportPreview | null>(null);
  const [target, setTarget] = useState(DEFAULT);
  const [error, setError] = useState<string | null>(null);
  const previewing = useImportPreview(courseId);
  const confirming = useImportConfirm(courseId);
  const categories = useBankCategories(courseId);

  const onFile = (e: ChangeEvent<HTMLInputElement>) => { setFile(e.target.files?.[0] ?? null); setPreview(null); setError(null); };
  const runPreview = async () => {
    if (!file) return;
    setError(null);
    try { setPreview(await previewing.mutateAsync(file)); } catch (e) { setError(quizErrorMessage(e, te)); }
  };
  const runConfirm = async () => {
    if (!preview) return;
    setError(null);
    try {
      const done = await confirming.mutateAsync({ token: preview.token, targetCategoryId: target === DEFAULT ? null : target });
      toast({ title: t('done', { imported: done.imported, categories: done.categoriesCreated }), tone: 'success' });
      onDone?.();
      onOpenChange(false);
    } catch (e) {
      // Token caducado (409) o ya consumido por otra confirmación (404): esa vista previa no sirve; hay que pedir otra.
      const stale = isApiError(e) && (e.code === 'CONFLICT' || e.code === 'NOT_FOUND');
      setError(stale ? te('importExpired') : quizErrorMessage(e, te));
      if (stale) setPreview(null);
    }
  };

  const count = preview ? Object.values(preview.byType).reduce((sum, n) => sum + (n ?? 0), 0) : 0;
  const label = (index: number, name: string | null) => (name ? t('questionNamed', { index, name }) : t('question', { index }));
  const reason = ({ reason: r }: ImportSkipped) => {
    if (r === 'empty') return t('skip.empty');
    if (r.startsWith('unsupportedType:')) return t('skip.unsupportedType', { type: r.slice('unsupportedType:'.length) });
    if (r.startsWith('invalid:')) {
      const field = r.slice('invalid:'.length);
      // `data.options`, `data.pairs`…: el contenido propio del tipo. Cualquier otro campo no se explica con el código crudo.
      if (INVALID_FIELDS.has(field)) return t(`skip.invalid.${field}` as 'skip.invalid.name');
      if (field === 'data' || field.startsWith('data.') || field.startsWith('data[')) return t('skip.invalid.data');
    }
    // Código desconocido: mensaje genérico, sin el código interno.
    return t('skip.other');
  };
  const listHeading = 'text-sm font-semibold text-fg-primary';

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('title')} description={t('body')} closeLabel={tc('close')} size="lg">
        <div className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          {/* Región viva siempre montada (vacía hasta tener la vista previa): una región que nace con su texto no se anuncia. */}
          <p role="status" className={preview ? 'text-sm text-fg-default' : 'sr-only'}>
            {preview ? t('summary', { format: t(preview.format === 'GIFT' ? 'formatGIFT' : 'formatXML'), count, total: preview.total }) : ''}
          </p>
          <Field htmlFor={`${uid}-file`} label={t('file')}>
            <input id={`${uid}-file`} type="file" accept=".xml,.gift,.txt,text/xml,application/xml,text/plain" onChange={onFile}
              className="block w-full text-sm text-fg-default file:mr-5 file:rounded-md file:border-0 file:bg-fill-subtle file:px-6 file:py-3 file:text-sm file:font-medium" />
          </Field>
          {preview ? (
            <div className="grid gap-6">
              {count > 0 ? (
                <div className="grid gap-3">
                  <h3 id={`${uid}-types`} className={listHeading}>{t('byType')}</h3>
                  <ul aria-labelledby={`${uid}-types`} className="grid gap-1 text-sm text-fg-default">
                    {QUESTION_TYPES.filter((qt) => (preview.byType[qt] ?? 0) > 0).map((qt) => <li key={qt}>{t('typeCount', { type: tb(`types.${qt}`), count: preview.byType[qt]! })}</li>)}
                  </ul>
                </div>
              ) : null}
              {preview.categories.length > 0 ? (
                <div className="grid gap-3">
                  <h3 id={`${uid}-cats`} className={listHeading}>{t('categories')}</h3>
                  <ul aria-labelledby={`${uid}-cats`} className="grid gap-1 text-sm text-fg-default">{preview.categories.map((c) => <li key={c}>{c}</li>)}</ul>
                </div>
              ) : null}
              {preview.skipped.length > 0 ? (
                <div className="grid gap-3">
                  <h3 id={`${uid}-skipped`} className={listHeading}>{t('skipped', { count: preview.skipped.length })}</h3>
                  <ul aria-labelledby={`${uid}-skipped`} className="grid max-h-48 gap-1 overflow-y-auto text-sm text-fg-default">
                    {preview.skipped.map((s) => <li key={s.index}>{t('skippedLine', { question: label(s.index, s.name), reason: reason(s) })}</li>)}
                  </ul>
                </div>
              ) : null}
              {preview.simplified.length > 0 ? (
                <div className="grid gap-3">
                  <h3 id={`${uid}-simplified`} className={listHeading}>{t('simplified', { count: preview.simplified.length })}</h3>
                  <FormMessage>{t('simplifiedHelp')}</FormMessage>
                  <ul aria-labelledby={`${uid}-simplified`} className="grid max-h-48 gap-1 overflow-y-auto text-sm text-fg-default">
                    {preview.simplified.map((s) => <li key={s.index}>{label(s.index, s.name)}</li>)}
                  </ul>
                </div>
              ) : null}
              {count > 0 ? (
                <Field htmlFor={`${uid}-target`} label={t('target')} className="sm:max-w-sm">
                  <Select id={`${uid}-target`} value={target} onValueChange={setTarget}
                    options={[{ value: DEFAULT, label: tb('editor.categoryDefault') }, ...(categories.data ?? []).map((c) => ({ value: c.id, label: c.name }))]} />
                </Field>
              ) : null}
            </div>
          ) : null}
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button variant="secondary" loading={previewing.isPending} disabled={!file} onClick={runPreview}>{t('preview')}</Button>
            <Button loading={confirming.isPending} disabled={!preview || count === 0} onClick={runConfirm}>{preview ? t('confirm', { count }) : tb('import')}</Button>
          </DialogFooter>
        </div>
      </DialogContent>
    </Dialog>
  );
}
