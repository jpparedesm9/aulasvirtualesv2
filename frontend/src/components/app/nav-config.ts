import type { LucideIcon } from 'lucide-react';

export interface NavItemDef { href: string; label: string; icon: LucideIcon; pill?: string; dot?: boolean; exact?: boolean }
export interface NavSection { label?: string; items: NavItemDef[] }

export function isActive(href: string, currentPath: string, exact?: boolean): boolean {
  return exact ? currentPath === href : currentPath === href || currentPath.startsWith(`${href}/`);
}
