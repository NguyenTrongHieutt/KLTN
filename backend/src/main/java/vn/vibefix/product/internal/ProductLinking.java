package vn.vibefix.product.internal;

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

	private final TransactionTemplate transactions;

	ProductLinking(Products products, RepositoryChecks checks, CheckWindow window, SourceStatuses statuses,
			PlatformTransactionManager transactionManager) {
		this.products = products;
		this.checks = checks;
		this.window = window;
		this.statuses = statuses;
		this.transactions = new TransactionTemplate(transactionManager);
	}

	@Override
	public Linked link(UUID customerId, UUID productId, Link link, Runnable lockJob) {
		if (TransactionSynchronizationManager.isActualTransactionActive()) {
			throw new IllegalStateException("The link step reads GitHub and must not run inside a transaction (AD-6)");
		}
		this.products.requireLinkable(customerId, productId, link);
		RepositoryUrl address = RepositoryChecks.address(link.repositoryUrl());
		this.window.draft(customerId, address.owner() + "/" + address.name());
		Passed passed = this.checks.check(customerId, link.repositoryUrl(), true);
		Linked linked = this.transactions.execute(status -> {
			lockJob.run();
			return this.products.recordLink(customerId, productId, passed);
		});
		try {
			this.statuses.followEndDate(productId);
		}
		catch (RuntimeException failed) {
			// The repository is linked; the daily job follows its end date anyway.
			log.warn("The workflow end date of Product {} was not followed at its link", productId, failed);
		}
		return linked;
	}

}
