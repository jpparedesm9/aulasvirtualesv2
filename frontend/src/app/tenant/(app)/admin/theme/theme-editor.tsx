'use client';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState } from 'react';
import { Button, Tabs, TabsContent, TabsList, TabsTrigger, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import { hardReload } from '@/lib/browser/reload';
import type { TenantThemeView, ThemeSummary, ThemeUpdate } from '@/lib/api/types';
import { diffOverrides, setTokenAt } from '@/lib/theme/editor';
import { mergeTokens, type ThemeTokens } from '@/lib/theme/schema';
import { BrandUploader, type BrandAsset } from './brand-uploader';
import { CatalogPicker } from './catalog-picker';
import { CustomCssField } from './custom-css-field';
import { PreviewFrame } from './preview-frame';
import { TokenFields } from './token-fields';

type Tab = 'catalog' | 'tokens' | 'brand' | 'advanced';

const PREVIEW_SRC = '/design?preview=1';
const PREVIEW_DEBOUNCE_MS = 150;
const SAVED_FLAG = 'av-theme-saved';

function tokensOf(catalog: ThemeSummary[], code: string): ThemeTokens {
  return (catalog.find((c) => c.code === code) ?? catalog[0]!).tokens;
}

/** Tokens iniciales = tema + ajustes guardados; si los ajustes ya no encajan en el tema (cambió el esquema), se parte del tema limpio. */
function initialTokens(base: ThemeTokens, overrides: TenantThemeView['overrides']): ThemeTokens {
  try { return mergeTokens(base, overrides); } catch { return base; }
}

export interface ThemeEditorProps { catalog: ThemeSummary[]; current: TenantThemeView }

export function ThemeEditor({ catalog, current }: ThemeEditorProps) {
  const t = useTranslations('admin.theme');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();

  const [themeCode, setThemeCode] = useState(current.themeCode);
  const [tokens, setTokens] = useState<ThemeTokens>(() => initialTokens(tokensOf(catalog, current.themeCode), current.overrides));
  const [logo, setLogo] = useState<BrandAsset | null>(current.logoAssetId ? { assetId: current.logoAssetId, url: null } : null);
  const [favicon, setFavicon] = useState<BrandAsset | null>(current.faviconAssetId ? { assetId: current.faviconAssetId, url: null } : null);
  const [customCss, setCustomCss] = useState(current.customCss);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [tab, setTab] = useState<Tab>('catalog');
  const [saving, setSaving] = useState(false);

  const base = tokensOf(catalog, themeCode);

  // Tras guardar se recarga el documento (ver `save`): el aviso de éxito sobrevive a la recarga con una marca en sessionStorage.
  useEffect(() => {
    try {
      if (sessionStorage.getItem(SAVED_FLAG)) {
        sessionStorage.removeItem(SAVED_FLAG);
        toast({ title: t('saved'), tone: 'success' });
      }
    } catch { /* sin sessionStorage no hay aviso tras la recarga */ }
    // Solo al montar.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // URLs de logo/favicon ya guardados: el backend solo da el id de activo; la URL se pide una vez al montar.
  useEffect(() => {
    let cancelled = false;
    const resolve = async (asset: BrandAsset | null, set: (fn: (a: BrandAsset | null) => BrandAsset | null) => void) => {
      if (!asset || asset.url) return;
      try {
        const { url } = await api.get<{ url: string | null }>(`tenant/assets/${encodeURIComponent(asset.assetId)}/url`);
        if (!cancelled && url) set((a) => (a?.assetId === asset.assetId ? { ...a, url } : a));
      } catch { /* sin URL se muestra la marca por defecto */ }
    };
    void resolve(logo, setLogo);
    void resolve(favicon, setFavicon);
    return () => { cancelled = true; };
    // Solo al montar: las subidas nuevas ya traen su URL.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // Vista previa en vivo: los tokens se envían al iframe (mismo origen) con antirrebote y cuando el iframe avisa de que está listo.
  const frameRef = useRef<HTMLIFrameElement>(null);
  const tokensRef = useRef(tokens);
  useEffect(() => { tokensRef.current = tokens; });
  useEffect(() => {
    const send = () => frameRef.current?.contentWindow?.postMessage({ type: 'theme-preview', tokens: tokensRef.current }, window.location.origin);
    const timer = setTimeout(send, PREVIEW_DEBOUNCE_MS);
    return () => clearTimeout(timer);
  }, [tokens]);
  useEffect(() => {
    const onMessage = (e: MessageEvent) => {
      if (e.origin !== window.location.origin || e.source !== frameRef.current?.contentWindow) return;
      if ((e.data as { type?: string } | null)?.type !== 'theme-preview-ready') return;
      frameRef.current?.contentWindow?.postMessage({ type: 'theme-preview', tokens: tokensRef.current }, window.location.origin);
    };
    window.addEventListener('message', onMessage);
    return () => window.removeEventListener('message', onMessage);
  }, []);

  const onToken = (path: string, value: unknown) => {
    setTokens((cur) => setTokenAt(cur, path, value));
    setErrors(({ [path]: _drop, ...rest }) => rest);
  };
  const onPick = (code: string) => {
    setThemeCode(code);
    setTokens(tokensOf(catalog, code));
    setErrors({});
  };
  const onCss = (css: string) => {
    setCustomCss(css);
    setErrors(({ customCss: _drop, ...rest }) => rest);
  };

  const save = async () => {
    setSaving(true);
    const body: ThemeUpdate = { themeCode, overrides: diffOverrides(base, tokens), logoAssetId: logo?.assetId ?? null, faviconAssetId: favicon?.assetId ?? null, customCss };
    try {
      await api.put('tenant/theme', body);
      setErrors({});
      // Invalida la caché del tema/tenant del host (getTheme/getTenant) antes de recargar.
      await fetch('/bff/revalidate', { method: 'POST', credentials: 'same-origin' }).catch(() => undefined);
      // Recarga completa y no `router.refresh()`: cada respuesta lleva su propio nonce de CSP, así que el `<style nonce>` del
      // tema que llega en un refresh suave no coincide con la CSP del documento cargado y el navegador lo bloquea (se perderían las variables del tema).
      try { sessionStorage.setItem(SAVED_FLAG, '1'); } catch { toast({ title: t('saved'), tone: 'success' }); }
      hardReload();
    } catch (e) {
      const fields = isApiError(e) ? e.fieldErrors : {};
      const paths = Object.keys(fields);
      if (paths.length > 0) {
        setErrors(fields);
        setTab(paths.every((p) => p === 'customCss') ? 'advanced' : 'tokens');
        toast({ title: t('invalidToken', { path: paths[0]! }), tone: 'danger' });
      } else {
        toast({ title: te('generic'), tone: 'danger' });
      }
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-col gap-6 lg:flex-row">
        <div className="min-w-0 lg:w-[26rem] lg:shrink-0">
          <Tabs value={tab} onValueChange={(v) => setTab(v as Tab)}>
            <TabsList className="flex-wrap">
              <TabsTrigger value="catalog">{t('catalog')}</TabsTrigger>
              <TabsTrigger value="tokens">{t('tokens')}</TabsTrigger>
              <TabsTrigger value="brand">{t('brand')}</TabsTrigger>
              <TabsTrigger value="advanced">{t('advanced')}</TabsTrigger>
            </TabsList>
            <TabsContent value="catalog"><CatalogPicker catalog={catalog} themeCode={themeCode} base={base} tokens={tokens} onPick={onPick} /></TabsContent>
            <TabsContent value="tokens"><TokenFields base={base} current={tokens} onChange={onToken} errors={errors} /></TabsContent>
            <TabsContent value="brand"><BrandUploader logo={logo} favicon={favicon} onLogoChange={setLogo} onFaviconChange={setFavicon} /></TabsContent>
            <TabsContent value="advanced"><CustomCssField value={customCss} onChange={onCss} error={errors.customCss} /></TabsContent>
          </Tabs>
        </div>
        <div className="min-w-0 flex-1 lg:sticky lg:top-9 lg:self-start">
          <h2 className="mb-5 text-sm font-medium text-fg-default">{t('preview')}</h2>
          <PreviewFrame ref={frameRef} src={PREVIEW_SRC} title={t('previewTitle')} />
        </div>
      </div>
      <div className="sticky bottom-0 z-10 flex justify-end border-t border-border-subtle bg-bg-app py-6">
        <Button loading={saving} onClick={save}>{tc('save')}</Button>
      </div>
    </div>
  );
}
