package com.icss.backend.common.security;

import java.lang.annotation.*;

/** A dedicated service-authenticated handler, never a public URL exemption. */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface InternalServiceEndpoint { }
