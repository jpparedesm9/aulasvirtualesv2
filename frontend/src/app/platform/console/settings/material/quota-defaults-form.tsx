'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, Field, Input, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { QuotaDefaultsDto } from '@/lib/api/types';
import { bytesToMb, mbToBytes, parseMb } from '@/lib/material/units';

type Key = keyof QuotaDefaultsDto;
const KEYS: Key[] = ['fileBytesLimit', 'maxFileBytes', 'videoBytesLimit', 'maxVideoBytes'];

export function QuotaDefaultsForm({ initial }: { initial: QuotaDefaultsDto }) {
  const t = useTranslations('platformQuota');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const [values, setValues] = useState<Record<Key, string>>(() =>
    Object.fromEntries(KEYS.map((k) => [k, String(bytesToMb(initial[k]))])) as Record<Key, string>);
  const [errors, setErrors] = useState<Partial<Record<Key, string>>>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const parsed = Object.fromEntries(KEYS.map((k) => [k, parseMb(values[k])])) as Record<Key, number | null>;
    setErrors(Object.fromEntries(KEYS.filter((k) => parsed[k] === null).map((k) => [k, t('invalid')])));
    if (KEYS.some((k) => parsed[k] === null)) return;
    setPending(true);
    setFormError(null);
    try {
      // El backend sustituye (no fusiona): se envían siempre los cuatro campos.
      // Si el texto no cambió respecto al inicial se reenvía el byte original (sin redondear a MiB).
      const body: QuotaDefaultsDto = { ...initial };
      for (const k of KEYS) body[k] = values[k] === String(bytesToMb(initial[k])) ? initial[k] : mbToBytes(parsed[k]!);
      await api.put<QuotaDefaultsDto>('platform/material/quota-defaults', body);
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
          {KEYS.map((k) => (
            <Field key={k} htmlFor={`qd-${k}`} label={t(k)} error={errors[k]} required requiredLabel={tc('required')}>
              <Input id={`qd-${k}`} inputMode="numeric" value={values[k]} onChange={(e) => setValues((v) => ({ ...v, [k]: e.target.value }))} invalid={Boolean(errors[k])} />
            </Field>
          ))}
          <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
        </form>
      </CardContent>
    </Card>
  );
}
