import { describe, expect, it } from 'vitest';
import { countWords, isBriefDirty, validateForPlan } from './brief-form';
import type { DesignBrief } from './types';

const brief = (over: Partial<DesignBrief> = {}): DesignBrief => ({
  objective: 'Understand fractions and use them in daily life',
  durationWeeks: 2,
  level: '10th grade',
  language: 'es',
  tone: 'WARM',
  blocks: ['RESOURCES', 'ACTIVITIES', 'ASSESSMENT', 'PROJECT', 'LIVE'],
  ...over,
});

describe('countWords', () => {
  it('counts an empty text as zero', () => expect(countWords('')).toBe(0));
  it('counts a whitespace-only text as zero', () => expect(countWords('  \n\t ')).toBe(0));
  it('splits on any run of whitespace', () => expect(countWords('a  b\nc')).toBe(3));
});

describe('isBriefDirty', () => {
  it('is false for equal briefs', () => expect(isBriefDirty(brief(), brief())).toBe(false));
  it('ignores the order of the blocks', () => {
    expect(isBriefDirty(brief({ blocks: ['LIVE', 'RESOURCES', 'PROJECT', 'ACTIVITIES', 'ASSESSMENT'] }), brief())).toBe(false);
  });
  it.each<[string, Partial<DesignBrief>]>([
    ['objective', { objective: 'Another objective' }],
    ['durationWeeks', { durationWeeks: 4 }],
    ['level', { level: '' }],
    ['language', { language: 'en' }],
    ['tone', { tone: 'FORMAL' }],
    ['blocks', { blocks: ['RESOURCES'] }],
  ])('detects a change in %s', (_field, over) => expect(isBriefDirty(brief(over), brief())).toBe(true));
});

describe('validateForPlan', () => {
  it('accepts a complete brief', () => expect(validateForPlan(brief())).toEqual({}));
  it('requires the objective when empty or blank', () => {
    expect(validateForPlan(brief({ objective: '' }))).toEqual({ objective: 'required' });
    expect(validateForPlan(brief({ objective: '   ' }))).toEqual({ objective: 'required' });
  });
  it('flags an objective of 19 characters as too short', () => {
    expect(validateForPlan(brief({ objective: 'x'.repeat(19) }))).toEqual({ objective: 'tooShort' });
  });
  it('accepts an objective of exactly 20 characters', () => {
    expect(validateForPlan(brief({ objective: 'x'.repeat(20) }))).toEqual({});
  });
  it('trims the objective before measuring it', () => {
    expect(validateForPlan(brief({ objective: `  ${'x'.repeat(19)}  ` }))).toEqual({ objective: 'tooShort' });
  });
  it('requires at least one block', () => {
    expect(validateForPlan(brief({ blocks: [] }))).toEqual({ blocks: 'required' });
  });
});
