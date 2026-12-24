package cc.ddrpa.tuskott.core.storage;

import cc.ddrpa.tuskott.core.exception.BlobAccessException;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/**
 * 暂存获取到的数据
 */
public interface Storage {

    /**
     * 创建一个文件块
     *
     * @param resourceId 文件块 ID
     * @throws BlobAccessException 存储访问异常
     * @throws IOException         I/O 异常
     */
    void create(String resourceId) throws BlobAccessException, IOException;

    /**
     * 从指定偏移量开始写入数据到指定的文件块
     *
     * @param resourceId   文件块 ID
     * @param inputStream  输入流
     * @param uploadOffset 写入偏移量
     * @return 写入完成后的总偏移量
     * @throws BlobAccessException 存储访问异常
     * @throws IOException         I/O 异常
     */
    Long write(String resourceId, InputStream inputStream, Long uploadOffset)
            throws BlobAccessException, IOException;

    /**
     * 批量移除文件块
     *
     * @param resourceIds 文件块 ID 列表
     */
    void remove(List<String> resourceIds);

    /**
     * 移除文件块
     *
     * @param resourceId 文件块 ID
     */
    void remove(String resourceId);

    /**
     * 返回 InputStream 以便流式读取数据
     *
     * @param resourceId 文件块 ID
     * @return 文件内容输入流
     * @throws IOException         I/O 异常
     * @throws BlobAccessException 存储访问异常
     */
    InputStream streaming(String resourceId) throws IOException, BlobAccessException;

    /**
     * 将上传进度回退到指定位置
     *
     * @param resourceId 文件块 ID
     * @param offset     回退目标偏移量
     */
    default void rollback(String resourceId, Long offset) {
    }
}
