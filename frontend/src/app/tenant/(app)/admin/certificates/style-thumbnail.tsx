import type { TemplateStyle } from '@/lib/certificates/types';

/**
 * Miniatura de un estilo de certificado dibujada con CSS (sin imágenes): marco, banda o franja en el color de acento y las líneas del texto.
 * Es decorativa (`aria-hidden`): el nombre del estilo lo da la tarjeta.
 */
export function StyleThumbnail({ style, accent }: { style: TemplateStyle; accent: string }) {
  const bar = 'block rounded-full bg-fg-subtle/40';
  const accentBar = { backgroundColor: accent };
  return (
    <span aria-hidden className="relative mb-3 block aspect-[1.414/1] w-full overflow-hidden rounded-sm bg-white ring-1 ring-inset ring-border-default">
      {style === 'CLASSIC' ? (
        <span className="absolute inset-1 grid content-center justify-items-center gap-1 border-2 p-1" style={{ borderColor: accent }}>
          <span className="block h-1 w-2/3 rounded-full" style={accentBar} /><span className={`${bar} h-0.5 w-1/2`} /><span className={`${bar} h-0.5 w-3/4`} /><span className={`${bar} h-0.5 w-2/5`} />
        </span>
      ) : null}
      {style === 'MODERN' ? (
        <>
          <span className="absolute inset-y-0 left-0 w-1.5" style={accentBar} />
          <span className="absolute inset-y-1 left-3 right-1 grid content-center gap-1">
            <span className="block h-1 w-1/2 rounded-full" style={accentBar} /><span className={`${bar} h-0.5 w-3/4`} /><span className={`${bar} h-0.5 w-2/3`} />
          </span>
        </>
      ) : null}
      {style === 'SOBER' ? (
        <span className="absolute inset-1 grid content-center justify-items-center gap-1 border border-fg-subtle/50 p-1">
          <span className={`${bar} h-0.5 w-1/2`} /><span className={`${bar} h-0.5 w-3/4`} /><span className="block h-px w-1/3" style={accentBar} />
        </span>
      ) : null}
      {style === 'BAND' ? (
        <>
          <span className="absolute inset-x-0 top-0 h-2.5" style={accentBar} />
          <span className="absolute inset-x-1 bottom-1 top-4 grid content-center justify-items-center gap-1">
            <span className={`${bar} h-0.5 w-1/2`} /><span className={`${bar} h-0.5 w-3/4`} /><span className={`${bar} h-0.5 w-2/5`} />
          </span>
        </>
      ) : null}
    </span>
  );
}
