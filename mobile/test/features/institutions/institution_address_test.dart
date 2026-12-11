/// File: institution_address_test.dart
///
/// Turning what a person typed into the origin of an institution. The parser is
/// the only thing that decides whether the API is reached over `https`.
library;

import 'package:app/features/institutions/domain/institution_address.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  Uri? p(String s, {bool http = false, String base = 'aulasvirtuales.cloud'}) =>
      parseInstitutionAddress(s, baseDomain: base, allowHttp: http);

  test('accepts the ways people type it', () {
    const cases = {
      'micolegio': 'https://micolegio.aulasvirtuales.cloud',
      'micolegio.aulasvirtuales.cloud':
          'https://micolegio.aulasvirtuales.cloud',
      ' HTTPS://MiColegio.aulasvirtuales.cloud/login?next=x ':
          'https://micolegio.aulasvirtuales.cloud',
      'campus.colegio.edu/': 'https://campus.colegio.edu',
      'http://campus.colegio.edu.': 'https://campus.colegio.edu',
      'campus.colegio.edu?x=1': 'https://campus.colegio.edu',
      'campus.colegio.edu#inicio': 'https://campus.colegio.edu',
      'campus.colegio.edu:8443/login': 'https://campus.colegio.edu:8443',
      'campus.colegio.edu:443': 'https://campus.colegio.edu',
      'mi-colegio': 'https://mi-colegio.aulasvirtuales.cloud',
    };
    cases.forEach(
      (input, out) => expect(p(input).toString(), out, reason: input),
    );
  });

  test('rejects what is not an address', () {
    for (final s in [
      '',
      '   ',
      'ana@colegio.edu',
      'mi colegio',
      'https://',
      'a_b.com',
    ]) {
      expect(p(s), isNull, reason: s);
    }
  });

  test('rejects whatever could point somewhere else', () {
    for (final s in [
      'https://ana:clave@colegio.edu',
      'colegio.edu/?mail=ana@colegio.edu',
      'colegio.edu\\@evil.test',
      'colegio%2eedu',
      'ftp://colegio.edu',
      'https:colegio.edu',
      '//colegio.edu',
      '.',
      '.colegio.edu',
      'colegio..edu',
      'colegio.edu:',
      'colegio.edu:0',
      'colegio.edu:65536',
      'colegio.edu:abc',
      'colegio.edu:80:80',
      '[::1]',
      // Letters that only look like ASCII, or lowercase into it.
      'colegío.edu',
      'Kolegio.edu',
    ]) {
      expect(p(s), isNull, reason: s);
    }
  });

  test('http only for local hosts when allowed', () {
    expect(
      p('demo', http: true, base: 'localhost:3000').toString(),
      'http://demo.localhost:3000',
    );
    expect(
      p('demo', base: 'localhost:3000').toString(),
      'https://demo.localhost:3000',
    );
  });

  test('a QR must carry a web address', () {
    Uri? q(String s) => institutionFromQr(
      s,
      baseDomain: 'aulasvirtuales.cloud',
      allowHttp: false,
    );
    expect(
      q('https://campus.colegio.edu/login').toString(),
      'https://campus.colegio.edu',
    );
    for (final s in ['micolegio', 'WIFI:S:red;;', 'mailto:a@b.com', '']) {
      expect(q(s), isNull, reason: s);
    }
  });

  test('a QR is read like a typed address once it is a web one', () {
    Uri? q(String s) => institutionFromQr(
      s,
      baseDomain: 'aulasvirtuales.cloud',
      allowHttp: false,
    );
    // QR codes are often written in capitals, or end in a line break.
    expect(
      q('HTTPS://CAMPUS.COLEGIO.EDU\n').toString(),
      'https://campus.colegio.edu',
    );
    // Release builds speak https only, whatever the code says.
    expect(
      q('http://campus.colegio.edu').toString(),
      'https://campus.colegio.edu',
    );
    for (final s in [
      'https://',
      'https://ana:clave@colegio.edu',
      'ftp://colegio.edu',
      'ver https://colegio.edu',
    ]) {
      expect(q(s), isNull, reason: s);
    }
  });

  test('localhost itself is not completed with the base domain', () {
    expect(p('localhost:3000', http: true).toString(), 'http://localhost:3000');
    expect(p('localhost:3000').toString(), 'https://localhost:3000');
  });

  test('allowing http never reaches a host that is not local', () {
    const cases = {
      'http://colegio.edu': 'https://colegio.edu',
      'http://demo.localhost.evil.test': 'https://demo.localhost.evil.test',
      'http://evillocalhost.test': 'https://evillocalhost.test',
      'http://127.0.0.1:3000': 'https://127.0.0.1:3000',
      'micolegio': 'https://micolegio.aulasvirtuales.cloud',
    };
    cases.forEach(
      (input, out) =>
          expect(p(input, http: true).toString(), out, reason: input),
    );
  });
}
