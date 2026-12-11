/// File: architecture_test.dart
///
/// Enforces the import rules of the app by reading the sources under `lib/`:
///
/// - `features/x` never imports `features/y`.
/// - `core` never imports `features`, `app.dart` or `app_router.dart`.
/// - Only `core/network` imports `dio`.
/// - Only `core/storage` imports `flutter_secure_storage`.
library;

import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

void main() {
  test('the checker catches each rule', () {
    expect(
      findViolations({
        'lib/features/auth/a.dart':
            "import 'package:app/features/home/h.dart';",
        'lib/core/session/b.dart': "import '../../features/auth/a.dart';",
        'lib/features/home/h.dart': "import 'package:dio/dio.dart';",
        'lib/core/session/c.dart': "import 'package:flutter_secure_storage/flutter_secure_storage.dart';",
      }),
      hasLength(4),
    );
  });

  test('the checker catches imports of the composition files and exports', () {
    expect(
      findViolations({
        'lib/core/router/a.dart': "import '../../app_router.dart';",
        'lib/core/router/b.dart': "import 'package:app/app.dart';",
        'lib/features/auth/c.dart': "export '../home/h.dart';",
      }),
      hasLength(3),
    );
  });

  test('the checker allows what the rules allow', () {
    expect(
      findViolations({
        'lib/app_router.dart': "import 'features/auth/a.dart';",
        'lib/features/auth/presentation/a.dart':
            "import '../data/b.dart';\n"
            "import 'package:app/core/config/app_config.dart';",
        'lib/core/network/c.dart': "import 'package:dio/dio.dart';",
        'lib/core/storage/d.dart': "import 'package:flutter_secure_storage/flutter_secure_storage.dart';",
        'lib/core/session/e.dart':
            "// import 'package:dio/dio.dart';\n"
            "import '../network/c.dart';",
      }),
      isEmpty,
    );
  });

  test('lib/ respects the rules', () {
    final sources = readLibSources();
    expect(sources, isNotEmpty);
    expect(findViolations(sources), isEmpty);
  });
}

/// Function: readLibSources
///
/// Reads every Dart file under `lib/`. Tests run from the project root.
///
/// Returns:
///
///    File contents keyed by their path relative to the project, with `/`
///    separators (`lib/core/...`).
Map<String, String> readLibSources() => {
  for (final file in Directory(
    'lib',
  ).listSync(recursive: true).whereType<File>())
    if (file.path.endsWith('.dart'))
      file.path.replaceAll(r'\', '/'): file.readAsStringSync(),
};

/// An `import` or `export` directive at the start of a line; commented-out
/// directives do not match.
final _directive = RegExp(r'^\s*(?:import|export)\s[^;]*;', multiLine: true);

/// Every URI inside a directive, including those of a conditional import.
final _quoted = RegExp('''['"]([^'"]+)['"]''');

/// Function: findViolations
///
/// Checks the imports and exports of each source against the rules above.
///
/// Parameters:
///
///    sourcesByPath - File contents keyed by path (`lib/...`).
///
/// Returns:
///
///    One message per broken rule; empty when everything is allowed.
List<String> findViolations(Map<String, String> sourcesByPath) {
  final violations = <String>[];
  for (final MapEntry(key: path, value: source) in sourcesByPath.entries) {
    for (final directive in _directive.allMatches(source)) {
      for (final match in _quoted.allMatches(directive.group(0)!)) {
        final uri = match.group(1)!;
        final reason = _brokenRule(path, uri);
        if (reason != null) violations.add('$path imports $uri: $reason');
      }
    }
  }
  return violations;
}

/// The rule that importing [uri] from [path] breaks, or null.
String? _brokenRule(String path, String uri) {
  if (uri.startsWith('package:dio/') && !path.startsWith('lib/core/network/')) {
    return 'only core/network imports dio';
  }
  if (uri.startsWith('package:flutter_secure_storage') &&
      !path.startsWith('lib/core/storage/')) {
    return 'only core/storage imports flutter_secure_storage';
  }

  final target = _resolve(path, uri);
  if (target == null) return null;

  if (path.startsWith('lib/core/') &&
      (target.startsWith('lib/features/') ||
          target == 'lib/app.dart' ||
          target == 'lib/app_router.dart')) {
    return 'core does not import features, app.dart or app_router.dart';
  }

  final from = _featureOf(path);
  final to = _featureOf(target);
  if (from != null && to != null && from != to) {
    return 'a feature does not import another feature';
  }
  return null;
}

/// Resolves a relative or `package:app/` URI to a `lib/...` path; null for
/// anything outside this app.
String? _resolve(String fromPath, String uri) {
  if (uri.startsWith('package:app/')) {
    return 'lib/${uri.substring('package:app/'.length)}';
  }
  if (uri.contains(':')) return null;
  return Uri.parse(fromPath).resolve(uri).path;
}

/// The feature a `lib/features/<name>/...` path belongs to, or null.
String? _featureOf(String path) {
  final parts = path.split('/');
  return parts.length > 3 && parts[1] == 'features' ? parts[2] : null;
}
