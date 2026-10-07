'use client';
import { Copy } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { PageHeader } from '@/components/app/page-header';
import { Alert, AlertDialog, AlertDialogContent, Badge, Button, Card, EmptyState, IconButton, useToast } from '@/components/ui';
import { api, useApiMutation, useApiQuery } from '@/lib/api/hooks';
import { isApiError } from '@/lib/api/problem';
import type { DomainView } from '@/lib/api/types';
import { AddDomainDialog } from './add-domain-dialog';

function CopyValue({ label, value }: { label: string; value: string }) {
  const tc = useTranslations('common');
  const { toast } = useToast();
  const copy = async () => {
    try { await navigator.clipboard.writeText(value); toast({ title: tc('copied'), tone: 'success' }); } catch { /* sin permiso de portapapeles: el valor sigue visible para copiarlo a mano */ }
  };
  return (
    <div className="flex items-center gap-4">
      <code className="min-w-0 break-all rounded-sm bg-bg-sunken px-4 py-2 font-mono text-xs text-fg-primary">{value}</code>
      <IconButton label={label} variant="ghost" size="sm" onClick={copy}><Copy className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
    </div>
  );
}

export function DomainsView({ initial }: { initial: DomainView[] }) {
  const t = useTranslations('admin.domains');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const { data = initial } = useApiQuery<DomainView[]>(['domains'], 'tenant/domains', { initialData: initial });
  const [failed, setFailed] = useState<Record<string, string>>({});
  const [removing, setRemoving] = useState<DomainView | null>(null);

  const verify = useApiMutation((id: string) => api.post<DomainView>(`tenant/domains/${encodeURIComponent(id)}/verify`), [['domains']]);
  const makePrimary = useApiMutation((id: string) => api.post<DomainView>(`tenant/domains/${encodeURIComponent(id)}/primary`), [['domains']]);
  const remove = useApiMutation((id: string) => api.delete<void>(`tenant/domains/${encodeURIComponent(id)}`), [['domains']]);

  const onVerify = async (d: DomainView) => {
    setFailed(({ [d.id]: _drop, ...rest }) => rest);
    try {
      await verify.mutateAsync(d.id);
      toast({ title: t('verifiedToast'), tone: 'success' });
    } catch (e) {
      if (isApiError(e) && e.code === 'DOMAIN_VERIFICATION_FAILED') setFailed((f) => ({ ...f, [d.id]: e.message || t('verifyFailed') }));
      else toast({ title: te('generic'), tone: 'danger' });
    }
  };
  const onPrimary = async (d: DomainView) => {
    try {
      await makePrimary.mutateAsync(d.id);
      toast({ title: t('primaryDone'), tone: 'success' });
    } catch (e) {
      toast({ title: isApiError(e) && e.code === 'DOMAIN_NOT_VERIFIED' ? t('notVerified') : te('generic'), tone: 'danger' });
    }
  };
  const confirmRemove = async () => {
    if (!removing) return;
    await remove.mutateAsync(removing.id);
    toast({ title: t('removed'), tone: 'success' });
    setRemoving(null);
  };
  const hasCustom = data.some((d) => d.kind === 'CUSTOM');

  return (
    <>
      <PageHeader title={t('title')} description={t('description')} actions={<AddDomainDialog />} />
      <div className="flex flex-col gap-6">
        {data.map((d) => {
          const pendingCustom = d.kind === 'CUSTOM' && d.verificationStatus === 'PENDING';
          const verifying = verify.isPending && verify.variables === d.id;
          const promoting = makePrimary.isPending && makePrimary.variables === d.id;
          return (
            <Card key={d.id}>
              <div className="flex flex-col gap-6 sm:flex-row sm:items-start sm:justify-between">
                <div className="flex min-w-0 flex-col gap-4">
                  <p className="break-all font-medium text-fg-primary">{d.hostname}</p>
                  <div className="flex flex-wrap items-center gap-4">
                    <Badge>{t(`kind${d.kind}`)}</Badge>
                    <Badge tone={d.verificationStatus === 'VERIFIED' ? 'success' : 'warning'} dot>{d.verificationStatus === 'VERIFIED' ? t('verified') : t('pending')}</Badge>
                    {d.primary ? <Badge tone="accent" dot>{t('primary')}</Badge> : null}
                  </div>
                </div>
                <div className="flex shrink-0 flex-wrap items-center gap-4">
                  {pendingCustom ? <Button variant="secondary" loading={verifying} onClick={() => onVerify(d)}>{t('verify')}</Button> : null}
                  {d.verificationStatus === 'VERIFIED' && !d.primary ? <Button variant="secondary" loading={promoting} onClick={() => onPrimary(d)}>{t('makePrimary')}</Button> : null}
                  {!d.primary ? <Button variant="ghost" onClick={() => setRemoving(d)}>{t('remove')}</Button> : null}
                </div>
              </div>
              {pendingCustom && d.txtRecordName && d.txtRecordValue ? (
                <div className="mt-7 grid gap-6 border-t border-border-subtle pt-7">
                  <p className="text-sm text-fg-muted">{t('txtHelp')}</p>
                  <dl className="grid gap-6 sm:grid-cols-2">
                    <div className="grid gap-2"><dt className="text-xs font-medium text-fg-muted">{t('txtName')}</dt><dd><CopyValue label={t('copyTxtName')} value={d.txtRecordName} /></dd></div>
                    <div className="grid gap-2"><dt className="text-xs font-medium text-fg-muted">{t('txtValue')}</dt><dd><CopyValue label={t('copyTxtValue')} value={d.txtRecordValue} /></dd></div>
                  </dl>
                  {failed[d.id] ? <Alert tone="danger" title={t('verifyFailed')}>{failed[d.id]}</Alert> : null}
                </div>
              ) : null}
            </Card>
          );
        })}
        {!hasCustom ? <EmptyState title={t('empty')} description={t('emptyBody')} action={<AddDomainDialog />} /> : null}
      </div>
      <AlertDialog open={removing !== null} onOpenChange={(o) => { if (!o) setRemoving(null); }}>
        {removing ? (
          <AlertDialogContent tone="danger" title={t('removeConfirm', { hostname: removing.hostname })} description={t('removeBody')}
            confirmLabel={t('remove')} cancelLabel={tc('cancel')} onConfirm={confirmRemove} onError={() => toast({ title: te('generic'), tone: 'danger' })} />
        ) : null}
      </AlertDialog>
    </>
  );
}
