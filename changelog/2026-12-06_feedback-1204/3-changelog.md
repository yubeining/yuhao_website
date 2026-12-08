# 12-4 feedback #9 / #10 / #12: what changed

The requirement is in `1-requirement.md` and the approved plan in `2-implementation-plan.md`. All nine defaults in the plan were built as written.

## Database

- New migration `2026-12-06_01_shipment-method-receipt.sql`, synced to `schema.sql`. It adds these columns to `supplier_shipment`:
  - `method` (NOT NULL, default `COURIER`);
  - `driver_name` and `driver_phone`;
  - `expected_arrival_date`;
  - `received_at` and `received_by_ops_user_id`.
- `carrier` and `tracking_no` become nullable. A CHECK constraint `supplier_shipment_method_chk` requires carrier + tracking for COURIER and driver + phone for SELF.
- Backfill: existing shipments get `received_at = shipped_at`, so in-flight orders keep their QC flow. The UPDATE is scoped with `WHERE received_at IS NULL`.
- The change is backward compatible. A v1 jar still inserts COURIER rows with carrier and tracking no.
- From-scratch check: the full migration chain builds an empty database. My migration also re-runs cleanly on its own. A second full pass fails on an older migration (`2026-08-02_02_part-and-drawing.sql`); that failure predates this change and is not touched here.

## Backend (`domain/order`)

### Shipping

- `SupplierShipment` has a `Method` enum (COURIER / SELF) and two factories, `courier(...)` and `self(...)`.
- `receive(opsUserId, now)` records the receipt. A second call returns 409 `production.already_received`.
- `POST /supplier/orders/{id}/ship` takes `method`, `carrier`/`trackingNo` or `driverName`/`driverPhone`, and a required `expectedArrivalDate`. The controller checks:
  - `production.ship_method_invalid`;
  - `production.ship_courier_fields` / `production.ship_self_fields`;
  - `production.arrival_in_past`: the date is earlier than UTC today minus one day. The one day covers suppliers ahead of UTC.
- The phone number is only checked for being non-empty.

### Receipt

- New endpoint `POST /ops/supplier-orders/{id}/shipments/{shipmentId}/receive`. The shipment is looked up together with its supplier order id, so a shipment from another order returns 404 `production.shipment_not_found`.
- QC now requires the line's shipment to be received. Otherwise it returns 409 `production.not_received`.

### Shipment view

- The `Shipment` view adds `method`, `driverName`, `driverPhone`, `expectedArrivalDate` and `receivedAt`.
- The id of the ops user who clicked is stored but not exposed.

### Allocation

- New endpoint `POST /ops/dispatch/allocate-batch` takes `{customerOrderPartIds (1–100), opsOrderId?}`.
- New endpoint `POST /ops/dispatch/allocate-order` takes `{customerOrderId, opsOrderId?}`. It collects all unallocated lines across every pool page. An order with more than 100 lines is rejected with `dispatch.batch_too_large`.
- Both run in one transaction and are all-or-nothing:
  - every line goes in at full quantity;
  - a duplicate id → `dispatch.duplicate_line`;
  - a line already allocated → `dispatch.line_allocated`;
  - an order with nothing left → `dispatch.nothing_to_allocate`;
  - with no `opsOrderId`, a new production order is created.
- Customer orders are locked in sorted id order. `lockConfirmed` was pulled out of `lockLine` so both paths share it.

## Frontend

- **Supplier ship modal:**
  - a toggle between 快递物流 and 自送;
  - the matching fields for each method;
  - the expected arrival date uses the shared `DatePicker`, with past days disabled.
- **Shipment line:** shown the same way to supplier and ops (`shipmentHead` / `shipmentText` in `dispatchStatus.ts`), ending in 已收到 · time or 运输中. Lines in an unreceived batch show the pill 运输中.
- **Ops production page:**
  - each unreceived batch has an 已收到 button with a confirm step;
  - QC inputs only appear once the line's batch is received.
