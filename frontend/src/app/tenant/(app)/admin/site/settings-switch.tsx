'use client';
import { useTranslations } from 'next-intl';
import { Switch } from '@/components/ui';

/** «Mostrar la portada también a quien ya ingresó». Va en su propio chunk: el interruptor de Radix no cabe en el presupuesto del editor. */
export function ShowToSignedInSwitch({ checked, disabled, onChange }: { checked: boolean; disabled: boolean; onChange: (value: boolean) => void }) {
  const t = useTranslations('admin.site.publish');
  return <Switch id="site-show-signed-in" checked={checked} disabled={disabled} onCheckedChange={onChange} label={t('showToSignedIn')} />;
}
