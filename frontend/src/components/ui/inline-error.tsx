import { FormMessage, type FormMessageProps } from './form-message';

export function InlineError(props: Omit<FormMessageProps, 'tone'>) {
  return <FormMessage tone="error" {...props} />;
}
