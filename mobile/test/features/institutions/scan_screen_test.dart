/// File: scan_screen_test.dart
///
/// Connecting an institution by scanning its QR code. The camera is replaced by
/// a fake, which reads whatever the test hands it.
library;

import 'dart:async';

import 'package:app/core/router/routes.dart';
import 'package:app/core/session/accounts_controller.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mobile_scanner/mobile_scanner.dart';

import '../../support/fake_server.dart';
import '../../support/harness.dart';

const _address = Key('address-field');
const _scan = Key('scan-button');

void main() {
  late FakeServer server;
  late _FakeCamera camera;
  final realCamera = MobileScannerPlatform.instance;

  setUp(() {
    server = FakeServer()
      ..on(
        'GET',
        'public/tenant',
        (_) => FakeReply.json({'id': 't1', 'name': 'Colegio San Marcos'}),
      )
      ..on('GET', 'public/theme', (_) => FakeReply.json({'logoUrl': null}))
      ..on(
        'GET',
        'public/auth-methods',
        (_) => FakeReply.json({
          'methods': ['local'],
        }),
      );
    camera = _FakeCamera();
    MobileScannerPlatform.instance = camera;
    // The plugin remembers, between tests too, who holds the camera.
    MobileScannerController.resetPlatformSessionOwner();
  });
  tearDown(() => MobileScannerPlatform.instance = realCamera);

  Future<ProviderContainer> open(WidgetTester t) =>
      pumpApp(t, server: server, location: Routes.connect);

  Future<void> tapScan(WidgetTester t) async {
    await t.tap(find.byKey(_scan));
    await t.pumpAndSettle();
  }

  String typed(WidgetTester t) =>
      t.widget<TextField>(find.byKey(_address)).controller!.text;

  testWidgets('the camera is not touched until the button is tapped', (
    t,
  ) async {
    await open(t);
    expect(camera.starts, 0);
    expect(find.byType(MobileScanner), findsNothing);
    await tapScan(t);
    expect(camera.starts, 1);
    expect(find.byType(MobileScanner), findsOneWidget);
  });

  testWidgets('a scanned address connects that institution', (t) async {
    final c = await open(t);
    await tapScan(t);
    camera.read('https://micolegio.aulasvirtuales.cloud/login');
    await t.pumpAndSettle();
    expect(
      c.read(accountsProvider).active!.origin,
      'https://micolegio.aulasvirtuales.cloud',
    );
    expect(find.text('Colegio San Marcos'), findsOneWidget);
    expect(find.byType(MobileScanner), findsNothing);
  });

  testWidgets('a code that is not an address says so and sends nothing', (
    t,
  ) async {
    await open(t);
    await tapScan(t);
    // Typed by hand this would be completed into an address; scanned, it is not.
    camera.read('micolegio');
    await t.pumpAndSettle();
    expect(typed(t), 'micolegio');
    expect(find.textContaining('Escribe la dirección'), findsOneWidget);
    expect(server.requests, isEmpty);
  });

  testWidgets('only the first reading counts', (t) async {
    await open(t);
    await tapScan(t);
    camera
      ..read('WIFI:S:red;;')
      ..read('https://micolegio.aulasvirtuales.cloud');
    await t.pumpAndSettle();
    expect(typed(t), 'WIFI:S:red;;');
    expect(server.requests, isEmpty);
  });

  testWidgets('a code without text is not a reading', (t) async {
    await open(t);
    await tapScan(t);
    camera.read(null);
    await t.pumpAndSettle();
    expect(find.byType(MobileScanner), findsOneWidget);
  });

  testWidgets('a code read while leaving is ignored', (t) async {
    await open(t);
    await tapScan(t);
    // Not `pageBack`, which looks for the back button of another library.
    await t.tap(find.byType(BackButton));
    await t.pump();
    // The scanner is still on screen, sliding away.
    expect(find.byType(MobileScanner), findsOneWidget);
    camera.read('https://micolegio.aulasvirtuales.cloud');
    await t.pumpAndSettle();
    expect(find.byKey(_address), findsOneWidget);
    expect(typed(t), isEmpty);
    expect(server.requests, isEmpty);
  });

  testWidgets('the scan button waits while connecting', (t) async {
    final answer = Completer<FakeReply>();
    server.on('GET', 'public/tenant', (_) => answer.future);
    await open(t);
    await t.enterText(find.byKey(_address), 'micolegio');
    await t.tap(find.byKey(const Key('connect-button')));
    await t.pump(const Duration(milliseconds: 100));
    expect(t.widget<OutlinedButton>(find.byKey(_scan)).enabled, isFalse);

    answer.complete(FakeReply.offline());
    await t.pumpAndSettle();
    expect(t.widget<OutlinedButton>(find.byKey(_scan)).enabled, isTrue);
  });

  testWidgets('camera denied: a message and a way back', (t) async {
    final semantics = t.ensureSemantics();
    camera.error = MobileScannerErrorCode.permissionDenied;
    await open(t);
    await tapScan(t);
    expect(
      find.text(
        'No tienes activado el permiso de la cámara. Actívalo en los ajustes '
        'de tu teléfono o escribe la dirección.',
      ),
      findsOneWidget,
    );
    await expectLater(t, meetsGuideline(androidTapTargetGuideline));
    await expectLater(t, meetsGuideline(labeledTapTargetGuideline));

    await t.tap(find.text('Volver'));
    await t.pumpAndSettle();
    expect(find.byKey(_address), findsOneWidget);
    semantics.dispose();
  });

  testWidgets('no usable camera: it does not blame the permission', (t) async {
    camera.error = MobileScannerErrorCode.unsupported;
    await open(t);
    await tapScan(t);
    expect(
      find.text('No pudimos abrir la cámara. Escribe la dirección.'),
      findsOneWidget,
    );
    expect(find.textContaining('permiso'), findsNothing);
    expect(find.text('Volver'), findsOneWidget);
  });
}

/// A camera that starts at once, or fails with [error].
class _FakeCamera extends MobileScannerPlatform {
  final _captures = StreamController<BarcodeCapture?>.broadcast();

  MobileScannerErrorCode? error;
  int starts = 0;

  /// Reads one code holding [text].
  void read(String? text) =>
      _captures.add(BarcodeCapture(barcodes: [Barcode(rawValue: text)]));

  @override
  Stream<BarcodeCapture?> get barcodesStream => _captures.stream;

  @override
  Stream<TorchState> get torchStateStream => const Stream.empty();

  @override
  Stream<double> get zoomScaleStateStream => const Stream.empty();

  @override
  Future<MobileScannerViewAttributes> start(StartOptions startOptions) async {
    starts++;
    if (error case final code?) throw MobileScannerException(errorCode: code);
    return const MobileScannerViewAttributes(
      cameraDirection: CameraFacing.back,
      currentTorchMode: TorchState.unavailable,
      size: Size(480, 640),
    );
  }

  @override
  Widget buildCameraView() => const SizedBox.expand();

  @override
  Future<void> updateScanWindow(Rect? window) async {}

  @override
  Future<void> stop() async {}

  @override
  Future<void> pause() async {}

  @override
  Future<void> dispose() async {}
}
