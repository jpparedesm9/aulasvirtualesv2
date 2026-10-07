'use client';
import { useTranslations } from 'next-intl';
import { Badge, Switch, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow, useToast } from '@/components/ui';
import { api, useApiMutation, useApiQuery } from '@/lib/api/hooks';
import type { ThemeSummary } from '@/lib/api/types';

/** El tema por defecto no se puede deshabilitar (las instituciones sin tema propio lo usan). */
const DEFAULT_THEME = 'aulas';

function Swatches({ tokens }: { tokens: ThemeSummary['tokens'] }) {
  // Los colores son datos del tema (no literales de estilo): se pintan tal cual.
  return (
    <span aria-hidden className="flex items-center gap-2">
      {[tokens.color.bg.app, tokens.color.accent.default, tokens.color.fg.primary].map((color, i) => (
        <span key={i} className="size-5 rounded-full ring-1 ring-border-subtle" style={{ background: color }} />
      ))}
    </span>
  );
}

export function ThemesTable({ initial }: { initial: ThemeSummary[] }) {
  const t = useTranslations('platform');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const { data = initial } = useApiQuery<ThemeSummary[]>(['platform', 'themes'], 'platform/themes', { initialData: initial });
  const toggle = useApiMutation(({ code, enabled }: { code: string; enabled: boolean }) => api.patch<ThemeSummary>(`platform/themes/${encodeURIComponent(code)}`, { enabled }), [['platform', 'themes']]);

  const onToggle = (theme: ThemeSummary, enabled: boolean) => {
    toggle.mutate({ code: theme.code, enabled }, {
      onSuccess: () => toast({ title: t(enabled ? 'themeEnabled' : 'themeDisabled', { name: theme.name }), tone: 'success' }),
      onError: () => toast({ title: te('generic'), tone: 'danger' }),
    });
  };

  return (
    <Table>
      <TableHeader>
        <TableRow>
          <TableHead>{t('themeColors')}</TableHead>
          <TableHead>{t('themeName')}</TableHead>
          <TableHead>{t('themeDescription')}</TableHead>
          <TableHead>{t('themeFont')}</TableHead>
          <TableHead>{t('enabled')}</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        {data.length === 0 ? <TableEmpty colSpan={5}>{t('noThemes')}</TableEmpty> : data.map((theme) => (
          <TableRow key={theme.code}>
            <TableCell><Swatches tokens={theme.tokens} /></TableCell>
            <TableCell className="font-medium text-fg-primary">
              <span className="flex items-center gap-4">{theme.name}{theme.code === DEFAULT_THEME ? <Badge tone="accent" size="sm">{t('defaultTheme')}</Badge> : null}</span>
            </TableCell>
            <TableCell className="text-fg-muted">{theme.description}</TableCell>
            <TableCell>{theme.tokens.font.sans}</TableCell>
            <TableCell>
              <Switch id={`theme-${theme.code}`} checked={theme.enabled} disabled={theme.code === DEFAULT_THEME || (toggle.isPending && toggle.variables?.code === theme.code)}
                label={<span className="sr-only">{t('toggleTheme', { name: theme.name })}</span>} onCheckedChange={(v) => onToggle(theme, v)} />
            </TableCell>
          </TableRow>
        ))}
      </TableBody>
    </Table>
  );
}
