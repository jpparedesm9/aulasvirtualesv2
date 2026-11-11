'use client';
import { useTranslations } from 'next-intl';
import { useMemo, useState, type ChangeEvent } from 'react';
import { Alert, Badge, Button, Dialog, DialogContent, DialogFooter, Field, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, Textarea, useToast } from '@/components/ui';
import { api } from '@/lib/api/hooks';
import { enrolErrorMessage } from '@/lib/api/enrol-errors';
import type { ImportResult } from '@/lib/api/types';
import { useGroupAccess } from '@/lib/groups/hooks';
import { parseEnrolmentCsv, type CsvRow } from '@/lib/utils/csv';

export interface ImportDialogProps { courseId: string; hasGroups: boolean; open: boolean; onOpenChange: (o: boolean) => void; onDone: () => void | Promise<unknown> }

/** Mensajes del servidor de la importación de paralelos y su clave en `enrol`. */
const GROUP_MESSAGES: Record<string, string> = { 'group-not-found': 'importGroupNotFound', 'group-membership-protected': 'importGroupProtected' };

const TONE = { CREATED: 'success', UPDATED: 'info', ERROR: 'danger' } as const;

export function ImportDialog({ courseId, hasGroups, open, onOpenChange, onDone }: ImportDialogProps) {
  const t = useTranslations('enrol');
  const tc = useTranslations('common');
  const tg = useTranslations('groups');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const [text, setText] = useState('');
  const [results, setResults] = useState<ImportResult[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState<'preview' | 'apply' | null>(null);

  const rows = useMemo<CsvRow[]>(() => parseEnrolmentCsv(text).map(({ group, ...row }) => (hasGroups && group ? { ...row, group } : row)), [text, hasGroups]);
  const groupOf = useMemo(() => new Map(rows.map((r) => [r.login, r.group])), [rows]);
  const assignsGroups = hasGroups && rows.some((r) => r.group);
  const { data: access } = useGroupAccess(courseId, { enabled: assignsGroups });
  // El servidor rechaza todo el archivo si asigna paralelos y quien importa no los gestiona.
  const refused = assignsGroups && access?.canManage === false;

  const onFile = async (ev: ChangeEvent<HTMLInputElement>) => {
    const file = ev.target.files?.[0];
    if (file) { setText(await file.text()); setResults(null); }
  };
  const run = async (dryRun: boolean) => {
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
  const applicable = results !== null && !refused && count('CREATED') + count('UPDATED') > 0;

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
          {refused ? <Alert tone="warning">{t('importGroupWarning')}</Alert> : null}
          {results ? (
            <div className="grid gap-5">
              <p className="text-sm text-fg-muted" aria-live="polite">{t('importCreated')}: {count('CREATED')} · {t('importUpdated')}: {count('UPDATED')} · {t('importErrors')}: {count('ERROR')}</p>
              <div className="max-h-56 overflow-y-auto">
                <Table stack>
                  <TableHeader><TableRow><TableHead>{t('line')}</TableHead><TableHead>{t('user')}</TableHead><TableHead>{t('outcome')}</TableHead>{assignsGroups ? <TableHead>{tg('group')}</TableHead> : null}</TableRow></TableHeader>
                  <TableBody>
                    {results.map((r) => (
                      <TableRow key={`${r.line}-${r.login}`}>
                        <TableCell label={t('line')}>{r.line}</TableCell><TableCell primary>{r.login}</TableCell>
                        <TableCell label={t('outcome')}><Badge tone={TONE[r.outcome]}>{t(`outcome${r.outcome}`)}</Badge>{r.message ? <span className="ml-4 text-xs text-fg-muted">{GROUP_MESSAGES[r.message] ? t(GROUP_MESSAGES[r.message]!) : r.message}</span> : null}</TableCell>
                        {assignsGroups ? <TableCell label={tg('group')}>{groupOf.get(r.login) ?? '—'}</TableCell> : null}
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
