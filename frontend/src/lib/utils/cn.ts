import { clsx, type ClassValue } from 'clsx';
import { extendTailwindMerge } from 'tailwind-merge';

// Tokens propios de `styles/tailwind.css` que tailwind-merge debe reconocer para no confundirlos
// (p. ej. `text-stat` es un tamaño, no un color) y para deduplicar `size-icon` vs `size-6`.
const twMerge = extendTailwindMerge({
  extend: {
    theme: {
      text: ['2xs', 'stat'],
      spacing: [
        'icon-sm', 'icon', 'icon-lg', 'control-sm', 'control', 'control-lg',
        'avatar-sm', 'avatar-md', 'avatar-lg', 'avatar-xl',
      ],
    },
  },
});

export function cn(...inputs: ClassValue[]): string {
  return twMerge(clsx(inputs));
}
