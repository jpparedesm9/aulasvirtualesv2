'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { AlertDialog, AlertDialogContent, Badge, Button, Card } from '@/components/ui';
import type { ThemeSummary } from '@/lib/api/types';
import { diffOverrides } from '@/lib/theme/editor';
import type { ThemeTokens } from '@/lib/theme/schema';

export interface CatalogPickerProps {
  catalog: ThemeSummary[];
  themeCode: string;
  /** Tokens del tema actual sin ajustes y tokens que se están editando: su diferencia son los ajustes pendientes. */
  base: ThemeTokens;
  tokens: ThemeTokens;
  onPick: (code: string) => void;
}

export function CatalogPicker({ catalog, themeCode, base, tokens, onPick }: CatalogPickerProps) {
  const t = useTranslations('admin.theme');
  const tc = useTranslations('common');
  const [pending, setPending] = useState<ThemeSummary | null>(null);
  const hasChanges = Object.keys(diffOverrides(base, tokens)).length > 0;
  const choose = (theme: ThemeSummary) => {
    if (theme.code === themeCode) return;
    if (hasChanges) setPending(theme);
    else onPick(theme.code);
  };
  const visible = catalog.filter((c) => c.enabled || c.code === themeCode);

  return (
    <>
      <div className="grid gap-6 sm:grid-cols-2">
        {visible.map((theme) => {
          const current = theme.code === themeCode;
          return (
            <Card key={theme.code} interactive={!current} onClick={() => choose(theme)} className="flex flex-col gap-5">
              <div className="flex items-center justify-between gap-4">
                <div className="flex items-center gap-2" aria-hidden>
                  {[theme.tokens.color.bg.app, theme.tokens.color.accent.default, theme.tokens.color.fg.primary].map((c, i) => (
                    // SVG `fill` (atributo de presentación) en vez de `style`: la CSP `style-src` sin 'unsafe-inline' bloquea los `style="…"` que llegan en el HTML del servidor.
                    <svg key={i} viewBox="0 0 28 28" className="size-7"><circle cx="14" cy="14" r="13" fill={c} className="stroke-border-default" strokeWidth="1" /></svg>
                  ))}
                </div>
                {current ? <Badge tone="accent" dot>{t('current')}</Badge> : null}
              </div>
              <div className="grid gap-2">
                <p className="font-medium text-fg-primary">{theme.name}</p>
                <p className="text-sm text-fg-muted">{theme.description}</p>
                <p className="text-xs text-fg-subtle">{theme.tokens.font.sans}</p>
              </div>
              {!current ? <Button variant="secondary" size="sm" className="self-start" onClick={(e) => { e.stopPropagation(); choose(theme); }}>{t('choose')}</Button> : null}
            </Card>
          );
        })}
      </div>
      <AlertDialog open={pending !== null} onOpenChange={(o) => { if (!o) setPending(null); }}>
        {pending ? (
          <AlertDialogContent title={t('changeConfirm')} description={t('changeBody')} confirmLabel={t('choose')} cancelLabel={tc('cancel')}
            onConfirm={() => { onPick(pending.code); setPending(null); }} />
        ) : null}
      </AlertDialog>
    </>
  );
}
