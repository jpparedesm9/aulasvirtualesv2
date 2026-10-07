import { forwardRef, type InputHTMLAttributes, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export const inputClassName = 'h-control w-full rounded-md border border-border-subtle bg-bg-surface px-6 text-sm text-fg-primary placeholder:text-fg-subtle transition-colors duration-150 hover:border-border-default focus-visible:focus-ring disabled:cursor-not-allowed disabled:bg-bg-sunken disabled:text-fg-disabled aria-invalid:border-status-danger';

export interface InputProps extends InputHTMLAttributes<HTMLInputElement> {
  leadingIcon?: ReactNode;
  trailing?: ReactNode;
  invalid?: boolean;
}

export const Input = forwardRef<HTMLInputElement, InputProps>(function Input({ className, leadingIcon, trailing, invalid, 'aria-invalid': ariaInvalid, ...props }, ref) {
  const input = (
    <input ref={ref} className={cn(inputClassName, leadingIcon && 'pl-10', trailing && 'pr-10', className)} {...props}
      aria-invalid={invalid || ariaInvalid || undefined} />
  );
  if (!leadingIcon && !trailing) return input;
  return (
    <div className="relative">
      {leadingIcon ? <span aria-hidden className="pointer-events-none absolute inset-y-0 left-0 flex w-10 items-center justify-center text-fg-subtle [&_svg]:size-icon">{leadingIcon}</span> : null}
      {input}
      {trailing ? <span className="absolute inset-y-0 right-0 flex w-10 items-center justify-center">{trailing}</span> : null}
    </div>
  );
});
