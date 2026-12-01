package vn.vibefix.job.internal;

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import vn.vibefix.job.internal.Transition.Machine;

/**
 * AD-4: the transition table is PRD section 4.0, written out here from the PRD as "from -> to", and
 * {@link JobLifecycle} is the only code that writes a state.
 */
class TransitionTableTest {

	private static final Map<String, String> SECTION_4_0 = Map.ofEntries(entry("J1", "DRAFT -> OPEN"),
			entry("J2", "OPEN -> DRAFT"), entry("J3", "OPEN -> SELECTING"), entry("J4", "SELECTING -> AGREEMENT"),
			entry("J5", "SELECTING -> OPEN"), entry("J6", "AGREEMENT -> STARTING"), entry("J7", "STARTING -> ACTIVE"),
			entry("J8", "ACTIVE -> CLOSING"), entry("J9", "CLOSING -> CLOSED|CANCELLED"),
			entry("J10", "AGREEMENT|STARTING|ACTIVE -> CANCELLED"), entry("J11", "DRAFT -> AGREEMENT"),
			entry("J12", "OPEN -> AGREEMENT"), entry("M1", "PLANNED -> FUNDED"),
			entry("M2", "FUNDED|REVISION_REQUESTED -> SUBMITTED"), entry("M3", "SUBMITTED -> FUNDED|REVISION_REQUESTED"),
			entry("M4", "SUBMITTED -> REVISION_REQUESTED"), entry("M5", "SUBMITTED -> ACCEPTED"),
			entry("M6", "PLANNED -> CANCELLED"), entry("M7", "FUNDED|REVISION_REQUESTED|SUBMITTED -> CANCELLED"),
			entry("M8", "FUNDED|REVISION_REQUESTED|SUBMITTED -> SETTLED"));

	/** Who triggers each entry, as section 4.0 names the actors. */
	private static final Map<String, Set<Trigger>> TRIGGERS = Map.ofEntries(entry("J1", Set.of(Trigger.USER)),
			entry("J2", Set.of(Trigger.USER, Trigger.AUTO)), entry("J3", Set.of(Trigger.USER)),
			entry("J4", Set.of(Trigger.USER)), entry("J5", Set.of(Trigger.USER)), entry("J6", Set.of(Trigger.SYSTEM)),
			entry("J7", Set.of(Trigger.SYSTEM)), entry("J8", Set.of(Trigger.USER, Trigger.AUTO, Trigger.DECISION)),
			entry("J9", Set.of(Trigger.SYSTEM)), entry("J10", Set.of(Trigger.USER, Trigger.DECISION)),
			entry("J11", Set.of(Trigger.USER)), entry("J12", Set.of(Trigger.USER)),
			entry("M1", Set.of(Trigger.SYSTEM)), entry("M2", Set.of(Trigger.USER)),
			entry("M3", Set.of(Trigger.SYSTEM, Trigger.USER)),
			entry("M4", Set.of(Trigger.USER)), entry("M5", Set.of(Trigger.USER, Trigger.AUTO)),
			entry("M6", Set.of(Trigger.USER, Trigger.SYSTEM, Trigger.DECISION)), entry("M7", Set.of(Trigger.USER)),
			entry("M8", Set.of(Trigger.DECISION)));

	/** The modules of ARCHITECTURE-SPINE.md, L0 to L11, but the shell {@code team}, which no effect names (AD-37). */
	private static final Set<String> MODULES = Set.of("shared", "audit", "files", "settings", "catalog", "github",
			"operations", "timers", "notification", "identity", "scanning", "product", "job", "matching", "repo",
			"payment", "chat", "delivery", "reputation", "dispute", "admin");

	@Test
	void theTableIsSection40AndNothingElse() {
		Map<String, String> table = new TreeMap<>();
		for (Transition transition : Transition.values()) {
			table.put(transition.name(),
					String.join("|", transition.from()) + " -> " + String.join("|", transition.to()));
		}

		assertThat(table).isEqualTo(new TreeMap<>(SECTION_4_0));
		assertThat(Arrays.stream(Transition.values()).collect(Collectors.toMap(Enum::name, Transition::triggers)))
			.isEqualTo(TRIGGERS);
		assertThat(Arrays.stream(Transition.values()).filter(transition -> transition.name().startsWith("J")))
			.allMatch(transition -> transition.machine() == Machine.JOB);
		assertThat(Arrays.stream(Transition.values()).filter(transition -> transition.name().startsWith("M")))
			.allMatch(transition -> transition.machine() == Machine.MILESTONE);
	}

	@Test
	void everyStateIsUsedAndTheFinalOnesAreNeverLeft() {
		assertThat(states(Machine.JOB)).isEqualTo(names(JobState.values()));
		assertThat(states(Machine.MILESTONE)).isEqualTo(names(MilestoneState.values()));
		assertThat(left(Machine.JOB)).doesNotContain("CLOSED", "CANCELLED");
		assertThat(left(Machine.MILESTONE)).doesNotContain("ACCEPTED", "CANCELLED", "SETTLED");
	}

	@Test
	void theFreezeRefusesM1ToM7AndEveryTransitionHasACommand() {
		assertThat(EnumSet.allOf(Transition.class).stream().filter(Transition::frozenBlocks))
			.containsExactly(Transition.M1, Transition.M2, Transition.M3, Transition.M4, Transition.M5, Transition.M6,
					Transition.M7);
		// Story 8.4 gave M3 its step, and Story 25.2b gave J12, the switch of an Open Job to self-mentored, its own.
		assertThat(EnumSet.allOf(Transition.class).stream().filter(Transition::reachable))
			.containsExactlyElementsOf(EnumSet.allOf(Transition.class));
	}

