'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** El formulario (interruptores, radios y lista de dominios) va en un chunk aparte: mismo criterio que `settings/lazy-settings-form.tsx`. */
export const LazySignInForm = dynamic(() => import('./sign-in-form').then((m) => m.SignInForm), {
  loading: () => (
    <div className="grid max-w-2xl gap-7" aria-hidden>
      <Skeleton variant="rect" className="h-24" /><Skeleton variant="rect" className="h-40" /><Skeleton variant="rect" className="h-40" />
    </div>
  ),
});
