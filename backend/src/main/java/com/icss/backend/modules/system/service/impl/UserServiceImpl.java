package com.icss.backend.modules.system.service.impl;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.system.dto.UserCreateRequest;
import com.icss.backend.modules.system.dto.UserVO;
import com.icss.backend.modules.system.entity.SysUser;
import com.icss.backend.modules.system.repository.SysUserRepository;
import com.icss.backend.modules.system.service.UserService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

@Service
public class UserServiceImpl implements UserService {

    private final SysUserRepository userRepository;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public UserServiceImpl(SysUserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Override
    public List<UserVO> listUsers() {
        return userRepository.findAll()
                .stream()
                .map(this::toVO)
                .collect(Collectors.toList());
    }

    @Override
    public UserVO createUser(UserCreateRequest request) {
        userRepository.findByUsername(request.getUsername()).ifPresent(user -> {
            throw new BusinessException(4002, "username already exists");
        });

        SysUser user = new SysUser();
        user.setUsername(request.getUsername());
        user.setPasswordHash(encodePassword(request.getPasswordHash()));
        user.setDisplayName(request.getDisplayName());
        user.setIsEnabled(1);
        SysUser saved = userRepository.save(user);
        return toVO(saved);
    }

    private String encodePassword(String rawPassword) {
        if (rawPassword == null || rawPassword.isBlank()) {
            return rawPassword;
        }
        if (rawPassword.startsWith("$2a$") || rawPassword.startsWith("$2b$") || rawPassword.startsWith("$2y$")) {
            return rawPassword;
        }
        return passwordEncoder.encode(rawPassword);
    }

    private UserVO toVO(SysUser user) {
        return new UserVO(
                user.getId(),
                user.getUsername(),
                user.getDisplayName(),
                user.getIsEnabled(),
                user.getCreatedAt()
        );
    }
}
