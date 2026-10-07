'use client';
import { Switch as S } from 'radix-ui';
import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export interface SwitchProps { id: string; checked: boolean; onCheckedChange: (v: boolean) => void; label?: ReactNode; disabled?: boolean; className?: string; 'aria-describedby'?: string; 'aria-invalid'?: boolean; 'aria-required'?: boolean }

export function Switch({ id, checked, onCheckedChange, label, disabled, className, ...aria }: SwitchProps) {
  return (
    <div className={cn('flex items-center gap-5', className)}>
      <S.Root id={id} checked={checked} onCheckedChange={onCheckedChange} disabled={disabled} {...aria}
        className="relative h-8 w-10 shrink-0 rounded-full bg-fill-subtle-hover transition-colors duration-150 focus-visible:focus-ring data-[state=checked]:bg-accent disabled:opacity-50">
        <S.Thumb className="block size-7 translate-x-0.5 rounded-full bg-bg-surface shadow-sm transition-transform duration-150 data-[state=checked]:translate-x-4.5" />
      </S.Root>
      {label ? <label htmlFor={id} className="text-sm font-medium text-fg-default">{label}</label> : null}
    </div>
  );
}
