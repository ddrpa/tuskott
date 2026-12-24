# tuskott: Lightweight, Pluggable TUS 1.0.0 Resumable Upload

> 一个轻量、可插拔的 [TUS 协议](https://tus.io/protocols/resumable-upload) 1.0.0 可恢复文件上传实现，拆分为零 Spring 依赖的 `tuskott-core` 核心模块，以及分别面向 Spring Boot 3.x / 4.x 的 Starter 模块。

自 `0.1.0` 起：
- **`tuskott-core`**：纯 Java 17 + 标准 Jakarta `HttpServlet` 实现，**零 Spring 依赖**（仅传递 `commons-io`），可复用于任何 Jakarta Servlet 6.0+ 容器。
- **`tuskott-spring-boot-starter`**：Spring Boot **3.x** 自动装配 Starter（基线 `3.5.16`）
- **`tuskott-spring-boot4-starter`**：Spring Boot **4.x** 自动装配 Starter（基线 `4.1.4`）

---

## 模块选型与 Maven 坐标

| 运行环境 | Maven 坐标 | 说明 |
|----------|-----------|------|
| **Spring Boot 3.x** | `cc.ddrpa.tuskott:tuskott-spring-boot-starter:0.1.0-SNAPSHOT` | 自动引入 `tuskott-core`，提供自动装配与 `tuskott.*` 配置绑定 |
| **Spring Boot 4.x** | `cc.ddrpa.tuskott:tuskott-spring-boot4-starter:0.1.0-SNAPSHOT` | 自动引入 `tuskott-core`，适配 Boot 4 模块化架构（`spring-boot-servlet` 为 `provided`） |
| **纯 Jakarta Servlet 6.0+ / 其他框架** | `cc.ddrpa.tuskott:tuskott-core:0.1.0-SNAPSHOT` | 零 Spring 依赖，直接注册 `TuskottServlet` 与 `TuskottProcessor` |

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
| **安全加固** | 路径穿越防护 | ✅ 支持 | `LocalDiskStorage` 与 `TuskottServlet` 拒绝 `..`、`.`、`/`、`\`、`\0` 等非法 `resourceId` |
| **安全加固** | `Location` 响应头防护 | ✅ 支持 | 默认仅返回安全相对路径；配置 `behind-proxy.allowed-hosts` 白名单后才透传可信绝对域名，拒绝 CRLF 与伪造 `Host` |
| **工程特性** | RFC 7807 错误响应 | ✅ 支持 | 错误信息统一返回 `application/problem+json` |

---

## 快速开始

### 方式 A：Spring Boot 3.x / 4.x Starter

#### 1. 引入依赖

Spring Boot 3.x 项目：

```xml
<dependency>
    <groupId>cc.ddrpa.tuskott</groupId>
    <artifactId>tuskott-spring-boot-starter</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

Spring Boot 4.x 项目：

```xml
<dependency>
    <groupId>cc.ddrpa.tuskott</groupId>
    <artifactId>tuskott-spring-boot4-starter</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

> [!IMPORTANT]
> 两个 Starter 均**不传递引入** `spring-web`、`spring-webmvc`、Tomcat、Jackson 或 Logback。集成项目需自行提供 Spring Boot Servlet Web 运行环境（例如 Boot 3 的 `spring-boot-starter-web` 或 Boot 4 的 `spring-boot-starter-webmvc`）。

#### 2. 最小配置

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

启动应用后，TUS 端点将自动注册在 `/tus/files` 和 `/tus/files/*`。

### 方式 B：非 Spring / 纯 Jakarta Servlet（`tuskott-core`）

```xml
<dependency>
    <groupId>cc.ddrpa.tuskott</groupId>
    <artifactId>tuskott-core</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

```java
TuskottConfig config = new TuskottConfig();
config.getBehindProxy().setEnable(false);

TuskottProcessor processor = new TuskottProcessor(
        config,
        new InMemoryUploadResourceTracker(Map.of()),
        new LocalDiskStorage(Map.of("dir", "uploads")),
        new InMemoryLockProvider(Map.of())
);

// 使用纯 Java Consumer 注册异步事件回调
processor.onPostComplete(event -> {
    UploadResource resource = event.getUploadResource();
    // 处理上传完成逻辑...
});

TuskottServlet servlet = new TuskottServlet(processor, config.getExtension());
// 将 servlet 挂载到 /tus/files 和 /tus/files/*
```

---

## 包结构

| 模块 | 包名 | 主要类 |
|------|------|--------|
| `tuskott-core` | `cc.ddrpa.tuskott.core` | `TuskottProcessor`、`ConstantsPool`、`ChecksumAlgorithmSelector` |
| `tuskott-core` | `cc.ddrpa.tuskott.core.config` | `TuskottConfig`（含 `BehindProxy`、`Extension`、`normalizeBasePath`） |
| `tuskott-core` | `cc.ddrpa.tuskott.core.servlet` | `TuskottServlet` |
| `tuskott-core` | `cc.ddrpa.tuskott.core.storage` | `Storage`、`LocalDiskStorage` |
| `tuskott-core` | `cc.ddrpa.tuskott.core.lock` | `LockProvider`、`InMemoryLockProvider` |
| `tuskott-core` | `cc.ddrpa.tuskott.core.resource` | `UploadResource`、`UploadResourceTracker`、`InMemoryUploadResourceTracker` |
| `tuskott-core` | `cc.ddrpa.tuskott.core.event` | `TuskottEvent`、`PostCreateEvent`、`PostCompleteEvent`、`PostTerminateEvent`、`TuskottEventCallback` |
| `tuskott-core` | `cc.ddrpa.tuskott.core.event.annotation` | `@PostCreate`、`@PostComplete`、`@PostTerminate` |
| `tuskott-core` | `cc.ddrpa.tuskott.core.exception` | `BlobAccessException`、`ChecksumMismatchException` |
| Boot 3 / 4 Starters | `cc.ddrpa.tuskott.springboot.properties` | `TuskottProperties` |
| Boot 3 / 4 Starters | `cc.ddrpa.tuskott.springboot.autoconfigure` | `TuskottAutoConfiguration` |

> 从 `tuskott-spring-boot-starter`（Boot 3）迁移到 `tuskott-spring-boot4-starter`（Boot 4）时，Java 代码 `import` 与 YAML 配置键名完全一致，无需修改。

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
    # 允许出现在绝对 Location 响应头中的可信主机白名单（支持 host 或 host:port）
    # 为空或未命中时，出于安全考虑仅返回相对路径（如 /tus/files/{id}）
    allowed-hosts: []

  # 协议扩展开关
  extension:
    enable-creation: true
    enable-termination: true

  # 上传资源追踪器
  tracker:
    provider: 'cc.ddrpa.tuskott.core.resource.InMemoryUploadResourceTracker'
    config: {}

  # 锁提供者
  lock:
    provider: 'cc.ddrpa.tuskott.core.lock.InMemoryLockProvider'
    config: {}

  # 存储后端
  storage:
    provider: 'cc.ddrpa.tuskott.core.storage.LocalDiskStorage'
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
| `tuskott.behind-proxy.allowed-hosts` | `List<String>` | `[]` | 可信主机白名单；未配置或未命中时剥离 `scheme://host`，仅返回安全相对路径 |
| `tuskott.extension.enable-creation` | `boolean` | `true` | 是否启用 `creation` 扩展（`POST /files`） |
| `tuskott.extension.enable-termination` | `boolean` | `true` | 是否启用 `termination` 扩展（`DELETE /files/{id}`） |
| `tuskott.tracker.provider` | `String` | `cc.ddrpa.tuskott.core.resource.InMemoryUploadResourceTracker` | `UploadResourceTracker` 实现类全限定名 |
| `tuskott.tracker.config` | `Map<String, Object>` | `{}` | 传给 `tracker` 构造函数的配置参数 |
| `tuskott.lock.provider` | `String` | `cc.ddrpa.tuskott.core.lock.InMemoryLockProvider` | `LockProvider` 实现类全限定名 |
| `tuskott.lock.config` | `Map<String, Object>` | `{}` | 传给 `lock` 构造函数的配置参数 |
| `tuskott.storage.provider` | `String` | `cc.ddrpa.tuskott.core.storage.LocalDiskStorage` | `Storage` 实现类全限定名 |
| `tuskott.storage.config` | `Map<String, Object>` | `{}` | 传给 `storage` 构造函数的配置参数（`LocalDiskStorage` 支持 `dir`，默认 `uploads`） |

### 反向代理配置（Nginx）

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

> [!TIP]
> 若客户端必须收到包含域名与协议的绝对 `Location` 响应头，请在 `tuskott.behind-proxy.allowed-hosts` 中显式列出对外域名（例如 `["upload.example.com"]`）。未配置时，服务端会返回相对路径 `Location`（TUS 1.0.0 与 `tus-js-client` 均原生支持）。

---

## 0.1.0 变更与集成注意事项

> [!WARNING]
> 自 **`0.1.0`** 起：
> 1. 项目拆分为 `tuskott-core` + `tuskott-spring-boot-starter`（Boot 3）+ `tuskott-spring-boot4-starter`（Boot 4），包名统一调整为 `cc.ddrpa.tuskott.core.*` 与 `cc.ddrpa.tuskott.springboot.*`。
> 2. 端点注册方式由 Spring MVC `RequestMappingHandlerMapping` 重构为标准 Jakarta `HttpServlet`（`TuskottServlet`），并移除了对 `spring-boot-starter-web` 与 `spring-webmvc` 的依赖：
>    - 基于 Servlet `Filter` 的鉴权（如 Spring Security `SecurityFilterChain`）与 CORS 正常生效；
>    - 基于 Spring MVC `HandlerInterceptor`、`WebMvcConfigurer.addCorsMappings`、`@ControllerAdvice` 的规则**不会生效**；
>    - 端点挂载在 `server.servlet.context-path + tuskott.base-path + /files`，不受 `spring.mvc.servlet.path` 影响。
> 3. `behind-proxy` 新增 `allowed-hosts` 白名单；未配置时仅返回安全相对路径 `Location`。

---

## 本地开发与构建

```bash
# 全模块测试与打包（跳过 GPG 签名）
./mvnw clean test package -Dgpg.skip=true

# 按模块查看依赖树
./mvnw dependency:tree -pl tuskott-core
./mvnw dependency:tree -pl tuskott-spring-boot-starter
./mvnw dependency:tree -pl tuskott-spring-boot4-starter
```

> 若本地网络需要使用镜像仓库，可附加 `-s settings.xml` 参数。

---

## 许可证

本项目基于 [Apache License 2.0](LICENSE) 开源。
