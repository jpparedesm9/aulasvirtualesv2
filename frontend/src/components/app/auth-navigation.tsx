'use client';
import type { ReactNode } from 'react';
import { NavigateProvider } from '@/lib/nav/use-navigate';
import { CloudLoader } from './cloud-loader';
import { NavigationFeedback } from './navigation-feedback';

/**
 * Aviso de navegación del landing y de las pantallas de acceso y registro (sin shell): al salir de ellas hacia la app puede tardar.
 * Sin esqueleto y con la nube de la plataforma centrada en lugar de la barra (ADR-0130).
 */
const cloud = (label: string) => <CloudLoader label={label} />;

export function AuthNavigation({ children }: { children: ReactNode }) {
  return <NavigateProvider><NavigationFeedback skeleton={false} indicator={cloud}>{children}</NavigationFeedback></NavigateProvider>;
}
