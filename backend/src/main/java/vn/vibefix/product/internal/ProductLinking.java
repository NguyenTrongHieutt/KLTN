package vn.vibefix.product.internal;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import vn.vibefix.product.ProductLinks;
import vn.vibefix.product.internal.RepositoryChecks.Passed;

/** {@link ProductLinks} for {@code job}: the checks outside any transaction, then the link in a short one. */
@Component
class ProductLinking implements ProductLinks {

	private static final Logger log = LoggerFactory.getLogger(ProductLinking.class);

	private final Products products;

	private final RepositoryChecks checks;

	private final CheckWindow window;

	private final SourceStatuses statuses;

	private final SkillSuggestions suggestions;

	private final SourceChecks sources;

	private final TransactionTemplate transactions;

	ProductLinking(Products products, RepositoryChecks checks, CheckWindow window, SourceStatuses statuses,
			SkillSuggestions suggestions, SourceChecks sources, PlatformTransactionManager transactionManager) {
		this.products = products;
		this.checks = checks;
		this.window = window;
		this.statuses = statuses;
		this.suggestions = suggestions;
		this.sources = sources;
		this.transactions = new TransactionTemplate(transactionManager);
	}

	@Override
	public Linked link(UUID customerId, UUID productId, Link link, Window jobWindow) {
		if (TransactionSynchronizationManager.isActualTransactionActive()) {
			throw new IllegalStateException("The link step reads GitHub and must not run inside a transaction (AD-6)");
		}
		this.products.requireLinkable(customerId, productId, link);
		RepositoryUrl address = RepositoryChecks.address(link.repositoryUrl());
		this.window.draft(customerId, address.owner() + "/" + address.name());
		// Counted first, so what the Job asks of GitHub here is under the same limit as the checks that follow.
		jobWindow.precheck().run();
		Passed passed = this.checks.check(customerId, link.repositoryUrl(), true);
		Optional<Set<Long>> contributors = jobWindow.contributors() ? this.sources.contributorsOf(passed.bound())
				: Optional.empty();
		Linked linked = this.transactions.execute(status -> {
			jobWindow.lock().accept(contributors);
			Linked recorded = this.products.recordLink(customerId, productId, passed);
			if (recorded.changed()) {
				jobWindow.changed().run();
			}
			return recorded;
		});
		try {
			// R85: the Job Post shows the repository's languages, read once at the link.
			this.products.find(productId)
				.ifPresent(product -> this.products.recordLanguages(productId, passed.repository().id(),
						this.suggestions.languages(product)));
		}
		catch (RuntimeException failed) {
			log.warn("The languages of the repository linked to Product {} were not read", productId, failed);
		}
		try {
			this.statuses.followEndDate(productId);
		}
		catch (RuntimeException failed) {
			// The repository is linked; the daily job follows its end date anyway.
			log.warn("The workflow end date of Product {} was not followed at its link", productId, failed);
		}
		return linked;
	}

	@Override
	public boolean unlink(UUID customerId, UUID productId) {
		return this.products.unlink(customerId, productId);
	}

}
