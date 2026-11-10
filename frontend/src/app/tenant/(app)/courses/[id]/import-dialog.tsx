'use client';
import { useTranslations } from 'next-intl';
import { useState, type ChangeEvent } from 'react';
import { Alert, Badge, Button, Dialog, DialogContent, DialogFooter, Field, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, Textarea, useToast } from '@/components/ui';
import { api } from '@/lib/api/hooks';
import { enrolErrorMessage } from '@/lib/api/enrol-errors';
import type { ImportResult } from '@/lib/api/types';
import { parseEnrolmentCsv } from '@/lib/utils/csv';

export interface ImportDialogProps { courseId: string; open: boolean; onOpenChange: (o: boolean) => void; onDone: () => void | Promise<unknown> }

const TONE = { CREATED: 'success', UPDATED: 'info', ERROR: 'danger' } as const;

export function ImportDialog({ courseId, open, onOpenChange, onDone }: ImportDialogProps) {
  const t = useTranslations('enrol');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const [text, setText] = useState('');
  const [results, setResults] = useState<ImportResult[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState<'preview' | 'apply' | null>(null);

  const onFile = async (ev: ChangeEvent<HTMLInputElement>) => {
    const file = ev.target.files?.[0];
    if (file) { setText(await file.text()); setResults(null); }
  };
  const run = async (dryRun: boolean) => {
    const rows = parseEnrolmentCsv(text);
    if (rows.length === 0) { setError(t('importNothing')); return; }
    setPending(dryRun ? 'preview' : 'apply'); setError(null);
    try {
      const res = await api.post<ImportResult[]>(`tenant/courses/${courseId}/enrollments/import?dryRun=${dryRun}`, { rows });
      setResults(res);
      if (!dryRun) {
        toast({ title: t('importDone'), tone: 'success' });
        await onDone();
        if (res.every((r) => r.outcome !== 'ERROR')) onOpenChange(false);
      }
    } catch (e) { setError(enrolErrorMessage(e, t, te('generic'))); } finally { setPending(null); }
  };
  const count = (o: ImportResult['outcome']) => results?.filter((r) => r.outcome === o).length ?? 0;
  const applicable = results !== null && count('CREATED') + count('UPDATED') > 0;

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('import')} description={t('importBody')} closeLabel={tc('close')} size="lg" className="max-h-[calc(100dvh-2rem)] overflow-y-auto">
        <div className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <Field htmlFor="im-file" label={t('importFile')}>
            <input id="im-file" type="file" accept=".csv,text/csv,text/plain" onChange={onFile} className="block w-full text-sm text-fg-default file:mr-5 file:rounded-md file:border-0 file:bg-fill-subtle file:px-6 file:py-3 file:text-sm file:font-medium" />
          </Field>
          <Field htmlFor="im-text" label={t('importPaste')}>
            <Textarea id="im-text" rows={5} value={text} onChange={(e) => { setText(e.target.value); setResults(null); }} className="font-mono text-xs" spellCheck={false} />
          </Field>
          {results ? (
            <div className="grid gap-5">
              <p className="text-sm text-fg-muted" aria-live="polite">{t('importCreated')}: {count('CREATED')} · {t('importUpdated')}: {count('UPDATED')} · {t('importErrors')}: {count('ERROR')}</p>
              <div className="max-h-56 overflow-y-auto">
                <Table stack>
                  <TableHeader><TableRow><TableHead>{t('line')}</TableHead><TableHead>{t('user')}</TableHead><TableHead>{t('outcome')}</TableHead></TableRow></TableHeader>
                  <TableBody>
                    {results.map((r) => (
                      <TableRow key={`${r.line}-${r.login}`}>
                        <TableCell label={t('line')}>{r.line}</TableCell><TableCell primary>{r.login}</TableCell>
                        <TableCell label={t('outcome')}><Badge tone={TONE[r.outcome]}>{t(`outcome${r.outcome}`)}</Badge>{r.message ? <span className="ml-4 text-xs text-fg-muted">{r.message}</span> : null}</TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              </div>
            </div>
          ) : null}
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button variant="secondary" loading={pending === 'preview'} disabled={!text.trim()} onClick={() => run(true)}>{t('preview')}</Button>
            <Button loading={pending === 'apply'} disabled={!applicable} onClick={() => run(false)}>{t('apply')}</Button>
          </DialogFooter>
        </div>
      </DialogContent>
    </Dialog>
  );
}
