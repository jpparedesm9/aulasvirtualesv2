'use client';
import { useEffect } from 'react';
import { themeAttributes, themeToCss } from '@/lib/theme/css';
import { themeTokensSchema } from '@/lib/theme/schema';

/** En ?preview=1: recibe tokens del editor (misma ventana padre, mismo origen) y repinta sin recargar.
 *  La CSP solo admite estilos con nonce: la `<style id="preview">` lo hereda del Server Component. */
export function PreviewBridge({ nonce }: { nonce: string }) {
  useEffect(() => {
    const onMessage = (e: MessageEvent) => {
      if (e.origin !== window.location.origin || e.source !== window.parent) return;
      const data = e.data as { type?: string; tokens?: unknown } | null;
      if (data?.type !== 'theme-preview') return;
      const parsed = themeTokensSchema.safeParse(data.tokens);
      if (!parsed.success) return;
      let style = document.getElementById('preview') as HTMLStyleElement | null;
      if (!style) {
        style = document.createElement('style');
        style.id = 'preview';
        if (nonce) style.nonce = nonce;
        document.head.appendChild(style);
      }
      style.textContent = themeToCss(parsed.data);
      for (const [k, v] of Object.entries(themeAttributes(parsed.data))) document.documentElement.setAttribute(k, v);
    };
    window.addEventListener('message', onMessage);
    window.parent?.postMessage({ type: 'theme-preview-ready' }, window.location.origin);
    return () => window.removeEventListener('message', onMessage);
  }, [nonce]);
  return null;
}
