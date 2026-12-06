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
