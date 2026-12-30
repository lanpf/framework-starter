package com.cloud.framework.starter.autoconfigure.naming;

import com.cloud.framework.core.naming.ResourceNameResolver;
import com.cloud.framework.kernel.validation.Require;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public abstract class AbstractKeyResolver {

    private final ResourceNameResolver resourceNameResolver;

    protected abstract String[] prefixes();

    public String resolve(String... segments) {
        Require.notNull(segments, "Key segments must not be null.");
        String[] prefix = prefixes();
        Require.state(prefix != null, "Key prefixes must not be null.");
        String[] names = new String[prefix.length + segments.length];
        System.arraycopy(prefix, 0, names, 0, prefix.length);
        System.arraycopy(segments, 0, names, prefix.length, segments.length);
        return resourceNameResolver.resolve(names);
    }
}
