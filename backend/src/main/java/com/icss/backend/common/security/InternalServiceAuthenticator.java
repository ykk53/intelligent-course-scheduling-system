package com.icss.backend.common.security;

public interface InternalServiceAuthenticator {
    UserSession authenticate(String serviceKey, String contextRef);
}
