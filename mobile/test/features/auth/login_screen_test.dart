/// File: login_screen_test.dart
///
/// Signing in to the active institution with user and password.
library;

import 'dart:async';

import 'package:app/core/config/url_opener.dart';
import 'package:app/core/router/routes.dart';
import 'package:app/core/session/account.dart';
import 'package:app/core/session/accounts_controller.dart';
import 'package:app/core/storage/secret_store.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

import '../../support/fake_server.dart';
import '../../support/harness.dart';

const _user = Key('login-user');
const _password = Key('login-password');
const _submit = Key('login-submit');
const _forgot = Key('forgot-password');
const _change = Key('change-institution');
const _retry = Key('methods-retry');

void main() {
  late FakeServer server;
  setUp(() {
    server = FakeServer();
    server.on(
      'GET',
      'public/auth-methods',
      (_) => FakeReply.json({
        'methods': ['local'],
      }),
    );
  });

  Future<void> signIn(WidgetTester t) async {
    await t.pumpAndSettle();
    await t.enterText(find.byKey(_user), 'ana');
    await t.enterText(find.byKey(_password), 'secreta');
    await t.tap(find.byKey(_submit));
  }

  void accepts() {
    server.on(
      'POST',
      'auth/login',
      (_) => FakeReply.json({'accessToken': 'at', 'refreshToken': 'rt'}),
    );
    server.on(
      'GET',
      'auth/me',
      (_) => FakeReply.json({'id': 'u1', 'displayName': 'Ana Pérez'}),
    );
  }

  /// The institution answers who it is, as the brand refresh asks.
  void institution({String id = 't1', String name = 'Colegio Nuevo'}) {
    server.on(
      'GET',
      'public/tenant',
      (_) => FakeReply.json({'id': id, 'name': name}),
    );
    server.on('GET', 'public/theme', (_) => FakeReply.json({'logoUrl': null}));
  }

  testWidgets('shows the institution and its host', (t) async {
    await pumpApp(
      t,
      accounts: [fakeAccount()],
      server: server,
      location: Routes.login,
    );
    await t.pumpAndSettle();
    expect(find.text('Colegio San Marcos'), findsOneWidget);
    expect(find.text('inst.test'), findsOneWidget);
  });

  testWidgets('signs in and lands on home', (t) async {
    accepts();
    final secrets = MemorySecretStore();
    final c = await pumpApp(
      t,
      accounts: [fakeAccount()],
      server: server,
      secrets: secrets,
      location: Routes.login,
    );
    await signIn(t);
    await t.pumpAndSettle();
    expect(c.read(accountsProvider).active!.userName, 'Ana Pérez');
    expect(await secrets.read('refresh.a1'), 'rt');
    expect(find.text('Inicio'), findsOneWidget);
    expect(server.requests.singleWhere((r) => r.method == 'POST').data, {
      'login': 'ana',
      'password': 'secreta',
    });
  });

  testWidgets('wrong password: message, still on the form', (t) async {
    server.on(
      'POST',
      'auth/login',
      (_) => FakeReply.problem(401, 'INVALID_CREDENTIALS'),
    );
    await pumpApp(
      t,
      accounts: [fakeAccount()],
      server: server,
      location: Routes.login,
    );
    await signIn(t);
    await t.pumpAndSettle();
    expect(find.text('Usuario o contraseña incorrectos.'), findsOneWidget);
    expect(find.byKey(_submit), findsOneWidget);
  });

  testWidgets('a double tap sends one request', (t) async {
    server.on('POST', 'auth/login', (_) async {
      await Future<void>.delayed(const Duration(seconds: 1));
      return FakeReply.problem(401, 'INVALID_CREDENTIALS');
    });
    await pumpApp(
      t,
      accounts: [fakeAccount()],
      server: server,
      location: Routes.login,
    );
    await signIn(t);
    await t.tap(find.byKey(_submit), warnIfMissed: false);
    await t.pumpAndSettle(const Duration(seconds: 2));
    expect(server.count('POST', 'auth/login'), 1);
  });

  testWidgets('empty fields send nothing', (t) async {
    await pumpApp(
      t,
      accounts: [fakeAccount()],
      server: server,
      location: Routes.login,
    );
    Future<void> submit(String user, String password) async {
      await t.enterText(find.byKey(_user), user);
      await t.enterText(find.byKey(_password), password);
      await t.tap(find.byKey(_submit));
      await t.pumpAndSettle();
    }

    await submit('', '');
    await submit('ana', '');
    await submit('   ', 'secreta');
    expect(server.count('POST', 'auth/login'), 0);
  });

  testWidgets('the keyboard action signs in too', (t) async {
    accepts();
    final c = await pumpApp(
      t,
      accounts: [fakeAccount()],
      server: server,
      location: Routes.login,
    );
    await t.enterText(find.byKey(_user), 'ana');
    await t.enterText(find.byKey(_password), 'secreta');
    await t.testTextInput.receiveAction(TextInputAction.done);
    await t.pumpAndSettle();
    expect(c.read(accountsProvider).active!.status, AccountStatus.signedIn);
  });

  testWidgets('the fields can be filled by a password manager', (t) async {
    await pumpApp(
      t,
      accounts: [fakeAccount()],
      server: server,
      location: Routes.login,
    );
    final user = t.widget<TextField>(find.byKey(_user));
    final password = t.widget<TextField>(find.byKey(_password));
    expect(user.autofillHints, [AutofillHints.username]);
    expect(password.autofillHints, [AutofillHints.password]);
    expect(password.obscureText, isTrue);
    expect(find.byType(AutofillGroup), findsOneWidget);
  });

  testWidgets('forgot password opens the page of the institution', (t) async {
    final opened = <Uri>[];
    await pumpApp(
      t,
      accounts: [fakeAccount()],
      server: server,
      location: Routes.login,
      overrides: [
        urlOpenerProvider.overrideWithValue((url) async {
          opened.add(url);
          return true;
        }),
      ],
    );
    await t.ensureVisible(find.byKey(_forgot));
    await t.tap(find.byKey(_forgot));
    await t.pumpAndSettle();
    expect(opened, [Uri.parse('https://inst.test/forgot-password')]);
  });

  testWidgets('change, with one institution: connect another', (t) async {
    await pumpApp(
      t,
      accounts: [fakeAccount()],
      server: server,
      location: Routes.login,
    );
    await t.tap(find.byKey(_change));
    await t.pumpAndSettle();
    expect(find.byKey(const Key('address-field')), findsOneWidget);
  });

  testWidgets('change, with several institutions: the list', (t) async {
    await pumpApp(
      t,
      accounts: [
        fakeAccount(),
        fakeAccount(id: 'a2', origin: 'https://other.test', name: 'Otro'),
      ],
      server: server,
      location: Routes.login,
    );
    await t.tap(find.byKey(_change));
    await t.pumpAndSettle();
    expect(find.text('Tus instituciones'), findsOneWidget);
  });

  testWidgets('unknown ways in: the form, the reason and a retry', (t) async {
    server.on('GET', 'public/auth-methods', (_) => FakeReply.offline());
    await pumpApp(
      t,
      accounts: [fakeAccount()],
      server: server,
      location: Routes.login,
    );
    final message = find.textContaining('Sin conexión');
    expect(message, findsOneWidget);
    expect(find.byKey(_user), findsOneWidget);
    expect(find.byKey(_submit), findsOneWidget);

    server.on(
      'GET',
      'public/auth-methods',
      (_) => FakeReply.json({
        'methods': ['local'],
      }),
    );
    await t.ensureVisible(find.byKey(_retry));
    await t.tap(find.byKey(_retry));
    await t.pumpAndSettle();
    expect(server.count('GET', 'public/auth-methods'), 2);
    expect(message, findsNothing);
    expect(find.byKey(_retry), findsNothing);
  });

  testWidgets('a new name is shown and saved', (t) async {
    institution();
    final c = await pumpApp(
      t,
      accounts: [fakeAccount()],
      server: server,
      location: Routes.login,
    );
    expect(find.text('Colegio Nuevo'), findsOneWidget);
    expect(c.read(accountsProvider).active!.institutionName, 'Colegio Nuevo');
  });

  testWidgets('the saved name shows while the new one is asked', (t) async {
    final answer = Completer<FakeReply>();
    institution();
    server.on('GET', 'public/tenant', (_) => answer.future);
    final c = await pumpApp(
      t,
      accounts: [fakeAccount()],
      server: server,
      location: Routes.login,
    );
    expect(find.text('Colegio San Marcos'), findsOneWidget);
    // The session changes before the answer arrives: the new name must not
    // bring the old status back.
    await c.read(accountsProvider.notifier).markExpired('a1');
    answer.complete(FakeReply.json({'id': 't1', 'name': 'Colegio Nuevo'}));
    await t.pumpAndSettle();
    final account = c.read(accountsProvider).active!;
    expect(account.institutionName, 'Colegio Nuevo');
    expect(account.status, AccountStatus.expired);
  });

  testWidgets('the brand of another institution is ignored', (t) async {
    institution(id: 't2', name: 'Impostor');
    final c = await pumpApp(
      t,
      accounts: [fakeAccount()],
      server: server,
      location: Routes.login,
    );
    expect(server.count('GET', 'public/theme'), 1);
    expect(
      c.read(accountsProvider).active!.institutionName,
      'Colegio San Marcos',
    );
    expect(find.text('Impostor'), findsNothing);
  });

  testWidgets('a failed brand refresh says nothing', (t) async {
    server.on('GET', 'public/tenant', (_) => FakeReply.offline());
    await pumpApp(
      t,
      accounts: [fakeAccount()],
      server: server,
      location: Routes.login,
    );
    expect(find.text('Colegio San Marcos'), findsOneWidget);
    expect(find.textContaining('Sin conexión'), findsNothing);
  });

  testWidgets('its controls are big enough to touch and named', (t) async {
    final semantics = t.ensureSemantics();
    await pumpApp(
      t,
      accounts: [fakeAccount()],
      server: server,
      location: Routes.login,
    );
    for (final key in [_user, _password, _submit, _forgot, _change]) {
      expect(find.byKey(key), findsOneWidget, reason: '$key');
    }
    await expectLater(t, meetsGuideline(androidTapTargetGuideline));
    await expectLater(t, meetsGuideline(labeledTapTargetGuideline));
    semantics.dispose();
  });

  testWidgets('scrolls with large text and the keyboard up', (t) async {
    t.view.physicalSize = const Size(320, 568);
    t.view.devicePixelRatio = 1;
    t.view.viewInsets = const FakeViewPadding(bottom: 260);
    t.platformDispatcher.textScaleFactorTestValue = 2;
    addTearDown(t.view.reset);
    addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);
    server.on('GET', 'public/auth-methods', (_) => FakeReply.offline());
    await pumpApp(
      t,
      accounts: [fakeAccount()],
      server: server,
      location: Routes.login,
    );
    await t.ensureVisible(find.byKey(_retry));
    await t.pumpAndSettle();
    expect(t.takeException(), isNull);
  });
}
