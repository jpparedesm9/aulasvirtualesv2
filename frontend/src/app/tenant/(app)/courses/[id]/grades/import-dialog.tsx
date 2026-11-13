'use client';
import { useTranslations } from 'next-intl';
import { useState, type ChangeEvent } from 'react';
import { Alert, Badge, Button, Dialog, DialogContent, DialogFooter, Field, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, useToast } from '@/components/ui';
import { errorKey } from '@/lib/gradebook/errors';
import { useImportGrades } from '@/lib/gradebook/hooks';
import type { ImportResult, ImportRow } from '@/lib/gradebook/types';

const TONE = { CHANGES: 'success', UNCHANGED: 'neutral', ERROR: 'danger' } as const;
/** Una vista previa de 5000 filas no cabe en un diálogo: se muestran las primeras que cambian o tienen errores, en el orden del archivo. */
const SHOWN = 300;

/**
 * Importar notas manuales y cualitativas desde un CSV (el que exporta la cuadrícula sirve): primero la vista previa (qué cambia, qué filas
 * tienen errores y por qué, qué columnas se ignoran) y luego aplicar las filas sin problemas. El archivo viaja tal cual como `text/csv`.
 */
export function GradebookImportDialog({ courseId, open, onOpenChange, onDone }: { courseId: string; open: boolean; onOpenChange: (o: boolean) => void; onDone: () => void }) {
  const t = useTranslations('gradebook');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const [file, setFile] = useState<File | null>(null);
  const [result, setResult] = useState<ImportResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const mutation = useImportGrades(courseId);
  const pending = mutation.isPending ? (mutation.variables?.apply ? 'apply' : 'preview') : null;

  const onFile = (e: ChangeEvent<HTMLInputElement>) => { setFile(e.target.files?.[0] ?? null); setResult(null); setError(null); };
  const run = async (apply: boolean) => {
    if (!file) return;
    setError(null);
    try {
      const res = await mutation.mutateAsync({ file, apply });
      if (!apply) { setResult(res); return; }
      toast({ title: t('importDone', { count: res.summary.changedCells }), tone: 'success' });
      onDone();
      onOpenChange(false);
    } catch (e) { setError(t(errorKey(e) as 'errors.generic')); }
  };

  const rows = result ? result.rows.filter((r) => r.outcome !== 'UNCHANGED') : [];
  /** Un código que esta versión no conoce se muestra tal cual (no la clave del mensaje). */
  const known = (group: string, code: string) => (t.has(`${group}.${code}`) ? t(`${group}.${code}` as 'importRowProblems.person_not_found') : code);
  const details = (r: ImportRow) => [
    ...r.problems.map((p) => known('importRowProblems', p)),
    ...r.cells.filter((c) => c.outcome === 'ERROR' && c.problem).map((c) => t('importCellProblem', { column: c.column, value: c.value, problem: known('importCellProblems', c.problem!) })),
  ];
  const applicable = result !== null && !result.applied && result.summary.changedRows > 0;

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('importTitle')} description={t('importBody')} closeLabel={tc('close')} size="lg">
        <div className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <Field htmlFor="gb-import-file" label={t('importFile')} help={t('importFileHelp')}>
            <input id="gb-import-file" type="file" accept=".csv,text/csv" onChange={onFile} className="block w-full text-sm text-fg-default file:mr-5 file:rounded-md file:border-0 file:bg-fill-subtle file:px-6 file:py-3 file:text-sm file:font-medium" />
          </Field>
          {result ? (
            <div className="grid gap-5">
              <p className="text-sm text-fg-default" aria-live="polite">{t('importSummary', result.summary)}</p>
              {result.warnings.length > 0 ? (
                <ul className="grid gap-2 text-sm text-fg-muted">
                  {result.warnings.map((w) => <li key={w.position}>{t('importWarning', { position: w.position, column: w.column, reason: known('importWarnings', w.reason) })}</li>)}
                </ul>
              ) : null}
              {result.summary.changedRows === 0 ? <Alert tone="info">{t('importNothing')}</Alert> : null}
              {rows.length > 0 ? (
                <div className="max-h-72 overflow-y-auto">
                  <Table stack aria-label={t('importRows')}>
                    <TableHeader><TableRow><TableHead>{t('importLine')}</TableHead><TableHead>{t('importPerson')}</TableHead><TableHead>{t('importOutcome')}</TableHead><TableHead>{t('importDetail')}</TableHead></TableRow></TableHeader>
                    <TableBody>
                      {rows.slice(0, SHOWN).map((r) => (
                        <TableRow key={r.line}>
                          <TableCell label={t('importLine')}>{r.line}</TableCell>
                          <TableCell primary>{r.name ?? r.person ?? '—'}{r.name && r.person ? <span className="block text-xs text-fg-muted">{r.person}</span> : null}</TableCell>
                          <TableCell label={t('importOutcome')}><Badge tone={TONE[r.outcome]}>{t(`importOutcomes.${r.outcome}`)}</Badge></TableCell>
                          <TableCell label={t('importDetail')} className="whitespace-normal text-xs">{details(r).join(' ') || '—'}</TableCell>
                        </TableRow>
                      ))}
                    </TableBody>
                  </Table>
                </div>
              ) : null}
              {rows.length > SHOWN ? <p className="text-xs text-fg-muted">{t('importShown', { shown: SHOWN, total: rows.length })}</p> : null}
            </div>
          ) : null}
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button variant="secondary" loading={pending === 'preview'} disabled={!file} onClick={() => run(false)}>{t('importPreview')}</Button>
            <Button loading={pending === 'apply'} disabled={!applicable} onClick={() => run(true)}>{t('importApply')}</Button>
          </DialogFooter>
        </div>
      </DialogContent>
    </Dialog>
  );
}
