package vn.vibefix.job.internal;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntSupplier;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.job.CrewPicks;
import vn.vibefix.job.JobSelection;
import vn.vibefix.job.JobSelection.SelectedQuote;
import vn.vibefix.job.internal.JobLifecycle.Actor;

/** {@link JobSelection} through {@link JobLifecycle}, the only code that changes a Job's state. */
@Component
class JobSelections implements JobSelection {

	private final JobLifecycle lifecycle;

	JobSelections(JobLifecycle lifecycle) {
		this.lifecycle = lifecycle;
	}

	@Override
	@Transactional
	public long select(UUID jobId, UUID customerId, UUID mentorId, UUID applicationId, SelectedQuote quote,
			CrewPicks.Contribution contribution, @Nullable Instant checkedLinkAt, long expectedVersion) {
		Map<String, Object> input = new HashMap<>();
		input.put("mentorId", mentorId);
		input.put("applicationId", applicationId);
		input.put("quote", quote);
		input.put(J3Select.CONTRIBUTION, contribution);
		if (checkedLinkAt != null) {
			input.put(J3Select.CHECKED_LINK_AT, checkedLinkAt);
		}
		return this.lifecycle.apply(Transition.J3, jobId, Actor.user(customerId), Trigger.USER, expectedVersion, input)
			.version();
	}

	@Override
	@Transactional
	public long selfMentor(UUID jobId, UUID customerId, @Nullable String noticeVersion, IntSupplier openApplications,
			long expectedVersion) {
		Map<String, Object> input = new HashMap<>();
		input.put(J12SwitchToSelfMentored.OPEN_APPLICATIONS, openApplications);
		if (noticeVersion != null) {
			input.put("noticeVersion", noticeVersion);
		}
		return this.lifecycle.apply(Transition.J12, jobId, Actor.user(customerId), Trigger.USER, expectedVersion, input)
			.version();
	}

	@Override
	@Transactional
	public void confirm(UUID jobId, UUID mentorId, String ndaVersion, Instant signedAt) {
		this.lifecycle.apply(Transition.J4, jobId, Actor.user(mentorId), Trigger.USER,
				Map.of("ndaVersion", ndaVersion, "signedAt", signedAt));
	}

}
