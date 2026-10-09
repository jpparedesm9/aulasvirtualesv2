'use client';
import { useTranslations } from 'next-intl';
import { ICONS } from '@/components/site/blocks/features';
import type { FeaturesBlock, SiteIcon } from '@/lib/site/types';
import { usePanelLocale } from './context';
import { ListEditor, LocalizedTextArea, LocalizedTextField, SelectField, useLocalizedEdit } from './fields';
import type { FormProps } from './form-types';
import { useIconOptions } from './options';

export function FeaturesForm({ block, change }: FormProps<FeaturesBlock>) {
  const t = useTranslations('admin.site.properties');
  const { defaultLocale } = usePanelLocale();
  const ed = useLocalizedEdit();
  const iconOptions = useIconOptions();
  return (
    <ListEditor legend={t('features.legend')} items={block.props.columns} min={2} max={4} itemName={(n) => t('features.item', { n })} addLabel={t('features.add')}
      newItem={() => ({ icon: 'star' as SiteIcon, title: { [defaultLocale]: t('features.newTitle') }, text: { [defaultLocale]: t('features.newText') } })}
      onChange={(columns, c) => change({ columns }, c)}
      renderItem={(col, i, update) => {
        const Icon = ICONS[col.icon];
        return (
          <>
            <SelectField label={t('labels.icon')} value={col.icon} options={iconOptions} onChange={(icon) => update({ ...col, icon: icon as SiteIcon })}
              preview={Icon ? <Icon strokeWidth={1.75} /> : null} />
            <LocalizedTextField label={t('labels.title')} value={col.title} path={`columns.${i}.title`} required onChange={(l, v, c) => update({ ...col, title: ed.merge(col.title, l, v) }, c)} />
            <LocalizedTextArea label={t('labels.text')} value={col.text} path={`columns.${i}.text`} required onChange={(l, v, c) => update({ ...col, text: ed.merge(col.text, l, v) }, c)} />
          </>
        );
      }} />
  );
}
