'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, Field, Input, QuotaBar, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { TenantQuotaDto } from '@/lib/api/types';
import { bytesToMb, mbToBytes, parseMb } from '@/lib/material/units';
import { formatBytes } from '@/lib/utils/datetime';

type Key = 'fileBytesLimit' | 'maxFileBytes' | 'videoBytesLimit' | 'maxVideoBytes';
const KEYS: Key[] = ['fileBytesLimit', 'maxFileBytes', 'videoBytesLimit', 'maxVideoBytes'];
const EFFECTIVE = {
  fileBytesLimit: 'effectiveFileBytesLimit', maxFileBytes: 'effectiveMaxFileBytes',
  videoBytesLimit: 'effectiveVideoBytesLimit', maxVideoBytes: 'effectiveMaxVideoBytes',
} as const satisfies Record<Key, keyof TenantQuotaDto>;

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
  const [values, setValues] = useState<Record<Key, string>>(() =>
    Object.fromEntries(KEYS.map((k) => [k, toField(initial[k])])) as Record<Key, string>);
  const [errors, setErrors] = useState<Partial<Record<Key, string>>>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const parsed = Object.fromEntries(KEYS.map((k) => [k, read(values[k])])) as Record<Key, number | null | undefined>;
    setErrors(Object.fromEntries(KEYS.filter((k) => parsed[k] === undefined).map((k) => [k, t('invalid')])));
    if (KEYS.some((k) => parsed[k] === undefined)) return;
    setPending(true);
    setFormError(null);
    try {
      // El backend sustituye (no fusiona): se envían siempre los cuatro campos (null = valor por defecto);
      // omitir uno borraría su override.
      // Si el texto no cambió respecto al inicial se reenvía el byte original (un override que no es múltiplo de MiB no se redondea).
      const body: Record<Key, number | null> = Object.fromEntries(KEYS.map((k) =>
        [k, parsed[k] == null ? null : values[k] === toField(initial[k]) ? initial[k] : mbToBytes(parsed[k])])) as Record<Key, number | null>;
      const saved = await api.put<TenantQuotaDto>(`platform/tenants/${encodeURIComponent(tenantId)}/quota`, body);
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
        <QuotaBar label={t('videoUsage')} value={quota.videoBytesUsed} max={quota.effectiveVideoBytesLimit}
          valueText={t('usageValue', { used: formatBytes(quota.videoBytesUsed), limit: formatBytes(quota.effectiveVideoBytesLimit) })}
          statusText={t('usageStatus')} />
        <form onSubmit={submit} noValidate className="grid max-w-md gap-7">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          {KEYS.map((k) => (
            <Field key={k} htmlFor={`tq-${k}`} label={t(k)} error={errors[k]} help={t('defaultValue', { value: formatBytes(quota[EFFECTIVE[k]]) })}>
              <Input id={`tq-${k}`} inputMode="numeric" value={values[k]} onChange={(e) => setValues((v) => ({ ...v, [k]: e.target.value }))} invalid={Boolean(errors[k])} />
            </Field>
          ))}
          <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
        </form>
      </CardContent>
    </Card>
  );
}
