# 微服务电商平台

P03 负责 C HTTP 网关。P07 负责 Java 订单服务和商品库存服务。订单服务通过 HTTP 请求商品库存服务，两个服务各自负责一个 MySQL 逻辑库。

## 工程目录

| 路径 | 内容 | 默认端口 |
| --- | --- | --- |
| [frontend](frontend/) | Vue 3 商品、订单、登录与管理员页面、Vite 开发环境和本机联调入口 | 4173 |
| [order-service](order-service/) | 订单服务，使用 order_db | 8081 |
| [inventory-service](inventory-service/) | 商品库存服务，使用 inventory_db | 8083 |
| [docs](docs/) | 架构、接口、OpenAPI 和实训问题定义 | — |

当前使用 [Nginx 临时网关](#nginx-临时网关) 提供 8088 入口，上游分别指向 8081 和 8083。P03 的 C 网关完成后接用同一个入口。可把两个 Java 工程各自的 pom.xml 导入 IDEA。

## 本机联调

1. 安装或准备 Java 17、Maven、MySQL 8 和 Node.js。前端需要 Node.js 20.19+（20.x）或 22.12+。MySQL 默认监听 127.0.0.1:3306。
2. 在项目根目录把 [建库与账号脚本](db/00-create-databases.sql) 复制为 `db/00-create-databases.local.sql`。只在本机副本里替换 `CHANGE_ME_*` 为本机密码，再把相同的值填进 IDEA 环境变量 `ORDER_DB_PASSWORD`、`INVENTORY_DB_PASSWORD`。本机副本已被 Git 忽略。

   ~~~powershell
   mysql --default-character-set=utf8mb4 -u root -p
   ~~~

   登录 MySQL 后，在 `mysql>` 提示符依次执行。

   ~~~sql
   SOURCE db/00-create-databases.local.sql;
   SOURCE order-service/db/init.sql;
   SOURCE inventory-service/db/init.sql;
   SOURCE inventory-service/db/seed.sql;
   ~~~

   空库执行上面四条即可。样例包括手冲细口壶、玻璃滤杯、陶瓷咖啡杯、手摇磨豆机、电子咖啡秤和玻璃分享壶。已有订单表时跳过订单库建表，改为依次执行[订单扣减恢复迁移](order-service/db/migrate-stock-recovery.sql)、[超时关单迁移](order-service/db/migrate-payment-timeout.sql)和[库存异常处理迁移](order-service/db/migrate-inventory-review.sql)；库存库仍执行建表脚本创建库存流水。
3. 在两个服务的 IDEA 运行配置中设置相同的 `INVENTORY_INTERNAL_TOKEN`，然后先启动 InventoryServiceApplication，再启动 OrderServiceApplication。库存库连接配置为 INVENTORY_DB_URL、INVENTORY_DB_USER 和 INVENTORY_DB_PASSWORD，订单库对应 ORDER_DB_URL、ORDER_DB_USER 和 ORDER_DB_PASSWORD。数据库密码在 IDEA 运行配置中设置，两个账号各自授权相应的库。订单服务通过 INVENTORY_BASE_URL 访问库存服务，默认 http://127.0.0.1:8083。库存写接口要求 `X-Inventory-Token`。8083 默认绑定 127.0.0.1，跨机器联调时绑定受控内网地址，公网入口不转发 `/internal/`。
4. 在项目根目录运行下面的命令，再打开 http://127.0.0.1:4173 。首次启动或依赖锁文件变化后执行 npm ci。

~~~powershell
Set-Location frontend
npm ci
npm run dev
~~~

本机入口通过 Vite 提供 Vue 页面和热更新，并沿用同源转发。/api/products 转发到 8083，/api/orders（含沙箱支付）转发到 8081。可通过 INVENTORY_URL、ORDER_URL 指定上游地址。开发时也可以把 GATEWAY_URL 设为 http://127.0.0.1:8088 再启动 Vite，保留热更新，同时让业务请求经过当前网关。前端页面只依赖相对接口路径。

页面会展示请求方法与路径、HTTP 状态、原始响应体，以及后端返回的业务错误码或链路 ID。浏览器 F12 的 Network 面板也能查看同一次响应。

## 登录与管理员订单

已有订单库用管理账号执行 `SOURCE order-service/db/migrate-mall-users.sql;`。空库使用当前 `init.sql` 即包含用户表。订单、支付、关单和退款相关的旧库迁移仍按对应章节执行。用户表迁移不改历史订单的买家 ID。

第一次启动订单服务前，在本机运行配置设置 `MALL_AUTH_BOOTSTRAP=true`，并分别设定 `MALL_BUYER1_PASSWORD`、`MALL_BUYER2_PASSWORD`、`MALL_ADMIN_PASSWORD`。密码至少 8 字符，最多 72 字节。账号建好后移除这些初始化配置。再次开启初始化也不会覆盖已有密码。

| 登录名 | 角色 | 用户 ID |
| --- | --- | --- |
| buyer1 | USER | demo-001，保留原演示订单的归属 |
| buyer2 | USER | demo-002 |
| admin | ADMIN | admin-001 |

从 4173 或 8088 的根地址打开商城，未登录时会跳到「登录商城」。新买家可点「注册账号」，设置用户名和密码，注册成功后自动登录。注册沿用 `mall_users` 表。买家登录后进入商品目录，管理员进入「管理订单」。如果先打开「我的订单」，登录后会回到订单列表。刷新时页面通过 `GET /api/auth/me` 恢复身份。后端会话闲置 30 分钟过期，重启订单服务会清除本机内存会话。启用 HTTPS 时设置 `MALL_SESSION_SECURE=true`。签名回调继续按支付宝签名认证。

登录后点击页面顶部的账号名称进入个人中心，可查看个人信息、我的订单和退款记录。退款记录使用订单列表的 `refundOnly=true` 筛选本人订单。

### 修改账号与头像

已有 `mall_users` 表时，停订单服务后执行 [个人资料迁移](order-service/db/migrate-account-profile.sql) 一次。空库直接使用最新建表脚本。个人中心的「个人信息」可修改登录用户名或密码，两项都校验当前密码。用户名变更保留用户 ID 和订单归属，当前会话使用新登录名，其他会话失效。改密码后所有旧会话均需重新登录。

头像支持 JPG 和 PNG，上传限制 2 MB、最长边 2048 像素。后端重新编码图片，再写入 OSS Bucket 的 `avatars/` 前缀并将对象 ACL 设为私有，浏览器通过登录会话读取。订单服务配置 `MALL_OSS_BUCKET` 和 `MALL_OSS_REGION`（华北 2 北京为 `cn-beijing`），凭证使用本机的 `OSS_ACCESS_KEY_ID` 和 `OSS_ACCESS_KEY_SECRET`。为 RAM 身份授权该 Bucket 的 `avatars/*` 上的 `oss:PutObject`、`oss:PutObjectAcl`、`oss:GetObject` 和 `oss:DeleteObject`。未配置 OSS 时，用户名和密码功能仍可使用。 [OSS Java SDK](https://www.alibabacloud.com/help/en/oss/developer-reference/oss-java-sdk) · [OSS 对象 ACL](https://www.alibabacloud.com/help/en/oss/user-guide/object-acl)

### 商品图片和数据库备份

实训共用 `lijunhao-firstbucket`（`cn-beijing`）。商品图公开读，头像和备份对象是私有的。

| 文件 | 对象路径 |
| --- | --- |
| 商品封面 | `products/SKU-1001/cover.jpg` |
| 商品目录和登录背景 | `storefront/hero.jpg` |
| 订单库备份 | `backups/order_db/<批次号>.sql.gz` |
| 库存库备份 | `backups/inventory_db/<批次号>.sql.gz` |

替换 `frontend/assets` 中对应的图片后，配置 `MALL_OSS_BUCKET`、`MALL_OSS_REGION` 和 OSS 凭证，在项目目录运行 `bash scripts/publish-product-images.sh`。发布身份需要 `products/*` 和 `storefront/*` 的 `oss:PutObject` 和 `oss:PutObjectAcl` 权限。浏览器优先加载 OSS 图片，失败后从部署前端的 Nginx 读取随站点打包的备用图。换 Bucket 时，重新发布后可在构建前设置 `VITE_PRODUCT_IMAGE_ORIGIN` 为新的 HTTPS Bucket 地址或图片域名。

云端部署时把 `npm run build` 生成的 `frontend/dist` 发布到云服务器的 Nginx 站点目录。HTML、JS、CSS 和备用图通过该站点提供，公开商品封面和背景图优先由 OSS 提供，头像由订单服务鉴权后从 OSS 读取。

管理员登录后打开「商品管理」，可以新增商品并立即上架，也可以先保存为未上架，补图后再上架。已有商品可修改价格、可售库存和描述，也可替换封面、上下架和删除。已接入商品管理的库存库升级时执行 `inventory-service/db/migrate-admin-product-offers.sql`，从旧版升级时先执行 `inventory-service/db/migrate-admin-products.sql`，新建库使用 `inventory-service/db/init.sql`。已有库存库还需执行 `inventory-service/db/migrate-product-sku-sequence.sql` 初始化自增 SKU。随后重启两个 Java 服务和前端转发入口。库存服务需配置 `MALL_OSS_BUCKET`、`MALL_OSS_REGION` 和 OSS 凭证。库存服务的 RAM 身份需有 `products/*` 的写入、ACL、删除权限和 `product-changes/*` 的写入、ACL 权限。

如果库存服务的 MySQL 账号只有读、写和更新权限，给它补充清理表的删除权限即可。以下命令中的账号和主机名要与部署实际使用的 MySQL 账号相同。

```sql
GRANT DELETE ON inventory_db.product_media TO 'inventory_app'@'127.0.0.1';
```

商品的当前价格、可售库存、描述和图片 Key 由 MySQL 提供。改库存时，服务端先锁商品行，再核对页面显示的原库存，防止盖掉其间的扣减或回补。每次管理员修改会在同一事务存一条变更，事务提交后立即通知后台，将价格、可售库存等前后快照和操作人写到 `product-changes/<事件ID>.json`，对象为私有。定时扫描继续补传未完成的记录。后台显示「等待同步到 OSS」或「已同步到 OSS」。管理员上传的封面使用独立版本路径。被换掉的版本保留 30 天后由库存服务删除，失败会重试。最初的 `cover.jpg` 是随项目发布的基础封面，供图片回退使用。不要给整个 `products/` 前缀设置按对象年龄删除的生命周期规则，仍在使用的商品图也会被匹配。

#### 在阿里云 Linux 服务器上定时备份

1. 在服务器安装 MySQL 8 客户端（含 `mysqldump`）、`gzip` 和 [ossutil 2.x](https://www.alibabacloud.com/help/zh/oss/developer-reference/ossutil-overview/)。给备份使用的 RAM 身份授予 `backups/*` 的 `oss:PutObject`、`oss:PutObjectAcl` 权限。恢复时使用有 `oss:GetObject` 权限的身份。
2. 用运行定时任务的 Linux 用户创建 `$HOME/.mall-backup.cnf` 并设为 `chmod 600`。填入备份用 MySQL 账号的实际信息。为该账号在两个业务库上授予 `SELECT`、`SHOW VIEW`、`TRIGGER` 即可用于这里的导出。

   ```ini
   [client]
   host=127.0.0.1
   port=3306
   user=mall_backup
   password=填写实际密码
   ```

3. 用同一 Linux 用户创建 `$HOME/.mall-backup.env` 并设为 `chmod 600`。填入下面的本机配置，先手动运行一次备份。

   ```bash
   export MALL_OSS_BUCKET=lijunhao-firstbucket
   export MALL_OSS_REGION=cn-beijing
   export MYSQL_BACKUP_CNF="$HOME/.mall-backup.cnf"
   export OSS_ACCESS_KEY_ID='填写实际 AccessKey ID'
   export OSS_ACCESS_KEY_SECRET='填写实际 AccessKey Secret'
   # ossutil 不在 PATH 中时，额外设置 OSSUTIL_BIN 为可执行文件的绝对路径。
   ```

   ```bash
   . "$HOME/.mall-backup.env"
   bash /opt/mall/scripts/backup-databases.sh
   ```

4. 把下方一行加入该用户的 `crontab -e`，将 `/opt/mall` 改成实际项目目录。任务每天按服务器时区凌晨 2 点运行，输出写到用户目录中的日志。

   ```cron
   0 2 * * * (. "$HOME/.mall-backup.env" && /bin/bash /opt/mall/scripts/backup-databases.sh) >> "$HOME/mall-backup.log" 2>&1
   ```

脚本分别导出两个 InnoDB 事务快照，校验两份 gzip 后才上传。共用批次号方便配对，每个库的快照时点可能略有差别。对象上传时设置私有 ACL 和 OSS AES256 服务端加密。出现报错时，查看同一批次是否同时存在两份备份。

恢复演练时，用 `ossutil cp` 将同一批次的两份备份分别下载为 `order_db.sql.gz` 和 `inventory_db.sql.gz`。在测试环境创建空库 `restore_order_db` 和 `restore_inventory_db`，将示例账号 `restore_user` 换成实际恢复账号。

```bash
gzip -t order_db.sql.gz inventory_db.sql.gz
gzip -dc order_db.sql.gz | mysql -u restore_user -p restore_order_db
gzip -dc inventory_db.sql.gz | mysql -u restore_user -p restore_inventory_db
```

联调步骤见[接口文档](docs/接口文档.md#login)，压测和故障恢复见[验收报告](docs/登录与故障验收.md)。

## 购物车与合并结算

商品详情可加入购物车。购物车按浏览器入口和登录账号保存在本机，顶部角标显示不同商品种数。可以调数量、移除、勾选或全选。只勾选一种商品时用底部「去结算」，勾选多种时用「合并结算」创建一笔订单，金额以付款前显示的服务端快照为准。

已有订单库和库存库在停止两个 Java 服务后执行 [购物车迁移](order-service/db/migrate-cart-checkout.sql) 一次，再启动两个服务和新版前端。新库使用两个服务当前的 `init.sql`。多商品在库存服务同一个事务内扣减和回补，旧订单继续走原 4.1 和 4.2。合并订单使用原有支付宝沙箱支付和整单退款审核。

## Nginx 临时网关

本机联调入口为 `http://127.0.0.1:8088`。Nginx 负责提供构建后的 Vue 页面和 `/docs/`，商品 API 转发到 8083，订单与支付宝 API 转发到 8081。`/internal/` 和 `/actuator/` 在网关返回 404。8088 默认只在本机可访问。

1. 从 [Nginx 官方下载页](https://nginx.org/en/download.html) 下载 nginx/Windows 并解压。脚本默认查找 `%LOCALAPPDATA%\Programs\nginx-1.31.10`。解压到其他目录时，调用脚本附加 `-NginxHome 'Nginx 所在目录'`。
2. 启动两个 Java 服务。在项目根目录执行下方命令。脚本构建前端、发布页面和文档，并在启动前检查 Nginx 配置。重新执行会刷新前端和配置。

~~~powershell
.\gateway\nginx\local.ps1
~~~

运行文件和日志位于 `%LOCALAPPDATA%\MicroserviceEcommerce\nginx`。如果要看 Java 上游及响应状态，查 `logs/access.log`；启动异常查 `logs/error.log`。4173 仍可直接用于前端开发。支付宝主动查单可在本机使用，支付宝服务器主动通知仍需要能从公网访问的 HTTPS 回调地址。

切换到 P03 的 C 网关时，先用下方命令释放 8088，再启动 C 网关。C 网关沿用相同的 API、`frontend/dist` 页面和 `/docs/` 路径。

~~~powershell
.\gateway\nginx\local.ps1 -Action Stop
~~~

## 本机可观测性

两个 Java 服务用 Spring Boot Actuator 和 Micrometer 暴露健康探针及 Prometheus 指标。Prometheus 每 5 秒抓取 8081 和 8083 的 `/actuator/prometheus`，接口耗时以直方图记录。Nginx 对外保留管理路径的 404。

1. 安装 [Prometheus for Windows](https://prometheus.io/download/) 和 [Zipkin 的可执行 JAR](https://zipkin.io/pages/quickstart.html)。脚本默认从 `%LOCALAPPDATA%\Programs\prometheus-3.13.5.windows-amd64` 和 `%LOCALAPPDATA%\Programs\zipkin\zipkin-server-3.6.0-exec.jar` 读取，可用 `-PrometheusHome` 和 `-ZipkinJar` 覆盖。
2. 在项目根目录运行 `.\observability\local.ps1`，启动 Prometheus、Zipkin 和 Windows Nginx 的访问日志采集程序。
3. 在两个 Java 服务的 IDEA 运行配置中设置 `MALL_TRACING_EXPORT=true` 并重启服务。默认把 span 上报到本机 Zipkin。再运行 `.\gateway\nginx\local.ps1`，让 8088 加载当前网关配置。

- [Prometheus 抓取状态](http://127.0.0.1:9090/targets)中，`order-service` 和 `inventory-service` 都应为 UP。查询 `up{job=~"order-service|inventory-service"}` 检查采集，查 `http_server_requests_seconds_count` 看实际 HTTP 请求数。
- [Zipkin](http://127.0.0.1:9411/zipkin/)用响应头 `X-Trace-ID` 定位一笔经过 8088 的请求。`X-Request-ID` 用来串网关与应用日志，`traceparent` 用来在上游 HTTP 调用间传递 Trace ID 和父 Span ID。订单服务使用 Spring Boot 注入的 `RestClient.Builder`、库存服务使用 Actuator 的 HTTP 观测。Nginx 的入口 span 由 `observability/nginx_spans.py` 根据真实访问日志的开始时间、耗时和状态导入 Zipkin。
- 可用一个不存在的 SKU 发起下单，确认调用走过 8088、订单服务和库存服务。返回的 404 来自库存查商品，发生在写订单和扣库存之前。时间线应显示 Nginx 入口、订单 HTTP 请求、订单侧 RestClient 调用和库存 HTTP 请求。

Prometheus 和 Zipkin 在本机监听，Zipkin 默认用内存保存链路。日志导入程序从启动后的新网关请求开始读取。

## 内部库存联调与故障恢复

`INVENTORY_INTERNAL_TOKEN` 支持 32–128 位 ASCII 字母、数字、下划线和连字符。可在本机用下方命令生成 32 字节随机值，复制到两个 IDEA 配置的环境变量里。把值留在服务端本机配置中，浏览器和公网网关无需持有此凭证。

~~~powershell
$stockAuthBytes = New-Object byte[] 32
$stockAuthRng = [Security.Cryptography.RandomNumberGenerator]::Create()
try { $stockAuthRng.GetBytes($stockAuthBytes) } finally { $stockAuthRng.Dispose() }
[BitConverter]::ToString($stockAuthBytes).Replace('-', '').ToLowerInvariant()
~~~

4.1 扣减和 4.2 回补都沿用订单号、商品号、件数。超时、网络错误以及鉴权配置故障会保留原状态并重试。库存服务明确返回 `NO_DEDUCTION`、`INVENTORY_CONFLICT` 或 `VALIDATION_ERROR` 时，订单服务记录 `inventory_error_code` 并暂停重试。待回补订单由独立定时任务处理，关闭支付宝或关单开关后仍会继续。

核对时在 `order_db` 查询订单，在 `inventory_db` 按同一订单号查看扣减与回补流水。先处理流水与订单参数间的差异，再对已核实的单笔订单恢复重试。恢复后，工作任务沿用原业务参数，`(order_id, operation)` 唯一键保证回放安全。

~~~sql
SELECT order_id, product_id, quantity, status, inventory_error_code, updated_at
FROM order_db.orders
WHERE inventory_error_code IS NOT NULL
ORDER BY updated_at;

SELECT operation, product_id, quantity, result
FROM inventory_db.inventory_operations
WHERE order_id = '<已核对的订单号>';

-- 确认该单的订单参数和库存流水已核对、异常原因已处理后，填写真实订单号及原错误码。
UPDATE order_db.orders
SET inventory_error_code = NULL, next_stock_attempt_at = UTC_TIMESTAMP(3), next_payment_attempt_at = NULL
WHERE order_id = '<已核对的订单号>' AND inventory_error_code = '<原错误码>'
  AND status IN ('PENDING_STOCK', 'PENDING_RELEASE');
~~~

运行 `mvn -f inventory-service/pom.xml verify` 验证接口鉴权、并发扣减、重复回补和事务回滚。运行 `mvn -f order-service/pom.xml verify` 验证订单端故障恢复。自动化测试使用独立内存库。

## 支付宝沙箱联调

1. 在[支付宝沙箱平台](https://open.alipay.com/develop/sandbox/app)准备电脑网站支付沙箱应用和沙箱买家账号。配置 RSA2 签名，保存应用私钥和支付宝公钥为两个文本文件，放在项目目录之外。应用私钥支持 PKCS#8 PEM 或原始 Base64 文本，支付宝公钥支持 PEM 或原始 Base64 文本。
2. 已有订单库时，用数据库管理账号执行 [沙箱支付迁移](order-service/db/migrate-alipay-sandbox.sql)。新库执行上面的订单库建表即可。
3. 在 IDEA 的 OrderServiceApplication 运行配置中，打开「修改选项 → 环境变量」，添加下表中的设置并重启订单服务。

| 环境变量 | 本机填什么 |
| --- | --- |
| ALIPAY_SANDBOX_ENABLED | true。默认关闭 |
| ALIPAY_SANDBOX_APP_ID | 支付宝沙箱应用的 APPID |
| ALIPAY_SANDBOX_PRIVATE_KEY_FILE | 应用私钥文件的绝对路径 |
| ALIPAY_SANDBOX_PUBLIC_KEY_FILE | 支付宝公钥文件的绝对路径 |

4. 在商城创建一笔新订单，确认状态为 PENDING_PAYMENT。打开订单详情，点击「支付宝沙箱支付」和「打开沙箱收银台」。用沙箱买家账号付款后切回商城，页面会自动查询这笔交易，也可点击「查询支付结果」重查。订单服务验签并核对订单号和金额，确认到账后详情和订单列表显示已支付。

两个请求都使用登录会话和 CSRF 请求头，业务请求体为空。

| API | 成功响应 |
| --- | --- |
| POST /api/orders/{orderId}/payments/alipay | 200，返回 orderId 和签名后的 paymentUrl |
| POST /api/orders/{orderId}/payments/alipay/refund | 申请整单原路退款，返回订单。通过订单详情查看进度 |
| POST /api/orders/{orderId}/payments/alipay/query | 200，返回订单详情。等待付款时仍显示 PENDING_PAYMENT，确认收款后显示 PAID |

本机使用主动查单，商城可以运行在 127.0.0.1。请使用测试订单库完成沙箱联调，测试买家账号和密钥文件都保存在本机。

### 超时关单与库存回补

已有联调库先执行 [超时关单迁移](order-service/db/migrate-payment-timeout.sql)。全新订单库通过建表脚本获得同样的结构。测试时在订单服务的 IDEA 环境变量中启用 `ALIPAY_SANDBOX_ENABLED=true` 和 `ALIPAY_SANDBOX_ORDER_TIMEOUT_ENABLED=true`，并启动包含 4.2 接口的库存服务。超时关单开关默认关闭。

后台扫描所有过期待支付订单。锁住订单并核实从未创建过支付记录时，直接进入待回补。有支付记录时先查支付宝。确认已付款时复用主动查单的入账逻辑。确认为待付时向支付宝关单，核对成功回执后将订单写为 `PENDING_RELEASE`。随后调用 `POST /internal/inventory/releases`，收到对应的 `RELEASED` 回执后写为 `CANCELLED`，取消原因为 `PAYMENT_TIMEOUT`。

已签发的链接带有支付宝绝对付款期限。截止后额外留 5 秒再核对这类订单，为截止时刻附近的支付请求留出处理时间。支付宝明确返回本单查无交易且回执有验签，或确认交易已关闭时，本地未入账的订单也可以进入待回补。查单失败或关单结果未知时继续重试。库存回补未确认时，由库存恢复任务读取 `PENDING_RELEASE` 并用原订单号、商品和件数重试。订单列表和详情在到期后自动读取订单状态，回补完成显示「交易已取消」。

### 支付通知、查单和运行配置

如果只有本机联调地址，使用主动查单与超时核对。支付宝服务器能访问 HTTPS 地址后，可在订单服务同时设置 `ALIPAY_SANDBOX_NOTIFY_URL`（完整回调地址）和 `ALIPAY_SANDBOX_SELLER_ID`（沙箱卖家 16 位 PID）。将该地址的 POST 转发到订单服务的 `/api/payments/alipay/notify`。新签发的链接会携带 notify_url。通知以表单发送，订单服务用支付宝公钥验签，并核对 APPID、卖家、商户单号、金额和交易状态。完成本地事务后返回纯文本 success。重复通知沿用原入账记录。

手动查询时，每个订单服务实例对同一笔订单至少间隔 4 秒访问支付宝，每 4 秒最多放行 64 次，同时执行最多 16 次。命中限制返回 429 和 Retry-After。已确认支付直接读取订单库。用请求编号关联 SDK 异常及支付入账日志；超时任务的日志也包含订单号。

两个服务默认绑定 127.0.0.1。买家身份由订单服务的登录会话验证。跨机器联调时，可用 ORDER_BIND_ADDRESS 和 INVENTORY_BIND_ADDRESS 指定受控内网地址。网关只转发公开业务接口，内部库存接口仍验证独立凭证。ORDER_DB_PASSWORD 从本机环境注入。APPID 是沙箱应用标识，可以用环境变量覆盖。零元订单的免支付结算流程尚未定义。

运行 `mvn -f order-service/pom.xml verify` 执行支付回归测试。测试使用隔离的内存数据库、临时 RSA 密钥和模拟的库存回执。

## 当前进度与验收

当前协作分工、交付物与验收条件见 [队友任务清单](docs/队友任务清单.md)。

- 订单工程已有 GET /api/orders/ping，可先直接请求 http://127.0.0.1:8081/api/orders/ping 验证应用是否启动。
- 商品库存工程可用 http://127.0.0.1:8083/actuator/health/liveness 验证进程已启动。商品列表和订单业务接口按 [接口文档](docs/接口文档.md) 分阶段实现。现有应用未实现对应路径时，页面会显示 HTTP 404。无法连接上游时，本机转发入口返回 HTTP 502。
- 商品列表完成后，在商品库存库放入 3 条记录，用 GET /api/products?page=2&size=2 检查返回 1 条且 total 为 3。再从页面点进商品详情，核对临时测试库里的真实库存。
- 通过 POST /api/orders 验证首次下单返回 201。同一买家沿用相同的 Idempotency-Key 和商品数量重发，应返回 200 和原订单。用 GET /api/orders/{orderId} 查询自己的订单。扣减成功进入 PENDING_PAYMENT，确认库存不足进入 REJECTED。遇到库存响应超时会先返回 PENDING_STOCK，后台沿用该订单号重试，查询详情可看处理结果。

两组联调以 [OpenAPI](docs/openapi.yaml) 和 [架构与实施步骤](docs/项目架构与实施步骤.md) 为准。提交前检查暂存清单，真实密码保存在本机运行配置。

### 支付宝沙箱退款

已有库在停止订单服务后执行 `SOURCE order-service/db/migrate-refund-review.sql;`。尚未建退款表的旧库先执行 `migrate-alipay-refund.sql`，新库直接使用当前 `init.sql`。重启订单服务和前端开发服务，使用 Nginx 时运行 `gateway/nginx/local.ps1` 重新发布。退款沿用已有沙箱配置。

买家在「我的订单」打开已支付的订单，点「申请全额退款」，状态变为「退款待审核」。管理员在「管理订单 → 待审核退款」通过或驳回。通过后后台原路退款，确认到账结果后调用 4.2，状态依次变为「退款处理中」「已退款，库存回补中」「已退款」。驳回时保留原付款和库存记录，同一订单保留原申请和首次审核结果。

持续八次无法核实的退款会显示「退款待人工核对」。在订单库按 order_id 查看 alipay_sandbox_refunds 的 out_request_no 和 amount_cents，用原退款单号核对沙箱流水。修复配置或上游问题后，在同一事务内将该订单的 REFUND_REVIEW 恢复为 REFUNDING，将原退款流水的 next_attempt_at 设为 UTC_TIMESTAMP(3)，保留 attempts 和退款单号，任务将优先查询支付宝。升级前已尝试且无审核记录的退款仅查询原单，已退款记录继续保留。
