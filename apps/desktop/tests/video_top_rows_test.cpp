#include "video_top_diagnostics.h"

#include <algorithm>
#include <cstring>

using namespace crossdesk::top_rows;

int main() {
  constexpr int w = 256, h = 144, stride = w * 4 + 16;
  std::vector<uint8_t> rgba(h * stride, 48);
  if (Rgb(rgba.data(), w, h, stride) != 0) return 1;
  // 复现右上标题缺失、左侧仍有悬浮工具条，不能用整行任一亮点判定。
  for (int y = 0; y < 58; ++y)
    std::fill_n(rgba.data() + y * stride + 40 * 4, (w - 40) * 4, uint8_t{0});
  if (Rgb(rgba.data(), w, h, stride) != 58) return 2;
  if (Rgb(rgba.data(), w, h, stride, true) != 0) return 3;
  std::fill(rgba.begin(), rgba.end(), uint8_t{0});
  if (Rgb(rgba.data(), w, h, stride) != kMaxRows) return 4;
  std::fill_n(rgba.data(), (h - 39) * stride, uint8_t{48});
  if (Rgb(rgba.data(), w, h, stride, true) != 39) return 5;

  std::vector<char> nv12(w * h * 3 / 2, 48);
  std::fill_n(nv12.data(), 39 * w, char{16});
  MiniRtcVideoFrame frame{};
  frame.width = w;
  frame.height = h;
  frame.data = nv12.data();
  frame.size = nv12.size();
  if (FrameRows(frame) != 39) return 6;
  --frame.size;
  if (FrameRows(frame) != -1) return 7;
  MiniRtcNativeVideoFrame native{};
  native.struct_size = sizeof(native);
  native.width = w;
  native.height = h;
  native.owner = nv12.data();
  frame.native_frame = &native;
  frame.data = nullptr;
  frame.size = nv12.size();
  if (FrameRows(frame) != -1) return 8;
  native.copy_to_nv12 = [](void* p, uint8_t* dest, size_t bytes) {
    std::memcpy(dest, p, bytes);
    return 0;
  };
  if (FrameRows(frame) != 39) return 9;
  // 不同阶段独立限频，避免同一线程上一阶段吞掉下一阶段的首次采样。
  const auto* env = std::getenv("CROSSDESK_DIAG_TOP_ROWS");
  const bool enabled = env && std::strcmp(env, "1") == 0;
  if (Due(Stage::capture) != enabled || Due(Stage::capture) ||
      Due(Stage::decode) != enabled || Due(Stage::render) != enabled) return 10;
  return 0;
}
