# tuskott: A Spring Boot Starter that brings tus support

> 一个轻量、可插拔的 Spring Boot Starter，为应用提供 [TUS 协议](https://tus.io/protocols/resumable-upload) 1.0.0 可恢复文件上传支持。

`tuskott` 是一个基于 HTTP 的可恢复文件上传（Resumable Upload）开源协议实现。自 `0.1.0` 起，Starter 采用标准 Jakarta `HttpServlet` + `ServletRegistrationBean` 注册端点，**不再依赖或传递引入** `spring-boot-starter-web`、`spring-webmvc`、Tomcat 或 Jackson，避免对宿主应用的 Web 容器与依赖树造成污染。

---

## 特性与协议支持

| 类别 | 特性 / 扩展 | 状态 | 说明 |
|------|------------|------|------|
| **核心协议** | 查询上传进度（`HEAD`） | ✅ 支持 | 返回当前 `Upload-Offset`、`Upload-Length`、`Upload-Expires` |
| **核心协议** | 断点续传（`PATCH`） | ✅ 支持 | 基于偏移量校验与单分片上限保护（`max-chunk-size`） |
| **协议扩展** | `creation` | ✅ 支持 | 可通过 `tuskott.extension.enable-creation` 开关 |
| **协议扩展** | `creation-defer-length` | ✅ 支持 | 允许在首个 `PATCH` 请求中再声明 `Upload-Length` |
| **协议扩展** | `expiration` | ✅ 支持 | 响应头返回 `Upload-Expires`（默认有效期 24 小时） |
| **协议扩展** | `termination` | ✅ 支持 | 可通过 `tuskott.extension.enable-termination` 开关 |
| **协议扩展** | `checksum` | ✅ 支持 | 支持 `sha1`、`sha256`、`md5` 分片校验 |
| **协议扩展** | `creation-with-upload` | 🚧 部分实现 | `create` 处理逻辑已支持随 `POST` 携带数据，但尚未在 `Tus-Extension` 头中声明 |
| **协议扩展** | `concatenation` | ❌ 未支持 | 分片上传与文件合并暂未实现 |
| **工程特性** | RFC 7807 错误响应 | ✅ 支持 | 错误信息统一返回 `application/problem+json` |
| **工程特性** | 零 Web 容器传递依赖 | ✅ 支持 | 仅传递 `commons-io` 与 `spring-boot-autoconfigure` |

---

## 环境要求与快速开始

### 环境要求

- **Java**：17 及以上
- **Spring Boot**：3.x（编译基线 `3.5.16`）
- **Servlet 容器**：Jakarta Servlet 6.0+（由宿主应用自行提供，例如 Tomcat、Undertow 或 Jetty）

### 1. 引入依赖

在 `pom.xml` 中添加 Starter 依赖：

```xml
<dependency>
    <groupId>cc.ddrpa.tuskott</groupId>
    <artifactId>tuskott-spring-boot-starter</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

> [!IMPORTANT]
> 自 `0.1.0` 起，本 Starter 不再传递引入 `spring-boot-starter-web`、`spring-webmvc`、Tomcat、Jackson 或 Logback。集成项目需自行提供 Spring Boot Servlet Web 运行环境（例如 `spring-boot-starter-web` 搭配 Tomcat / Undertow / Jetty）。详见「[0.1.0 变更与集成注意事项](#010-变更与集成注意事项)」。

### 2. 最小配置

如果是本地直连调试（不经 Nginx 等反向代理），请在 `application.yaml` 中显式关闭 `behind-proxy`（默认值为 `true`）：

```yaml
tuskott:
  base-path: /tus
  behind-proxy:
    enable: false
  storage:
    config:
      dir: uploads
```

启动应用后，TUS 端点将自动注册在 `/tus/files` 和 `/tus/files/*`，无需手动编写 Controller。

---

## 架构与请求流程

### 核心组件

`tuskott` 采用可插拔组件化设计，核心协议处理逻辑由 `TuskottProcessor` 承担，依赖三个可替换的扩展点：

- **`UploadResourceTracker`**：管理上传资源元数据（ID、长度、进度、过期时间等）
- **`LockProvider`**：提供资源级并发控制，防止同一上传资源被并行写入
- **`Storage`**：负责实际文件分片的持久化读写

### 请求流程

```mermaid
sequenceDiagram
    participant C as Client (tus-js-client / cURL)
    participant S as TuskottServlet
    participant P as TuskottProcessor
    participant T as UploadResourceTracker
    participant St as Storage

    C->>S: OPTIONS /tus/files
    S->>P: options()
    P-->>C: 204 No Content (Tus-Version, Tus-Extension, Tus-Max-Size)

    C->>S: POST /tus/files (Upload-Length, Upload-Metadata)
    S->>P: create()
    P->>T: create(resourceId, length, metadata)
    P->>St: create(resourceId)
    P-->>C: 201 Created (Location: .../files/{resourceId})
    Note right of P: 异步触发 @PostCreate

    C->>S: PATCH /tus/files/{resourceId} (Upload-Offset: 0)
    S->>P: patch(resourceId)
    P->>St: write(resourceId, stream, offset)
    P->>T: patch(resourceId, newOffset)
    P-->>C: 204 No Content (Upload-Offset: newOffset)

    opt 上传中断后查询进度
        C->>S: HEAD /tus/files/{resourceId}
        S->>P: head(resourceId)
        P-->>C: 204 No Content (Upload-Offset, Upload-Length, Upload-Expires)
    end

    Note right of P: 当 offset == length 时异步触发 @PostComplete
```

### 动态注册端点

`tuskott` 在应用启动时通过 `ServletRegistrationBean` 注册 `TuskottServlet`，映射 `{basePath}/files` 与 `{basePath}/files/*`：

| HTTP 方法 | 路径 | 说明 | 开关条件 |
|-----------|------|------|----------|
| `OPTIONS` | `{basePath}/files` | 获取服务端协议版本、扩展与大小限制 | 始终启用 |
| `POST` | `{basePath}/files` | 创建上传资源（可携带初始数据） | `tuskott.extension.enable-creation`（默认 `true`） |
| `HEAD` | `{basePath}/files/{resource}` | 查询上传进度与过期时间 | 始终启用 |
| `PATCH` | `{basePath}/files/{resource}` | 上传/续传分片数据 | 始终启用 |
| `DELETE` | `{basePath}/files/{resource}` | 终止上传并清理资源 | `tuskott.extension.enable-termination`（默认 `true`） |

当端点收到未允许的 HTTP 方法或扩展开关被关闭时，返回 `405 Method Not Allowed` 及对应的 `Allow` 响应头；包含多级子路径（如 `/files/id/extra`）时返回 `404 Not Found`。

---

## 0.1.0 变更与集成注意事项

> [!WARNING]
> 自 **`0.1.0`** 起，端点注册方式由 Spring MVC `RequestMappingHandlerMapping` 重构为标准 Jakarta `HttpServlet`（`TuskottServlet`），并移除了对 `spring-boot-starter-web` 与 `spring-webmvc` 的依赖。从 `0.0.x` 升级或新集成时请务必关注以下行为变化：

1. **依赖收敛**：本 Starter 仅对外传递 `commons-io` 与 `spring-boot-autoconfigure`，不再传递引入 Tomcat、Jackson、Logback 或 `spring-boot-configuration-processor`。宿主项目需自行提供 Servlet Web 容器及 SLF4J 日志实现（标准 Spring Boot Web 应用默认已包含）。
2. **不经过 Spring MVC `DispatcherServlet`**：
   - **鉴权与安全**：基于 Servlet `Filter` 的机制（如 Spring Security `SecurityFilterChain`、自定义 `OncePerRequestFilter`）以及网关/反向代理鉴权**正常生效**；基于 Spring MVC `HandlerInterceptor`（`WebMvcConfigurer.addInterceptors`）的拦截器**不会拦截** TUS 端点，如有依赖请迁移至 Servlet `Filter`。
   - **跨域（CORS）**：基于 Servlet `CorsFilter`、Spring Security `.cors(...)` 或反向代理（Nginx）的配置**正常生效**；仅通过 `WebMvcConfigurer.addCorsMappings` 配置的规则**不会生效**。
   - **全局异常处理**：不会进入 `@ControllerAdvice` / `@ExceptionHandler`，协议级错误由 `TuskottProcessor` 按 RFC 7807（`application/problem+json`）直接输出。
   - **路径前缀**：TUS 端点挂载在 `server.servlet.context-path + tuskott.base-path + /files` 下，**不受** `spring.mvc.servlet.path` 配置影响。
3. **自定义 Servlet 注册**：如需调整加载顺序、异步支持等注册参数，可自行声明名为 `tuskottServletRegistration` 的 `ServletRegistrationBean<TuskottServlet>` Bean 覆盖默认注册。

---

## 配置参考

### 完整 `application.yaml` 示例

```yaml
tuskott:
  # 端点基础路径
  base-path: /tus
  # 单文件最大体积（字节），默认 1GB
  max-upload-length: 1073741824
  # 单次请求最大数据量（字节），默认 50MB
  max-chunk-size: 52428800

  # 反向代理配置（源码默认 enable: true）
  behind-proxy:
    enable: true
    # 从此请求头获取原始请求 URI，用于构造 Location 响应头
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

### 配置项速查表

| 属性 | 类型 | 默认值 | 说明 |
|------|------|--------|------|
| `tuskott.base-path` | `String` | `/tus` | 端点基础路径（自动规范化首尾 `/`） |
| `tuskott.max-upload-length` | `long` | `1073741824` (1 GiB) | 单文件允许的最大字节数 |
| `tuskott.max-chunk-size` | `long` | `52428800` (50 MiB) | 单次 `PATCH` 请求允许写入的最大字节数 |
| `tuskott.behind-proxy.enable` | `boolean` | `true` | 是否从代理请求头读取原始 URI 生成 `Location` 响应头 |
| `tuskott.behind-proxy.header` | `String` | `X-Original-Request-Uri` | 反向代理传递原始请求 URI 的请求头名称 |
| `tuskott.extension.enable-creation` | `boolean` | `true` | 是否启用 `creation` 扩展（`POST /files`） |
| `tuskott.extension.enable-termination` | `boolean` | `true` | 是否启用 `termination` 扩展（`DELETE /files/{id}`） |
| `tuskott.tracker.provider` | `String` | `cc.ddrpa.tuskott.tus.resource.InMemoryUploadResourceTracker` | `UploadResourceTracker` 实现类全限定名 |
| `tuskott.tracker.config` | `Map<String, Object>` | `{}` | 传给 `tracker` 构造函数的配置参数 |
| `tuskott.lock.provider` | `String` | `cc.ddrpa.tuskott.tus.lock.InMemoryLockProvider` | `LockProvider` 实现类全限定名 |
| `tuskott.lock.config` | `Map<String, Object>` | `{}` | 传给 `lock` 构造函数的配置参数 |
| `tuskott.storage.provider` | `String` | `cc.ddrpa.tuskott.tus.storage.LocalDiskStorage` | `Storage` 实现类全限定名 |
| `tuskott.storage.config` | `Map<String, Object>` | `{}` | 传给 `storage` 构造函数的配置参数（`LocalDiskStorage` 支持 `dir`，默认 `uploads`） |

### 反向代理配置（Nginx）

当应用部署在 Nginx 等反向代理之后时，请确保透传 `X-Original-Request-Uri`（并建议关闭请求体缓冲以降低大文件上传延迟）：

```nginx
location /tus/ {
    proxy_pass http://backend:8080/tus/;
    proxy_http_version 1.1;
    proxy_set_header Host $http_host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_set_header X-Original-Request-Uri $scheme://$http_host$request_uri;
    proxy_request_buffering off;
}
```

---

## 可插拔组件与自定义扩展

默认提供的内存实现仅适用于单机测试与开发场景；生产环境建议按需替换为持久化或分布式实现。

### `UploadResourceTracker`

管理上传资源的生命周期：

```java
public interface UploadResourceTracker {
    UploadResource create(String resourceId, @Nullable Long uploadLength, @Nullable String metadata);
    UploadResource patch(String resourceId, long newUploadOffset);
    UploadResource head(String resourceId);
    UploadResource updateUploadLength(String resourceId, Long uploadLength);
    Stream<UploadResource> filter(Predicate<UploadResource> predicate);
    void remove(String resourceId);
    void remove(List<String> resourceIds);
    default Optional<UploadResource> findByChecksum(String checksum) {
        return Optional.empty();
    }
}
```

默认实现 `InMemoryUploadResourceTracker` 基于 `ConcurrentHashMap`，应用重启后状态丢失，且**不包含自动过期清理**。建议配置定时任务定期清理过期资源与临时文件：

```java
@Scheduled(fixedRate = 3600000) // 每小时执行
public void cleanupExpiredUploads() {
    LocalDateTime now = LocalDateTime.now();
    List<String> expiredIds = tuskottProcessor.getTracker()
        .filter(r -> r.getExpireTime().isBefore(now))
        .map(UploadResource::getId)
        .toList();
    if (!expiredIds.isEmpty()) {
        tuskottProcessor.getTracker().remove(expiredIds);
        tuskottProcessor.getStorage().remove(expiredIds);
    }
}
```

### `LockProvider`

提供资源级并发控制，防止同一上传资源被多个请求同时写入：

```java
public interface LockProvider {
    boolean acquire(String id);
    void release(String id);
}
```

分布式部署或需要严格并发保护的生产环境，请替换为基于 Redis 或数据库的自定义实现。

### `Storage`

负责实际文件数据的存储：

```java
public interface Storage {
    void create(String resourceId) throws BlobAccessException, IOException;
    Long write(String resourceId, InputStream inputStream, Long uploadOffset)
        throws BlobAccessException, IOException;
    void remove(String resourceId);
    void remove(List<String> resourceIds);
    InputStream streaming(String resourceId) throws IOException, BlobAccessException;
    default void rollback(String resourceId, Long offset) {}
}
```

默认实现 `LocalDiskStorage` 将文件写入本地磁盘，可通过 `tuskott.storage.config.dir` 指定目录（默认 `uploads`）。

### 替换默认组件

支持以下两种方式，**Spring Bean 方式优先级更高**：

**方式一：注册 Spring Bean（推荐）**

```java
@Configuration
public class TuskottCustomConfig {

    @Bean
    public Storage storage() {
        return new S3Storage(/* ... */);
    }
}
```

**方式二：通过配置文件指定实现类**

实现类需提供接收 `Map<String, Object>` 参数的公共构造函数：

```yaml
tuskott:
  storage:
    provider: 'com.example.S3Storage'
    config:
      bucket: 'my-bucket'
      region: 'us-east-1'
