/**
 * File: calendar/crop.ts
 *
 * Geometría del recorte de la portada de un evento: siempre 3:1, con zoom de 1 a 4.
 */

/**
 * Constant: COVER_ASPECT
 *
 * Proporción fija de la portada (ancho / alto): la misma con la que se muestra (`aspect-[3/1]`).
 */
export const COVER_ASPECT = 3;
/**
 * Constant: COVER_MAX_WIDTH
 *
 * Ancho máximo de la imagen que se sube; una imagen más pequeña nunca se agranda.
 */
export const COVER_MAX_WIDTH = 1600;
export const COVER_MIN_ZOOM = 1;
export const COVER_MAX_ZOOM = 4;

/**
 * Interface: Rect
 *
 * Rectángulo en píxeles de la imagen original.
 */
export interface Rect { x: number; y: number; width: number; height: number }

const clamp = (v: number, min: number, max: number) => Math.min(Math.max(v, min), max);

/** Tamaño del mayor rectángulo 3:1 que cabe en la imagen (zoom 1). */
function fitted(imgW: number, imgH: number): { width: number; height: number } {
  if (imgW >= imgH * COVER_ASPECT) return { width: imgH * COVER_ASPECT, height: imgH };
  return { width: imgW, height: Math.round(imgW / COVER_ASPECT) };
}

/**
 * Function: initialCrop
 *
 * El mayor rectángulo 3:1 centrado dentro de la imagen (zoom 1).
 */
export function initialCrop(imgW: number, imgH: number): Rect {
  return cropAt(imgW, imgH, COVER_MIN_ZOOM, imgW / 2, imgH / 2);
}

/**
 * Function: cropAt
 *
 * Rectángulo con zoom (1–4, más zoom = rectángulo más pequeño) centrado en (cx, cy) y encajado dentro de la imagen.
 */
export function cropAt(imgW: number, imgH: number, zoom: number, cx: number, cy: number): Rect {
  const base = fitted(imgW, imgH);
  const z = clamp(zoom, COVER_MIN_ZOOM, COVER_MAX_ZOOM);
  const width = z === 1 ? base.width : Math.max(1, Math.round(base.width / z));
  const height = z === 1 ? base.height : Math.max(1, Math.round(width / COVER_ASPECT));
  return {
    x: Math.round(clamp(cx - width / 2, 0, imgW - width)),
    y: Math.round(clamp(cy - height / 2, 0, imgH - height)),
    width,
    height,
  };
}

/**
 * Function: outputSize
 *
 * Tamaño de salida: ancho = min(rect.width, 1600), alto = ancho / 3, redondeados; nunca mayor que el rectángulo.
 */
export function outputSize(rect: Rect): { width: number; height: number } {
  const width = Math.min(Math.round(rect.width), COVER_MAX_WIDTH);
  return { width, height: Math.min(Math.round(width / COVER_ASPECT), Math.round(rect.height)) };
}
