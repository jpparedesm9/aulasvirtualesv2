'use client';
import { createContext, useContext } from 'react';
import { LOCALE_NAMES } from '@/lib/i18n/locale';

export interface PanelLocale {
  /** Idioma que se está editando. */
  locale: string;
  defaultLocale: string;
  locales: readonly string[];
  tenantName: string;
  /** Bloque que se edita: forma la clave de agrupación del deshacer. */
  blockId: string;
}

export const PanelLocaleContext = createContext<PanelLocale>({ locale: 'es', defaultLocale: 'es', locales: ['es'], tenantName: '', blockId: '' });

export function usePanelLocale(): PanelLocale {
  return useContext(PanelLocaleContext);
}

/** Nombre de un idioma en su propio idioma. */
export function localeName(code: string): string {
  const known = (LOCALE_NAMES as Record<string, string>)[code];
  if (known) return known;
  try {
    const name = new Intl.DisplayNames([code], { type: 'language' }).of(code);
    if (name) return name.charAt(0).toLocaleUpperCase(code) + name.slice(1);
  } catch {
    // código no válido: se muestra tal cual
  }
  return code;
}
