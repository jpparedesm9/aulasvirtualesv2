'use client';
import { forwardRef, useState } from 'react';
import { Eye, EyeOff } from 'lucide-react';
import { Input, type InputProps } from './input';

export interface PasswordInputProps extends Omit<InputProps, 'type' | 'trailing'> { showLabel?: string; hideLabel?: string }

export const PasswordInput = forwardRef<HTMLInputElement, PasswordInputProps>(function PasswordInput({ showLabel = 'Mostrar contraseña', hideLabel = 'Ocultar contraseña', ...props }, ref) {
  const [visible, setVisible] = useState(false);
  return (
    <Input ref={ref} type={visible ? 'text' : 'password'} autoComplete={props.autoComplete ?? 'current-password'}
      trailing={
        <button type="button" aria-pressed={visible} aria-label={visible ? hideLabel : showLabel} onClick={() => setVisible((v) => !v)}
          className="rounded-sm p-2 text-fg-subtle transition-colors duration-150 hover:text-fg-primary focus-visible:focus-ring">
          {visible ? <EyeOff className="size-icon" strokeWidth={1.75} aria-hidden /> : <Eye className="size-icon" strokeWidth={1.75} aria-hidden />}
        </button>
      }
      {...props} />
  );
});
