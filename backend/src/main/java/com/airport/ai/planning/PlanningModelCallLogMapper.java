package com.airport.ai.planning;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface PlanningModelCallLogMapper {

    int insert(PlanningModelCallLog log);

    int updateTaskEventId(@Param("id") Long id, @Param("taskEventId") Long taskEventId);

    PlanningModelCallLog findById(@Param("id") Long id);

    List<PlanningModelCallLog> findByTaskId(@Param("taskId") Long taskId);

    List<PlanningModelCallLog> searchPaged(@Param("taskCode") String taskCode,
                                           @Param("callType") String callType,
                                           @Param("provider") String provider,
                                           @Param("modelName") String modelName,
                                           @Param("status") String status,
                                           @Param("startTime") LocalDateTime startTime,
                                           @Param("endTime") LocalDateTime endTime);
}
