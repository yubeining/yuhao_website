# 12-4 Feedback: Due Dates, Dispatch, QC, Supplier Orders

- **Source:** `12-4零件导入与派单状态查询-问题反馈.docx` (3 annotated screenshots plus 2 customer-side items).
- **Decisions:** confirmed one by one by the requirement owner on 2026-12-06.
- **Item numbers:** follow the order used in the clarification.

## Decided

| # | Issue | Decision |
|---|---|---|
| 9 | Self-delivery: carrier and tracking no. are both required, so a supplier who drives the parts over cannot record the shipment | Two shipping methods. **Courier/freight** keeps carrier + tracking no. **Self-delivery** records the driver's name + phone. Both methods require an **expected arrival date**. |
| 1 | One customer order, 10 parts, different due dates | **No change.** The order keeps one wanted date. Parts with an urgent date go on a separate order. |
| 2 | Parts going to one supplier have different due dates | **No change.** A production order keeps one supplier due date, and its parts follow it. Parts with different dates are split into separate production orders, which is how it works today. The date quoted to the customer also stays one per order. |
| 3 | Due-soon and overdue warnings | **Who sees them:** ops and suppliers; customers do not.<br>**Due-soon window:** a number of days ops can change in settings.<br>**Display:** highlighted on the page, plus email.<br>**When a supplier order counts as delivered:** QC passed. While any part is not yet QC-passed, the whole order is overdue.<br>**When a customer order counts as delivered (ops view only):** the customer confirms receipt. |
| 12 | Allocating a 10-line order to one supplier takes 10 clicks of 分配 | Build both: tick several rows and allocate them together, and a per-customer-order "allocate whole order" button. |
| 10 | The supplier cannot see receipt information | Add a receipt step. After shipping, a part is in transit until ops clicks **"已收到" (received)**; only then does it move to "awaiting QC". The receipt time is recorded. |

## Waiting for the business team

| # | Issue | What is open |
|---|---|---|
| 12 | Filtering the to-dispatch list | Which fields the business wants to filter by. |
| 4, 5, 6 | QC results | What the inspector records (text, photos, a marked-up drawing). What the supplier can see. Scrap reason categories, and who bears the cost for each. |
| 8, 13 | Contract | Whether there is a contract document (generated PDF, sealed scan, or offline). Whether it needs seals. Who can download it. Needs business and legal input. |
| 11 | Rework time and late-delivery settlement | Whether rework gets a new due date. Whether lateness is penalised. Tied to settlement, which is not live yet. |
| 7 | Supplier order detail page | Build after QC and contract are decided. A mock comes first. |

## Facts found in the code (2026-12-06)

- **Due dates exist at three levels, each a single date:**
  - customer order: `wanted_date`, for reference only;
  - quote: `commit_date`;
  - production order / supplier order: `supplier_due_date`.
- **A customer order ships once.** The shipment fields live on `customer_order`.
- **QC only records three counts:** pass, rework and scrap, with no reason, note or photo.
- **Rework:** a reworked part restarts at PENDING with the original due date.
- **Contract:** state only (`contract_created_at` and `signed_at`). There is no contract file.
- **Shipping:** `supplier_shipment.carrier` and `tracking_no` are NOT NULL. Shipping moves a part straight to QC_PENDING, with no receipt step.
- **Supplier portal:** only an order list (`/supplier/orders`), no detail route.

## 需求方答复（2026-12-23）

逐条回答《12-4反馈-请业务确认的问题》。

| # | 问题 | 答复 |
|---|---|---|
| 12 | 待派列表按什么筛选 | 四项都要：客户、客户订单、材料 / 表面处理、图号（输入一部分就能找到） |
| 4 | 有返工或报废时，检验员记录什么 | 三种都要：文字说明、拍照上传、上传标注图纸 |
| 4 | 文字说明要不要必填 | **必填**：有返工或报废就必须写原因 |
| 5 | 供应商能看到哪些 | **全部**：件数、说明、照片、标注图纸，不设内部备注 |
| 6 | 报废分不分原因 | **不分**，所以不用定「每类原因由谁出钱」 |
| 8 | 合同怎么做 | **线下签纸质合同，系统里只传扫描件**存档 |
| 8 | 合同模板样本 | 不需要（不生成 PDF） |
| 13 | 扫描件谁能下载 | **只有运营**，供应商看不到 |
| 11 | 返修要不要重新给交期 | **不重新给**，按原对供交期算逾期 |
| 11 | 逾期要不要扣钱 | **不扣** |

#7 供应商订单详情页：它依赖的问题都答了，先出原型，再开发。

合同追问（同一天）：

| 问题 | 答复 |
|---|---|
| 扫描件谁来传 | **运营和供应商**都能传 |
| 什么算签了 | **传了扫描件才算签**。去掉供应商在系统里点的「签字确认」，传了扫描件才能开工 |
| 供应商能看到扫描件的什么 | **能看到已上传、文件名和上传时间**，不能下载 |

后续的追问和完整方案见 `changelog/2026-12-23_feedback-1204-answers/`。
