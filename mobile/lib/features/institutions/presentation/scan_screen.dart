/// File: scan_screen.dart
///
/// Scanning the QR code of an institution. The camera starts, and its permission
/// is asked for, only when this screen opens.
library;

import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mobile_scanner/mobile_scanner.dart';

import '../../../core/l10n/gen/app_localizations.dart';
import '../../../core/widgets/primary_button.dart';

/// Class: ScanScreen
///
/// The screen at `Routes.scan`. It closes on the first code it reads, handing
/// its text (a `String`) to whoever opened it; it does not judge what the text
/// says. Closed by hand, it hands back nothing.
class ScanScreen extends StatelessWidget {
  const ScanScreen({super.key});

  void _onDetect(BuildContext context, BarcodeCapture capture) {
    // The camera keeps reading while the screen slides away, after a first code
    // or after going back; popping then would close the screen underneath.
    if (!context.mounted || !ModalRoute.of(context)!.isCurrent) return;
    for (final barcode in capture.barcodes) {
      if (barcode.rawValue case final text?) {
        context.pop(text);
        return;
      }
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: Text(AppLocalizations.of(context).scanQr)),
    body: MobileScanner(
      onDetect: (capture) => _onDetect(context, capture),
      errorBuilder: (context, error) => _CameraProblem(error.errorCode),
    ),
  );
}

/// Shown instead of the picture when the camera cannot be used.
class _CameraProblem extends StatelessWidget {
  const _CameraProblem(this.code);

  final MobileScannerErrorCode code;

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    return SafeArea(
      child: Center(
        // Scrolls with a large font.
        child: SingleChildScrollView(
          padding: const EdgeInsets.all(24),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Text(
                code == MobileScannerErrorCode.permissionDenied
                    ? l10n.cameraDenied
                    : l10n.cameraUnavailable,
                textAlign: TextAlign.center,
              ),
              const SizedBox(height: 16),
              PrimaryButton(label: l10n.back, onPressed: () => context.pop()),
            ],
          ),
        ),
      ),
    );
  }
}