- **Ops dispatch page:**
  - a tick column;
  - when rows are ticked, 已选 N 行 · 批量分配 · 清除 appears in the card header;
  - a header row per customer order with 整单分配;
  - one picker for both: the assembling orders or 新建一张;
  - after allocating, the existing next-step banner.
- **i18n:** zh/en strings for the new UI and every new error code.

### Fixed during the local walkthrough

- **Date picker hidden in a modal.** The `.dp-pop` popup had z-index 40, under `.modal-mask` (70), so the calendar opened behind the ship modal. It is now 75. This is the first DatePicker used inside a modal; the other three pages are unaffected.
- **Table jumped when the first row was ticked.** The selection bar was a separate row above the table, which pushed it about 40px down, so the next click missed its row. The bar moved into the card header, with `margin-block:-4px` so the header height does not change. Measured shift is now 0.
- **Receipt confirm text** repeated "· 运输中". It now uses `shipmentHead` (no status) followed by "。".

### Found by the follow-up tests (2026-12-08)

- **Empty last page after allocating.** Allocating a whole order from the last page of the to-dispatch list left the page empty: the header said "1 行" while the body said "没有待派的零件", and the remaining line sat out of view on page 1. The page now falls back to the last page that still has lines.
- **Added tests.** 8 ITs cover the gaps in `docs/test-cases/feedback-1204.md`. `DispatchFlowIT.poolLineIds` now reads every page, because one of the new tests leaves a 101-line order in the shared test database. The migration backfill and CHECK constraint were checked on a scratch database built from the real migration files.

## Verification (2026-12-06)

| Check | Result |
|---|---|
| `mvn verify -Dit.test='com.mfg.domain.order.**'` | `ProductionFlowIT` 11/0, `DispatchFlowIT` 16/0 |
| `mvn verify` (full) | exit 0: surefire 140/0, failsafe 227/0 |
| `npm run build` (incl. `tsc -b`), after the walkthrough fixes | exit 0 |
| `npx vitest run` | 58 passed |
| Local browser walkthrough | Done end to end for all three flows: supplier self-delivery ship → ops 已收到 → QC inputs appear; tick 3 rows → batch into a new order (3 lines / 34 pcs); 整单分配 into that existing order (5 lines / 52 pcs). |

`.githooks/pre-commit` only checks staged files, so it runs at commit time.

## Deploy checklist

1. Deploy the jar. The migration runs on boot. It is a single file with ALTER statements plus one scoped UPDATE, so no `HEALTH_TIMEOUT` change is needed.
2. Run the same three flows on production with test data. Production test data is not cleaned up.
3. If the deploy rolls back to v1: v1 keeps working against the new schema. Any shipment made by v2 before the rollback already has its receipt state, and v1 ignores it.

## Left open

- **Filtering the to-dispatch list (#12).** Waiting for the business team to say which fields.
- **#3/#4/#5/#6/#7/#8/#11/#13.** See "Waiting for the business team" in `1-requirement.md`.
- **Pre-existing UI issues, not changed:**
  - In the ops production card, the shipment text sits in a quarter-width field and wraps over 4–5 lines. Making it full width needs a new prop on `Fld`.
  - Dispatch page errors (for example 请选一张生产订单) show in the banner at the page top, out of view while the picker is scrolled into view. The per-row 分配 picker has the same behaviour.
- **en strings:** the en block lacked some pre-existing `production.*` codes. The new codes were added; the old gap is untouched.

## Found on the production run (2026-12-08)

Every case that could run on production passed. Two small issues were fixed afterwards:

- **Long driver name overflowed the card.** A 100-char name with no spaces ran past the card edge on the supplier orders page and the ops production page. `.fld .v` now has `overflow-wrap:anywhere`, so it breaks only when a word cannot fit.
- **Wrong error code for a missing order.** `allocate-order` with an unknown order returned `order.line_not_found`. `lockConfirmed` now throws `order.not_found` (an existing code that has zh/en strings). This also covers lines whose order is not submitted. `DispatchFlowIT.batchAndWholeOrderAllocationGuards` asserts the code.

Checks: `DispatchFlowIT` 20/0, `ProductionFlowIT` 15/0, `npm run build` exit 0.
