-- A10: once verified catalog copies have been retired, list V3 storage
-- cannot accept catalog records or product tombstones again.
BEGIN;
LOCK TABLE buylist_private.list_rows_v3 IN SHARE ROW EXCLUSIVE MODE;
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM buylist_private.list_rows_v3
        WHERE section IN ('products','product_barcodes','custom_products','stores','custom_barcodes','store_products')
            OR (section='tombs' AND row_key LIKE '1:5%')
    ) THEN RAISE EXCEPTION 'A10 retirement incomplete: active catalog rows remain'; END IF;
    IF EXISTS (
        SELECT 1 FROM buylist_private.retired_list_catalog_rows_v3
        WHERE payload_hash<>buylist_private.list_rows_hash_v3(payload)
    ) THEN RAISE EXCEPTION 'A10 recovery archive digest mismatch'; END IF;
    IF EXISTS (
        SELECT 1 FROM buylist_private.list_rows_state_v3 v
        WHERE v.digest<>buylist_private.list_rows_digest_v3(v.list_id)
    ) THEN RAISE EXCEPTION 'A10 active list digest mismatch'; END IF;
END;
$$;
ALTER TABLE buylist_private.list_rows_v3 ADD CONSTRAINT list_rows_v3_private_sections_only
    CHECK (section IN ('users','items','history','hidden','archives','tombs','receipts','receipt_links')
        AND (section<>'tombs' OR row_key NOT LIKE '1:5%'));
-- The one-time retirement operator is no longer needed. Its original
-- bytes and proofs remain in the private recovery archive.
DROP FUNCTION buylist_private.retire_verified_list_catalog_rows_v3(text,jsonb);
COMMIT;

