package com.icss.backend.modules.agent.service;

import com.icss.backend.common.exception.BusinessException;

/** Closed diagnostic categories; never return raw arguments or exception details to the model. */
public class RuntimeToolArgumentException extends BusinessException {
    public enum Reason { SOURCE_SCOPE_MISMATCH, ROW_SOURCE_MISMATCH, COMPLETE_COURSE_REQUIRED }
    private final Reason reason;
    public RuntimeToolArgumentException(Reason reason) {
        super(reason==Reason.COMPLETE_COURSE_REQUIRED?4002:4001,reason==Reason.COMPLETE_COURSE_REQUIRED?"课表行未唯一对应完整实际课节，请读取完整课程范围":"来源与查询范围不一致");this.reason=reason;
    }
    public String safeCode(){return reason.name().toLowerCase(java.util.Locale.ROOT);}
}
