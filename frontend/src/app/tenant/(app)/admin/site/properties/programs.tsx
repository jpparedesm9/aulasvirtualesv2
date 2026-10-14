'use client';
import { Plus } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { Button } from '@/components/ui';
import { MAX_PROGRAMS } from '@/lib/site/schema';
import type { ProgramItem, ProgramsBlock } from '@/lib/site/types';
import { lazyPiece } from '../lazy-piece';
import { usePanelLocale } from './context';
import { ButtonFieldset, ListEditor, LocalizedTextArea, LocalizedTextField, useLocalizedEdit, withOptional } from './fields';
import type { FormProps } from './form-types';

const ImageValueEditor = lazyPiece(() => import('./image-field').then((m) => m.ImageValueEditor));

export function ProgramsForm({ block, change }: FormProps<ProgramsBlock>) {
  const t = useTranslations('admin.site.properties');
  const { defaultLocale } = usePanelLocale();
  const ed = useLocalizedEdit();
  const { title, text, items } = block.props;
  return (
    <div className="grid gap-6">
      <LocalizedTextField label={t('labels.title')} value={title} path="title" onChange={(l, v, c) => change({ title: ed.optional(title, l, v) }, c)} />
      <LocalizedTextArea label={t('labels.intro')} value={text} path="text" onChange={(l, v, c) => change({ text: ed.optional(text, l, v) }, c)} />
      <ListEditor legend={t('programs.legend')} items={items} min={1} max={MAX_PROGRAMS} itemName={(n) => t('programs.item', { n })} addLabel={t('programs.add')}
        newItem={(): ProgramItem => ({ title: { [defaultLocale]: t('programs.newTitle') }, text: { [defaultLocale]: t('programs.newText') } })}
        onChange={(next, c) => change({ items: next }, c)}
        renderItem={(item, i, update) => {
          const { link } = item;
          return (
            <>
              <LocalizedTextField label={t('labels.title')} value={item.title} path={`items.${i}.title`} required onChange={(l, v, c) => update({ ...item, title: ed.merge(item.title, l, v) }, c)} />
              <LocalizedTextArea label={t('labels.text')} value={item.text} path={`items.${i}.text`} required onChange={(l, v, c) => update({ ...item, text: ed.merge(item.text, l, v) }, c)} />
              <LocalizedTextField label={t('labels.tag')} value={item.tag} path={`items.${i}.tag`} onChange={(l, v, c) => update(withOptional(item, 'tag', ed.merge(item.tag, l, v)), c)} />
              <ImageValueEditor label={t('programs.image')} image={item.image} path={`items.${i}.image`} hint={t('split.imageHint')}
                onChange={(image, c) => { const { image: _old, ...rest } = item; update(image ? { ...rest, image } : rest, c); }} />
              {link ? (
                <ButtonFieldset legend={t('programs.link')} kind="link" value={link} path={`items.${i}.link`}
                  onLabelChange={(l, v, c) => update({ ...item, link: { ...link, label: ed.merge(link.label, l, v) } }, c)}
                  onHrefChange={(href, c) => update({ ...item, link: { ...link, href } }, c)}
                  onRemove={() => { const { link: _old, ...rest } = item; update(rest); }} removeLabel={t('programs.removeLink')} />
              ) : (
                <div>
                  <Button variant="secondary" size="sm" leading={<Plus aria-hidden strokeWidth={1.75} />}
                    onClick={() => update({ ...item, link: { label: { [defaultLocale]: t('button.defaultLabel') }, href: '/' } })}>{t('programs.addLink')}</Button>
                </div>
              )}
            </>
          );
        }} />
    </div>
  );
}
