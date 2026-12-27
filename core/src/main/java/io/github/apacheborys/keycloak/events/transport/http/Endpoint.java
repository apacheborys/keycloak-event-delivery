package io.github.apacheborys.keycloak.events.transport.http;

import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;

/**
 * A webhook URL that passed the operator policy.
 *
 * @param https whether the URL is {@code https}
 * @param host the host name or address literal, without brackets
 * @param port the port, the scheme's default when the URL has none
 * @param target the path and query sent in the request line
 */
record Endpoint(boolean https, String host, int port, String target) {

    static final String URL = "http.url";

    /** Resolves a host name to its addresses. */
    @FunctionalInterface
    interface Resolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    /**
     * Parses and checks a URL: the scheme, no user info, the allowed hosts, and every address the
     * host resolves to.
     */
    static Endpoint parse(String url, HttpPolicy policy, Resolver resolver)
            throws InvalidSettingsException {
        Endpoint endpoint = parseUrl(url, policy);
        List<InetAddress> addresses;
        try {
            addresses = Arrays.asList(resolver.resolve(endpoint.host()));
        } catch (UnknownHostException e) {
            throw new InvalidSettingsException(URL, "host does not resolve");
        }
        if (!policy.allowPrivateAddresses() && !addresses.stream().allMatch(Addresses::isPublic)) {
            throw new InvalidSettingsException(
                    URL, "resolves to a private or reserved address; the server refuses those");
        }
        return endpoint;
    }

    /**
     * Parses and checks a URL without resolving its host: the send resolves it once, in {@link
     * #address}.
     */
    static Endpoint parseUrl(String url, HttpPolicy policy) throws InvalidSettingsException {
        URI uri;
        try {
            uri = new URI(url.trim());
        } catch (URISyntaxException e) {
            throw new InvalidSettingsException(URL, "not a valid URL");
        }
        String scheme = uri.getScheme() == null ? "" : Ascii.lower(uri.getScheme());
        if (!scheme.equals("https") && !scheme.equals("http")) {
            throw new InvalidSettingsException(URL, "must start with https://");
        }
        if (scheme.equals("http") && policy.requireHttps()) {
            throw new InvalidSettingsException(URL, "must use https; the server requires it");
        }
        if (uri.getRawUserInfo() != null) {
            throw new InvalidSettingsException(URL, "must not carry a user name or password");
        }
        String host = uri.getHost();
        if (host == null || host.isEmpty()) {
            throw new InvalidSettingsException(URL, "has no host");
        }
        if (!Ascii.printable(host)) {
            throw new InvalidSettingsException(URL, "host must be ASCII; use the punycode form");
        }
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        if (!policy.allowsHost(host)) {
            throw new InvalidSettingsException(URL, "host is not in the server's allowed hosts");
        }
        boolean https = scheme.equals("https");
        int port = uri.getPort() == -1 ? (https ? 443 : 80) : uri.getPort();
        String path =
                uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
        String target = uri.getRawQuery() == null ? path : path + "?" + uri.getRawQuery();
        return new Endpoint(https, host, port, target);
    }

    /**
     * The address to connect to, resolved again at send time, so a host whose DNS changed to a
     * private address after the settings were saved is not reached.
     *
     * @throws UnknownHostException if the host no longer resolves, or to no allowed address
     */
    InetAddress address(HttpPolicy policy, Resolver resolver) throws UnknownHostException {
        for (InetAddress address : resolver.resolve(host)) {
            if (policy.allowPrivateAddresses() || Addresses.isPublic(address)) {
                return address;
            }
        }
        throw new RefusedAddressException(host);
    }

    /** The {@code Host} header: the name from the URL, with a port that is not the default. */
    String hostHeader() {
        String name = host.indexOf(':') >= 0 ? "[" + host + "]" : host;
        return port == (https ? 443 : 80) ? name : name + ":" + port;
    }

    /** The host resolved only to addresses the policy refuses. */
    static final class RefusedAddressException extends UnknownHostException {
        private static final long serialVersionUID = 1L;

        RefusedAddressException(String host) {
            super(host);
        }
    }
}
