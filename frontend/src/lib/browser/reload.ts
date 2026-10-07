/** Recarga completa del documento (función aparte para poder sustituirla en tests: jsdom no implementa la navegación). */
export function hardReload(): void {
  window.location.reload();
}
