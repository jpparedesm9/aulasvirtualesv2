import { clsx, type ClassValue } from 'clsx';
import { extendTailwindMerge } from 'tailwind-merge';

/**
 * Constant: twMerge
 *
 * Own tokens from `styles/tailwind.css` that tailwind-merge must recognize so as not to confuse them
 * (e.g. `text-stat` is a size, not a color) and to deduplicate `size-icon` vs `size-6`.
 */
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

/**
 * Function: cn
 *
 * Joins conditional classes (clsx) and resolves Tailwind conflicts with the own tokens (<twMerge>); the last class wins.
 */
export function cn(...inputs: ClassValue[]): string {
  return twMerge(clsx(inputs));
}
