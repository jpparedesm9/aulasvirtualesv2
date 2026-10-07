'use client';
import { Popover as P } from 'radix-ui';
import type { ComponentProps } from 'react';
import { cn } from '@/lib/utils/cn';

export const Popover = P.Root;
export const PopoverTrigger = P.Trigger;
export function PopoverContent({ className, sideOffset = 6, ...p }: ComponentProps<typeof P.Content>) {
  return <P.Portal><P.Content sideOffset={sideOffset} className={cn('z-50 w-72 rounded-lg border border-border-subtle bg-bg-elevated p-6 shadow-lg outline-none duration-150 data-[state=open]:animate-in data-[state=open]:fade-in-0 motion-reduce:animate-none', className)} {...p} /></P.Portal>;
}
