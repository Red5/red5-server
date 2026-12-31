package org.red5.io;

import java.util.Set;

import org.junit.rules.ExternalResource;
import org.red5.io.object.Deserializer;

/**
 * Lets typed AMF objects create the classes with the given name prefixes during a test, as an application does for the types its clients
 * send, and restores the previous allow-list afterwards. Without prefixes only the black-list refuses classes.
 */
public class AllowClasses extends ExternalResource {

    private final Set<String> prefixes;

    private Set<String> previous;

    public AllowClasses(String... prefixes) {
        this.prefixes = Set.of(prefixes);
    }

    @Override
    protected void before() {
        previous = Deserializer.getAllowList();
        Deserializer.setAllowList(prefixes);
    }

    @Override
    protected void after() {
        Deserializer.setAllowList(previous);
    }

}
