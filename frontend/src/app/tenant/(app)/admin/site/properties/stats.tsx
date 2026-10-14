'use client';
import { useTranslations } from 'next-intl';
import { MAX_STATS } from '@/lib/site/schema';
import type { StatsBlock } from '@/lib/site/types';
import { usePanelLocale } from './context';
import { ListEditor, LocalizedTextField, useLocalizedEdit } from './fields';
import type { FormProps } from './form-types';

export function StatsForm({ block, change }: FormProps<StatsBlock>) {
  const t = useTranslations('admin.site.properties');
  const { defaultLocale } = usePanelLocale();
  const ed = useLocalizedEdit();
  const { title, items } = block.props;
  return (
    <div className="grid gap-6">
      <LocalizedTextField label={t('labels.title')} value={title} path="title" onChange={(l, v, c) => change({ title: ed.optional(title, l, v) }, c)} />
      <ListEditor legend={t('stats.legend')} items={items} min={2} max={MAX_STATS} itemName={(n) => t('stats.item', { n })} addLabel={t('stats.add')}
        newItem={() => ({ value: { [defaultLocale]: t('stats.newValue') }, label: { [defaultLocale]: t('stats.newLabel') } })}
        onChange={(next, c) => change({ items: next }, c)}
        renderItem={(item, i, update) => (
          <>
            <LocalizedTextField label={t('labels.value')} value={item.value} path={`items.${i}.value`} required onChange={(l, v, c) => update({ ...item, value: ed.merge(item.value, l, v) }, c)} />
            <LocalizedTextField label={t('labels.statLabel')} value={item.label} path={`items.${i}.label`} required onChange={(l, v, c) => update({ ...item, label: ed.merge(item.label, l, v) }, c)} />
          </>
        )} />
    </div>
  );
}
