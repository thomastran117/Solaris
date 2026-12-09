package backend.configurations.application;

import backend.configurations.environment.EnvironmentSetting;
import backend.http.ClientInfo;
import backend.http.ClientIpResolver;
import backend.http.ClientRequestContext;
import backend.http.DeviceType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class ClientRequestFilter extends OncePerRequestFilter {

    private static final int MAX_UA_LENGTH = 512;

    // ── Device-type patterns ───────────────────────────────────────────

    private static final Pattern BOT_PATTERN = Pattern.compile(
            "bot|crawl|spider|slurp|mediapartners|apis-google|feedfetcher|lighthouse",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern MOBILE_PATTERN = Pattern.compile(
            "Mobile|iPhone|iPod|Android.*Mobile|Windows Phone|BlackBerry|Opera Mini|IEMobile",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern TABLET_PATTERN = Pattern.compile(
            "iPad|Android(?!.*Mobile)|Tablet|Kindle|Silk|PlayBook",
            Pattern.CASE_INSENSITIVE);

    // ── Browser version patterns (precompiled) ─────────────────────────

    private static final Pattern EDGE_VERSION    = Pattern.compile("Edg/([\\d.]+)");
    private static final Pattern OPERA_VERSION   = Pattern.compile("OPR/([\\d.]+)");
    private static final Pattern CHROME_VERSION  = Pattern.compile("Chrome/([\\d.]+)");
    private static final Pattern FIREFOX_VERSION = Pattern.compile("Firefox/([\\d.]+)");
    private static final Pattern SAFARI_VERSION  = Pattern.compile("Version/([\\d.]+)");

    // ── OS version patterns (precompiled) ──────────────────────────────

    private static final Pattern IOS_VERSION     = Pattern.compile("OS ([\\d_]+)");
    private static final Pattern ANDROID_VERSION = Pattern.compile("Android ([\\d.]+)");
    private static final Pattern WINDOWS_VERSION = Pattern.compile("Windows NT ([\\d.]+)");
    private static final Pattern MACOS_VERSION   = Pattern.compile("Mac OS X ([\\d_.]+)");

    private final ClientIpResolver ipResolver;

    public ClientRequestFilter(EnvironmentSetting settings) {
        this.ipResolver = new ClientIpResolver(settings.getProxy().getTrustedProxies());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain)
            throws ServletException, IOException {

        String rawUa = request.getHeader("User-Agent");
        String ua = sanitizeUa(rawUa);

        ClientInfo info = new ClientInfo(
                ipResolver.resolve(request),
                resolveDeviceType(ua),
                resolveBrowser(ua),
                resolveOs(ua),
                ua
        );

        ClientRequestContext.store(request, info);
        try {
            filterChain.doFilter(request, response);
        } finally {
            ClientRequestContext.clear(request);
        }
    }

    // ── User-Agent sanitization ────────────────────────────────────────

    private static String sanitizeUa(String raw) {
        if (raw == null || raw.isBlank()) return "";
        return raw.length() > MAX_UA_LENGTH ? raw.substring(0, MAX_UA_LENGTH) : raw;
    }

    // ── Device type ────────────────────────────────────────────────────

    /** Also used to describe stored sessions (AuthController). */
    public static DeviceType resolveDeviceType(String ua) {
        if (ua.isEmpty()) return DeviceType.UNKNOWN;
        if (BOT_PATTERN.matcher(ua).find())    return DeviceType.BOT;
        if (TABLET_PATTERN.matcher(ua).find()) return DeviceType.TABLET;
        if (MOBILE_PATTERN.matcher(ua).find()) return DeviceType.MOBILE;
        return DeviceType.DESKTOP;
    }

    // ── Browser detection ──────────────────────────────────────────────

    public static String resolveBrowser(String ua) {
        if (ua.isEmpty()) return ClientInfo.UNKNOWN_VALUE;

        if (ua.contains("Edg/"))                              return extractVersion(ua, EDGE_VERSION, "Edge");
        if (ua.contains("OPR/") || ua.contains("Opera"))     return extractVersion(ua, OPERA_VERSION, "Opera");
        if (ua.contains("Chrome/") && !ua.contains("Chromium")) return extractVersion(ua, CHROME_VERSION, "Chrome");
        if (ua.contains("Firefox/"))                          return extractVersion(ua, FIREFOX_VERSION, "Firefox");
        if (ua.contains("Safari/") && ua.contains("Version/")) return extractVersion(ua, SAFARI_VERSION, "Safari");
        if (ua.contains("MSIE") || ua.contains("Trident/"))  return "Internet Explorer";
        return ClientInfo.UNKNOWN_VALUE;
    }

    // ── OS detection ───────────────────────────────────────────────────

    public static String resolveOs(String ua) {
        if (ua.isEmpty()) return ClientInfo.UNKNOWN_VALUE;

        if (ua.contains("iPhone") || ua.contains("iPad") || ua.contains("iPod"))
            return extractVersion(ua, IOS_VERSION, "iOS").replace('_', '.');
        if (ua.contains("Android"))
            return extractVersion(ua, ANDROID_VERSION, "Android");
        if (ua.contains("Windows"))
            return extractVersion(ua, WINDOWS_VERSION, "Windows");
        if (ua.contains("Mac OS X"))
            return extractVersion(ua, MACOS_VERSION, "macOS").replace('_', '.');
        if (ua.contains("Linux"))
            return "Linux";
        return ClientInfo.UNKNOWN_VALUE;
    }

    // ── Shared version extractor (safe) ────────────────────────────────

    private static String extractVersion(String ua, Pattern pattern, String name) {
        try {
            Matcher m = pattern.matcher(ua);
            return m.find() ? name + " " + m.group(1) : name;
        } catch (Exception e) {
            return name;
        }
    }
}
