import { forwardRef } from 'react';
import { Button, type ButtonProps } from './button';

export interface IconButtonProps extends Omit<ButtonProps, 'iconOnly' | 'leading' | 'trailing' | 'aria-label' | 'variant'> {
  label: string;
  variant?: 'secondary' | 'ghost';
}

export const IconButton = forwardRef<HTMLButtonElement, IconButtonProps>(function IconButton({ label, variant = 'secondary', size = 'md', children, ...props }, ref) {
  return (
    <Button ref={ref} iconOnly variant={variant} size={size} aria-label={label} title={label} {...props}>
      {children}
    </Button>
  );
});
