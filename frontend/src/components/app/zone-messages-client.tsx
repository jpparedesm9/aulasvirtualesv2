'use client';
import { NextIntlClientProvider, useLocale, useMessages, type AbstractIntlMessages } from 'next-intl';
import { useMemo, type ReactNode } from 'react';

/**
 * Suma los mensajes de una zona a los que ya envió el proveedor de arriba (ADR-0128). Un `NextIntlClientProvider` anidado sustituye
 * los mensajes del padre en lugar de unirlos: por eso la unión se hace aquí y cada zona solo viaja con lo que añade. Idioma, zona
 * horaria y formatos se heredan del proveedor raíz.
 */
export function ZoneMessagesClient({ messages, children }: { messages: AbstractIntlMessages; children: ReactNode }) {
  const inherited = useMessages();
  const locale = useLocale();
  const merged = useMemo(() => ({ ...inherited, ...messages }), [inherited, messages]);
  return <NextIntlClientProvider locale={locale} messages={merged}>{children}</NextIntlClientProvider>;
}
