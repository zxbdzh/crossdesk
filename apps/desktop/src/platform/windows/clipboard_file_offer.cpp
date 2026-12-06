#include <windows.h>
#include <shlobj.h>
#include <shlwapi.h>
#include <wincodec.h>
#include <wrl/client.h>

#include <atomic>
#include <condition_variable>
#include <cstring>
#include <fstream>
#include <thread>
#include <vector>

#include "clipboard.h"
#include "filesystem_utf8.h"

using Microsoft::WRL::ComPtr;

namespace crossdesk {
namespace {

// Decode the downloaded PNG into a bottom-up 32bpp DIB so Paint, Office and
// other CF_DIB-only consumers can paste it without understanding PNG.
bool PngToDib(const std::filesystem::path& path, HGLOBAL* memory) {
  ComPtr<IWICImagingFactory> factory;
  if (FAILED(CoCreateInstance(CLSID_WICImagingFactory, nullptr, CLSCTX_INPROC_SERVER,
                              IID_PPV_ARGS(factory.GetAddressOf()))))
    return false;
  ComPtr<IWICBitmapDecoder> decoder;
  if (FAILED(factory->CreateDecoderFromFilename(path.c_str(), nullptr, GENERIC_READ,
                                                WICDecodeMetadataCacheOnDemand,
                                                decoder.GetAddressOf())))
    return false;
  ComPtr<IWICBitmapFrameDecode> frame;
  if (FAILED(decoder->GetFrame(0, frame.GetAddressOf()))) return false;
  UINT width = 0, height = 0;
  if (FAILED(frame->GetSize(&width, &height)) || !width || !height ||
      width > 16384 || height > 16384)
    return false;
  ComPtr<IWICFormatConverter> converter;
  if (FAILED(factory->CreateFormatConverter(converter.GetAddressOf())) ||
      FAILED(converter->Initialize(frame.Get(), GUID_WICPixelFormat32bppBGRA,
                                   WICBitmapDitherTypeNone, nullptr, 0,
                                   WICBitmapPaletteTypeCustom)))
    return false;

  const uint64_t stride = uint64_t(width) * 4;
  const uint64_t total = sizeof(BITMAPINFOHEADER) + stride * height;
  if (total > 256ull * 1024 * 1024) return false;
  HGLOBAL handle = GlobalAlloc(GMEM_MOVEABLE, SIZE_T(total));
  if (!handle) return false;
  auto* header = static_cast<BITMAPINFOHEADER*>(GlobalLock(handle));
  if (!header) {
    GlobalFree(handle);
    return false;
  }
  *header = {};
  header->biSize = sizeof(BITMAPINFOHEADER);
  header->biWidth = LONG(width);
  header->biHeight = LONG(height);  // Positive height means bottom-up rows.
  header->biPlanes = 1;
  header->biBitCount = 32;
  header->biCompression = BI_RGB;
  header->biSizeImage = DWORD(stride * height);
  auto* pixels = reinterpret_cast<BYTE*>(header + 1);
  // static_cast is deliberate: size_t(stride) would parse as a function
  // declaration (most vexing parse) and hide row.data() below.
  std::vector<BYTE> row(static_cast<size_t>(stride));
  bool ok = true;
  for (UINT y = 0; y < height && ok; ++y) {
    WICRect rect{0, LONG(y), LONG(width), 1};
    ok = SUCCEEDED(converter->CopyPixels(&rect, UINT(stride), UINT(stride), row.data()));
    if (ok) std::memcpy(pixels + size_t(stride) * (height - 1 - y), row.data(), size_t(stride));
  }
  GlobalUnlock(handle);
  if (!ok) {
    GlobalFree(handle);
    return false;
  }
  *memory = handle;
  return true;
}

// Keep the cache alive until Explorer releases its last file stream.
class CachedStream final : public IStream {
 public:
  CachedStream(std::shared_ptr<ClipboardFilePromise> offer, size_t index)
      : offer_(std::move(offer)), index_(index) {}
  CachedStream(IStream* stream, std::shared_ptr<ClipboardFilePromise::Files> files)
      : stream_(stream), files_(std::move(files)) {}
  HRESULT STDMETHODCALLTYPE QueryInterface(REFIID iid, void** out) override {
    if (!out) return E_POINTER;
    *out = nullptr;
    if (iid != IID_IUnknown && iid != IID_ISequentialStream && iid != IID_IStream)
      return E_NOINTERFACE;
    *out = static_cast<IStream*>(this);
    AddRef();
    return S_OK;
  }
  ULONG STDMETHODCALLTYPE AddRef() override { return ++refs_; }
  ULONG STDMETHODCALLTYPE Release() override {
    const auto n = --refs_;
    if (!n) delete this;
    return n;
  }
  HRESULT STDMETHODCALLTYPE Read(void* data, ULONG size, ULONG* read) override {
    if (read) *read = 0;
    const auto status = Load();
    return FAILED(status) ? status : stream_->Read(data, size, read);
  }
  HRESULT STDMETHODCALLTYPE Write(const void*, ULONG, ULONG*) override {
    return STG_E_ACCESSDENIED;
  }
  HRESULT STDMETHODCALLTYPE Seek(LARGE_INTEGER move, DWORD origin,
                                 ULARGE_INTEGER* result) override {
    const auto status = Load();
    return FAILED(status) ? status : stream_->Seek(move, origin, result);
  }
  HRESULT STDMETHODCALLTYPE SetSize(ULARGE_INTEGER) override { return STG_E_ACCESSDENIED; }
  HRESULT STDMETHODCALLTYPE CopyTo(IStream* target, ULARGE_INTEGER size, ULARGE_INTEGER* read,
                                   ULARGE_INTEGER* written) override {
    const auto status = Load();
    return FAILED(status) ? status : stream_->CopyTo(target, size, read, written);
  }
  HRESULT STDMETHODCALLTYPE Commit(DWORD) override { return S_OK; }
  HRESULT STDMETHODCALLTYPE Revert() override { return E_NOTIMPL; }
  HRESULT STDMETHODCALLTYPE LockRegion(ULARGE_INTEGER, ULARGE_INTEGER, DWORD) override {
    return STG_E_INVALIDFUNCTION;
  }
  HRESULT STDMETHODCALLTYPE UnlockRegion(ULARGE_INTEGER, ULARGE_INTEGER, DWORD) override {
    return STG_E_INVALIDFUNCTION;
  }
  HRESULT STDMETHODCALLTYPE Stat(STATSTG* stat, DWORD flags) override {
    if (!stat) return E_POINTER;
    if (stream_) return stream_->Stat(stat, flags);
    *stat = {};
    const auto& entry = offer_->entries()[index_];
    stat->type = STGTY_STREAM;
    stat->cbSize.QuadPart = entry.size;
    stat->grfMode = STGM_READ;
    if (!(flags & STATFLAG_NONAME)) {
      const auto name = PathFromUtf8(entry.name).native();
      const auto bytes = (name.size() + 1) * sizeof(wchar_t);
      stat->pwcsName = static_cast<LPOLESTR>(CoTaskMemAlloc(bytes));
      if (!stat->pwcsName) return E_OUTOFMEMORY;
      memcpy(stat->pwcsName, name.c_str(), bytes);
    }
    return S_OK;
  }
  HRESULT STDMETHODCALLTYPE Clone(IStream** result) override {
    if (!result) return E_POINTER;
    *result = nullptr;
    if (!stream_) {
      *result = new CachedStream(offer_, index_);
      return S_OK;
    }
    IStream* stream = nullptr;
    const auto status = stream_->Clone(&stream);
    if (SUCCEEDED(status)) *result = new CachedStream(stream, files_);
    return status;
  }

