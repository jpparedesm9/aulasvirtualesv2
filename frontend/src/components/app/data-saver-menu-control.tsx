'use client';
import { useTranslations } from 'next-intl';
import { DropdownMenuLabel, DropdownMenuRadioGroup, DropdownMenuRadioItem } from '@/components/ui/dropdown-menu';
import { DATA_SAVER_PREFS, type DataSaverPref } from '@/lib/data-saver/mode';
import { useDataSaver } from './data-saver';

/** Las tres posiciones como opciones `menuitemradio` dentro del menú de usuario (separado del grupo de radios para no meter ese en el JS de todas las rutas). */
export function DataSaverMenuControl() {
  const t = useTranslations('common.dataSaver');
  const { pref, setPref } = useDataSaver();
  return (
    <DropdownMenuRadioGroup value={pref} onValueChange={(v) => setPref(v as DataSaverPref)} aria-label={t('label')}>
      <DropdownMenuLabel>{t('label')}</DropdownMenuLabel>
      {DATA_SAVER_PREFS.map((p) => <DropdownMenuRadioItem key={p} value={p}>{t(p)}</DropdownMenuRadioItem>)}
    </DropdownMenuRadioGroup>
  );
}