```

```java
public class S3Storage implements Storage {
    public S3Storage(Map<String, Object> config) {
        String bucket = (String) config.get("bucket");
        // 初始化客户端...
    }
    // 实现接口方法...
}
```

---

## 生命周期事件回调

`tuskott` 提供三个生命周期事件注解，用于在关键节点执行异步业务逻辑：

| 注解 | 事件类型 | 触发时机 |
|------|----------|----------|
| `@PostCreate` | `PostCreateEvent` | 上传资源创建完成后 |
| `@PostComplete` | `PostCompleteEvent` | 文件全部数据上传完成后 |
| `@PostTerminate` | `PostTerminateEvent` | 上传被终止后 |

回调方法约束：
- 所在类须标注 `@Component`
- 方法标注对应的事件注解
- 方法仅接收对应事件类型的单一参数

> 回调通过 `CompletableFuture.runAsync(...)` 在独立线程中异步执行，不会阻塞 HTTP 响应。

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
        String filename = resource.getMetadata().getOrDefault("filename", resource.getId());
        Path targetPath = Path.of("/data/uploads", filename);

        try (InputStream in = tuskottProcessor.getStorage().streaming(resource.getId());
             OutputStream out = Files.newOutputStream(targetPath)) {
            in.transferTo(out);
            tuskottProcessor.getStorage().remove(resource.getId());
        } catch (Exception e) {
            // 记录异常或交由过期任务清理
        }
    }
}
```

