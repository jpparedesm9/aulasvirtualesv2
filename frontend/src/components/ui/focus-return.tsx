'use client';
import { useCallback, useEffect, useRef, useState } from 'react';

/**
 * Devuelve el foco a quien abrió un diálogo, una hoja o la paleta de comandos.
 *
 * Radix solo devuelve el foco al `Trigger` del propio componente. Muchos diálogos se controlan con `open` desde un botón o una fila (sin `Trigger`), y
 * entonces el foco caía en <body> al cerrar (WCAG 2.4.3). `capture` es un elemento invisible que va DENTRO del contenido: su primer render ocurre antes de que
 * nada mueva el foco (ni siquiera un `autoFocus` del contenido), así que `document.activeElement` aún es quien abrió. `onCloseAutoFocus` va al contenido de Radix:
 * respeta al del llamador si cancela el evento y no roba el foco si algo ya lo tomó o si quien abrió ya no está en la página.
 */
export function useFocusReturn(onCloseAutoFocus?: (event: Event) => void) {
  const opener = useRef<HTMLElement | null>(null);
  const remember = useCallback((el: HTMLElement | null) => { opener.current = el; }, []);
  const onClose = useCallback((event: Event) => {
    onCloseAutoFocus?.(event);
    if (event.defaultPrevented) return;
    const el = opener.current;
    if (el?.isConnected && (!document.activeElement || document.activeElement === document.body)) {
      event.preventDefault();
      el.focus();
    }
  }, [onCloseAutoFocus]);
  return { onCloseAutoFocus: onClose, capture: <CaptureOpener onCapture={remember} /> };
}

function CaptureOpener({ onCapture }: { onCapture: (el: HTMLElement | null) => void }) {
  const [opener] = useState(() => (typeof document !== 'undefined' && document.activeElement instanceof HTMLElement && document.activeElement !== document.body ? document.activeElement : null));
  useEffect(() => { onCapture(opener); }, [opener, onCapture]);
  return null;
}
