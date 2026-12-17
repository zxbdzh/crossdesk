#include "mobile_windows_unlock.h"

#include "mobile_device_trust.h"
#include "mobile_direct_connection.h"
#include "remote_action.h"
#include "runtime/unlock_exchange.h"

namespace crossdesk::mobile_controller {
namespace {
using json = nlohmann::json;
using unlock::Clock;
using unlock::Step;
}  // namespace

struct WindowsUnlock::Impl {
  std::mutex mutex;
  bool enabled = false, lan = false, hello_sent = false;
  std::string device, route, nonce, target, paired_host_key;
  unlock::Offer offer;
  Clock::time_point deadline{};
  Step step = Step::idle;
};

WindowsUnlock::WindowsUnlock() : impl_(std::make_unique<Impl>()) {}
WindowsUnlock::~WindowsUnlock() = default;

void WindowsUnlock::Start(bool enabled, const std::string& server, int port,
                          const std::string& remote, const std::string& paired_host_key) {
  auto& s = *impl_;
  std::lock_guard lock(s.mutex);
  s.enabled = false;
  s.step = Step::idle;
  s.hello_sent = false;
  s.nonce.clear();
  s.target.clear();
  s.offer = {};
  s.paired_host_key = paired_host_key;
  if (!enabled || paired_host_key.size() != 64 ||
      paired_host_key.find_first_not_of("0123456789abcdef") != std::string::npos) return;
  s.lan = remote.find(':') != std::string::npos;
  try {
    s.device = json::array({server, port, remote}).dump();
    const bool custom = server != "api.crossdesk.cn" || port != 9099;
    s.route = s.lan ? "" : json::array({"signal", custom, server, port, remote}).dump();
    s.enabled = true;
  } catch (const json::exception&) { /* Invalid endpoint encoding disables unlock only. */ }
}

bool WindowsUnlock::MayHandle(std::string_view data) {
  if (data.size() > 512 * 1024) return false;
  if (data.find("windows_unlock_probe") != data.npos) return true;
  return data.size() <= 2048 &&
         (data.find(unlock::kWindowsType) != data.npos || DeviceTrustIdentity::IsChallenge(data));
}

WindowsUnlock::Response WindowsUnlock::Handle(std::string_view data, const DeviceTrustIdentity& trust,
    const std::string& id, const std::string& name, const std::string& binding) noexcept {
  Response out;
  if (data.empty() || data.size() > 512 * 1024) return out;
  try {
    auto& s = *impl_;
    std::lock_guard lock(s.mutex);
    const bool bound = binding.size() == 64 && binding.find_first_not_of("0123456789abcdef") == std::string::npos;
    auto* nonce = s.enabled && bound && s.step == Step::idle ? &s.nonce : nullptr;
    if (auto proof = trust.ChallengeResponse(data, id, name, nonce, binding)) {
      out.consumed = true;
      out.reply = std::move(*proof);
      return out;
    }
    if (!s.enabled || (data.find(unlock::kWindowsType) == data.npos &&
                       data.find("windows_unlock_probe") == data.npos)) return out;
    const auto message = json::parse(data.begin(), data.end());
    if (message.at("type") == static_cast<int>(ControlType::host_infomation)) {
      // The first HostInfo may have preceded the host's connected callback.
      if (!s.hello_sent && s.step == Step::idle && message.value("windows_unlock_probe", false)) {
        s.hello_sent = true;
        out.reply = json{{"type", unlock::kWindowsType}, {"op", "hello"}}.dump();
      }
      return out;  // Still deliver HostInfo to the normal control handler.
    }
    if (data.size() > 2048 || message.at("type") != unlock::kWindowsType) return out;
    out.consumed = true;
    if (s.nonce.empty() || message.at("nonce") != s.nonce) return out;
    const auto& signature = message.at("signature").get_ref<const std::string&>();
    if (message.at("op") == "offer" && s.step == Step::idle) {
      unlock::Offer offer{s.nonce, message.at("host"), message.at("recipient"), message.at("account")};
      if (message.value("blank_password", false)) return out;
      if (offer.IsLinux() || !offer.ValidAccount() || offer.recipient.size() != 64 ||
          offer.recipient.find_first_not_of("0123456789abcdef") != std::string::npos) return out;
      // 签名使用本地取到的连接值；不从对端消息取值，也不回退到旧协议。
      if (!bound || message.value("version", 0) != 3) return out;
      offer.dtls_binding = binding;
      // 配对公钥来自本机保存的电脑配对信息，不信任 offer 自报的公钥。
      if (offer.host_key != s.paired_host_key ||
          !DeviceTrustIdentity::VerifySignature(s.paired_host_key, offer.Transcript(s.route), signature))
        return out;
      s.target = unlock::VaultTarget(offer, s.device);
      s.offer = std::move(offer);
      s.deadline = Clock::now() + std::chrono::minutes(2);
      s.step = Step::prompt;
      out.event = "offer";
    } else if (message.at("op") == "result" && (s.step == Step::prompt || s.step == Step::submitted)) {
      const auto& status = message.at("status").get_ref<const std::string&>();
      if (status != "expired" && (s.step != Step::submitted ||
          (status != "accepted" && status != "rejected"))) return out;
      if (binding != s.offer.dtls_binding || !DeviceTrustIdentity::VerifySignature(s.offer.host_key, s.offer.Receipt(status), signature))
        return out;
      s.step = Step::done;
      out.event = Clock::now() < s.deadline ? status : "expired";
    }
    out.target = s.target;
  } catch (const std::exception&) { /* Ignore malformed or obsolete control messages. */ }
  return out;
}

std::string WindowsUnlock::Submit(const std::string& target, std::string_view password,
                                  bool blank, const std::string& binding) noexcept {
  try {
    auto& s = *impl_;
    std::lock_guard lock(s.mutex);
    if (s.step != Step::prompt || s.target != target || Clock::now() >= s.deadline ||
        password.size() > 1024 || binding.empty() || binding != s.offer.dtls_binding) return {};
    // 当前桌面基线只支持非空 Windows 密码，与旧版的加密格式保持一致。
    if (blank) return {};
    unlock::Secret value;
    value.text.assign(password);
    auto packet = unlock::Seal(s.offer, s.route, value.text);
    packet.update(json{{"type", unlock::kWindowsType}, {"op", "submit"}, {"nonce", s.nonce}});
    s.step = Step::submitted;
    s.deadline = Clock::now() + std::chrono::seconds(35);
    return packet.dump();
  } catch (const std::exception&) { return {}; }
}
}  // namespace crossdesk::mobile_controller
