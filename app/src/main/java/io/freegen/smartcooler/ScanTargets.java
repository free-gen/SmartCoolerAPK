package io.freegen.smartcooler;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/** Removes already catalogued addresses from an explicitly requested subnet scan. */
public final class ScanTargets {
    private ScanTargets() { }

    public static Set<String> removeKnown(Collection<String> candidates, Collection<String> knownIps) {
        Set<String> pending = new LinkedHashSet<>(candidates);
        pending.removeAll(knownIps);
        return pending;
    }
}
