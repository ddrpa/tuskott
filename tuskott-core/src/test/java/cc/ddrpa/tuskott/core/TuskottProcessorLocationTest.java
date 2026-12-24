package cc.ddrpa.tuskott.core;

import cc.ddrpa.tuskott.core.config.TuskottConfig;
import cc.ddrpa.tuskott.core.lock.InMemoryLockProvider;
import cc.ddrpa.tuskott.core.resource.InMemoryUploadResourceTracker;
import cc.ddrpa.tuskott.core.storage.LocalDiskStorage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class TuskottProcessorLocationTest {

    @ParameterizedTest
    @CsvSource({
            "/tus/files, abc123, /tus/files/abc123",
            "/tus/files/, abc123, /tus/files/abc123",
            "/tus/files///, abc123, /tus/files/abc123",
            "///tus/files, abc123, /tus/files/abc123",
            "https://a.com/xxx/tus/files, abc123, /xxx/tus/files/abc123",
            "https://a.com/xxx/tus/files/, abc123, /xxx/tus/files/abc123",
            "//evil.com/tus/files, abc123, /abc123",
            "javascript:alert(1), abc123, /abc123",
            "/, abc123, /abc123",
            "'', abc123, /abc123",
            "'   ', abc123, /abc123"
    })
    void buildUploadLocationStripsTrailingSlashesAndUntrustedOrigins(String baseUri, String resourceId, String expected) {
        assertEquals(expected, TuskottProcessor.buildUploadLocation(baseUri, resourceId));
    }

    @Test
    void buildUploadLocationRejectsCrlfAndUserInfo() {
        assertEquals("/abc123", TuskottProcessor.buildUploadLocation("https://a.com/tus\r\nSet-Cookie: x=1", "abc123", List.of("a.com")));
        assertEquals("/abc123", TuskottProcessor.buildUploadLocation("https://user@a.com/tus/files", "abc123", List.of("a.com")));
    }

    @Test
    void buildUploadLocationPreservesOriginOnlyWhenHostIsAllowlisted() {
        assertEquals("https://a.com/xxx/tus/files/abc123",
                TuskottProcessor.buildUploadLocation("https://a.com/xxx/tus/files/", "abc123", List.of("a.com")));
        assertEquals("https://a.com:8443/xxx/tus/files/abc123",
                TuskottProcessor.buildUploadLocation("https://a.com:8443/xxx/tus/files/", "abc123", List.of("a.com")));
        assertEquals("/xxx/tus/files/abc123",
                TuskottProcessor.buildUploadLocation("https://evil.com/xxx/tus/files/", "abc123", List.of("a.com")));
    }

    @Test
    void createWithoutProxyStripsTrailingSlashFromRequestUri(@TempDir Path tempDir) throws Exception {
        TuskottConfig config = new TuskottConfig();
        config.getBehindProxy().setEnable(false);
        TuskottProcessor processor = newProcessor(config, tempDir);

        Map<String, String> responseHeaders = new HashMap<>();
        int[] statusHolder = new int[1];
        HttpServletRequest request = request("/tus/files/", Map.of(
                ConstantsPool.HEADER_TUS_RESUMABLE, ConstantsPool.TUS_VERSION,
                ConstantsPool.HEADER_UPLOAD_LENGTH, "10"
        ));
        HttpServletResponse response = response(responseHeaders, statusHolder);

        processor.create(request, response);

        assertEquals(HttpServletResponse.SC_CREATED, statusHolder[0]);
        String location = responseHeaders.get(ConstantsPool.HEADER_LOCATION);
        assertNotNull(location);
        assertTrue(location.startsWith("/tus/files/"), "unexpected location: " + location);
        assertFalse(location.contains("//"), "location must not contain double slash: " + location);
    }

    @Test
    void createBehindProxyWithEmptyAllowedHostsReturnsSafeRelativePath(@TempDir Path tempDir) throws Exception {
        TuskottConfig config = new TuskottConfig();
        config.getBehindProxy().setEnable(true);
        config.getBehindProxy().setHeader("X-Original-Request-Uri");
        TuskottProcessor processor = newProcessor(config, tempDir);

        Map<String, String> responseHeaders = new HashMap<>();
        int[] statusHolder = new int[1];
        HttpServletRequest request = request("/demo/upload/tus/files/", Map.of(
                ConstantsPool.HEADER_TUS_RESUMABLE, ConstantsPool.TUS_VERSION,
                ConstantsPool.HEADER_UPLOAD_LENGTH, "10",
                "X-Original-Request-Uri", "https://evil.com/xxx/tus/files/"
        ));
        HttpServletResponse response = response(responseHeaders, statusHolder);

        processor.create(request, response);

        assertEquals(HttpServletResponse.SC_CREATED, statusHolder[0]);
        String location = responseHeaders.get(ConstantsPool.HEADER_LOCATION);
        assertNotNull(location);
        assertTrue(location.startsWith("/xxx/tus/files/"), "unexpected location: " + location);
        assertFalse(location.contains("evil.com"), "untrusted host must be stripped: " + location);
    }

    @Test
    void createBehindProxyWithAllowedHostPreservesTrustedOrigin(@TempDir Path tempDir) throws Exception {
        TuskottConfig config = new TuskottConfig();
        config.getBehindProxy().setEnable(true);
        config.getBehindProxy().setHeader("X-Original-Request-Uri");
        config.getBehindProxy().setAllowedHosts(List.of("a.com"));
        TuskottProcessor processor = newProcessor(config, tempDir);

        Map<String, String> responseHeaders = new HashMap<>();
        int[] statusHolder = new int[1];
        HttpServletRequest request = request("/demo/upload/tus/files/", Map.of(
                ConstantsPool.HEADER_TUS_RESUMABLE, ConstantsPool.TUS_VERSION,
                ConstantsPool.HEADER_UPLOAD_LENGTH, "10",
                "X-Original-Request-Uri", "https://a.com/xxx/tus/files/"
        ));
        HttpServletResponse response = response(responseHeaders, statusHolder);

        processor.create(request, response);

        assertEquals(HttpServletResponse.SC_CREATED, statusHolder[0]);
        String location = responseHeaders.get(ConstantsPool.HEADER_LOCATION);
        assertNotNull(location);
        assertTrue(location.startsWith("https://a.com/xxx/tus/files/"), "unexpected location: " + location);
        assertFalse(location.substring("https://".length()).contains("//"),
                "location path must not contain double slash: " + location);
    }

    @Test
    void createBehindProxyFallsBackToRequestUriWhenHeaderMissingBlankOrInvalid(@TempDir Path tempDir) throws Exception {
        TuskottConfig config = new TuskottConfig();
        config.getBehindProxy().setEnable(true);
        config.getBehindProxy().setHeader("X-Original-Request-Uri");
        TuskottProcessor processor = newProcessor(config, tempDir);

        for (Map<String, String> extraHeaders : new Map[]{
                Map.of(),
                Map.of("X-Original-Request-Uri", "   "),
                Map.of("X-Original-Request-Uri", "javascript:alert(1)"),
                Map.of("X-Original-Request-Uri", "//evil.com/tus/files")
        }) {
            Map<String, String> reqHeaders = new HashMap<>();
            reqHeaders.put(ConstantsPool.HEADER_TUS_RESUMABLE, ConstantsPool.TUS_VERSION);
            reqHeaders.put(ConstantsPool.HEADER_UPLOAD_LENGTH, "10");
            reqHeaders.putAll(extraHeaders);

            Map<String, String> responseHeaders = new HashMap<>();
            int[] statusHolder = new int[1];
            processor.create(request("/demo/upload/tus/files/", reqHeaders), response(responseHeaders, statusHolder));

            assertEquals(HttpServletResponse.SC_CREATED, statusHolder[0]);
            String location = responseHeaders.get(ConstantsPool.HEADER_LOCATION);
            assertNotNull(location);
            assertFalse(location.contains("null/"), "location must not contain null/: " + location);
            assertTrue(location.startsWith("/demo/upload/tus/files/"), "unexpected location: " + location);
            assertFalse(location.contains("//"), "location must not contain double slash: " + location);
        }
    }

    @Test
    void functionalEventListenersAreInvoked(@TempDir Path tempDir) throws Exception {
        TuskottConfig config = new TuskottConfig();
        config.getBehindProxy().setEnable(false);
        TuskottProcessor processor = newProcessor(config, tempDir);

        CountDownLatch createLatch = new CountDownLatch(1);
        CountDownLatch completeLatch = new CountDownLatch(1);
        processor.onPostCreate(event -> createLatch.countDown());
        processor.onPostComplete(event -> completeLatch.countDown());

        Map<String, String> responseHeaders = new HashMap<>();
        int[] statusHolder = new int[1];
        HttpServletRequest request = request("/tus/files", Map.of(
                ConstantsPool.HEADER_TUS_RESUMABLE, ConstantsPool.TUS_VERSION,
                ConstantsPool.HEADER_UPLOAD_LENGTH, "0"
        ));
        processor.create(request, response(responseHeaders, statusHolder));

        assertEquals(HttpServletResponse.SC_CREATED, statusHolder[0]);
        assertTrue(createLatch.await(3, TimeUnit.SECONDS));
        assertTrue(completeLatch.await(3, TimeUnit.SECONDS));
    }

    private static TuskottProcessor newProcessor(TuskottConfig config, Path tempDir) throws Exception {
        return new TuskottProcessor(
                config,
                new InMemoryUploadResourceTracker(Map.of()),
                new LocalDiskStorage(Map.of("dir", tempDir.toString())),
                new InMemoryLockProvider(Map.of())
        );
    }

    private static HttpServletRequest request(String requestUri, Map<String, String> headers) {
        return (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class[]{HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getRequestURI" -> requestUri;
                    case "getHeader" -> headers.entrySet().stream()
                            .filter(e -> e.getKey().equalsIgnoreCase((String) args[0]))
                            .map(Map.Entry::getValue)
                            .findFirst()
                            .orElse(null);
                    default -> null;
                }
        );
    }

    private static HttpServletResponse response(Map<String, String> headers, int[] statusHolder) {
        StringWriter body = new StringWriter();
        PrintWriter writer = new PrintWriter(body);
        return (HttpServletResponse) Proxy.newProxyInstance(
                HttpServletResponse.class.getClassLoader(),
                new Class[]{HttpServletResponse.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "setHeader" -> {
                        headers.put((String) args[0], (String) args[1]);
                        yield null;
                    }
                    case "setStatus" -> {
                        statusHolder[0] = (Integer) args[0];
                        yield null;
                    }
                    case "getWriter" -> writer;
                    default -> null;
                }
        );
    }
}
