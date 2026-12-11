import { useState } from 'react';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { useUnsavedGuard } from './use-unsaved-guard';

const nav = vi.hoisted(() => ({ push: vi.fn() }));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: nav.push, replace: vi.fn(), refresh: vi.fn(), back: vi.fn(), prefetch: vi.fn() }),
}));

/** Minimal screen: a field whose text must survive "Keep editing", a leave button and the guard's dialog. */
function Harness({ dirty }: { dirty: boolean }) {
  const [text, setText] = useState('Borrador a medias');
  const { confirmLeave, dialog } = useUnsavedGuard(dirty);
  return (
    <>
      <label htmlFor="text">Texto</label>
      <input id="text" value={text} onChange={(e) => setText(e.target.value)} />
      <button type="button" onClick={() => confirmLeave('/courses/c1')}>Ir al curso</button>
      {dialog}
    </>
  );
}

/** Dispatches a `beforeunload` and tells whether something asked the browser to confirm. */
const unloadIsBlocked = () => {
  const event = new Event('beforeunload', { cancelable: true });
  window.dispatchEvent(event);
  return event.defaultPrevented;
};

describe('useUnsavedGuard', () => {
  beforeEach(() => nav.push.mockReset());

  it('registersBeforeunloadOnlyWhileDirty', () => {
    const { rerender } = render(<Harness dirty={false} />);
    expect(unloadIsBlocked()).toBe(false);
    rerender(<Harness dirty />);
    expect(unloadIsBlocked()).toBe(true);
    rerender(<Harness dirty={false} />);
    expect(unloadIsBlocked()).toBe(false);
  });

  it('confirmLeaveNavigatesDirectlyWhenClean', async () => {
    render(<Harness dirty={false} />);
    await userEvent.click(screen.getByRole('button', { name: 'Ir al curso' }));
    expect(nav.push).toHaveBeenCalledWith('/courses/c1');
    expect(screen.queryByRole('alertdialog')).toBeNull();
  });

  it('confirmLeaveOpensTheDialogWhenDirtyAndStayKeepsTheForm', async () => {
    render(<Harness dirty />);
    await userEvent.click(screen.getByRole('button', { name: 'Ir al curso' }));
    const dialog = screen.getByRole('alertdialog', { name: '¿Salir sin guardar?' });
    expect(dialog).toHaveTextContent('Tienes cambios sin guardar en la descripción.');
    await userEvent.click(screen.getByRole('button', { name: 'Seguir editando' }));
    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect(nav.push).not.toHaveBeenCalled();
    expect(screen.getByLabelText('Texto')).toHaveValue('Borrador a medias');
  });

  it('confirmLeaveGoesOnAfterConfirm', async () => {
    render(<Harness dirty />);
    await userEvent.click(screen.getByRole('button', { name: 'Ir al curso' }));
    await userEvent.click(screen.getByRole('button', { name: 'Salir' }));
    expect(nav.push).toHaveBeenCalledWith('/courses/c1');
    expect(screen.queryByRole('alertdialog')).toBeNull();
  });
});
