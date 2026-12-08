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
	 * @param repositoryId the linked repository's permanent GitHub ID; none without a link
	 * @param repositoryLanguages the linked repository's languages as GitHub gave them at the link, for the Job Post
	 * (R85); none without a link, or when they could not be read
	 */
	record ProductInfo(UUID id, UUID customerId, String name, String description, List<String> tools,
			@Nullable String repositoryFullName, @Nullable Long repositoryId, List<String> repositoryLanguages) {

		/** Whether a GitHub repository is linked (AD-49). */
		public boolean linked() {
			return this.repositoryFullName != null;
		}

		public ProductInfo {
			tools = List.copyOf(tools);
			repositoryLanguages = List.copyOf(repositoryLanguages);
		}

	}

	Optional<ProductInfo> find(UUID productId);

	/**
	 * The live Products linked to the repository with this permanent GitHub ID, of any account (AD-49, R76): J6 counts
	 * their running Jobs.
	 */
	List<UUID> linkedTo(long repositoryId);

	/**
	 * AD-49, R76: the key of the transaction-level advisory lock on a permanent repository ID, taken as
	 * {@code pg_advisory_xact_lock(hashtextextended(key, 0))} by J6 and by every link of that repository, so a start and
	 * a link of one repository run one after the other.
	 */
	static String repositoryLockKey(long repositoryId) {
		return "product.repository:" + repositoryId;
	}

	/** Which of these Products an Administrator hid (FR-60). */
	Set<UUID> hidden(Collection<UUID> productIds);

}
