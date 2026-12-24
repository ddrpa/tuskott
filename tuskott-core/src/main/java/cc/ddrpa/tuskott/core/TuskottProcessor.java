package cc.ddrpa.tuskott.core;

import cc.ddrpa.tuskott.core.config.TuskottConfig;
import cc.ddrpa.tuskott.core.event.PostCompleteEvent;
import cc.ddrpa.tuskott.core.event.PostCreateEvent;
import cc.ddrpa.tuskott.core.event.PostTerminateEvent;
import cc.ddrpa.tuskott.core.event.TuskottEventCallback;
import cc.ddrpa.tuskott.core.exception.BlobAccessException;
import cc.ddrpa.tuskott.core.exception.ChecksumMismatchException;
import cc.ddrpa.tuskott.core.lock.LockProvider;
import cc.ddrpa.tuskott.core.resource.UploadResource;
import cc.ddrpa.tuskott.core.resource.UploadResourceTracker;
import cc.ddrpa.tuskott.core.storage.Storage;
import jakarta.annotation.Nullable;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.io.input.BoundedInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/**
 * Core processor implementing the <a href="https://tus.io/protocols/resumable-upload">TUS 1.0.0 Protocol</a>.
 */
public class TuskottProcessor {

    private static final Logger logger = LoggerFactory.getLogger(TuskottProcessor.class);

    private final TuskottConfig tuskottConfig;
    private final UploadResourceTracker tracker;
    private final Storage storage;
    private final LockProvider lockProvider;
    private final DateTimeFormatter rfc7231DateTimeFormatter = DateTimeFormatter
            .ofPattern("EEE, dd MMM yyyy HH:mm:ss z", Locale.ENGLISH)
            .withZone(ZoneId.of("GMT"));

    private final List<Consumer<PostCreateEvent>> postCreateListeners = new ArrayList<>();
    private final List<Consumer<PostCompleteEvent>> postCompleteListeners = new ArrayList<>();
    private final List<Consumer<PostTerminateEvent>> postTerminateListeners = new ArrayList<>();
    private final String enabledTusExtension;

    private final BiFunction<HttpServletRequest, String, String> uploadLocationHelperFunction;

    public TuskottProcessor(TuskottConfig tuskottConfig, UploadResourceTracker tracker, Storage storage, LockProvider lockProvider) {
        this.tuskottConfig = tuskottConfig;
        this.tracker = tracker;
        this.storage = storage;
        this.lockProvider = lockProvider;
        if (tuskottConfig.getBehindProxy().isEnable()) {
            TuskottConfig.BehindProxy behindProxyConfiguration = tuskottConfig.getBehindProxy();
            String fetchFromGivenUriHeader = behindProxyConfiguration.getHeader();
            List<String> allowedHosts = behindProxyConfiguration.getAllowedHosts();
            uploadLocationHelperFunction = (req, resourceId) -> {
                String originalUri = req.getHeader(fetchFromGivenUriHeader);
                if (hasText(originalUri)) {
                    String resolved = resolveUploadLocation(originalUri, resourceId, allowedHosts);
                    if (resolved != null) {
                        return resolved;
                    }
                    logger.warn("Behind-proxy header '{}' contains an invalid URI, falling back to safe request path",
                            fetchFromGivenUriHeader);
                } else {
                    logger.warn("Behind-proxy enabled but header '{}' is missing or blank, falling back to request URI",
                            fetchFromGivenUriHeader);
                }
                return buildSafeRelativeLocation(req.getRequestURI(), resourceId);
            };
        } else {
            uploadLocationHelperFunction = (req, resourceId) -> buildSafeRelativeLocation(req.getRequestURI(), resourceId);
        }
        TuskottConfig.Extension extensionConfiguration = tuskottConfig.getExtension();
        List<String> enabledExtensions = new ArrayList<>();
        if (extensionConfiguration.isEnableCreation()) {
            enabledExtensions.add("creation");
        }
        enabledExtensions.add("creation-defer-length");
        enabledExtensions.add("expiration");
        if (extensionConfiguration.isEnableTermination()) {
            enabledExtensions.add("termination");
        }
        enabledExtensions.add("checksum");
        // enabledExtensions.add("creation-with-upload");
        this.enabledTusExtension = String.join(", ", enabledExtensions);
    }

