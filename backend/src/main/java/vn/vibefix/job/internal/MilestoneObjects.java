package vn.vibefix.job.internal;

import java.sql.Array;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import vn.vibefix.job.HandoverObject;

/**
 * AD-50: what a Milestone delivers, as its Agreement names it. Always kept in the enum's order, so a draft and a
 * version compare equal when they name the same objects.
 */
final class MilestoneObjects {

	private MilestoneObjects() {
	}

	/** The objects in the enum's order, none repeated. */
	static List<HandoverObject> sorted(@Nullable Collection<HandoverObject> objects) {
		if (objects == null || objects.isEmpty()) {
			return List.of();
		}
		return List.copyOf(EnumSet.copyOf(objects));
	}

	/**
	 * What a Milestone of an Agreement version stored before Story 26.2 delivered: code, or an Assessment's report link.
	 */
	static List<HandoverObject> before26(boolean assessment) {
		return List.of(assessment ? HandoverObject.LINK : HandoverObject.CODE);
	}

	/** A {@code TEXT[]} parameter. */
	static String array(Collection<HandoverObject> objects) {
		return "{" + String.join(",", sorted(objects).stream().map(Enum::name).toList()) + "}";
	}

	static List<HandoverObject> read(Array array) throws SQLException {
		return sorted(Arrays.stream((String[]) array.getArray()).map(HandoverObject::valueOf).toList());
	}

	/**
	 * The objects a save asks for, with nothing asked: a Milestone that exists keeps its own; a new one takes the
	 * posting's hint (R90), without code where code cannot be named, or else code when the Job would deliver it
	 * without being asked and a link when not.
	 * @param codeAllowed whether the Milestone may name code at all: not in a Job that started with no repositories (R88)
	 * @param codeByDefault what a Milestone with no hint delivers: code where a repository is linked or the Job already
	 * has repositories; otherwise a link, so that no Job gets repositories without anyone naming code (Story 26.7)
	 */
	static List<HandoverObject> defaulted(@Nullable Set<HandoverObject> asked, List<HandoverObject> hint, boolean codeAllowed,
			boolean codeByDefault) {
		if (asked != null) {
			return sorted(asked);
		}
		List<HandoverObject> hinted = hint.stream().filter(object -> codeAllowed || object != HandoverObject.CODE).toList();
		if (!hinted.isEmpty()) {
			return sorted(hinted);
		}
		return List.of(codeAllowed && codeByDefault ? HandoverObject.CODE : HandoverObject.LINK);
	}

}
