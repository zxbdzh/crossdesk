/*
 * @Author: DI JUNKUN
 * @Date: 2025-12-28
 * Copyright (c) 2026 by DI JUNKUN, All Rights Reserved.
 */

#ifndef _CLIPBOARD_H_
#define _CLIPBOARD_H_

#include "clipboard_file_promise.h"

#include <functional>
#include <cstdint>
#include <optional>
#include <string>
#include <vector>

namespace crossdesk {

class Clipboard {
 public:
  using OnClipboardChanged = std::function<int(const char* data, size_t size)>;

  Clipboard() = default;
  ~Clipboard() = default;

  static std::string GetText();

  static bool SetText(const std::string& text);

  static bool HasText();

  // Pixel image held only in the system clipboard (screenshots, Paint copies).
  // Files and text still take precedence in the sync path; this is the last
  // fallback. Windows-only for now; other platforms report no image.
  static bool HasImage();
  // Raw PNG bytes. Windows re-encodes CF_BITMAP through WIC when the source
  // did not publish a PNG format, so callers may run this off the UI thread.
  static std::optional<std::string> GetImagePng();

  // Main/UI thread only. File paths are UTF-8; a nonempty list takes precedence
  // over a file manager's accompanying text representation. No move/delete.
  static std::optional<std::vector<std::string>> GetFiles();
  static bool SetFiles(const std::vector<std::string>& paths);
  static uint64_t ChangeCount();
  // Publish metadata only. File contents are requested by an actual OS paste.
  // Keep enumerators distinct from X11 macros, including None and Success.
  enum class FileOfferError { NoError, UnavailableRuntime, MountFailed, PublishFailed };
  static bool SetFileOffer(std::shared_ptr<ClipboardFilePromise> offer,
                           FileOfferError* error = nullptr);
  static bool OwnsFileOffer(const std::shared_ptr<ClipboardFilePromise>& offer);
  static void ClearFileOffer();

  static void StartMonitoring(int check_interval_ms = 100,
                              OnClipboardChanged on_changed = nullptr);

  static void StopMonitoring();

  static bool IsMonitoring();
};

}  // namespace crossdesk

#endif
