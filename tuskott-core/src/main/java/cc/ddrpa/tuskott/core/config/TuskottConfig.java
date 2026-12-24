package cc.ddrpa.tuskott.core.config;

import java.util.Collections;
import java.util.List;

/**
 * Framework-agnostic runtime configuration for tuskott.
 */
public class TuskottConfig {

    private String basePath = "/tus";
    private long maxUploadLength = 1_073_741_824L;
    private long maxChunkSize = 52_428_800L;
    private BehindProxy behindProxy = new BehindProxy();
    private Extension extension = new Extension();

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

    /**
     * Normalize a base path so it is either empty or starts with {@code /} and has no trailing {@code /}.
     *
     * @param basePath raw base path value
     * @return normalized base path prefix
     */
    public static String normalizeBasePath(String basePath) {
        if (basePath == null || basePath.isBlank()) {
            return "";
        }
        String normalized = basePath.trim();
        if (!normalized.startsWith("/")) {
            normalized = "/" + normalized;
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    /**
     * TUS protocol extension flags.
     */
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

    /**
     * Reverse-proxy configuration used to derive the {@code Location} response header.
     */
    public static class BehindProxy {
        private boolean enable = true;
        private String header = "X-Original-Request-Uri";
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

        /**
         * Allowlist of trusted hostnames (optionally with {@code :port}) permitted in absolute
         * {@code Location} headers constructed from the proxy header. When empty or unmatched,
         * only a safe relative path is returned to prevent open-redirect / host-spoofing attacks.
         *
         * @return unmodifiable or configured list of allowed hosts
         */
        public List<String> getAllowedHosts() {
            return allowedHosts;
        }

        public void setAllowedHosts(List<String> allowedHosts) {
            this.allowedHosts = allowedHosts != null ? List.copyOf(allowedHosts) : Collections.emptyList();
        }
    }
}
