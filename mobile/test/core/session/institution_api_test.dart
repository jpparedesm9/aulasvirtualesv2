/// File: institution_api_test.dart
///
/// What an institution says about itself before anyone signs in, and how a
/// saved copy of it is kept up to date.
library;

import 'package:app/core/errors/failure.dart';
import 'package:app/core/network/api_client.dart';
import 'package:app/core/session/account.dart';
import 'package:app/core/session/institution_api.dart';
import 'package:flutter_test/flutter_test.dart';

import '../../support/fake_server.dart';

void main() {
  late FakeServer server;
  late ApiClient client;
  setUp(() {
    server = FakeServer();
    client = ApiClient(Uri.parse('https://inst.test'), adapter: server);
  });

  void tenant({String name = 'Colegio San Marcos'}) => server.on(
    'GET',
    'public/tenant',
    (_) => FakeReply.json({'id': 't1', 'name': name}),
  );

  void theme({String? logoUrl, String etag = '"v1"'}) => server.on(
    'GET',
    'public/theme',
    (r) => r.headers['If-None-Match'] == etag
        ? FakeReply.html('', status: 304)
        : FakeReply.json({'logoUrl': logoUrl}, headers: {'etag': etag}),
  );

  const saved = Account(
    id: 'a1',
    origin: 'https://inst.test',
    tenantId: 't1',
    institutionName: 'Colegio San Marcos',
    logoUrl: 'https://cdn.test/l.png',
    themeEtag: '"v1"',
  );

  Matcher notAnInstitution() => throwsA(
    isA<Failure>().having(
      (f) => f.kind,
      'kind',
      FailureKind.institutionNotFound,
    ),
  );

  test('reads name and logo', () async {
    tenant();
    theme(logoUrl: 'https://cdn.test/l.png');
    final b = await InstitutionApi(client).fetchBrand();
    expect(
      (b.tenantId, b.name, b.logoUrl, b.themeEtag),
      ('t1', 'Colegio San Marcos', 'https://cdn.test/l.png', '"v1"'),
    );
  });

  test('an institution may have no logo', () async {
    tenant();
    theme();
    expect((await InstitutionApi(client).fetchBrand()).logoUrl, isNull);
  });

  test('JSON without id or name is not an institution', () async {
    server.on(
      'GET',
      'public/tenant',
      (_) => FakeReply.json({'hello': 'world'}),
    );
    await expectLater(InstitutionApi(client).fetchBrand(), notAnInstitution());
  });

  test('an empty id or name is not an institution either', () async {
    for (final body in [
      {'id': '', 'name': 'Colegio'},
      {'id': 't1', 'name': '  '},
      {'id': 7, 'name': 'Colegio'},
    ]) {
      server.on('GET', 'public/tenant', (_) => FakeReply.json(body));
      await expectLater(
        InstitutionApi(client).fetchBrand(),
        notAnInstitution(),
        reason: '$body',
      );
    }
  });

  test(
    'refreshing sends the ETag and gives null when nothing changed',
    () async {
      tenant();
      theme(logoUrl: 'https://cdn.test/l.png');
      expect(await InstitutionApi(client).refreshBrand(saved), isNull);
      final asked = server.requests.singleWhere(
        (r) => r.uri.path.endsWith('public/theme'),
      );
      expect(asked.headers['If-None-Match'], '"v1"');
    },
  );

  test('a new name keeps the logo of the unchanged theme', () async {
    tenant(name: 'Unidad Educativa San Marcos');
    theme(logoUrl: 'https://cdn.test/l.png');
    final b = await InstitutionApi(client).refreshBrand(saved);
    expect(
      (b!.name, b.logoUrl, b.themeEtag),
      ('Unidad Educativa San Marcos', 'https://cdn.test/l.png', '"v1"'),
    );
  });

  test('a new theme brings its logo, or none', () async {
    tenant();
    theme(logoUrl: 'https://cdn.test/new.png', etag: '"v2"');
    var b = await InstitutionApi(client).refreshBrand(saved);
    expect((b!.logoUrl, b.themeEtag), ('https://cdn.test/new.png', '"v2"'));

    theme(etag: '"v3"');
    b = await InstitutionApi(client).refreshBrand(saved);
    expect((b!.logoUrl, b.themeEtag), (null, '"v3"'));
  });
}
