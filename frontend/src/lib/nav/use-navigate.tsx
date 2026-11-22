'use client';
import { useRouter } from 'next/navigation';
import { createContext, useContext, useEffect, useMemo, useTransition, type ReactNode } from 'react';
import { beginNavigation } from './pending';

/**
 * Interface: Navigate
 *
 * `push` y `replace` por código con el feedback de navegación.
 */
interface Navigate { push: (href: string) => void; replace: (href: string) => void }
const NavigateContext = createContext<Navigate | null>(null);

/**
 * Function: NavigateProvider
 *
 * Dueño de la transición de navegación por código (`router.push/replace`). Vive mientras viva el shell: los diálogos y la paleta de
 * comandos se desmontan al cerrarse justo después de navegar, y si la transición fuese suya el aviso de «cargando» se perdería.
 * La pantalla anterior se mantiene hasta que llega la nueva y mientras tanto cuenta como pendiente (barra a 400 ms, esqueleto a 1 s).
 */
export function NavigateProvider({ children }: { children: ReactNode }) {
  const router = useRouter();
  const [pending, startTransition] = useTransition();
  useEffect(() => (pending ? beginNavigation() : undefined), [pending]);
  const value = useMemo<Navigate>(() => ({
    push: (href) => startTransition(() => router.push(href)),
    replace: (href) => startTransition(() => router.replace(href)),
  }), [router]);
  return <NavigateContext.Provider value={value}>{children}</NavigateContext.Provider>;
}

/**
 * Function: useNavigate
 *
 * Navegación por código con feedback. Fuera de un NavigateProvider (login, registro) navega igual, sin barra ni esqueleto.
 */
export function useNavigate(): Navigate {
  const shared = useContext(NavigateContext);
  const router = useRouter();
  return useMemo(() => shared ?? { push: (href) => router.push(href), replace: (href) => router.replace(href) }, [shared, router]);
}
