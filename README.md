# 微服务电商平台

P03 负责 C HTTP 网关。P07 负责 Java 订单服务和商品库存服务。订单服务通过 HTTP 请求商品库存服务，两个服务各自负责一个 MySQL 逻辑库。

## 工程目录

| 路径 | 内容 | 默认端口 |
| --- | --- | --- |
| [frontend](frontend/) | 屿集商品与订单页面、本机联调入口 | 4173 |
| [order-service](order-service/) | 订单服务，使用 order_db | 8081 |
| [inventory-service](inventory-service/) | 商品库存服务，使用 inventory_db | 8083 |
| [docs](docs/) | 架构、接口、OpenAPI 和实训问题定义 | — |

P03 网关的规划入口为 8088，上游分别指向 8081 和 8083。可把两个 Java 工程各自的 pom.xml 导入 IDEA。

## 本机联调

1. 安装或准备 Java 17、Maven、MySQL 8 和 Node.js 18 或更新版本。MySQL 默认监听 127.0.0.1:3306。
2. 创建 order_db 和 inventory_db。订单主表脚本见 [order-service/db/init.sql](order-service/db/init.sql)。库存建表和初始化数据跟随库存模块开发。接口示例使用 SKU-1001，单价 16800 分、初始可售 12 件。
3. 分别运行 InventoryServiceApplication 和 OrderServiceApplication。前者从 INVENTORY_DB_URL、INVENTORY_DB_USER 和 INVENTORY_DB_PASSWORD 读取数据库配置。地址默认指向本机 inventory_db，用户默认 inventory_app。密码在 IDEA 运行配置中设置。两个应用账号各自授权相应的库。
4. 在项目根目录运行下面的命令，再打开 http://127.0.0.1:4173 。

~~~powershell
node frontend/dev-server.mjs
~~~

本机入口同时提供静态页面和同源转发。/api/products 转发到 8083，/api/orders 和 /demo/payments 转发到 8081。可通过 INVENTORY_URL、ORDER_URL 指定上游地址。P03 网关就绪后，可以把 GATEWAY_URL 设为 http://127.0.0.1:8088 再启动同一入口，业务请求会经过网关。前端页面只依赖相对接口路径。

页面会展示请求方法与路径、HTTP 状态、原始响应体，以及后端返回的业务错误码或链路 ID。浏览器 F12 的 Network 面板也能查看同一次响应。页面中的测试支付会请求后端的 POST /demo/payments，订单状态由接口返回，异步支付使用订单详情轮询。

## 当前进度与验收

- 订单工程已有 GET /api/orders/ping，可先直接请求 http://127.0.0.1:8081/api/orders/ping 验证应用是否启动。
- 商品库存工程可用 http://127.0.0.1:8083/actuator/health/liveness 验证进程已启动。商品列表和订单业务接口按 [接口文档](docs/接口文档.md) 分阶段实现。现有应用未实现对应路径时，页面会显示 HTTP 404。无法连接上游时，本机转发入口返回 HTTP 502。
- 商品列表完成后，在商品库存库放入 3 条记录，用 GET /api/products?page=2&size=2 检查返回 1 条且 total 为 3。再从页面点进商品详情，核对临时测试库里的真实库存。
- 下单扣库存完成后，用同一个 Idempotency-Key 重发同一笔请求，核对订单号和库存没有重复变化。支付链路完成后，分别用不同订单验证支付成功和失败回补。

两组联调以 [OpenAPI](docs/openapi.yaml) 和 [架构与实施步骤](docs/项目架构与实施步骤.md) 为准。提交前检查暂存清单，真实密码保存在本机运行配置。
