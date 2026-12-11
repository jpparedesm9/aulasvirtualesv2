/// File: brand_refresh.dart
///
/// Bringing the saved name and logo of an institution up to date. Screens paint
/// what is saved and ask for this without waiting for it.
library;

import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../errors/failure.dart';
import '../network/api_client.dart';
import 'account.dart';
import 'accounts_controller.dart';
import 'institution_api.dart';
import 'institution_brand.dart';

/// Class: BrandRefresher
///
/// Asks an institution how it presents itself now and saves what changed.
class BrandRefresher {
  BrandRefresher(this._ref);

  final Ref _ref;

  /// Function: refresh
  ///
  /// Saves the name and logo of the institution if they changed. A failure is
  /// ignored: what is saved stays on screen.
  ///
  /// Parameters:
  ///
  ///    account - The saved institution, as it is when asked.
  Future<void> refresh(Account account) async {
    final client = _ref.read(apiClientProvider(account.origin));
    final InstitutionBrand? brand;
    try {
      brand = await InstitutionApi(client).refreshBrand(account);
    } on Failure {
      return;
    }
    if (brand == null) return;
    // Applied to the account as it is now: its session may have changed while
    // the institution was asked. A host that now claims to be another
    // institution changes nothing.
    final current = _ref.read(accountsProvider).byId(account.id);
    if (current == null || current.tenantId != brand.tenantId) return;
    await _ref.read(accountsProvider.notifier).save(current.withBrand(brand));
  }
}

/// Variable: brandRefresherProvider
///
/// The one `BrandRefresher`. It outlives the screen that asked.
final brandRefresherProvider = Provider<BrandRefresher>(BrandRefresher.new);
