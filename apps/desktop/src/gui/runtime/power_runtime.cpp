/*
 * @Author: DI JUNKUN
 * @Date: 2026-12-06
 * Copyright (c) 2026 by DI JUNKUN, All Rights Reserved.
 */

#include <SDL3/SDL_timer.h>

#include <cstring>

#include "power_action.h"
#include "rd_log.h"
#include "runtime/gui_runtime.h"

namespace crossdesk {

namespace {
// 回执是可靠数据帧，但仍给传输留出时间，避免被立即关机打断。
constexpr uint64_t kPowerExecuteDelayMs = 1000;
constexpr std::size_t kMaxQueuedPowerCommands = 8;

void CopyPowerReason(PowerStatus& status, const char* reason) {
  std::memset(status.reason, 0, sizeof(status.reason));
  if (reason == nullptr) return;
  std::strncpy(status.reason, reason, sizeof(status.reason) - 1);
}
}  // namespace

// 由控制端数据回调调用。所有准入检查都在这里完成，拒绝也返回回执。
void GuiRuntime::QueuePowerCommand(const std::string& remote_id,
                                   const PowerCommand& command) {
  // request_id 为 0 时无法对应回执，直接丢弃而不是让控制端误以为已处理。
  if (command.request_id == 0 ||
      (command.action != PowerAction::shutdown &&
       command.action != PowerAction::reboot)) {
    return;
  }
  // 服务托管（后台服务或托管前端）一律拒绝，与能力声明保持一致。
  const bool hosted = unattended_host_ || managed_host_frontend_;
  const PowerRequestDecision decision = EvaluatePowerRequest(
      hosted, config_center_->IsRemotePowerAllowed(),
      HostPowerActionAvailable(), IsAuthorizedController(remote_id));
  const char* reject =
      decision == PowerRequestDecision::accept
          ? nullptr
          : PowerRequestReason(decision);
  if (reject != nullptr) {
    SendPowerStatus(remote_id, command, false, reject);
    return;
  }

  {
    std::lock_guard lock(power_commands_mutex_);
    if (power_commands_.size() >= kMaxQueuedPowerCommands) {
      reject = "busy";
    } else {
      power_commands_.push_back(
          {remote_id, command, SDL_GetTicks() + kPowerExecuteDelayMs});
    }
  }
  if (reject != nullptr) {
    SendPowerStatus(remote_id, command, false, reject);
    return;
  }
  // 先回执“已接受”，真正的执行在 HandlePower 中到点进行。
  SendPowerStatus(remote_id, command, true, nullptr);
  LOG_INFO("Remote power accepted: id={} action={} request={}", remote_id,
           static_cast<int>(command.action), command.request_id);
}

void GuiRuntime::SendPowerStatus(const std::string& remote_id,
                                 const PowerCommand& command, bool accepted,
                                 const char* reason) {
  RemoteAction reply{};
  reply.type = ControlType::power_status;
  reply.pws.request_id = command.request_id;
  reply.pws.accepted = accepted;
  CopyPowerReason(reply.pws, reason);
  const auto message = reply.to_json();
  if (message.empty()) return;
  const int result = SendControllerData(remote_id, message.data(),
                                        message.size(),
                                        control_data_label_.c_str());
  if (result != 0) LOG_WARN("Power status send failed, ret={}", result);
}

void GuiRuntime::HandlePower() {
  const uint64_t now = SDL_GetTicks();
  std::deque<PendingPowerCommand> due;
  {
    std::lock_guard lock(power_commands_mutex_);
    while (!power_commands_.empty() &&
           power_commands_.front().execute_at <= now) {
      due.push_back(std::move(power_commands_.front()));
      power_commands_.pop_front();
    }
  }
  for (const auto& pending : due) {
    // 延迟窗口内设置可能被关闭、控制端被撤销，或进程切换到服务托管模式；
    // 执行前必须用当前状态再检查一次，托管后不得执行已排队的请求。
    const bool hosted = unattended_host_ || managed_host_frontend_;
    const PowerRequestDecision decision = EvaluatePowerRequest(
        hosted, config_center_->IsRemotePowerAllowed(),
        HostPowerActionAvailable(), IsAuthorizedController(pending.remote_id));
    if (decision != PowerRequestDecision::accept) {
      SendPowerStatus(pending.remote_id, pending.command, false,
                      PowerRequestReason(decision));
      continue;
    }
    std::string reason;
    if (!RequestHostPowerAction(pending.command.action, &reason)) {
      LOG_WARN("Remote power request failed: {}", reason);
      SendPowerStatus(pending.remote_id, pending.command, false,
                      reason.c_str());
      continue;
    }
    LOG_INFO("Remote power request handed to the OS: id={} action={}",
             pending.remote_id, static_cast<int>(pending.command.action));
  }
}

}  // namespace crossdesk
