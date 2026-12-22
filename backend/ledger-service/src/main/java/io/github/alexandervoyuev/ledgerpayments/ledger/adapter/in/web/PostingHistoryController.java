package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.GetPostingHistoryUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountNotFoundException;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class PostingHistoryController {

	/** Lines on a page when the client asks for no size (posting-history.md Q6). */
	private static final String DEFAULT_PAGE_SIZE = "50";

	/** The largest page, which keeps one page cheap (posting-history.md Q6). */
	private static final int MAX_PAGE_SIZE = 100;

	private final GetPostingHistoryUseCase postingHistory;

	PostingHistoryController(GetPostingHistoryUseCase postingHistory) {
		this.postingHistory = postingHistory;
	}

	@GetMapping("/api/v1/accounts/{id}/postings")
	PostingHistoryResponse get(@AuthenticationPrincipal Jwt customer, @PathVariable UUID id,
			@RequestParam(defaultValue = DEFAULT_PAGE_SIZE) @Min(1) @Max(MAX_PAGE_SIZE) int limit,
			@RequestParam Optional<String> cursor) {
		return postingHistory
			.newestFirst(id, UUID.fromString(customer.getSubject()), cursor.map(HistoryCursorText::read), limit)
			.map(PostingHistoryResponse::from)
			.orElseThrow(() -> new AccountNotFoundException(id));
	}

}
