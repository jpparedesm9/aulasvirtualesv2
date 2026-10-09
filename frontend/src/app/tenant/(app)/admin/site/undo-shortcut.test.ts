import { isUndoShortcut } from './undo-shortcut';

const ev = (target: Element, over: Partial<{ key: string; ctrlKey: boolean; metaKey: boolean; shiftKey: boolean; altKey: boolean }> = {}) =>
  ({ key: 'z', ctrlKey: true, metaKey: false, shiftKey: false, altKey: false, target, ...over });
const el = (html: string) => { const d = document.createElement('div'); d.innerHTML = html; document.body.append(d); return d.firstElementChild!; };

describe('isUndoShortcut', () => {
  it('accepts Ctrl+Z and Cmd+Z on a plain element', () => {
    const div = el('<div></div>');
    expect(isUndoShortcut(ev(div))).toBe(true);
    expect(isUndoShortcut(ev(div, { ctrlKey: false, metaKey: true, key: 'Z' }))).toBe(true);
  });
  it('rejects other keys, Shift (redo) and Alt', () => {
    const div = el('<div></div>');
    expect(isUndoShortcut(ev(div, { key: 'y' }))).toBe(false);
    expect(isUndoShortcut(ev(div, { shiftKey: true }))).toBe(false);
    expect(isUndoShortcut(ev(div, { altKey: true }))).toBe(false);
    expect(isUndoShortcut(ev(div, { ctrlKey: false }))).toBe(false);
  });
  it.each(['<input>', '<textarea></textarea>', '<select></select>', '<div contenteditable="true"><span id="in"></span></div>'])('ignores editable targets (%s)', (html) => {
    const root = el(html);
    expect(isUndoShortcut(ev(root.querySelector('#in') ?? root))).toBe(false);
  });
  it('ignores targets inside a dialog that is not the editor panel, but not inside the editor panel', () => {
    const other = el('<div role="dialog"><button></button></div>');
    const own = el('<div role="dialog" data-editor-panel><button></button></div>');
    expect(isUndoShortcut(ev(other.querySelector('button')!))).toBe(false);
    expect(isUndoShortcut(ev(own.querySelector('button')!))).toBe(true);
  });
  it('ignores targets inside an alert dialog (confirmations)', () => {
    const alert = el('<div role="alertdialog"><button></button></div>');
    expect(isUndoShortcut(ev(alert.querySelector('button')!))).toBe(false);
  });
});
