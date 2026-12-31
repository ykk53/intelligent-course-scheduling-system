package com.icss.backend.modules.schedule.service;

import com.icss.backend.modules.schedule.dto.LessonAssignmentVO;
import com.icss.backend.modules.schedule.dto.ScheduleRunRequest;
import com.icss.backend.modules.schedule.dto.ScheduleTaskVO;
import com.icss.backend.modules.schedule.dto.SwapCheckResult;
import java.util.List;

public interface ScheduleSolverService {

    /** Kick off an async solve. Returns the schedule job ID (as string) for polling. */
    String startSolve(Long semesterId, Long createdByUserId);

    /** Kick off an async solve with request-level options. */
    String startSolve(Long semesterId, Long createdByUserId, ScheduleRunRequest request);

    /** Poll task status by job ID. */
    ScheduleTaskVO getTaskStatus(String taskId);
    default void validateCandidateSave(Long semesterId,com.icss.backend.modules.schedule.dto.ScheduleSaveRequest request){}
    default void candidateSaved(Long semesterId,String sourceTaskId){}

    /** Check whether moving a lesson to a timeslot is valid without saving. */
    SwapCheckResult checkSwap(Long lessonId, Long timeslotId);

    /** Check whether two lessons can exchange their timeslots without saving. */
    SwapCheckResult checkLessonTimeSwap(Long leftLessonId, Long rightLessonId);

    /** Force-update a lesson's assignment with hard constraint validation. */
    LessonAssignmentVO forceUpdateLesson(Long lessonId, Long timeslotId);

    /** Swap two lessons' timeslots atomically with hard constraint validation. */
    List<LessonAssignmentVO> swapLessonTimes(Long leftLessonId, Long rightLessonId);

    SwapCheckResult checkBatchMoves(Long semesterId, List<com.icss.backend.modules.schedule.dto.BatchMoveRequest> moves);

    void verifySavedCoverage(Long semesterId);

    List<LessonAssignmentVO> applyBatchMoves(Long semesterId, List<com.icss.backend.modules.schedule.dto.BatchMoveRequest> moves);
}
