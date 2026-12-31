package com.icss.backend.modules.system.controller;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.modules.system.dto.UserCreateRequest;
import com.icss.backend.modules.system.dto.UserVO;
import com.icss.backend.modules.system.service.UserService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@com.icss.backend.common.security.RequireRole({"ADMIN"})
@RestController
@RequestMapping("/api/users")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping
    public ApiResponse<List<UserVO>> listUsers() {
        return ApiResponse.success(userService.listUsers());
    }

    @PostMapping
    public ApiResponse<UserVO> createUser(@RequestBody @Valid UserCreateRequest request) {
        return ApiResponse.success("created", userService.createUser(request));
    }
}
