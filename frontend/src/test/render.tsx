import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, type RenderOptions } from '@testing-library/react';
import { NextIntlClientProvider } from 'next-intl';
import { useState, type ReactElement, type ReactNode } from 'react';
import es from '../../messages/es.json';
import { ToastProvider, TooltipProvider } from '@/components/ui';

function Providers({ children }: { children: ReactNode }) {
  const [client] = useState(() => new QueryClient({ defaultOptions: { queries: { retry: false } } }));
  return (
    <NextIntlClientProvider locale="es" messages={es} timeZone="UTC">
      <QueryClientProvider client={client}><TooltipProvider><ToastProvider>{children}</ToastProvider></TooltipProvider></QueryClientProvider>
    </NextIntlClientProvider>
  );
}

export function renderWithProviders(ui: ReactElement, options?: RenderOptions) {
  return render(ui, { wrapper: Providers, ...options });
}

export * from '@testing-library/react';
export { default as userEvent } from '@testing-library/user-event';
