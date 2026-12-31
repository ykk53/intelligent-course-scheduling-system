package com.icss.backend.modules.auth.service.impl;

import com.icss.backend.common.security.JwtProperties;
import com.icss.backend.common.security.JwtTokenService;
import com.icss.backend.modules.auth.dto.LoginRequest;
import com.icss.backend.modules.auth.dto.LoginResponse;
import com.icss.backend.modules.system.entity.SysUser;
import com.icss.backend.modules.system.repository.SysRoleRepository;
import com.icss.backend.modules.system.repository.SysUserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AuthServiceImplTest {

    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    @Test
    void loginRejectsUnknownAdminAccount() {
        SysUserRepository userRepository = Mockito.mock(SysUserRepository.class);
        SysRoleRepository roleRepository = Mockito.mock(SysRoleRepository.class);
        AuthServiceImpl authService = new AuthServiceImpl(
                userRepository,
                roleRepository,
                jwtTokenService());

        org.junit.jupiter.api.Assertions.assertThrows(com.icss.backend.common.exception.BusinessException.class,
                () -> authService.login(loginRequest("admin", "removed-for-publication")));
        verify(userRepository).findByUsername("admin");
        verifyNoInteractions(roleRepository);
    }

    @Test
    void loginAcceptsPlaintextPasswordAndMigratesItToBcrypt() {
        SysUserRepository userRepository = Mockito.mock(SysUserRepository.class);
        SysRoleRepository roleRepository = Mockito.mock(SysRoleRepository.class);
        AuthServiceImpl authService = new AuthServiceImpl(
                userRepository,
                roleRepository,
                jwtTokenService());

        SysUser user = enabledUser("teacher01", "removed-for-publication");
        when(userRepository.findByUsername("teacher01")).thenReturn(Optional.of(user));
        when(roleRepository.findRoleCodesByUserId(1L)).thenReturn(List.of("ADMIN"));

        LoginResponse response = authService.login(loginRequest("teacher01", "removed-for-publication"));

        assertEquals("teacher01", response.getUsername());

        ArgumentCaptor<SysUser> savedUserCaptor = ArgumentCaptor.forClass(SysUser.class);
        verify(userRepository).save(savedUserCaptor.capture());
        String migratedHash = savedUserCaptor.getValue().getPasswordHash();
        assertNotEquals("removed-for-publication", migratedHash);
        assertTrue(passwordEncoder.matches("removed-for-publication", migratedHash));
    }

    @Test
    void loginStillWorksWithExistingBcryptPassword() {
        SysUserRepository userRepository = Mockito.mock(SysUserRepository.class);
        SysRoleRepository roleRepository = Mockito.mock(SysRoleRepository.class);
        AuthServiceImpl authService = new AuthServiceImpl(
                userRepository,
                roleRepository,
                jwtTokenService());
        String encoded = passwordEncoder.encode("removed-for-publication");
        SysUser user = enabledUser("teacher01", encoded);
        when(userRepository.findByUsername("teacher01")).thenReturn(Optional.of(user));
        when(roleRepository.findRoleCodesByUserId(1L)).thenReturn(List.of("ADMIN"));

        LoginResponse response = authService.login(loginRequest("teacher01", "removed-for-publication"));

        assertEquals("teacher01", response.getUsername());

        ArgumentCaptor<SysUser> savedUserCaptor = ArgumentCaptor.forClass(SysUser.class);
        verify(userRepository).save(savedUserCaptor.capture());
        assertEquals(encoded, savedUserCaptor.getValue().getPasswordHash());
    }

    private SysUser enabledUser(String username, String passwordHash) {
        SysUser user = new SysUser();
        user.setId(1L);
        user.setUsername(username);
        user.setPasswordHash(passwordHash);
        user.setDisplayName("Admin");
        user.setIsEnabled(1);
        return user;
    }

    private LoginRequest loginRequest(String username, String password) {
        LoginRequest request = new LoginRequest();
        request.setUsername(username);
        request.setPassword(password);
        return request;
    }

    private JwtTokenService jwtTokenService() {
        JwtProperties properties = new JwtProperties();
        properties.setSecret("01234567890123456789012345678901");
        properties.setExpireMinutes(60);
        return new JwtTokenService(properties);
    }
}
