package com.tomatolive.modules.support.service;

import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.support.dto.DelayClassification;
import com.tomatolive.modules.support.dto.DispatchDiagnostics;
import com.tomatolive.modules.support.dto.GeneratedAnswer;
import com.tomatolive.modules.support.dto.OrderDiagnostics;
import com.tomatolive.modules.support.dto.PaymentDiagnostics;
import com.tomatolive.modules.support.enums.DelayReason;
import com.tomatolive.modules.tracking.dto.EtaInfoDto;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Always-available deterministic answer generator grounded strictly in verified
 * {@link OrderDiagnostics} and {@link DelayClassification}. Never invents status,
 * rider details, timestamps, locations, or ETA values.
 */
@Component
public class DeterministicSupportAnswerGenerator implements SupportAnswerGenerator {

    @Override
    public GeneratedAnswer generateAnswer(
            String question,
            OrderDiagnostics diagnostics,
            DelayClassification classification
    ) {
        if (diagnostics == null || diagnostics.trackingSnapshot() == null) {
            return new GeneratedAnswer(
                    "I could not verify details for this order right now.",
                    GeneratedAnswer.SOURCE_DETERMINISTIC
            );
        }

        String normalized = question != null ? question.trim().toLowerCase(Locale.ROOT) : "";
        OrderTrackingSnapshot snapshot = diagnostics.trackingSnapshot();
        PaymentDiagnostics payment = diagnostics.payment();
        DispatchDiagnostics dispatch = diagnostics.dispatch();

        String answer;
        if (isPaymentQuestion(normalized)) {
            answer = buildPaymentAnswer(snapshot, payment);
        } else if (isRiderAssignmentQuestion(normalized)) {
            answer = buildRiderAssignmentAnswer(snapshot, dispatch, classification);
        } else if (isDelayQuestion(normalized)) {
            answer = buildDelayAnswer(snapshot, dispatch, classification);
        } else {
            answer = buildStatusAndLocationAnswer(snapshot, payment, classification);
        }

        return new GeneratedAnswer(answer, GeneratedAnswer.SOURCE_DETERMINISTIC);
    }

    private String buildPaymentAnswer(OrderTrackingSnapshot snapshot, PaymentDiagnostics payment) {
        if (payment == null || payment.paymentStatus() == null) {
            return "Order status is " + snapshot.status() + ", but payment status is currently unavailable.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Your order's payment status is ").append(payment.paymentStatus()).append(". ");
        sb.append("The current order status is ").append(snapshot.status()).append(".");
        if (payment.webhookEventCount() > 0 && payment.latestProcessingStatus() != null) {
            sb.append(" (Latest recorded payment event: ").append(payment.latestProcessingStatus()).append(".)");
        } else if (snapshot.status() == OrderStatus.PLACED) {
            sb.append(" No confirmed payment webhook has been recorded yet, so the order cannot be accepted until payment is confirmed.");
        }
        return sb.toString();
    }

    private String buildRiderAssignmentAnswer(
            OrderTrackingSnapshot snapshot,
            DispatchDiagnostics dispatch,
            DelayClassification classification
    ) {
        StringBuilder sb = new StringBuilder();
        if (snapshot.assignedRiderId() != null) {
            sb.append("Yes, a rider has been assigned to your order (status: ").append(snapshot.status()).append("). ");
            if (snapshot.riderOnline()) {
                sb.append("The rider is currently online. ");
                appendEtaClause(sb, snapshot.eta());
            } else {
                sb.append("However, the rider is currently offline and live location and ETA are unavailable.");
            }
            return sb.toString().trim();
        }

        sb.append("No rider is currently assigned to your order (status: ").append(snapshot.status()).append("). ");
        if (dispatch != null) {
            sb.append("Dispatch attempts so far: ").append(dispatch.totalOffers())
                    .append(" total (").append(dispatch.pendingOffers()).append(" pending, ")
                    .append(dispatch.expiredOffers()).append(" expired, ")
                    .append(dispatch.rejectedOffers()).append(" rejected). ");
        }
        if (classification != null && classification.reason() == DelayReason.MISSING_RESTAURANT_LOCATION) {
            sb.append("Dispatch is blocked because the restaurant pickup location is not configured.");
        } else if (classification != null && classification.reason() == DelayReason.NO_NEARBY_RIDERS) {
            sb.append("No online riders are currently available within the dispatch search radius.");
        } else {
            sb.append("ETA is currently unavailable.");
        }
        return sb.toString().trim();
    }