    /**
     * An OPTIONS request MAY be used to gather information about the Server's current
     * configuration.
     *
     * @param request  HTTP servlet request
     * @param response HTTP servlet response
     */
    public void options(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader(ConstantsPool.HEADER_ACCESS_CONTROL_EXPOSE_HEADERS,
                ConstantsPool.ACCESS_CONTROL_EXPOSE_HEADERS);
        response.setHeader(ConstantsPool.HEADER_TUS_RESUMABLE, ConstantsPool.TUS_VERSION);
        response.setHeader(ConstantsPool.HEADER_TUS_VERSION, ConstantsPool.TUS_VERSION);
        response.setHeader(ConstantsPool.HEADER_TUS_EXTENSION, enabledTusExtension);
        response.setHeader(ConstantsPool.HEADER_TUS_MAX_SIZE,
                String.valueOf(tuskottConfig.getMaxUploadLength()));
        response.setHeader(ConstantsPool.HEADER_TUS_CHECKSUM_ALGORITHM,
                ChecksumAlgorithmSelector.SUPPORTED_CHECKSUM_ALGORITHM);
        response.setStatus(HttpServletResponse.SC_NO_CONTENT);
    }

    /**
     * Protocol Extensions: An empty POST request is used to create a new upload resource.
     * The {@code Upload-Length} header indicates the size of the entire upload in bytes.
     *
     * @param request  HTTP servlet request
     * @param response HTTP servlet response
     * @throws IOException if writing the response fails
     */
    public void create(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader(ConstantsPool.HEADER_ACCESS_CONTROL_EXPOSE_HEADERS,
                ConstantsPool.ACCESS_CONTROL_EXPOSE_HEADERS);
        response.setHeader(ConstantsPool.HEADER_CACHE_CONTROL, ConstantsPool.CACHE_CONTROL_NO_STORE);
        response.setHeader(ConstantsPool.HEADER_TUS_RESUMABLE, ConstantsPool.TUS_VERSION);

        if (!checkTusResumable(request)) {
            response.setHeader(ConstantsPool.HEADER_TUS_VERSION, ConstantsPool.TUS_VERSION);
            response.setStatus(HttpServletResponse.SC_PRECONDITION_FAILED);
            response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
            response.getWriter().write(
                    ConstantsPool.PROBLEM_DETAIL_UNSUPPORTED_TUS_VERSION.formatted(request.getRequestURI()));
            return;
        }

        Optional<Long> optionalUploadLength = getLongValueFromRequestHeader(request, ConstantsPool.HEADER_UPLOAD_LENGTH);
        if (optionalUploadLength.isEmpty()) {
            // 如果客户端没有提供 Upload-Length，允许客户端在之后声明上传长度
            if (!checkUploadDeferLength(request)) {
                response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
                response.getWriter().write(
                        ConstantsPool.PROBLEM_DETAIL_MISSING_UPLOAD_LENGTH.formatted(request.getRequestURI()));
                return;
            }
        } else if (optionalUploadLength.get() > tuskottConfig.getMaxUploadLength()) {
            // 客户端声明的上传总体积过大，返回 HTTP 413
            response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
            response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
            response.getWriter().write(
                    ConstantsPool.PROBLEM_DETAIL_REQUEST_ENTITY_TOO_LARGE.formatted(tuskottConfig.getMaxUploadLength(), request.getRequestURI()));
            return;
        }

        UploadResource uploadResource;
        try {
            uploadResource = createUploadResource(optionalUploadLength.orElse(null),
                    request.getHeader(ConstantsPool.HEADER_UPLOAD_METADATA));
        } catch (BlobAccessException | IOException e) {
            logger.error(e.getMessage());
            response.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
            response.getWriter().write(
                    ConstantsPool.PROBLEM_DETAIL_INTERNAL_SERVER_ERROR.formatted(e.getMessage(), request.getRequestURI()));
            return;
        }

        response.setStatus(HttpServletResponse.SC_CREATED);
        response.setHeader(ConstantsPool.HEADER_LOCATION,
                uploadLocationHelperFunction.apply(request, uploadResource.getId()));

        // if uploadLength = 0，空文件，立即完成上传
        if (optionalUploadLength.isPresent() && optionalUploadLength.get() <= 0L) {
            completeUploadResource(uploadResource.getId());
        }
        // 如果客户端在创建上传时提供了 Upload-Length 和 Content-Type，视为 creation-with-upload
        if (optionalUploadLength.isPresent()
                && ConstantsPool.UPLOAD_CONTENT_TYPE.equalsIgnoreCase(request.getHeader(ConstantsPool.HEADER_CONTENT_TYPE))) {
            // 调用 path 方法，其中 uploadOffset = 0
            doPath(uploadResource, request, response, 0L);
        }
    }

