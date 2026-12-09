package backend.http;

import jakarta.servlet.http.HttpServletRequest;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Finds the address of the client behind our own proxies.
 *
 * <p>Each proxy appends the address that connected to it, so {@code X-Forwarded-For} is read from
 * the right and only as long as the previous hop is trusted. The first untrusted address is the
 * client. Everything to the left of it was sent by that client and means nothing. Other headers,
 * such as {@code X-Real-IP}, are ignored: a proxy may pass on whatever the client put there.
 */
public final class ClientIpResolver {

    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final Pattern IPV4_WITH_PORT = Pattern.compile("(\\d{1,3}(?:\\.\\d{1,3}){3}):\\d{1,5}");
    private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F:.]*:[0-9a-fA-F:.]*");

    private final List<String> trustedProxies;

    /** @param trustedProxies IP addresses, CIDR ranges, or host names such as a Compose service */
    public ClientIpResolver(List<String> trustedProxies) {
        this.trustedProxies = List.copyOf(trustedProxies);
    }

    public String resolve(HttpServletRequest request) {
        String client = request.getRemoteAddr();
        if (trustedProxies.isEmpty() || !isTrusted(parse(client))) return client;

        List<String> hops = new ArrayList<>();
        for (String header : Collections.list(request.getHeaders("X-Forwarded-For"))) {
            Collections.addAll(hops, header.split(","));
        }
        for (int i = hops.size() - 1; i >= 0; i--) {
            InetAddress hop = parse(hops.get(i));
            if (hop == null) break; // not an address: nothing further left can be relied on
            client = hop.getHostAddress();
            if (!isTrusted(hop)) break;
        }
        return client;
    }

    /** Accepts literal addresses only, so a header can never trigger a DNS lookup. */
    private static InetAddress parse(String value) {
        if (value == null) return null;
        String address = IPV4_WITH_PORT.matcher(value.trim()).replaceFirst("$1");
        if (!IPV4.matcher(address).matches() && !IPV6.matcher(address).matches()) return null;
        try {
            return InetAddress.getByName(address);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    private boolean isTrusted(InetAddress address) {
        return address != null && trustedProxies.stream().anyMatch(entry -> matches(address, entry));
    }

    private static boolean matches(InetAddress address, String entry) {
        try {
            int slash = entry.indexOf('/');
            if (slash >= 0) {
                return inRange(address.getAddress(), InetAddress.getByName(entry.substring(0, slash)).getAddress(),
                        Integer.parseInt(entry.substring(slash + 1)));
            }
            for (InetAddress trusted : InetAddress.getAllByName(entry)) {
                if (trusted.equals(address)) return true;
            }
            return false;
        } catch (UnknownHostException | NumberFormatException e) {
            return false; // e.g. the frontend container is not running yet
        }
    }

    private static boolean inRange(byte[] address, byte[] network, int prefixLength) {
        if (address.length != network.length || prefixLength < 0 || prefixLength > address.length * 8) return false;
        for (int bit = 0; bit < prefixLength; bit++) {
            int mask = 0x80 >> (bit % 8);
            if ((address[bit / 8] & mask) != (network[bit / 8] & mask)) return false;
        }
        return true;
    }
}
