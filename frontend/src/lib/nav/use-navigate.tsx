'use client';
import { useRouter } from 'next/navigation';
import { createContext, useContext, useEffect, useMemo, useTransition, type ReactNode } from 'react';
import { beginNavigation } from './pending';

/**
 * Interface: Navigate
 *
 * `push` and `replace` from code with navigation feedback.
 */
interface Navigate { push: (href: string) => void; replace: (href: string) => void }
const NavigateContext = createContext<Navigate | null>(null);

/**
 * Function: NavigateProvider
 *
 * Owner of the navigation transition from code (`router.push/replace`). It lives as long as the shell lives: dialogs and the command
 * palette unmount when closed right after navigating, and if the transition were theirs the "loading" notice would be lost.
 * The previous screen stays until the new one arrives and in the meantime counts as pending (bar at 400 ms, skeleton at 1 s).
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
 * Navigation from code with feedback. Outside a NavigateProvider (login, sign-up) it navigates the same way, without bar or skeleton.
 */
export function useNavigate(): Navigate {
  const shared = useContext(NavigateContext);
  const router = useRouter();
  return useMemo(() => shared ?? { push: (href) => router.push(href), replace: (href) => router.replace(href) }, [shared, router]);
}
