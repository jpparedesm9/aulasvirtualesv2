'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { useDataSaver } from '@/components/app/data-saver';
import { ClickToLoad } from '@/components/ui/click-to-load';
import { youTubeId } from '@/lib/material/files';
import { renderInline } from '@/lib/site/markdown';

// Markdown restringido del foro: párrafos, **negrita**, *cursiva*, listas `-`, citas `> `, enlaces seguros (https o interno)
// y una línea con SOLO una URL de YouTube como vídeo incrustado (youtube-nocookie, sin autoplay). El resto, incluido el
// HTML, sale como texto escapado por React. El análisis en línea y la validación de enlaces son los de la portada.

type Block =
  | { kind: 'p'; text: string }
  | { kind: 'ul'; items: string[] }
  | { kind: 'quote'; text: string }
  | { kind: 'video'; id: string };

function blocks(source: string): Block[] {
  const out: Block[] = [];
  let para: string[] = [];
  let list: string[] | null = null;
  let quote: string[] | null = null;
  const flush = () => {
    if (para.length) out.push({ kind: 'p', text: para.join('\n') });
    if (list) out.push({ kind: 'ul', items: list });
    if (quote) out.push({ kind: 'quote', text: quote.join('\n') });
    para = [];
    list = null;
    quote = null;
  };
  for (const line of source.split(/\r\n|\r|\n/)) {
    const trimmed = line.trim();
    if (trimmed === '') flush();
    else if (line.startsWith('- ')) {
      if (!list) flush();
      (list ??= []).push(line.slice(2));
    } else if (line.startsWith('>')) {
      if (!quote) flush();
      (quote ??= []).push(line.slice(1).replace(/^ /, ''));
    } else {
      const id = /\s/.test(trimmed) ? null : youTubeId(trimmed);
      if (id) {
        flush();
        out.push({ kind: 'video', id });
      } else {
        if (!para.length) flush();
        para.push(line);
      }
    }
  }
  flush();
  return out;
}

/** Vídeo de YouTube de un tema: con el ahorro de datos (decidido al montar) espera al clic. */
function ForumVideo({ id }: { id: string }) {
  const t = useTranslations('community');
  const tds = useTranslations('common.dataSaver');
  const { active } = useDataSaver();
  const [saver] = useState(() => active);
  const frame = (
    <iframe src={`https://www.youtube-nocookie.com/embed/${id}`} title={t('markdown.videoTitle')} loading="lazy" allowFullScreen
      referrerPolicy="strict-origin-when-cross-origin" allow="encrypted-media; picture-in-picture" className="size-full border-0" />
  );
  return (
    <div className="aspect-video w-full max-w-xl overflow-hidden rounded-md">
      {saver ? <ClickToLoad label={tds('loadVideo')} title={t('markdown.videoTitle')} className="size-full rounded-md">{frame}</ClickToLoad> : frame}
    </div>
  );
}

export function ForumMarkdown({ source, className }: { source: string; className?: string }) {
  const parsed = blocks(source);
  if (parsed.length === 0) return null;
  return (
    <div className={className ? `space-y-3 ${className}` : 'space-y-3'}>
      {parsed.map((b, i) => {
        switch (b.kind) {
          case 'p': return <p key={i} className="whitespace-pre-line break-words">{renderInline(b.text, true)}</p>;
          case 'ul': return <ul key={i} className="list-disc space-y-1 ps-6">{b.items.map((item, k) => <li key={k} className="break-words">{renderInline(item, true)}</li>)}</ul>;
          case 'quote': return <blockquote key={i} className="whitespace-pre-line break-words border-s-4 border-border-subtle ps-4 text-fg-muted">{renderInline(b.text, true)}</blockquote>;
          case 'video': return <ForumVideo key={i} id={b.id} />;
        }
      })}
    </div>
  );
}
