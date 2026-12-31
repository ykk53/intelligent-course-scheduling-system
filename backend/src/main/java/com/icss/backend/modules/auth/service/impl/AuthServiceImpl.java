package com.icss.backend.modules.auth.service.impl;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.common.security.JwtTokenService;
import com.icss.backend.common.security.UserSession;
import com.icss.backend.modules.auth.dto.CurrentUserResponse;
import com.icss.backend.modules.auth.dto.LoginRequest;
import com.icss.backend.modules.auth.dto.LoginResponse;
import com.icss.backend.modules.auth.service.AuthService;
import com.icss.backend.modules.system.entity.SysUser;
import com.icss.backend.modules.system.repository.SysRoleRepository;
import com.icss.backend.modules.system.repository.SysUserRepository;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
public class AuthServiceImpl implements AuthService {

    private final SysUserRepository userRepository;
    private final SysRoleRepository roleRepository;
    private final JwtTokenService jwtTokenService;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public AuthServiceImpl(SysUserRepository userRepository, SysRoleRepository roleRepository,
                           JwtTokenService jwtTokenService) {
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.jwtTokenService = jwtTokenService;
    }

    @Override
    public LoginResponse login(LoginRequest request) {
        SysUser user = userRepository.findByUsername(request.getUsername())
                .orElseThrow(() -> new BusinessException(4011, "username or password is incorrect"));

        if (user.getIsEnabled() == null || user.getIsEnabled() != 1) {
            throw new BusinessException(4012, "account is disabled");
        }

        if (!verifyPassword(request.getPassword(), user.getPasswordHash())) {
            throw new BusinessException(4011, "username or password is incorrect");
        }

        if (!isBcryptHash(user.getPasswordHash())) {
            user.setPasswordHash(passwordEncoder.encode(request.getPassword()));
        }

        List<String> roleCodes = roleRepository.findRoleCodesByUserId(user.getId());
        Set<String> roles = new HashSet<>(roleCodes);
        if (roles.isEmpty()) {
            roles.add("USER");
        }

        UserSession session = new UserSession();
        session.setUserId(user.getId());
        session.setUsername(user.getUsername());
        session.setDisplayName(user.getDisplayName());
        session.setRoles(roles);

        user.setLastLoginAt(LocalDateTime.now());
        userRepository.save(user);

        LoginResponse response = new LoginResponse();
        response.setAccessToken(jwtTokenService.createToken(session));
        response.setRefreshToken("");
        response.setUsername(user.getUsername());
        return response;
    }

    @Override
    public CurrentUserResponse currentUser() {
        UserSession session = AuthContext.get();
        if (session == null || !StringUtils.hasText(session.getUsername())) {
            throw new BusinessException(4010, "authentication required");
        }

        CurrentUserResponse response = new CurrentUserResponse();
        response.setUserId(session.getUserId());
        response.setUsername(session.getUsername());
        response.setDisplayName(session.getDisplayName());
        response.setRoles(session.getRoles());
        return response;
    }

    private boolean verifyPassword(String inputPassword, String storedPasswordHash) {
        if (!StringUtils.hasText(storedPasswordHash)) {
            return false;
        }
        if (isBcryptHash(storedPasswordHash)) {
            return passwordEncoder.matches(inputPassword, storedPasswordHash);
        }
        return storedPasswordHash.equals(inputPassword);
    }

    private boolean isBcryptHash(String value) {
        return value != null && (value.startsWith("$2a$") || value.startsWith("$2b$") || value.startsWith("$2y$"));
    }
}
