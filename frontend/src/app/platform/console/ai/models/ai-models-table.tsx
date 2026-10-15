'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Badge, Button, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import type { AiModel, AiModelTestResult, AiModelUpsert } from '@/lib/api/types';
import { AiModelDialog } from './ai-model-dialog';
import { PROVIDER_KEY } from '../provider-key';

/** El cuerpo del PUT es el modelo sin los campos de solo lectura (el backend exige `supportsJson` y `active`). */
function toUpsert(m: AiModel): AiModelUpsert {
  const { id: _id, lastTestOk: _ok, lastTestAt: _at, lastTestMs: _ms, assigned: _assigned, ...rest } = m;
  return rest;
}

/** Tabla del catálogo (spec §9): crear/editar en diálogo, Probar, Activar/Desactivar, Borrar. Los asignados no se borran ni desactivan. */
export function AiModelsTable({ initial }: { initial: AiModel[] }) {
  const t = useTranslations('platformAi');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const format = useFormatter();
  const { toast } = useToast();
  const router = useRouter();
  const [editing, setEditing] = useState<AiModel | null | undefined>(undefined); // undefined = cerrado, null = nuevo
  const [deleting, setDeleting] = useState<AiModel | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [result, setResult] = useState<{ model: AiModel; r: AiModelTestResult } | null>(null);

  const fail = (e: unknown) => toast({ title: e instanceof Error && e.message ? e.message : te('generic'), tone: 'danger' });

  const test = async (m: AiModel) => {
    setBusy(m.id); setResult(null);
    try { setResult({ model: m, r: await api.post<AiModelTestResult>(`platform/ai/models/${m.id}/test`) }); router.refresh(); } catch (e) { fail(e); } finally { setBusy(null); }
  };
  const toggle = async (m: AiModel) => {
    setBusy(m.id);
    try {
      await api.put(`platform/ai/models/${m.id}`, { ...toUpsert(m), active: !m.active });
      toast({ title: t('modelSaved'), tone: 'success' }); router.refresh();
    } catch (e) { fail(e); } finally { setBusy(null); }
  };
  const remove = async (m: AiModel) => {
    await api.delete(`platform/ai/models/${m.id}`);
    toast({ title: t('modelDeleted'), tone: 'success' }); setDeleting(null); router.refresh();
  };
  const price = (n: number | null) => (n == null ? '—' : format.number(n, { maximumFractionDigits: 4 }));
  const lastTest = (m: AiModel) => (m.lastTestOk == null ? t('neverTested') : m.lastTestOk ? t('testOkShort', { ms: m.lastTestMs ?? 0 }) : t('testFailedShort'));

  return (
    <div className="grid gap-7">
      <div><Button onClick={() => setEditing(null)}>{t('newModel')}</Button></div>
      {result ? (
        <Alert tone={result.r.ok ? 'success' : 'danger'}>
          {t(result.r.ok ? 'modelTestOk' : 'modelTestFailed', { label: result.model.label, message: result.r.message })}
          {result.r.jsonHonored != null ? <> · <span>{t(result.r.jsonHonored ? 'jsonHonored' : 'jsonIgnored')}</span></> : null}
        </Alert>
      ) : null}
      <Table>
        <TableHeader>
          <TableRow>
            <TableHead>{t('label')}</TableHead><TableHead>{t('provider')}</TableHead><TableHead>{t('kind')}</TableHead>
            <TableHead>{t('priceIn')} / {t('priceOut')}</TableHead><TableHead>{t('maxConcurrency')}</TableHead>
            <TableHead>{t('lastTest')}</TableHead><TableHead>{t('active')}</TableHead><TableHead><span className="sr-only">{tc('actions')}</span></TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {initial.length === 0 ? <TableEmpty colSpan={8}>{t('emptyModels')}</TableEmpty> : initial.map((m) => (
            <TableRow key={m.id}>
              <TableCell>
                <div className="flex flex-wrap items-center gap-3">
                  <span className="font-medium">{m.label}</span>
                  {m.assigned ? <Badge tone="info">{t('inUse')}</Badge> : null}
                </div>
                <div className="text-xs text-fg-muted">{m.modelId}</div>
              </TableCell>
              <TableCell>{t(PROVIDER_KEY[m.provider])}</TableCell>
              <TableCell>{t(m.kind === 'CHAT' ? 'kindChat' : 'kindEmbedding')}</TableCell>
              <TableCell>{price(m.priceIn)} / {price(m.priceOut)}</TableCell>
              <TableCell>{m.maxConcurrency}</TableCell>
              <TableCell>{lastTest(m)}</TableCell>
              <TableCell><Badge tone={m.active ? 'success' : 'neutral'}>{t(m.active ? 'active' : 'inactive')}</Badge></TableCell>
              <TableCell>
                <div className="flex flex-wrap gap-3">
                  <Button size="sm" variant="secondary" loading={busy === m.id} onClick={() => test(m)}>{t('testModel')}</Button>
                  <Button size="sm" variant="secondary" onClick={() => setEditing(m)}>{t('editModel')}</Button>
                  {m.assigned ? null : <Button size="sm" variant="secondary" loading={busy === m.id} onClick={() => toggle(m)}>{t(m.active ? 'deactivate' : 'activate')}</Button>}
                  {m.assigned ? null : <Button size="sm" variant="ghost" onClick={() => setDeleting(m)}>{t('delete')}</Button>}
                </div>
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      <AiModelDialog open={editing !== undefined} model={editing ?? null} onClose={() => setEditing(undefined)} />
      <AlertDialog open={deleting !== null} onOpenChange={(o) => { if (!o) setDeleting(null); }}>
        {deleting ? (
          <AlertDialogContent tone="danger" title={t('delete')} description={t('deleteConfirm', { label: deleting.label })} confirmLabel={t('delete')} cancelLabel={t('cancel')}
            onConfirm={() => remove(deleting)} onError={fail} />
        ) : null}
      </AlertDialog>
    </div>
  );
}
