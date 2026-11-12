'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** react-hook-form + zod + Select pesan ≈ 45 KB gzip: los formularios del perfil se cargan en un chunk aparte para que /profile respete el presupuesto de JS inicial. */
const fallback = () => (
  <div className="grid max-w-xl gap-7" aria-hidden>
    <Skeleton variant="text" className="w-1/3" /><Skeleton variant="rect" className="h-control" /><Skeleton variant="rect" className="h-control" />
  </div>
);

export const ProfileForm = dynamic(() => import('./profile-form').then((m) => m.ProfileForm), { loading: fallback });
export const PreferencesForm = dynamic(() => import('./preferences-form').then((m) => m.PreferencesForm), { loading: fallback });
export const ChangePasswordForm = dynamic(() => import('./change-password-form').then((m) => m.ChangePasswordForm), { loading: fallback });

/** El bloque de insignias (TanStack Query + lucide) se carga aparte para no engordar el JS inicial de /profile; el servidor deja el hueco anclado en `#badges`. */
export const BadgesSection = dynamic(() => import('./badges-section').then((m) => m.BadgesSection), { loading: () => <Skeleton variant="rect" className="h-40" aria-hidden /> });

/** «Cuentas vinculadas» (TanStack Query + diálogo): se carga aparte para no engordar el JS inicial de /profile. */
export const LinkedAccounts = dynamic(() => import('@/components/auth/linked-accounts').then((m) => m.LinkedAccounts), { loading: () => <Skeleton variant="rect" className="h-24" aria-hidden /> });
