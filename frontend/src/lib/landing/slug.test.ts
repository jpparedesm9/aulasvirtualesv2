import { describe, expect, it } from 'vitest';
import { initials, institutionUrl, parseInstitutionInput, slugify, SLUG_RE } from './slug';

describe('slugify', () => {
  it('quita acentos, pasa a minúsculas y une con guiones', () => {
    expect(slugify('Unidad Educativa Santa Lucía')).toBe('unidad-educativa-santa-lucia');
  });
  it('colapsa símbolos y recorta guiones de los extremos', () => {
    expect(slugify('  ¡Colegio  Río--Verde! ')).toBe('colegio-rio-verde');
  });
  it('devuelve vacío si no queda nada válido', () => {
    expect(slugify('¿¡?!')).toBe('');
  });
  it('limita a 63 caracteres sin dejar guion final', () => {
    const s = slugify(`${'a'.repeat(62)} bbb`);
    expect(s.length).toBeLessThanOrEqual(63);
    expect(s.endsWith('-')).toBe(false);
    expect(SLUG_RE.test(s)).toBe(true);
  });
  it('lo que produce cumple el patrón del registro', () => {
    expect(SLUG_RE.test(slugify('Instituto Superior Quilago'))).toBe(true);
  });
});

describe('initials', () => {
  it('toma las dos primeras palabras largas', () => {
    expect(initials('Unidad Educativa Santa Lucía')).toBe('UE');
    expect(initials('Colegio de la Sierra')).toBe('CS');
  });
  it('cae a la primera letra o a A', () => {
    expect(initials('IE')).toBe('I');
    expect(initials('   ')).toBe('A');
  });
});

describe('parseInstitutionInput', () => {
  it('acepta el slug o el host completo', () => {
    expect(parseInstitutionInput('santa-lucia', 'aulasvirtuales.cloud')).toBe('santa-lucia');
    expect(parseInstitutionInput(' https://Santa-Lucia.aulasvirtuales.cloud/login ', 'aulasvirtuales.cloud')).toBe('santa-lucia');
  });
  it('rechaza lo que no es un slug (otros dominios, rutas, símbolos)', () => {
    expect(parseInstitutionInput('evil.example.com', 'aulasvirtuales.cloud')).toBeNull();
    expect(parseInstitutionInput('a b', 'aulasvirtuales.cloud')).toBeNull();
    expect(parseInstitutionInput('', 'aulasvirtuales.cloud')).toBeNull();
  });
});

describe('institutionUrl', () => {
  it('usa https en producción y http con puerto en local', () => {
    expect(institutionUrl('santa-lucia', 'aulasvirtuales.cloud', { port: '' })).toBe('https://santa-lucia.aulasvirtuales.cloud/login');
    expect(institutionUrl('demo', 'localhost', { port: '3000' })).toBe('http://demo.localhost:3000/login');
  });
});