 private:
  HRESULT Load() {
    if (stream_) return S_OK;
    files_ = offer_->Wait();
    if (!files_ || index_ >= files_->paths.size()) return E_ABORT;
    return SHCreateStreamOnFileEx(PathFromUtf8(files_->paths[index_]).c_str(),
                                  STGM_READ | STGM_SHARE_DENY_WRITE, FILE_ATTRIBUTE_NORMAL, FALSE,
                                  nullptr, &stream_);
  }
  ~CachedStream() {
    if (stream_) stream_->Release();
  }
  std::atomic<ULONG> refs_{1};
  IStream* stream_ = nullptr;
  std::shared_ptr<ClipboardFilePromise> offer_;
  size_t index_ = 0;
  std::shared_ptr<ClipboardFilePromise::Files> files_;
};

class FileDataObject final : public IDataObject, public IDataObjectAsyncCapability {
 public:
  explicit FileDataObject(std::shared_ptr<ClipboardFilePromise> offer) : offer_(std::move(offer)) {
    descriptor_ = static_cast<CLIPFORMAT>(RegisterClipboardFormatW(L"FileGroupDescriptorW"));
    contents_ = static_cast<CLIPFORMAT>(RegisterClipboardFormatW(L"FileContents"));
    effect_ = static_cast<CLIPFORMAT>(RegisterClipboardFormatW(L"Preferred DropEffect"));
    // Both spellings are queried in the wild: Office/WeChat check "PNG", while
    // some Chromium builds ask for "image/png".
    png_ = static_cast<CLIPFORMAT>(RegisterClipboardFormatW(L"PNG"));
    image_png_ = static_cast<CLIPFORMAT>(RegisterClipboardFormatW(L"image/png"));
    image_ = offer_->image();
  }
  HRESULT STDMETHODCALLTYPE QueryInterface(REFIID iid, void** out) override {
    if (!out) return E_POINTER;
    *out = nullptr;
    if (iid == IID_IUnknown || iid == IID_IDataObject)
      *out = static_cast<IDataObject*>(this);
    else if (iid == __uuidof(IDataObjectAsyncCapability))
      *out = static_cast<IDataObjectAsyncCapability*>(this);
    else
      return E_NOINTERFACE;
    AddRef();
    return S_OK;
  }
  ULONG STDMETHODCALLTYPE AddRef() override { return ++refs_; }
  ULONG STDMETHODCALLTYPE Release() override {
    const auto n = --refs_;
    if (!n) delete this;
    return n;
  }
  HRESULT STDMETHODCALLTYPE QueryGetData(FORMATETC* format) override {
    if (!format) return E_POINTER;
    if (!offer_->valid()) return DV_E_FORMATETC;
    if (format->dwAspect != DVASPECT_CONTENT) return DV_E_DVASPECT;
    if (format->cfFormat == contents_)
      return (format->tymed & TYMED_ISTREAM) && format->lindex >= -1 &&
                     (format->lindex == -1 ||
                      static_cast<size_t>(format->lindex) < offer_->entries().size())
                 ? S_OK
                 : DV_E_FORMATETC;
    if ((format->cfFormat == descriptor_ || format->cfFormat == effect_) &&
        (format->tymed & TYMED_HGLOBAL) && format->lindex == -1)
      return S_OK;
    // Image-only offer: advertise the native picture formats lazily. Most
    // native consumers ask for TYMED_HGLOBAL; keep the stream variant for
    // OLE clients that already use asynchronous data objects.
    if (image_ && (format->cfFormat == png_ || format->cfFormat == image_png_) &&
        (format->tymed & (TYMED_HGLOBAL | TYMED_ISTREAM)) &&
        (format->lindex == -1 || format->lindex == 0))
      return S_OK;
    if (image_ && format->cfFormat == CF_DIB &&
        (format->tymed & TYMED_HGLOBAL) && format->lindex == -1)
      return S_OK;
    return DV_E_FORMATETC;
  }
  HRESULT STDMETHODCALLTYPE GetData(FORMATETC* format, STGMEDIUM* medium) override {
    if (!medium) return E_POINTER;
    *medium = {};
    const auto supported = QueryGetData(format);
    if (FAILED(supported)) return supported;
    if (format->cfFormat == contents_) {
      if (format->lindex < 0) return DV_E_LINDEX;
      // Only FileContents is a paste request. Format enumeration, menu checks
      // and file descriptors never fetch bytes. This runs on our OLE thread.
      if (!offer_->Request()) return E_ABORT;
      medium->tymed = TYMED_ISTREAM;
      // Return the stream immediately; rendering a large batch must not hold
      // the clipboard's GetData call until the download finishes.
      medium->pstm = new CachedStream(offer_, static_cast<size_t>(format->lindex));
      return S_OK;
    }
    if (image_ && (format->cfFormat == png_ || format->cfFormat == image_png_)) {
      if (format->tymed & TYMED_HGLOBAL) {
        // Native GetClipboardData() consumers need the bytes in an HGLOBAL.
        const auto files = offer_->Wait();
        if (!files || files->paths.empty()) return E_ABORT;
        std::ifstream input(PathFromUtf8(files->paths[0]), std::ios::binary);
        const auto size = offer_->entries()[0].size;
        HGLOBAL memory = size ? GlobalAlloc(GMEM_MOVEABLE, SIZE_T(size)) : nullptr;
        if (!memory) return E_OUTOFMEMORY;
        void* bytes = GlobalLock(memory);
        const bool read = bytes &&
            bool(input.read(static_cast<char*>(bytes), std::streamsize(size)));
        if (bytes) GlobalUnlock(memory);
        if (!read) {
          GlobalFree(memory);
          return E_FAIL;
        }
        medium->tymed = TYMED_HGLOBAL;
        medium->hGlobal = memory;
        return S_OK;
      }
      // Stream variant: Request() starts the download and CachedStream waits
      // for the bytes on the OLE thread without blocking the UI.
      if (!offer_->Request()) return E_ABORT;
      medium->tymed = TYMED_ISTREAM;
      medium->pstm = new CachedStream(offer_, 0);
      return S_OK;
    }
    if (image_ && format->cfFormat == CF_DIB) {
      // DIB has to be materialized synchronously on the OLE thread. Cancel()
      // (offer replaced, transfer failed, session closed) wakes the wait.
      const auto files = offer_->Wait();
      if (!files || files->paths.empty()) return E_ABORT;
      HGLOBAL memory = nullptr;
      if (!PngToDib(PathFromUtf8(files->paths[0]), &memory)) return E_FAIL;
      medium->tymed = TYMED_HGLOBAL;
      medium->hGlobal = memory;
      return S_OK;
    }
    const auto& entries = offer_->entries();
    const size_t bytes = format->cfFormat == effect_ ? sizeof(DWORD)
                                                     : FIELD_OFFSET(FILEGROUPDESCRIPTORW, fgd) +
                                                           entries.size() * sizeof(FILEDESCRIPTORW);
    HGLOBAL memory = GlobalAlloc(GMEM_MOVEABLE | GMEM_ZEROINIT, bytes);
    if (!memory) return E_OUTOFMEMORY;
    void* data = GlobalLock(memory);
    if (!data) {
      GlobalFree(memory);
      return E_OUTOFMEMORY;
    }
    if (format->cfFormat == effect_)
      *static_cast<DWORD*>(data) = DROPEFFECT_COPY;
    else {
      auto* group = static_cast<FILEGROUPDESCRIPTORW*>(data);
      group->cItems = static_cast<UINT>(entries.size());
      for (size_t i = 0; i < entries.size(); ++i) {
        auto& file = group->fgd[i];
        file.dwFlags = FD_ATTRIBUTES | FD_FILESIZE | FD_UNICODE | FD_PROGRESSUI;
        file.dwFileAttributes = FILE_ATTRIBUTE_NORMAL;
        file.nFileSizeHigh = static_cast<DWORD>(entries[i].size >> 32);
        file.nFileSizeLow = static_cast<DWORD>(entries[i].size);
        auto name = PathFromUtf8(entries[i].name).native();
        for (auto& ch : name)
          if (ch < 32 || std::wstring(L"\\/:*?\"<>|").find(ch) != std::wstring::npos) ch = L'_';
        while (!name.empty() && (name.back() == L'.' || name.back() == L' ')) name.pop_back();
        if (name.empty()) name = L"received_file";
        wcsncpy_s(file.cFileName, name.c_str(), _TRUNCATE);
      }
    }
    GlobalUnlock(memory);
    medium->tymed = TYMED_HGLOBAL;
    medium->hGlobal = memory;
    return S_OK;
  }
  HRESULT STDMETHODCALLTYPE GetDataHere(FORMATETC*, STGMEDIUM*) override { return E_NOTIMPL; }
  HRESULT STDMETHODCALLTYPE GetCanonicalFormatEtc(FORMATETC*, FORMATETC* out) override {
    if (!out) return E_POINTER;
    out->ptd = nullptr;
    return E_NOTIMPL;
  }
  HRESULT STDMETHODCALLTYPE SetData(FORMATETC*, STGMEDIUM*, BOOL) override { return E_NOTIMPL; }
  HRESULT STDMETHODCALLTYPE EnumFormatEtc(DWORD direction, IEnumFORMATETC** out) override {
    if (direction != DATADIR_GET) return E_NOTIMPL;
    std::vector<FORMATETC> formats = {
        {descriptor_, nullptr, DVASPECT_CONTENT, -1, TYMED_HGLOBAL},
        {contents_, nullptr, DVASPECT_CONTENT, -1, TYMED_ISTREAM},
        {effect_, nullptr, DVASPECT_CONTENT, -1, TYMED_HGLOBAL}};
    if (image_) {
      formats.push_back({png_, nullptr, DVASPECT_CONTENT, -1, TYMED_HGLOBAL});
      formats.push_back({png_, nullptr, DVASPECT_CONTENT, -1, TYMED_ISTREAM});
      formats.push_back({image_png_, nullptr, DVASPECT_CONTENT, -1, TYMED_HGLOBAL});
      formats.push_back({image_png_, nullptr, DVASPECT_CONTENT, -1, TYMED_ISTREAM});
      formats.push_back({CF_DIB, nullptr, DVASPECT_CONTENT, -1, TYMED_HGLOBAL});
    }
    return SHCreateStdEnumFmtEtc(UINT(formats.size()), formats.data(), out);
  }
  HRESULT STDMETHODCALLTYPE DAdvise(FORMATETC*, DWORD, IAdviseSink*, DWORD*) override {
    return OLE_E_ADVISENOTSUPPORTED;
  }
  HRESULT STDMETHODCALLTYPE DUnadvise(DWORD) override { return OLE_E_ADVISENOTSUPPORTED; }
  HRESULT STDMETHODCALLTYPE EnumDAdvise(IEnumSTATDATA**) override {
    return OLE_E_ADVISENOTSUPPORTED;
  }
  HRESULT STDMETHODCALLTYPE SetAsyncMode(BOOL value) override {
    async_ = value;
    return S_OK;
  }
  HRESULT STDMETHODCALLTYPE GetAsyncMode(BOOL* value) override {
    if (!value) return E_POINTER;
    *value = async_;
    return S_OK;
  }
  HRESULT STDMETHODCALLTYPE StartOperation(IBindCtx*) override {
    operation_ = TRUE;
    return S_OK;
  }
  HRESULT STDMETHODCALLTYPE InOperation(BOOL* value) override {
    if (!value) return E_POINTER;
    *value = operation_;
    return S_OK;
  }
  HRESULT STDMETHODCALLTYPE EndOperation(HRESULT, IBindCtx*, DWORD) override {
    operation_ = FALSE;
    return S_OK;
  }

