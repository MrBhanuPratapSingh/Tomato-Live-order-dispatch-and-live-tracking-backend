-- M9: Allow REFUND_PENDING payment status when a PAID order is cancelled.
-- Never implies a refund has been processed; tracks pending manual/provider refund action.

ALTER TABLE orders
    DROP CONSTRAINT chk_orders_payment_status,
    ADD CONSTRAINT chk_orders_payment_status CHECK (
        payment_status IN ('PENDING', 'PAID', 'REFUND_PENDING')
    );
