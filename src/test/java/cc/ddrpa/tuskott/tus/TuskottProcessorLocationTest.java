package cc.ddrpa.tuskott.tus;

import cc.ddrpa.tuskott.ConstantsPool;
import cc.ddrpa.tuskott.properties.TuskottProperties;
import cc.ddrpa.tuskott.tus.lock.InMemoryLockProvider;
import cc.ddrpa.tuskott.tus.resource.InMemoryUploadResourceTracker;
import cc.ddrpa.tuskott.tus.storage.LocalDiskStorage;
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
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TuskottProcessorLocationTest {

    @ParameterizedTest
    @CsvSource({
            "/tus/files, abc123, /tus/files/abc123",
            "/tus/files/, abc123, /tus/files/abc123",
            "/tus/files///, abc123, /tus/files/abc123",
            "https://a.com/xxx/tus/files, abc123, https://a.com/xxx/tus/files/abc123",
            "https://a.com/xxx/tus/files/, abc123, https://a.com/xxx/tus/files/abc123",
            "/, abc123, /abc123",
            "'', abc123, /abc123",
            "'   ', abc123, /abc123"
    })
    void buildUploadLocationStripsTrailingSlashes(String baseUri, String resourceId, String expected) {
        assertEquals(expected, TuskottProcessor.buildUploadLocation(baseUri, resourceId));
    }

    @Test
    void createWithoutProxyStripsTrailingSlashFromRequestUri(@TempDir Path tempDir) throws Exception {
        TuskottProperties properties = new TuskottProperties();
        properties.getBehindProxy().setEnable(false);
        TuskottProcessor processor = newProcessor(properties, tempDir);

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
    void createBehindProxyStripsTrailingSlashFromOriginalUriHeader(@TempDir Path tempDir) throws Exception {
        TuskottProperties properties = new TuskottProperties();
        properties.getBehindProxy().setEnable(true);
        properties.getBehindProxy().setHeader("X-Original-Request-Uri");
        TuskottProcessor processor = newProcessor(properties, tempDir);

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
    void createBehindProxyFallsBackToRequestUriWhenHeaderMissingOrBlank(@TempDir Path tempDir) throws Exception {
        TuskottProperties properties = new TuskottProperties();
        properties.getBehindProxy().setEnable(true);
        properties.getBehindProxy().setHeader("X-Original-Request-Uri");
        TuskottProcessor processor = newProcessor(properties, tempDir);

        for (Map<String, String> extraHeaders : new Map[]{
                Map.of(),
                Map.of("X-Original-Request-Uri", "   ")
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

    private static TuskottProcessor newProcessor(TuskottProperties properties, Path tempDir) throws Exception {
        return new TuskottProcessor(
                properties,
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
