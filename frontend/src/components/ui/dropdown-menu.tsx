'use client';
import { Check, ChevronRight } from 'lucide-react';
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

/** Submenú (p. ej. «Apartado › …»): se abre con clic, flecha derecha o al pasar el puntero. */
export const DropdownMenuSub = M.Sub;
export function DropdownMenuSubTrigger({ className, children, ...p }: ComponentProps<typeof M.SubTrigger>) {
  return (
    <M.SubTrigger className={cn(menuItemClassName, 'text-fg-default data-[state=open]:bg-fill-subtle', className)} {...p}>
      {children}<ChevronRight aria-hidden strokeWidth={1.75} className="ml-auto" />
    </M.SubTrigger>
  );
}
export function DropdownMenuSubContent({ className, sideOffset = 4, ...p }: ComponentProps<typeof M.SubContent>) {
  return <M.Portal><M.SubContent sideOffset={sideOffset} className={cn(menuContentClassName, className)} {...p} /></M.Portal>;
}
/** Opción marcable (`menuitemcheckbox` con `aria-checked`); la marca ocupa siempre su hueco para que los textos queden alineados. */
export function DropdownMenuCheckboxItem({ className, children, ...p }: ComponentProps<typeof M.CheckboxItem>) {
  return (
    <M.CheckboxItem className={cn(menuItemClassName, 'text-fg-default', className)} {...p}>
      <span className="inline-flex size-icon shrink-0 items-center justify-center"><M.ItemIndicator><Check aria-hidden strokeWidth={1.75} /></M.ItemIndicator></span>
      {children}
    </M.CheckboxItem>
  );
}

/** Grupo de opciones excluyentes (`menuitemradio`); `DropdownMenuRadioItem` lleva la marca de la elegida en su hueco fijo. */
export const DropdownMenuRadioGroup = M.RadioGroup;
export function DropdownMenuRadioItem({ className, children, ...p }: ComponentProps<typeof M.RadioItem>) {
  return (
    <M.RadioItem className={cn(menuItemClassName, 'text-fg-default', className)} {...p}>
      <span className="inline-flex size-icon shrink-0 items-center justify-center"><M.ItemIndicator><Check aria-hidden strokeWidth={1.75} /></M.ItemIndicator></span>
      {children}
    </M.RadioItem>
  );
}
