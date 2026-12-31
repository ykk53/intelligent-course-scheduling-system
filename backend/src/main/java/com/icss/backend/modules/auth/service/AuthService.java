package com.icss.backend.modules.auth.service;

import com.icss.backend.modules.auth.dto.CurrentUserResponse;
import com.icss.backend.modules.auth.dto.LoginRequest;
import com.icss.backend.modules.auth.dto.LoginResponse;

public interface AuthService {

    LoginResponse login(LoginRequest request);

    CurrentUserResponse currentUser();
}
