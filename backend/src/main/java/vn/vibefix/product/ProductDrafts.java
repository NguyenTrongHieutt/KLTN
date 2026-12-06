package vn.vibefix.product;

import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

/**
 * The Product of a Job (AD-49): a Job Draft creates its one Product, with no GitHub repository, and saves the
 * Product's own answers with the Draft. {@code job} calls both inside the transaction that writes the Job, so that
 * neither exists without the other.
 */
public interface ProductDrafts {

	/**
	 * What the posting form's first step, "Sản phẩm của bạn", holds (FR-7).
	 * @param demoUrl the running demo's {@code https} address, when the Customer gave one
	 */
	record Details(String name, String description, Set<AiTool> tools, @Nullable String demoUrl) {

		public Details {
			tools = Set.copyOf(tools);
		}

	}

	/**
	 * Creates the Customer's Product for a new Job Draft, with no linked repository. Joins the caller's transaction.
	 * @return the new Product's ID
	 * @throws vn.vibefix.shared.RateLimitedException {@code PRODUCT_LIMIT} once the Customer has created the day's
	 * Products (AD-34): the brake on posting (R80)
	 */
	UUID create(UUID customerId, Details details);

	/**
	 * Creates the Product of a follow-up Draft (FR-11, AD-49): a follow-up is a new Job with a new Product, which
	 * takes the first-step answers of the Product it follows and no repository. It is not counted against the day's
	 * limit: the Mentor proposed it and the Customer only accepted. Joins the caller's transaction.
	 * @return the new Product's ID
	 * @throws vn.vibefix.shared.ApiException {@code NOT_FOUND} for a source Product that is not the Customer's
	 */
	UUID createFrom(UUID customerId, UUID sourceProductId);

	/**
	 * Saves the first step's answers on the Customer's live Product. Joins the caller's transaction; the caller holds
	 * the Draft's lock and decides that the Job may still be edited.
	 * @throws vn.vibefix.shared.ApiException {@code NOT_FOUND} for a Product that is not the Customer's
	 */
	void update(UUID customerId, UUID productId, Details details);

}
