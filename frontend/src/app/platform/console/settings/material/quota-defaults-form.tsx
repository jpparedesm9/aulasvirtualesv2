'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, Field, Input, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { QuotaDefaultsDto } from '@/lib/api/types';
import { bytesToMb, mbToBytes, parseMb } from '@/lib/material/units';

export function QuotaDefaultsForm({ initial }: { initial: QuotaDefaultsDto }) {
  const t = useTranslations('platformQuota');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const [limit, setLimit] = useState(String(bytesToMb(initial.fileBytesLimit)));
  const [max, setMax] = useState(String(bytesToMb(initial.maxFileBytes)));
  const [errors, setErrors] = useState<{ limit?: string; max?: string }>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const l = parseMb(limit);
    const m = parseMb(max);
    setErrors({ limit: l === null ? t('invalid') : undefined, max: m === null ? t('invalid') : undefined });
    if (l === null || m === null) return;
    setPending(true);
    setFormError(null);
    try {
      // El backend sustituye (no fusiona): se envían siempre los dos campos.
      await api.put<QuotaDefaultsDto>('platform/material/quota-defaults', { fileBytesLimit: mbToBytes(l), maxFileBytes: mbToBytes(m) });
      toast({ title: t('saved'), tone: 'success' });
      router.refresh();
    } catch (err) {
      setFormError(isApiError(err) && err.message ? err.message : te('generic'));
    } finally {
      setPending(false);
    }
  };

  return (
    <Card>
      <CardHeader><CardTitle>{t('defaultsTitle')}</CardTitle><CardDescription>{t('defaultsBody')}</CardDescription></CardHeader>
      <CardContent>
        <form onSubmit={submit} noValidate className="grid max-w-md gap-7">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          <Field htmlFor="qd-limit" label={t('fileBytesLimit')} error={errors.limit} required requiredLabel={tc('required')}>
            <Input id="qd-limit" inputMode="numeric" value={limit} onChange={(e) => setLimit(e.target.value)} invalid={Boolean(errors.limit)} />
          </Field>
          <Field htmlFor="qd-max" label={t('maxFileBytes')} error={errors.max} required requiredLabel={tc('required')}>
            <Input id="qd-max" inputMode="numeric" value={max} onChange={(e) => setMax(e.target.value)} invalid={Boolean(errors.max)} />
          </Field>
          <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
        </form>
      </CardContent>
    </Card>
  );
}