    /**
     * Create an upload resource from server-side code without firing {@link PostCreateEvent}.
     *
     * @param metadata TUS {@code Upload-Metadata} formatted string
     * @return created upload resource
     * @throws BlobAccessException if storage creation fails
     * @throws IOException         if an I/O error occurs
     */
    public UploadResource createUploadResourceOnServerSide(String metadata) throws BlobAccessException, IOException {
        return createUploadResource(null, metadata);
    }

    /**
     * A HEAD request is used to determine the offset at which the upload should be continued.
     *
     * @param resourceId upload resource identifier
     * @param request    HTTP servlet request
     * @param response   HTTP servlet response
     * @throws IOException if writing the response fails
     */
    public void head(String resourceId,
                     HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader(ConstantsPool.HEADER_ACCESS_CONTROL_EXPOSE_HEADERS,
                ConstantsPool.ACCESS_CONTROL_EXPOSE_HEADERS);
        response.setHeader(ConstantsPool.HEADER_CACHE_CONTROL, ConstantsPool.CACHE_CONTROL_NO_STORE);
        response.setHeader(ConstantsPool.HEADER_TUS_RESUMABLE, ConstantsPool.TUS_VERSION);
        response.setHeader(ConstantsPool.HEADER_TUS_MAX_SIZE,
                String.valueOf(tuskottConfig.getMaxUploadLength()));

        if (!checkTusResumable(request)) {
            response.setStatus(HttpServletResponse.SC_PRECONDITION_FAILED);
            response.setHeader(ConstantsPool.HEADER_TUS_VERSION, ConstantsPool.TUS_VERSION);
            response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
            response.getWriter().write(
                    ConstantsPool.PROBLEM_DETAIL_UNSUPPORTED_TUS_VERSION.formatted(request.getRequestURI()));
            return;
        }

        UploadResource uploadResource = tracker.head(resourceId);
        if (Objects.isNull(uploadResource)) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
            response.getWriter().write(
                    ConstantsPool.PROBLEM_DETAIL_UPLOAD_RESOURCE_NOT_FOUND.formatted(request.getRequestURI()));
            return;
        }
        response.setHeader(ConstantsPool.HEADER_UPLOAD_EXPIRES,
                rfc7231DateTimeFormatter.format(uploadResource.getExpireTime()));
        if (Objects.isNull(uploadResource.getUploadDeferLength())) {
            // 如果客户端没有指定上传长度，服务端必须在每次 HEAD 响应中提醒
            response.setHeader(ConstantsPool.HEADER_UPLOAD_DEFER_LENGTH, "1");
        }
        response.setStatus(HttpServletResponse.SC_NO_CONTENT);
        response.setHeader(ConstantsPool.HEADER_UPLOAD_OFFSET, String.valueOf(uploadResource.getUploadOffset()));
        if (Objects.nonNull(uploadResource.getUploadLength())) {
            response.setHeader(ConstantsPool.HEADER_UPLOAD_LENGTH,
                    String.valueOf(uploadResource.getUploadLength()));
        }
    }

    /**
     * The Client uses the PATCH method to resume the upload.
     *
     * @param resourceId upload resource identifier
     * @param request    HTTP servlet request
     * @param response   HTTP servlet response
     * @throws IOException if reading the request or writing the response fails
     */
    public void patch(String resourceId,
                      HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader(ConstantsPool.HEADER_ACCESS_CONTROL_EXPOSE_HEADERS,
                ConstantsPool.ACCESS_CONTROL_EXPOSE_HEADERS);
        response.setHeader(ConstantsPool.HEADER_CACHE_CONTROL, ConstantsPool.CACHE_CONTROL_NO_STORE);
        response.setHeader(ConstantsPool.HEADER_TUS_RESUMABLE, ConstantsPool.TUS_VERSION);
        response.setHeader(ConstantsPool.HEADER_TUS_MAX_SIZE, String.valueOf(tuskottConfig.getMaxUploadLength()));

        if (!checkTusResumable(request)) {
            response.setStatus(HttpServletResponse.SC_PRECONDITION_FAILED);
            response.setHeader(ConstantsPool.HEADER_TUS_VERSION, ConstantsPool.TUS_VERSION);
            response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
            response.getWriter().write(
                    ConstantsPool.PROBLEM_DETAIL_UNSUPPORTED_TUS_VERSION.formatted(request.getRequestURI()));
            return;
        }

        boolean contentTypeCheck = checkContentType(request);
        if (!contentTypeCheck) {
            response.setStatus(HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE);
            response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
            response.getWriter().write(
                    ConstantsPool.PROBLEM_DETAIL_UNSUPPORTED_MEDIA_TYPE.formatted(request.getRequestURI()));
            return;
        }

        UploadResource uploadResource = tracker.head(resourceId);
        if (Objects.isNull(uploadResource)) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
            response.getWriter().write(
                    ConstantsPool.PROBLEM_DETAIL_UPLOAD_RESOURCE_NOT_FOUND.formatted(request.getRequestURI()));
            return;
        }
        response.setHeader(ConstantsPool.HEADER_UPLOAD_EXPIRES,
                rfc7231DateTimeFormatter.format(uploadResource.getExpireTime()));

        // 如果客户端之前请求在上传时指定上传长度，必须在第一个 PATCH 中提供 Upload-Length
        if (Boolean.TRUE.equals(uploadResource.getUploadDeferLength())) {
            Optional<Long> optionalUploadLength = getLongValueFromRequestHeader(request, ConstantsPool.HEADER_UPLOAD_LENGTH);
            if (optionalUploadLength.isEmpty()) {
                response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
                response.getWriter().write(
                        ConstantsPool.PROBLEM_DETAIL_MISSING_UPLOAD_LENGTH.formatted(request.getRequestURI()));
                return;
            } else if (optionalUploadLength.get() > tuskottConfig.getMaxUploadLength()) {
                response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
                response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
                response.getWriter().write(
                        ConstantsPool.PROBLEM_DETAIL_REQUEST_ENTITY_TOO_LARGE.formatted(
                                tuskottConfig.getMaxUploadLength(), request.getRequestURI()));
                return;
            }
            tracker.updateUploadLength(resourceId, optionalUploadLength.get());
        }

        // The Upload-Offset request header MUST be included and
        // its value MUST be equal or smaller to the current offset of the file.
        Optional<Long> optionalUploadOffset = getLongValueFromRequestHeader(request, ConstantsPool.HEADER_UPLOAD_OFFSET);
        if (optionalUploadOffset.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
            response.getWriter().write(
                    ConstantsPool.PROBLEM_DETAIL_MISSING_UPLOAD_OFFSET.formatted(request.getRequestURI()));
            return;
        }
        Long clientClaimedOffset = optionalUploadOffset.get();
        Long serverRecordedOffset = uploadResource.getUploadOffset();
        if (clientClaimedOffset > serverRecordedOffset) {
            response.setStatus(HttpServletResponse.SC_CONFLICT);
            response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
            response.getWriter().write(
                    ConstantsPool.PROBLEM_DETAIL_OFFSET_MISMATCH.formatted(
                            clientClaimedOffset,
                            serverRecordedOffset,
                            request.getRequestURI(),
                            serverRecordedOffset,
                            clientClaimedOffset));
            return;
        }
        doPath(uploadResource, request, response, clientClaimedOffset);
    }

    private void doPath(UploadResource uploadResource, HttpServletRequest request, HttpServletResponse response, long uploadOffset) throws IOException {
        String resourceId = uploadResource.getId();
        // 计算从客户端声明的 Upload-Offset 到完整上传的差值，与单次上传 chunk 上限比较取最小值作为上传上限
        // 防止上传溢出
        long maxChunkSizeAllowed = Math.min(tuskottConfig.getMaxChunkSize(),
                uploadResource.getUploadLength() - uploadOffset);

        // 如果客户端声明了 Upload-Checksum，需要计算 chunk 的 Checksum 并与提供值进行比较
        MessageDigest messageDigest = null;
        boolean checksumValidateForChunkRequired = false;
        byte[] expectedChecksum = {};
        String checksumRequest = request.getHeader(ConstantsPool.HEADER_UPLOAD_CHECKSUM);
        if (hasText(checksumRequest)) {
            String[] split = checksumRequest.split(" ");
            if (split.length != 2) {
                response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
                response.getWriter().write(
                        ConstantsPool.PROBLEM_DETAIL_UNREADABLE_CHECKSUM_REQUEST_HEADER.formatted(request.getRequestURI()));
                return;
            }
            try {
                messageDigest = ChecksumAlgorithmSelector.getMessageDigest(split[0]);
            } catch (NoSuchAlgorithmException e) {
                response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
                response.getWriter().write(
                        ConstantsPool.PROBLEM_DETAIL_UNSUPPORTED_CHECKSUM_ALGORITHM.formatted(request.getRequestURI()));
                return;
            }
            expectedChecksum = Base64.getDecoder().decode(split[1]);
            checksumValidateForChunkRequired = true;
        }

        if (!lockProvider.acquire(resourceId)) {
            response.setStatus(ConstantsPool.HTTP_LOCKED);
            response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
            response.getWriter().write(
                    ConstantsPool.PROBLEM_DETAIL_RESOURCE_LOCKED.formatted(request.getRequestURI()));
            return;
        }
        try (InputStream originInputStream = request.getInputStream()) {
            BoundedInputStream boundedInputStream = BoundedInputStream.builder()
                    .setInputStream(originInputStream)
                    .setMaxCount(maxChunkSizeAllowed)
                    .setPropagateClose(true)
                    .get();
            // 本 chunk 上传成功后的总上传量
            Long updatedUploadOffset;
            if (checksumValidateForChunkRequired) {
                updatedUploadOffset = patchWithChecksum(resourceId, boundedInputStream, uploadOffset, expectedChecksum, messageDigest);
            } else {
                updatedUploadOffset = patchWithoutChecksum(resourceId, boundedInputStream, uploadOffset);
            }
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
            // MUST include the Upload-Offset header containing the new offset
            response.setHeader(ConstantsPool.HEADER_UPLOAD_OFFSET, String.valueOf(updatedUploadOffset));

            // 如果上传完成，触发回调并更新上传状态
            if (Objects.equals(updatedUploadOffset, uploadResource.getUploadLength())) {
                completeUploadResource(resourceId);
            }
        } catch (ChecksumMismatchException e) {
            response.setStatus(ConstantsPool.HTTP_CHECKSUM_MISMATCH);
            response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
            response.getWriter().write(
                    ConstantsPool.PROBLEM_DETAIL_CHECKSUM_MISMATCH.formatted(request.getRequestURI()));
        } catch (BlobAccessException | IOException e) {
            logger.error(e.getMessage());
            response.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
            response.getWriter().write(
                    ConstantsPool.PROBLEM_DETAIL_SERVICE_UNAVAILABLE.formatted(e.getMessage(), request.getRequestURI()));
        } finally {
            lockProvider.release(resourceId);
        }
    }

    /**
     * A way for the Client to terminate completed and unfinished uploads allowing the Server to
     * free up used resources.
     *
     * @param resourceId upload resource identifier
     * @param request    HTTP servlet request
     * @param response   HTTP servlet response
     * @throws IOException if writing the response fails
     */
    public void termination(String resourceId,
                            HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader(ConstantsPool.HEADER_ACCESS_CONTROL_EXPOSE_HEADERS,
                ConstantsPool.ACCESS_CONTROL_EXPOSE_HEADERS);
        response.setHeader(ConstantsPool.HEADER_CACHE_CONTROL, ConstantsPool.CACHE_CONTROL_NO_STORE);
        response.setHeader(ConstantsPool.HEADER_TUS_RESUMABLE, ConstantsPool.TUS_VERSION);
        response.setHeader(ConstantsPool.HEADER_TUS_MAX_SIZE,
                String.valueOf(tuskottConfig.getMaxUploadLength()));

        if (!checkTusResumable(request)) {
            response.setStatus(HttpServletResponse.SC_PRECONDITION_FAILED);
            response.setHeader(ConstantsPool.HEADER_TUS_VERSION, ConstantsPool.TUS_VERSION);
            response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
            response.getWriter().write(
                    ConstantsPool.PROBLEM_DETAIL_UNSUPPORTED_TUS_VERSION.formatted(request.getRequestURI()));
            return;
        }

        boolean contentTypeCheck = checkContentType(request);
        if (!contentTypeCheck) {
            response.setStatus(HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE);
            response.setContentType(ConstantsPool.PROBLEM_JSON_CONTENT_TYPE);
            response.getWriter().write(
                    ConstantsPool.PROBLEM_DETAIL_UNSUPPORTED_MEDIA_TYPE.formatted(request.getRequestURI()));
            return;
        }
        terminationUploadResource(resourceId);
    }

    private boolean checkTusResumable(HttpServletRequest request) {
        return ConstantsPool.TUS_VERSION.equalsIgnoreCase(
                request.getHeader(ConstantsPool.HEADER_TUS_RESUMABLE));
    }

    private boolean checkContentType(HttpServletRequest request) {
        return ConstantsPool.UPLOAD_CONTENT_TYPE.equalsIgnoreCase(request.getContentType());
    }

    private Optional<Long> getLongValueFromRequestHeader(HttpServletRequest request, String headerName) {
        String valueAsStr = request.getHeader(headerName);
        if (!hasText(valueAsStr)) {
            return Optional.empty();
        }
        Long actualValue = null;
        try {
            actualValue = Long.parseLong(valueAsStr);
            if (actualValue < 0) {
                actualValue = 0L;
            }
        } catch (Exception ignored) {
        }
        return Optional.ofNullable(actualValue);
    }

    private boolean checkUploadDeferLength(HttpServletRequest request) {
        String uploadDeferLength = request.getHeader(ConstantsPool.HEADER_UPLOAD_DEFER_LENGTH);
        return "1".equalsIgnoreCase(uploadDeferLength);
    }

    private UploadResource createUploadResource(@Nullable Long uploadLength, @Nullable String metadata)
            throws BlobAccessException, IOException {
        String resourceId = UUID.randomUUID().toString().replaceAll("-", "");
        UploadResource uploadResource = tracker.create(resourceId, uploadLength, metadata);
        storage.create(resourceId);
        invokeListeners(postCreateListeners, new PostCreateEvent(uploadResource));
        return uploadResource;
    }

    private void completeUploadResource(String resourceId) {
        UploadResource uploadResource = tracker.head(resourceId);
        invokeListeners(postCompleteListeners, new PostCompleteEvent(uploadResource));
    }

    private Long patchWithoutChecksum(String resourceId, InputStream ins, Long uploadOffset)
            throws BlobAccessException, IOException {
        Long newUploadOffset = storage.write(resourceId, ins, uploadOffset);
        tracker.patch(resourceId, newUploadOffset);
        return newUploadOffset;
    }

    private Long patchWithChecksum(String resourceId, InputStream ins, Long uploadOffset,
                                   byte[] expectedChecksum, MessageDigest messageDigest)
            throws BlobAccessException, ChecksumMismatchException, IOException {
        DigestInputStream digestInputStream = new DigestInputStream(ins, messageDigest);
        Long newUploadOffset = storage.write(resourceId, digestInputStream, uploadOffset);
        if (!MessageDigest.isEqual(expectedChecksum, messageDigest.digest())) {
            storage.rollback(resourceId, uploadOffset);
            throw new ChecksumMismatchException("checksum mismatch");
        }
        tracker.patch(resourceId, newUploadOffset);
        return newUploadOffset;
    }

    private void terminationUploadResource(String resourceId) {
        UploadResource uploadResource = tracker.head(resourceId);
        if (Objects.nonNull(uploadResource)) {
            tracker.remove(resourceId);
            storage.remove(resourceId);
        }
        invokeListeners(postTerminateListeners, new PostTerminateEvent(uploadResource));
    }

    /**
     * Register a listener invoked asynchronously after a new upload resource is created.
     *
     * @param listener event consumer
     */
    public void onPostCreate(Consumer<PostCreateEvent> listener) {
        if (listener != null) {
            this.postCreateListeners.add(listener);
        }
    }

    /**
     * Register a listener invoked asynchronously after an upload finishes completely.
     *
     * @param listener event consumer
     */
    public void onPostComplete(Consumer<PostCompleteEvent> listener) {
        if (listener != null) {
            this.postCompleteListeners.add(listener);
        }
    }

    /**
     * Register a listener invoked asynchronously after an upload is terminated.
     *
     * @param listener event consumer
     */
    public void onPostTerminate(Consumer<PostTerminateEvent> listener) {
        if (listener != null) {
            this.postTerminateListeners.add(listener);
        }
    }

    /**
     * Register reflective method-based callbacks (used by framework integrations such as Spring Boot Starters).
     *
     * @param postCreate    callbacks for {@link PostCreateEvent}
     * @param postFinish    callbacks for {@link PostCompleteEvent}
     * @param postTerminate callbacks for {@link PostTerminateEvent}
     */
    public void registerCallBack(List<TuskottEventCallback> postCreate, List<TuskottEventCallback> postFinish,
                                 List<TuskottEventCallback> postTerminate) {
        if (postCreate != null) {
            for (TuskottEventCallback callback : postCreate) {
                onPostCreate(event -> invokeReflectiveCallback(callback, event));
            }
        }
        if (postFinish != null) {
            for (TuskottEventCallback callback : postFinish) {
                onPostComplete(event -> invokeReflectiveCallback(callback, event));
            }
        }
        if (postTerminate != null) {
            for (TuskottEventCallback callback : postTerminate) {
                onPostTerminate(event -> invokeReflectiveCallback(callback, event));
            }
        }
    }

    private void invokeReflectiveCallback(TuskottEventCallback callback, Object event) {
        try {
            callback.method().invoke(callback.bean(), event);
        } catch (Exception ignored) {
        }
    }

    private <E> void invokeListeners(List<Consumer<E>> listeners, E event) {
        for (Consumer<E> listener : listeners) {
            CompletableFuture.runAsync(() -> {
                try {
                    listener.accept(event);
                } catch (Exception ignored) {
                }
            });
        }
    }

    static String buildUploadLocation(String baseUri, String resourceId) {
        return buildUploadLocation(baseUri, resourceId, Collections.emptyList());
    }

    static String buildUploadLocation(String baseUri, String resourceId, Collection<String> allowedHosts) {
        String resolved = resolveUploadLocation(baseUri, resourceId, allowedHosts);
        if (resolved != null) {
            return resolved;
        }
        return "/" + resourceId;
    }

    static String buildSafeRelativeLocation(String requestUri, String resourceId) {
        if (!hasText(requestUri) || containsControlCharacters(requestUri)) {
            return "/" + resourceId;
        }
        try {
            URI uri = URI.create(requestUri.trim());
            if (uri.getScheme() == null && uri.getRawAuthority() != null) {
                return "/" + resourceId;
            }
            return normalizeRelativePath(uri.getRawPath()) + "/" + resourceId;
        } catch (IllegalArgumentException e) {
            return "/" + resourceId;
        }
    }

    private static String resolveUploadLocation(String rawBaseUri, String resourceId, Collection<String> allowedHosts) {
        if (!hasText(rawBaseUri) || containsControlCharacters(rawBaseUri)) {
            return null;
        }
        String trimmed = rawBaseUri.trim();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            return null;
        }

        String scheme = uri.getScheme();
        if (scheme != null) {
            String normalizedScheme;
            if ("https".equalsIgnoreCase(scheme)) {
                normalizedScheme = "https";
            } else if ("http".equalsIgnoreCase(scheme)) {
                normalizedScheme = "http";
            } else {
                return null;
            }
            if (uri.getRawUserInfo() != null || !hasText(uri.getHost())) {
                return null;
            }
            String normalizedPath = normalizeRelativePath(uri.getRawPath());
            String matchedHost = matchAllowedHost(uri.getHost(), uri.getPort(), allowedHosts);
            if (matchedHost != null) {
                return normalizedScheme + "://" + matchedHost + normalizedPath + "/" + resourceId;
            }
            // Untrusted or unconfigured host: strip origin and emit safe relative path only.
            return normalizedPath + "/" + resourceId;
        }

        // Reject protocol-relative URIs such as //evil.com/tus/files
        if (uri.getRawAuthority() != null) {
            return null;
        }
        return normalizeRelativePath(uri.getRawPath()) + "/" + resourceId;
    }

    private static String matchAllowedHost(String host, int port, Collection<String> allowedHosts) {
        if (allowedHosts == null || allowedHosts.isEmpty() || !hasText(host)) {
            return null;
        }
        String hostWithPort = port > 0 && port <= 65535 ? host + ":" + port : host;
        for (String candidate : allowedHosts) {
            if (!hasText(candidate)) {
                continue;
            }
            String trimmed = candidate.trim();
            if (trimmed.equalsIgnoreCase(hostWithPort)) {
                return trimmed;
            }
            if (trimmed.equalsIgnoreCase(host)) {
                return port > 0 && port <= 65535 ? trimmed + ":" + port : trimmed;
            }
        }
        return null;
    }

    private static String normalizeRelativePath(String rawPath) {
        if (!hasText(rawPath)) {
            return "";
        }
        String path = rawPath.trim();
        // Collapse leading slashes so the result can never become a protocol-relative URI (//host)
        int start = 0;
        while (start < path.length() && path.charAt(start) == '/') {
            start++;
        }
        path = path.substring(start);
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        if (path.isEmpty()) {
            return "";
        }
        return "/" + path;
    }

    private static boolean containsControlCharacters(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x1F || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    public UploadResourceTracker getTracker() {
        return tracker;
    }

    public Storage getStorage() {
        return storage;
    }

    public LockProvider getLockProvider() {
        return lockProvider;
    }
}