---

## 客户端集成

### JavaScript（[tus-js-client](https://github.com/tus/tus-js-client)）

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
    onError: (error) => console.error('Upload failed:', error),
    onProgress: (bytesUploaded, bytesTotal) => {
        console.log(`${((bytesUploaded / bytesTotal) * 100).toFixed(2)}%`);
    },
    onSuccess: () => console.log('Upload complete')
});

upload.start();
```

### cURL

```bash
# 1. 创建上传资源
curl -i -X POST http://localhost:8080/tus/files \
  -H "Tus-Resumable: 1.0.0" \
  -H "Upload-Length: $(wc -c < test.txt)" \
  -H "Upload-Metadata: filename $(printf 'test.txt' | base64)"

# 2. 上传数据
curl -i -X PATCH http://localhost:8080/tus/files/{resource-id} \
  -H "Tus-Resumable: 1.0.0" \
  -H "Upload-Offset: 0" \
  -H "Content-Type: application/offset+octet-stream" \
  --data-binary @test.txt

# 3. 查询上传进度
curl -I http://localhost:8080/tus/files/{resource-id} \
  -H "Tus-Resumable: 1.0.0"

# 4. 终止上传
curl -i -X DELETE http://localhost:8080/tus/files/{resource-id} \
  -H "Tus-Resumable: 1.0.0" \
  -H "Content-Type: application/offset+octet-stream"
