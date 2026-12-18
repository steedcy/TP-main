package com.airport.ai.risk;

import org.apache.ibatis.annotations.Mapper;

import java.util.List;
import java.util.Optional;

@Mapper
public interface RiskRuleVersionMapper {
    int insert(RiskRuleVersion version);
    List<RiskRuleVersion> findByRuleCodeOrderByIdDesc(String ruleCode);
    Optional<RiskRuleVersion> findById(Long id);
    String findCurrentRuleSetVersion();
    int incrementRuleSetVersion();
}
