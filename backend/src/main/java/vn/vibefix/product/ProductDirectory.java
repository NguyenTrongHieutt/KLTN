package vn.vibefix.product;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

/** Products as other modules read them (AD-3): who owns one, its name, description, AI tools, and repository. */
public interface ProductDirectory {

	/**
	 * A live Product.
	 * @param description what the Product does, in the Customer's words (FR-7), shown on Job Posts (FR-12)
	 * @param tools the AI tools the Customer named on the posting form, as {@code LOVABLE}, {@code V0}, …
	 * @param repositoryFullName the linked repository, {@code owner/name}; none while no repository is linked (AD-49)
	 */
	record ProductInfo(UUID id, UUID customerId, String name, String description, List<String> tools,
			@Nullable String repositoryFullName) {

		/** Whether a GitHub repository is linked (AD-49). */
		public boolean linked() {
			return this.repositoryFullName != null;
		}

		public ProductInfo {
			tools = List.copyOf(tools);
		}

	}

	Optional<ProductInfo> find(UUID productId);

	/** Which of these Products an Administrator hid (FR-60). */
	Set<UUID> hidden(Collection<UUID> productIds);

}
