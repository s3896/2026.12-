# 微服务电商平台

P03 负责 C HTTP 网关。P07 负责 Java 订单服务和商品库存服务。订单服务通过 HTTP 请求商品库存服务，两个服务各自负责一个 MySQL 逻辑库。

## 工程目录

| 路径 | 内容 | 默认端口 |
| --- | --- | --- |
| [frontend](frontend/) | Vue 3 商品与订单页面、Vite 开发环境和本机联调入口 | 4173 |
| [order-service](order-service/) | 订单服务，使用 order_db | 8081 |
| [inventory-service](inventory-service/) | 商品库存服务，使用 inventory_db | 8083 |
| [docs](docs/) | 架构、接口、OpenAPI 和实训问题定义 | — |

P03 网关的规划入口为 8088，上游分别指向 8081 和 8083。可把两个 Java 工程各自的 pom.xml 导入 IDEA。

## 本机联调

1. 安装或准备 Java 17、Maven、MySQL 8 和 Node.js。前端需要 Node.js 20.19+（20.x）或 22.12+。MySQL 默认监听 127.0.0.1:3306。
2. 创建 order_db 和 inventory_db。空库分别执行 [订单库建表](order-service/db/init.sql)和[库存库建表](inventory-service/db/init.sql)。已有订单表时，执行[订单扣减恢复迁移](order-service/db/migrate-stock-recovery.sql)，并执行库存库建表创建库存流水。用数据库管理账号执行这些脚本。接口示例使用 SKU-1001，单价 16800 分、初始可售 12 件。
3. 分别运行 InventoryServiceApplication 和 OrderServiceApplication。库存库连接配置为 INVENTORY_DB_URL、INVENTORY_DB_USER 和 INVENTORY_DB_PASSWORD，订单库对应 ORDER_DB_URL、ORDER_DB_USER 和 ORDER_DB_PASSWORD。数据库密码在 IDEA 运行配置中设置，两个账号各自授权相应的库。订单服务通过 INVENTORY_BASE_URL 访问库存服务，默认 http://127.0.0.1:8083。部署时让 8083 和内部库存写接口仅在服务网络内可访问。
4. 在项目根目录运行下面的命令，再打开 http://127.0.0.1:4173 。首次启动或依赖锁文件变化后执行 npm ci。

~~~powershell
Set-Location frontend
npm ci
npm run dev
~~~

本机入口通过 Vite 提供 Vue 页面和热更新，并沿用同源转发。/api/products 转发到 8083，/api/orders（含沙箱支付）转发到 8081。可通过 INVENTORY_URL、ORDER_URL 指定上游地址。P03 网关就绪后，可以把 GATEWAY_URL 设为 http://127.0.0.1:8088 再启动同一入口，业务请求会经过网关。前端页面只依赖相对接口路径。

页面会展示请求方法与路径、HTTP 状态、原始响应体，以及后端返回的业务错误码或链路 ID。浏览器 F12 的 Network 面板也能查看同一次响应。

在 frontend 目录运行 npm run build，部署文件会输出到 frontend/dist。交给 C 网关部署时，由网关在相同的 HTTP 入口提供 dist 中的页面和后端路由。实训手册使用的 /docs 链接需要由网关提供。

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

4. 在商城创建一笔新订单，确认状态为 PENDING_PAYMENT。打开订单详情，点击「支付宝沙箱支付」和「打开沙箱收银台」。用沙箱买家账号付款，回到商城点击「查询支付结果」。订单服务主动向支付宝查单并校验订单号和金额，确认到账后订单显示 PAID。

两个请求都使用 `X-Demo-User` 请求头且请求体为空。

| API | 成功响应 |
| --- | --- |
| POST /api/orders/{orderId}/payments/alipay | 200，返回 orderId 和签名后的 paymentUrl |
| POST /api/orders/{orderId}/payments/alipay/query | 200，返回订单详情。等待付款时仍显示 PENDING_PAYMENT，确认收款后显示 PAID |

本机使用主动查单，商城可以运行在 127.0.0.1。请使用测试订单库完成沙箱联调，测试买家账号和密钥文件都保存在本机。

## 当前进度与验收

- 订单工程已有 GET /api/orders/ping，可先直接请求 http://127.0.0.1:8081/api/orders/ping 验证应用是否启动。
- 商品库存工程可用 http://127.0.0.1:8083/actuator/health/liveness 验证进程已启动。商品列表和订单业务接口按 [接口文档](docs/接口文档.md) 分阶段实现。现有应用未实现对应路径时，页面会显示 HTTP 404。无法连接上游时，本机转发入口返回 HTTP 502。
- 商品列表完成后，在商品库存库放入 3 条记录，用 GET /api/products?page=2&size=2 检查返回 1 条且 total 为 3。再从页面点进商品详情，核对临时测试库里的真实库存。
- 通过 POST /api/orders 验证首次下单返回 201。同一买家沿用相同的 Idempotency-Key 和商品数量重发，应返回 200 和原订单。用 GET /api/orders/{orderId} 查询自己的订单。扣减成功进入 PENDING_PAYMENT，确认库存不足进入 REJECTED。遇到库存响应超时会先返回 PENDING_STOCK，后台沿用该订单号重试，查询详情可看处理结果。

两组联调以 [OpenAPI](docs/openapi.yaml) 和 [架构与实施步骤](docs/项目架构与实施步骤.md) 为准。提交前检查暂存清单，真实密码保存在本机运行配置。
