package com.icss.backend.modules.schedule.repository;

import com.icss.backend.modules.schedule.entity.Timeslot;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface TimeslotRepository extends JpaRepository<Timeslot, Long> {
    List<Timeslot> findAllByOrderByDayOfWeekAscPeriodNumberAsc();

    Optional<Timeslot> findByDayOfWeekAndPeriodNumber(Integer dayOfWeek, Integer periodNumber);
}
