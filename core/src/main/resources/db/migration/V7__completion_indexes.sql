-- FIXES F-07: autocomplete looks up distinct models and part numbers. Expand-only.
ALTER TABLE items
  ADD KEY ix_model (model),
  ADD KEY ix_part (part_number);
