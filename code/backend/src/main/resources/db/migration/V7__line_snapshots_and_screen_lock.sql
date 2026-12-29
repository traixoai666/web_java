-- V7: hoàn tất snapshot dòng hóa đơn (cột đã có từ V5) và lưu trạng thái khóa màn hình theo phiên ca.
-- Các dòng lập sau V5 chưa có snapshot: chụp lại theo danh mục hiện tại.
UPDATE invoice_lines SET sku_code = (SELECT s.code FROM skus s WHERE s.id = invoice_lines.sku_id),
    item_unit = (SELECT s.unit FROM skus s WHERE s.id = invoice_lines.sku_id),
    item_name = (SELECT TRIM(p.name || ' ' || s.variant) FROM skus s JOIN products p ON p.id = s.product_id WHERE s.id = invoice_lines.sku_id)
WHERE item_name IS NULL;

ALTER TABLE shift_sessions ADD COLUMN screen_locked BOOLEAN NOT NULL DEFAULT FALSE;
