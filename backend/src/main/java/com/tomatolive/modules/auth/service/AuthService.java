package com.tomatolive.modules.auth.service;

import com.tomatolive.modules.auth.dto.AuthResponse;
import com.tomatolive.modules.auth.dto.LoginRequest;
import com.tomatolive.modules.auth.dto.RegisterRequest;

/**
 * Defines authentication operations for Tomato Live.
 */
public interface AuthService {

    AuthResponse register(RegisterRequest request);

    AuthResponse login(LoginRequest request);
}
