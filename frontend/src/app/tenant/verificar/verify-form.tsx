'use client';
import { useRouter } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Button, Field, Input } from '@/components/ui';
import { normalizeCode, verifyHref } from '@/lib/certificates/code';

/** Pide el código y lleva a su verificación: el servidor decide si existe; aquí solo se descarta lo que no puede ser un código. */
export function VerifyForm() {
  const t = useTranslations('certificates.verify');
  const tc = useTranslations('common');
  const router = useRouter();
  const [value, setValue] = useState('');
  const [error, setError] = useState<string | null>(null);
  const submit = (ev: FormEvent) => {
    ev.preventDefault();
    const code = normalizeCode(value);
    if (!code) { setError(t('invalid')); return; }
    setError(null);
    router.push(verifyHref(code));
  };
  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      <Field htmlFor="verify-code" label={t('code')} error={error ?? undefined} required requiredLabel={tc('required')}>
        <Input id="verify-code" value={value} autoComplete="off" autoCapitalize="characters" spellCheck={false} autoFocus maxLength={64}
          placeholder="XXXX-XXXX-XXXX" className="font-mono uppercase" onChange={(e) => setValue(e.target.value)} />
      </Field>
      <Button type="submit" size="lg" className="w-full">{t('submit')}</Button>
    </form>
  );
}
