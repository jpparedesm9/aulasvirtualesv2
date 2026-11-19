'use client';
import type { AnchorHTMLAttributes } from 'react';
import { leavePage } from '@/lib/nav/pending';
import { isPlainClick } from '@/lib/nav/plain-click';

/**
 * Enlace normal (navegación completa, p. ej. al proveedor de acceso) que avisa de que la página se va: con `NavigationFeedback` en
 * modo nube, la nube aparece si el destino tarda. Un clic con tecla modificadora abre otra pestaña y no cuenta.
 */
export function LeavingLink({ onClick, ...props }: AnchorHTMLAttributes<HTMLAnchorElement>) {
  return <a {...props} onClick={(e) => { onClick?.(e); if (isPlainClick(e)) leavePage(); }} />;
}
