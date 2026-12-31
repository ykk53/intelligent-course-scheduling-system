package com.icss.backend.modules.report.repository;

import com.icss.backend.modules.report.entity.HistoricalTimetableEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface HistoricalTimetableEntryRepository extends JpaRepository<HistoricalTimetableEntry, Long> {

    @Query("SELECT DISTINCT e.classGroup FROM HistoricalTimetableEntry e WHERE e.semesterId = :semesterId ORDER BY e.classGroup ASC")
    List<String> findDistinctClassGroupsBySemesterId(@Param("semesterId") Long semesterId);

    List<HistoricalTimetableEntry> findBySemesterIdAndClassGroupOrderByDayOfWeekAscStartUnitAsc(
            Long semesterId,
            String classGroup
    );

    @Query("""
            SELECT e FROM HistoricalTimetableEntry e
            WHERE e.semesterId = :semesterId
              AND (
                :keyword IS NULL OR :keyword = '' OR
                LOWER(COALESCE(e.courseName, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
                LOWER(COALESCE(e.teacherName, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
                LOWER(COALESCE(e.classGroup, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
                LOWER(COALESCE(e.location, '')) LIKE LOWER(CONCAT('%', :keyword, '%'))
              )
            ORDER BY e.courseName ASC, e.teacherName ASC, e.classGroup ASC, e.dayOfWeek ASC, e.startUnit ASC
            """)
    List<HistoricalTimetableEntry> searchBySemesterIdAndKeyword(
            @Param("semesterId") Long semesterId,
            @Param("keyword") String keyword
    );
}