 private:
  std::atomic<ULONG> refs_{1};
  std::shared_ptr<ClipboardFilePromise> offer_;
  CLIPFORMAT descriptor_, contents_, effect_, png_, image_png_;
  bool image_ = false;
  BOOL async_ = TRUE, operation_ = FALSE;
};

// OLE can synchronously render data on its owning STA. Give that STA a separate
// message loop so even a synchronous paste leaves the desktop/progress UI live.
class ClipboardApartment {
 public:
  ClipboardApartment() {
    worker_ = std::thread([this] {
      const auto initialized = OleInitialize(nullptr);
      HWND window = nullptr;
      if (SUCCEEDED(initialized)) {
        WNDCLASSW cls{};
        cls.lpfnWndProc = WindowProc;
        cls.hInstance = GetModuleHandleW(nullptr);
        cls.lpszClassName = L"CrossDeskFileClipboard";
        RegisterClassW(&cls);
        window = CreateWindowExW(0, cls.lpszClassName, L"", 0, 0, 0, 0, 0, HWND_MESSAGE, nullptr,
                                 cls.hInstance, this);
      }
      {
        std::lock_guard lock(mutex_);
        window_ = window;
        ready_ = true;
      }
      wake_.notify_all();
      if (window) {
        MSG message{};
        while (GetMessageW(&message, nullptr, 0, 0) > 0) {
          TranslateMessage(&message);
          DispatchMessageW(&message);
        }
        if (object_) {
          if (OleIsCurrentClipboard(object_) == S_OK) OleSetClipboard(nullptr);
          object_->Release();
        }
        DestroyWindow(window);
      }
      if (SUCCEEDED(initialized)) OleUninitialize();
    });
    std::unique_lock lock(mutex_);
    wake_.wait(lock, [this] { return ready_; });
  }
  ~ClipboardApartment() {
    Clear();
    if (window_) PostMessageW(window_, WM_CLOSE, 0, 0);
    if (worker_.joinable()) worker_.join();
  }
  bool Set(std::shared_ptr<ClipboardFilePromise> offer) {
    Clear();
    if (!window_) return false;
    if (!SendMessageW(window_, WM_APP, 0, reinterpret_cast<LPARAM>(&offer))) return false;
    offer_ = std::move(offer);
    owner_ = GetClipboardOwner();
    return true;
  }
  void Clear() {
    // Wake a rendering GetData before sending work to its STA.
    if (offer_) offer_->Cancel();
    if (window_) SendMessageW(window_, WM_APP + 1, 0, 0);
    offer_.reset();
  }
  bool Owns(const std::shared_ptr<ClipboardFilePromise>& offer) const {
    return offer_ == offer && GetClipboardOwner() == owner_;
  }

