/**
 * Accounts as the customer sees them: owner, kind, currency and lifecycle. Balances come from the ledger.
 */
@ApplicationModule(allowedDependencies = {"ledger", "shared"})
package io.github.alexandervoyuev.ledgerpayments.accounts;

import org.springframework.modulith.ApplicationModule;
