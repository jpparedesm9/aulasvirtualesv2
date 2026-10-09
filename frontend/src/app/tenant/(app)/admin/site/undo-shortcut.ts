/** ¿Es Ctrl/Cmd+Z (sin Mayús ni Alt) que el editor debe tratar como «deshacer»? */
export function isUndoShortcut(e: { key: string; ctrlKey: boolean; metaKey: boolean; shiftKey: boolean; altKey: boolean; target: EventTarget | null }): boolean {
  if (!(e.ctrlKey || e.metaKey) || e.shiftKey || e.altKey || e.key.toLowerCase() !== 'z') return false;
  const target = e.target;
  if (!(target instanceof Element)) return true;
  // Campos de texto (su deshacer nativo manda) y diálogos ajenos al editor (p. ej. el de vídeo, que llega por el portal): se ignoran.
  if (target.closest('input, textarea, select, [contenteditable]:not([contenteditable="false"])')) return false;
  const dialog = target.closest('[role="dialog"], [role="alertdialog"]');
  return !(dialog && !dialog.hasAttribute('data-editor-panel'));
}
