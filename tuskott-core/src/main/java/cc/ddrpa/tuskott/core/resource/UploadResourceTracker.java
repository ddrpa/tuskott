package cc.ddrpa.tuskott.core.resource;

import jakarta.annotation.Nullable;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * 在上传期间保存状态
 */
public interface UploadResourceTracker {

    /**
     * 创建上传
     *
     * @param resourceId   resourceId
     * @param uploadLength 上传长度，{@code null} 表示延迟指定
     * @param metadata     元数据
     * @return 创建的上传资源
     */
    UploadResource create(String resourceId, @Nullable Long uploadLength, @Nullable String metadata);

    /**
     * 更新上传进度
     *
     * @param resourceId      resourceId
     * @param newUploadOffset 新的上传进度
     * @return 更新后的上传资源
     */
    UploadResource patch(String resourceId, long newUploadOffset);

    /**
     * 获取上传状态
     *
     * @param resourceId resourceId
     * @return 上传资源，不存在时返回 {@code null}
     */
    UploadResource head(String resourceId);

    /**
     * 更新上传数据长度
     *
     * @param resourceId   resourceId
     * @param uploadLength 上传总长度
     * @return 更新后的上传资源
     */
    UploadResource updateUploadLength(String resourceId, Long uploadLength);

    /**
     * 返回一个过滤后的流
     *
     * @param predicate 过滤条件
     * @return 符合条件的上传资源流
     */
    Stream<UploadResource> filter(Predicate<UploadResource> predicate);

    /**
     * 删除上传资源
     *
     * @param resourceId resourceId
     */
    void remove(String resourceId);

    /**
     * 批量删除上传资源
     *
     * @param resourceIds resourceId 列表
     */
    void remove(List<String> resourceIds);

    /**
     * 根据 checksum 查找上传资源
     *
     * @param checksum 校验和
     * @return 匹配的上传资源
     */
    default Optional<UploadResource> findByChecksum(String checksum) {
        return Optional.empty();
    }
}
