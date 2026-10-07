'use client';
import { Tabs as T } from 'radix-ui';
import type { ComponentProps } from 'react';
import { cn } from '@/lib/utils/cn';

export const Tabs = T.Root;
export function TabsList({ className, ...p }: ComponentProps<typeof T.List>) { return <T.List className={cn('inline-flex h-control items-center gap-2 rounded-md bg-fill-subtle p-2', className)} {...p} />; }
export function TabsTrigger({ className, ...p }: ComponentProps<typeof T.Trigger>) {
  return <T.Trigger className={cn('inline-flex h-control-sm items-center rounded-sm px-5 text-sm font-medium text-fg-muted transition-colors duration-150 focus-visible:focus-ring data-[state=active]:bg-bg-surface data-[state=active]:text-fg-primary data-[state=active]:shadow-xs', className)} {...p} />;
}
export function TabsContent({ className, ...p }: ComponentProps<typeof T.Content>) { return <T.Content className={cn('mt-6 focus-visible:focus-ring', className)} {...p} />; }
