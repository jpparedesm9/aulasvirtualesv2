import { forwardRef, type ButtonHTMLAttributes, type ReactNode } from 'react';
import { Slot } from 'radix-ui';
import { cva, type VariantProps } from 'class-variance-authority';
import { cn } from '@/lib/utils/cn';
import { Spinner } from './spinner';

export const buttonVariants = cva(
  'inline-flex items-center justify-center gap-4 whitespace-nowrap font-medium tracking-tight transition-[color,background-color,border-color,box-shadow,transform] duration-150 ease-out-strong select-none focus-visible:focus-ring active:scale-[0.98] disabled:pointer-events-none disabled:opacity-50',
  {
    variants: {
      variant: {
        primary: 'bg-accent text-fg-on-brand hover:bg-accent-hover active:bg-accent-hover',
        secondary: 'bg-fill-subtle text-fg-primary ring-1 ring-inset ring-border-subtle hover:bg-fill-subtle-hover',
        ghost: 'bg-transparent text-fg-default hover:bg-fill-subtle',
        // Iris gradient with fixed white text (the tenant theme cannot change its contrast): white on iris-600 is 6.99:1, on iris-700 9.01:1, on iris-800 11.38:1.
        ai: 'bg-gradient-to-br from-iris-600 to-iris-700 text-white hover:from-iris-700 hover:to-iris-800 active:from-iris-700 active:to-iris-800',
        strong: 'bg-fill-strong text-fg-on-strong hover:bg-fill-strong-hover',
        danger: 'bg-bg-surface text-status-danger-fg ring-1 ring-inset ring-status-danger/40 hover:bg-status-danger-soft',
      },
      size: {
        sm: 'min-h-control-sm rounded-sm px-5 text-sm',
        md: 'h-control rounded-md px-6 text-sm',
        lg: 'h-control-lg rounded-lg px-8 text-base',
      },
      iconOnly: { true: 'px-0 aspect-square', false: '' },
    },
    defaultVariants: { variant: 'primary', size: 'md', iconOnly: false },
  },
);

export interface ButtonProps extends ButtonHTMLAttributes<HTMLButtonElement>, VariantProps<typeof buttonVariants> {
  loading?: boolean;
  leading?: ReactNode;
  trailing?: ReactNode;
  asChild?: boolean;
}

export const Button = forwardRef<HTMLButtonElement, ButtonProps>(function Button(
  { className, variant, size, iconOnly, loading = false, leading, trailing, asChild = false, disabled, children, type = 'button', ...props }, ref,
) {
  const Comp = asChild ? Slot.Root : 'button';
  return (
    <Comp
      ref={ref}
      type={asChild ? undefined : type}
      data-variant={variant ?? 'primary'}
      data-size={size ?? 'md'}
      data-loading={loading || undefined}
      aria-busy={loading || undefined}
      disabled={disabled || loading}
      className={cn(buttonVariants({ variant, size, iconOnly }), className)}
      {...props}
    >
      {loading ? <Spinner /> : leading}
      {children}
      {!loading && trailing}
    </Comp>
  );
});
