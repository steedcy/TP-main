package com.airport.ai.risk;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Mapper
public interface RiskRuleMapper {
    List<RiskRule> findAll();
    List<RiskRule> findByEnabled(Boolean enabled);
    Optional<RiskRule> findByRuleCode(String ruleCode);
    boolean existsByRuleCode(String ruleCode);
    int insert(RiskRule rule);
    int update(RiskRule rule);
    int softDelete(@Param("ruleCode") String ruleCode,
                   @Param("updatedBy") String updatedBy,
                   @Param("deletedAt") LocalDateTime deletedAt);
}
