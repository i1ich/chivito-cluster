-- When the order id was last added to the Redis stream. The re-queue job
-- uses it to find orders that were saved but never reached the kitchen.
ALTER TABLE orders ADD COLUMN queued_at timestamptz;
UPDATE orders SET queued_at = created_at WHERE queued_at IS NULL;
