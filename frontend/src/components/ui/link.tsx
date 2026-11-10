import type { LinkProps as NextLinkProps } from 'next/link';
import { forwardRef, type AnchorHTMLAttributes } from 'react';
import { LinkPendingReporter } from '@/lib/nav/link-pending';
import { cn } from '@/lib/utils/cn';
import { AppLink } from './app-link';
import { buttonVariants, type ButtonProps } from './button';

export interface LinkProps extends Omit<AnchorHTMLAttributes<HTMLAnchorElement>, 'href'>, Pick<NextLinkProps, 'href' | 'prefetch' | 'replace' | 'scroll'> {
  variant?: 'inline' | 'button';
  buttonVariant?: ButtonProps['variant'];
  size?: ButtonProps['size'];
}

export const Link = forwardRef<HTMLAnchorElement, LinkProps>(function Link({ className, variant = 'inline', buttonVariant = 'primary', size = 'md', children, ...props }, ref) {
  const classes = variant === 'button'
    ? buttonVariants({ variant: buttonVariant, size })
    : 'rounded-sm font-medium text-fg-link underline-offset-4 hover:text-fg-link-hover hover:underline focus-visible:focus-ring';
  return <AppLink ref={ref} data-variant={variant === 'button' ? buttonVariant : 'inline'} className={cn(classes, className)} {...props}>{children}<LinkPendingReporter /></AppLink>;
});
