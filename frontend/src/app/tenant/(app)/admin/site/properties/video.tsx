'use client';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { Field, Input } from '@/components/ui';
import type { VideoBlock } from '@/lib/site/types';
import { parseYoutubeId } from '../editor-state';
import { LocalizedTextField, useCoalesceKey, useLocalizedEdit } from './fields';
import type { FormProps } from './form-types';

export function VideoForm({ block, change }: FormProps<VideoBlock>) {
  const t = useTranslations('admin.site.properties');
  const id = useId();
  const ed = useLocalizedEdit();
  const key = useCoalesceKey();
  const { youtubeId, title } = block.props;
  const [draft, setDraft] = useState(youtubeId);
  const [syncedId, setSyncedId] = useState(youtubeId);
  const [bad, setBad] = useState(false);
  // Si el id cambia desde fuera (deshacer), el campo lo refleja.
  if (youtubeId !== syncedId) {
    setSyncedId(youtubeId);
    setDraft(youtubeId);
    setBad(false);
  }
  const parsed = parseYoutubeId(draft);
  return (
    <div className="grid gap-6">
      <Field htmlFor={id} label={t('labels.video')} required help={parsed ? t('video.parsed', { id: parsed }) : t('video.help')}
        error={bad ? t('video.invalid') : undefined}>
        <Input id={id} inputMode="url" autoComplete="off" spellCheck={false} value={draft}
          onChange={(e) => {
            const next = e.target.value;
            setDraft(next);
            const found = parseYoutubeId(next);
            setBad(found === null);
            if (found !== null && found !== youtubeId) change({ youtubeId: found }, key('youtubeId'));
          }}
          // Un borrador no válido no se queda: el campo vuelve al vídeo guardado (el error sigue visible hasta la próxima entrada válida).
          onBlur={() => { if (parseYoutubeId(draft) === null) setDraft(youtubeId); }} />
      </Field>
      <LocalizedTextField label={t('labels.title')} value={title} path="title" required onChange={(l, v, c) => change({ title: ed.patch(title, l, v) }, c)} />
    </div>
  );
}
