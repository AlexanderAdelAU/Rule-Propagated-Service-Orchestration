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
 * on the operation's T_in (the QueueLimit fact in its rule fragment). The versions share one queue, which starts at
 * the host's default (maxQueue in loaderSettings.xml): the versions' buffers are taken from that default, and the
 * queue grows only when together they need more. Capacity is the larger of the default and the versions' total.
 *
 * A version's rules are installed before its tokens are fired, so its buffer is counted before its first token
 * arrives. Installing a version again replaces its buffer; nothing removes a version from a running host.
 */
final class QueueCapacity {

	private static final Pattern QUEUE_LIMIT = Pattern.compile("<Rel>\\s*QueueLimit\\s*</Rel>\\s*<Ind>\\s*([0-9]{1,9})\\s*</Ind>");
	/** Keeps 2 * capacity (the join-overflow bound) far from int overflow. */
	static final int MAX_CAPACITY = 1_000_000_000;

	/** service + operation -> version -> that version's buffer. */
	private static final Map<String, Map<String, Integer>> LIMITS = new ConcurrentHashMap<>();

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

	/** The total buffer the installed versions need at an operation. */
	static long installedTotal(String service, String operation) {
		if (service == null || operation == null) return 0;
		Map<String, Integer> versions = LIMITS.get(key(service, operation));
		if (versions == null) return 0;
		long total = 0;
		for (int limit : versions.values()) total += limit;
		return total;
	}

	/** The operation's queue size: the larger of the host's default and the installed versions' total. */
	static int capacity(String service, String operation, int hostDefault) {
		return (int) Math.min(MAX_CAPACITY, Math.max(hostDefault, installedTotal(service, operation)));
	}

	/** For checks only. */
	static void clear() {
		LIMITS.clear();
	}
}
