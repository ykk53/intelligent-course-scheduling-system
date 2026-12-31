package com.icss.backend.modules.system;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.common.security.UserSession;
import com.icss.backend.modules.system.dto.ScheduleRules;
import com.icss.backend.modules.system.entity.SystemSettings;
import com.icss.backend.modules.system.repository.SystemSettingsRepository;
import com.icss.backend.modules.system.service.impl.SystemSettingsServiceImpl;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SystemSettingsServiceTest {
    private final SystemSettingsRepository repository = mock(SystemSettingsRepository.class);
    private final ValidatorFactory factory = Validation.buildDefaultValidatorFactory();
    private final SystemSettingsServiceImpl service = new SystemSettingsServiceImpl(repository, factory.getValidator());

    @BeforeEach void login() {
        UserSession user = new UserSession();
        user.setUserId(42L);
        AuthContext.set(user);
    }
    @AfterEach void cleanup() { AuthContext.clear(); factory.close(); }

    @Test void updateSettings_valid_shouldAdvanceVersionAndRecordAuthenticatedUser() {
        when(repository.updateSettings(eq(4), eq(4), eq(4), eq(false), eq(false), eq(0L), eq(42L), any(), isNull())).thenReturn(1);
        SystemSettings saved = savedSettings();
        when(repository.findById(1L)).thenReturn(Optional.of(saved));
        assertEquals(1L, service.updateSettings(ScheduleRules.defaults()).version());
        verify(repository).updateSettings(eq(4), eq(4), eq(4), eq(false), eq(false), eq(0L), eq(42L), any(), isNull());
    }
    @Test void updateSettings_staleVersion_shouldRejectRatherThanReportSuccess() {
        assertThrows(BusinessException.class, () -> service.updateSettings(ScheduleRules.defaults()));
    }
    @Test void updateSettings_timeLimit_shouldPersistWithTheSameOptimisticVersion() {
        var request = ScheduleRules.defaults().withSolveTimeLimitMinutes(5);
        when(repository.updateSettings(eq(4), eq(4), eq(4), eq(false), eq(false), eq(0L), eq(42L), any(), eq(5))).thenReturn(1);
        SystemSettings saved = savedSettings(); saved.setSolveTimeLimitMinutes(5);
        when(repository.findById(1L)).thenReturn(Optional.of(saved));
        assertEquals(5, service.updateSettings(request).solveTimeLimitMinutes());
    }
    @Test void updateSettings_outOfRangeTimeLimits_shouldNeverWrite() {
        for (int minutes : new int[]{0, -1, 11, 100})
            assertThrows(BusinessException.class, () -> service.updateSettings(ScheduleRules.defaults().withSolveTimeLimitMinutes(minutes)));
        verifyNoInteractions(repository);
    }
    @Test void updateSettings_invalidCount_shouldNotWrite() {
        assertThrows(BusinessException.class, () -> service.updateSettings(new ScheduleRules(new ScheduleRules.PeriodCounts(7, 4, 4), false, false, 0L)));
        verifyNoInteractions(repository);
    }
    @Test void updateSettings_missingSwitch_shouldNotWrite() {
        assertThrows(BusinessException.class, () -> service.updateSettings(new ScheduleRules(new ScheduleRules.PeriodCounts(4, 4, 4), null, false, 0L)));
        verifyNoInteractions(repository);
    }
    @Test void updateSettings_notLoggedIn_shouldReject() {
        AuthContext.clear();
        assertEquals(4010, assertThrows(BusinessException.class, () -> service.updateSettings(ScheduleRules.defaults())).getCode());
        verifyNoInteractions(repository);
    }
    @Test void getSettings_missingSeed_shouldFailWithActionableMessage() {
        when(repository.findById(1L)).thenReturn(Optional.empty());
        assertTrue(assertThrows(BusinessException.class, service::getSettings).getMessage().contains("SQL"));
    }
    @Test void getSettings_existingSingleton_shouldReturnDatabaseValues() {
        SystemSettings settings = new SystemSettings();
        settings.setMorningPeriods(6); settings.setAfternoonPeriods(5); settings.setEveningPeriods(3);
        settings.setAllowCourseOverlap(true); settings.setAllowCrossPeriod(false); settings.setVersion(9L);
        when(repository.findById(1L)).thenReturn(Optional.of(settings));
        assertEquals(14, service.getSettings().totalPeriods());
        assertEquals(9L, service.getSettings().version());
    }
    private SystemSettings savedSettings() {
        SystemSettings saved = new SystemSettings();
        saved.setMorningPeriods(4); saved.setAfternoonPeriods(4); saved.setEveningPeriods(4);
        saved.setAllowCourseOverlap(false); saved.setAllowCrossPeriod(false); saved.setVersion(1L);
        return saved;
    }
}
