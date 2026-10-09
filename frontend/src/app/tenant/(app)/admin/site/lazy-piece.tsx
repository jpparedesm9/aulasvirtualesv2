'use client';
import { useTranslations } from 'next-intl';
import { Component, lazy, Suspense, type ComponentType, type ErrorInfo, type ReactNode } from 'react';
import { Button, FormMessage, Spinner } from '@/components/ui';

function Pending() {
  const t = useTranslations('admin.site.chunk');
  return <p role="status" className="flex items-center gap-3 text-sm text-fg-muted"><Spinner />{t('loading')}</p>;
}

function Failed({ onRetry }: { onRetry: () => void }) {
  const t = useTranslations('admin.site.chunk');
  return (
    <div className="grid justify-items-start gap-3">
      <FormMessage tone="error">{t('error')}</FormMessage>
      <Button variant="secondary" size="sm" onClick={onRetry}>{t('retry')}</Button>
    </div>
  );
}

class Boundary extends Component<{ onRetry: () => void; children: () => ReactNode }, { failed: boolean }> {
  override state = { failed: false };
  static getDerivedStateFromError() { return { failed: true }; }
  override componentDidCatch(error: Error, _info: ErrorInfo) { console.error('[lazyPiece] no se pudo cargar o pintar la pieza del editor', error); }
  override render() {
    if (this.state.failed) return <Failed onRetry={() => { this.props.onRetry(); this.setState({ failed: false }); }} />;
    return this.props.children();
  }
}

/**
 * Pieza del editor que se descarga bajo demanda (React.lazy): mientras llega muestra un estado de carga accesible y, si el chunk falla,
 * un error con «Reintentar» que vuelve a pedirlo. `fallback` sustituye al estado de carga por defecto (p. ej. `null` en piezas pequeñas de la barra). Solo cuenta en el presupuesto de la ruta el chunk que de verdad se descarga.
 */
export function lazyPiece<P extends object>(load: () => Promise<ComponentType<P>>, fallback?: ReactNode): ComponentType<P> {
  const lazily = () => load().then((component) => ({ default: component }));
  let Lazy = lazy(lazily);
  return function LazyPiece(props: P) {
    return (
      <Boundary onRetry={() => { Lazy = lazy(lazily); }}>
        {() => <Suspense fallback={fallback === undefined ? <Pending /> : fallback}><Lazy {...props} /></Suspense>}
      </Boundary>
    );
  };
}
