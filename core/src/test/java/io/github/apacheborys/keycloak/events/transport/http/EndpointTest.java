package io.github.apacheborys.keycloak.events.transport.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.apacheborys.keycloak.events.transport.InvalidSettingsException;
import io.github.apacheborys.keycloak.events.transport.OperatorPolicy;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EndpointTest {

    private static final HttpPolicy STRICT = HttpPolicy.from(new OperatorPolicy(Map.of()));
    private static final HttpPolicy LOOSE =
            HttpPolicy.from(
                    new OperatorPolicy(
                            Map.of("allow-private-addresses", "true", "require-https", "false")));

    private static Endpoint.Resolver resolving(String... literals) {
        return host -> {
            InetAddress[] out = new InetAddress[literals.length];
            for (int i = 0; i < literals.length; i++) {
                out[i] = InetAddress.getByName(literals[i]);
            }
            return out;
        };
    }

    private static final Endpoint.Resolver PUBLIC = resolving("93.184.216.34");

    private static String refusal(String url, HttpPolicy policy, Endpoint.Resolver resolver) {
        InvalidSettingsException e =
                assertThrows(
                        InvalidSettingsException.class,
                        () -> Endpoint.parse(url, policy, resolver));
        assertEquals("http.url", e.field());
        return e.getMessage();
    }

    @Test
    void parsesAnHttpsUrl() throws Exception {
        Endpoint e = Endpoint.parse(" https://Hooks.Example.com/k/events?x=1 ", STRICT, PUBLIC);
        assertEquals(new Endpoint(true, "Hooks.Example.com", 443, "/k/events?x=1"), e);
        assertEquals("Hooks.Example.com", e.hostHeader());
    }

    @Test
    void keepsAPortThatIsNotTheDefault() throws Exception {
        Endpoint e = Endpoint.parse("http://receiver:8090", LOOSE, resolving("172.18.0.5"));
        assertEquals(new Endpoint(false, "receiver", 8090, "/"), e);
        assertEquals("receiver:8090", e.hostHeader());
        assertEquals("receiver", Endpoint.parse("http://receiver:80/", LOOSE, PUBLIC).hostHeader());
    }

    @Test
    void bracketsAnIpv6Host() throws Exception {
        Endpoint e =
                Endpoint.parse(
                        "https://[2606:4700::1111]:8443/h", STRICT, resolving("2606:4700::1111"));
        assertEquals("2606:4700::1111", e.host());
        assertEquals("[2606:4700::1111]:8443", e.hostHeader());
    }

    @Test
    void refusesWhatThePolicyRefuses() {
        assertEquals("http.url: not a valid URL", refusal("https://a b", STRICT, PUBLIC));
        assertEquals(
                "http.url: must start with https://", refusal("ftp://example.com", STRICT, PUBLIC));
        assertEquals(
                "http.url: must start with https://", refusal("example.com/x", STRICT, PUBLIC));
        assertTrue(refusal("http://example.com", STRICT, PUBLIC).contains("must use https"));
        assertTrue(refusal("https://u:p@example.com", STRICT, PUBLIC).contains("user name"));
        assertEquals("http.url: has no host", refusal("https:///x", STRICT, PUBLIC));
        refusal("https://b\u00fccher.example/", STRICT, PUBLIC);
        assertTrue(
                refusal("https://10.0.0.1/x", STRICT, resolving("10.0.0.1"))
                        .contains("private or reserved"));
        assertTrue(
                refusal("https://mixed.example", STRICT, resolving("93.184.216.34", "127.0.0.1"))
                        .contains("private or reserved"));
        assertEquals(
                "http.url: host does not resolve",
                refusal(
                        "https://nowhere.example",
                        STRICT,
                        host -> {
                            throw new UnknownHostException(host);
                        }));
    }

    @Test
    void checksTheAllowedHosts() throws Exception {
        HttpPolicy policy =
                new HttpPolicy(List.of("hooks.example.com", "*.apps.example"), false, true);
        Endpoint.parse("https://HOOKS.example.com/", policy, PUBLIC);
        Endpoint.parse("https://a.b.apps.example/", policy, PUBLIC);
        assertTrue(refusal("https://apps.example/", policy, PUBLIC).contains("allowed hosts"));
        assertTrue(refusal("https://evilapps.example/", policy, PUBLIC).contains("allowed hosts"));
        assertTrue(refusal("https://other.example.com/", policy, PUBLIC).contains("allowed hosts"));
    }

    @Test
    void readsTheAllowedHostsOption() {
        HttpPolicy policy =
                HttpPolicy.from(
                        new OperatorPolicy(Map.of("allowed-hosts", " A.example , *.B.example,,")));
        assertEquals(List.of("a.example", "*.b.example"), policy.allowedHosts());
        assertTrue(policy.requireHttps());
        assertTrue(!policy.allowPrivateAddresses());
    }

    @Test
    void picksAnAllowedAddressAtSendTime() throws Exception {
        Endpoint e = Endpoint.parse("https://hooks.example/", STRICT, PUBLIC);
        assertEquals(
                InetAddress.getByName("93.184.216.34"),
                e.address(STRICT, resolving("10.0.0.1", "93.184.216.34")));
        assertEquals(InetAddress.getByName("10.0.0.1"), e.address(LOOSE, resolving("10.0.0.1")));
        assertThrows(
                Endpoint.RefusedAddressException.class,
                () -> e.address(STRICT, resolving("127.0.0.1")));
    }
}
