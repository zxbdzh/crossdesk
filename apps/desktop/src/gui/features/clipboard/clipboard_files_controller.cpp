#include "clipboard_controller.h"

#include <SDL3/SDL_clipboard.h>
#include <shared_mutex>

#include <fstream>
#include <random>

#include "clipboard.h"
#include "filesystem_utf8.h"
#include "rd_log.h"
#include "runtime/gui_runtime.h"

namespace crossdesk {
namespace {

std::string Utf8(const std::filesystem::path& path) {
  const auto value = path.u8string();
  return {value.begin(), value.end()};
}

}  // namespace

struct ClipboardController::FileSession {
  std::weak_ptr<PeerEventHandler> events;
  std::weak_ptr<gui_detail::RemoteSession> viewer;
  bool controlling = false;
  std::unique_ptr<ClipboardFileTransfer> transfer;
};

bool ClipboardController::FileSessionActive(const std::string& remote,
                                            const std::shared_ptr<FileSession>& session) {
  if (!session || !Enabled() || owner_.unattended_host_) return false;
  const auto events = session->events.lock();
  if (!events || !events->DataAllowed()) return false;
  if (session->controlling) {
    const auto viewer = session->viewer.lock();
    if (!viewer || viewer->closing_ || owner_.FindRemoteSession(remote) != viewer ||
        viewer->peer_events_ != events) return false;
  } else if (!owner_.IsAuthorizedController(remote) || owner_.ControllerEvents(remote) != events) {
    return false;
  }
  std::lock_guard lock(file_sessions_mutex_);
  const auto found = file_sessions_.find(remote);
  return found != file_sessions_.end() && found->second == session;
}

void ClipboardController::SetFileSupport(const std::string& remote, PeerEventHandler* source,
                                         bool supported) {
#ifndef __OHOS__
  if (!events_enabled_.load() || owner_.unattended_host_) return;
  const auto viewer = owner_.FindRemoteSession(remote);
  const auto events = viewer ? viewer->peer_events_ : owner_.ControllerEvents(remote);
  if (!events || events.get() != source || !events->DataAllowed()) return;
  std::shared_ptr<FileSession> previous;
  {
    std::lock_guard lock(file_sessions_mutex_);
    if (!events_enabled_.load()) return;
    auto& slot = file_sessions_[remote];
    if (supported && slot && slot->events.lock() == events) return;
    previous = std::move(slot);
    if (!supported) file_sessions_.erase(remote);
    else {
      auto session = std::make_shared<FileSession>();
      session->events = events; session->viewer = viewer; session->controlling = bool(viewer);
      const std::weak_ptr<FileSession> weak = session;
      session->transfer = std::make_unique<ClipboardFileTransfer>(
          [this, remote, weak](const std::string& packet) {
            const auto session = weak.lock();
            if (!sync_generation_.load() && !ClipboardFileTransfer::IsRevocation(packet)) return false;
            if (!FileSessionActive(remote, session)) return false;
            const auto events = session->events.lock();
            if (!events) return false;
            auto callback = events->EnterCallback();
            if (!callback || !events->DataAllowed()) return false;
            if (!session->controlling)
              return owner_.SendControllerData(remote, packet.data(), packet.size(),
                                                kClipboardFilesStream) == 0;
            const auto viewer = session->viewer.lock();
            std::shared_lock lock(owner_.remote_sessions_mutex_);
            return viewer && !viewer->closing_ && viewer->peer_ &&
                ((!viewer->view_only_ && viewer->clipboard_sync_enabled_) ||
                 ClipboardFileTransfer::IsRevocation(packet)) &&
                MiniRtcSendReliableDataFrame(viewer->peer_, packet.data(), packet.size(),
                                            kClipboardFilesStream) == 0;
          }, [this, remote, weak]() -> std::optional<uint64_t> {
            const auto session = weak.lock();
            if (!FileSessionActive(remote, session)) return {};
            if (session->controlling) {
              const auto viewer = session->viewer.lock();
              if (!viewer || !viewer->CanSyncClipboard()) return {};
            }
            std::lock_guard lock(pending_mutex_);
            if (!sync_generation_.load()) return {};
            return clipboard_revision_.load();
          }, [this, remote, weak](std::shared_ptr<ClipboardFilePromise> offer,
                                  uint64_t revision, uint32_t token) {
            const auto session = weak.lock();
            if (!FileSessionActive(remote, session)) { offer->Cancel(); return; }
            const std::weak_ptr<ClipboardFilePromise> pending_offer = offer;
            offer->SetRequest([weak, pending_offer, token] {
              const auto session = weak.lock();
              if (session && session->transfer->Current(token)) session->transfer->Paste(token);
              else if (const auto offer = pending_offer.lock()) offer->Cancel();
            });
            std::optional<PendingFiles> previous;
            {
              std::lock_guard lock(pending_mutex_);
              if (!sync_generation_.load() || !session->transfer->Current(token)) {
                offer->Cancel();
                return;
              }
              previous.swap(pending_files_);
              if (Enabled())
                pending_files_ = PendingFiles{remote, weak, std::move(offer), revision, token};
            }
            if (previous) if (const auto old = previous->session.lock())
              old->transfer->CancelReceive(previous->token);
          }, ClipboardFileTransfer::Progress{},
          [this, weak, token = uint32_t{}, id = uint64_t{}]
              (const ClipboardFileTransfer::ReceiveProgress& progress) mutable {
            if (token != progress.token) {
              token = progress.token; id = ++next_file_progress_id_;
            }
            std::lock_guard lock(file_progress_mutex_);
            if (id <= dismissed_file_progress_id_ || (file_progress_ && file_progress_->id > id)) return;
            const auto now = std::chrono::steady_clock::now();
            if (!file_progress_ || file_progress_->id != id)
              file_progress_ = Notification{id, progress, now, now};
            else {
              if (file_progress_->transfer.status != progress.status) file_progress_->updated = now;
              file_progress_->transfer = progress;
            }
            file_progress_session_ = weak;
          });
      slot = std::move(session);
    }
  }
  if (previous) previous->transfer->Stop();
#endif
}

void ClipboardController::ReceiveFiles(const char* data, size_t size, const std::string& remote,
                                       PeerEventHandler* source) {
  const auto generation = sync_generation_.load();
  if (!generation) return;
  std::shared_ptr<FileSession> session;
  {
    std::lock_guard lock(file_sessions_mutex_);
    const auto found = file_sessions_.find(remote);
    if (found != file_sessions_.end()) session = found->second;
  }
  if (!FileSessionActive(remote, session) || session->events.lock().get() != source) return;
  std::lock_guard lock(file_sessions_mutex_);
  if (session->controlling) {
    const auto viewer = session->viewer.lock();
    if (!viewer || !viewer->clipboard_sync_enabled_) return;
  }
  if (sync_generation_.load() == generation) session->transfer->Receive(data, size);
}

void ClipboardController::SendLocalCopy(bool changed) {
  // One payload wins: a synthesized screenshot, real files, or nothing.
  const bool image = !last_image_path_.empty();
  const std::vector<std::string> paths =
      image ? std::vector<std::string>{last_image_path_} : last_files_;
  const std::string mime = image ? "image/png" : std::string();
  std::vector<std::pair<std::string, std::shared_ptr<FileSession>>> sessions;
  {
    std::lock_guard lock(file_sessions_mutex_);
    for (const auto& entry : file_sessions_) sessions.push_back(entry);
  }
  for (const auto& [remote, session] : sessions) {
    if (!FileSessionActive(remote, session)) {
      {
        std::lock_guard lock(file_sessions_mutex_);
        const auto found = file_sessions_.find(remote);
        if (found != file_sessions_.end() && found->second == session) file_sessions_.erase(found);
      }
      session->transfer->Stop();
      continue;
    }
    const auto viewer = session->viewer.lock();
    if (session->controlling && (!viewer || !viewer->clipboard_sync_enabled_)) continue;
    if (changed) session->transfer->Copy({});
    if (paths.empty()) continue;
    if (session->controlling) {
      const auto viewer = session->viewer.lock();
      if (!viewer) continue;
      if (!viewer->stream_window_open_ || !viewer->last_focused_stream_ || !viewer->control_mouse_) {
        if (deferred_file_session_.lock() == viewer) deferred_file_session_.reset();
        continue;
      }
      if (!viewer->clipboard_focused_) {
        if (changed && viewer->stream_window_open_ && viewer->last_focused_stream_ && viewer->control_mouse_)
          deferred_file_session_ = viewer;
        continue;
      }
      if (!changed && deferred_file_session_.lock() != viewer) continue;
      session->transfer->Copy(paths, mime);
      deferred_file_session_.reset();
    } else if (changed) session->transfer->Copy(paths, mime);
  }
}

void ClipboardController::ClearLocalImage() {
  last_image_path_.clear();
  last_image_hash_ = 0;
  if (image_directory_.empty()) return;
  std::error_code ec;
  // Best effort: an in-flight paste may still hold the file open on Windows.
  // The next image creates a fresh directory, and the OS cleans temp leftovers.
  std::filesystem::remove_all(PathFromUtf8(image_directory_), ec);
  image_directory_.clear();
}

void ClipboardController::HandleLocalImage(bool baseline) {
  if (!Clipboard::HasImage()) {
    if (last_image_path_.empty()) return;
    ++clipboard_revision_;
    ClearLocalImage();
    if (!baseline) SendLocalCopy(true);
    return;
  }
  const auto png = Clipboard::GetImagePng();
  if (!png) {
    LOG_WARN("Failed to read clipboard image; keeping the previous payload");
    return;
  }
  // FNV-1a keeps repeated notifications for the same pixels from re-sending.
  uint64_t hash = 1469598103934665603ull;
  for (const unsigned char byte : *png) hash = (hash ^ byte) * 1099511628211ull;
  if (hash == last_image_hash_ && !last_image_path_.empty()) return;

  if (image_directory_.empty()) {
    std::error_code ec;
    const auto root = std::filesystem::temp_directory_path(ec);
    if (ec) return;
    std::random_device random;
    const auto directory = root / ("crossdesk-clipboard-image-" +
        std::to_string(random()) + "-" + std::to_string(random()));
    if (!std::filesystem::create_directory(directory, ec) || ec) return;
    std::filesystem::permissions(directory, std::filesystem::perms::owner_all,
                                 std::filesystem::perm_options::replace, ec);
    image_directory_ = Utf8(directory);
  }
  // Unique names avoid overwriting a file that a running paste still reads.
  const std::string name = next_image_sequence_++ == 0
      ? "Screenshot.png"
      : "Screenshot " + std::to_string(next_image_sequence_) + ".png";
  const auto directory = PathFromUtf8(image_directory_);
  const auto path = directory / PathFromUtf8(name);
  {
    std::ofstream output(path, std::ios::binary | std::ios::trunc);
    if (!output || !output.write(png->data(), std::streamsize(png->size()))) {
      LOG_WARN("Failed to stage clipboard image at {}", Utf8(path));
      return;
    }
  }
  const std::string previous = last_image_path_;
  last_image_path_ = Utf8(path);
  last_image_hash_ = hash;
  last_text_.clear();
  last_files_.clear();
  local_files_ = false;
  deferred_local_session_.reset();
  deferred_file_session_.reset();
  if (!previous.empty() && previous != last_image_path_) {
    std::error_code ec;
    std::filesystem::remove(PathFromUtf8(previous), ec);
  }
  if (baseline) return;
  ++clipboard_revision_;
  SendLocalCopy(true);
}

void ClipboardController::ApplyPendingFiles() {
#ifndef __OHOS__
  if (file_offer_ && (!file_offer_->offer->valid() ||
      !FileSessionActive(file_offer_->remote, file_offer_->session.lock()))) ClearFileOffer();
  std::optional<PendingFiles> pending;
  { std::lock_guard lock(pending_mutex_); pending.swap(pending_files_); }
  if (!pending) return;
  const auto session = pending->session.lock();
  const auto reject = [&] { if (session) session->transfer->CancelReceive(pending->token); };
  // Observe a local copy even when SDL has not delivered its notification yet.
  HandleLocalUpdate();
  if (!FileSessionActive(pending->remote, session)) { reject(); return; }
  if (session->controlling) {
    const auto viewer = session->viewer.lock();
    if (!viewer || !viewer->clipboard_sync_enabled_ || !viewer->stream_window_open_ ||
        !viewer->last_focused_stream_ || !viewer->control_mouse_) {
      reject(); return;
    }
  }
  std::lock_guard commit_lock(pending_mutex_);
  if (pending->revision != clipboard_revision_.load() ||
      !session->transfer->Current(pending->token)) { reject(); return; }
  ClearFileOffer();
  Clipboard::FileOfferError error = Clipboard::FileOfferError::PublishFailed;
  if (!Clipboard::SetFileOffer(pending->offer, &error)) {
    LOG_WARN("Failed to publish clipboard file offer");
    // Reject metadata without starting a download, but explain why this
    // receiver cannot paste instead of leaving its user with a silent failure.
    pending->offer->Cancel();
    {
      std::lock_guard lock(file_progress_mutex_);
      const auto now = std::chrono::steady_clock::now();
      Notification notice;
      notice.id = ++next_file_progress_id_;
      notice.transfer.token = pending->token;
      notice.transfer.status = file_transfer::ReceiveStatus::Failed;
      notice.started = notice.updated = now;
      notice.offer_error = error;
      file_progress_ = notice;
      file_progress_session_ = session;
    }
    session->transfer->CancelReceive(pending->token);
    return;
  }
  ++clipboard_revision_;
  last_files_.clear();
  last_text_.clear(); local_files_ = false;
  deferred_file_session_.reset(); deferred_local_session_.reset();
  // The remote offer now owns the clipboard; never echo our own image back.
  ClearLocalImage();
  file_offer_ = std::move(pending);
#endif
}

void ClipboardController::ClearFileOffer() {
#ifndef __OHOS__
  if (!file_offer_) return;
  if (file_offer_->offer->failed()) {
    std::lock_guard lock(file_progress_mutex_);
    if (file_progress_ && file_progress_->transfer.token == file_offer_->token &&
        file_progress_session_.lock() == file_offer_->session.lock()) {
      file_progress_->transfer.status = file_transfer::ReceiveStatus::Failed;
      file_progress_->updated = std::chrono::steady_clock::now();
    }
  }
  if (const auto session = file_offer_->session.lock())
    session->transfer->CancelReceive(file_offer_->token);
  file_offer_->offer->Cancel();
  Clipboard::ClearFileOffer();
  file_offer_.reset();
#endif
}

void ClipboardController::RevokeSessionFileOffers(const std::string& remote) {
  std::shared_ptr<FileSession> session;
  {
    std::lock_guard lock(file_sessions_mutex_);
    const auto it = file_sessions_.find(remote);
    if (it != file_sessions_.end()) session = it->second;
  }
  if (session) session->transfer->Revoke();
  if (file_offer_ && file_offer_->remote == remote) ClearFileOffer();
}

void ClipboardController::RevokeFileOffers() {
  std::vector<std::shared_ptr<FileSession>> sessions;
  {
    std::lock_guard lock(file_sessions_mutex_);
    for (const auto& [_, session] : file_sessions_) sessions.push_back(session);
  }
  for (const auto& session : sessions) session->transfer->Revoke();
  ClearFileOffer();
}

void ClipboardController::StopFiles() {
  ClearFileOffer();
  ClearLocalImage();
  std::unordered_map<std::string, std::shared_ptr<FileSession>> sessions;
  { std::lock_guard lock(file_sessions_mutex_); sessions.swap(file_sessions_); }
  for (const auto& [_, session] : sessions) session->transfer->Stop();
  { std::lock_guard lock(pending_mutex_); pending_files_.reset(); }
  {
    std::lock_guard lock(file_progress_mutex_);
    file_progress_.reset();
    text_notice_.reset();
    file_progress_session_.reset();
  }
}

void ClipboardController::CancelFileReceive(uint64_t id) {
  std::shared_ptr<FileSession> session;
  uint32_t token = 0;
  {
    std::lock_guard lock(file_progress_mutex_);
    if (!file_progress_ || file_progress_->id != id ||
        file_progress_->transfer.status != file_transfer::ReceiveStatus::Receiving) return;
    session = file_progress_session_.lock(); token = file_progress_->transfer.token;
  }
  if (file_offer_ && file_offer_->token == token && file_offer_->session.lock() == session)
    file_offer_->offer->Cancel();
  if (session) session->transfer->CancelReceive(token);
}

}  // namespace crossdesk
