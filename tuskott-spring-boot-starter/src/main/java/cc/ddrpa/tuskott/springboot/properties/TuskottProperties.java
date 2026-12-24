package cc.ddrpa.tuskott.springboot.properties;

import cc.ddrpa.tuskott.core.config.TuskottConfig;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Collections;
import java.util.List;
import java.util.Map;

@ConfigurationProperties(prefix = "tuskott")
public class TuskottProperties {

    // 决定 tuskott 在哪个路径下创建服务端点
    private String basePath = "/tus";
    // 允许上传的最大文件体积，默认 1GB
    private long maxUploadLength = 1_073_741_824L;
    // 单次允许上传，默认 50MB
    private long maxChunkSize = 52_428_800L;
    // 反向代理支持
    private BehindProxy behindProxy = new BehindProxy();
    // 扩展功能
    private Extension extension = new Extension();
    // 存储上传计划
    private UploadResourceTrackerProperties tracker = new UploadResourceTrackerProperties();
    // 提供锁
    private LockProviderProperties lock = new LockProviderProperties();
    // 存储后端配置
    private StorageProperties storage = new StorageProperties();

    /**
     * Convert these Spring Boot properties into a framework-agnostic {@link TuskottConfig}.
     *
     * @return core configuration instance
     */
    public TuskottConfig toConfig() {
        TuskottConfig config = new TuskottConfig();
        config.setBasePath(basePath);
        config.setMaxUploadLength(maxUploadLength);
        config.setMaxChunkSize(maxChunkSize);

        TuskottConfig.BehindProxy bp = new TuskottConfig.BehindProxy();
        bp.setEnable(behindProxy.isEnable());
        bp.setHeader(behindProxy.getHeader());
        bp.setAllowedHosts(behindProxy.getAllowedHosts());
        config.setBehindProxy(bp);

        TuskottConfig.Extension ext = new TuskottConfig.Extension();
        ext.setEnableCreation(extension.isEnableCreation());
        ext.setEnableTermination(extension.isEnableTermination());
        config.setExtension(ext);
        return config;
    }

    public String getBasePath() {
        return basePath;
    }

    public void setBasePath(String basePath) {
        this.basePath = basePath;
    }

    public long getMaxUploadLength() {
        return maxUploadLength;
    }

    public void setMaxUploadLength(long maxUploadLength) {
        this.maxUploadLength = maxUploadLength;
    }

    public long getMaxChunkSize() {
        return maxChunkSize;
    }

    public void setMaxChunkSize(long maxChunkSize) {
        this.maxChunkSize = maxChunkSize;
    }

    public BehindProxy getBehindProxy() {
        return behindProxy;
    }

    public void setBehindProxy(BehindProxy behindProxy) {
        this.behindProxy = behindProxy != null ? behindProxy : new BehindProxy();
    }

    public Extension getExtension() {
        return extension;
    }

    public void setExtension(Extension extension) {
        this.extension = extension != null ? extension : new Extension();
    }

    public UploadResourceTrackerProperties getTracker() {
        return tracker;
    }

    public void setTracker(UploadResourceTrackerProperties tracker) {
        this.tracker = tracker != null ? tracker : new UploadResourceTrackerProperties();
    }

    public LockProviderProperties getLock() {
        return lock;
    }

    public void setLock(LockProviderProperties lock) {
        this.lock = lock != null ? lock : new LockProviderProperties();
    }

    public StorageProperties getStorage() {
        return storage;
    }

    public void setStorage(StorageProperties storage) {
        this.storage = storage != null ? storage : new StorageProperties();
    }

    public static class Extension {
        private boolean enableCreation = true;
        private boolean enableTermination = true;

        public boolean isEnableCreation() {
            return enableCreation;
        }

        public void setEnableCreation(boolean enableCreation) {
            this.enableCreation = enableCreation;
        }

        public boolean isEnableTermination() {
            return enableTermination;
        }

        public void setEnableTermination(boolean enableTermination) {
            this.enableTermination = enableTermination;
        }
    }

    public static class BehindProxy {
        // 是否部署在代理服务后
        private boolean enable = true;
        // 从指定请求头中识别实际请求地址
        private String header = "X-Original-Request-Uri";
        // 允许出现在绝对 Location 响应头中的可信主机白名单（为空时仅返回安全相对路径）
        private List<String> allowedHosts = Collections.emptyList();

        public boolean isEnable() {
            return enable;
        }

        public void setEnable(boolean enable) {
            this.enable = enable;
        }

        public String getHeader() {
            return header;
        }

        public void setHeader(String header) {
            this.header = header;
        }

        public List<String> getAllowedHosts() {
            return allowedHosts;
        }

        public void setAllowedHosts(List<String> allowedHosts) {
            this.allowedHosts = allowedHosts != null ? List.copyOf(allowedHosts) : Collections.emptyList();
        }
    }

    public static class LockProviderProperties {
        private String provider = "cc.ddrpa.tuskott.core.lock.InMemoryLockProvider";
        private Map<String, Object> config = Collections.emptyMap();

        public String getProvider() {
            return provider;
        }

        public void setProvider(String provider) {
            this.provider = provider;
        }

        public Map<String, Object> getConfig() {
            return config;
        }

        public void setConfig(Map<String, Object> config) {
            this.config = config != null ? config : Collections.emptyMap();
        }
    }

    public static class UploadResourceTrackerProperties {
        private String provider = "cc.ddrpa.tuskott.core.resource.InMemoryUploadResourceTracker";
        private Map<String, Object> config = Collections.emptyMap();

        public String getProvider() {
            return provider;
        }

        public void setProvider(String provider) {
            this.provider = provider;
        }

        public Map<String, Object> getConfig() {
            return config;
        }

        public void setConfig(Map<String, Object> config) {
            this.config = config != null ? config : Collections.emptyMap();
        }
    }

    public static class StorageProperties {
        private String provider = "cc.ddrpa.tuskott.core.storage.LocalDiskStorage";
        private Map<String, Object> config = Collections.emptyMap();

        public String getProvider() {
            return provider;
        }

        public void setProvider(String provider) {
            this.provider = provider;
        }

        public Map<String, Object> getConfig() {
            return config;
        }

        public void setConfig(Map<String, Object> config) {
            this.config = config != null ? config : Collections.emptyMap();
        }
    }
}
