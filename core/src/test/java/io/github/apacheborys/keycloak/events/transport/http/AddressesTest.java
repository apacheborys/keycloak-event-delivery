package io.github.apacheborys.keycloak.events.transport.http;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AddressesTest {

    @ParameterizedTest
    @CsvSource({
        "0.0.0.0, false",
        "0.1.2.3, false",
        "10.1.2.3, false",
        "100.64.0.1, false",
        "100.127.255.255, false",
        "100.128.0.1, true",
        "127.0.0.1, false",
        "169.254.169.254, false",
        "172.16.0.1, false",
        "172.31.255.255, false",
        "172.32.0.1, true",
        "192.0.0.8, false",
        "192.0.2.1, false",
        "192.168.1.1, false",
        "198.18.0.1, false",
        "198.19.255.255, false",
        "198.20.0.1, true",
        "198.51.100.7, false",
        "203.0.113.9, false",
        "224.0.0.1, false",
        "240.0.0.1, false",
        "255.255.255.255, false",
        "8.8.8.8, true",
        "93.184.216.34, true",
        "::, false",
        "::1, false",
        "fe80::1, false",
        "fec0::1, false",
        "fc00::1, false",
        "fd00:ec2::254, false",
        "ff02::1, false",
        "2001:db8::1, false",
        "::ffff:127.0.0.1, false",
        "::ffff:8.8.8.8, true",
        "::7f00:1, false",
        "64:ff9b::a9fe:a9fe, false",
        "64:ff9b::808:808, true",
        "64:ff9b:1::1, true",
        "2606:4700::1111, true",
    })
    void tellsPublicFromInternal(String literal, boolean expected) throws UnknownHostException {
        assertEquals(expected, Addresses.isPublic(InetAddress.getByName(literal)), literal);
    }
}
