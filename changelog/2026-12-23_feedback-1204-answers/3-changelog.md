# 变更记录：派单筛选、合同扫描件（质检记录待做）

需求见 `1-requirement.md`，方案见 `2-implementation-plan.md`。

## A. 派单列表筛选（已提交 cb8a5be）

- `GET /ops/dispatch/pool` 加 `customerOrgId` / `customerOrderId` / `materialSurface` / `code`，在分页之前筛。
- 派单页待派零件表上方一行筛选，条件存在 URL 里。

## C. 合同改成上传扫描件

**数据库**：迁移 `2026-12-24_01_contract-scan.sql`，只加两张表：

- `supplier_order_contract_file`：扫描件，软删（`deleted_at` / `deleted_by_user_id`）；
- `supplier_order_contract_file_access_log`：下载审计。

**后端**

- 新接口：
  - 运营：`POST /ops/supplier-orders/{id}/contract-files`、`.../{fileId}/complete`、`GET .../{fileId}/url`、`DELETE .../{fileId}`；
  - 供应商：`POST /supplier/orders/{id}/contract-files`、`.../{fileId}/complete`。别家的单 404。
- 第一个传完的文件把单子从待签字改成已签；签字时间记文件完成时间，签字人记上传人。在生产订单锁里做。
- 删到一个不剩、单子还是「已签 · 待开工」：回到待签字，清掉签字时间和签字人。开工之后删光，状态不变。
- 文件类型沿用 `allowed-drawing-types`，按文件内容判。
- 响应：
  - 运营的供应商订单多了 `contractFiles`（文件名 / 上传方 / 上传时间）；
  - 供应商的多了 `contractFiles`（只有文件名 / 上传时间）；
  - 两边都去掉了 `signByDeadline`。
- 去掉的：
  - `POST /supplier/orders/{id}/sign`；
  - `SignTimeoutJob`、`SignDeadline`、`app.dispatch.sign-timeout-*` 配置。
- 保留的：`SIGN_TIMEOUT` 取消原因（历史数据）。

**前端**

- 运营生产订单详情：
  - 「合同扫描件」一块：上传 / 补传、下载、删除；
  - 签字期限的文字去掉。
- 供应商「我的订单」：
  - 「合同扫描件」字段：上传 / 补传，只看文件名和时间；
  - 「签字确认」按钮和签字期限去掉。
- 状态「待供应商签字」改成「待上传合同扫描件」。

**文档**：文档 12 §4 加了 2026-12-23 的规则变更说明。

## 验证

- `mvn verify -Dit.test='com.mfg.domain.order.**'`：126 个测试、0 失败（`ContractFlowIT` 9 个全过）。
- ArchUnit 11 个全过。
- `npm run type-check`、`npm run build` 都通过。
- 新迁移在空库上从零建了一遍，重跑一遍也不报错。
- 本地浏览器走了一遍：
  - 内容不是 PDF 的文件被拒，状态不变；
  - 运营上传后变成已签；
  - 下载落了 1 行审计；
  - 删光后回到待签字；
  - 供应商上传两份，变成已签，能补传，看不到下载。

## 部署清单（你在生产上做）

1. **部署之前**，在生产环境变量里加 `SIGN_TIMEOUT_SCAN_ENABLED=false`。
   - 为什么：如果新版本起不来、回滚到旧 jar，旧版本的 7 天超时任务会回来，会把接单超过 7 天、还没签的单自动取消。
   - 新版本不读这个变量，设了没影响。
2. 部署。迁移开机自动执行，只加两张表。
3. 已经在「待签字」的单不用处理，等着传扫描件。

## 遗留

- 删除扫描件没有二次确认弹框（原型图里就是直接一个「删除」）。要不要加，等你定。
- 下载审计不存 IP。方案里写的是「和随货文件那张一样」，那张 2026-09-10 定了不存 IP。
- B（质检原因和附件）、D（供应商订单详情页原型）还没做。
