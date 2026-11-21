'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { useBillingProfiles } from '@/lib/billing-profiles/hooks';
import type { ProfileScope } from '@/lib/billing-profiles/types';
import { LazyProfilesDialog } from './lazy-profiles-dialog';

/**
 * «Datos de facturación guardados: n · Gestionar» (spec §5.3): abre el administrador de perfiles del ámbito. Es un extra de la pantalla:
 * si la lectura falla o no está permitida no se pinta nada y la página no se entera. `onlyWithProfiles` oculta la línea mientras no haya ninguno.
 * El diálogo es el perezoso: su código no se descarga hasta el primer clic.
 */
export function ProfilesLine({ scope, onlyWithProfiles = false }: { scope: ProfileScope; onlyWithProfiles?: boolean }) {
  const t = useTranslations('billingProfiles.line');
  const { data } = useBillingProfiles(scope);
  const [open, setOpen] = useState(false);
  const [loaded, setLoaded] = useState(false);
  const count = data?.profiles?.length;
  if (count === undefined || (onlyWithProfiles && count === 0)) return null;
  return (
    <p className="text-sm text-fg-muted">
      {t('saved', { n: count })} ·{' '}
      <button type="button" className="font-medium text-fg-primary underline underline-offset-2 focus-visible:focus-ring" onClick={() => { setLoaded(true); setOpen(true); }}>{t('manage')}</button>
      {loaded ? <LazyProfilesDialog scope={scope} open={open} onOpenChange={setOpen} /> : null}
    </p>
  );
}
