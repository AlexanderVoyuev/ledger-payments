package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class AccountRequestTest {

	private static final UUID ANNA = UUID.fromString("3f9c2a71-8d4e-4b6a-9e15-7c0d2b8f4a63");

	@Test
	void refusesToCloseAnAccountWithTheKeyThatOpenedIt() {
		UUID a1 = UUID.fromString("9b2e6f14-1c7a-4d85-b3e0-5a8d1f6c2e97");
		Account opened = Account.open(a1, ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		AccountRequest opening = new AccountRequest(ANNA, "K1", Currency.EUR, a1, Instant.parse("2026-12-20T09:00:00Z"));

		assertThatThrownBy(() -> opening.answerCloseRepeat(a1, opened))
			.isInstanceOf(IdempotencyKeyReusedException.class)
			.hasMessage("This Idempotency-Key was already used for another request");
	}

	@Test
	void refusesToCloseAnotherAccountWithTheKeyThatClosedOne() {
		UUID a1 = UUID.fromString("9b2e6f14-1c7a-4d85-b3e0-5a8d1f6c2e97");
		UUID a2 = UUID.fromString("41d7c8e2-6a3f-4b19-8e5d-2c9f0a7b3d16");
		Account closed = Account.open(a1, ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"))
			.close(Instant.parse("2026-12-20T14:30:00Z"));
		AccountRequest closing = new AccountRequest(ANNA, "K1", AccountRequest.Kind.CLOSE, Currency.EUR, a1,
				Instant.parse("2026-12-20T14:30:00Z"));

		assertThatThrownBy(() -> closing.answerCloseRepeat(a2, closed))
			.isInstanceOf(IdempotencyKeyReusedException.class)
			.hasMessage("This Idempotency-Key was already used for another request");
	}

	@Test
	void refusesToOpenAnAccountWithAKeyThatClosedOne() {
		UUID a1 = UUID.fromString("9b2e6f14-1c7a-4d85-b3e0-5a8d1f6c2e97");
		Account closed = Account.open(a1, ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"))
			.close(Instant.parse("2026-12-20T14:30:00Z"));
		AccountRequest closing = new AccountRequest(ANNA, "K1", AccountRequest.Kind.CLOSE, Currency.EUR, a1,
				Instant.parse("2026-12-20T14:30:00Z"));

		assertThatThrownBy(() -> closing.answerRepeat(Currency.EUR, closed))
			.isInstanceOf(IdempotencyKeyReusedException.class)
			.hasMessage("This Idempotency-Key was already used for another request");
	}

}
