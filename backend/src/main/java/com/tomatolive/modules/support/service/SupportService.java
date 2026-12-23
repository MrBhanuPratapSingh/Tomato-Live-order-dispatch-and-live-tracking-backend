package com.tomatolive.modules.support.service;

import com.tomatolive.modules.support.dto.SupportAskRequest;
import com.tomatolive.modules.support.dto.SupportAskResponse;
import com.tomatolive.security.CustomUserDetails;

/**
 * Orchestrates authorized order diagnostics, delay classification, and grounded answer generation.
 */
public interface SupportService {

    SupportAskResponse ask(CustomUserDetails actor, SupportAskRequest request);
}