```

---

## 服务端主动创建上传

除了由客户端发起 `POST` 创建外，也可在服务端主动预创建上传槽位（此方式不会触发 `PostCreateEvent`）：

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
            Base64.getEncoder().encodeToString(filename.getBytes(StandardCharsets.UTF_8)),
            Base64.getEncoder().encodeToString(userId.getBytes(StandardCharsets.UTF_8)));

        UploadResource resource = tuskottProcessor.createUploadResourceOnServerSide(metadata);
        return resource.getId();
    }
}
```

---

## 本地开发与构建

```bash
# 运行单元测试并打包（跳过 GPG 签名）
./mvnw clean test package -Dgpg.skip=true

# 查看依赖树
./mvnw dependency:tree
```

> 若本地网络需要使用镜像仓库，可附加 `-s settings.xml` 参数。

---

## 参与贡献

欢迎通过 [GitHub Issues](https://github.com/ddrpa/tuskott/issues) 提交缺陷报告或功能建议，或直接发起 Pull Request。提交 PR 前请确保：

1. 补充或更新相关单元测试。
2. `./mvnw clean test package -Dgpg.skip=true` 构建通过。
3. 变更与现有代码风格保持一致。

---

## 许可证

本项目基于 [Apache License 2.0](LICENSE) 开源。
