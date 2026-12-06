// End-to-end check for Windows image clipboard sync.
//
// The test runs on a private window station, so it never reads or replaces the
// clipboard of the logged-in desktop. It covers:
//   1. reading a native CF_BITMAP/DIB clipboard image and encoding it to PNG;
//   2. carrying that PNG as a lazy "image/png" file offer between two transfer
//      peers that only exchange packets in memory;
//   3. publishing the received offer and reading PNG / CF_DIB back from the
//      system clipboard, which is what Paint, Office and chat apps do on paste.

#include <windows.h>
#include <ole2.h>
#include <wincodec.h>
#include <wrl/client.h>

#include <atomic>
#include <chrono>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <iterator>
#include <memory>
#include <optional>
#include <string>
#include <thread>
#include <vector>

#include "clipboard.h"
#include "clipboard_file_promise.h"
#include "clipboard_file_transfer.h"
#include "filesystem_utf8.h"

using Microsoft::WRL::ComPtr;

namespace {

int g_failures = 0;

std::string Utf8(const std::filesystem::path& path) {
  const auto value = path.u8string();
  return {value.begin(), value.end()};
}

bool Check(bool condition, const char* message) {
  if (condition) return true;
  ++g_failures;
  std::cerr << "FAIL: " << message << " (Win32=" << GetLastError() << ")\n";
  return false;
}

// A private window station keeps the test clipboard out of the user's desktop.
// Some sandboxed/session-restricted environments refuse to create one; main()
// then falls back to the system clipboard only when it is already empty.
class PrivateStation {
 public:
  bool Create() {
    const auto name = L"CrossDeskClipTest-" + std::to_wstring(GetCurrentProcessId());
    station_ = CreateWindowStationW(name.c_str(), 0, WINSTA_ALL_ACCESS, nullptr);
    if (!station_) return false;
    if (!SetProcessWindowStation(station_)) return false;
    desktop_ = CreateDesktopW(L"test", nullptr, nullptr, 0, GENERIC_ALL, nullptr);
    return desktop_ && SetThreadDesktop(desktop_);
  }
  ~PrivateStation() {
    // The clipboard owner thread may still have a window here; leaving the
    // station open until process exit is harmless and avoids ERROR_BUSY.
    if (desktop_) CloseDesktop(desktop_);
    if (station_) CloseWindowStation(station_);
  }

