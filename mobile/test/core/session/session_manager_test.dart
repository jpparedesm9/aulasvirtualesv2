/// File: session_manager_test.dart
///
/// Tokens of each account: single refresh, expiry, sign-in and sign-out.
library;

import 'dart:async';

import 'package:app/core/errors/failure.dart';
import 'package:app/core/session/account.dart';
import 'package:app/core/session/accounts_controller.dart';
import 'package:app/core/session/authorized_client.dart';
import 'package:app/core/session/session_manager.dart';
import 'package:app/core/storage/secret_store.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

import '../../support/fake_server.dart';
import '../../support/harness.dart';

void main() {
  late FakeServer server;
  late MemorySecretStore secrets;
  late ProviderContainer c;
  setUp(() async {
    server = FakeServer();
    secrets = MemorySecretStore();
    await secrets.write('refresh.a1', 'r1');
    c = makeContainer(
      accounts: [fakeAccount(status: AccountStatus.signedIn)],
      server: server,
      secrets: secrets,
    );
  });

  FakeReply pair(String access, String refresh) => FakeReply.json({
    'accessToken': access,
    'refreshToken': refresh,
    'tokenType': 'Bearer',
    'expiresIn': 900,
  });

  void refreshOk() => server.on('POST', 'auth/refresh', (_) async {
    await Future<void>.delayed(const Duration(milliseconds: 20));
    return pair('at2', 'r2');
  });

  /// Holds every refresh until the returned completer is completed.
  Completer<FakeReply> refreshHeld() {
    final answer = Completer<FakeReply>();
    server.on('POST', 'auth/refresh', (_) => answer.future);
    return answer;
  }

  Matcher failsWith(FailureKind kind) =>
      throwsA(isA<Failure>().having((f) => f.kind, 'kind', kind));

  AccountStatus status() => c.read(accountsProvider).byId('a1')!.status;

  test(
    'simultaneous requests share one refresh and the rotated token is stored',
    () async {
      refreshOk();
      final m = c.read(sessionManagerProvider);
      expect(
        await Future.wait([
          m.accessToken('a1'),
          m.accessToken('a1'),
          m.accessToken('a1'),
        ]),
        ['at2', 'at2', 'at2'],
      );
      expect(server.count('POST', 'auth/refresh'), 1);
      expect(await secrets.read('refresh.a1'), 'r2');
      expect(server.requests.single.data, {'refreshToken': 'r1'});
    },
  );

  test('a token that was already replaced is not refreshed again', () async {
    refreshOk();
    final m = c.read(sessionManagerProvider);
    await m.accessToken('a1');
    expect(await m.refresh('a1', stale: 'at1'), 'at2');
    expect(server.count('POST', 'auth/refresh'), 1);
    await m.refresh('a1', stale: 'at2');
    expect(server.count('POST', 'auth/refresh'), 2);
  });

  test('TOKEN_INVALID marks the account expired and keeps it', () async {
    server.on(
      'POST',
      'auth/refresh',
      (_) => FakeReply.problem(401, 'TOKEN_INVALID'),
    );
    await expectLater(
      c.read(sessionManagerProvider).accessToken('a1'),
      throwsA(isA<Failure>()),
    );
    expect(status(), AccountStatus.expired);
    expect(await secrets.read('refresh.a1'), isNull);
  });

  test('a request after expiry leaves the account expired', () async {
    server.on(
      'POST',
      'auth/refresh',
      (_) => FakeReply.problem(401, 'TOKEN_INVALID'),
    );
    final m = c.read(sessionManagerProvider);
    await expectLater(
      m.accessToken('a1'),
      failsWith(FailureKind.sessionExpired),
    );
    await expectLater(
      m.refresh('a1', stale: 'old'),
      failsWith(FailureKind.sessionExpired),
    );
    expect(status(), AccountStatus.expired);
    expect(server.count('POST', 'auth/refresh'), 1);
  });

  test('no network during refresh changes nothing', () async {
    server.on('POST', 'auth/refresh', (_) => FakeReply.offline());
    await expectLater(
      c.read(sessionManagerProvider).accessToken('a1'),
      throwsA(isA<Failure>()),
    );
    expect(status(), AccountStatus.signedIn);
    expect(await secrets.read('refresh.a1'), 'r1');
  });

  test('a server error during refresh changes nothing and can retry', () async {
    server.on('POST', 'auth/refresh', (_) => FakeReply.html('', status: 502));
    final m = c.read(sessionManagerProvider);
    await expectLater(
      m.accessToken('a1'),
      failsWith(FailureKind.serviceUnavailable),
    );
    expect(status(), AccountStatus.signedIn);
    expect(await secrets.read('refresh.a1'), 'r1');
    refreshOk();
    expect(await m.accessToken('a1'), 'at2');
  });

  test('a secure store that throws leaves the account signed out', () async {
    final broken = makeContainer(
      accounts: [fakeAccount(status: AccountStatus.signedIn)],
      secrets: ThrowingSecretStore(),
    );
    await expectLater(
      broken.read(sessionManagerProvider).accessToken('a1'),
      throwsA(isA<Failure>()),
    );
    expect(
      broken.read(accountsProvider).byId('a1')!.status,
      AccountStatus.signedOut,
    );
  });

  test('a missing refresh token leaves the account signed out', () async {
    await secrets.delete('refresh.a1');
    await expectLater(
      c.read(sessionManagerProvider).accessToken('a1'),
      failsWith(FailureKind.sessionExpired),
    );
    expect(status(), AccountStatus.signedOut);
    expect(server.requests, isEmpty);
  });

  test('an account removed while refreshing gets no token back', () async {
    final answer = refreshHeld();
    final failed = expectLater(
      c.read(sessionManagerProvider).accessToken('a1'),
      failsWith(FailureKind.sessionExpired),
    );
    await pumpEventQueue();
    expect(server.count('POST', 'auth/refresh'), 1);
    await c.read(accountsProvider.notifier).remove('a1');
    answer.complete(pair('at2', 'r2'));
    await failed;
    expect(await secrets.read('refresh.a1'), isNull);
    expect(c.read(accountsProvider).accounts, isEmpty);
  });

  test('an account signed out while refreshing gets no token back', () async {
    final answer = refreshHeld();
    server.on('POST', 'auth/logout', (_) => FakeReply.html('', status: 204));
    final m = c.read(sessionManagerProvider);
    final failed = expectLater(
      m.accessToken('a1'),
      failsWith(FailureKind.sessionExpired),
    );
    await pumpEventQueue();
    await m.signOut('a1');
    answer.complete(pair('at2', 'r2'));
    await failed;
    expect(await secrets.read('refresh.a1'), isNull);
    expect(status(), AccountStatus.signedOut);
  });

  test('an old refresh does not overwrite a newer sign-in', () async {
    final answer = refreshHeld();
    server.on(
      'GET',
      'auth/me',
      (_) => FakeReply.json({'id': 'u1', 'displayName': 'Ana'}),
    );
    final m = c.read(sessionManagerProvider);
    final failed = expectLater(m.accessToken('a1'), throwsA(isA<Failure>()));
    await pumpEventQueue();
    await m.completeSignIn(
      'a1',
      const Tokens(accessToken: 'new', refreshToken: 'new-r'),
    );
    answer.complete(FakeReply.problem(401, 'TOKEN_INVALID'));
    await failed;
    expect(status(), AccountStatus.signedIn);
    expect(await secrets.read('refresh.a1'), 'new-r');
    expect(await m.accessToken('a1'), 'new');
  });

  test('signing in stores the refresh token and the person', () async {
    server.on(
      'GET',
      'auth/me',
      (_) => FakeReply.json({'id': 'u9', 'displayName': 'Ana Pérez'}),
    );
    final signedOut = makeContainer(
      accounts: [fakeAccount()],
      server: server,
      secrets: secrets,
    );
    final m = signedOut.read(sessionManagerProvider);
    final account = await m.completeSignIn(
      'a1',
      const Tokens(accessToken: 'at', refreshToken: 'rt'),
    );
    expect(account.status, AccountStatus.signedIn);
    expect((account.userId, account.userName), ('u9', 'Ana Pérez'));
    expect(await secrets.read('refresh.a1'), 'rt');
    expect(await m.accessToken('a1'), 'at');
    expect(server.requests.single.headers['Authorization'], 'Bearer at');
  });

  test('a sign-in that cannot be completed leaves no token', () async {
    server.on('GET', 'auth/me', (_) => FakeReply.offline());
    final signedOut = makeContainer(
      accounts: [fakeAccount()],
      server: server,
      secrets: secrets,
    );
    await expectLater(
      signedOut
          .read(sessionManagerProvider)
          .completeSignIn(
            'a1',
            const Tokens(accessToken: 'at', refreshToken: 'rt'),
          ),
      failsWith(FailureKind.offline),
    );
    expect(await secrets.read('refresh.a1'), isNull);
    expect(
      signedOut.read(accountsProvider).byId('a1')!.status,
      AccountStatus.signedOut,
    );
  });

  test('an account removed while signing in keeps nothing', () async {
    final answer = Completer<FakeReply>();
    server.on('GET', 'auth/me', (_) => answer.future);
    final failed = expectLater(
      c
          .read(sessionManagerProvider)
          .completeSignIn(
            'a1',
            const Tokens(accessToken: 'at', refreshToken: 'rt'),
          ),
      throwsA(isA<Failure>()),
    );
    await pumpEventQueue();
    await c.read(accountsProvider.notifier).remove('a1');
    answer.complete(FakeReply.json({'id': 'u1', 'displayName': 'Ana'}));
    await failed;
    expect(await secrets.read('refresh.a1'), isNull);
    expect(c.read(accountsProvider).accounts, isEmpty);
  });

  test('a 401 refreshes and repeats the request once', () async {
    refreshOk();
    var calls = 0;
    server.on(
      'GET',
      'auth/me',
      (r) => ++calls == 1
          ? FakeReply.problem(401, 'UNAUTHORIZED')
          : FakeReply.json({'id': 'u1'}),
    );
    expect(
      (await c.read(authorizedClientProvider)!.get('auth/me')).json['id'],
      'u1',
    );
    expect(calls, 2);
  });

  test('a second 401 is not retried', () async {
    refreshOk();
    server.on('GET', 'auth/me', (_) => FakeReply.problem(401, 'UNAUTHORIZED'));
    await expectLater(
      c.read(authorizedClientProvider)!.get('auth/me'),
      failsWith(FailureKind.unauthorized),
    );
    expect(server.count('GET', 'auth/me'), 2);
  });

  test('the client follows the active account to its own host', () async {
    server.on('POST', 'auth/refresh', (r) => pair('at-${r.uri.host}', 'next'));
    server.on('GET', 'auth/me', (_) => FakeReply.json({}));
    await secrets.write('refresh.b', 'rb');
    final two = makeContainer(
      accounts: [
        fakeAccount(status: AccountStatus.signedIn),
        fakeAccount(
          id: 'b',
          origin: 'https://b.test',
          status: AccountStatus.signedIn,
        ),
      ],
      server: server,
      secrets: secrets,
    );
    await two.read(authorizedClientProvider)!.get('auth/me');
    await two.read(accountsProvider.notifier).select('b');
    await two.read(authorizedClientProvider)!.get('auth/me');
    expect(
      [
        for (final r in server.requests.where((r) => r.method == 'GET'))
          (r.uri.host, r.headers['Authorization']),
      ],
      [('inst.test', 'Bearer at-inst.test'), ('b.test', 'Bearer at-b.test')],
    );
  });

  test('without an active account there is no client', () {
    expect(makeContainer().read(authorizedClientProvider), isNull);
  });

  test('signing out offline still clears the phone', () async {
    server.on('POST', 'auth/logout', (_) => FakeReply.offline());
    await c.read(sessionManagerProvider).signOut('a1');
    expect(await secrets.read('refresh.a1'), isNull);
    expect(status(), AccountStatus.signedOut);
  });

  test(
    'signing out gets an access token when the server asks for one',
    () async {
      server.on(
        'POST',
        'auth/logout',
        (r) => r.headers['Authorization'] == 'Bearer at2'
            ? FakeReply.html('', status: 204)
            : FakeReply.problem(401, 'UNAUTHORIZED'),
      );
      refreshOk();
      await c.read(sessionManagerProvider).signOut('a1');
      expect(server.requests.last.uri.path, '/bff/app/auth/logout');
      expect(server.requests.last.headers['Authorization'], 'Bearer at2');
      expect(server.requests.last.data, {'refreshToken': 'r2'});
      expect(await secrets.read('refresh.a1'), isNull);
      expect(status(), AccountStatus.signedOut);
    },
  );
}
