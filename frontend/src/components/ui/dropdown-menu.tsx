'use client';
import { DropdownMenu as M } from 'radix-ui';
import type { ComponentProps } from 'react';
import { cn } from '@/lib/utils/cn';

export const DropdownMenu = M.Root;
export const DropdownMenuTrigger = M.Trigger;

export const menuContentClassName = 'z-50 min-w-48 overflow-hidden rounded-lg border border-border-subtle bg-bg-elevated p-2 shadow-lg duration-150 data-[state=open]:animate-in data-[state=open]:fade-in-0 data-[state=open]:zoom-in-95 motion-reduce:animate-none';
export const menuItemClassName = 'relative flex cursor-default select-none items-center gap-4 rounded-sm px-5 py-4 text-sm outline-none transition-colors duration-150 data-[highlighted]:bg-fill-subtle data-[disabled]:pointer-events-none data-[disabled]:opacity-50 [&_svg]:size-icon';

export function DropdownMenuContent({ className, sideOffset = 6, ...p }: ComponentProps<typeof M.Content>) {
  return <M.Portal><M.Content sideOffset={sideOffset} className={cn(menuContentClassName, className)} {...p} /></M.Portal>;
}
export function DropdownMenuItem({ className, tone = 'default', ...p }: ComponentProps<typeof M.Item> & { tone?: 'default' | 'danger' }) {
  return <M.Item className={cn(menuItemClassName, tone === 'danger' ? 'text-status-danger-fg data-[highlighted]:bg-status-danger-soft' : 'text-fg-default', className)} {...p} />;
}
export function DropdownMenuSeparator({ className, ...p }: ComponentProps<typeof M.Separator>) { return <M.Separator className={cn('my-2 h-px bg-border-subtle', className)} {...p} />; }
export function DropdownMenuLabel({ className, ...p }: ComponentProps<typeof M.Label>) { return <M.Label className={cn('ds-overline px-5 py-4', className)} {...p} />; }
