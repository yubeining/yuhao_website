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

## B. 质检原因和附件

**规则**（2026-12-23 定，见 1-requirement.md）：
- 一行里有返工或报废时，那一类必须写原因、至少传一个附件。返工、报废各一组。
- 件数是 0 的那一类不许带原因和附件。
- 供应商能看到全部（原因、附件），能下载。

**后端**：
- 迁移 `2026-12-24_02_qc-record.sql`：
  - `supplier_order_part` 加一列 `qc_reason`（可空）；
  - 新表 `qc_attachment`（质检附件）、`qc_attachment_access_log`（下载审计）。
- 原因写在质检时拆出来的那一行上（返工行 / 报废行），合格的原行不写；原厂重做开的新行也不带原因。
- 附件两段式上传，只有运营能传，只能给「待质检」的行传。文件类型沿用图纸白名单，按文件内容判。
- 提交质检时，选中的附件挂到拆出来的那一行上。附件必须是这一行传的、类别对、传完了、没被用过，否则整次判定不成。
- 下载：运营和本单供应商都能下，每次落一行审计（不存 IP，同合同扫描件）；别家供应商 404。
- 运营 / 供应商的订单视图都多了 `qcRecords`（拆出来的行 id、类别、原因、附件名）。
- 新接口：
  - `POST /ops/supplier-orders/{id}/lines/{lineId}/qc-attachments`（申请上传）
  - `POST /ops/supplier-orders/{id}/lines/{lineId}/qc-attachments/{attachmentId}/complete`
  - `GET /ops/supplier-orders/{id}/qc-attachments/{attachmentId}/url`
  - `GET /supplier/orders/{id}/qc-attachments/{attachmentId}/url`
  - `POST .../qc` 的请求体多了 `reworkReason`、`scrapReason`、`reworkAttachmentIds`、`scrapAttachmentIds`。
- 输入上限：原因 2000 字、每类附件 20 个。**这是防超大请求的技术上限，不是业务规则**，要改直接改。

**前端**：
- 运营「生产与质检」（图 5）：返工 / 报废件数不为 0 时出现对应一组（原因必填、附件至少一个）。附件选了马上传，点 × 只是这次不带它。
- 判完之后（图 6），拆出来的行下面显示原因和附件，点文件名下载。
  - 运营页放在原来的「质检 / 补料」列里；
  - 供应商页加了一列「质检记录」。

**没做**：客户看质检原因和附件。业务说客户也能看，但和文档 12 §7「客户看不到返工报废」冲突，图 6 也注明了待确认。现在客户端照旧看不到。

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

**B（2026-12-24）**：
- 先写测试、确认失败：`ProductionFlowIT` 18 个里 8 个失败（附件接口不存在，405）。
- 实现后 `ProductionFlowIT` 18 个全过，含 3 个新测试：
  - 原因 / 附件必填和各种不合法附件；
  - 上传的类型和状态限制，供应商传不了；
  - 原因和附件落在拆出来的行上，供应商看得到、能下载，两边都有审计，用过的附件不能再用。
- 全量 `mvn verify`：单元测试 140 个全过；集成测试 242 个，1 个失败、5 个跳过。
  - 失败的是 `AuthStateConcurrencyIT.concurrentWrongResetCodesCannotExceedTheAttemptCap`（并发输错重置码，实际 6 次、上限 5 次）。
  - 这是登录模块的老测试，这次没动那块代码。单独重跑 3 次都过，前两次全量也都过，是偶发的。
- `npm run type-check`、`npm run build` 都通过。
- 35 个迁移在空库上从零建了一遍，新文件重跑一遍也不报错。
- 本地浏览器走了一遍：
  - 不写原因直接提交，被拦（「有返工或报废时要写原因」）；
  - 上传返工、报废附件，写原因，按 2 / 2 / 1 提交，原因和附件出现在拆出来的行下面（同图 6）；
  - 供应商页「质检记录」列显示一样的内容，点文件名下载，落了 1 行 SUPPLIER 审计。

## 部署清单（你在生产上做）

1. **部署之前**，在生产环境变量里加 `SIGN_TIMEOUT_SCAN_ENABLED=false`。
   - 为什么：如果新版本起不来、回滚到旧 jar，旧版本的 7 天超时任务会回来，会把接单超过 7 天、还没签的单自动取消。
   - 新版本不读这个变量，设了没影响。
2. 部署。迁移开机自动执行：
   - C 加两张表；
   - B 加两张表、`supplier_order_part` 加一列可空的 `qc_reason`。
   - 都只是加，回滚旧 jar 不受影响。
3. 已经在「待签字」的单不用处理，等着传扫描件。

## 遗留

- 删除扫描件没有二次确认弹框（原型图里就是直接一个「删除」）。要不要加，等你定。
- 下载审计不存 IP。方案里写的是「和随货文件那张一样」，那张 2026-09-10 定了不存 IP。
- 客户能不能看质检原因和附件：和文档 12 §7 冲突，等你定。
- `AuthStateConcurrencyIT` 偶发失败（重置码输错次数并发时能多 1 次），可能是登录模块真的有竞争，要另外查。
- D：原型图 7 已出（`mock/图7-供应商订单详情.png`），等业务看完、定了图下面三个问题再开发。
