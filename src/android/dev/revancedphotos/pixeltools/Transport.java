package dev.revancedphotos.pixeltools;

import java.net.MalformedURLException;
import java.net.URL;

/**
 * Where the connections to the outside go. Only tests change it: they send every connection to a local
 * server, while the code under test still checks and names files by the real address. No Android classes.
 */
final class Transport {
    private Transport() {}

    interface Rewrite {
        URL apply(URL url) throws MalformedURLException;
    }

    static volatile Rewrite rewrite;

    /** The address a connection for `url` is opened to. */
    static URL target(URL url) throws MalformedURLException {
        Rewrite hook = rewrite;
        return hook == null ? url : hook.apply(url);
    }
}
