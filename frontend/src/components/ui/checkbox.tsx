'use client';
import { Check } from 'lucide-react';
import { Checkbox as C } from 'radix-ui';
import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export interface CheckboxProps { id: string; checked: boolean | 'indeterminate'; onCheckedChange: (checked: boolean) => void; label?: ReactNode; description?: ReactNode; disabled?: boolean; className?: string; 'aria-describedby'?: string; 'aria-invalid'?: boolean; 'aria-required'?: boolean }

export function Checkbox({ id, checked, onCheckedChange, label, description, disabled, className, ...aria }: CheckboxProps) {
  return (
    <div className={cn('flex items-start gap-5', className)}>
      <C.Root id={id} checked={checked} onCheckedChange={(v) => onCheckedChange(v === true)} disabled={disabled} {...aria}
        className="mt-0.5 flex size-7 shrink-0 items-center justify-center rounded-xs border border-border-default bg-bg-surface transition-colors duration-150 hover:border-border-strong focus-visible:focus-ring data-[state=checked]:border-accent data-[state=checked]:bg-accent data-[state=indeterminate]:border-accent data-[state=indeterminate]:bg-accent disabled:opacity-50">
        <C.Indicator className="text-fg-on-brand"><Check className="size-icon-sm" strokeWidth={2} aria-hidden /></C.Indicator>
      </C.Root>
      {label ? (
        <div className="grid gap-0.5">
          <label htmlFor={id} className="text-sm font-medium text-fg-default">{label}</label>
          {description ? <p className="text-xs text-fg-muted">{description}</p> : null}
        </div>
      ) : null}
    </div>
  );
}
