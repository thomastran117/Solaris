package backend.http;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClientIpResolverTest {

    private static final String FRONTEND = "10.0.0.5";

    private final ClientIpResolver resolver = new ClientIpResolver(List.of(FRONTEND, "192.168.0.0/16", "fd00::/8"));

    @Test
    void spoofedEntriesOnTheLeftAreIgnored() {
        assertEquals("203.0.113.7", resolve(FRONTEND, "203.0.113.7"));
        assertEquals("203.0.113.7", resolve(FRONTEND, "1.2.3.4, 203.0.113.7"));
        assertEquals("203.0.113.7", resolve(FRONTEND, "10.0.0.5, 192.168.1.1, 203.0.113.7"));
        assertEquals("203.0.113.7", resolve(FRONTEND, "1.2.3.4", "203.0.113.7"), "repeated headers");
    }

    @Test
    void trustedHopsAreSkipped() {
        assertEquals("203.0.113.7", resolve(FRONTEND, "203.0.113.7, 192.168.1.1, ::ffff:192.168.9.9"));
        assertEquals("2001:db8:0:0:0:0:0:1", resolve("fd00::1", "2001:db8::1"));
        assertEquals("203.0.113.7", resolve(FRONTEND, "203.0.113.7:51234"));
        assertEquals("192.168.1.1", resolve(FRONTEND, "192.168.1.1"), "an internal client");
    }

    @Test
    void headersFromAnyoneElseAreIgnored() {
        assertEquals("198.51.100.1", resolve("198.51.100.1", "203.0.113.7"));
        MockHttpServletRequest realIp = request(FRONTEND);
        realIp.addHeader("X-Real-IP", "203.0.113.7");
        assertEquals(FRONTEND, resolver.resolve(realIp));
    }

    @Test
    void anythingThatIsNotAnAddressStopsTheSearch() {
        assertEquals(FRONTEND, resolve(FRONTEND, "203.0.113.7, unknown"));
        assertEquals(FRONTEND, resolve(FRONTEND, "attacker.example"));
        assertEquals(FRONTEND, resolve(FRONTEND, "999.1.1.1"));
        assertEquals("192.168.1.1", resolve(FRONTEND, "203.0.113.7, , 192.168.1.1"));
    }

    @Test
    void nothingIsTrustedByDefault() {
        MockHttpServletRequest request = request(FRONTEND);
        request.addHeader("X-Forwarded-For", "203.0.113.7");
        assertEquals(FRONTEND, new ClientIpResolver(List.of()).resolve(request));
        assertEquals(FRONTEND, new ClientIpResolver(List.of("10.0.0.0/99", "10.0.0.0/x")).resolve(request));
    }

    @Test
    void hostNamesCanBeTrusted() {
        MockHttpServletRequest request = request("127.0.0.1");
        request.addHeader("X-Forwarded-For", "203.0.113.7");
        assertEquals("203.0.113.7", new ClientIpResolver(List.of("localhost")).resolve(request));
    }

    private String resolve(String remoteAddr, String... forwardedFor) {
        MockHttpServletRequest request = request(remoteAddr);
        for (String value : forwardedFor) request.addHeader("X-Forwarded-For", value);
        return resolver.resolve(request);
    }

    private static MockHttpServletRequest request(String remoteAddr) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddr);
        return request;
    }
}
