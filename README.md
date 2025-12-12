# tuskott: A Spring Boot Starter that bring tus support

tuskott 是一个为 Spring Boot 应用提供 [TUS 协议](https://tus.io/protocols/resumable-upload) 支持的 Starter。tus 是一个基于 HTTP 的可恢复文件上传开放协议。

当前版本：`0.0.4`

```xml
<dependency>
  <groupId>cc.ddrpa.tuskott</groupId>
  <artifactId>tuskott-spring-boot-starter</artifactId>
  <version>0.0.4</version>
</dependency>
```

## 协议支持

tuskott 实现了 [TUS 协议](https://tus.io/protocols/resumable-upload) 1.0.0 版本的核心功能及部分扩展：

- 核心协议
    - [x] 查询上传进度
    - [x] 断点续传
- 扩展功能
    - [x] 创建上传计划
    - [x] 创建时即开始上传
    - [x] 终止上传
    - [ ] 分片上传与文件合并
    - [x] 文件校验（MD5/SHA-1/SHA-256）
    - [x] 过期
- 未在 tus 协议中约定的内容
    - [x] 基于 RFC 7807 的错误响应

## 设计概述

### 架构

tuskott 采用可插拔的组件化设计，核心处理逻辑由 `TuskottProcessor` 实现，依赖三个可替换的组件：

- **UploadResourceTracker** - 管理上传资源的元数据（ID、进度、过期时间等）
- **LockProvider** - 提供并发控制，防止同一资源被并行写入
- **Storage** - 负责实际的文件数据存储

### 请求处理流程

1. 客户端发送 POST 请求创建上传资源，服务端返回资源 URL
2. 客户端通过 PATCH 请求分片上传数据
3. 若上传中断，客户端发送 HEAD 请求获取当前进度
4. 客户端从断点继续 PATCH 上传
5. 上传完成后触发 `PostCompleteEvent` 事件

### 端点注册

tuskott 在应用启动时通过 `RequestMappingHandlerMapping` 动态注册 HTTP 端点，无需手动编写 Controller。默认端点路径为 `/tus/files`，可通过 `tuskott.base-path` 配置修改。

注册的端点包括：

| 方法 | 路径 | 功能 |
|------|------|------|
| OPTIONS | `/tus/files` | 获取服务端配置信息 |
| POST | `/tus/files` | 创建上传资源 |
| HEAD | `/tus/files/{resource}` | 查询上传进度 |
| PATCH | `/tus/files/{resource}` | 上传数据 |
| DELETE | `/tus/files/{resource}` | 终止上传 |

## 配置

在 `application.yaml` 中配置 tuskott：

```yaml
tuskott:
  # 端点基础路径
  base-path: /tus
  # 单文件最大体积（字节），默认 1GB
  max-upload-length: 1073741824
  # 单次请求最大数据量（字节），默认 50MB
  max-chunk-size: 52428800

  # 反向代理配置
  behind-proxy:
    enable: false
    # 从此请求头获取原始请求 URI
    header: 'X-Original-Request-Uri'

  # 协议扩展开关
  extension:
    enable-creation: true
    enable-termination: true

  # 上传资源追踪器
  tracker:
    provider: 'cc.ddrpa.tuskott.tus.resource.InMemoryUploadResourceTracker'
    config: {}

  # 锁提供者
  lock:
    provider: 'cc.ddrpa.tuskott.tus.lock.InMemoryLockProvider'
    config: {}

  # 存储后端
  storage:
    provider: 'cc.ddrpa.tuskott.tus.storage.LocalDiskStorage'
    config:
      dir: 'uploads'
```

### 反向代理配置

当应用部署在 Nginx 等反向代理后时，需启用 `behind-proxy` 配置。tuskott 将从指定的请求头中读取原始请求 URI，用于生成正确的 `Location` 响应头。

Nginx 配置示例：

```nginx
location /tus/ {
    proxy_pass http://backend:8080/tus/;
    proxy_set_header X-Original-Request-Uri $request_uri;
}
```

## 组件

tuskott 提供了默认的内存实现，适用于单机部署测试场景。生产环境中可根据需要替换为持久化或分布式实现。

### UploadResourceTracker

管理上传资源的生命周期，接口定义：

```java
public interface UploadResourceTracker {
    // 创建上传资源
    UploadResource create(String resourceId, Long uploadLength, String metadata);
    // 更新上传进度
    UploadResource patch(String resourceId, long newUploadOffset);
    // 查询上传状态
    UploadResource head(String resourceId);
    // 更新文件大小（用于 defer-length）
    UploadResource updateUploadLength(String resourceId, Long uploadLength);
    // 过滤资源
    Stream<UploadResource> filter(Predicate<UploadResource> predicate);
    // 删除资源
    void remove(String resourceId);
    void remove(List<String> resourceIds);
}
```

默认实现 `InMemoryUploadResourceTracker` 使用 `ConcurrentHashMap` 存储数据，不提供持久化。应用重启后所有上传状态将丢失。

**注意**：默认实现不包含自动清理机制。需通过定时任务调用 `filter()` 方法清理过期资源：

```java
@Scheduled(fixedRate = 3600000) // 每小时执行
public void cleanupExpiredUploads() {
    LocalDateTime now = LocalDateTime.now();
    List<String> expiredIds = tracker.filter(r -> r.getExpireTime().isBefore(now))
        .map(UploadResource::getId)
        .toList();
    tracker.remove(expiredIds);
    storage.remove(expiredIds);
}
```

### LockProvider

提供资源级别的并发控制，防止同一上传资源被多个请求同时写入：

```java
public interface LockProvider {
    // 尝试获取锁，成功返回 true
    boolean acquire(String id);
    // 释放锁
    void release(String id);
}
```

默认实现 `InMemoryLockProvider` 使用 `ConcurrentSkipListSet` 管理锁状态。分布式部署时应替换为基于 Redis 或数据库的实现。

### Storage

负责文件数据的实际存储：

```java
public interface Storage {
    // 创建存储空间
    void create(String resourceId) throws BlobAccessException, IOException;
    // 写入数据，返回新的偏移量
    Long write(String resourceId, InputStream inputStream, Long uploadOffset)
        throws BlobAccessException, IOException;
    // 删除文件
    void remove(String resourceId);
    void remove(List<String> resourceIds);
    // 获取文件输入流
    InputStream streaming(String resourceId) throws IOException, BlobAccessException;
    // 回滚到指定偏移量（校验失败时使用）
    default void rollback(String resourceId, Long offset) {}
}
```

默认实现 `LocalDiskStorage` 将文件存储在本地文件系统。通过 `config.dir` 指定存储目录。

### 自定义组件

有两种方式替换默认组件：

**方式一：通过配置文件指定实现类**

```yaml
tuskott:
  storage:
    provider: 'com.example.S3Storage'
    config:
      bucket: 'my-bucket'
      region: 'us-east-1'
```

实现类必须提供接受 `Map<String, Object>` 参数的构造函数：

```java
public class S3Storage implements Storage {
    public S3Storage(Map<String, Object> config) {
        String bucket = (String) config.get("bucket");
        // 初始化 S3 客户端
    }
    // 实现接口方法...
}
```

**方式二：注册 Spring Bean**

直接将实现类注册为 Spring Bean，tuskott 会优先使用：

```java
@Configuration
public class StorageConfig {
    @Bean
    public Storage storage() {
        return new S3Storage(...);
    }
}
```

## 事件回调

tuskott 提供三个生命周期事件，通过注解标记回调方法：

| 注解 | 事件类型 | 触发时机 |
|------|----------|----------|
| `@PostCreate` | `PostCreateEvent` | 上传资源创建后 |
| `@PostComplete` | `PostCompleteEvent` | 文件上传完成后 |
| `@PostTerminate` | `PostTerminateEvent` | 上传终止后 |

回调方法必须满足以下条件：
- 所在类标注 `@Component`
- 方法接受对应事件类型的单一参数
- 方法标注对应的事件注解

回调在独立线程中异步执行，不会阻塞上传响应。

### 示例：上传完成后转存文件

```java
@Component
public class UploadEventHandler {

    private final TuskottProcessor tuskottProcessor;

    public UploadEventHandler(TuskottProcessor tuskottProcessor) {
        this.tuskottProcessor = tuskottProcessor;
    }

    @PostComplete
    public void onUploadComplete(PostCompleteEvent event) {
        UploadResource resource = event.getUploadResource();
        Map<String, String> metadata = resource.getMetadata();
        String filename = metadata.get("filename");

        Path targetPath = Path.of("/data/uploads", filename);
        try (InputStream in = tuskottProcessor.getStorage().streaming(resource.getId());
             OutputStream out = Files.newOutputStream(targetPath)) {
            in.transferTo(out);
        } catch (IOException e) {
            // 处理异常
        }
    }
}
```

### 示例：记录上传日志

```java
@Component
public class UploadLogger {

    private static final Logger log = LoggerFactory.getLogger(UploadLogger.class);

    @PostCreate
    public void logCreate(PostCreateEvent event) {
        UploadResource r = event.getUploadResource();
        log.info("Upload created: id={}, length={}", r.getId(), r.getUploadLength());
    }

    @PostComplete
    public void logComplete(PostCompleteEvent event) {
        UploadResource r = event.getUploadResource();
        log.info("Upload completed: id={}", r.getId());
    }

    @PostTerminate
    public void logTerminate(PostTerminateEvent event) {
        UploadResource r = event.getUploadResource();
        log.info("Upload terminated: id={}", r.getId());
    }
}
```

## 客户端集成

### JavaScript (tus-js-client)

```javascript
import * as tus from 'tus-js-client';

const file = document.getElementById('fileInput').files[0];

const upload = new tus.Upload(file, {
    endpoint: '/tus/files',
    retryDelays: [0, 1000, 3000, 5000],
    chunkSize: 5 * 1024 * 1024, // 5MB
    metadata: {
        filename: file.name,
        filetype: file.type
    },
    onError: (error) => {
        console.error('Upload failed:', error);
    },
    onProgress: (bytesUploaded, bytesTotal) => {
        const percentage = (bytesUploaded / bytesTotal * 100).toFixed(2);
        console.log(`${percentage}%`);
    },
    onSuccess: () => {
        console.log('Upload complete');
    }
});

upload.start();
```

### cURL

创建上传资源：

```bash
curl -X POST http://localhost:8080/tus/files \
  -H "Tus-Resumable: 1.0.0" \
  -H "Upload-Length: 1048576" \
  -H "Upload-Metadata: filename $(echo -n 'test.txt' | base64)"
```

上传数据：

```bash
curl -X PATCH http://localhost:8080/tus/files/{resource-id} \
  -H "Tus-Resumable: 1.0.0" \
  -H "Upload-Offset: 0" \
  -H "Content-Type: application/offset+octet-stream" \
  --data-binary @test.txt
```

查询进度：

```bash
curl -I http://localhost:8080/tus/files/{resource-id} \
  -H "Tus-Resumable: 1.0.0"
```

## 服务端主动创建上传

除了响应客户端请求，也可在服务端主动创建上传资源：

```java
@Service
public class UploadService {

    private final TuskottProcessor tuskottProcessor;

    public UploadService(TuskottProcessor tuskottProcessor) {
        this.tuskottProcessor = tuskottProcessor;
    }

    public String createUploadSlot(String filename, String userId) throws Exception {
        // metadata 格式: key base64value,key base64value
        String metadata = String.format("filename %s,userId %s",
            Base64.getEncoder().encodeToString(filename.getBytes()),
            Base64.getEncoder().encodeToString(userId.getBytes()));

        UploadResource resource = tuskottProcessor.createUploadResourceOnServerSide(metadata);
        return resource.getId();
    }
}
```

此方式创建的资源不会触发 `PostCreateEvent`。

## 许可证

Apache License 2.0
