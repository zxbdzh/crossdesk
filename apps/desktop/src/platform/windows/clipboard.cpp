#include "clipboard.h"

#include <windows.h>
#include <shlobj.h>
#include <shellapi.h>
#include <wincodec.h>
#include <wrl/client.h>

#include <cstring>
#include <optional>
#include <string>

#include "platform/clipboard_backend.h"
#include "rd_log.h"
#include "filesystem_utf8.h"

using Microsoft::WRL::ComPtr;

namespace crossdesk {
namespace {

HWND g_clipboard_window = nullptr;
constexpr const char* kClipboardWindowClass = "CrossDeskClipboardMonitor";

// Hard limits so a crafted or huge bitmap cannot freeze the UI thread or
// exceed the clipboard-files message budget.
constexpr size_t kMaxImagePngBytes = 16 * 1024 * 1024;
constexpr UINT kMaxImageDimension = 8192;

// Encode a clipboard bitmap as PNG through WIC. The caller must keep the
// clipboard open: CF_BITMAP handles become invalid after CloseClipboard().
bool EncodePngFromBitmap(HBITMAP bitmap, std::string* png) {
  BITMAP info{};
  if (!bitmap || GetObjectW(bitmap, sizeof(info), &info) != sizeof(info) ||
      info.bmWidth <= 0 || info.bmHeight <= 0 ||
      UINT(info.bmWidth) > kMaxImageDimension || UINT(info.bmHeight) > kMaxImageDimension)
    return false;

  ComPtr<IWICImagingFactory> factory;
  if (FAILED(CoCreateInstance(CLSID_WICImagingFactory, nullptr, CLSCTX_INPROC_SERVER,
                              IID_PPV_ARGS(factory.GetAddressOf()))))
    return false;

  ComPtr<IWICBitmap> source;
  if (FAILED(factory->CreateBitmapFromHBITMAP(bitmap, nullptr, WICBitmapIgnoreAlpha,
                                              source.GetAddressOf())))
    return false;

  ComPtr<IStream> stream;
  if (FAILED(CreateStreamOnHGlobal(nullptr, TRUE, stream.GetAddressOf()))) return false;
  ComPtr<IWICBitmapEncoder> encoder;
  if (FAILED(factory->CreateEncoder(GUID_ContainerFormatPng, nullptr,
                                    encoder.GetAddressOf())) ||
      FAILED(encoder->Initialize(stream.Get(), WICBitmapEncoderNoCache)))
    return false;

  ComPtr<IWICBitmapFrameEncode> frame;
  ComPtr<IPropertyBag2> properties;
  if (FAILED(encoder->CreateNewFrame(frame.GetAddressOf(), properties.GetAddressOf())) ||
      FAILED(frame->Initialize(properties.Get())))
    return false;

  UINT width = 0, height = 0;
  if (FAILED(source->GetSize(&width, &height)) || FAILED(frame->SetSize(width, height)))
    return false;
  // Screenshots carry no meaningful alpha; 24bpp avoids inventing one.
  WICPixelFormatGUID format = GUID_WICPixelFormat24bppBGR;
  if (FAILED(frame->SetPixelFormat(&format)) ||
      FAILED(frame->WriteSource(source.Get(), nullptr)) ||
      FAILED(frame->Commit()) || FAILED(encoder->Commit()))
    return false;

  STATSTG stat{};
  if (FAILED(stream->Stat(&stat, STATFLAG_NONAME)) ||
      stat.cbSize.QuadPart > kMaxImagePngBytes)
    return false;
  LARGE_INTEGER start{};
  ULARGE_INTEGER position{};
  if (FAILED(stream->Seek(start, STREAM_SEEK_SET, &position))) return false;
  png->resize(size_t(stat.cbSize.QuadPart));
  ULONG read = 0;
  if (!png->empty() &&
      (FAILED(stream->Read(png->data(), ULONG(png->size()), &read)) ||
       read != png->size()))
    return false;
  return png->size() > 8 && png->compare(0, 8, "\x89PNG\r\n\x1a\n", 8) == 0;
}

bool ReadClipboardPng(UINT format, std::string* png) {
  HANDLE data = GetClipboardData(format);
  if (!data) return false;
  const SIZE_T size = GlobalSize(data);
  if (!size || size > kMaxImagePngBytes) return false;
  const void* bytes = GlobalLock(data);
  if (!bytes) return false;
  const bool valid = size > 8 &&
      std::memcmp(bytes, "\x89PNG\r\n\x1a\n", 8) == 0;
  if (valid) png->assign(static_cast<const char*>(bytes), size);
  GlobalUnlock(data);
  return valid;
}

LRESULT CALLBACK ClipboardWindowProc(HWND window, UINT message, WPARAM wparam,
                                     LPARAM lparam) {
  if (message == WM_CLIPBOARDUPDATE) {
    platform::HandleClipboardChange();
    return 0;
  }
  return DefWindowProc(window, message, wparam, lparam);
}

}  // namespace

std::string Clipboard::GetText() {
  if (!OpenClipboard(nullptr)) {
    LOG_ERROR("Clipboard::GetText: failed to open clipboard");
    return {};
  }

  std::string result;
  HANDLE data = GetClipboardData(CF_UNICODETEXT);
  if (data) {
    const wchar_t* text = static_cast<const wchar_t*>(GlobalLock(data));
    if (text) {
      const int size =
          WideCharToMultiByte(CP_UTF8, 0, text, -1, nullptr, 0, nullptr, nullptr);
      if (size > 1) {
        result.resize(static_cast<size_t>(size));
        WideCharToMultiByte(CP_UTF8, 0, text, -1, result.data(), size,
                            nullptr, nullptr);
        result.resize(static_cast<size_t>(size - 1));
      }
      GlobalUnlock(data);
    }
  }
  CloseClipboard();
  return result;
}

bool Clipboard::SetText(const std::string& text) {
  if (!OpenClipboard(nullptr)) {
    LOG_ERROR("Clipboard::SetText: failed to open clipboard");
    return false;
  }
  if (!EmptyClipboard()) {
    LOG_ERROR("Clipboard::SetText: failed to empty clipboard");
    CloseClipboard();
    return false;
  }

  const int size =
      MultiByteToWideChar(CP_UTF8, 0, text.c_str(), -1, nullptr, 0);
  HGLOBAL memory =
      size > 0 ? GlobalAlloc(GMEM_MOVEABLE, size * sizeof(wchar_t)) : nullptr;
  if (!memory) {
    LOG_ERROR("Clipboard::SetText: failed to allocate memory");
    CloseClipboard();
    return false;
  }

  wchar_t* output = static_cast<wchar_t*>(GlobalLock(memory));
  if (!output) {
    GlobalFree(memory);
    CloseClipboard();
    return false;
  }
  MultiByteToWideChar(CP_UTF8, 0, text.c_str(), -1, output, size);
  GlobalUnlock(memory);
  if (!SetClipboardData(CF_UNICODETEXT, memory)) {
    GlobalFree(memory);
    CloseClipboard();
    return false;
  }
  CloseClipboard();
  return true;
}

bool Clipboard::HasText() {
  if (!OpenClipboard(nullptr)) return false;
  const bool result = IsClipboardFormatAvailable(CF_UNICODETEXT) ||
                      IsClipboardFormatAvailable(CF_TEXT);
  CloseClipboard();
  return result;
}

bool Clipboard::HasImage() {
  if (!OpenClipboard(nullptr)) return false;
  const UINT png = RegisterClipboardFormatW(L"PNG");
  const UINT image_png = RegisterClipboardFormatW(L"image/png");
  const bool result =
      (png && IsClipboardFormatAvailable(png)) ||
      (image_png && IsClipboardFormatAvailable(image_png)) ||
      // Windows synthesizes CF_BITMAP from CF_DIB/CF_DIBV5 on demand, which
      // covers Paint, the Snipping Tool and most screenshot utilities.
      IsClipboardFormatAvailable(CF_BITMAP) ||
      IsClipboardFormatAvailable(CF_DIB) ||
      IsClipboardFormatAvailable(CF_DIBV5);
  CloseClipboard();
  return result;
}

std::optional<std::string> Clipboard::GetImagePng() {
  if (!OpenClipboard(nullptr)) {
    LOG_ERROR("Clipboard::GetImagePng: failed to open clipboard");
    return std::nullopt;
  }
  std::string png;
  const UINT png_format = RegisterClipboardFormatW(L"PNG");
  const UINT image_png = RegisterClipboardFormatW(L"image/png");
  // Prefer the source's own PNG bytes: no re-encoding and alpha is preserved.
  if (!(png_format && ReadClipboardPng(png_format, &png)) &&
      !(image_png && ReadClipboardPng(image_png, &png))) {
    const HBITMAP bitmap = static_cast<HBITMAP>(GetClipboardData(CF_BITMAP));
    if (bitmap) {
      const HRESULT initialized = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
      // RPC_E_CHANGED_MODE means COM is already initialized with another model;
      // WIC still works there, we just must not call CoUninitialize.
      if (SUCCEEDED(initialized) || initialized == RPC_E_CHANGED_MODE) {
        if (!EncodePngFromBitmap(bitmap, &png)) {
          LOG_WARN("Clipboard::GetImagePng: WIC encoding failed");
          png.clear();
        }
      }
      if (SUCCEEDED(initialized)) CoUninitialize();
    }
  }
  CloseClipboard();
  if (png.empty()) return std::nullopt;
  return png;
}

std::optional<std::vector<std::string>> Clipboard::GetFiles() {
  if (!IsClipboardFormatAvailable(CF_HDROP)) return std::vector<std::string>{};
  // Preserve file precedence when another process briefly holds the clipboard.
  if (!OpenClipboard(nullptr)) return std::nullopt;
  const auto drop = static_cast<HDROP>(GetClipboardData(CF_HDROP));
  std::vector<std::string> paths;
  const UINT count = drop ? DragQueryFileW(drop, 0xFFFFFFFF, nullptr, 0) : 0;
  if (count <= 128) for (UINT i = 0; i < count; ++i) {
    const UINT size = DragQueryFileW(drop, i, nullptr, 0);
    std::wstring path(size + 1, L'\0');
    if (!size || !DragQueryFileW(drop, i, path.data(), size + 1)) break;
    path.resize(size);
    const auto utf8 = std::filesystem::path(path).u8string();
    paths.emplace_back(utf8.begin(), utf8.end());
  }
  CloseClipboard();
  if (!count || paths.size() != count) return std::nullopt;
  return paths;
}

uint64_t Clipboard::ChangeCount() { return GetClipboardSequenceNumber(); }

bool Clipboard::SetFiles(const std::vector<std::string>& paths) {
  if (paths.empty()) return false;
  std::wstring list;
  for (const auto& path : paths) {
    const auto native = PathFromUtf8(path);
    if (!native.is_absolute()) return false;
    list.append(native.native()); list.push_back(L'\0');
  }
  list.push_back(L'\0');
  HGLOBAL memory = GlobalAlloc(GMEM_MOVEABLE | GMEM_ZEROINIT,
                               sizeof(DROPFILES) + list.size() * sizeof(wchar_t));
  if (!memory) return false;
  auto* drop = static_cast<DROPFILES*>(GlobalLock(memory));
  if (!drop) { GlobalFree(memory); return false; }
  drop->pFiles = sizeof(DROPFILES); drop->fWide = TRUE;
  memcpy(reinterpret_cast<char*>(drop) + sizeof(DROPFILES), list.data(),
         list.size() * sizeof(wchar_t));
  GlobalUnlock(memory);
  // OpenClipboard(NULL) cannot own a clipboard after EmptyClipboard().
  static HWND owner = CreateWindowExW(0, L"STATIC", L"CrossDesk file clipboard",
      0, 0, 0, 0, 0, HWND_MESSAGE, nullptr, GetModuleHandleW(nullptr), nullptr);
  if (!owner || !OpenClipboard(owner)) { GlobalFree(memory); return false; }
  const bool ok = EmptyClipboard() && SetClipboardData(CF_HDROP, memory);
  if (!ok) GlobalFree(memory);
  if (ok) {
    // Explorer must copy these temporary files, even if the source used Cut.
    HGLOBAL effect = GlobalAlloc(GMEM_MOVEABLE, sizeof(DWORD));
    if (effect) {
      auto* value = static_cast<DWORD*>(GlobalLock(effect));
      if (value) {
        *value = DROPEFFECT_COPY; GlobalUnlock(effect);
        if (!SetClipboardData(RegisterClipboardFormatW(L"Preferred DropEffect"), effect))
          GlobalFree(effect);
      } else GlobalFree(effect);
    }
  }
  CloseClipboard();
  return ok;
}

namespace platform {

void RunClipboardMonitor(int) {
  WNDCLASSA window_class = {};
  window_class.lpfnWndProc = ClipboardWindowProc;
  window_class.hInstance = GetModuleHandle(nullptr);
  window_class.lpszClassName = kClipboardWindowClass;
  RegisterClassA(&window_class);

  g_clipboard_window = CreateWindowA(
      kClipboardWindowClass, nullptr, 0, 0, 0, 0, 0, HWND_MESSAGE, nullptr,
      nullptr, nullptr);
  if (!g_clipboard_window ||
      !AddClipboardFormatListener(g_clipboard_window)) {
    LOG_ERROR("Failed to initialize clipboard monitor window");
    if (g_clipboard_window) DestroyWindow(g_clipboard_window);
    g_clipboard_window = nullptr;
    return;
  }

  LOG_INFO("Clipboard event monitoring started (Windows)");
  MSG message = {};
  while (ClipboardMonitoring()) {
    const BOOL result = GetMessage(&message, nullptr, 0, 0);
    if (result == 0 || result == -1) break;
    TranslateMessage(&message);
    DispatchMessage(&message);
  }

  RemoveClipboardFormatListener(g_clipboard_window);
  DestroyWindow(g_clipboard_window);
  g_clipboard_window = nullptr;
  UnregisterClassA(kClipboardWindowClass, GetModuleHandle(nullptr));
}

void WakeClipboardMonitor() {
  if (g_clipboard_window) PostMessage(g_clipboard_window, WM_QUIT, 0, 0);
}

}  // namespace platform
}  // namespace crossdesk
