'use client';
import { useQueryClient } from '@tanstack/react-query';
import { Download } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { useEffect, useRef, useState, type ChangeEvent } from 'react';
import { Alert, Button, Checkbox, Dialog, DialogContent, DialogFooter, Field, Spinner } from '@/components/ui';
import { userImportApi } from '@/lib/user-import/api';
import { userImportErrorMessage } from '@/lib/user-import/errors';
import { useActiveImport } from '@/lib/user-import/hooks';
import { downloadTemplate } from '@/lib/user-import/template';
import { isActiveImport, type ImportPreview as Preview, type UserImportJob } from '@/lib/user-import/types';
import { ImportPreview } from './import-preview';
import { ImportProgress } from './import-progress';
import { LastImport } from './last-import';

export interface ImportUsersDialogProps { open: boolean; onOpenChange: (open: boolean) => void }

/**
 * «Importar usuarios» (spec §6.5): elegir el CSV (o bajar la plantilla), vista previa, «Importar» y el avance del trabajo con su informe.
 * El contenido se monta en cada apertura: si hay una carga en curso, se muestra su avance en vez del selector de archivo; si no, la última
 * carga terminada (su resumen y su informe) encima del selector.
 */
export function ImportUsersDialog({ open, onOpenChange }: ImportUsersDialogProps) {
  const t = useTranslations('userImport');
  const tc = useTranslations('common');
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('title')} description={t('description')} closeLabel={tc('close')} size="lg">
        <ImportUsersBody onClose={() => onOpenChange(false)} />
      </DialogContent>
    </Dialog>
  );
}

function ImportUsersBody({ onClose }: { onClose: () => void }) {
  const t = useTranslations('userImport');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const locale = useLocale();
  const qc = useQueryClient();
  const [file, setFile] = useState<File | null>(null);
  const [preview, setPreview] = useState<Preview | null>(null);
  const [sendWelcome, setSendWelcome] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState<'preview' | 'start' | 'report' | null>(null);
  const [started, setStarted] = useState<UserImportJob | null>(null);
  const { job, checking, pollFailed, lastFinished } = useActiveImport(started);
  const finished = job !== null && !isActiveImport(job.status);

  // Al cambiar de paso (vista previa, avance) el foco va a su encabezado, para que el lector de pantalla lo anuncie y el teclado siga ahí.
  const step = checking ? 'checking' : job ? 'progress' : preview ? 'preview' : 'picker';
  const previewHeading = useRef<HTMLHeadingElement>(null);
  const progressHeading = useRef<HTMLHeadingElement>(null);
  const lastStep = useRef(step);
  useEffect(() => {
    if (lastStep.current === step) return;
    lastStep.current = step;
    if (step === 'preview') previewHeading.current?.focus();
    else if (step === 'progress') progressHeading.current?.focus();
  }, [step]);

  // Al terminar cambian la lista de usuarios y el uso del plan.
  useEffect(() => {
    if (finished) void Promise.all([qc.invalidateQueries({ queryKey: ['users'] }), qc.invalidateQueries({ queryKey: ['me'] })]);
  }, [finished, qc]);

  const run = async (kind: 'preview' | 'start' | 'report', action: () => Promise<void>, failure: (e: unknown) => string) => {
    setPending(kind); setError(null);
    try { await action(); } catch (e) { setError(failure(e)); } finally { setPending(null); }
  };
  const message = (e: unknown) => userImportErrorMessage(e, t, te('generic'));
  const downloadReport = (id: string) => run('report', () => userImportApi.downloadReport(id), () => t('reportFailed'));
  const onFile = (ev: ChangeEvent<HTMLInputElement>) => { setFile(ev.target.files?.[0] ?? null); setPreview(null); setError(null); };
  const importable = preview !== null && preview.summary.fits && preview.summary.newAccounts + preview.summary.existingAccounts > 0;

  if (checking) {
    return <p className="flex items-center gap-4 text-sm text-fg-muted" role="status"><Spinner />{t('checking')}</p>;
  }
  if (job) {
    return (
      <div className="grid gap-7">
        {error ? <Alert tone="danger">{error}</Alert> : null}
        <ImportProgress job={job} pollFailed={pollFailed} headingRef={progressHeading} />
        <DialogFooter className="mt-0">
          <Button variant="secondary" onClick={onClose}>{tc('close')}</Button>
          {finished ? (
            <Button loading={pending === 'report'} onClick={() => downloadReport(job.id)}>
              <Download className="size-icon" strokeWidth={1.75} aria-hidden />{t('report')}
            </Button>
          ) : null}
        </DialogFooter>
      </div>
    );
  }
  return (
    <div className="grid gap-7">
      {error ? <Alert tone="danger">{error}</Alert> : null}
      {lastFinished ? <LastImport job={lastFinished} downloading={pending === 'report'} onDownload={() => downloadReport(lastFinished.id)} /> : null}
      <Field htmlFor="iu-file" label={t('file')} help={t('fileHelp')}>
        <input id="iu-file" type="file" accept=".csv,text/csv,text/plain" onChange={onFile}
          className="block w-full text-sm text-fg-default file:mr-5 file:rounded-md file:border-0 file:bg-fill-subtle file:px-6 file:py-3 file:text-sm file:font-medium" />
      </Field>
      <div>
        <Button variant="ghost" size="sm" onClick={() => downloadTemplate(locale)}>
          <Download className="size-icon" strokeWidth={1.75} aria-hidden />{t('template')}
        </Button>
      </div>
      {preview ? <ImportPreview preview={preview} headingRef={previewHeading} /> : null}
      <Checkbox id="iu-welcome" label={t('sendWelcome')} description={t('sendWelcomeHelp')} checked={sendWelcome} onCheckedChange={setSendWelcome} />
      <DialogFooter className="mt-0">
        <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
        <Button variant="secondary" loading={pending === 'preview'} disabled={!file || pending !== null}
          onClick={() => run('preview', async () => { setPreview(null); setPreview(await userImportApi.preview(file!)); }, message)}>{t('preview')}</Button>
        <Button loading={pending === 'start'} disabled={!importable || pending !== null}
          onClick={() => run('start', async () => setStarted(await userImportApi.start(file!, sendWelcome)), message)}>{t('import')}</Button>
      </DialogFooter>
    </div>
  );
}
