package cc.ddrpa.tuskott.autoconfigure;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TuskottAutoConfigurationTest {

    @ParameterizedTest
    @CsvSource({
            "/tus, /tus",
            "/tus/, /tus",
            "tus/, /tus",
            "/demo/upload/tus/, /demo/upload/tus",
            "/, ''",
            "'', ''",
            "'   ', ''"
    })
    void normalizeBasePathHandlesLeadingAndTrailingSlashes(String input, String expected) {
        assertEquals(expected, TuskottAutoConfiguration.normalizeBasePath(input));
    }
}
