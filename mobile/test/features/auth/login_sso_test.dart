/// File: login_sso_test.dart
///
/// Signing in with Google or Microsoft from the login screen.
library;

import 'package:app/core/router/routes.dart';
import 'package:app/core/session/account.dart';
import 'package:app/core/session/accounts_controller.dart';
import 'package:app/core/storage/secret_store.dart';
import 'package:app/features/auth/data/web_auth.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

import '../../support/fake_server.dart';
import '../../support/fake_web_auth.dart';
import '../../support/harness.dart';

const _google = Key('sso-google');
const _microsoft = Key('sso-microsoft');

void main() {
  late FakeServer server;
  setUp(() {
    server = FakeServer();
    server.on(
      'GET',
      'public/auth-methods',
      (_) => FakeReply.json({
        'methods': ['local', 'google'],
      }),
    );
    server.on(
      'POST',
      'auth/sso/start',
      (_) => FakeReply.json({
        'authorizationUrl': 'https://accounts.test/o',
        'binding': 'b1',
      }),
    );
    server.on(
      'POST',
      'auth/sso/exchange',
      (_) => FakeReply.json({'accessToken': 'at', 'refreshToken': 'rt'}),
    );
    server.on(
      'GET',
      'auth/me',
      (_) => FakeReply.json({'id': 'u1', 'displayName': 'Ana Pérez'}),
    );
  });

  void bothProviders() => server.on(
    'GET',
    'public/auth-methods',
    (_) => FakeReply.json({
      'methods': ['local', 'google', 'microsoft'],
    }),
  );

  Future<ProviderContainer> open(
    WidgetTester t,
    FakeWebAuth web, {
    List<Account>? accounts,
    SecretStore? secrets,
  }) async {
    final container = await pumpApp(
      t,
      accounts: accounts ?? [fakeAccount()],
      server: server,
      secrets: secrets,
      location: Routes.login,
      overrides: [webAuthProvider.overrideWithValue(web)],
    );
    await t.pumpAndSettle();
    return container;
  }

  Uri back(String query) => Uri.parse('aulasvirtuales://sso?$query');

  testWidgets('offers only the providers of the institution', (t) async {
    await open(t, FakeWebAuth(null));
    expect(find.byKey(_google), findsOneWidget);
    expect(find.text('Continuar con Google'), findsOneWidget);
    expect(find.byKey(_microsoft), findsNothing);
  });

  testWidgets('offers Microsoft when the institution has it', (t) async {
    bothProviders();
    await open(t, FakeWebAuth(null));
    expect(find.byKey(_google), findsOneWidget);
    expect(find.text('Continuar con Microsoft'), findsOneWidget);
    await t.ensureVisible(find.byKey(_microsoft));
    await t.tap(find.byKey(_microsoft));
    await t.pumpAndSettle();
    expect(
      server.requests
          .singleWhere((r) => r.uri.path.endsWith('auth/sso/start'))
          .data,
      {'provider': 'microsoft', 'client': 'app'},
    );
  });

  testWidgets('signs in and lands on home', (t) async {
    final secrets = MemorySecretStore();
    final c = await open(t, FakeWebAuth(back('pase=p1')), secrets: secrets);
    await t.tap(find.byKey(_google));
    await t.pumpAndSettle();
    expect(c.read(accountsProvider).active!.userName, 'Ana Pérez');
    expect(await secrets.read('refresh.a1'), 'rt');
    expect(find.text('Inicio'), findsOneWidget);
  });

  testWidgets('a double tap opens one sheet', (t) async {
    final web = FakeWebAuth(null, delay: const Duration(seconds: 1));
    await open(t, web);
    await t.tap(find.byKey(_google));
    await t.pump();
    await t.tap(find.byKey(_google), warnIfMissed: false);
    await t.pumpAndSettle(const Duration(seconds: 2));
    expect(web.opened, 1);
  });

  testWidgets('while it runs: «Ingresando…» and every button off', (t) async {
    bothProviders();
    final web = FakeWebAuth(null, delay: const Duration(seconds: 1));
    await open(t, web);
    await t.tap(find.byKey(_google));
    await t.pump();
    expect(find.text('Ingresando…'), findsOneWidget);
    bool enabled(Key key) => t
        .widget<ButtonStyleButton>(
          find.descendant(
            of: find.byKey(key),
            matching: find.bySubtype<ButtonStyleButton>(),
            matchRoot: true,
          ),
        )
        .enabled;
    const buttons = [
      _google,
      _microsoft,
      Key('login-submit'),
      Key('forgot-password'),
      Key('change-institution'),
    ];
    for (final key in buttons) {
      expect(enabled(key), isFalse, reason: '$key');
    }
    await t.pumpAndSettle(const Duration(seconds: 2));
    expect(find.text('Ingresando…'), findsNothing);
    for (final key in buttons) {
      expect(enabled(key), isTrue, reason: '$key');
    }
  });

  testWidgets('closing the sheet or cancelling shows nothing', (t) async {
    for (final result in [null, back('error=cancelled')]) {
      final web = FakeWebAuth(result);
      await open(t, web);
      await t.tap(find.byKey(_google));
      await t.pumpAndSettle();
      expect(web.opened, 1);
      expect(
        find.text('No se pudo ingresar. Inténtalo de nuevo.'),
        findsNothing,
      );
      expect(find.text('Ingresando…'), findsNothing);
      expect(find.byKey(_google), findsOneWidget);
      // A fresh app for the next case.
      await t.pumpWidget(const SizedBox());
    }
  });

  testWidgets('not_registered shows its message', (t) async {
    await open(t, FakeWebAuth(back('error=not_registered')));
    await t.tap(find.byKey(_google));
    await t.pumpAndSettle();
    expect(
      find.text('No tienes una cuenta en esta institución.'),
      findsOneWidget,
    );
  });

  testWidgets('signs in to the institution that started the flow', (t) async {
    final secrets = MemorySecretStore();
    final c = await open(
      t,
      FakeWebAuth(back('pase=p1'), delay: const Duration(seconds: 1)),
      accounts: [
        fakeAccount(),
        fakeAccount(id: 'a2', origin: 'https://other.test', name: 'Otro'),
      ],
      secrets: secrets,
    );
    await t.tap(find.byKey(_google));
    await t.pump();
    // Another institution becomes active while the sheet is open.
    await c.read(accountsProvider.notifier).select('a2');
    await t.pumpAndSettle(const Duration(seconds: 2));
    final state = c.read(accountsProvider);
    expect(state.byId('a1')!.status, AccountStatus.signedIn);
    expect(state.byId('a2')!.status, AccountStatus.signedOut);
    expect(await secrets.read('refresh.a1'), 'rt');
    expect(await secrets.read('refresh.a2'), isNull);
    expect(
      server.requests
          .where((r) => r.uri.path.contains('/auth/'))
          .map((r) => r.uri.host)
          .toSet(),
      {'inst.test'},
    );
  });

  testWidgets('its buttons are big enough to touch and named', (t) async {
    final semantics = t.ensureSemantics();
    bothProviders();
    await open(t, FakeWebAuth(null));
    await t.ensureVisible(find.byKey(_microsoft));
    await t.pumpAndSettle();
    await expectLater(t, meetsGuideline(androidTapTargetGuideline));
    await expectLater(t, meetsGuideline(labeledTapTargetGuideline));
    semantics.dispose();
  });
}
