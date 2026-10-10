'use client';
import { useEffect, useState } from 'react';
import type { AutosaveStatus } from './use-autosave';

/** Estados con cambios que ni el autoguardado ni el envío al desmontar pueden asegurar. */
const UNSAVEABLE: readonly AutosaveStatus[] = ['error', 'offline', 'conflict'];

/**
 * ¿Salir de la página pide confirmación? Sí si hay cambios que no se pueden asegurar o el documento es inválido CON cambios sin guardar
 * (estado distinto de `saved`: si el contenido coincide con lo guardado no hay nada que perder aunque `!valid`).
 */
export function shouldGuardLeave(valid: boolean, status: AutosaveStatus): boolean {
  return UNSAVEABLE.includes(status) || (!valid && status !== 'saved');
}

/**
 * Mientras `active` (cambios que no se pueden guardar), un clic normal en un enlace interno no navega: `target` guarda el destino para
 * que un diálogo pregunte. No cubre el botón «Atrás» del navegador (solo el aviso de cerrar la pestaña y el envío al desmontar).
 * Se ignoran clics con modificadores, enlaces a otra pestaña/origen, solo-hash y los de la vista previa (`data-canvas-block`).
 */
export function useLeaveGuard(active: boolean) {
  const [target, setTarget] = useState<string | null>(null);
  useEffect(() => {
    if (!active) return;
    const onClick = (e: MouseEvent) => {
      if (e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
      const a = e.target instanceof Element ? e.target.closest('a[href]') : null;
      if (!(a instanceof HTMLAnchorElement) || (a.target && a.target !== '_self') || a.hasAttribute('download') || a.closest('[data-canvas-block]')) return;
      const url = new URL(a.href, location.href);
      if (url.origin !== location.origin || (url.pathname === location.pathname && url.search === location.search)) return;
      e.preventDefault();
      e.stopPropagation();
      setTarget(url.pathname + url.search + url.hash);
    };
    document.addEventListener('click', onClick, true);
    return () => document.removeEventListener('click', onClick, true);
  }, [active]);
  return { target, stay: () => setTarget(null) };
}
