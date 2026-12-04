'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Badge, Button, Card, CardContent, CardHeader, CardTitle, Field, Input, Switch, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, useToast } from '@/components/ui';
import { AppLink } from '@/components/ui/app-link';
import { api } from '@/lib/api/client';
import type { DocumentTestDetail, DocumentTestList, DocumentTestSummary } from '@/lib/api/types';

const PATH = 'platform/documents/tests';
const MAX_BYTES = 10 * 1024 * 1024;
const POLL_MS = 5_000;
const ACCEPT = '.pdf,.docx,.pptx,.xlsx,.html,.htm,.md,.csv,.txt,.png,.jpg,.jpeg,.webp,.tif,.tiff';
const TONES = { SUBMITTING: 'info', PROCESSING: 'info', READY: 'success', FAILED: 'danger' } as const;

const running = (s: DocumentTestSummary) => s.status === 'SUBMITTING' || s.status === 'PROCESSING';

/**
 * Function: OcrTestPanel
 *
 * "Test OCR": upload a file, watch the list refresh while a test is running and see everything a test returned. The Markdown and
 * the JSON are shown as plain text, never interpreted.
 *
 * Parameters:
 *
 *    initial - List loaded by the server page.
 */
export function OcrTestPanel({ initial }: { initial: DocumentTestList }) {
  const t = useTranslations('platformDocuments');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const format = useFormatter();
  const { toast } = useToast();
  const [list, setList] = useState(initial);
  const [file, setFile] = useState<File | null>(null);
  const [ocr, setOcr] = useState(initial.defaultOcr);
  const [fileError, setFileError] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [sending, setSending] = useState(false);
  const [selected, setSelected] = useState<string | null>(null);
  const [detail, setDetail] = useState<DocumentTestDetail | null>(null);
  const [deleting, setDeleting] = useState<DocumentTestSummary | null>(null);
  const input = useRef<HTMLInputElement>(null);

  const messageOf = useCallback((e: unknown) => (e instanceof Error && e.message ? e.message : te('network')), [te]);

  const reload = useCallback(async () => {
    try {
      setList(await api.get<DocumentTestList>(PATH));
    } catch (e) {
      setError(messageOf(e));
    }
  }, [messageOf]);

  const polling = list.items.some(running);
  useEffect(() => {
    if (!polling) return;
    const timer = setInterval(() => void reload(), POLL_MS);
    return () => clearInterval(timer);
  }, [polling, reload]);

  // the detail is read again when the selected test changes state (it just finished)
  const selectedStatus = list.items.find((i) => i.id === selected)?.status;
  useEffect(() => {
    if (!selected) return;
    let current = true;
    api.get<DocumentTestDetail>(`${PATH}/${selected}`)
      .then((d) => { if (current) setDetail(d); })
      .catch((e: unknown) => { if (current) setError(messageOf(e)); });
    return () => { current = false; };
  }, [selected, selectedStatus, messageOf]);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    setFileError(null);
    if (!file) return setFileError(t('fileRequired'));
    if (file.size > MAX_BYTES) return setFileError(t('fileTooLarge'));
    const body = new FormData();
    body.set('file', file);
    body.set('ocr', String(ocr));
    setSending(true);
    try {
      const created = await api.post<DocumentTestSummary>(PATH, body);
      setList((l) => ({ ...l, items: [created, ...l.items] }));
      setFile(null);
      if (input.current) input.current.value = '';
      if (created.status === 'FAILED') {
        // 201 with a failed test: the service refused it, so show why right away
        toast({ title: t('submitFailed'), tone: 'danger' });
        open(created.id);
      } else {
        toast({ title: t('sent'), tone: 'success' });
      }
      await reload();
    } catch (err) {
      setError(messageOf(err));
    } finally {
      setSending(false);
    }
  };

  const remove = async () => {
    if (!deleting) return;
    const { id } = deleting;
    await api.delete(`${PATH}/${id}`);
    setDeleting(null);
    if (selected === id) {
      setSelected(null);
      setDetail(null);
    }
    setList((l) => ({ ...l, items: l.items.filter((i) => i.id !== id) }));
    toast({ title: t('deleted'), tone: 'success' });
    await reload();
  };

  const open = (id: string) => {
    setError(null);
    setDetail(null);
    setSelected(id);
  };

  const shown = detail && detail.summary.id === selected ? detail : null;

  return (
    <div className="grid gap-9">
      {error ? <Alert tone="danger">{error}</Alert> : null}
      {!list.configured ? (
        <Alert tone="warning">
          {t('notConfigured')} <AppLink href="/console/settings/video-service">{t('goToConnect')}</AppLink>
        </Alert>
      ) : (
        <form onSubmit={submit} noValidate className="grid max-w-2xl gap-7">
          <Field htmlFor="ocrFile" label={t('file')} help={t('fileHelp')} error={fileError ?? undefined}>
            <Input id="ocrFile" ref={input} type="file" accept={ACCEPT}
              onChange={(e) => { setFile(e.target.files?.[0] ?? null); setFileError(null); }} />
          </Field>
          <Switch id="ocrThisTest" label={t('ocrThisTest')} checked={ocr} onCheckedChange={setOcr} />
          <div><Button type="submit" loading={sending}>{t('submit')}</Button></div>
        </form>
      )}

      <section aria-labelledby="ocr-tests-title" className="grid gap-5">
        <h2 id="ocr-tests-title" className="text-lg font-semibold text-fg-primary">{t('listTitle')}</h2>
        {list.items.length === 0 ? (
          <p className="text-sm text-fg-muted">{t('empty')}</p>
        ) : (
          <Table aria-labelledby="ocr-tests-title">
            <TableHeader>
              <TableRow>
                {(['colFile', 'colDate', 'colStatus', 'colPages', 'colTime', 'colActions'] as const).map((c) => <TableHead key={c}>{t(c)}</TableHead>)}
              </TableRow>
            </TableHeader>
            <TableBody>
              {list.items.map((item) => (
                <TableRow key={item.id} selected={item.id === selected}>
                  <TableCell>{item.filename}</TableCell>
                  <TableCell>{format.dateTime(new Date(item.createdAt), { dateStyle: 'short', timeStyle: 'short' })}</TableCell>
                  <TableCell><Badge tone={TONES[item.status]}>{t(`status_${item.status}`)}</Badge></TableCell>
                  <TableCell>{item.pages ?? '—'}</TableCell>
                  <TableCell>{item.durationMs === null ? '—' : t('seconds', { n: Math.round(item.durationMs / 1000) })}</TableCell>
                  <TableCell>
                    <div className="flex gap-3">
                      <Button type="button" variant="secondary" size="sm" aria-label={t('viewOf', { name: item.filename })} onClick={() => open(item.id)}>{t('view')}</Button>
                      <Button type="button" variant="secondary" size="sm" aria-label={t('deleteOf', { name: item.filename })} onClick={() => setDeleting(item)}>{t('delete')}</Button>
                    </div>
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
      </section>

      {selected ? (shown ? <Result detail={shown} /> : <p className="text-sm text-fg-muted">{t('detailLoading')}</p>) : null}

      <AlertDialog open={deleting !== null} onOpenChange={(o) => { if (!o) setDeleting(null); }}>
        <AlertDialogContent title={t('deleteTitle')} description={t('deleteBody')} confirmLabel={t('deleteConfirm')} cancelLabel={tc('cancel')}
          tone="danger" onConfirm={remove} onError={(e: unknown) => { setDeleting(null); setError(messageOf(e)); }} />
      </AlertDialog>
    </div>
  );
}

/** Everything one test returned. */
function Result({ detail }: { detail: DocumentTestDetail }) {
  const t = useTranslations('platformDocuments');
  const { summary } = detail;
  return (
    <Card>
      <CardHeader><CardTitle>{t('detailTitle', { name: summary.filename })}</CardTitle></CardHeader>
      <CardContent className="grid min-w-0 gap-7">
        {running(summary) ? <p className="text-sm text-fg-muted">{t('detailWaiting')}</p> : null}
        {summary.status === 'FAILED' ? (
          <Alert tone="danger">
            <span className="block">{t('failedCode', { code: summary.errorCode ?? '—' })}</span>
            {summary.errorMessage ? <span className="block">{t('failedReason', { reason: summary.errorMessage })}</span> : null}
          </Alert>
        ) : null}
        {detail.warnings.length > 0 ? (
          <Alert tone="warning">
            <strong className="block">{t('warnings')}</strong>
            <ul>{detail.warnings.map((w) => <li key={w}>{w}</li>)}</ul>
          </Alert>
        ) : null}
        {summary.status === 'READY' ? (
          <>
            <div className="flex flex-wrap gap-5 text-sm">
              {detail.markdownUrl ? <a className="font-medium text-fg-link underline" href={detail.markdownUrl}>{t('downloadMarkdown')}</a> : null}
              {detail.jsonUrl ? <a className="font-medium text-fg-link underline" href={detail.jsonUrl}>{t('downloadJson')}</a> : null}
            </div>
            <div className="grid min-w-0 gap-3">
              <h3 className="text-sm font-semibold text-fg-primary">{t('text')}</h3>
              <pre tabIndex={0} className="max-h-96 overflow-auto rounded-lg bg-bg-sunken p-5 text-xs whitespace-pre-wrap break-words">{detail.markdownPreview}</pre>
              {detail.markdownTruncated ? <p className="text-sm text-fg-muted">{t('textTruncated')}</p> : null}
            </div>
            <div className="grid gap-3">
              <h3 className="text-sm font-semibold text-fg-primary">{t('images', { count: detail.images.length })}</h3>
              {detail.images.length === 0 ? <p className="text-sm text-fg-muted">{t('noImages')}</p> : (
                <ul className="flex flex-wrap gap-4">
                  {detail.images.map((image) => (
                    <li key={image.name}>
                      <a href={image.url} target="_blank" rel="noreferrer">
                        <img src={image.url} alt={image.name} loading="lazy" className="size-32 rounded-md bg-bg-sunken object-contain ring-1 ring-inset ring-border-subtle" />
                      </a>
                    </li>
                  ))}
                </ul>
              )}
            </div>
            <details className="min-w-0">
              <summary className="cursor-pointer text-sm font-semibold text-fg-primary">{t('json')}</summary>
              <pre tabIndex={0} className="mt-3 max-h-96 overflow-auto rounded-lg bg-bg-sunken p-5 text-xs whitespace-pre-wrap break-words">{detail.jsonPreview}</pre>
              {detail.jsonTruncated ? <p className="mt-3 text-sm text-fg-muted">{t('jsonTruncated')}</p> : null}
            </details>
          </>
        ) : null}
      </CardContent>
    </Card>
  );
}
