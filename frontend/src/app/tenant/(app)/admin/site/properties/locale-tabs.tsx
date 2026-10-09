'use client';
import { AlertTriangle, Info } from 'lucide-react';
import { useTranslations } from 'next-intl';
import type { ReactNode } from 'react';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui';
import type { SiteBlock } from '@/lib/site/types';
import { localeName } from './context';
import { localeWarning } from './localized-fields';

export interface LocaleTabsProps {
  block: SiteBlock;
  locales: readonly string[];
  defaultLocale: string;
  locale: string;
  onLocaleChange: (locale: string) => void;
  /** Los campos del bloque: son el panel de la pestaña activa. */
  children: ReactNode;
}

/**
 * Una pestaña por idioma de la institución. Marca con un aviso las que tienen algún campo localizado vacío: en el idioma por defecto es un
 * error (falta texto obligatorio); en los demás, solo informa de que se usa el idioma por defecto. Con un único idioma no se muestran.
 */
export function LocaleTabs({ block, locales, defaultLocale, locale, onLocaleChange, children }: LocaleTabsProps) {
  const t = useTranslations('admin.site.properties');
  if (locales.length < 2) return <>{children}</>;
  return (
    <Tabs value={locale} onValueChange={onLocaleChange}>
      <TabsList aria-label={t('localeTabs')}>
        {locales.map((code) => {
          const warning = localeWarning(block, code, defaultLocale);
          return (
            <TabsTrigger key={code} value={code} lang={code} className="gap-3">
              {localeName(code)}
              {warning === 'missingDefault' ? <AlertTriangle aria-hidden strokeWidth={1.75} className="size-icon text-status-danger-fg" /> : null}
              {warning === 'fallback' ? <Info aria-hidden strokeWidth={1.75} className="size-icon text-fg-muted" /> : null}
              {warning ? <span className="sr-only">{' '}{warning === 'missingDefault' ? t('localeMissingDefault') : t('localeMissingFallback')}</span> : null}
            </TabsTrigger>
          );
        })}
      </TabsList>
      <TabsContent value={locale}>{children}</TabsContent>
    </Tabs>
  );
}
