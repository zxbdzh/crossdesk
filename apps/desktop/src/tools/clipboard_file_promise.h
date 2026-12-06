/*
 * @Author: DI JUNKUN
 * @Date: 2026-11-16
 * Copyright (c) 2026 by DI JUNKUN, All Rights Reserved.
 */

#ifndef _CLIPBOARD_FILE_PROMISE_H_
#define _CLIPBOARD_FILE_PROMISE_H_

#include <condition_variable>
#include <cstdint>
#include <filesystem>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace crossdesk {

// Metadata can be queried freely. Only Request/Wait may fetch file contents.
// Native clipboard providers retain this object, never the GUI or a connection.
class ClipboardFilePromise {
 public:
  // Screenshots are offered as one synthetic PNG file. The marker travels in
  // the existing optional offer field so older peers still receive a PNG file.
  static constexpr uint64_t kMaxImageBytes = 16 * 1024 * 1024;

  struct Entry {
    uint32_t id;
    std::string name;
    uint64_t size;
    std::string mime;
  };
  struct Files {
    std::filesystem::path directory;
    std::vector<std::string> paths;
    ~Files();
  };
  explicit ClipboardFilePromise(std::vector<Entry> entries) : entries_(std::move(entries)) {}
  const std::vector<Entry>& entries() const { return entries_; }
  // A single PNG that the sender flagged as a clipboard image, not a file the
  // user copied from a file manager. Only then may a native provider publish
  // image formats alongside the file description.
  bool image() const {
    return entries_.size() == 1 && entries_[0].mime == "image/png" &&
        entries_[0].size > 0 && entries_[0].size <= kMaxImageBytes;
  }
  void SetRequest(std::function<void()> request);
  bool Request();
  // Background/native transfer threads only. Cancel always wakes waiters.
  std::shared_ptr<Files> Wait();
  void Resolve(std::shared_ptr<Files> files);
  void Cancel();
  void Fail();
  bool failed() const;
  bool valid() const;

 private:
  const std::vector<Entry> entries_;
  mutable std::mutex mutex_;
  std::condition_variable wake_;
  std::function<void()> request_;
  std::shared_ptr<Files> files_;
  bool requested_ = false, cancelled_ = false, failed_ = false;
};

}  // namespace crossdesk

#endif
