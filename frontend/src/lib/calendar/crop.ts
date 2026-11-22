/**
 * File: calendar/crop.ts
 *
 * Geometry of the crop of an event's cover: always 3:1, with zoom from 1 to 4.
 */

/**
 * Constant: COVER_ASPECT
 *
 * Fixed cover ratio (width / height): the same one it is displayed with (`aspect-[3/1]`).
 */
export const COVER_ASPECT = 3;
/**
 * Constant: COVER_MAX_WIDTH
 *
 * Maximum width of the uploaded image; a smaller image is never enlarged.
 */
export const COVER_MAX_WIDTH = 1600;
export const COVER_MIN_ZOOM = 1;
export const COVER_MAX_ZOOM = 4;

/**
 * Interface: Rect
 *
 * Rectangle in pixels of the original image.
 */
export interface Rect { x: number; y: number; width: number; height: number }

const clamp = (v: number, min: number, max: number) => Math.min(Math.max(v, min), max);

/** Size of the largest 3:1 rectangle that fits in the image (zoom 1). */
function fitted(imgW: number, imgH: number): { width: number; height: number } {
  if (imgW >= imgH * COVER_ASPECT) return { width: imgH * COVER_ASPECT, height: imgH };
  return { width: imgW, height: Math.round(imgW / COVER_ASPECT) };
}

/**
 * Function: initialCrop
 *
 * The largest 3:1 rectangle centered in the image (zoom 1).
 */
export function initialCrop(imgW: number, imgH: number): Rect {
  return cropAt(imgW, imgH, COVER_MIN_ZOOM, imgW / 2, imgH / 2);
}

/**
 * Function: cropAt
 *
 * Rectangle with zoom (1–4, more zoom = smaller rectangle) centered at (cx, cy) and fitted inside the image.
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
 * Output size: width = min(rect.width, 1600), height = width / 3, rounded; never larger than the rectangle.
 */
export function outputSize(rect: Rect): { width: number; height: number } {
  const width = Math.min(Math.round(rect.width), COVER_MAX_WIDTH);
  return { width, height: Math.min(Math.round(width / COVER_ASPECT), Math.round(rect.height)) };
}
