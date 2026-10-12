'use client';
import { Bold, Italic, Link2, List, Quote } from 'lucide-react';
import { useLayoutEffect, useRef, useState } from 'react';
import { useTranslations } from 'next-intl';
import { IconButton, Tabs, TabsContent, TabsList, TabsTrigger, Textarea } from '@/components/ui';
import { ForumMarkdown } from '@/lib/community/forum-markdown';

export interface EditorProps { id: string; label: string; value: string; onChange: (value: string) => void; maxLength?: number; invalid?: boolean; describedBy?: string; disabled?: boolean }

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/** Textarea con barra de Markdown (negrita, cursiva, lista, enlace, cita) y pestaña de vista previa con el mismo renderizado que el muro. */
export function Editor({ id, label, value, onChange, maxLength, invalid, describedBy, disabled }: EditorProps) {
  const t = useTranslations('community.editor');
  const ref = useRef<HTMLTextAreaElement>(null);
  const [mode, setMode] = useState<'write' | 'preview'>('write');
  const pending = useRef<[number, number] | null>(null);

  // La selección se restaura tras el render con el nuevo valor (React reescribe el textarea al cambiar `value`).
  useLayoutEffect(() => {
    if (pending.current && ref.current) {
      const [s, e] = pending.current;
      pending.current = null;
      ref.current.focus();
      ref.current.setSelectionRange(s, e);
    }
  }, [value]);

  const apply = (next: string, selStart: number, selEnd: number) => { pending.current = [selStart, selEnd]; onChange(next); };
  const range = () => [ref.current?.selectionStart ?? value.length, ref.current?.selectionEnd ?? value.length] as const;

  const wrap = (before: string, after: string) => {
    const [s, e] = range();
    const sel = value.slice(s, e);
    const next = value.slice(0, s) + before + sel + after + value.slice(e);
    if (sel) apply(next, s + before.length, s + before.length + sel.length);
    else apply(next, s + before.length, s + before.length);
  };
  const link = () => {
    const [s, e] = range();
    const sel = value.slice(s, e);
    const url = 'https://';
    const next = `${value.slice(0, s)}[${sel}](${url})${value.slice(e)}`;
    if (sel) apply(next, s + sel.length + 3, s + sel.length + 3 + url.length);
    else apply(next, s + 1, s + 1);
  };
  const prefix = (marker: string) => {
    const [s, e] = range();
    const from = value.lastIndexOf('\n', s - 1) + 1;
    const nl = value.indexOf('\n', e);
    const to = nl === -1 ? value.length : nl;
    const block = value.slice(from, to).split('\n').map((l) => marker + l).join('\n');
    apply(value.slice(0, from) + block + value.slice(to), from, from + block.length);
  };

  return (
    <Tabs value={mode} onValueChange={(v) => setMode(v as 'write' | 'preview')} className="grid gap-4">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <TabsList>
          <TabsTrigger value="write">{t('write')}</TabsTrigger>
          <TabsTrigger value="preview">{t('preview')}</TabsTrigger>
        </TabsList>
        {mode === 'write' ? (
          <div role="toolbar" aria-label={t('toolbar')} className="flex items-center gap-2">
            <IconButton label={t('bold')} variant="ghost" size="sm" disabled={disabled} onClick={() => wrap('**', '**')}><Bold {...ICON} /></IconButton>
            <IconButton label={t('italic')} variant="ghost" size="sm" disabled={disabled} onClick={() => wrap('*', '*')}><Italic {...ICON} /></IconButton>
            <IconButton label={t('list')} variant="ghost" size="sm" disabled={disabled} onClick={() => prefix('- ')}><List {...ICON} /></IconButton>
            <IconButton label={t('link')} variant="ghost" size="sm" disabled={disabled} onClick={link}><Link2 {...ICON} /></IconButton>
            <IconButton label={t('quote')} variant="ghost" size="sm" disabled={disabled} onClick={() => prefix('> ')}><Quote {...ICON} /></IconButton>
          </div>
        ) : null}
      </div>
      {/* El textarea sigue montado (oculto) en la vista previa: no se pierde el cursor ni el valor. */}
      <TabsContent value="write" forceMount className="mt-0 data-[state=inactive]:hidden">
        <Textarea ref={ref} id={id} aria-label={label} value={value} onChange={(e) => onChange(e.target.value)} maxLength={maxLength} invalid={invalid}
          aria-describedby={describedBy} disabled={disabled} className="min-h-40" />
      </TabsContent>
      <TabsContent value="preview" className="mt-0 min-h-40 rounded-md border border-border-subtle bg-bg-surface p-6 text-sm text-fg-default">
        {value.trim() ? <ForumMarkdown source={value} /> : <p className="text-fg-muted">{t('help')}</p>}
      </TabsContent>
    </Tabs>
  );
}
