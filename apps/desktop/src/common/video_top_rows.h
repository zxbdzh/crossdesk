#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>

namespace crossdesk::top_rows {

constexpr int kMaxRows = 128;

// 只取中央横带，避开左侧悬浮按钮。返回达到上限表示至少有这么多行。
template <typename IsDark>
int Count(int width, int height, IsDark dark) {
  const int samples = (std::min)(width, 128);
  if (samples <= 0 || height <= 0) return -1;
  for (int y = 0; y < (std::min)(height, kMaxRows); ++y) {
    int bright = 0;
    for (int i = 0; i < samples; ++i) {
      const int x = width / 4 + static_cast<int>(int64_t(i) * width / (2 * samples));
      if (!dark(x, y) && ++bright > samples / 20) return y;
    }
  }
  return (std::min)(height, kMaxRows);
}

// BGRA 和 RGBA 都忽略透明度。OpenGL 读回时首行在下方。
inline int Rgb(const uint8_t* data, int width, int height, size_t stride, bool bottom_up = false) {
  if (!data || width <= 0 || stride < size_t(width) * 4) return -1;
  return Count(width, height, [&](int x, int y) {
    const auto* p = data + size_t(bottom_up ? height - 1 - y : y) * stride + size_t(x) * 4;
    return p[0] <= 8 && p[1] <= 8 && p[2] <= 8;
  });
}

}  // namespace crossdesk::top_rows
