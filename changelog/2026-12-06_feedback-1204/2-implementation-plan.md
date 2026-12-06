# Implementation plan: self-delivery shipping (#9), ops "received" step (#10), batch allocation (#12)

Approved by the requirement owner on 2026-12-06 before coding started. Kept as approved; what actually changed is in `3-changelog.md`.

## Context

The business team reported these problems on 12-4. The answers were confirmed one by one on 2026-12-06 and recorded in `changelog/2026-12-06_feedback-1204/1-requirement.md`.

- **#9 Self-delivery.** When a supplier ships to the platform, carrier and tracking no. are both required. A supplier who drives the parts over cannot ship at all.
  - **Decision:** two methods, **courier/freight** and **self-delivery**. Self-delivery records the driver's name + phone. Both methods require an **expected arrival date**.
- **#10 Receipt.** Shipping moves a part straight to QC_PENDING, and nothing records whether it actually arrived.
  - **Decision:** add a step where ops clicks **"已收到"**. Only then can the part be QC'd. The receipt time is recorded and the supplier can see it.
- **#12 Batch allocation.** A 12-line order going to one supplier takes 12 clicks of "分配".
  - **Decision:** build both: **tick rows and allocate them together**, and an **"allocate whole order"** button.
  - Filtering is out of scope; it waits for the business team.

## Defaults this plan picks (please check them when approving)

1. **Receipt is per shipment, not per part.** One shipment arrives as one batch, and ops clicks once.
2. **Expected arrival date cannot be in the past**, the same rule the customer order date already follows.
3. **Phone is only checked for being non-empty**, with no format rule. Overseas numbers have too many formats.
4. **Supplier view of receipt:** the supplier sees "已收到 · time". The ops user who clicked is stored but not shown to the supplier.
5. **Target for batch allocation:** pick one existing "assembling" production order, or choose "新建一张" to create one in the same step.
6. **What batch allocation puts in:** every line goes in at its full quantity. Lines that need splitting still use the per-row "分配".
7. **Ticks are per page** of the to-dispatch list and clear when you change page. The whole-order button covers lines on all pages.
8. **Whole-order button placement:** in a group header row at the top of each customer order's lines. The header shows the customer + order title + "整单分配（N 行）".
9. **Existing shipments are treated as already received** (the migration backfills them), so the QC flow of in-flight orders does not change.

## Changes

### Database (one migration, `database/migrations/2026-12-06_01_shipment-method-receipt.sql`, synced to `schema.sql`)

Every step is backward compatible, so a v1 jar keeps working if the deploy is rolled back.
- Old code inserting without `method` gets the default COURIER.
- Old code still fills carrier and tracking no.

```sql
ALTER TABLE supplier_shipment ADD COLUMN IF NOT EXISTS method text NOT NULL DEFAULT 'COURIER';
ALTER TABLE supplier_shipment ADD COLUMN IF NOT EXISTS driver_name text;
ALTER TABLE supplier_shipment ADD COLUMN IF NOT EXISTS driver_phone text;
ALTER TABLE supplier_shipment ADD COLUMN IF NOT EXISTS expected_arrival_date date;      -- old rows are empty
ALTER TABLE supplier_shipment ADD COLUMN IF NOT EXISTS received_at timestamptz;
ALTER TABLE supplier_shipment ADD COLUMN IF NOT EXISTS received_by_ops_user_id uuid;
ALTER TABLE supplier_shipment ALTER COLUMN carrier DROP NOT NULL;
ALTER TABLE supplier_shipment ALTER COLUMN tracking_no DROP NOT NULL;
ALTER TABLE supplier_shipment DROP CONSTRAINT IF EXISTS supplier_shipment_method_chk;
ALTER TABLE supplier_shipment ADD CONSTRAINT supplier_shipment_method_chk CHECK (
    (method = 'COURIER' AND carrier IS NOT NULL AND tracking_no IS NOT NULL)
 OR (method = 'SELF' AND driver_name IS NOT NULL AND driver_phone IS NOT NULL));
-- Backfill: existing shipments count as received (default 9). Scoped with WHERE, touches old rows only.
UPDATE supplier_shipment SET received_at = shipped_at WHERE received_at IS NULL;
```

The last `UPDATE` is a data write. **Approving this plan approves this statement.**

### Backend (`backend/src/main/java/com/mfg/domain/order/`)

- **`SupplierShipment.java`:**
  - add a `Method` enum and the new fields;
  - split the constructor into two static factories, courier and self-delivery;
  - add `receive(opsUserId, now)`, which throws a conflict if already received.
- **`SupplierProductionController.ShipRequest`:**
  - becomes `method` + optional `carrier` / `trackingNo` / `driverName` / `driverPhone` + required `expectedArrivalDate`;
  - the controller checks the required fields per method;
  - error codes: `production.ship_courier_fields` / `production.ship_self_fields` / `production.arrival_in_past`.
- **`ProductionService`:**
  - `ship(...)` takes the new input;
  - new `receive(supplierOrderId, shipmentId, opsUserId)`;
  - `qc(...)` adds a guard: if the line's shipment has no `receivedAt`, throw `production.not_received`.
