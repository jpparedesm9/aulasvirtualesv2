/// File: api_client_test.dart
///
/// The client of an institution server: where it calls, and how each kind of
/// answer becomes a result or a `Failure`.
library;

import 'dart:typed_data';

import 'package:app/core/errors/failure.dart';
import 'package:app/core/errors/failure_messages.dart';
import 'package:app/core/l10n/gen/app_localizations_es.dart';
import 'package:app/core/network/api_client.dart';
import 'package:dio/dio.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

import '../../support/fake_server.dart';

void main() {
  late FakeServer server;
  late ApiClient client;
  setUp(() {
    server = FakeServer();
    client = ApiClient(Uri.parse('https://inst.test'), adapter: server);
  });

  Future<Failure> failureOf(FakeReply reply) async {
    server.on('GET', 'public/tenant', (_) => reply);
    try {
      await client.get('public/tenant');
    } on Failure catch (f) {
      return f;
    }
    fail('expected a Failure');
  }

  test('calls /bff/app on the institution origin with the bearer', () async {
    server.on('GET', 'auth/me', (_) => FakeReply.json({'id': 'u1'}));
    expect((await client.get('auth/me', bearer: 'jwt')).json['id'], 'u1');
    expect(
      server.requests.single.uri.toString(),
      'https://inst.test/bff/app/auth/me',
    );
    expect(server.requests.single.headers['Authorization'], 'Bearer jwt');
  });

  test('maps problem codes', () async {
    const cases = [
      (404, 'TENANT_NOT_FOUND', FailureKind.institutionNotFound),
      (401, 'INVALID_CREDENTIALS', FailureKind.invalidCredentials),
      (423, 'ACCOUNT_LOCKED', FailureKind.accountLocked),
      (403, 'ACCOUNT_SUSPENDED', FailureKind.accountSuspended),
      (401, 'UNAUTHORIZED', FailureKind.unauthorized),
      (401, 'TOKEN_INVALID', FailureKind.sessionExpired),
      (503, 'MAINTENANCE', FailureKind.maintenance),
      (502, 'UPSTREAM_UNAVAILABLE', FailureKind.serviceUnavailable),
      (418, 'SOMETHING_NEW', FailureKind.unknown),
    ];
    for (final (status, code, kind) in cases) {
      expect(
        (await failureOf(FakeReply.problem(status, code))).kind,
        kind,
        reason: code,
      );
    }
  });

  test('rate limit carries Retry-After', () async {
    final f = await failureOf(
      FakeReply.problem(429, 'RATE_LIMITED', headers: {'retry-after': '60'}),
    );
    expect(f.retryAfter, const Duration(seconds: 60));
  });

  test('a rate limit without a usable Retry-After waits 60 seconds', () async {
    final f = await failureOf(FakeReply.html('slow down', status: 429));
    expect(f.kind, FailureKind.rateLimited);
    expect(f.retryAfter, const Duration(seconds: 60));
    for (final value in ['0', '-5', 'soon']) {
      final reply = FakeReply.problem(
        429,
        'RATE_LIMITED',
        headers: {'retry-after': value},
      );
      expect(
        (await failureOf(reply)).retryAfter,
        const Duration(seconds: 60),
        reason: value,
      );
    }
  });

  test('an absolute path is refused and nothing is sent', () async {
    for (final path in [
      'https://other.test/x',
      'http://other.test/x',
      'http://inst.test/bff/app/auth/me',
      'https:x',
    ]) {
      await expectLater(
        client.get(path, bearer: 'jwt'),
        throwsA(isA<Failure>()),
        reason: path,
      );
      await expectLater(
        client.post(path, bearer: 'jwt'),
        throwsA(isA<Failure>()),
        reason: path,
      );
    }
    expect(server.requests, isEmpty);
  });

  test('a repeated ETag gives the first one', () async {
    for (final status in [200, 304]) {
      final repeating = ApiClient(
        Uri.parse('https://inst.test'),
        adapter: _RawAdapter(status, {
          'etag': ['"v1"', '"v2"'],
        }),
      );
      expect((await repeating.get('public/theme')).etag, '"v1"');
    }
  });

  test('a repeated Retry-After gives the first one', () async {
    final repeating = ApiClient(
      Uri.parse('https://inst.test'),
      adapter: _RawAdapter(429, {
        'retry-after': ['30', '90'],
      }),
    );
    await expectLater(
      repeating.get('public/theme'),
      throwsA(
        isA<Failure>()
            .having((f) => f.kind, 'kind', FailureKind.rateLimited)
            .having(
              (f) => f.retryAfter,
              'retryAfter',
              const Duration(seconds: 30),
            ),
      ),
    );
  });

  test('a web page or a redirect is not an institution', () async {
    expect(
      (await failureOf(FakeReply.html('<html>hi</html>'))).kind,
      FailureKind.institutionNotFound,
    );
    expect(
      (await failureOf(FakeReply.html('', status: 302))).kind,
      FailureKind.institutionNotFound,
    );
  });

  test('without a problem body, 4xx and 5xx mean different things', () async {
    expect(
      (await failureOf(FakeReply.html('<html>no</html>', status: 404))).kind,
      FailureKind.institutionNotFound,
    );
    expect(
      (await failureOf(FakeReply.json({'error': 'x'}, status: 403))).kind,
      FailureKind.institutionNotFound,
    );
    expect(
      (await failureOf(FakeReply.html('<html>bad</html>', status: 500))).kind,
      FailureKind.serviceUnavailable,
    );
  });

  test('a rejected provider is an sso failure with its reason', () async {
    final f = await failureOf(
      FakeReply.problem(
        422,
        'VALIDATION',
        errors: [
          {'field': 'provider', 'reason': 'not_enabled'},
        ],
      ),
    );
    expect((f.kind, f.code), (FailureKind.sso, 'not_enabled'));
  });

  test('any other validation error is unknown', () async {
    final f = await failureOf(
      FakeReply.problem(
        422,
        'VALIDATION',
        errors: [
          {'field': 'login', 'reason': 'required'},
        ],
      ),
    );
    expect((f.kind, f.code), (FailureKind.unknown, 'VALIDATION'));
  });

  test(
    'no network is offline',
    () async => expect(
      (await failureOf(FakeReply.offline())).kind,
      FailureKind.offline,
    ),
  );

  test('304 and 204 are normal answers', () async {
    server.on('GET', 'public/theme', (_) => FakeReply.html('', status: 304));
    expect(
      (await client.get('public/theme', ifNoneMatch: '"a"')).notModified,
      isTrue,
    );
    expect(server.requests.single.headers['If-None-Match'], '"a"');
    server.on('POST', 'auth/logout', (_) => FakeReply.html('', status: 204));
    expect(
      (await client.post('auth/logout', body: {'refreshToken': 'r'})).json,
      isEmpty,
    );
  });

  test('an answer carries its ETag', () async {
    server.on(
      'GET',
      'public/theme',
      (_) => FakeReply.json({}, headers: {'etag': '"v1"'}),
    );
    expect((await client.get('public/theme')).etag, '"v1"');
  });

  test('redirects are not followed and no status throws inside dio', () async {
    server.on('GET', 'auth/me', (_) => FakeReply.json({'id': 'u1'}));
    await client.get('auth/me');
    final sent = server.requests.single;
    expect(sent.followRedirects, isFalse);
    expect(sent.connectTimeout, const Duration(seconds: 10));
    expect(sent.receiveTimeout, const Duration(seconds: 20));
    expect(sent.headers['Accept-Language'], isNotEmpty);
    expect(sent.headers.containsKey('Authorization'), isFalse);
  });

  test('the provider builds one client per origin over the adapter', () async {
    final container = ProviderContainer(
      overrides: [httpAdapterProvider.overrideWithValue(server)],
    );
    addTearDown(container.dispose);
    final first = container.read(apiClientProvider('https://inst.test'));
    expect(first.origin, Uri.parse('https://inst.test'));
    expect(container.read(apiClientProvider('https://inst.test')), same(first));
    server.on('GET', 'auth/me', (_) => FakeReply.json({'id': 'u1'}));
    expect((await first.get('auth/me')).json['id'], 'u1');
  });

  test('each failure has its own text', () {
    final l10n = AppLocalizationsEs();
    final texts = {
      FailureKind.offline: l10n.errorOffline,
      FailureKind.institutionNotFound: l10n.errorInstitutionNotFound,
      FailureKind.serviceUnavailable: l10n.errorServiceUnavailable,
      FailureKind.maintenance: l10n.errorMaintenance,
      FailureKind.rateLimited: l10n.errorRateLimited(60),
      FailureKind.invalidCredentials: l10n.errorInvalidCredentials,
      FailureKind.accountLocked: l10n.errorAccountLocked,
      FailureKind.accountSuspended: l10n.errorAccountSuspended,
      FailureKind.unauthorized: l10n.sessionExpired,
      FailureKind.sessionExpired: l10n.sessionExpired,
      FailureKind.sso: l10n.ssoFailed,
      FailureKind.unknown: l10n.errorUnknown,
    };
    expect(texts.keys, containsAll(FailureKind.values));
    for (final MapEntry(key: kind, value: text) in texts.entries) {
      expect(failureMessage(l10n, Failure(kind)), text, reason: kind.name);
    }
    expect(
      failureMessage(
        l10n,
        const Failure(
          FailureKind.rateLimited,
          retryAfter: Duration(seconds: 5),
        ),
      ),
      l10n.errorRateLimited(5),
    );
  });

  test('each sso code has its own text', () {
    final l10n = AppLocalizationsEs();
    final texts = {
      'not_registered': l10n.ssoNotRegistered,
      'suspended': l10n.errorAccountSuspended,
      'pending': l10n.ssoPending,
      'no_seats': l10n.ssoNoSeats,
      'linked_elsewhere': l10n.ssoLinkedElsewhere,
      'domain_not_allowed': l10n.ssoDomainNotAllowed,
      'not_enabled': l10n.ssoNotEnabled,
      'failed': l10n.ssoFailed,
      'something_new': l10n.ssoFailed,
    };
    for (final MapEntry(key: code, value: text) in texts.entries) {
      expect(
        failureMessage(l10n, Failure(FailureKind.sso, code: code)),
        text,
        reason: code,
      );
    }
  });
}

/// Answers every request with an empty object and the given headers, which may
/// repeat a name: `FakeReply` holds one value per header.
class _RawAdapter implements HttpClientAdapter {
  _RawAdapter(this.status, this.headers);

  final int status;
  final Map<String, List<String>> headers;

  @override
  Future<ResponseBody> fetch(
    RequestOptions options,
    Stream<Uint8List>? requestStream,
    Future<void>? cancelFuture,
  ) async => ResponseBody.fromString('{}', status, headers: headers);

  @override
  void close({bool force = false}) {}
}
