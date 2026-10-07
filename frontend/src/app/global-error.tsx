'use client';
// Sin NextIntlClientProvider (reemplaza el layout raíz): último recurso, texto fijo en español a propósito.

export default function GlobalError({ reset }: { error: Error & { digest?: string }; reset: () => void }) {
  return (
    <html lang="es">
      <body className="min-h-dvh bg-bg-app text-fg-default">
        <main className="mx-auto flex min-h-dvh max-w-md flex-col items-center justify-center gap-4 p-8 text-center">
          <h1 className="text-xl font-semibold text-fg-primary">Algo ha fallado</h1>
          <p className="text-fg-muted">Inténtalo de nuevo. Si el problema sigue, contacta con tu institución.</p>
          <button type="button" onClick={reset} className="rounded-md bg-accent px-6 py-3 font-medium text-fg-on-brand hover:bg-accent-hover focus-visible:focus-ring">Reintentar</button>
        </main>
      </body>
    </html>
  );
}
