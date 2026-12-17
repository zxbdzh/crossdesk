#pragma once
#include <minirtc.h>
#include <string>

namespace crossdesk::unlock {
// 只从本地已验证的 DTLS 连接取值，不接受控制消息自报的绑定。
inline std::string SessionBinding(MiniRtcPeerPtr* peer, const std::string& id) {
  unsigned char bytes[32]{};
  if (!peer || id.empty() || MiniRtcGetSessionBinding(peer, id.data(), id.size(), bytes, sizeof(bytes)) != 0) return {};
  constexpr char hex[] = "0123456789abcdef";
  std::string result;
  result.reserve(64);
  for (auto b : bytes) { result += hex[b >> 4]; result += hex[b & 15]; }
  return result;
}
}  // namespace crossdesk::unlock
