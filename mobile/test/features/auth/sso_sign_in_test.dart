/// File: sso_sign_in_test.dart
///
/// The Google or Microsoft sign-in: start, browser sheet, return and exchange.
library;

import 'package:app/core/errors/failure.dart';
import 'package:app/core/network/api_client.dart';
import 'package:app/features/auth/data/sso_sign_in.dart';
import 'package:app/features/auth/data/web_auth.dart';
import 'package:app/features/auth/domain/sso_callback.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

import '../../support/fake_server.dart';
import '../../support/fake_web_auth.dart';

void main() {
  late FakeServer server;
  late ApiClient client;
  setUp(() {
    server = FakeServer();
    client = ApiClient(Uri.parse('https://inst.test'), adapter: server);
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
  });

  Uri back(String query) => Uri.parse('aulasvirtuales://sso?$query');

  Matcher ssoFailure(String code) => throwsA(
    isA<Failure>()
        .having((f) => f.kind, 'kind', FailureKind.sso)
        .having((f) => f.code, 'code', code),
  );

  test('exchanges the pass with the binding it kept', () async {
    final web = FakeWebAuth(back('pase=p1'));
    final out = await SsoSignIn(client, web).run('google');
    expect((out as SsoSignedIn).tokens.accessToken, 'at');
    expect(out.tokens.refreshToken, 'rt');
    expect(web.urls, [Uri.parse('https://accounts.test/o')]);
    expect(server.requests.first.data, {'provider': 'google', 'client': 'app'});
    expect(server.requests.last.data, {'pase': 'p1', 'binding': 'b1'});
  });

  test('closing the sheet or cancelling is not an error', () async {
    for (final result in [null, back('error=cancelled')]) {
      expect(
        await SsoSignIn(client, FakeWebAuth(result)).run('google'),
        isA<SsoCancelled>(),
      );
    }
    expect(server.count('POST', 'auth/sso/exchange'), 0);
  });

  test('a provider error reaches the screen with its code', () async {
    await expectLater(
      SsoSignIn(
        client,
        FakeWebAuth(back('error=not_registered')),
      ).run('google'),
      ssoFailure('not_registered'),
    );
    expect(server.count('POST', 'auth/sso/exchange'), 0);
  });

  test('a return with neither pass nor error has failed', () async {
    for (final result in [
      back('x=1'),
      back('pase='),
      back('error='),
      Uri.parse('aulasvirtuales://other?pase=p1'),
    ]) {
      await expectLater(
        SsoSignIn(client, FakeWebAuth(result)).run('google'),
        ssoFailure('failed'),
        reason: '$result',
      );
    }
    expect(server.count('POST', 'auth/sso/exchange'), 0);
  });

  test('a refused pass is a failed sign-in, not a wrong password', () async {
    server.on(
      'POST',
      'auth/sso/exchange',
      (_) => FakeReply.problem(401, 'INVALID_CREDENTIALS'),
    );
    await expectLater(
      SsoSignIn(client, FakeWebAuth(back('pase=p1'))).run('google'),
      ssoFailure('failed'),
    );
  });

  test('a lost connection during the exchange says so', () async {
    server.on('POST', 'auth/sso/exchange', (_) => FakeReply.offline());
    await expectLater(
      SsoSignIn(client, FakeWebAuth(back('pase=p1'))).run('google'),
      throwsA(
        isA<Failure>().having((f) => f.kind, 'kind', FailureKind.offline),
      ),
    );
  });

  test('a provider that is off does not open the sheet', () async {
    server.on(
      'POST',
      'auth/sso/start',
      (_) => FakeReply.problem(
        422,
        'VALIDATION',
        errors: [
          {'field': 'provider', 'reason': 'not_enabled'},
        ],
      ),
    );
    final web = FakeWebAuth(null);
    await expectLater(
      SsoSignIn(client, web).run('google'),
      ssoFailure('not_enabled'),
    );
    expect(web.opened, 0);
  });

  test('only a web page is opened in the sheet', () async {
    final web = FakeWebAuth(null);
    for (final start in <Map<String, dynamic>>[
      {'authorizationUrl': 'intent://x', 'binding': 'b1'},
      {'authorizationUrl': 'aulasvirtuales://sso?pase=p1', 'binding': 'b1'},
      {'authorizationUrl': 'https://accounts.test/o'},
      {'binding': 'b1'},
    ]) {
      server.on('POST', 'auth/sso/start', (_) => FakeReply.json(start));
      await expectLater(
        SsoSignIn(client, web).run('google'),
        ssoFailure('failed'),
        reason: '$start',
      );
    }
    expect(web.opened, 0);
  });

  test('reads the pass or the error of a return', () {
    expect(parseSsoCallback(back('pase=p1')), (pass: 'p1', error: null));
    expect(parseSsoCallback(back('error=pending')), (
      pass: null,
      error: 'pending',
    ));
    expect(parseSsoCallback(Uri.parse('https://sso?pase=p1')), (
      pass: null,
      error: null,
    ));
    // Percent escapes that are not text.
    expect(parseSsoCallback(back('pase=%FF')), (pass: null, error: null));
  });

  group('the sheet of the system', () {
    const channel = MethodChannel('flutter_web_auth_2');
    final page = Uri.parse('https://accounts.test/o');
    late List<MethodCall> calls;

    void answers(Future<Object?> Function() answer) {
      TestWidgetsFlutterBinding.ensureInitialized().defaultBinaryMessenger
          .setMockMethodCallHandler(channel, (call) async {
            if (call.method != 'authenticate') return null;
            calls.add(call);
            return answer();
          });
    }

    setUp(() => calls = []);
    tearDown(
      () => TestWidgetsFlutterBinding.ensureInitialized().defaultBinaryMessenger
          .setMockMethodCallHandler(channel, null),
    );

    test('returns through the scheme of the app', () async {
      answers(() async => 'aulasvirtuales://sso?pase=p1');
      expect(await SystemWebAuth().authenticate(page), back('pase=p1'));
      final arguments = calls.single.arguments as Map;
      expect(arguments['url'], '$page');
      expect(arguments['callbackUrlScheme'], 'aulasvirtuales');
    });

    test('closed by the person: nothing', () async {
      answers(() async => throw PlatformException(code: 'CANCELED'));
      expect(await SystemWebAuth().authenticate(page), isNull);
    });

    test('unable to open: a failed sign-in', () async {
      answers(() async => throw PlatformException(code: 'NO_BROWSER'));
      await expectLater(
        SystemWebAuth().authenticate(page),
        ssoFailure('failed'),
      );
    });

    test('a return that is not an address: a failed sign-in', () async {
      answers(() async => 'aulasvirtuales://[nope');
      await expectLater(
        SystemWebAuth().authenticate(page),
        ssoFailure('failed'),
      );
    });

    test('a phone without the plugin: a failed sign-in', () async {
      // No handler at all, which is how a missing plugin answers.
      TestWidgetsFlutterBinding.ensureInitialized().defaultBinaryMessenger
          .setMockMethodCallHandler(channel, null);
      await expectLater(
        SystemWebAuth().authenticate(page),
        ssoFailure('failed'),
      );
    });
  });
}