 private:
  static LRESULT CALLBACK WindowProc(HWND window, UINT message, WPARAM wparam, LPARAM lparam) {
    auto* self = reinterpret_cast<ClipboardApartment*>(GetWindowLongPtrW(window, GWLP_USERDATA));
    if (message == WM_NCCREATE) {
      self = static_cast<ClipboardApartment*>(
          reinterpret_cast<CREATESTRUCTW*>(lparam)->lpCreateParams);
      SetWindowLongPtrW(window, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(self));
    }
    if (self && message == WM_APP) {
      auto* object =
          new FileDataObject(*reinterpret_cast<std::shared_ptr<ClipboardFilePromise>*>(lparam));
      if (FAILED(OleSetClipboard(object))) {
        object->Release();
        return FALSE;
      }
      self->object_ = object;
      return TRUE;
    }
    if (self && message == WM_APP + 1) {
      if (self->object_) {
        if (OleIsCurrentClipboard(self->object_) == S_OK) OleSetClipboard(nullptr);
        self->object_->Release();
        self->object_ = nullptr;
      }
      return 0;
    }
    if (message == WM_CLOSE) {
      PostQuitMessage(0);
      return 0;
    }
    return DefWindowProcW(window, message, wparam, lparam);
  }
  HWND window_ = nullptr;
  FileDataObject* object_ = nullptr;  // OLE thread only.
  std::thread worker_;
  std::mutex mutex_;
  std::condition_variable wake_;
  bool ready_ = false;
  HWND owner_ = nullptr;
  std::shared_ptr<ClipboardFilePromise> offer_;  // UI thread only.
};
std::unique_ptr<ClipboardApartment> apartment;

}  // namespace

bool Clipboard::SetFileOffer(std::shared_ptr<ClipboardFilePromise> offer, FileOfferError* error) {
  if (error) *error = FileOfferError::PublishFailed;
  if (!offer || offer->entries().empty()) return false;
  if (!apartment) apartment = std::make_unique<ClipboardApartment>();
  if (!apartment->Set(std::move(offer))) return false;
  if (error) *error = FileOfferError::NoError;
  return true;
}
bool Clipboard::OwnsFileOffer(const std::shared_ptr<ClipboardFilePromise>& offer) {
  return apartment && apartment->Owns(offer);
}
void Clipboard::ClearFileOffer() {
  if (apartment) apartment->Clear();
}

}  // namespace crossdesk