	@Test
	void guardsAreTaggedWithTheirFrAndEffectsNameTheirModule() {
		Map<String, List<String>> untagged = new LinkedHashMap<>();
		for (Transition transition : Transition.values()) {
			transition.guards()
				.stream()
				.filter(guard -> !guard.fr().matches("FR-[0-9]+") || guard.text().isBlank())
				.forEach(guard -> untagged.computeIfAbsent(transition.name(), key -> new java.util.ArrayList<>())
					.add(guard.text()));
			transition.effects()
				.stream()
				.filter(effect -> !MODULES.contains(effect.module()) || effect.text().isBlank())
				.forEach(effect -> untagged.computeIfAbsent(transition.name(), key -> new java.util.ArrayList<>())
					.add(effect.module()));
			assertThat(transition.trigger()).as("the trigger of %s", transition).isNotBlank();
		}
		assertThat(untagged).isEmpty();
		// vibefix scans no code (Story 23.1): J1 has no Intake Finding guard, and M2 no "scans clean".
		assertThat(Transition.J1.guards()).extracting(Transition.Guard::fr).containsExactly("FR-9");
		assertThat(Transition.M2.guards()).extracting(Transition.Guard::fr).containsExactly("FR-32");
		assertThat(Transition.J3.guards()).extracting(Transition.Guard::fr).contains("FR-13");
		assertThat(Transition.J4.guards()).extracting(Transition.Guard::fr).contains("FR-15");
		assertThat(Transition.J6.guards()).extracting(Transition.Guard::fr).contains("FR-75");
		// R49, AD-4: M7's third trigger, the Customer of a Self-mentored Job alone. Its guard is the command's
		// (Cancellations.noMember), because it binds that trigger only: a confirmed cancellation needs no such check.
		assertThat(Transition.M7.trigger()).contains("Self-mentored Job").contains("the Customer alone")
			.contains("a member who left has no part of it").contains("R49").contains("R72");
		assertThat(Transition.J1.auditAction()).isEqualTo("job.transition_j1");
	}

	/**
	 * Story 23.2 (D9, R25, R26): no push applies M3, only the acceptance merge's 409, and M3 and M4 close the pull
	 * request. Story 25.5 (FR-86, AD-4): M3 gains its second trigger, the Customer's return of a handover in a
	 * Self-mentored Job, with its guard, and a return alerts no Administrator.
	 */
	@Test
	void m3IsTheAcceptanceMergesRefusalOrAReturnAndM3AndM4CloseThePullRequest() {
		assertThat(Transition.M3.trigger())
			.startsWith("The acceptance merge answers 409: the handover branch no longer holds the Handover Commit (FR-33)")
			.contains("the Customer of a Self-mentored Job returns the handover (FR-86)")
			.doesNotContainIgnoringCase("push");
		assertThat(Transition.M3.triggers()).containsExactlyInAnyOrder(Trigger.SYSTEM, Trigger.USER);
		assertThat(Transition.M3.guards()).extracting(Transition.Guard::fr).containsExactly("FR-86");
		assertThat(Transition.M2.trigger()).contains("in a Self-mentored Job by an active Crew member");
		String close = "The handover's pull request is closed with a reason comment and \"(lần {n})\" in its title";
		assertThat(Transition.M3.effects()).extracting(Transition.Effect::module, Transition.Effect::text)
			.contains(org.assertj.core.groups.Tuple.tuple("delivery", "The Handover is void"),
					org.assertj.core.groups.Tuple.tuple("delivery",
							"After a 409, every Administrator is alerted (repo.acceptance_head_moved); a return alerts nobody"),
					org.assertj.core.groups.Tuple.tuple("job", "A return is counted on the Milestone and uses no Revision Round"),
					org.assertj.core.groups.Tuple.tuple("delivery", close));
		assertThat(Transition.M4.effects()).extracting(Transition.Effect::module, Transition.Effect::text)
			.contains(org.assertj.core.groups.Tuple.tuple("delivery", close));
	}

	/** No code but {@link JobLifecycle} sets the state column of a Job (or, later, of a Milestone). */
	@Test
	void onlyTheLifecycleWritesAState() throws IOException {
		Pattern update = Pattern.compile("(?is)UPDATE\\s+job\\.(job|milestone)\\b(.*?)(WHERE|\"\"\"|;)");
		Pattern state = Pattern.compile("(?i)[\\s,]state\\s*=");
		List<String> writers;
		try (Stream<Path> files = Files.walk(Path.of("src", "main", "java"))) {
			writers = files.filter(file -> file.toString().endsWith(".java")).filter(file -> {
				Matcher matcher = update.matcher(read(file));
				while (matcher.find()) {
					if (state.matcher(matcher.group(2)).find()) {
						return true;
					}
				}
				return false;
			}).map(file -> file.getFileName().toString()).toList();
		}

		assertThat(writers).containsExactly("JobLifecycle.java");
	}

	private static Set<String> states(Machine machine) {
		return Arrays.stream(Transition.values())
			.filter(transition -> transition.machine() == machine)
			.flatMap(transition -> Stream.concat(transition.from().stream(), transition.to().stream()))
			.collect(Collectors.toSet());
	}

	private static Set<String> left(Machine machine) {
		return Arrays.stream(Transition.values())
			.filter(transition -> transition.machine() == machine)
			.flatMap(transition -> transition.from().stream())
			.collect(Collectors.toSet());
	}

	private static Set<String> names(Enum<?>[] values) {
		return Arrays.stream(values).map(Enum::name).collect(Collectors.toSet());
	}

	private static String read(Path file) {
		try {
			return Files.readString(file, StandardCharsets.UTF_8);
		}
		catch (IOException ex) {
			throw new java.io.UncheckedIOException(ex);
		}
	}

}
