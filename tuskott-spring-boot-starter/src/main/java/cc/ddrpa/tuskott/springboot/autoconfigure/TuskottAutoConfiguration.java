package cc.ddrpa.tuskott.springboot.autoconfigure;

import cc.ddrpa.tuskott.core.TuskottProcessor;
import cc.ddrpa.tuskott.core.config.TuskottConfig;
import cc.ddrpa.tuskott.core.event.PostCompleteEvent;
import cc.ddrpa.tuskott.core.event.PostCreateEvent;
import cc.ddrpa.tuskott.core.event.PostTerminateEvent;
import cc.ddrpa.tuskott.core.event.TuskottEventCallback;
import cc.ddrpa.tuskott.core.event.annotation.PostComplete;
import cc.ddrpa.tuskott.core.event.annotation.PostCreate;
import cc.ddrpa.tuskott.core.event.annotation.PostTerminate;
import cc.ddrpa.tuskott.core.lock.LockProvider;
import cc.ddrpa.tuskott.core.resource.UploadResourceTracker;
import cc.ddrpa.tuskott.core.servlet.TuskottServlet;
import cc.ddrpa.tuskott.core.storage.Storage;
import cc.ddrpa.tuskott.springboot.properties.TuskottProperties;
import jakarta.servlet.Servlet;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass({Servlet.class, ServletRegistrationBean.class})
@EnableConfigurationProperties(TuskottProperties.class)
public class TuskottAutoConfiguration implements ApplicationContextAware {

    private final TuskottProperties tuskottProperties;
    private final ObjectProvider<UploadResourceTracker> uploadResourceTrackerObjectProvider;
    private final ObjectProvider<LockProvider> lockProviderObjectProvider;
    private final ObjectProvider<Storage> storageObjectProvider;

    private ApplicationContext applicationContext;

    public TuskottAutoConfiguration(TuskottProperties tuskottProperties,
                                    ObjectProvider<UploadResourceTracker> uploadResourceTrackerObjectProvider,
                                    ObjectProvider<LockProvider> lockProviderObjectProvider,
                                    ObjectProvider<Storage> storageObjectProvider) {
        this.tuskottProperties = tuskottProperties;
        this.uploadResourceTrackerObjectProvider = uploadResourceTrackerObjectProvider;
        this.lockProviderObjectProvider = lockProviderObjectProvider;
        this.storageObjectProvider = storageObjectProvider;
    }

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = applicationContext;
    }

    @Bean
    @ConditionalOnMissingBean(TuskottProcessor.class)
    @SuppressWarnings("unchecked")
    TuskottProcessor tuskottProcessor() throws ClassNotFoundException, NoSuchMethodException, InvocationTargetException, InstantiationException, IllegalAccessException {
        Storage storage = storageObjectProvider.getIfAvailable();
        if (Objects.isNull(storage)) {
            Class<?> givenClass = Class.forName(tuskottProperties.getStorage().getProvider());
            if (!Storage.class.isAssignableFrom(givenClass)) {
                throw new IllegalArgumentException("Storage class " + givenClass.getName() + " does not implement Storage interface");
            }
            Map<String, Object> storageConfig = tuskottProperties.getStorage().getConfig();
            storage = ((Class<Storage>) givenClass).getDeclaredConstructor(Map.class).newInstance(storageConfig);
        }

        UploadResourceTracker uploadResourceTracker = uploadResourceTrackerObjectProvider.getIfAvailable();
        if (Objects.isNull(uploadResourceTracker)) {
            Class<?> givenClass = Class.forName(tuskottProperties.getTracker().getProvider());
            if (!UploadResourceTracker.class.isAssignableFrom(givenClass)) {
                throw new IllegalArgumentException("UploadResourceTracker class " + givenClass.getName() + " does not implement UploadResourceTracker interface");
            }
            Map<String, Object> trackerConfig = tuskottProperties.getTracker().getConfig();
            uploadResourceTracker = ((Class<UploadResourceTracker>) givenClass).getDeclaredConstructor(Map.class).newInstance(trackerConfig);
        }

        LockProvider lockProvider = lockProviderObjectProvider.getIfAvailable();
        if (Objects.isNull(lockProvider)) {
            Class<?> givenClass = Class.forName(tuskottProperties.getLock().getProvider());
            if (!LockProvider.class.isAssignableFrom(givenClass)) {
                throw new IllegalArgumentException("LockProvider class " + givenClass.getName() + " does not implement LockProvider interface");
            }
            Map<String, Object> lockConfig = tuskottProperties.getLock().getConfig();
            lockProvider = ((Class<LockProvider>) givenClass).getDeclaredConstructor(Map.class).newInstance(lockConfig);
        }
        return new TuskottProcessor(tuskottProperties.toConfig(), uploadResourceTracker, storage, lockProvider);
    }

    @Bean
    @ConditionalOnMissingBean(name = "tuskottServletRegistration")
    public ServletRegistrationBean<TuskottServlet> tuskottServletRegistration(TuskottProcessor tuskottProcessor) {
        TuskottConfig config = tuskottProperties.toConfig();
        String baseEndpoint = normalizeBasePath(config.getBasePath()) + "/files";
        TuskottServlet servlet = new TuskottServlet(tuskottProcessor, config.getExtension());
        ServletRegistrationBean<TuskottServlet> registration =
                new ServletRegistrationBean<>(servlet, baseEndpoint, baseEndpoint + "/*");
        registration.setName("tuskottServlet");
        return registration;
    }

    @Bean
    public ApplicationRunner tuskottEventCallbackRunner(TuskottProcessor tuskottProcessor) {
        return args -> registerEventHandler(tuskottProcessor);
    }

    /**
     * Normalize {@code tuskott.base-path} so it is either empty or starts with {@code /} and has no trailing {@code /}.
     *
     * @param basePath raw {@code tuskott.base-path} value
     * @return normalized base path prefix
     */
    public static String normalizeBasePath(String basePath) {
        return TuskottConfig.normalizeBasePath(basePath);
    }

    private void registerEventHandler(TuskottProcessor tuskottProcessor) {
        List<TuskottEventCallback> postCreateCallback = new ArrayList<>();
        List<TuskottEventCallback> postFinishCallback = new ArrayList<>();
        List<TuskottEventCallback> postTerminateCallback = new ArrayList<>();
        Map<String, Object> beans = applicationContext.getBeansWithAnnotation(Component.class);
        for (Object bean : beans.values()) {
            for (Method method : bean.getClass().getDeclaredMethods()) {
                if (method.isAnnotationPresent(PostComplete.class)
                        && method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == PostCompleteEvent.class) {
                    postFinishCallback.add(new TuskottEventCallback(bean, method));
                } else if (method.isAnnotationPresent(PostCreate.class)
                        && method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == PostCreateEvent.class) {
                    postCreateCallback.add(new TuskottEventCallback(bean, method));
                } else if (method.isAnnotationPresent(PostTerminate.class)
                        && method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == PostTerminateEvent.class) {
                    postTerminateCallback.add(new TuskottEventCallback(bean, method));
                }
            }
        }
        tuskottProcessor.registerCallBack(postCreateCallback, postFinishCallback,
                postTerminateCallback);
    }
}
