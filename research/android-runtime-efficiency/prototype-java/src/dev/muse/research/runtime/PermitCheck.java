package dev.muse.research.runtime;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Rules.permittedPackage() microbenchmark helper.
 * Baseline Rules.java:31 calls String.matches(regex) (compiles a Pattern) and splits the
 * allow list into a HashSet on every accessibility event (schedule() path).
 */
public final class PermitCheck {
    private static final String REGEX = ".*(bank|wallet|creditcard|authenticat|payjp|rakuten.pay|paypal|passkey|keychain|permissioncontroller|credential|incognito|securities|mufg|smbc|mizuhobank|moneyforward|japanpost.jp|com.google.android.gms|com.android.vending|wallet|password|authenticator|payment|paypay|broker|finance|bitwarden|1password|keepass|keyguard).*";
    private static final Pattern COMPILED = Pattern.compile(REGEX);
    private final Set<String> allowed;
    private final java.util.Map<String, Boolean> memo = new java.util.HashMap<>();

    public PermitCheck(String allow) {
        this.allowed = new HashSet<>(Arrays.asList(allow.split("[,\\s]+")));
    }

    public boolean baseline(String name, String allow, String deny) {
        if (name == null || name.isBlank()) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.matches(REGEX)) return false;
        Set<String> allowSet = new HashSet<>(Arrays.asList(allow.split("[,\\s]+")));
        Set<String> denySet = new HashSet<>(Arrays.asList(deny.split("[,\\s]+")));
        return (allowSet.contains(name) || "*".equals(allow)) && !denySet.contains(name);
    }

    public boolean cached(String name) {
        if (name == null || name.isBlank()) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        if (COMPILED.matcher(lower).matches()) return false;
        return allowed.contains(name) || allowed.contains("*");
    }

    /** Memoised decision per package (invalidated when the allow/deny settings change). */
    public boolean memoized(String name) {
        Boolean known = memo.get(name);
        if (known != null) return known;
        boolean value = cached(name);
        memo.put(name, value);
        return value;
    }

    public void invalidate() { memo.clear(); }
}