    private String buildDelayAnswer(
            OrderTrackingSnapshot snapshot,
            DispatchDiagnostics dispatch,
            DelayClassification classification
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("Your order is currently ").append(snapshot.status()).append(". ");
        if (classification != null && classification.summary() != null && !classification.summary().isBlank()) {
            sb.append("Reason: ").append(classification.reason()).append(" — ").append(classification.summary()).append(" ");
        }
        if (dispatch != null && snapshot.status() == OrderStatus.READY && snapshot.assignedRiderId() == null) {
            sb.append("Offer summary: ").append(dispatch.totalOffers())
                    .append(" total (").append(dispatch.pendingOffers()).append(" pending, ")
                    .append(dispatch.expiredOffers()).append(" expired, ")
                    .append(dispatch.rejectedOffers()).append(" rejected). ");
        }
        appendEtaClause(sb, snapshot.eta());
        return sb.toString().trim();
    }

    private String buildStatusAndLocationAnswer(
            OrderTrackingSnapshot snapshot,
            PaymentDiagnostics payment,
            DelayClassification classification
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("Your order is currently ").append(snapshot.status());
        if (payment != null && payment.paymentStatus() != null) {
            sb.append(" (payment: ").append(payment.paymentStatus()).append(")");
        }
        sb.append(". ");

        if (snapshot.status() == OrderStatus.DELIVERED) {
            sb.append("Your order has been delivered.");
            return sb.toString();
        }
        if (snapshot.status() == OrderStatus.CANCELLED) {
            sb.append("This order has been cancelled.");
            return sb.toString();
        }

        if (snapshot.assignedRiderId() == null) {
            sb.append("No rider is assigned yet, so live rider location is unavailable. ");
        } else if (snapshot.riderOnline()) {
            sb.append("Your assigned rider is currently online. ");
        } else {
            sb.append("Your assigned rider is currently offline, so live rider location is unavailable. ");
        }

        appendEtaClause(sb, snapshot.eta());

        if (classification != null && classification.reason() != DelayReason.ON_TRACK
                && classification.reason() != DelayReason.UNKNOWN
                && classification.summary() != null) {
            sb.append(" ").append(classification.summary());
        }
        return sb.toString().trim();
    }

    private void appendEtaClause(StringBuilder sb, EtaInfoDto eta) {
        if (eta == null || eta.etaMinutes() == null) {
            sb.append("ETA is currently unavailable.");
            return;
        }
        if (eta.etaMinutes() == 0) {
            sb.append("Estimated arrival is now (0 minutes).");
            return;
        }
        sb.append("Current estimated time to delivery is approximately ")
                .append(eta.etaMinutes()).append(eta.etaMinutes() == 1 ? " minute." : " minutes.");
    }

    private boolean isPaymentQuestion(String q) {
        return q.contains("payment") || q.contains("paid") || q.contains("pay")
                || q.contains("charge") || q.contains("refund") || q.contains("transaction");
    }

    private boolean isRiderAssignmentQuestion(String q) {
        return q.contains("assign") || q.contains("rider") || q.contains("driver")
                || q.contains("courier") || q.contains("who is delivering");
    }

    private boolean isDelayQuestion(String q) {
        return q.contains("late") || q.contains("delay") || q.contains("slow")
                || q.contains("why") || q.contains("taking long") || q.contains("stuck");
    }
}
