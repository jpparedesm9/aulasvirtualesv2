import { useState } from 'react';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import type { ProfileData } from '@/lib/billing-profiles/types';
import { BillingFields, maskIdentification, validateProfileData, type ProfileErrors } from './billing-fields';

const VALID: ProfileData = { idType: 'CEDULA', identification: '1710034065', name: 'Ana Pérez', address: 'Av. Siempre Viva 742', phone: '0991234567', email: 'ana@x.test' };

describe('validateProfileData', () => {
  it('accepts valid data, trimming before validating', () => {
    expect(validateProfileData(VALID)).toEqual({});
    expect(validateProfileData({ ...VALID, name: '  Ana  ', identification: ' 1710034065 ' })).toEqual({});
  });

  it('flags empty fields as required (also whitespace only)', () => {
    expect(validateProfileData({ ...VALID, name: '   ', phone: '' })).toEqual({ name: 'required', phone: 'required' });
  });

  it('applies the same caps as the backend', () => {
    expect(validateProfileData({ ...VALID, name: 'x'.repeat(101) }).name).toBe('tooLong');
    expect(validateProfileData({ ...VALID, name: 'x'.repeat(100) }).name).toBeUndefined();
    expect(validateProfileData({ ...VALID, address: 'x'.repeat(201) }).address).toBe('tooLong');
    expect(validateProfileData({ ...VALID, phone: '1'.repeat(21) }).phone).toBe('tooLong');
    expect(validateProfileData({ ...VALID, email: `${'a'.repeat(250)}@x.co` }).email).toBe('tooLong');
  });

  it('flags an invalid email and an invalid identification', () => {
    expect(validateProfileData({ ...VALID, email: 'sin-arroba' }).email).toBe('emailInvalid');
    expect(validateProfileData({ ...VALID, identification: '1710034066' }).identification).toBe('identification');
  });

  it('flags idTypeMismatch when the chosen type does not match the recognized one', () => {
    expect(validateProfileData({ ...VALID, idType: 'CEDULA', identification: '1791234561001' }).identification).toBe('idTypeMismatch');
    expect(validateProfileData({ ...VALID, idType: 'RUC', identification: '1710034065' }).identification).toBe('idTypeMismatch');
    expect(validateProfileData({ ...VALID, idType: 'RUC', identification: '1791234561001' })).toEqual({});
    expect(validateProfileData({ ...VALID, idType: 'RUC', identification: '1760001200001' })).toEqual({});
  });
});

describe('maskIdentification', () => {
  it('hides everything but the last four characters', () => {
    expect(maskIdentification('1791234561001')).toBe('•••••••••1001');
    expect(maskIdentification('1710034065')).toBe('••••••4065');
    expect(maskIdentification('123')).toBe('123');
  });
});

function Harness({ initial = VALID, errors = {}, disabled }: { initial?: ProfileData; errors?: ProfileErrors; disabled?: boolean }) {
  const [values, setValues] = useState(initial);
  return <BillingFields idPrefix="t" values={values} errors={errors} disabled={disabled} onChange={setValues} />;
}

describe('BillingFields', () => {
  it('gives every control its label, with ids built from the prefix', () => {
    render(<Harness />);
    for (const [label, id] of [['Tipo de identificación', 't-idType'], ['Identificación', 't-identification'], ['Nombre completo', 't-name'], ['Teléfono', 't-phone'], ['Correo electrónico', 't-email'], ['Dirección', 't-address']] as const) {
      expect(screen.getByLabelText(new RegExp(label)).id).toBe(id);
    }
    expect(screen.getByLabelText(/Nombre completo/)).toHaveAttribute('autocomplete', 'name');
    expect(screen.getByLabelText(/Correo electrónico/)).toHaveAttribute('autocomplete', 'email');
  });

  it('associates each error with its field', () => {
    render(<Harness errors={{ name: 'required', identification: 'idTypeMismatch', email: 'emailInvalid' }} />);
    expect(screen.getByLabelText(/Nombre completo/)).toHaveAccessibleDescription('Este campo es obligatorio.');
    expect(screen.getByLabelText(/Nombre completo/)).toBeInvalid();
    expect(screen.getByLabelText(/Identificación/)).toHaveAccessibleDescription(expect.stringContaining('no corresponde al tipo elegido'));
    expect(screen.getByLabelText(/Correo electrónico/)).toHaveAccessibleDescription('Introduce un correo válido.');
    expect(screen.getByLabelText(/Teléfono/)).toBeValid();
  });

  it('is controlled: typing calls onChange with the new values', async () => {
    const onChange = vi.fn();
    render(<BillingFields idPrefix="t" values={VALID} errors={{}} onChange={onChange} />);
    await userEvent.type(screen.getByLabelText(/Teléfono/), '1');
    expect(onChange).toHaveBeenLastCalledWith({ ...VALID, phone: '09912345671' });
  });

  it('calls the name «Razón social» once a company or public RUC is recognized', async () => {
    render(<Harness initial={{ ...VALID, idType: 'RUC', identification: '1791234561001' }} />);
    expect(screen.getByLabelText(/Razón social/)).toBeInTheDocument();
    expect(screen.queryByLabelText(/Nombre completo/)).not.toBeInTheDocument();
  });

  it('keeps «Nombre completo» for a cédula or the RUC of a natural person', () => {
    render(<Harness initial={{ ...VALID, idType: 'RUC', identification: '1710034065001' }} />);
    expect(screen.getByLabelText(/Nombre completo/)).toBeInTheDocument();
  });

  it('aligns the two-column rows to the top (a help line or an error in one field does not push down its neighbour)', () => {
    const { container } = render(<Harness errors={{ phone: 'required' }} />);
    // jsdom no mide el diseño: se comprueba la clase que evita que la rejilla estire cada campo a la altura de la fila
    expect(container.firstElementChild).toHaveClass('grid', 'sm:grid-cols-2', 'items-start');
  });

  it('disables every control', () => {
    render(<Harness disabled />);
    expect(screen.getByLabelText(/Nombre completo/)).toBeDisabled();
    expect(screen.getByLabelText(/Tipo de identificación/)).toBeDisabled();
  });

  it('has no accessibility violations, with and without errors', async () => {
    const { container, rerender } = render(<Harness />);
    await expectNoA11yViolations(container);
    rerender(<Harness errors={{ name: 'required', identification: 'identification', email: 'tooLong' }} />);
    await expectNoA11yViolations(container);
  });
});
