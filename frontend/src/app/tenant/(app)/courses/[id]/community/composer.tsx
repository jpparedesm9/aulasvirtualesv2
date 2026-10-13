'use client';
import { Link2, Paperclip, Smile, SquarePlay } from 'lucide-react';
import { useLayoutEffect, useRef, useState } from 'react';
import { useTranslations } from 'next-intl';
import { Button, IconButton, Input, Popover, PopoverContent, PopoverTrigger } from '@/components/ui';
import { ATTACHMENT_ACCEPT } from '@/lib/community/constants';
import { youTubeId } from '@/lib/material/files';
import { cn } from '@/lib/utils/cn';
import { AttachmentList, useAttachmentPicker, type PickedAttachment } from './attachments-picker';

export interface ComposerProps {
  id: string;
  label: string;
  value: string;
  onChange: (value: string) => void;
  maxLength?: number;
  invalid?: boolean;
  describedBy?: string;
  disabled?: boolean;
  placeholder?: string;
  autoFocus?: boolean;
  /** Alto mínimo en líneas: 1 = una sola línea que crece al escribir (comentarios); más, para publicar un tema. */
  minRows?: number;
  /** Con esto aparece el clip y los archivos elegidos se listan debajo; sin esto no se admiten adjuntos. */
  attach?: { items: PickedAttachment[]; onChange: (items: PickedAttachment[]) => void };
}

const ICON = { 'aria-hidden': true, strokeWidth: 1.75, className: 'size-icon' } as const;
const MAX_HEIGHT_PX = 240;
const EMOJIS = ['😀', '😄', '😁', '😂', '🤣', '😊', '😉', '😍', '🥰', '😎', '🤔', '😅', '😢', '😭', '😡', '🙌', '👏', '👍', '👎', '🙏', '💪', '👀', '🔥', '✨', '🎉', '🎯', '💡', '📚', '✅', '❌', '❤️', '💯'];

function ToolButton({ label, onClick, pressed, disabled, children }: { label: string; onClick: () => void; pressed?: boolean; disabled?: boolean; children: React.ReactNode }) {
  return <IconButton label={label} variant="ghost" size="sm" disabled={disabled} aria-pressed={pressed} onClick={onClick}>{children}</IconButton>;
}

/**
 * Caja de escritura del foro al estilo de Skool: una píldora de una línea que crece al escribir, con los íconos de adjuntar, enlace,
 * vídeo de YouTube y emoji dentro. El valor sigue siendo el Markdown restringido del foro (el enlace y el vídeo insertan su sintaxis),
 * pero quien escribe nunca ve una barra de Markdown.
 */
