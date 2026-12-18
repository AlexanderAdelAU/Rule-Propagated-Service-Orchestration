package org.btsn.handlers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The size of each operation's shared queue. Every version installed at an operation brings the buffer its model sets
 * on the operation's T_in (the QueueLimit fact in its rule fragment). The versions share one queue whose capacity
 * is the sum of active, explicitly declared buffers. The host's default (maxQueue in loaderSettings.xml) is a
 * fallback only when no active version declares a buffer; it is not a minimum. An unconfigured version adds
 * nothing to an explicit shared capacity. Changing capacity does not evict already admitted tokens.
 *
 * A version's buffer is active while it holds a lease on the operation. Each of its tokens arriving there renews the
 * lease to that token's notAfter, if later; when the lease passes, every token of the version at the operation has
 * passed its lifetime, so its buffer stops counting. The next token of the version starts a new lease. Leases are
 * checked when capacity is worked out (lazily, like expiry), so no timer is needed. Installing a version records its
 * buffer and replaces any earlier one; it does not start a lease.
 */
final class QueueCapacity {

	private static final Pattern QUEUE_LIMIT = Pattern.compile("<Rel>\\s*QueueLimit\\s*</Rel>\\s*<Ind>\\s*([0-9]{1,9})\\s*</Ind>");
	/** Keeps 2 * capacity (the join-overflow bound) far from int overflow. */
	static final int MAX_CAPACITY = 1_000_000_000;

	/** service + operation -> version -> that version's buffer. */
	private static final Map<String, Map<String, Integer>> LIMITS = new ConcurrentHashMap<>();
	/** service + operation -> version -> the latest notAfter of its tokens that arrived there (its lease). */
	private static final Map<String, Map<String, Long>> LEASES = new ConcurrentHashMap<>();

	private QueueCapacity() {
	}

	private static String key(String service, String operation) {
		return service + "\u0000" + operation;
	}

	/** The QueueLimit in a version's rule fragment for one operation, or null when it sets none (or a positive one). */
	static Integer parse(String ruleFragment) {
		if (ruleFragment == null) return null;
		Matcher m = QUEUE_LIMIT.matcher(ruleFragment);
		if (!m.find()) return null;
		int limit = Integer.parseInt(m.group(1));
		return limit > 0 ? limit : null;
	}

	/** Records the buffer a version needs at an operation; null forgets the version's buffer. */
	static void install(String service, String operation, String version, Integer limit) {
		if (service == null || operation == null || version == null) return;
		Map<String, Integer> versions = LIMITS.computeIfAbsent(key(service, operation), k -> new ConcurrentHashMap<>());
		if (limit == null || limit <= 0) versions.remove(version);
		else versions.put(version, limit);
	}

	/** Reads a version's installed rule fragment for an operation (the host's own rule folder), if there is one. */
	static void installFromRuleFolder(String service, String operation, String version) {
		if (service == null || operation == null || version == null) return;
		File fragment = new File(new File("").getAbsoluteFile(), "RuleFolder." + version + File.separator + operation
				+ File.separator + service + RuleHandler.controlFileName);
		if (!fragment.isFile()) return;
		try {
			install(service, operation, version, parse(new String(Files.readAllBytes(fragment.toPath()), StandardCharsets.UTF_8)));
		} catch (Exception unreadable) {
			System.err.println("QueueCapacity: could not read " + fragment + ": " + unreadable.getMessage());
		}
	}

	/** A token of the version arrived at the operation: its lease runs at least until the token's notAfter. */
	static void renew(String service, String operation, String version, long notAfter) {
		if (service == null || operation == null || version == null) return;
		LEASES.computeIfAbsent(key(service, operation), k -> new ConcurrentHashMap<>()).merge(version, notAfter, Math::max);
	}

	/** The total buffer of the versions whose lease on the operation has not passed at {@code now}. */
	static long activeTotal(String service, String operation, long now) {
		if (service == null || operation == null) return 0;
		Map<String, Integer> versions = LIMITS.get(key(service, operation));
		Map<String, Long> leases = LEASES.get(key(service, operation));
		if (versions == null || leases == null) return 0;
		long total = 0;
		for (Map.Entry<String, Long> lease : leases.entrySet()) {
			if (lease.getValue() < now) {
				leases.remove(lease.getKey(), lease.getValue()); // passed: a later token starts a new lease
				continue;
			}
			Integer limit = versions.get(lease.getKey());
			if (limit != null) total += limit;
		}
		return total;
	}

	/** The operation's queue size: the active versions' declared total, or the host default when none is declared. */
	static int capacity(String service, String operation, int hostDefault) {
		return capacity(service, operation, hostDefault, System.currentTimeMillis());
	}

	static int capacity(String service, String operation, int hostDefault, long now) {
		long declared = activeTotal(service, operation, now);
		return (int) Math.min(MAX_CAPACITY, declared > 0 ? declared : hostDefault);
	}

	/** For checks only. */
	static void clear() {
		LIMITS.clear();
		LEASES.clear();
	}
}
