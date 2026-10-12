'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Button, Field, Input } from '@/components/ui';
import { institutionUrl, parseInstitutionInput } from '@/lib/landing/slug';

/** «Entra a tu aula»: lleva a quien ya tiene una institución a su subdominio. Solo acepta slug (o `slug.dominio`), nunca una URL libre. */
export function InstitutionFinder({ baseDomain }: { baseDomain: string }) {
  const t = useTranslations('landing');
  const [value, setValue] = useState('');
  const [invalid, setInvalid] = useState(false);

  const submit = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const slug = parseInstitutionInput(value, baseDomain);
    if (!slug) { setInvalid(true); return; }
    setInvalid(false);
    window.location.assign(institutionUrl(slug, baseDomain, window.location));
  };

  return (
    <form onSubmit={submit} noValidate className="grid w-full max-w-xl gap-6 sm:grid-cols-[minmax(0,1fr)_auto] sm:items-end">
      <Field htmlFor="finder-slug" label={t('findLabel')} help={t('findHelp')} error={invalid ? t('findInvalid') : undefined}>
        <Input id="finder-slug" value={value} onChange={(e) => { setValue(e.target.value); setInvalid(false); }}
          placeholder={t('findPlaceholder')} autoComplete="off" autoCapitalize="none" spellCheck={false} />
      </Field>
      <Button type="submit" size="lg" variant="strong" className="active:scale-[0.97] sm:mb-0">{t('findSubmit')}</Button>
    </form>
  );
}