export function Composer({ id, label, value, onChange, maxLength, invalid, describedBy, disabled, placeholder, autoFocus, minRows = 1, attach }: ComposerProps) {
  const t = useTranslations('community.editor');
  const tf = useTranslations('community.form');
  const ref = useRef<HTMLTextAreaElement>(null);
  const files = useRef<HTMLInputElement>(null);
  const pending = useRef<[number, number] | null>(null);
  const selection = useRef<[number, number]>([0, 0]);
  const [panel, setPanel] = useState<'link' | 'video' | null>(null);
  const [url, setUrl] = useState('');
  const [urlError, setUrlError] = useState<string | null>(null);
  const [emojis, setEmojis] = useState(false);
  const picker = useAttachmentPicker(attach?.items ?? [], attach?.onChange ?? (() => undefined));

  // Crece con el contenido hasta un tope y, pasado el tope, desplaza. La selección se restaura tras el render con el nuevo valor.
  useLayoutEffect(() => {
    const el = ref.current;
    if (!el) return;
    el.style.height = 'auto';
    if (el.scrollHeight > 0) el.style.height = `${Math.min(el.scrollHeight, MAX_HEIGHT_PX)}px`;
    if (pending.current) {
      const [s, e] = pending.current;
      pending.current = null;
      el.focus();
      el.setSelectionRange(s, e);
    }
  }, [value]);

  const range = (): [number, number] => [ref.current?.selectionStart ?? value.length, ref.current?.selectionEnd ?? value.length];
  const insert = (text: string, [s, e]: [number, number]) => {
    const next = value.slice(0, s) + text + value.slice(e);
    if (maxLength && next.length > maxLength) return;
    pending.current = [s + text.length, s + text.length];
    onChange(next);
  };

  const openPanel = (which: 'link' | 'video') => {
    if (panel === which) { setPanel(null); return; }
    selection.current = range();
    setUrl('');
    setUrlError(null);
    setPanel(which);
  };
  const confirmPanel = () => {
    const raw = url.trim();
    const [s, e] = selection.current;
    if (panel === 'video') {
      if (!youTubeId(raw)) { setUrlError(t('videoInvalid')); return; }
      // El vídeo se incrusta cuando la línea contiene SOLO la dirección.
      insert(`${s > 0 && value[s - 1] !== '\n' ? '\n' : ''}${raw}\n`, [s, e]);
    } else {
      if (!/^https?:\/\/\S+$/i.test(raw)) { setUrlError(t('linkInvalid')); return; }
      insert(`[${value.slice(s, e) || raw}](${raw})`, [s, e]);
    }
    setPanel(null);
  };

  const pickEmoji = (emoji: string) => {
    insert(emoji, range());
    setEmojis(false);
  };

  return (
    <div className="grid gap-4">
      <div className={cn('flex items-end gap-2 rounded-3xl border bg-bg-surface px-6 py-1 transition-colors duration-150 focus-within:focus-ring', invalid ? 'border-status-danger' : 'border-border-default hover:border-border-strong', disabled && 'bg-bg-sunken')}>
        <textarea ref={ref} id={id} aria-label={label} aria-describedby={describedBy} aria-invalid={invalid || undefined} rows={minRows} value={value} maxLength={maxLength} disabled={disabled}
          placeholder={placeholder} autoFocus={autoFocus}
          onChange={(e) => onChange(e.target.value)}
          className="max-h-60 flex-1 resize-none bg-transparent py-2 text-sm leading-5 text-fg-primary outline-none placeholder:text-fg-muted disabled:cursor-not-allowed disabled:text-fg-disabled" />
        <div role="toolbar" aria-label={t('toolbar')} className="flex shrink-0 items-center text-fg-muted">
          {attach ? <ToolButton label={tf('attachFile')} disabled={disabled} onClick={() => files.current?.click()}><Paperclip {...ICON} /></ToolButton> : null}
          <ToolButton label={t('link')} disabled={disabled} pressed={panel === 'link'} onClick={() => openPanel('link')}><Link2 {...ICON} /></ToolButton>
          <ToolButton label={t('video')} disabled={disabled} pressed={panel === 'video'} onClick={() => openPanel('video')}><SquarePlay {...ICON} /></ToolButton>
          <Popover open={emojis} onOpenChange={(o) => { if (o) selection.current = range(); setEmojis(o); }}>
            <PopoverTrigger asChild>
              <IconButton label={t('emoji')} variant="ghost" size="sm" disabled={disabled}><Smile {...ICON} /></IconButton>
            </PopoverTrigger>
            <PopoverContent align="end" className="w-72 p-3" onCloseAutoFocus={(e) => { e.preventDefault(); ref.current?.focus(); }}>
              <ul aria-label={t('emoji')} className="grid grid-cols-8 gap-1">
                {EMOJIS.map((emoji) => (
                  <li key={emoji}>
                    <button type="button" aria-label={emoji} onClick={() => pickEmoji(emoji)}
                      className="flex size-9 items-center justify-center rounded-md text-xl transition-colors duration-150 hover:bg-fill-subtle focus-visible:focus-ring">{emoji}</button>
                  </li>
                ))}
              </ul>
            </PopoverContent>
          </Popover>
        </div>
      </div>

      {panel ? (
        <div className="flex flex-wrap items-start gap-3">
          <div className="grid min-w-0 flex-1 gap-2">
            <Input aria-label={panel === 'video' ? t('videoUrl') : t('linkUrl')} placeholder={panel === 'video' ? 'https://www.youtube.com/watch?v=…' : 'https://…'} value={url} autoFocus inputMode="url"
              invalid={!!urlError} onChange={(e) => { setUrl(e.target.value); setUrlError(null); }}
              onKeyDown={(e) => { if (e.key === 'Enter') { e.preventDefault(); confirmPanel(); } else if (e.key === 'Escape') { e.stopPropagation(); setPanel(null); ref.current?.focus(); } }} />
            {urlError ? <p role="alert" className="text-sm text-status-danger-fg">{urlError}</p> : null}
          </div>
          <Button variant="secondary" onClick={confirmPanel}>{t('insert')}</Button>
        </div>
      ) : null}

      {attach ? (
        <>
          <input ref={files} type="file" multiple hidden accept={ATTACHMENT_ACCEPT} aria-label={tf('attachments')} tabIndex={-1}
            onChange={(e) => { picker.add(Array.from(e.target.files ?? [])); e.target.value = ''; }} />
          {picker.error ? <p role="alert" className="text-sm text-status-danger-fg">{picker.error}</p> : null}
          <AttachmentList items={attach.items} onChange={attach.onChange} disabled={disabled} />
        </>
      ) : null}
    </div>
  );
}
