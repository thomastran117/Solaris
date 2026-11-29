package backend.utilities;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class HttpLoggerTest {

    // ── isIgnored paths ───────────────────────────────────────────────────────

    @Test
    void log_ignoredPath_doesNotThrow() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/error");
        assertDoesNotThrow(() -> HttpLogger.log(req, 200, 50));
    }

    @Test
    void log_ignoredApiError_doesNotThrow() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/error");
        assertDoesNotThrow(() -> HttpLogger.log(req, 500, 10));
    }

    @Test
    void log_ignoredApiErrorDisabled_doesNotThrow() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/error-disabled");
        assertDoesNotThrow(() -> HttpLogger.log(req, 404, 5));
    }

    // ── status code colour branches ───────────────────────────────────────────

    @ParameterizedTest(name = "status={0}")
    @CsvSource({ "200", "201", "204", "299" })
    void log_2xxStatus_doesNotThrow(int status) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/products");
        assertDoesNotThrow(() -> HttpLogger.log(req, status, 100));
    }

    @ParameterizedTest(name = "status={0}")
    @CsvSource({ "301", "302", "304", "399" })
    void log_3xxStatus_doesNotThrow(int status) {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/orders");
        assertDoesNotThrow(() -> HttpLogger.log(req, status, 200));
    }

    @ParameterizedTest(name = "status={0}")
    @CsvSource({ "400", "401", "403", "404", "422", "429", "499" })
    void log_4xxStatus_doesNotThrow(int status) {
        MockHttpServletRequest req = new MockHttpServletRequest("PUT", "/api/users/1");
        assertDoesNotThrow(() -> HttpLogger.log(req, status, 30));
    }

    @ParameterizedTest(name = "status={0}")
    @CsvSource({ "500", "502", "503" })
    void log_5xxStatus_doesNotThrow(int status) {
        MockHttpServletRequest req = new MockHttpServletRequest("DELETE", "/api/cart/1");
        assertDoesNotThrow(() -> HttpLogger.log(req, status, 1200));
    }

    // ── latency colour branches ───────────────────────────────────────────────

    @Test
    void log_fastLatency_doesNotThrow() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/health");
        assertDoesNotThrow(() -> HttpLogger.log(req, 200, 50));   // < 500ms → green
    }

    @Test
    void log_mediumLatency_doesNotThrow() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/health");
        assertDoesNotThrow(() -> HttpLogger.log(req, 200, 750));  // 500-999ms → yellow
    }

    @Test
    void log_slowLatency_doesNotThrow() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/health");
        assertDoesNotThrow(() -> HttpLogger.log(req, 200, 2000)); // ≥1000ms → red
    }

    // ── query string path ─────────────────────────────────────────────────────

    @Test
    void log_withQueryString_doesNotThrow() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/products");
        req.setQueryString("page=1&size=20");
        assertDoesNotThrow(() -> HttpLogger.log(req, 200, 80));
    }

    @Test
    void log_blankQueryString_doesNotThrow() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/products");
        req.setQueryString("   ");
        assertDoesNotThrow(() -> HttpLogger.log(req, 200, 80));
    }

    // ── query redaction ───────────────────────────────────────────────────────

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', value = {
            "token=abc123|token=***",
            "page=2&token=abc&size=10|page=2&token=***&size=10",
            "TOKEN=abc|TOKEN=***",
            "id_token=x&state=y&nonce=z|id_token=***&state=***&nonce=***",
            "code=c1&q=shoes|code=***&q=shoes",
            "stepUpToken=s1|stepUpToken=***",
            "to%6Ben=abc|to%6Ben=***",
            "q=token|q=token",
            "token|token",
            "a=1&&b=2|a=1&&b=2"
    })
    void redactQuery_masksSensitiveValues(String in, String expected) {
        assertEquals(expected, HttpLogger.redactQuery(in));
    }

    @Test
    void redactQuery_nullAndEmpty_passThrough() {
        assertNull(HttpLogger.redactQuery(null));
        assertEquals("", HttpLogger.redactQuery(""));
    }

    @Test
    void redactQuery_badPercentEncoding_isKeptVerbatim() {
        assertEquals("%zz=1", HttpLogger.redactQuery("%zz=1"));
    }
}
