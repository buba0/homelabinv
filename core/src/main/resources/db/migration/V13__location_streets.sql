-- Streets above sites/addresses (DECISIONS.md, 2026-12-10): street → address → buildings (house, garage).
-- Expand-only (SPEC-UPDATE 6.2). The `type` ENUM is NOT changed: schema-12 clients map every row
-- with Enum.valueOf, so an unknown `type` value would break their whole location tree, read-only
-- or not. A street is stored as type = 'site' plus `kind` = 'street'. Readers trust `kind` only
-- while `type` is still 'site' (an older client that changes the type leaves `kind` behind).
-- A later MAJOR release can add 'street' to `type` and drop `kind` (contract).
-- schema.min_client_schema stays where it is.
ALTER TABLE locations
  ADD COLUMN kind ENUM('street') NULL AFTER type;
