package com.icss.backend.modules.report.repository;

import com.icss.backend.modules.report.entity.HistoricalTimetableFile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface HistoricalTimetableFileRepository extends JpaRepository<HistoricalTimetableFile, Long> {

    Optional<HistoricalTimetableFile> findTopBySemesterIdAndSourceFileNameOrderByIdDesc(Long semesterId, String sourceFileName);

    @Query(value = "SELECT f.* FROM historical_timetable_file f JOIN semester s ON s.id=f.semester_id WHERE f.import_status=:status AND s.deleted_at IS NULL ORDER BY f.id DESC LIMIT 1", nativeQuery = true)
    Optional<HistoricalTimetableFile> findTopByImportStatusOrderByIdDesc(@Param("status") String importStatus);

    long deleteBySemesterId(Long semesterId);
}
