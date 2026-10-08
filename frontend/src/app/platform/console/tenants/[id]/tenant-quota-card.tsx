'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, Field, Input, QuotaBar, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { TenantQuotaDto } from '@/lib/api/types';
import { bytesToMb, mbToBytes, parseMb } from '@/lib/material/units';
import { formatBytes } from '@/lib/utils/datetime';

const toField = (n: number | null) => (n == null ? '' : String(bytesToMb(n)));

/** Vacío = valor por defecto (null); entero positivo = MiB; undefined = inválido. */
const read = (raw: string): number | null | undefined => (raw.trim() === '' ? null : (parseMb(raw) ?? undefined));

/** `initial` es `null` si la cuota no se pudo cargar: la ficha de la institución sigue y la tarjeta avisa del error. */
export function TenantQuotaCard({ tenantId, initial }: { tenantId: string; initial: TenantQuotaDto | null }) {
  const t = useTranslations('platformQuota');
  if (!initial) {
    return (
      <Card>
        <CardHeader><CardTitle>{t('tenantTitle')}</CardTitle><CardDescription>{t('tenantBody')}</CardDescription></CardHeader>
        <CardContent><Alert tone="danger">{t('loadError')}</Alert></CardContent>
      </Card>
    );
  }
  return <TenantQuotaForm tenantId={tenantId} initial={initial} />;
}

function TenantQuotaForm({ tenantId, initial }: { tenantId: string; initial: TenantQuotaDto }) {
  const t = useTranslations('platformQuota');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const [quota, setQuota] = useState(initial);
  const [limit, setLimit] = useState(toField(initial.fileBytesLimit));
  const [max, setMax] = useState(toField(initial.maxFileBytes));
  const [errors, setErrors] = useState<{ limit?: string; max?: string }>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const l = read(limit);
    const m = read(max);
    setErrors({ limit: l === undefined ? t('invalid') : undefined, max: m === undefined ? t('invalid') : undefined });
    if (l === undefined || m === undefined) return;
    setPending(true);
    setFormError(null);
    try {
      // El backend sustituye (no fusiona): se envían siempre los dos campos (null = valor por defecto).
      const saved = await api.put<TenantQuotaDto>(`platform/tenants/${encodeURIComponent(tenantId)}/quota`, {
        fileBytesLimit: l === null ? null : mbToBytes(l),
        maxFileBytes: m === null ? null : mbToBytes(m),
      });
      setQuota(saved);
      toast({ title: t('saved'), tone: 'success' });
    } catch (err) {
      setFormError(isApiError(err) && err.message ? err.message : te('generic'));
    } finally {
      setPending(false);
    }
  };

  return (
    <Card>
      <CardHeader><CardTitle>{t('tenantTitle')}</CardTitle><CardDescription>{t('tenantBody')}</CardDescription></CardHeader>
      <CardContent className="grid gap-7">
        <QuotaBar label={t('usage')} value={quota.fileBytesUsed} max={quota.effectiveFileBytesLimit}
          valueText={t('usageValue', { used: formatBytes(quota.fileBytesUsed), limit: formatBytes(quota.effectiveFileBytesLimit) })}
          statusText={t('usageStatus')} />
        <form onSubmit={submit} noValidate className="grid max-w-md gap-7">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          <Field htmlFor="tq-limit" label={t('fileBytesLimit')} error={errors.limit} help={t('defaultValue', { value: formatBytes(quota.effectiveFileBytesLimit) })}>
            <Input id="tq-limit" inputMode="numeric" value={limit} onChange={(e) => setLimit(e.target.value)} invalid={Boolean(errors.limit)} />
          </Field>
          <Field htmlFor="tq-max" label={t('maxFileBytes')} error={errors.max} help={t('defaultValue', { value: formatBytes(quota.effectiveMaxFileBytes) })}>
            <Input id="tq-max" inputMode="numeric" value={max} onChange={(e) => setMax(e.target.value)} invalid={Boolean(errors.max)} />
          </Field>
          <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
        </form>
      </CardContent>
    </Card>
  );
}
