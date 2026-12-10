package vn.vibefix.job.internal;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import vn.vibefix.job.JobDrafts;
import vn.vibefix.product.ProductDrafts;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;

/**
 * {@link JobDrafts} through {@link Jobs#createFollowUp}, with every rule CUS-6's save has: the Draft gets a Product
 * of its own, copied from the assessed Job's Product (AD-49), and records the assessed Job (R75).
 */
@Component
class JobDraftsFromFollowUps implements JobDrafts {

	private final Jobs jobs;

	private final ProductDrafts products;

	JobDraftsFromFollowUps(Jobs jobs, ProductDrafts products) {
		this.jobs = jobs;
		this.products = products;
	}

	@Override
	public Allowance allowance(UUID customerId) {
		ProductDrafts.Allowance day = this.products.allowance(customerId);
		return new Allowance(day.left(), day.perDay(), day.renewsAt());
	}

	@Override
	public UUID createDraft(UUID customerId, UUID assessedJobId, String title, @Nullable String problem,
			@Nullable String expected, List<String> jobTypes, List<UUID> skillIds, boolean counted) {
		Set<JobType> types = new LinkedHashSet<>();
		for (String type : jobTypes) {
			try {
				types.add(JobType.valueOf(type));
			}
			catch (IllegalArgumentException unknown) {
				throw new ApiException(ErrorCode.VALIDATION);
			}
		}
		return this.jobs.createFollowUp(customerId, assessedJobId,
				// A follow-up is drafted as a normal Job; its Customer may choose the mode on the Draft (FR-85).
				new Jobs.Draft(title, problem, expected, null, null, types, List.copyOf(skillIds), null, null, false,
						Set.of()), counted);
	}

	@Override
	public void hold(UUID jobId) {
		this.jobs.hold(jobId);
	}

}
