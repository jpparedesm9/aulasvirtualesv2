import { forwardRef, type TextareaHTMLAttributes } from 'react';
import { cn } from '@/lib/utils/cn';
import { inputClassName } from './input';

export interface TextareaProps extends TextareaHTMLAttributes<HTMLTextAreaElement> { invalid?: boolean }

export const Textarea = forwardRef<HTMLTextAreaElement, TextareaProps>(function Textarea({ className, invalid, 'aria-invalid': ariaInvalid, ...props }, ref) {
  return <textarea ref={ref} className={cn(inputClassName, 'h-auto min-h-28 resize-y py-5 leading-normal', className)} {...props} aria-invalid={invalid || ariaInvalid || undefined} />;
});
