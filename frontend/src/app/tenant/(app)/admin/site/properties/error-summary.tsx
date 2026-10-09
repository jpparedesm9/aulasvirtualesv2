'use client';
import { AlertCircle } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useState } from 'react';
import type { BlockIssue } from './validate';

type Reason = 'required' | 'tooLong' | 'linkInvalid' | 'markdownUnsafe' | 'altRequired' | 'youtube' | 'tooFew' | 'tooMany' | 'invalid';

function reasonOf(issue: BlockIssue): Reason {
  if (issue.code === 'too_small') return 'tooFew';
  if (issue.code === 'too_big') return 'tooMany';
  const m = issue.message;
  if (m.includes('default locale')) return 'required';
  if (m.startsWith('at most')) return 'tooLong';
  if (m.includes('https URL')) return 'linkInvalid';
  if (m.includes('unsafe')) return 'markdownUnsafe';
  if (m.includes('alt text')) return 'altRequired';
  if (m.includes('YouTube')) return 'youtube';
  return 'invalid';
}

/** Ruta del incidente → clave del campo y número de elemento (1-based) si está dentro de una lista. */
function fieldOf(path: readonly PropertyKey[], locales: readonly string[]): { key: string; n?: number } {
  let key = '';
  let n: number | undefined;
  for (const seg of path) {
    if (typeof seg === 'number') n = seg + 1;
    else if (typeof seg === 'string' && seg !== 'props' && !locales.includes(seg)) key = seg;
  }
  return { key, n };
}

const REPEAT_MS = 1500;

/**
 * Resumen compacto de los errores del bloque. Es `role="alert"` solo mientras el conjunto de errores acaba de cambiar (se anuncia una vez);
 * después queda como `status` (cortés) para que seguir escribiendo no repita el aviso.
 */
export function ErrorSummary({ issues, locales }: { issues: readonly BlockIssue[]; locales: readonly string[] }) {
  const t = useTranslations('admin.site.properties');
  const items = issues.map((issue) => {
    if (issue.message === 'unsupported locale') return t('summary.unsupportedLocale', { locale: String(issue.path[issue.path.length - 1]) });
    const { key, n } = fieldOf(issue.path, locales);
    const field = key && t.has(`fields.${key}`) ? t(`fields.${key}`) : key;
    return t('summary.item', { field: n !== undefined ? `${field} (${n})` : field, reason: t(`summary.${reasonOf(issue)}`) });
  });
  const signature = items.join('|');
  const [seen, setSeen] = useState(signature);
  const [fresh, setFresh] = useState(false);
  if (signature !== seen) {
    setSeen(signature);
    setFresh(true);
  }
  useEffect(() => {
    if (!fresh) return;
    const id = setTimeout(() => setFresh(false), REPEAT_MS);
    return () => clearTimeout(id);
  }, [fresh, signature]);

  if (items.length === 0) return null;
  return (
    <div role={fresh ? 'alert' : 'status'} className="grid gap-2 rounded-lg bg-status-danger-soft p-5 text-sm text-status-danger-fg">
      <p className="flex items-center gap-3 font-medium"><AlertCircle aria-hidden strokeWidth={1.75} className="size-icon shrink-0" />{t('summary.title', { count: items.length })}</p>
      <ul className="list-disc pl-9 text-xs">
        {items.map((text, i) => <li key={i}>{text}</li>)}
      </ul>
    </div>
  );
}
