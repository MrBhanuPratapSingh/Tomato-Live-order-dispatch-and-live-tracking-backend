package com.tomatolive.modules.tracking.dto;

import com.tomatolive.modules.tracking.enums.EtaPhase;

/**
 * Estimated time of arrival and distance information for a tracked order.
 */
public record EtaInfoDto(
        Integer etaMinutes,
        Double distanceKm,
        EtaPhase etaPhase,
        String method
) {
}
