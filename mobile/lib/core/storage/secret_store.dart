/// File: secret_store.dart
///
/// The secure store of the system, the only place where a refresh token is
/// written.
library;

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';

/// Function: refreshTokenKey
///
/// Key under which the refresh token of an account is stored.
String refreshTokenKey(String accountId) => 'refresh.$accountId';

/// Class: SecretStore
///
/// Secret text values by key. Any operation may throw: the system can refuse
/// access to its store.
abstract interface class SecretStore {
  /// Function: read
  ///
  /// The value saved under a key, or null.
  Future<String?> read(String k);

  /// Function: write
  ///
  /// Saves a value under a key.
  Future<void> write(String k, String v);

  /// Function: delete
  ///
  /// Forgets a key.
  Future<void> delete(String k);
}

/// Class: KeychainSecretStore
///
/// Keychain on iOS, Keystore on Android. Nothing in it reaches a device backup:
/// on iOS items are bound to this device, and on Android backups are turned off
/// in the manifest.
class KeychainSecretStore implements SecretStore {
  const KeychainSecretStore();

  static const _storage = FlutterSecureStorage(
    iOptions: IOSOptions(
      accessibility: KeychainAccessibility.first_unlock_this_device,
    ),
  );

  @override
  Future<String?> read(String k) => _storage.read(key: k);

  @override
  Future<void> write(String k, String v) => _storage.write(key: k, value: v);

  @override
  Future<void> delete(String k) => _storage.delete(key: k);
}

/// Class: MemorySecretStore
///
/// A store that lasts as long as the object, for tests.
class MemorySecretStore implements SecretStore {
  final _values = <String, String>{};

  @override
  Future<String?> read(String k) async => _values[k];

  @override
  Future<void> write(String k, String v) async => _values[k] = v;

  @override
  Future<void> delete(String k) async => _values.remove(k);
}

/// Variable: secretStoreProvider
///
/// The `SecretStore` of the app. Tests override it.
final secretStoreProvider = Provider<SecretStore>(
  (_) => const KeychainSecretStore(),
);
