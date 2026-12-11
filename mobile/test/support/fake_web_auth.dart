/// File: fake_web_auth.dart
///
/// A stand-in for the browser sheet of the system.
library;

import 'package:app/features/auth/data/web_auth.dart';

/// Class: FakeWebAuth
///
/// Returns the same `result` for every sheet, after `delay`, and counts the
/// sheets it was asked to open. A null `result` is a person closing the sheet.
class FakeWebAuth implements WebAuth {
  FakeWebAuth(this.result, {this.delay = Duration.zero});

  final Uri? result;
  final Duration delay;

  /// Variable: opened
  ///
  /// How many sheets were opened.
  int opened = 0;

  /// Variable: urls
  ///
  /// The pages they were opened on, oldest first.
  final List<Uri> urls = [];

  @override
  Future<Uri?> authenticate(Uri url) async {
    opened++;
    urls.add(url);
    await Future<void>.delayed(delay);
    return result;
  }
}
