package cc.ddrpa.tuskott.springboot.autoconfigure;

import cc.ddrpa.tuskott.core.TuskottProcessor;
import cc.ddrpa.tuskott.core.lock.LockProvider;
import cc.ddrpa.tuskott.core.resource.UploadResourceTracker;
import cc.ddrpa.tuskott.core.storage.Storage;
import cc.ddrpa.tuskott.springboot.properties.TuskottProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.ServletRegistrationBean;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class TuskottAutoConfigurationTest {

    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TuskottAutoConfiguration.class));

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
        assertThat(TuskottAutoConfiguration.normalizeBasePath(input)).isEqualTo(expected);
    }

    @Test
    void registersDefaultBeansAndServletMappings(@TempDir Path tempDir) {
        contextRunner
                .withPropertyValues("tuskott.storage.config.dir=" + tempDir.toString())
                .run(context -> {
                    assertThat(context).hasSingleBean(TuskottProperties.class);
                    assertThat(context).hasSingleBean(TuskottProcessor.class);
                    assertThat(context).hasBean("tuskottServletRegistration");
                    ServletRegistrationBean<?> registration =
                            context.getBean("tuskottServletRegistration", ServletRegistrationBean.class);
                    assertThat(registration.getUrlMappings()).containsExactlyInAnyOrder("/tus/files", "/tus/files/*");
                });
    }

    @Test
    void normalizesCustomBasePathAndBindsAllowedHosts(@TempDir Path tempDir) {
        contextRunner
                .withPropertyValues(
                        "tuskott.base-path=/demo/upload/",
                        "tuskott.behind-proxy.allowed-hosts[0]=a.com",
                        "tuskott.behind-proxy.allowed-hosts[1]=b.com:8443",
                        "tuskott.storage.config.dir=" + tempDir.toString()
                )
                .run(context -> {
                    TuskottProperties properties = context.getBean(TuskottProperties.class);
                    assertThat(properties.getBehindProxy().getAllowedHosts()).containsExactly("a.com", "b.com:8443");
                    ServletRegistrationBean<?> registration =
                            context.getBean("tuskottServletRegistration", ServletRegistrationBean.class);
                    assertThat(registration.getUrlMappings())
                            .containsExactlyInAnyOrder("/demo/upload/files", "/demo/upload/files/*");
                });
    }

    @Test
    void usesCustomProviderBeansWhenRegistered() {
        Storage customStorage = mock(Storage.class);
        UploadResourceTracker customTracker = mock(UploadResourceTracker.class);
        LockProvider customLock = mock(LockProvider.class);

        contextRunner
                .withBean(Storage.class, () -> customStorage)
                .withBean(UploadResourceTracker.class, () -> customTracker)
                .withBean(LockProvider.class, () -> customLock)
                .run(context -> {
                    TuskottProcessor processor = context.getBean(TuskottProcessor.class);
                    assertThat(processor.getStorage()).isSameAs(customStorage);
                    assertThat(processor.getTracker()).isSameAs(customTracker);
                    assertThat(processor.getLockProvider()).isSameAs(customLock);
                });
    }
}
