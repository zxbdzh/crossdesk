/*
 * @Author: DI JUNKUN
 * @Date: 2026-12-06
 * Copyright (c) 2026 by DI JUNKUN, All Rights Reserved.
 */

#ifndef _UNLOCK_EXCHANGE_H_
#define _UNLOCK_EXCHANGE_H_

#include "windows_unlock_credentials.h"

#include <openssl/evp.h>

#include <chrono>
#include <memory>
#include <mutex>
#include <string>
#include <string_view>

#include <nlohmann/json.hpp>

namespace crossdesk::unlock {
inline constexpr char kWindowsType[] = "device_trust_windows_unlock";
inline constexpr char kLinuxType[] = "device_trust_linux_unlock";
using Clock = std::chrono::steady_clock;
struct Offer {
  std::string nonce, host_key, recipient, account;
  std::string dtls_binding;  // 会话变更不能改变已保存凭据的账号标识。
  bool IsLinux() const { return account.compare(0, 6, "linux:") == 0; }
  bool ValidAccount() const;
  const char* MessageType() const { return IsLinux() ? kLinuxType : kWindowsType; }
  std::string Transcript(const std::string& route) const;
  std::string Receipt(const std::string& outcome) const;
};
struct Recipient {
  std::shared_ptr<EVP_PKEY> key;
  std::string encoded;
};
Recipient Generate();
nlohmann::json Seal(const Offer&, const std::string& route, std::string_view password);
bool Open(const Recipient&, const Offer&, const std::string& route, const nlohmann::json& payload,
          Secret& result);
std::string VaultTarget(const Offer&, const std::string& device);
enum class Step { idle, offered, loading, prompt, submitted, accepted, rejected, done };
struct Viewer {
  std::mutex mutex;
  Step step = Step::idle;
  Offer offer;
  std::string expected_nonce, route, target;
  std::shared_ptr<Secret> to_save;
  std::shared_ptr<SavedPassword> saved;
  Clock::time_point deadline{};
  std::string notice;
};
}  // namespace crossdesk::unlock

#endif
