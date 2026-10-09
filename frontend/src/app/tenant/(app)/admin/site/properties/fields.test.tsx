import { useState } from 'react';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { isAllBlank, localePatch, SelectField, ToggleField, withLocale } from './fields';

describe('localized helpers', () => {
  it('withLocale keeps the other locales and the empty default, drops an empty non-default', () => {
    expect(withLocale({ es: 'a', en: 'b' }, 'es', 'x', 'es')).toEqual({ es: 'x', en: 'b' });
    expect(withLocale({ es: 'a', en: 'b' }, 'en', '', 'es')).toEqual({ es: 'a' });
    expect(withLocale({ es: 'a', en: 'b' }, 'es', '', 'es')).toEqual({ es: '', en: 'b' });
  });
  it('localePatch uses undefined to delete a non-default key', () => {
    expect(localePatch('en', '', 'es')).toEqual({ en: undefined });
    expect(localePatch('es', '', 'es')).toEqual({ es: '' });
    expect(localePatch('en', 'x', 'es')).toEqual({ en: 'x' });
  });
  it('isAllBlank', () => {
    expect(isAllBlank(undefined)).toBe(true);
    expect(isAllBlank({ es: ' ' })).toBe(true);
    expect(isAllBlank({ es: '', en: 'x' })).toBe(false);
  });
});

describe('ToggleField and SelectField', () => {
  it('toggles', async () => {
    function Demo() {
      const [on, setOn] = useState(false);
      return <ToggleField label="Activo" checked={on} onChange={setOn} />;
    }
    render(<Demo />);
    const sw = screen.getByRole('switch', { name: 'Activo' });
    await userEvent.click(sw);
    expect(sw).toBeChecked();
  });
  it('selects an option', async () => {
    const onChange = vi.fn();
    render(<SelectField label="Tono" value="a" onChange={onChange} options={[{ value: 'a', label: 'A' }, { value: 'b', label: 'B' }]} />);
    await userEvent.click(screen.getByRole('combobox', { name: 'Tono' }));
    await userEvent.click(await screen.findByRole('option', { name: 'B' }));
    expect(onChange).toHaveBeenCalledWith('b');
  });
});
