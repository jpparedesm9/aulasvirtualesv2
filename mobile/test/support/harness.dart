/// File: harness.dart
///
/// Shared setup for tests: sample accounts and a provider container whose
/// storage and network are all in memory.
library;

import 'dart:convert';

import 'package:app/core/network/api_client.dart';
import 'package:app/core/session/account.dart';
import 'package:app/core/storage/prefs.dart';
import 'package:app/core/storage/secret_store.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

import 'fake_server.dart';

/// Function: fakeAccount
///
/// A saved account of the institution `t1`. Unless it is signed out, it belongs
/// to the user `u1`.
Account fakeAccount({
  String id = 'a1',
  String origin = 'https://inst.test',
  String name = 'Colegio San Marcos',
  AccountStatus status = AccountStatus.signedOut,
  String? userName,
}) => Account(
  id: id,
  origin: origin,
  tenantId: 't1',
  institutionName: name,
  userId: status == AccountStatus.signedOut ? null : 'u1',
  userName: userName,
  status: status,
);

/// Function: makeContainer
///
/// A container as the app builds it, disposed when the test ends.
///
/// Parameters:
///
///    accounts - Saved beforehand; the first one is active.
///    server - Answers the requests; by default one that knows no route.
///    secrets - Secure store; by default an empty one in memory.
///    prefs - Preferences; pass the same ones twice to simulate a restart.
///
/// Returns:
///
///    The container.
ProviderContainer makeContainer({
  List<Account> accounts = const [],
  FakeServer? server,
  SecretStore? secrets,
  MemoryPrefs? prefs,
}) {
  final preferences = prefs ?? MemoryPrefs();
  if (accounts.isNotEmpty) {
    // `MemoryPrefs` stores before its future completes.
    preferences.setString(
      'accounts.v1',
      jsonEncode([for (final account in accounts) account.toJson()]),
    );
    preferences.setString('accounts.active', accounts.first.id);
  }
  final container = ProviderContainer(
    retry: (_, _) => null,
    overrides: [
      prefsProvider.overrideWithValue(preferences),
      secretStoreProvider.overrideWithValue(secrets ?? MemorySecretStore()),
      httpAdapterProvider.overrideWithValue(server ?? FakeServer()),
    ],
  );
  addTearDown(container.dispose);
  return container;
}

/// Class: ThrowingSecretStore
///
/// A secure store that is broken: every operation throws.
class ThrowingSecretStore implements SecretStore {
  @override
  Future<String?> read(String k) async => throw StateError('secure store');

  @override
  Future<void> write(String k, String v) async =>
      throw StateError('secure store');

  @override
  Future<void> delete(String k) async => throw StateError('secure store');
}
