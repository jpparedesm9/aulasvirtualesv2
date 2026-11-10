import { act, renderHook } from '@testing-library/react';
import { useRouter } from 'next/navigation';
import type { ReactNode } from 'react';
import { DataSaverControl } from './data-saver-control';
import { DataSaverBadge, DataSaverProvider, useDataSaver } from './data-saver';
import type { DataSaverInitial } from '@/lib/data-saver/mode';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';

const wrap = (initial: DataSaverInitial) =>
  function Wrapper({ children }: { children: ReactNode }) { return <DataSaverProvider initial={initial}>{children}</DataSaverProvider>; };
const clearCookie = () => { document.cookie = 'av_ds=; Path=/; Max-Age=0'; };
const initialRef: { current: DataSaverInitial } = { current: { pref: 'auto', active: false } };
beforeEach(() => { clearCookie(); initialRef.current = { pref: 'auto', active: false }; });
afterEach(() => { clearCookie(); vi.unstubAllGlobals(); Object.defineProperty(navigator, 'connection', { value: undefined, configurable: true }); });

describe('DataSaverProvider', () => {
  it('setPref("on") escribe la cookie y refresca', () => {
    const { result } = renderHook(() => useDataSaver(), { wrapper: wrap({ pref: 'auto', active: false }) });
    act(() => result.current.setPref('on'));
    expect(document.cookie).toContain('av_ds=on');
    expect(useRouter().refresh).toHaveBeenCalled();
    expect(result.current).toMatchObject({ pref: 'on', active: true });
  });
  it('setPref("auto") borra la cookie', () => {
    document.cookie = 'av_ds=off';
    const { result } = renderHook(() => useDataSaver(), { wrapper: wrap({ pref: 'off', active: false }) });
    act(() => result.current.setPref('auto'));
    expect(document.cookie).not.toContain('av_ds');
    expect(useRouter().refresh).toHaveBeenCalled();
  });
  it('en automático, navigator.connection.saveData activa el modo', () => {
    Object.defineProperty(navigator, 'connection', { value: Object.assign(new EventTarget(), { saveData: true }), configurable: true });
    const { result } = renderHook(() => useDataSaver(), { wrapper: wrap({ pref: 'auto', active: false }) });
    expect(result.current.active).toBe(true);
  });
  it('con «desactivado» ignora navigator.connection.saveData', () => {
    Object.defineProperty(navigator, 'connection', { value: Object.assign(new EventTarget(), { saveData: true }), configurable: true });
    const { result } = renderHook(() => useDataSaver(), { wrapper: wrap({ pref: 'off', active: false }) });
    expect(result.current.active).toBe(false);
  });
  it('al elegir automático con la cabecera Save-Data activa el modo al instante, sin esperar al refresco', () => {
    const { result } = renderHook(() => useDataSaver(), { wrapper: wrap({ pref: 'off', active: false, headerSaves: true }) });
    act(() => result.current.setPref('auto'));
    expect(result.current).toMatchObject({ pref: 'auto', active: true });
  });
  it('al elegir automático sin cabecera el modo queda inactivo', () => {
    const { result } = renderHook(() => useDataSaver(), { wrapper: wrap({ pref: 'on', active: true, headerSaves: false }) });
    act(() => result.current.setPref('auto'));
    expect(result.current).toMatchObject({ pref: 'auto', active: false });
  });
  it('la preferencia sigue al servidor cuando entrega otra', () => {
    const { result, rerender } = renderHook(() => useDataSaver(), { wrapper: ({ children }: { children: ReactNode }) => <DataSaverProvider initial={initialRef.current}>{children}</DataSaverProvider> });
    expect(result.current.pref).toBe('auto');
    initialRef.current = { pref: 'on', active: true };
    rerender();
    expect(result.current).toMatchObject({ pref: 'on', active: true });
  });
  it('fuera del proveedor el modo está inactivo', () => {
    const { result } = renderHook(() => useDataSaver());
    expect(result.current).toMatchObject({ pref: 'auto', active: false });
    expect(() => result.current.setPref('on')).not.toThrow();
  });
});

describe('DataSaverBadge', () => {
  it('solo se pinta con el modo activo', () => {
    const { rerender } = render(<DataSaverBadge />);
    expect(screen.queryByText('Ahorro de datos activo')).not.toBeInTheDocument();
    rerender(<DataSaverProvider initial={{ pref: 'on', active: true }}><DataSaverBadge /></DataSaverProvider>);
    expect(screen.getByText('Ahorro de datos activo')).toBeInTheDocument();
  });
  it('en pantallas estrechas deja solo el punto: el texto sigue en el DOM como sr-only y reaparece desde sm', () => {
    render(<DataSaverProvider initial={{ pref: 'on', active: true }}><DataSaverBadge /></DataSaverProvider>);
    const texto = screen.getByText('Ahorro de datos activo');
    expect(texto).toHaveClass('sr-only', 'sm:not-sr-only');
    expect(texto.parentElement).toHaveClass('max-sm:px-0');
  });
});

describe('DataSaverControl', () => {
  it('es un grupo con nombre accesible, marca la preferencia y la cambia', async () => {
    const { container } = render(<DataSaverProvider initial={{ pref: 'auto', active: false }}><DataSaverControl /></DataSaverProvider>);
    expect(screen.getByRole('radiogroup', { name: 'Ahorro de datos' })).toBeInTheDocument();
    expect(screen.getByRole('radio', { name: 'Automático' })).toBeChecked();
    await expectNoA11yViolations(container);
    await userEvent.click(screen.getByRole('radio', { name: 'Activado' }));
    expect(document.cookie).toContain('av_ds=on');
    expect(screen.getByRole('radio', { name: 'Activado' })).toBeChecked();
  });
});
