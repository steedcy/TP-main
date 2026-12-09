-- V54: 优化特殊旅客服务预置基线模板步骤顺序
-- 调整为：① 航显发布会合提示 (CAP_INFO_DISPLAY) -> ② 机器人赴会合点接驳 (CAP_NAVIGATION)
--        -> ③ 到达后现场声光/语音通知 (CAP_NOTIFICATION) -> ④ 全程陪同 (CAP_ESCORT)
-- 步骤 ②～④ 保持 SPECIAL_ESCORT_ROBOT 同机绑定分组不变

UPDATE baseline_templates
SET steps = $j$[
  {
    "stepSeq": 1,
    "capabilityType": "CAP_INFO_DISPLAY",
    "paramMapping": [
      {"target": "contentType", "source": "TEMPLATE_INPUT.contentType"},
      {"target": "contentData", "source": "TEMPLATE_INPUT.meetingNotice"},
      {"target": "displayDuration", "source": "TEMPLATE_INPUT.displayDuration"}
    ],
    "stepTimeout": 60,
    "completionCondition": "displayStatus=SUCCESS"
  },
  {
    "stepSeq": 2,
    "capabilityType": "CAP_NAVIGATION",
    "paramMapping": [
      {"target": "targetLocation", "source": "TEMPLATE_INPUT.origin"},
      {"target": "routePreference", "source": "TEMPLATE_INPUT.routePreference"}
    ],
    "stepTimeout": 60,
    "completionCondition": "routeGenerated=true",
    "bindSameAgentGroup": "SPECIAL_ESCORT_ROBOT"
  },
  {
    "stepSeq": 3,
    "capabilityType": "CAP_NOTIFICATION",
    "paramMapping": [
      {"target": "notificationContent", "source": "TEMPLATE_INPUT.meetingNotice"},
      {"target": "notificationType", "source": "TEMPLATE_INPUT.notificationType"},
      {"target": "repeatCount", "source": "TEMPLATE_INPUT.repeatCount"}
    ],
    "stepTimeout": 60,
    "completionCondition": "notificationStatus=SUCCESS",
    "bindSameAgentGroup": "SPECIAL_ESCORT_ROBOT"
  },
  {
    "stepSeq": 4,
    "capabilityType": "CAP_ESCORT",
    "paramMapping": [
      {"target": "targetLocation", "source": "TEMPLATE_INPUT.targetLocation"},
      {"target": "escortMode", "source": "TEMPLATE_INPUT.escortMode"},
      {"target": "maxDuration", "source": "TEMPLATE_INPUT.maxDuration"}
    ],
    "stepTimeout": 60,
    "completionCondition": "arrivalStatus=ARRIVED",
    "bindSameAgentGroup": "SPECIAL_ESCORT_ROBOT"
  }
]$j$::json,
    updated_at = CURRENT_TIMESTAMP
WHERE is_preset = TRUE
  AND task_family = 'SPECIAL_PASSENGER_SERVICE';
