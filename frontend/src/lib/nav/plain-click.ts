import type { MouseEvent } from 'react';

/**
 * Function: isPlainClick
 *
 * "Normal" left click on a link: no modifier key (those open a tab or window) and no prior `preventDefault`.
 */
export const isPlainClick = (e: MouseEvent<HTMLElement>): boolean => !e.defaultPrevented && e.button === 0 && !e.metaKey && !e.ctrlKey && !e.shiftKey && !e.altKey;
