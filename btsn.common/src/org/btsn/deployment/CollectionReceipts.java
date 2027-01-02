package org.btsn.deployment;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.btsn.constants.VersionConstants;

/**
 * Proof that Monitor has stored what a host's collector sent.
 *
 * A run's collection asks every host's collector for its records, once for each rule version collected
 * (query.version: v001, or v001,v002 ...). Each reply names its place and version, and Monitor writes a receipt
 * (P3_Place.v001) once it has stored that reply; a collector that reported an error leaves P3_Place.failed instead,
 * and a reply Monitor's host dropped (its token expired, say) leaves 999030000.dropped, named by the token.
 * A collection that ends without every host's records leaves one more file, naming those hosts for the analysis.
 * The launcher clears the receipts before it sends the requests, and the collection is finished when there is a
 * receipt for every host and version: a slow collector cannot be mistaken for a finished one.
 */
public final class CollectionReceipts {
    /** The folder, in Monitor's working directory, that holds the receipts. */
    public static final String FOLDER = "CollectionReceipts";
    private static final String FAILED = "failed";
    private static final String DROPPED = "dropped";
    private static final String NOT_COLLECTED = "not-collected.txt";

    private CollectionReceipts() { }

    /** Removes every receipt (before a collection's requests are sent). */
    public static void clear(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) return;
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : (Iterable<Path>) files::iterator) Files.deleteIfExists(file);
        }
    }

    /** Monitor has stored place's reply for version; detail says what (record counts). */
    public static void stored(Path folder, String place, String version, String detail) throws IOException {
        write(folder, place + "." + version, detail);
    }

    /** place's collector reported an error instead of its records. */
    public static void failed(Path folder, String place, String reason) throws IOException {
        write(folder, place + "." + FAILED, reason);
    }

    /** Monitor's host dropped a reply before Monitor could store it: its token, and why. */
    public static void dropped(Path folder, int token, String reason) throws IOException {
        write(folder, token + "." + DROPPED, reason);
    }

    /**
     * The hosts (P1, P3, ...) whose replies Monitor has not yet stored, each with the versions still missing,
     * e.g. "P3 (v002)". A host whose collector reported an error, or whose reply was dropped, counts as answered:
     * see failures.
     */
    public static List<String> missing(Path folder, List<String> hosts, List<String> versions) throws IOException {
        List<String> missing = new ArrayList<>();
        for (String host : hosts) {
            String place = place(host);
            if (failure(folder, host) != null) continue;
            List<String> versionsMissing = new ArrayList<>();
            for (String version : versions)
                if (!Files.exists(folder.resolve(place + "." + version))) versionsMissing.add(version);
            if (!versionsMissing.isEmpty()) missing.add(host + " (" + String.join(", ", versionsMissing) + ")");
        }
        return missing;
    }

    /** The hosts whose collector reported an error or whose reply was dropped, each with its reason. */
    public static List<String> failures(Path folder, List<String> hosts) throws IOException {
        List<String> failures = new ArrayList<>();
        for (String host : hosts) {
            String reason = failure(folder, host);
            if (reason != null) failures.add(host + ": " + reason);
        }
        return failures;
    }

    /** Why a host's records will not come, or null: its collector reported an error, or its reply was dropped. */
    static String failure(Path folder, String host) throws IOException {
        Path failed = folder.resolve(place(host) + "." + FAILED);
        if (Files.exists(failed)) return Files.readString(failed, StandardCharsets.UTF_8).trim();
        if (!HostAdministration.isHost(host) || !Files.isDirectory(folder)) return null;
        // A host's replies carry its administrative token, numbered on from it when several versions are collected.
        int first = HostAdministration.sequence(host);
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : (Iterable<Path>) files.sorted()::iterator) {
                String name = file.getFileName().toString();
                if (!name.matches("\\d+\\." + DROPPED)) continue;
                int token = Integer.parseInt(name.substring(0, name.indexOf('.')));
                if (token >= first && token < first + VersionConstants.TOKEN_INCREMENT)
                    return "its reply reached Monitor but was not stored - " + Files.readString(file, StandardCharsets.UTF_8).trim();
            }
        }
        return null;
    }

    /** The collection ended without these hosts' records, one "P4: why" each: the analysis says so. */
    public static void notCollected(Path folder, List<String> hosts) throws IOException {
        write(folder, NOT_COLLECTED, String.join("\n", hosts));
    }

    /** The hosts the last collection ended without, one "P4: why" each; empty when it was complete. */
    public static List<String> notCollected(Path folder) throws IOException {
        Path file = folder.resolve(NOT_COLLECTED);
        if (!Files.exists(file)) return List.of();
        return Files.readAllLines(file, StandardCharsets.UTF_8).stream().filter(line -> !line.isBlank())
            .collect(java.util.stream.Collectors.toList());
    }

    /** P3 -> P3_Place (the place a host's collector reports). */
    static String place(String host) {
        return host.endsWith("_Place") ? host : host + "_Place";
    }

    private static void write(Path folder, String name, String text) throws IOException {
        Files.createDirectories(folder);
        Path temporary = folder.resolve(name + ".writing");
        Files.writeString(temporary, text == null ? "" : text, StandardCharsets.UTF_8);
        Files.move(temporary, folder.resolve(name), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                   java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }
}
