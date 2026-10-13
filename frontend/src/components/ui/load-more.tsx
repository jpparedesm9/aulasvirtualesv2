'use client';
import { useEffect, useRef } from 'react';
import { Button } from './button';

/**
 * «Ver más» con scroll infinito: al acercarse al final de la lista pide la página siguiente sola. El botón queda como respaldo
 * (teclado, sin `IntersectionObserver`, o tras un fallo con `paused`, que detiene la carga automática para no reintentar en bucle).
 */
export function LoadMore({ hasNextPage, isFetching, paused = false, onLoadMore, label }: {
  hasNextPage: boolean; isFetching: boolean; paused?: boolean; onLoadMore: () => void; label: string;
}) {
  const sentinel = useRef<HTMLDivElement>(null);
  const load = useRef(onLoadMore);
  useEffect(() => { load.current = onLoadMore; });

  useEffect(() => {
    const el = sentinel.current;
    if (!el || !hasNextPage || isFetching || paused || typeof IntersectionObserver === 'undefined') return;
    // Se vuelve a observar tras cada página: si el final sigue a la vista (página corta), el observador avisa de nuevo.
    const io = new IntersectionObserver((entries) => { if (entries.some((e) => e.isIntersecting)) load.current(); }, { rootMargin: '400px 0px' });
    io.observe(el);
    return () => io.disconnect();
  }, [hasNextPage, isFetching, paused]);

  if (!hasNextPage) return null;
  return (
    <div ref={sentinel} className="flex justify-center">
      <Button variant="secondary" loading={isFetching} onClick={onLoadMore}>{label}</Button>
    </div>
  );
}
