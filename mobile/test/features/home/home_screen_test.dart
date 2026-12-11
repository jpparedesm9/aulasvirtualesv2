/// File: home_screen_test.dart
///
/// The minimal home of the signed-in institution.
library;

import 'dart:async';

import 'package:app/core/session/account.dart';
import 'package:app/core/session/accounts_controller.dart';
import 'package:app/core/storage/secret_store.dart';
import 'package:app/core/widgets/institution_logo.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

import '../../support/fake_server.dart';
import '../../support/harness.dart';

const _switch = Key('switch-institution');
const _signOut = Key('sign-out');

final _ana = fakeAccount(status: AccountStatus.signedIn, userName: 'Ana');

void main() {
  testWidgets('greets, shows the logo and says what is coming', (t) async {
    await pumpApp(t, accounts: [_ana]);
    expect(find.text('Hola, Ana'), findsOneWidget);
    expect(
      find.descendant(
        of: find.byType(AppBar),
        matching: find.byType(InstitutionLogo),
      ),
      findsOneWidget,
    );
    expect(
      find.text('Aquí irán tus cursos, el calendario y los avisos.'),
      findsOneWidget,
    );
  });

  testWidgets('signing out revokes on the server and keeps the institution', (
    t,
  ) async {
    final server = FakeServer()
      ..on('POST', 'auth/logout', (_) => FakeReply.html('', status: 204));
    final secrets = MemorySecretStore();
    await secrets.write('refresh.a1', 'r1');
    await pumpApp(
      t,
      accounts: [fakeAccount(status: AccountStatus.signedIn, userName: 'Ana')],
      server: server,
      secrets: secrets,
    );
    await t.pumpAndSettle();
    await t.tap(find.byKey(const Key('sign-out')));
    await t.pumpAndSettle();
    expect(server.count('POST', 'auth/logout'), 1);
    expect(find.text('Sin sesión'), findsOneWidget);
  });

  testWidgets('signing out does not wait for the server', (t) async {
    final answer = Completer<FakeReply>();
    final server = FakeServer()
      ..on('POST', 'auth/logout', (_) => answer.future);
    final secrets = MemorySecretStore();
    await secrets.write('refresh.a1', 'r1');
    await pumpApp(t, accounts: [_ana], server: server, secrets: secrets);
    await t.tap(find.byKey(_signOut));
    await t.pumpAndSettle();
    expect(find.text('Sin sesión'), findsOneWidget);
    expect(await secrets.read('refresh.a1'), isNull);
    answer.complete(FakeReply.html('', status: 204));
    await t.pumpAndSettle();
  });

  testWidgets('switch institution opens the list, still signed in', (t) async {
    final c = await pumpApp(t, accounts: [_ana]);
    await t.tap(find.byKey(_switch));
    await t.pumpAndSettle();
    expect(find.text('Tus instituciones'), findsOneWidget);
    expect(c.read(accountsProvider).active!.status, AccountStatus.signedIn);
  });

  testWidgets('paints what is saved and brings the brand up to date behind', (
    t,
  ) async {
    final answer = Completer<FakeReply>();
    final server = FakeServer()
      ..on('GET', 'public/tenant', (_) => answer.future)
      ..on('GET', 'public/theme', (_) => FakeReply.json({'logoUrl': null}));
    final c = await pumpApp(t, accounts: [_ana], server: server);
    expect(find.text('Hola, Ana'), findsOneWidget);
    answer.complete(FakeReply.json({'id': 't1', 'name': 'Colegio Nuevo'}));
    await t.pumpAndSettle();
    final account = c.read(accountsProvider).active!;
    expect(account.institutionName, 'Colegio Nuevo');
    expect(account.status, AccountStatus.signedIn);
    expect(account.userName, 'Ana');
  });

  testWidgets('its controls are big enough to touch and named', (t) async {
    final semantics = t.ensureSemantics();
    await pumpApp(t, accounts: [_ana]);
    expect(find.byKey(_switch), findsOneWidget);
    expect(find.byKey(_signOut), findsOneWidget);
    await expectLater(t, meetsGuideline(androidTapTargetGuideline));
    await expectLater(t, meetsGuideline(labeledTapTargetGuideline));
    semantics.dispose();
  });

  testWidgets('scrolls with large text on a small phone', (t) async {
    t.view.physicalSize = const Size(320, 568);
    t.view.devicePixelRatio = 1;
    t.platformDispatcher.textScaleFactorTestValue = 2;
    addTearDown(t.view.reset);
    addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);
    await pumpApp(t, accounts: [_ana]);
    await t.ensureVisible(find.byKey(_signOut));
    await t.pumpAndSettle();
    expect(t.takeException(), isNull);
  });
}
