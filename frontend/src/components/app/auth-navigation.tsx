'use client';
import type { ReactNode } from 'react';
import { NavigateProvider } from '@/lib/nav/use-navigate';
import { NavigationFeedback } from './navigation-feedback';

/** Barra de navegación para las pantallas de acceso y registro (sin shell): al salir de ellas hacia la app puede tardar. Sin esqueleto. */
export function AuthNavigation({ children }: { children: ReactNode }) {
  return <NavigateProvider><NavigationFeedback skeleton={false}>{children}</NavigationFeedback></NavigateProvider>;
}
