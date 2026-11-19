'use client';
import { useTranslations } from 'next-intl';
import type { ReactNode } from 'react';
import { NAV_DELAYS, useDelayedFlag, usePendingNavigation } from '@/lib/nav/pending';
import { cn } from '@/lib/utils/cn';
import { PageSkeleton } from './page-skeleton';

/**
 * Feedback de navegación sin `loading.tsx` (que fuerza ~300 ms de espera aunque el backend responda antes): si la página nueva llega
 * rápido se renderiza directa; si tarda, barra superior a los 400 ms y esqueleto sobre la página anterior (sin desmontarla) a 1 s.
 * `skeleton={false}` (pantallas de acceso, sin página que atenuar): solo la barra.
 */
export function NavigationFeedback({ children, skeleton: withSkeleton = true, indicator }: {
  children: ReactNode; skeleton?: boolean;
  /**
   * Sustituye a la barra, al mismo umbral de 400 ms; recibe el texto «Cargando…». El landing y las pantallas de acceso pasan la nube
   * (`AuthNavigation`, ADR-0130). Es una función y no un import para que la nube no entre en el JS de las páginas del sistema.
   */
  indicator?: (label: string) => ReactNode;
}) {
  const t = useTranslations('common');
  const pending = usePendingNavigation();
  const bar = useDelayedFlag(pending, NAV_DELAYS.bar);
  const skeleton = useDelayedFlag(pending && withSkeleton, NAV_DELAYS.skeleton);
  return (
    <>
      {bar && indicator ? indicator(t('loading')) : null}
      {bar && !indicator ? (
        <>
          <div data-testid="nav-progress" aria-hidden="true" className="fixed inset-x-0 top-0 z-50 h-0.5 overflow-hidden bg-accent-soft">
            <div className="h-full w-1/3 animate-pulse bg-accent motion-reduce:animate-none" />
          </div>
          <span role="status" className="sr-only">{t('loading')}</span>
        </>
      ) : null}
      <div data-testid="nav-content" aria-busy={skeleton || undefined} className={cn('relative', skeleton && 'opacity-60 transition-opacity duration-150 motion-reduce:transition-none')}>
        {children}
        {skeleton ? <div data-testid="nav-skeleton" className="absolute inset-0 bg-bg-app"><PageSkeleton /></div> : null}
      </div>
    </>
  );
}
