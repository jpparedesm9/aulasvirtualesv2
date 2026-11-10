'use client';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { NextIntlClientProvider, useTranslations, type AbstractIntlMessages } from 'next-intl';
import { useState, type ReactNode } from 'react';
import { ToastProvider } from '@/components/ui';
import type { DataSaverInitial } from '@/lib/data-saver/mode';
import { DataSaverProvider } from './data-saver';

/** Toast con la etiqueta de cierre localizada (debe ir dentro de NextIntlClientProvider). */
function LocalizedToastProvider({ children }: { children: ReactNode }) {
  const t = useTranslations('common');
  return <ToastProvider closeLabel={t('close')}>{children}</ToastProvider>;
}

/** Proveedores de raíz. `Tooltip` lleva su propio provider y la capa de Radix Toast se carga al primer toast:
 *  así ninguno de los dos entra en el JS inicial de todas las rutas (presupuesto en ADR-0010; `scripts/check-bundle.mjs` mide inicial + chunks lazy). */
export function Providers({ children, locale, messages, timeZone = 'UTC', dataSaver = { pref: 'auto', active: false } }: {
  children: ReactNode; locale: string; messages: AbstractIntlMessages;
  /** La zona que resolvió i18n/request.ts en el servidor (app/layout.tsx): misma zona en servidor y cliente, sin desajuste de hidratación. */
  timeZone?: string;
  /** Modo de ahorro de datos que resolvió `getDataSaver()` en el servidor (cookie `av_ds` + `Save-Data`). */
  dataSaver?: DataSaverInitial;
}) {
  const [client] = useState(() => new QueryClient({ defaultOptions: { queries: { staleTime: 30_000, retry: 1, refetchOnWindowFocus: false } } }));
  return (
    <NextIntlClientProvider locale={locale} messages={messages} timeZone={timeZone}>
      <QueryClientProvider client={client}>
        <DataSaverProvider initial={dataSaver}><LocalizedToastProvider>{children}</LocalizedToastProvider></DataSaverProvider>
      </QueryClientProvider>
    </NextIntlClientProvider>
  );
}
