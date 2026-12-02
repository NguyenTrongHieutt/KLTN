package vn.vibefix.product.internal;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import vn.vibefix.product.ProductLinks;

/** {@link ProductLinks} for {@code job}: the link step's limit, the link itself, and what follows its commit. */
@Component
class ProductLinking implements ProductLinks {

	private static final Logger log = LoggerFactory.getLogger(ProductLinking.class);

	private final Products products;

	private final CheckWindow window;

	private final SourceStatuses statuses;

	ProductLinking(Products products, CheckWindow window, SourceStatuses statuses) {
		this.products = products;
		this.window = window;
		this.statuses = statuses;
	}

	@Override
	public void countAttempt(UUID customerId, String repositoryUrl) {
		RepositoryUrl address = RepositoryChecks.address(repositoryUrl);
		this.window.draft(customerId, address.owner() + "/" + address.name());
	}

	@Override
	public Linked link(UUID customerId, UUID productId, Link link) {
		return this.products.link(customerId, productId, link);
	}

	@Override
	public void linked(UUID productId) {
		try {
			this.statuses.followEndDate(productId);
		}
		catch (RuntimeException failed) {
			// The repository is linked; the daily job follows its end date anyway.
			log.warn("The workflow end date of Product {} was not followed at its link", productId, failed);
		}
	}

}
