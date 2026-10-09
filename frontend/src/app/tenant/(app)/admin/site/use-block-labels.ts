'use client';
import { useTranslations } from 'next-intl';
import { useCallback } from 'react';
import type { SiteBlock, SiteBlockType } from '@/lib/site/types';
import { blockSnippet } from './block-meta';

/** Nombres traducidos de los tipos y títulos de bloque («Héroe: Bienvenido») que usan la lista, el lienzo y los anuncios. */
export function useBlockLabels(locale: string, defaultLocale: string) {
  const t = useTranslations('admin.site');
  const typeName = useCallback((type: SiteBlockType): string => t(`blocks.${type}.name`), [t]);
  const snippet = useCallback((block: SiteBlock): string => blockSnippet(block, locale, defaultLocale), [locale, defaultLocale]);
  /** Nombre completo del bloque: «Tipo: texto», o solo el tipo si no tiene texto. */
  const title = useCallback((block: SiteBlock): string => {
    const s = blockSnippet(block, locale, defaultLocale);
    return s ? `${typeName(block.type)}: ${s}` : typeName(block.type);
  }, [locale, defaultLocale, typeName]);
  return { typeName, snippet, title };
}
