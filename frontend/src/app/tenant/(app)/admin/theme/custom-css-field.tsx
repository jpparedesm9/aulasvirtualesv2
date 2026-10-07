'use client';
import { useTranslations } from 'next-intl';
import { Alert, Field, FormMessage, Textarea } from '@/components/ui';

export const CUSTOM_CSS_MAX = 20000;

export function CustomCssField({ value, onChange, error }: { value: string; onChange: (css: string) => void; error?: string }) {
  const t = useTranslations('admin.theme');
  return (
    <div className="grid gap-6">
      <Alert tone="warning">{t('customCssWarning')}</Alert>
      <Field htmlFor="custom-css" label={t('customCss')} error={error}>
        <Textarea id="custom-css" value={value} onChange={(e) => onChange(e.target.value)} maxLength={CUSTOM_CSS_MAX} rows={12} spellCheck={false} className="font-mono text-xs" />
      </Field>
      <FormMessage>{t('charsLeft', { count: CUSTOM_CSS_MAX - value.length })}</FormMessage>
    </div>
  );
}
