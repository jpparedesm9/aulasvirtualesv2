/// File: prefs.dart
///
/// Preferences: what the app remembers that is not secret. Tokens never go
/// here; they go to the `SecretStore`.
library;

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:shared_preferences/shared_preferences.dart';

/// Class: Prefs
///
/// Text values by key. Reading is immediate, so the first frame does not wait.
abstract interface class Prefs {
  /// Function: getString
  ///
  /// The value saved under a key, or null.
  String? getString(String k);

  /// Function: setString
  ///
  /// Saves a value under a key.
  Future<void> setString(String k, String v);

  /// Function: remove
  ///
  /// Forgets a key.
  Future<void> remove(String k);
}

/// Class: SharedPrefs
///
/// The preferences of the system, loaded into memory when opened.
class SharedPrefs implements Prefs {
  SharedPrefs._(this._prefs);

  final SharedPreferencesWithCache _prefs;

  /// Function: open
  ///
  /// Loads the preferences. Call it once, before the app starts.
  static Future<SharedPrefs> open() async => SharedPrefs._(
    await SharedPreferencesWithCache.create(
      cacheOptions: const SharedPreferencesWithCacheOptions(),
    ),
  );

  @override
  String? getString(String k) => _prefs.getString(k);

  @override
  Future<void> setString(String k, String v) => _prefs.setString(k, v);

  @override
  Future<void> remove(String k) => _prefs.remove(k);
}

/// Class: MemoryPrefs
///
/// Preferences that last as long as the object, for tests. A change is visible
/// as soon as the call is made.
class MemoryPrefs implements Prefs {
  final _values = <String, String>{};

  @override
  String? getString(String k) => _values[k];

  @override
  Future<void> setString(String k, String v) async => _values[k] = v;

  @override
  Future<void> remove(String k) async => _values.remove(k);
}

/// Variable: prefsProvider
///
/// The `Prefs` of the app. Opening them is asynchronous, so `main` does it and
/// overrides this provider.
final prefsProvider = Provider<Prefs>(
  (_) => throw UnimplementedError('prefsProvider must be overridden'),
);
