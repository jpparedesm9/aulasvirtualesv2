/// File: platform_config_test.dart
///
/// Checks values in the native project files that no widget test reads.
library;

import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

void main() {
  // iOS shows CFBundleName, not the display name, in the sign-in prompt of the
  // system browser sheet.
  test('iOS names the app AulasVirtuales everywhere the system shows it', () {
    final plist = File('ios/Runner/Info.plist').readAsStringSync();
    for (final key in ['CFBundleName', 'CFBundleDisplayName']) {
      final value = RegExp('<key>$key</key>\\s*<string>([^<]*)</string>')
          .firstMatch(plist)
          ?.group(1);
      expect(value, 'AulasVirtuales', reason: key);
    }
  });
}
