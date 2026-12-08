/**
 * The only module that writes money: ledger accounts, journal entries, postings and balances.
 * A leaf module: every module that moves money calls {@code LedgerApi}, and the ledger calls no other module.
 */
@ApplicationModule(allowedDependencies = "shared")
package io.github.alexandervoyuev.ledgerpayments.ledger;

import org.springframework.modulith.ApplicationModule;