 private:
  HWINSTA station_ = nullptr;
  HDESK desktop_ = nullptr;
};

bool ClipboardIsEmpty() {
  if (!OpenClipboard(nullptr)) return false;
  const bool empty = !IsClipboardFormatAvailable(CF_UNICODETEXT) &&
                     !IsClipboardFormatAvailable(CF_HDROP) &&
                     !IsClipboardFormatAvailable(CF_BITMAP) &&
                     !IsClipboardFormatAvailable(CF_DIB) &&
                     !IsClipboardFormatAvailable(CF_DIBV5);
  CloseClipboard();
  return empty;
}

void ClearClipboard() {
  if (!OpenClipboard(nullptr)) return;
  EmptyClipboard();
  CloseClipboard();
}

struct ImageFixture {
  static constexpr int kWidth = 64;
  static constexpr int kHeight = 48;
  // Two clearly different halves so a row-order mistake is visible.
  static constexpr uint32_t kTop = 0x00ff0000;     // red
  static constexpr uint32_t kBottom = 0x0000ff00;  // green
};

bool PutBitmapOnClipboard() {
  BITMAPINFO info{};
  info.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
  info.bmiHeader.biWidth = ImageFixture::kWidth;
  info.bmiHeader.biHeight = ImageFixture::kHeight;  // bottom-up
  info.bmiHeader.biPlanes = 1;
  info.bmiHeader.biBitCount = 32;
  info.bmiHeader.biCompression = BI_RGB;

  void* bits = nullptr;
  // A private window station has no screen DC; DIB sections do not need one.
  HBITMAP bitmap = CreateDIBSection(nullptr, &info, DIB_RGB_COLORS, &bits, nullptr, 0);
  if (!bitmap || !bits) return false;
  auto* pixels = static_cast<uint32_t*>(bits);
  for (int y = 0; y < ImageFixture::kHeight; ++y) {
    const uint32_t color = y < ImageFixture::kHeight / 2 ? ImageFixture::kBottom
                                                         : ImageFixture::kTop;
    for (int x = 0; x < ImageFixture::kWidth; ++x)
      pixels[y * ImageFixture::kWidth + x] = color;
  }

  if (!OpenClipboard(nullptr)) {
    DeleteObject(bitmap);
    return false;
  }
  const bool ok = EmptyClipboard() && SetClipboardData(CF_BITMAP, bitmap);
  CloseClipboard();
  // SetClipboardData takes ownership on success.
  if (!ok) DeleteObject(bitmap);
  return ok;
}

bool WriteFileBytes(const std::filesystem::path& path, const std::string& bytes) {
  std::ofstream output(path, std::ios::binary | std::ios::trunc);
  return output && output.write(bytes.data(), std::streamsize(bytes.size()));
}

bool ReadPngSize(const std::string& png, int* width, int* height) {
  if (png.size() < 24 || png.compare(0, 8, "\x89PNG\r\n\x1a\n", 8) != 0) return false;
  const auto byte = [&](size_t index) {
    return static_cast<uint32_t>(static_cast<unsigned char>(png[index]));
  };
  *width = int((byte(16) << 24) | (byte(17) << 16) | (byte(18) << 8) | byte(19));
  *height = int((byte(20) << 24) | (byte(21) << 16) | (byte(22) << 8) | byte(23));
  return true;
}

// Packet loop between two in-process peers. The receiver's offer callback
// triggers the on-demand paste, mirroring a real user pressing Ctrl+V.
struct Peer {
  std::unique_ptr<crossdesk::ClipboardFileTransfer> transfer;
  std::shared_ptr<crossdesk::ClipboardFilePromise> offer;
  uint32_t token = 0;
};

bool WaitForOffer(Peer& peer, std::chrono::seconds timeout) {
  const auto deadline = std::chrono::steady_clock::now() + timeout;
  while (std::chrono::steady_clock::now() < deadline) {
    if (peer.offer) return true;
    std::this_thread::sleep_for(std::chrono::milliseconds(10));
  }
  return false;
}

bool WaitForFiles(const std::shared_ptr<crossdesk::ClipboardFilePromise>& offer,
                  std::shared_ptr<crossdesk::ClipboardFilePromise::Files>* files,
                  std::chrono::seconds timeout) {
  std::atomic<bool> done{false};
  std::thread watchdog([&] {
    const auto deadline = std::chrono::steady_clock::now() + timeout;
    while (!done.load() && std::chrono::steady_clock::now() < deadline)
      std::this_thread::sleep_for(std::chrono::milliseconds(10));
    if (!done.load()) offer->Cancel();
  });
  *files = offer->Wait();
  done.store(true);
  watchdog.join();
  return *files != nullptr && !(*files)->paths.empty();
}

}  // namespace