- **`OpsProductionController`:** new `POST /ops/production/{id}/shipments/{shipmentId}/receive`.
  - The path prefix comes from config, following the controller's existing style.
- **`DispatchViews.Shipment`:** the whitelist adds `method`, `driverName`, `driverPhone`, `expectedArrivalDate` and `receivedAt`.
  - Ops and supplier share this view. The supplier only sees its own shipments, and lookups are already scoped by `supplierOrgId`.
- **`SupplierOrderViews.shipmentsOf`:** fills the new fields.
- **`DispatchService`:** new `allocateWhole(List<UUID> customerOrderPartIds, UUID opsOrderIdOrNull, UUID opsUserId)`. It runs in one transaction and is all-or-nothing:
  - every line must exist, belong to a CONFIRMED order, and not be allocated yet;
  - the target must be ASSEMBLING; if no target is given, a new production order is created first.
  - It reuses the per-line checks in `allocate` (`lockLine` / `existsByUpstreamPartId` / `lockAllAssembling`) and saves each line as one `OpsOrderPart` at full quantity.
- **`OpsDispatchController`:**
  - `POST /ops/dispatch/allocate-batch` with `{ customerOrderPartIds (1–100), opsOrderId? }`;
  - `POST /ops/dispatch/allocate-order` with `{ customerOrderId, opsOrderId? }`. The server collects that order's unallocated lines and calls the same method.

### Frontend (`portal/src/`)

- **`pages/supplier/OrdersPage.tsx`, ship modal:**
  - at the top, a method toggle between 快递物流 and 自送;
  - courier/freight shows carrier + tracking no., self-delivery shows driver + phone;
  - expected arrival date for both, with past dates disabled, using the date input the customer order page already has.
- **Shipment line, shared by supplier and ops:** courier shows `carrier trackingNo · shipped time`. Self-delivery shows `自送 · name phone · shipped time`. Both then add `预计 MM-DD` and either `已收到 · time` or `运输中`.
- **`pages/ops/ProductionPage.tsx`:**
  - each batch not yet received gets an "已收到" button, with a confirm step;
  - the QC inputs only show for lines whose shipment is received;
  - a line not yet received shows the pill "运输中", computed on the frontend from `shipments[].lineIds` + `receivedAt`;
  - this pill change only affects the ops and supplier pages; the customer side is untouched.
- **`pages/ops/DispatchPage.tsx`:**
  - a tick column on the left;
  - with rows ticked, a bar appears above the table: "已选 N 行 · 批量分配 · 清除";
  - the group header row has the "整单分配" button;
  - both open the same picker: assembling production orders (single choice) + "新建一张";
  - after confirming, it reuses the existing `.nextstep` banner ("已分进 1 张生产订单… 去派出").
- **`services/`:**
  - `shipSupplierOrder` changes signature;
  - add `receiveShipment`, `allocateBatch` and `allocateOrder`.
- **`i18n/strings.ts`:** add the new zh/en strings.
  - Leave `t.shipping.carrier`/`trackingNo`, used by the platform-to-customer shipment (`ShippingCard`), unchanged.

### Not changed

- The platform-to-customer shipment (`ShippingCard`/`CustomerShippingController`).
- The customer's part status.
- Filtering.

## Order (TDD: write the failing test first, then the code)

1. Migration + `schema.sql`, then build an empty DB from scratch to check that the migrations run.
2. Add tests to `ProductionFlowIT`, confirm they fail, then implement:
   - self-delivery ship;
   - courier ship missing fields → 400;
   - expected arrival date in the past → 400;
   - QC before receipt → 409;
   - receive and then QC passes;
   - receiving twice → 409.
3. Add tests to `DispatchFlowIT`, confirm they fail, then implement:
   - batch into an existing production order;
   - batch with "create new";
   - one line already allocated → whole call fails and nothing is written;
   - allocate whole order across pages.
4. Frontend services + three pages + i18n, then `npm run build`.
5. Write `2-implementation-plan.md` / `3-changelog.md` in the changelog folder.

## Verification

- `cd backend && mvn verify -Dit.test='com.mfg.domain.order.**'` (start `docker compose up -d` first). Then run `mvn verify` in full before committing.
- `cd portal && npm run build` (includes `tsc -b`) and `npm test`.
- `.githooks/pre-commit`.
- Rebuild the local DB from scratch and run the migrations, following `database/migrations/README.md`.
- Walk through it in the local browser. Supplier: self-delivery ship. Ops: received → QC. Ops: tick 3 rows and batch allocate, and allocate a whole order. Screenshots go to the user.
- After going live, the user restarts, then walk through it again on production. Production test data is not cleaned up.

## Risks

- **Changed ship API shape:** the frontend and backend deploy together in one jar, so old clients are not an issue.
- **QC newly needs a receipt:** shipments made from the old frontend during a rollback window are not received, so ops has to click once for them. This is expected.
- **Whole-order allocation on a large order:** at most 100 lines per call. An order with more lines than that is rejected with a prompt.
