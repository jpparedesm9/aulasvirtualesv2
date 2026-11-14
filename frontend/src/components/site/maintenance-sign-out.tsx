'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Button } from '@/components/ui';
import { clearUploads } from '@/lib/material/video-uploads';
import { browserStorage, clearAllQuizStorage } from '@/lib/quiz/browser-storage';

/** «Cerrar sesión» de la pantalla de mantenimiento (/api/auth/logout nunca se bloquea). Navegación completa a /login, como el resto de salidas. */
export function MaintenanceSignOut() {
  const t = useTranslations('site.maintenance');
  const [busy, setBusy] = useState(false);
  const signOut = async () => {
    setBusy(true);
    clearUploads();
    clearAllQuizStorage(browserStorage());
    await fetch('/bff/auth/logout', { method: 'POST', credentials: 'same-origin' }).catch(() => undefined);
    // eslint-disable-next-line @next/next/no-location-assign-relative-destination
    window.location.assign('/login');
  };
  return <Button variant="ghost" onClick={() => void signOut()} disabled={busy}>{t('signOut')}</Button>;
}