int main() {
  using crossdesk::Clipboard;
  using crossdesk::ClipboardFilePromise;
  using crossdesk::ClipboardFileTransfer;

  const HRESULT ole = OleInitialize(nullptr);
  Check(SUCCEEDED(ole), "OleInitialize on the test thread");

  PrivateStation station;
  bool isolated = station.Create();
  if (!isolated) {
    // No private station: only touch the real clipboard when it is empty, and
    // leave it empty again afterwards. Never destroy the user's own content.
    if (!ClipboardIsEmpty()) {
      std::cout << "SKIP: private window station unavailable and the system "
                   "clipboard is in use\n";
      return 0;
    }
    std::cout << "NOTE: private window station unavailable; using the empty "
                 "system clipboard\n";
  }

  // 1. Native image read + WIC encoding.
  Check(PutBitmapOnClipboard(), "put synthetic bitmap on clipboard");
  // This is the original reported gap: before the fix the sync path only
  // looked at files and text, so a pixel-only clipboard produced no payload.
  const auto legacy_files = Clipboard::GetFiles();
  Check(legacy_files.has_value() && legacy_files->empty(),
        "file clipboard does not expose pixel images");
  Check(Clipboard::GetText().empty(), "text clipboard does not expose pixel images");
  Check(Clipboard::HasImage(), "HasImage sees a CF_BITMAP clipboard");
  const auto png = Clipboard::GetImagePng();
  Check(png.has_value(), "GetImagePng encodes the bitmap");
  if (!png) return 1;
  int width = 0, height = 0;
  Check(ReadPngSize(*png, &width, &height), "encoded payload is a PNG");
  Check(width == ImageFixture::kWidth && height == ImageFixture::kHeight,
        "encoded PNG keeps the bitmap size");

  // 2. Lazy transfer with the optional image marker.
  Peer sender, receiver;
  receiver.transfer = std::make_unique<ClipboardFileTransfer>(
      [&sender](const std::string& packet) {
        sender.transfer->Receive(packet.data(), packet.size());
        return true;
      },
      [] { return std::optional<uint64_t>{1}; },
      [&receiver](std::shared_ptr<ClipboardFilePromise> offer, uint64_t,
                  uint32_t token) {
        receiver.offer = std::move(offer);
        receiver.token = token;
        receiver.offer->SetRequest([&receiver, token] {
          receiver.transfer->Paste(token);
        });
      });
  sender.transfer = std::make_unique<ClipboardFileTransfer>(
      [&receiver](const std::string& packet) {
        receiver.transfer->Receive(packet.data(), packet.size());
        return true;
      },
      [] { return std::optional<uint64_t>{1}; },
      [](std::shared_ptr<ClipboardFilePromise>, uint64_t, uint32_t) {});

  const auto root = std::filesystem::temp_directory_path() /
      (std::wstring(L"crossdesk-image-test-") + std::to_wstring(GetCurrentProcessId()));
  std::error_code ec;
  std::filesystem::create_directories(root, ec);
  const auto image_path = root / L"Screenshot.png";
  Check(WriteFileBytes(image_path, *png), "stage the PNG for transfer");

  sender.transfer->Copy({Utf8(image_path)}, "image/png");
  Check(WaitForOffer(receiver, std::chrono::seconds(10)), "receiver sees the offer");
  if (receiver.offer) {
    Check(receiver.offer->image(), "offer is marked as an image");
    Check(receiver.offer->entries().size() == 1 &&
              receiver.offer->entries()[0].mime == "image/png",
          "offer carries mime=image/png");
    Check(receiver.offer->Request(), "paste request starts the download");
    std::shared_ptr<ClipboardFilePromise::Files> received;
    Check(WaitForFiles(receiver.offer, &received, std::chrono::seconds(10)),
          "receiver downloads the image on demand");
    if (received && !received->paths.empty()) {
      std::ifstream input(crossdesk::PathFromUtf8(received->paths[0]), std::ios::binary);
      const std::string downloaded((std::istreambuf_iterator<char>(input)),
                                   std::istreambuf_iterator<char>());
      Check(downloaded == *png, "downloaded bytes match the source PNG");

      // 3. Publish the received offer as a real clipboard image.
      Check(Clipboard::SetFileOffer(receiver.offer), "publish the image offer");
      IDataObject* object = nullptr;
      HRESULT ole_clipboard = CLIPBRD_E_CANT_OPEN;
      // Clipboard managers may hold the clipboard open for a few milliseconds.
      for (int attempt = 0; attempt < 50; ++attempt) {
        ole_clipboard = OleGetClipboard(&object);
        if (SUCCEEDED(ole_clipboard)) break;
        object = nullptr;
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
      }
      if (FAILED(ole_clipboard))
        std::cerr << "OleGetClipboard hr=0x" << std::hex << ole_clipboard
                  << std::dec << '\n';
      Check(SUCCEEDED(ole_clipboard), "OleGetClipboard returns the offer");
      if (object) {
        const UINT png_format = RegisterClipboardFormatW(L"PNG");
        STGMEDIUM medium{};
        FORMATETC png_request{static_cast<CLIPFORMAT>(png_format), nullptr,
                              DVASPECT_CONTENT, -1, TYMED_HGLOBAL};
        if (Check(SUCCEEDED(object->GetData(&png_request, &medium)),
                  "GetData(PNG) renders the image")) {
          const void* bytes = GlobalLock(medium.hGlobal);
          const std::string clipboard_png(static_cast<const char*>(bytes),
                                          GlobalSize(medium.hGlobal));
          GlobalUnlock(medium.hGlobal);
          ReleaseStgMedium(&medium);
          Check(clipboard_png == *png, "clipboard exposes the original PNG bytes");
        }

        STGMEDIUM dib_medium{};
        FORMATETC dib_request{CF_DIB, nullptr, DVASPECT_CONTENT, -1, TYMED_HGLOBAL};
        if (Check(SUCCEEDED(object->GetData(&dib_request, &dib_medium)),
                  "GetData(CF_DIB) renders for Paint")) {
          const auto* dib = static_cast<const BITMAPINFOHEADER*>(
              GlobalLock(dib_medium.hGlobal));
          Check(dib != nullptr, "CF_DIB payload is memory backed");
          if (dib) {
            Check(dib->biWidth == ImageFixture::kWidth &&
                      dib->biHeight == ImageFixture::kHeight &&
                      dib->biBitCount == 32,
                  "CF_DIB keeps size and 32bpp");
            const auto* pixels = reinterpret_cast<const uint32_t*>(dib + 1);
            // WIC materializes 32bpp BGRA with alpha 255; only RGB is meaningful.
            constexpr uint32_t kRgbMask = 0x00ffffff;
            // DIB rows are bottom-up: row 0 is the bottom (green) half.
            if ((pixels[0] & kRgbMask) != (ImageFixture::kBottom & kRgbMask) ||
                (pixels[(ImageFixture::kHeight - 1) * ImageFixture::kWidth] & kRgbMask) !=
                    (ImageFixture::kTop & kRgbMask)) {
              std::cerr << "DIB pixels bottom=0x" << std::hex << pixels[0]
                        << " top=0x"
                        << pixels[(ImageFixture::kHeight - 1) * ImageFixture::kWidth]
                        << std::dec << '\n';
            }
            Check((pixels[0] & kRgbMask) == (ImageFixture::kBottom & kRgbMask),
                  "CF_DIB bottom row is green");
            Check((pixels[(ImageFixture::kHeight - 1) * ImageFixture::kWidth] & kRgbMask) ==
                      (ImageFixture::kTop & kRgbMask),
                  "CF_DIB top row is red");
            GlobalUnlock(dib_medium.hGlobal);
          }
          ReleaseStgMedium(&dib_medium);
        }
        object->Release();
      }
      Clipboard::ClearFileOffer();
    }
  }

  // 4. Ordinary files keep their old behavior; only image/png is special.
  {
    ClipboardFilePromise plain({{1, "photo.png", 1024, ""}});
    Check(!plain.image(), "a normal PNG file is not treated as an image");
    ClipboardFilePromise marked({{1, "Screenshot.png", 1024, "image/png"}});
    Check(marked.image(), "an image marker on one PNG is accepted");
    ClipboardFilePromise mixed({{1, "a.png", 8, "image/png"}, {2, "b.png", 8, "image/png"}});
    Check(!mixed.image(), "multiple entries never count as an image");
    ClipboardFilePromise oversized(
        {{1, "Screenshot.png", ClipboardFilePromise::kMaxImageBytes + 1, "image/png"}});
    Check(!oversized.image(), "oversized image offers are rejected");
  }

  sender.transfer.reset();
  receiver.transfer.reset();
  Clipboard::ClearFileOffer();
  if (!isolated) ClearClipboard();
  std::filesystem::remove_all(root, ec);

  if (g_failures) {
    std::cerr << g_failures << " check(s) failed\n";
    if (SUCCEEDED(ole)) OleUninitialize();
    return 1;
  }
  std::cout << "windows_clipboard_image_test passed\n";
  if (SUCCEEDED(ole)) OleUninitialize();
  return 0;
}
