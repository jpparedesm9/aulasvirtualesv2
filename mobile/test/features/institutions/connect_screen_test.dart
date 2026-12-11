/// File: connect_screen_test.dart
///
/// The first screen: typing the address of an institution and getting to its
/// login.
library;

import 'dart:async';

import 'package:app/core/router/routes.dart';
import 'package:app/core/session/account.dart';
import 'package:app/core/session/accounts_controller.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

import '../../support/fake_server.dart';
import '../../support/harness.dart';

const _address = Key('address-field');
const _connect = Key('connect-button');

void main() {
  late FakeServer server;
  setUp(() => server = FakeServer());

  void institution() {
    server.on(
      'GET',
      'public/tenant',
      (_) => FakeReply.json({'id': 't1', 'name': 'Colegio San Marcos'}),
    );
    server.on('GET', 'public/theme', (_) => FakeReply.json({'logoUrl': null}));
    server.on(
      'GET',
      'public/auth-methods',
      (_) => FakeReply.json({
        'methods': ['local'],
      }),
    );
  }

  Future<void> submit(WidgetTester t, String address) async {
    await t.enterText(find.byKey(_address), address);
    await t.tap(find.byKey(_connect));
    await t.pumpAndSettle();
  }

  testWidgets('connects and shows the login of that institution', (t) async {
    institution();
    final c = await pumpApp(t, server: server, location: Routes.connect);
    await submit(t, 'micolegio');
    expect(
      c.read(accountsProvider).active!.origin,
      'https://micolegio.aulasvirtuales.cloud',
    );
    expect(find.text('Colegio San Marcos'), findsOneWidget);
  });

  testWidgets('unknown institution: message under the field', (t) async {
    server.on(
      'GET',
      'public/tenant',
      (_) => FakeReply.problem(404, 'TENANT_NOT_FOUND'),
    );
    final c = await pumpApp(t, server: server, location: Routes.connect);
    await submit(t, 'nadie');
    final message = find.text(
      'No encontramos esa institución. Revisa la dirección.',
    );
    expect(message, findsOneWidget);
    expect(
      t.getTopLeft(message).dy,
      greaterThan(t.getBottomLeft(find.byKey(_address)).dy),
    );
    expect(
      t.getBottomLeft(message).dy,
      lessThan(t.getTopLeft(find.byKey(_connect)).dy),
    );
    expect(c.read(accountsProvider).accounts, isEmpty);
  });

  testWidgets('an e-mail is not an address and sends nothing', (t) async {
    await pumpApp(t, server: server, location: Routes.connect);
    await submit(t, 'ana@colegio.edu');
    expect(server.requests, isEmpty);
    expect(find.textContaining('Escribe la dirección'), findsOneWidget);
  });

  testWidgets('trying again clears the earlier message', (t) async {
    await pumpApp(t, server: server, location: Routes.connect);
    await submit(t, 'ana@colegio.edu');
    server.on('GET', 'public/tenant', (_) => FakeReply.offline());
    await submit(t, 'micolegio');
    expect(find.textContaining('Escribe la dirección'), findsNothing);
    expect(find.textContaining('Sin conexión'), findsOneWidget);
  });

  testWidgets('while connecting: a spinner, and taps do nothing', (t) async {
    final answer = Completer<FakeReply>();
    server.on('GET', 'public/tenant', (_) => answer.future);
    await pumpApp(t, server: server, location: Routes.connect);
    // The spinner never settles, so the clock is advanced by hand: enough for
    // the request to leave.
    Future<void> wait() => t.pump(const Duration(milliseconds: 100));
    await t.enterText(find.byKey(_address), 'micolegio');
    await t.tap(find.byKey(_connect));
    await wait();
    expect(find.byType(CircularProgressIndicator), findsOneWidget);

    await t.tap(find.byKey(_connect), warnIfMissed: false);
    // The keyboard action must not start a second request either.
    t.widget<TextField>(find.byKey(_address)).onSubmitted!('micolegio');
    await wait();
    expect(server.count('GET', 'public/tenant'), 1);

    answer.complete(FakeReply.offline());
    await t.pumpAndSettle();
    expect(find.byType(CircularProgressIndicator), findsNothing);
  });

  testWidgets('the keyboard action connects too', (t) async {
    institution();
    final c = await pumpApp(t, server: server, location: Routes.connect);
    await t.enterText(find.byKey(_address), 'micolegio');
    await t.testTextInput.receiveAction(TextInputAction.go);
    await t.pumpAndSettle();
    expect(c.read(accountsProvider).accounts, hasLength(1));
  });

  testWidgets('an institution already signed in goes to its home', (t) async {
    institution();
    final c = await pumpApp(
      t,
      server: server,
      location: Routes.connect,
      accounts: [
        fakeAccount(
          origin: 'https://micolegio.aulasvirtuales.cloud',
          status: AccountStatus.signedIn,
        ),
      ],
    );
    await submit(t, 'micolegio');
    expect(c.read(accountsProvider).accounts, hasLength(1));
    expect(find.text('Inicio'), findsOneWidget);
  });

  testWidgets('help opens a sheet that explains the address', (t) async {
    await pumpApp(t, server: server, location: Routes.connect);
    await t.tap(find.byKey(const Key('help-button')));
    await t.pumpAndSettle();
    expect(find.byType(BottomSheet), findsOneWidget);
    expect(
      find.textContaining('Es la dirección que usas en el navegador'),
      findsOneWidget,
    );
  });

  testWidgets('shows its controls, big enough to touch and named', (t) async {
    final semantics = t.ensureSemantics();
    await pumpApp(t, server: server, location: Routes.connect);
    expect(find.text('AulasVirtuales'), findsOneWidget);
    for (final key in [
      'address-field',
      'connect-button',
      'scan-button',
      'help-button',
      'settings-button',
    ]) {
      expect(find.byKey(Key(key)), findsOneWidget, reason: key);
    }
    expect(find.byTooltip('Configuración'), findsOneWidget);
    await expectLater(t, meetsGuideline(androidTapTargetGuideline));
    await expectLater(t, meetsGuideline(labeledTapTargetGuideline));
    semantics.dispose();
  });

  testWidgets('without institutions the app opens here', (t) async {
    await pumpApp(t, server: server);
    expect(find.byKey(_address), findsOneWidget);
  });

  testWidgets('the router follows the session', (t) async {
    final c = await pumpApp(
      t,
      accounts: [fakeAccount(status: AccountStatus.signedIn)],
    );
    expect(find.text('Inicio'), findsOneWidget);
    await c.read(accountsProvider.notifier).markExpired('a1');
    await t.pumpAndSettle();
    expect(find.text('Inicio'), findsNothing);
    expect(find.text('Colegio San Marcos'), findsOneWidget);
  });
}
