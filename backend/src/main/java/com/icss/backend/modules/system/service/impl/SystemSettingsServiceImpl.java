package com.icss.backend.modules.system.service.impl;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.modules.system.dto.ScheduleRules;
import com.icss.backend.modules.system.entity.SystemSettings;
import com.icss.backend.modules.system.repository.SystemSettingsRepository;
import com.icss.backend.modules.system.service.SystemSettingsService;
import jakarta.validation.Validator;
import java.time.LocalDateTime;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SystemSettingsServiceImpl implements SystemSettingsService {
    private final SystemSettingsRepository repository;
    private final Validator validator;

    public SystemSettingsServiceImpl(SystemSettingsRepository repository, Validator validator) {
        this.repository = repository;
        this.validator = validator;
    }

    @Override
    @Transactional(readOnly = true)
    public ScheduleRules getSettings() {
        SystemSettings settings = repository.findById(1L)
                .orElseThrow(() -> new BusinessException(5002, "系统设置未初始化，请先执行系统设置 SQL 补丁"));
        return new ScheduleRules(new ScheduleRules.PeriodCounts(settings.getMorningPeriods(),
                settings.getAfternoonPeriods(), settings.getEveningPeriods()),
                settings.getAllowCourseOverlap(), settings.getAllowCrossPeriod(), settings.getVersion(),
                settings.getSolveTimeLimitMinutes());
    }

    @Override
    @Transactional
    public ScheduleRules updateSettings(ScheduleRules request) {
        if (AuthContext.get() == null) throw new BusinessException(4010, "请先登录");
        if (request == null || !validator.validate(request).isEmpty()) {
            throw new BusinessException(4001, "每个时间段必须为 1–6 节，最长求解时间须为 1–10 分钟，并提供完整配置和版本号");
        }
        int changed = repository.updateSettings(request.periodCounts().morning(),
                request.periodCounts().afternoon(), request.periodCounts().evening(),
                request.allowCourseOverlap(), request.allowCrossPeriod(), request.version(),
                AuthContext.get().getUserId(), LocalDateTime.now(), request.solveTimeLimitMinutes());
        if (changed != 1) throw new BusinessException(4002, "设置已被其他管理员修改，请重新加载后保存");
        return getSettings();
    }
}
