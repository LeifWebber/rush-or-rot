package dev.rushorrot.core.config;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Properties;
import java.util.TreeMap;

/**
 * The guard of docs/plan/赛季与版本升级.md, section 6.3: a season changes when the rules version (the newest section of
 * the public rules sheet) changes, so the default rules' values must not change under the same version. Every rules
 * version is registered in {@code core/rules-fingerprints.properties} with the fingerprint of {@link RulesConfig#defaults()}
 * it shipped; the build runs {@link #main} ({@code :core:checkRulesFingerprint}, which the mod's resources depend on) and
 * fails when they differ. This only sees values; a change of game logic still needs its new section by review.
 */
public final class RulesFingerprint {
    /** The public rules sheet, relative to the repository. */
    public static final String SHEET = "docs/规则公示/规则与数值说明.md";
    /** The registry of every rules version's fingerprint, relative to the repository. */
    public static final String REGISTRY = "core/rules-fingerprints.properties";

    private RulesFingerprint() {}

    /** SHA-256 over every field, written out in one canonical form: combat values by key, each as its exact bits. */
    public static String of(RulesConfig rules) {
        var text = new StringBuilder();
        text.append("minecraftVersion=").append(rules.minecraftVersion()).append('\n');
        text.append("difficulty=").append(rules.difficulty().name()).append('\n');
        text.append("generationRule=").append(rules.generationRule().length()).append(':').append(rules.generationRule()).append('\n');
        new TreeMap<>(rules.combatValues()).forEach((key, value) ->
                text.append("combat.").append(key).append('=').append(Long.toHexString(Double.doubleToLongBits(value))).append('\n'));
        text.append("startCountdownMillis=").append(rules.startCountdownMillis()).append('\n');
        text.append("successCelebrationMillis=").append(rules.successCelebrationMillis()).append('\n');
        text.append("failureDisplayMillis=").append(rules.failureDisplayMillis()).append('\n');
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    /**
     * Why the build must stop, in Chinese and with what to do, or empty when {@link RulesConfig#defaults()} matches the
     * fingerprint registered for the sheet's current rules version.
     */
    public static Optional<String> check(Path repository) throws IOException {
        String version = rulesVersion(repository.resolve(SHEET));
        var registered = new Properties();
        try (Reader reader = Files.newBufferedReader(repository.resolve(REGISTRY), StandardCharsets.UTF_8)) { registered.load(reader); }
        String fingerprint = of(RulesConfig.defaults());
        String expected = registered.getProperty(version);
        if (fingerprint.equals(expected)) return Optional.empty();
        String what = expected == null
                ? "规则版本 " + version + " 还没有在 " + REGISTRY + " 登记规则指纹。"
                : "RulesConfig.defaults() 的数值和规则版本 " + version + " 登记的指纹不一致：规则数值变了，规则版本却没有变。";
        return Optional.of(what + "\n怎么做：\n"
                + "1. 如果确实要改规则数值：在 " + SHEET + " 最上面加一个新的“## <新版本>”小节写明改动（新规则版本会自动开启新赛季），"
                + "然后在 " + REGISTRY + " 加一行 <新版本>=" + fingerprint + "；旧版本的登记行保留不动。\n"
                + "2. 如果不是有意改规则：把 RulesConfig 的默认值改回去。\n"
                + "（当前指纹 " + fingerprint + (expected == null ? "" : "，登记的指纹 " + expected) + "）");
    }

    /** The title of the sheet's first "## " section, as the platform build reads it. */
    static String rulesVersion(Path sheet) throws IOException {
        for (String line : Files.readAllLines(sheet, StandardCharsets.UTF_8)) {
            if (line.startsWith("## ")) return line.substring(3).trim();
        }
        throw new IOException(SHEET + " 没有“## ”版本小节：规则版本取自它的第一个“## ”标题");
    }

    /** The build's check: {@code args[0]} is the repository. Exits 1 with the reason on standard error when it fails. */
    public static void main(String[] args) throws IOException {
        var failure = check(Path.of(args[0]));
        if (failure.isPresent()) {
            System.err.println(failure.get());
            System.exit(1);
        }
    }
}
