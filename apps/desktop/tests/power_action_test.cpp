/*
 * @Author: DI JUNKUN
 * @Date: 2026-12-06
 * Copyright (c) 2026 by DI JUNKUN, All Rights Reserved.
 */

#include <cassert>
#include <cstring>

#include "power_action.h"

int main() {
  using namespace crossdesk;
  // 只有所有条件都满足才接受；任一拒绝都必须回执稳定原因。
  assert(EvaluatePowerRequest(false, true, true, true) ==
         PowerRequestDecision::accept);
  assert(EvaluatePowerRequest(true, true, true, true) ==
         PowerRequestDecision::unattended);
  assert(EvaluatePowerRequest(false, false, true, true) ==
         PowerRequestDecision::disabled);
  assert(EvaluatePowerRequest(false, true, false, true) ==
         PowerRequestDecision::unsupported);
  assert(EvaluatePowerRequest(false, true, true, false) ==
         PowerRequestDecision::unauthorized);
  // 多个拒绝原因同时成立时优先说明更根本的限制。
  assert(EvaluatePowerRequest(true, false, false, false) ==
         PowerRequestDecision::unattended);
  assert(EvaluatePowerRequest(false, false, false, false) ==
         PowerRequestDecision::disabled);
  assert(EvaluatePowerRequest(false, true, false, false) ==
         PowerRequestDecision::unsupported);

  assert(std::strcmp(PowerRequestReason(PowerRequestDecision::accept), "") == 0);
  assert(std::strcmp(PowerRequestReason(PowerRequestDecision::unattended),
                     "unattended") == 0);
  assert(std::strcmp(PowerRequestReason(PowerRequestDecision::disabled),
                     "disabled") == 0);
  assert(std::strcmp(PowerRequestReason(PowerRequestDecision::unsupported),
                     "unsupported") == 0);
  assert(std::strcmp(PowerRequestReason(PowerRequestDecision::unauthorized),
                     "unauthorized") == 0);

  // 服务托管（后台服务或托管前端）一律不声明能力；独立运行且允许、平台支持时才声明。
  assert(PowerControlAdvertised(false, true, true));
  assert(!PowerControlAdvertised(false, false, true));
  assert(!PowerControlAdvertised(false, true, false));
  assert(!PowerControlAdvertised(true, true, true));

  // 普通模式入队的请求，若执行前切换到服务托管，必须拒绝且不调用执行器。
  {
    assert(EvaluatePowerRequest(false, true, true, true) ==
           PowerRequestDecision::accept);
    int executor_calls = 0;
    // 替身执行器：真实执行会关机/重启，测试中只统计调用次数。
    auto drain = [&](bool hosted) {
      if (EvaluatePowerRequest(hosted, true, true, true) ==
          PowerRequestDecision::accept)
        ++executor_calls;
    };
    drain(true);  // 模拟排队期间切换到服务托管后到点执行
    assert(executor_calls == 0);
    drain(false);
    assert(executor_calls == 1);
  }

  // AdjustTokenPrivileges 成功也可能未授予全部特权，必须结合错误码判断。
  assert(ShutdownPrivilegeGranted(true, 0));
  assert(!ShutdownPrivilegeGranted(false, 0));
  assert(!ShutdownPrivilegeGranted(true, 1300));  // ERROR_NOT_ALL_ASSIGNED

#ifdef _WIN32
  // 非法动作必须在调用系统关机 API 前被拒绝。
  std::string reason;
  assert(!RequestHostPowerAction(static_cast<PowerAction>(7), &reason));
  assert(reason == "invalid_action");
#endif
  return 0;
}
