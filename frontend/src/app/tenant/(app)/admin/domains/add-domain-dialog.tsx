'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, DialogTrigger, Field, Input, useToast } from '@/components/ui';
import { api, useApiMutation } from '@/lib/api/hooks';
import { isApiError } from '@/lib/api/problem';
import type { DomainView } from '@/lib/api/types';
import { HOSTNAME_RE } from '@/lib/utils/hostname';

/** Un solo campo: sin react-hook-form, para que `/admin/domains` no pague ese JS. */
export function AddDomainDialog() {
  const t = useTranslations('admin.domains');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const [open, setOpen] = useState(false);
  const [hostname, setHostname] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const add = useApiMutation((h: string) => api.post<DomainView>('tenant/domains', { hostname: h }), [['domains']]);

  const reset = () => { setHostname(''); setError(null); setFormError(null); };
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const value = hostname.trim().toLowerCase();
    setFormError(null);
    if (!HOSTNAME_RE.test(value)) { setError(t('hostnameInvalid')); return; }
    setError(null);
    try {
      await add.mutateAsync(value);
      toast({ title: t('added'), tone: 'success' });
      setOpen(false); reset();
    } catch (err) {
      if (isApiError(err) && err.code === 'DOMAIN_TAKEN') setError(t('hostnameTaken'));
      else if (isApiError(err) && err.code === 'DOMAIN_INVALID') setError(t('hostnameInvalid'));
      else setFormError(isApiError(err) && err.message ? err.message : te('network'));
    }
  };
  return (
    <Dialog open={open} onOpenChange={(o) => { setOpen(o); if (!o) reset(); }}>
      <DialogTrigger asChild><Button>{t('add')}</Button></DialogTrigger>
      <DialogContent title={t('add')} description={t('addBody')} closeLabel={tc('close')}>
        <form onSubmit={submit} noValidate className="grid gap-7">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          <Field htmlFor="new-hostname" label={t('hostname')} error={error} required requiredLabel={tc('required')}>
            <Input id="new-hostname" value={hostname} onChange={(e) => setHostname(e.target.value)} autoComplete="off" autoCapitalize="none" spellCheck={false} inputMode="url" />
          </Field>
          <DialogFooter className="mt-0">
            <Button type="submit" loading={add.isPending}>{t('add')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
