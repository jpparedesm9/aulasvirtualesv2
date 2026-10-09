'use client';
import { useTranslations } from 'next-intl';
import type { FaqBlock } from '@/lib/site/types';
import { usePanelLocale } from './context';
import { ListEditor, LocalizedTextArea, LocalizedTextField, withLocale } from './fields';
import type { FormProps } from './form-types';

export function FaqForm({ block, change }: FormProps<FaqBlock>) {
  const t = useTranslations('admin.site.properties');
  const { defaultLocale } = usePanelLocale();
  return (
    <ListEditor legend={t('faq.legend')} items={block.props.items} min={1} max={50} itemName={(n) => t('faq.item', { n })} addLabel={t('faq.add')}
      newItem={() => ({ question: { [defaultLocale]: t('faq.newQuestion') }, answer: { [defaultLocale]: t('faq.newAnswer') } })}
      onChange={(items) => change({ items })}
      renderItem={(item, _i, update) => (
        <>
          <LocalizedTextField label={t('labels.question')} value={item.question} required onChange={(l, v) => update({ ...item, question: withLocale(item.question, l, v, defaultLocale) })} />
          <LocalizedTextArea label={t('labels.answer')} value={item.answer} required markdown hint={t('markdownHint')}
            onChange={(l, v) => update({ ...item, answer: withLocale(item.answer, l, v, defaultLocale) })} />
        </>
      )} />
  );
}
