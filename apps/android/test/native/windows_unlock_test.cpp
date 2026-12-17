#include <jni.h>
#include <openssl/evp.h>
#include <array>
#include <stdexcept>
#include "mobile_device_trust.h"
#include "mobile_windows_unlock.h"
#include "runtime/unlock_exchange.h"

namespace {
using nlohmann::json;
using namespace crossdesk;
using mobile_controller::DeviceTrustIdentity;
using mobile_controller::WindowsUnlock;

void Check(bool ok, const char* message) {
  if (!ok) throw std::runtime_error(message);
}
std::string Hex(const unsigned char* bytes, size_t size) {
  constexpr char digits[] = "0123456789abcdef";
  std::string result;
  for (size_t i = 0; i < size; ++i) {
    result += digits[bytes[i] >> 4]; result += digits[bytes[i] & 15];
  }
  return result;
}
struct Host {
  std::string seed = DeviceTrustIdentity::GeneratePrivateKey();
  DeviceTrustIdentity identity{seed};
  std::string key = json::parse(identity.PairingInfo("test-host", "Test host")).at("public_key");
  std::string Sign(const std::string& text) const {
    std::array<unsigned char, 32> bytes{};
    for (size_t i = 0; i < bytes.size(); ++i)
      bytes[i] = static_cast<unsigned char>(std::stoul(seed.substr(i * 2, 2), nullptr, 16));
    std::unique_ptr<EVP_PKEY, decltype(&EVP_PKEY_free)> signing(
        EVP_PKEY_new_raw_private_key(EVP_PKEY_ED25519, nullptr, bytes.data(), bytes.size()), EVP_PKEY_free);
    std::unique_ptr<EVP_MD_CTX, decltype(&EVP_MD_CTX_free)> context(EVP_MD_CTX_new(), EVP_MD_CTX_free);
    std::array<unsigned char, 64> signature{};
    size_t size = signature.size();
    Check(signing && context && EVP_DigestSignInit(context.get(), nullptr, nullptr, nullptr, signing.get()) == 1 &&
          EVP_DigestSign(context.get(), signature.data(), &size,
              reinterpret_cast<const unsigned char*>(text.data()), text.size()) == 1, "fixture signing failed");
    return Hex(signature.data(), size);
  }
};
struct Fixture {
  Host a, b, phone;
  WindowsUnlock client;
  unlock::Recipient recipient = unlock::Generate();
  const std::string nonce = std::string(64, '1');
  const std::string binding = std::string(64, '2');
  const std::string next_binding = std::string(64, '3');
  const std::string account = "S-1-5-21-100-200-300-1001";
  void Start(const std::string& key, const std::string& current) {
    client.Start(true, "api.crossdesk.cn", 9099, "test-host", key);
    auto proof = client.Handle(json{{"type", "device_trust_challenge"}, {"version", 1}, {"nonce", nonce}}.dump(),
        phone.identity, "test-phone", "Test phone", current);
    Check(!proof.reply.empty(), "device challenge failed");
  }
  json Offer(const Host& host, const std::string& current) {
    // 独立构造协议夹具，避免生产端与校验端共享同一个错误的签名格式。
    auto transcript = json::array({"crossdesk.windows-unlock.v3", nonce, host.key,
        recipient.encoded, account, current}).dump();
    return {{"type", unlock::kWindowsType}, {"op", "offer"}, {"version", 3}, {"nonce", nonce},
        {"host", host.key}, {"recipient", recipient.encoded}, {"account", account},
        {"signature", host.Sign(transcript)}};
  }
  WindowsUnlock::Response Receive(const json& message, const std::string& current) {
    return client.Handle(message.dump(), phone.identity, "test-phone", "Test phone", current);
  }
};
void Run(int scenario) {
  Fixture f;
  f.Start(scenario == 2 ? "" : f.a.key, f.binding);
  if (scenario == 0 || scenario == 1) {
    const auto offer = f.Receive(f.Offer(scenario == 0 ? f.a : f.b, f.binding), f.binding);
    Check((offer.event == "offer") == (scenario == 0), "paired host identity was not enforced");
    if (scenario == 1) Check(f.client.Submit(offer.target, "test-only-password", false, f.binding).empty(), "wrong host received a password");
  } else if (scenario == 2) {
    Check(f.Receive(f.Offer(f.a, f.binding), f.binding).event.empty(), "unpaired host prompted for a password");
  } else if (scenario == 3) {
    f.Start(f.a.key, f.next_binding);
    Check(f.Receive(f.Offer(f.a, f.binding), f.next_binding).event.empty(), "old-session offer accepted");
    Check(f.Receive(f.Offer(f.a, f.next_binding), f.next_binding).event == "offer", "fresh-session offer rejected");
  } else if (scenario == 4) {
    const auto offer = f.Receive(f.Offer(f.a, f.binding), f.binding);
    Check(offer.event == "offer", "valid offer rejected");
    Check(f.client.Submit(offer.target, "test-only-password", false, f.next_binding).empty(), "session changed before submit");
    const auto packet = f.client.Submit(offer.target, "test-only-password", false, f.binding);
    Check(!packet.empty(), "valid submission failed");
    unlock::Offer host_offer{f.nonce, f.a.key, f.recipient.encoded, f.account, f.binding};
    unlock::Secret decoded;
    Check(unlock::Open(f.recipient, host_offer, "", json::parse(packet), decoded) && decoded.text == "test-only-password", "encrypted round-trip failed");
    host_offer.dtls_binding = f.next_binding;
    unlock::Secret wrong_session;
    Check(!unlock::Open(f.recipient, host_offer, "", json::parse(packet), wrong_session), "ciphertext accepted in another session");
    Check(f.client.Submit(offer.target, "test-only-password", false, f.binding).empty(), "duplicate submission accepted");
  } else if (scenario == 5) {
    const auto first = f.Receive(f.Offer(f.a, f.binding), f.binding);
    f.Start(f.a.key, f.next_binding);
    const auto second = f.Receive(f.Offer(f.a, f.next_binding), f.next_binding);
    Check(first.event == "offer" && second.event == "offer" && first.target == second.target, "reconnection lost saved-account identity");
  } else if (scenario == 6) {
    auto old = f.Offer(f.a, f.binding);
    old["version"] = 2;
    Check(f.Receive(old, f.binding).event.empty(), "old protocol downgraded session binding");
    Check(f.Receive(f.Offer(f.a, f.binding), "").event.empty(), "missing local session binding accepted");
  } else {
    throw std::runtime_error("unknown test scenario");
  }
}
}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_cn_crossdesk_mobile_WindowsUnlockTest_runScenario(JNIEnv* env, jclass, jint scenario) {
  try { Run(scenario); return env->NewStringUTF(""); }
  catch (const std::exception& error) { return env->NewStringUTF(error.what()); }
}
