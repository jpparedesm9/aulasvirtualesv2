'use client';
import { RadioGroup as R } from 'radix-ui';
import { useId, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

/** `describedBy`: id de un texto fuera de la opción que la describe (p. ej. por qué está deshabilitada, legible sin atenuar). */
export interface RadioOption { value: string; label: ReactNode; description?: ReactNode; disabled?: boolean; describedBy?: string }
export interface RadioGroupProps { value: string; onValueChange: (v: string) => void; options: RadioOption[]; name?: string; orientation?: 'vertical' | 'horizontal'; 'aria-label'?: string; 'aria-labelledby'?: string; 'aria-describedby'?: string; 'aria-invalid'?: boolean; className?: string }

export function RadioGroup({ value, onValueChange, options, name, orientation = 'vertical', className, ...aria }: RadioGroupProps) {
  const uid = useId();
  return (
    <R.Root value={value} onValueChange={onValueChange} name={name} orientation={orientation} {...aria}
      className={cn('grid gap-5', orientation === 'horizontal' && 'sm:grid-flow-col sm:auto-cols-fr', className)}>
      {options.map((o) => {
        const id = `${uid}-${o.value}`;
        return (
          <label key={o.value} htmlFor={id} className={cn('flex cursor-pointer items-start gap-5 rounded-lg border border-border-subtle bg-bg-surface p-6 transition-colors duration-150 hover:border-border-default has-[[data-state=checked]]:border-accent has-[[data-state=checked]]:bg-accent-soft', o.disabled && 'cursor-not-allowed opacity-50')}>
            <R.Item id={id} value={o.value} disabled={o.disabled} aria-describedby={o.describedBy}
              className="mt-0.5 flex size-7 shrink-0 items-center justify-center rounded-full border border-border-default bg-bg-surface focus-visible:focus-ring data-[state=checked]:border-accent">
              <R.Indicator className="size-2.5 rounded-full bg-accent" />
            </R.Item>
            <span className="grid gap-0.5">
              <span className="text-sm font-medium text-fg-primary">{o.label}</span>
              {o.description ? <span className="text-xs text-fg-muted">{o.description}</span> : null}
            </span>
          </label>
        );
      })}
    </R.Root>
  );
}
