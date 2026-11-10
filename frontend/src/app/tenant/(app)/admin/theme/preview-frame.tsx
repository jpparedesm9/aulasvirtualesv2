'use client';
import { forwardRef } from 'react';

/** Iframe del mismo origen con la galería en modo vista previa; el editor le envía los tokens por postMessage. */
export const PreviewFrame = forwardRef<HTMLIFrameElement, { src: string; title: string }>(function PreviewFrame({ src, title }, ref) {
  return <iframe ref={ref} src={src} title={title} tabIndex={-1} sandbox="allow-scripts allow-same-origin" className="h-[70vh] w-full rounded-xl bg-bg-surface ring-1 ring-inset ring-border-subtle" />;
});
