import type { MouseEvent } from 'react';

/**
 * Function: isPlainClick
 *
 * Clic izquierdo «normal» en un enlace: sin tecla modificadora (esas abren pestaña o ventana) ni `preventDefault` previo.
 */
export const isPlainClick = (e: MouseEvent<HTMLElement>): boolean => !e.defaultPrevented && e.button === 0 && !e.metaKey && !e.ctrlKey && !e.shiftKey && !e.altKey;
