package com.icss.backend.modules.system.service;

import com.icss.backend.modules.system.dto.UserCreateRequest;
import com.icss.backend.modules.system.dto.UserVO;

import java.util.List;

public interface UserService {

    List<UserVO> listUsers();

    UserVO createUser(UserCreateRequest request);
}

