'use client';
import { useTranslations } from 'next-intl';
import { MAX_TESTIMONIALS } from '@/lib/site/schema';
import type { TestimonialItem, TestimonialsBlock } from '@/lib/site/types';
import { usePanelLocale } from './context';
import { ListEditor, LocalizedTextArea, LocalizedTextField, useLocalizedEdit, withOptional } from './fields';
import type { FormProps } from './form-types';

export function TestimonialsForm({ block, change }: FormProps<TestimonialsBlock>) {
  const t = useTranslations('admin.site.properties');
  const { defaultLocale } = usePanelLocale();
  const ed = useLocalizedEdit();
  const { title, items } = block.props;
  return (
    <div className="grid gap-6">
      <LocalizedTextField label={t('labels.title')} value={title} path="title" onChange={(l, v, c) => change({ title: ed.optional(title, l, v) }, c)} />
      <ListEditor legend={t('testimonials.legend')} items={items} min={1} max={MAX_TESTIMONIALS} itemName={(n) => t('testimonials.item', { n })} addLabel={t('testimonials.add')}
        newItem={(): TestimonialItem => ({ quote: { [defaultLocale]: t('testimonials.newQuote') }, name: { [defaultLocale]: t('testimonials.newName') } })}
        onChange={(next, c) => change({ items: next }, c)}
        renderItem={(item, i, update) => (
          <>
            <LocalizedTextArea label={t('labels.quote')} value={item.quote} path={`items.${i}.quote`} required onChange={(l, v, c) => update({ ...item, quote: ed.merge(item.quote, l, v) }, c)} />
            <LocalizedTextField label={t('labels.name')} value={item.name} path={`items.${i}.name`} required onChange={(l, v, c) => update({ ...item, name: ed.merge(item.name, l, v) }, c)} />
            <LocalizedTextField label={t('labels.role')} value={item.role} path={`items.${i}.role`} onChange={(l, v, c) => update(withOptional(item, 'role', ed.merge(item.role, l, v)), c)} />
          </>
        )} />
    </div>
  );
}
