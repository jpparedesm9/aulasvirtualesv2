'use client';
import { Check, ChevronDown } from 'lucide-react';
import { Select as S } from 'radix-ui';
import { cn } from '@/lib/utils/cn';
import { inputClassName } from './input';

export interface SelectOption { value: string; label: string; disabled?: boolean }
export interface SelectProps {
  id?: string; name?: string; value: string; onValueChange: (value: string) => void; options: SelectOption[];
  placeholder?: string; invalid?: boolean; disabled?: boolean; className?: string;
  'aria-label'?: string; 'aria-describedby'?: string; 'aria-invalid'?: boolean; 'aria-required'?: boolean;
}

export function Select({ id, name, value, onValueChange, options, placeholder, invalid, disabled, className, ...aria }: SelectProps) {
  return (
    <S.Root value={value} onValueChange={onValueChange} name={name} disabled={disabled}>
      <S.Trigger id={id} aria-label={aria['aria-label']} aria-invalid={invalid || aria['aria-invalid'] || undefined} aria-describedby={aria['aria-describedby']} aria-required={aria['aria-required']}
        className={cn(inputClassName, 'inline-flex items-center justify-between gap-4 text-left data-[placeholder]:text-fg-muted', className)}>
        <S.Value placeholder={placeholder} />
        <S.Icon asChild><ChevronDown className="size-icon shrink-0 text-fg-subtle" strokeWidth={1.75} aria-hidden /></S.Icon>
      </S.Trigger>
      <S.Portal>
        <S.Content position="popper" sideOffset={6} className="z-50 min-w-[var(--radix-select-trigger-width)] overflow-hidden rounded-lg border border-border-subtle bg-bg-elevated p-2 shadow-lg">
          <S.Viewport>
            {options.map((o) => (
              <S.Item key={o.value} value={o.value} disabled={o.disabled}
                className="relative flex cursor-default select-none items-center rounded-sm py-4 pl-9 pr-5 text-sm text-fg-default outline-none data-[highlighted]:bg-fill-subtle data-[disabled]:opacity-50">
                <S.ItemIndicator className="absolute left-4 inline-flex"><Check className="size-icon text-accent" strokeWidth={1.75} aria-hidden /></S.ItemIndicator>
                <S.ItemText>{o.label}</S.ItemText>
              </S.Item>
            ))}
          </S.Viewport>
        </S.Content>
      </S.Portal>
    </S.Root>
  );
}
