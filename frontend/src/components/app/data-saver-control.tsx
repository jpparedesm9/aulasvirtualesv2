'use client';
import { useTranslations } from 'next-intl';
import { RadioGroup } from '@/components/ui/radio-group';
import { DATA_SAVER_PREFS, type DataSaverPref } from '@/lib/data-saver/mode';
import { useDataSaver } from './data-saver';

/** Interruptor de tres posiciones como grupo de radios (/profile). El del menú de usuario es `DataSaverMenuControl`. */
export function DataSaverControl() {
  const t = useTranslations('common.dataSaver');
  const { pref, setPref } = useDataSaver();
  return <RadioGroup aria-label={t('label')} orientation="horizontal" value={pref} onValueChange={(v) => setPref(v as DataSaverPref)} options={DATA_SAVER_PREFS.map((p) => ({ value: p, label: t(p) }))} />;
}
