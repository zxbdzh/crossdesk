#pragma once

#include <chrono>
#include <cstdlib>
#include <vector>

#include <minirtc.h>
#include "rd_log.h"
#include "video_top_rows.h"

namespace crossdesk::top_rows {

enum class Stage { capture, decode, render };

// 启动前设置 CROSSDESK_DIAG_TOP_ROWS=1，在两端日志中查 VideoTop。
// 持续黑条按 top_rows / 画面高度比较；三处独立采样，不能逐帧配对。
// GPU 回读可能触发 CPU 帧回退，只在诊断进程按阶段低频采样。
inline bool Due(Stage stage) {
  static const bool enabled = [] {
    const char* value = std::getenv("CROSSDESK_DIAG_TOP_ROWS");
    return value && value[0] == '1' && !value[1];
  }();
  if (!enabled) return false;
  using Clock = std::chrono::steady_clock;
  thread_local Clock::time_point next[3]{};
  auto& deadline = next[static_cast<int>(stage)];
  const auto now = Clock::now();
  if (now < deadline) return false;
  deadline = now + std::chrono::seconds(5);
  return true;
}

inline int FrameRows(const MiniRtcVideoFrame& frame) {
  const auto w = frame.width, h = frame.height;
  if (!w || !h || w > 16384 || h > 16384 || (w | h) & 1) return -1;
  const size_t bytes = size_t(w) * h * 3 / 2;
  const auto* data = reinterpret_cast<const uint8_t*>(frame.data);
  std::vector<uint8_t> buffer;
  if (const auto* native = frame.native_frame) {
    if (native->struct_size < sizeof(*native) || native->width != w || native->height != h ||
        !native->owner || !native->copy_to_nv12 || bytes > 64 * 1024 * 1024) return -1;
    buffer.resize(bytes);
    if (native->copy_to_nv12(native->owner, buffer.data(), bytes) != 0) return -1;
    data = buffer.data();
  } else if (!data || frame.size < bytes) {
    return -1;
  }
  // NV12 有限范围的黑色亮度为 16，容许少量编码误差。
  return Count(w, h, [&](int x, int y) { return data[size_t(y) * w + x] <= 22; });
}

inline void TraceFrame(Stage stage, const MiniRtcVideoFrame& frame) {
  if (!Due(stage)) return;
  LOG_INFO("VideoTop stage={} size={}x{} native={} top_rows={} cap={} (-1=unavailable)",
           stage == Stage::capture ? "capture" : "decode", frame.width, frame.height,
           frame.native_frame != nullptr, FrameRows(frame), kMaxRows);
}

}  // namespace crossdesk::top_rows
