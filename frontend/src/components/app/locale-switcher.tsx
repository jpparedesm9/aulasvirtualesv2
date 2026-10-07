'use client';
import { Languages } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useTransition } from 'react';
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger, IconButton, useToast } from '@/components/ui';
import { SUPPORTED_LOCALES, type Locale } from '@/lib/i18n/locale';

const NAMES: Record<Locale, string> = { es: 'Español', en: 'English' };

export function LocaleSwitcher({ supported = SUPPORTED_LOCALES, onChange }: { supported?: readonly string[]; onChange?: (locale: Locale) => Promise<void> | void }) {
  const t = useTranslations('nav');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const locale = useLocale();
  const router = useRouter();
  const [, start] = useTransition();
  const change = (l: Locale) => start(async () => {
    const res = await fetch('/bff/locale', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ locale: l }) }).catch(() => null);
    if (!res?.ok) { toast({ title: te('generic'), tone: 'danger' }); return; }
    await onChange?.(l);
    router.refresh();
  });
  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild><IconButton label={t('language')} variant="ghost"><Languages className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton></DropdownMenuTrigger>
      <DropdownMenuContent align="end">
        {SUPPORTED_LOCALES.filter((l) => supported.includes(l)).map((l) => <DropdownMenuItem key={l} onSelect={() => change(l)} aria-current={l === locale ? 'true' : undefined}>{NAMES[l]}</DropdownMenuItem>)}
      </DropdownMenuContent>
    </DropdownMenu>
  );
}
