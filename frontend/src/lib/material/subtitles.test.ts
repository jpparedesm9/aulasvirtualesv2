import { subtitleLanguageNames } from './subtitles';

describe('subtitleLanguageNames', () => {
  it('namesLanguagesInTheActiveLocale', () => {
    expect(subtitleLanguageNames(['es', 'en'], 'es')).toEqual(['español', 'inglés']);
    expect(subtitleLanguageNames(['es', 'en'], 'en')).toEqual(['Spanish', 'English']);
  });
  it('fallsBackToUpperCasedCodeWithoutThrowing', () => {
    expect(subtitleLanguageNames(['zz-INVALID!'], 'es')).toEqual(['ZZ-INVALID!']);
  });
  it('deduplicatesAndSkipsBlanks', () => {
    expect(subtitleLanguageNames(['en', 'en', ' ', 'EN'], 'en')).toEqual(['English']);
  });
  it('returnsEmptyForNoCodes', () => {
    expect(subtitleLanguageNames([], 'es')).toEqual([]);
    expect(subtitleLanguageNames(undefined, 'es')).toEqual([]);
  });
});
