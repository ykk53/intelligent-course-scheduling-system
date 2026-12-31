package com.icss.backend.modules.report.service;

import com.icss.backend.modules.report.dto.SemesterSettings;

public interface SemesterService {
    SemesterSettings list();
    SemesterSettings create(SemesterSettings.Create request);
    SemesterSettings setCurrent(Long id, long version);
    SemesterSettings setVisibility(Long id, SemesterSettings.Visibility request);
    SemesterSettings delete(Long id, long version);
}
