'use client';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { NextIntlClientProvider, useTranslations, type AbstractIntlMessages } from 'next-intl';
import { useState, type ReactNode } from 'react';
import { ToastProvider } from '@/components/ui';

/** Toast con la etiqueta de cierre localizada (debe ir dentro de NextIntlClientProvider). */
function LocalizedToastProvider({ children }: { children: ReactNode }) {
  const t = useTranslations('common');
  return <ToastProvider closeLabel={t('close')}>{children}</ToastProvider>;
}

/** Proveedores de raíz. `Tooltip` lleva su propio provider y la capa de Radix Toast se carga al primer toast:
 *  así ninguno de los dos entra en el JS inicial de todas las rutas (presupuesto en ADR-0010; `scripts/check-bundle.mjs` mide inicial + chunks lazy). */
export function Providers({ children, locale, messages }: { children: ReactNode; locale: string; messages: AbstractIntlMessages }) {
  const [client] = useState(() => new QueryClient({ defaultOptions: { queries: { staleTime: 30_000, retry: 1, refetchOnWindowFocus: false } } }));
  return (
    <NextIntlClientProvider locale={locale} messages={messages} timeZone="UTC">
      <QueryClientProvider client={client}>
        <LocalizedToastProvider>{children}</LocalizedToastProvider>
      </QueryClientProvider>
    </NextIntlClientProvider>
  );
}
