package com.icss.backend.modules.report.service.impl;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.report.dto.SemesterSettings;
import com.icss.backend.modules.report.entity.*;
import com.icss.backend.modules.report.repository.*;
import com.icss.backend.modules.report.service.SemesterService;
import com.icss.backend.modules.report.util.SemesterAccess;
import com.icss.backend.modules.schedule.repository.ScheduleJobRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.time.LocalDate;
import java.util.*;

@Service
@Transactional
public class SemesterServiceImpl implements SemesterService {
    private final SemesterRepository semesters;
    private final SemesterManagementRepository states;
    private final ScheduleJobRepository jobs;
    public SemesterServiceImpl(SemesterRepository semesters, SemesterManagementRepository states, ScheduleJobRepository jobs) {
        this.semesters = semesters; this.states = states; this.jobs = jobs;
    }
    @Override @Transactional(readOnly = true)
    public SemesterSettings list() { return snapshot(states.findById(1L).orElseThrow(this::missingMigration)); }
    private BusinessException missingMigration() { return new BusinessException(5002, "学期设置未初始化，请执行学期设置 SQL 增量脚本"); }
    private SemesterManagementState lock(long version) {
        var state = states.lockState().orElseThrow(this::missingMigration);
        if (state.getVersion() != version) throw new BusinessException(4002, "学期设置已变化，请重新加载后重试");
        return state;
    }
    private Semester target(Long id) {
        return SemesterAccess.readable(semesters.findByIdForUpdate(id)
                .orElseThrow(() -> new BusinessException(4004, "学期不存在")));
    }
    private void idle(Long id) {
        if (jobs.existsBySemesterIdAndStatusIn(id, List.of("pending", "running")))
            throw new BusinessException(4002, "该学期正在排课，请等待任务完成后重试");
    }
    private SemesterSettings finish(SemesterManagementState state) {
        state.setVersion(state.getVersion() + 1); states.saveAndFlush(state);
        return snapshot(state);
    }
    private SemesterSettings snapshot(SemesterManagementState state) {
        var records = semesters.findAll().stream().filter(s -> s.getDeletedAt() == null)
                .sorted(Comparator.comparing(Semester::getStartDate).reversed().thenComparing(Semester::getCode))
                .toList();
        String current = records.stream().filter(s -> s.getId().equals(state.getCurrentSemesterId()))
                .map(Semester::getCode).findFirst().orElse(null);
        return new SemesterSettings(state.getVersion(), current, records.stream().map(s ->
                new SemesterSettings.Item(s.getId(), s.getCode(), s.getName(), s.getStartDate(), s.getEndDate(),
                        s.getId().equals(state.getCurrentSemesterId()), s.isHidden(), s.getScheduleRulesJson() != null)).toList());
    }
    @Override public SemesterSettings create(SemesterSettings.Create request) {
        var state = lock(request.expectedVersion());
        if (request.endYear() <= request.startYear()) throw new BusinessException(4001, "结束学年必须大于起始学年");
        String code = request.startYear() + "-" + request.endYear() + "-" + request.term();
        if (semesters.findByCode(code).isPresent()) throw new BusinessException(4002, "该学期已存在或已删除，请选择其他学期");
        var semester = new Semester(); semester.setCode(code);
        semester.setName(request.startYear() + "-" + request.endYear() + " 学年第" + (request.term()==1 ? "一" : "二") + "学期");
        // Internal calendar boundaries retain compatibility with history weighting and timetable printing.
        semester.setStartDate(request.term() == 1 ? LocalDate.of(request.startYear(), 9, 1) : LocalDate.of(request.endYear(), 2, 1));
        semester.setEndDate(request.term() == 1 ? LocalDate.of(request.endYear(), 1, 31) : LocalDate.of(request.endYear(), 7, 31));
        semester.setNeedsSchedule(state.getCurrentSemesterId() == null ? 1 : 0); semester.setIsActive(0);
        semesters.saveAndFlush(semester);
        if (state.getCurrentSemesterId() == null) state.setCurrentSemesterId(semester.getId());
        return finish(state);
    }
    @Override public SemesterSettings setCurrent(Long id, long version) {
        var state = lock(version);
        // Lock in a stable order, shared with imports, manual saves and solver start/completion.
        var all = semesters.findAllLiveForUpdate();
        var next = all.stream().filter(s -> s.getId().equals(id)).findFirst()
                .orElseThrow(() -> new BusinessException(4004, "学期不存在"));
        if (next.isHidden()) throw new BusinessException(4002, "请先显示该学期，再设为当前待排学期");
        for (var s : all) { if (Integer.valueOf(1).equals(s.getNeedsSchedule()) || s.getId().equals(id)) idle(s.getId()); }
        for (var s : all) { s.setNeedsSchedule(s.getId().equals(id) ? 1 : 0); }
        semesters.saveAll(all); state.setCurrentSemesterId(id);
        return finish(state);
    }
    @Override public SemesterSettings setVisibility(Long id, SemesterSettings.Visibility request) {
        var state = lock(request.expectedVersion()); var semester = target(id);
        if (id.equals(state.getCurrentSemesterId()) && request.hidden()) throw new BusinessException(4002, "当前待排学期不能隐藏");
        idle(id); semester.setHidden(request.hidden()); semesters.save(semester);
        return finish(state);
    }
    @Override public SemesterSettings delete(Long id, long version) {
        var state = lock(version); var semester = target(id);
        if (id.equals(state.getCurrentSemesterId())) throw new BusinessException(4002, "请先更换当前待排学期，再删除该学期");
        idle(id); semester.setDeletedAt(LocalDateTime.now()); semester.setNeedsSchedule(0); semesters.save(semester);
        return finish(state);
    }
}
