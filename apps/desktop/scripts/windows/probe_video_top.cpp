// 从 VS 开发者命令行编译：cl /std:c++17 /utf-8 /EHsc probe_video_top.cpp
// 仅读取主屏顶部，输出行数和受保护窗口的 PID，不落盘图像或窗口标题。
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <d3d11.h>
#include <dxgi1_2.h>
#include <wrl/client.h>
#include <cstdio>
#include "../../src/common/video_top_rows.h"

#pragma comment(lib, "user32.lib")
#pragma comment(lib, "gdi32.lib")
#pragma comment(lib, "dxgi.lib")
#pragma comment(lib, "d3d11.lib")

using Microsoft::WRL::ComPtr;
using namespace crossdesk::top_rows;

static BOOL CALLBACK CheckOverlay(HWND window, LPARAM width) {
  DWORD affinity = 0, pid = 0;
  RECT r{};
  if (IsWindowVisible(window) && GetWindowRect(window, &r) && r.top <= 0 && r.bottom > 0 &&
      r.left <= width / 4 && r.right >= width * 3 / 4 &&
      GetWindowDisplayAffinity(window, &affinity) && affinity) {
    GetWindowThreadProcessId(window, &pid);
    printf("overlay pid=%lu affinity=0x%lx rect=(%ld,%ld)-(%ld,%ld)\n",
           pid, affinity, r.left, r.top, r.right, r.bottom);
  }
  return TRUE;
}

static int ProbeGdi(int width, int rows) {
  BITMAPINFO bi{};
  bi.bmiHeader = {sizeof(BITMAPINFOHEADER), width, -rows, 1, 32, BI_RGB};
  HDC screen = GetDC(nullptr);
  if (!screen) return -1;
  HDC dst = CreateCompatibleDC(screen);
  void* bits = nullptr;
  HBITMAP bitmap = CreateDIBSection(screen, &bi, DIB_RGB_COLORS, &bits, nullptr, 0);
  auto old = dst && bitmap ? SelectObject(dst, bitmap) : nullptr;
  int result = -1;
  if (old && BitBlt(dst, 0, 0, width, rows, screen, 0, 0, SRCCOPY) && GdiFlush())
    result = Rgb(static_cast<uint8_t*>(bits), width, rows, width * 4);
  if (old) SelectObject(dst, old);
  if (bitmap) DeleteObject(bitmap);
  if (dst) DeleteDC(dst);
  ReleaseDC(nullptr, screen);
  return result;
}

static HRESULT ProbeDxgi(IDXGIAdapter1* adapter, IDXGIOutput* output, const char*& stage) {
  ComPtr<ID3D11Device> device;
  ComPtr<ID3D11DeviceContext> context;
  stage = "D3D11CreateDevice";
  HRESULT hr = D3D11CreateDevice(adapter, D3D_DRIVER_TYPE_UNKNOWN, nullptr, 0, nullptr, 0,
                                 D3D11_SDK_VERSION, &device, nullptr, &context);
  if (FAILED(hr)) return hr;
  ComPtr<IDXGIOutput1> source;
  if (FAILED(hr = output->QueryInterface(IID_PPV_ARGS(&source)))) return hr;
  ComPtr<IDXGIOutputDuplication> duplication;
  stage = "DuplicateOutput";
  if (FAILED(hr = source->DuplicateOutput(device.Get(), &duplication))) return hr;
  // 驱动初始化时可能先返回全黑帧，等下一次桌面更新，忽略只有鼠标变化的帧。
  DXGI_OUTDUPL_FRAME_INFO info{};
  ComPtr<IDXGIResource> resource;
  for (int i = 0; i < 10; ++i) {
    stage = "AcquireNextFrame";
    if (FAILED(hr = duplication->AcquireNextFrame(1000, &info, &resource))) return hr;
    if (i > 0 && info.LastPresentTime.QuadPart) break;
    resource.Reset();
    duplication->ReleaseFrame();
    Sleep(80);
  }
  if (!resource) return DXGI_ERROR_WAIT_TIMEOUT;
  ComPtr<ID3D11Texture2D> desktop, staging;
  stage = "QueryTexture";
  hr = resource.As(&desktop);
  if (SUCCEEDED(hr)) {
    D3D11_TEXTURE2D_DESC desc{};
    desktop->GetDesc(&desc);
    desc.Height = std::min<UINT>(kMaxRows, desc.Height);
    desc.Usage = D3D11_USAGE_STAGING;
    desc.BindFlags = desc.MiscFlags = 0;
    desc.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
    stage = "CreateTexture2D";
    hr = device->CreateTexture2D(&desc, nullptr, &staging);
    if (SUCCEEDED(hr)) {
      D3D11_BOX box{0, 0, 0, desc.Width, desc.Height, 1};
      context->CopySubresourceRegion(staging.Get(), 0, 0, 0, 0, desktop.Get(), 0, &box);
      D3D11_MAPPED_SUBRESOURCE map{};
      stage = "Map";
      hr = context->Map(staging.Get(), 0, D3D11_MAP_READ, 0, &map);
      if (SUCCEEDED(hr)) {
        printf("DXGI top_rows=%d masked=%d\n", Rgb(static_cast<uint8_t*>(map.pData),
               desc.Width, desc.Height, map.RowPitch), info.ProtectedContentMaskedOut);
        context->Unmap(staging.Get(), 0);
      }
    }
  }
  duplication->ReleaseFrame();
  return hr;
}

int main() {
  SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
  const int width = GetSystemMetrics(SM_CXSCREEN), height = GetSystemMetrics(SM_CYSCREEN);
  printf("primary=%dx%d cap=%d\n", width, height, kMaxRows);
  EnumWindows(CheckOverlay, width);
  const int gdi = ProbeGdi(width, std::min(height, kMaxRows));
  printf("GDI top_rows=%d\n", gdi);
  ComPtr<IDXGIFactory1> factory;
  HRESULT hr = CreateDXGIFactory1(IID_PPV_ARGS(&factory));
  if (SUCCEEDED(hr)) {
    ComPtr<IDXGIAdapter1> adapter;
    for (UINT a = 0; SUCCEEDED(hr = factory->EnumAdapters1(a, &adapter)); ++a) {
      ComPtr<IDXGIOutput> output;
      for (UINT i = 0; SUCCEEDED(adapter->EnumOutputs(i, &output)); ++i) {
        DXGI_OUTPUT_DESC d{};
        if (FAILED(output->GetDesc(&d)) || !d.AttachedToDesktop ||
            d.DesktopCoordinates.left || d.DesktopCoordinates.top) continue;
        const char* stage = "rotation";
        hr = d.Rotation == DXGI_MODE_ROTATION_IDENTITY
                 ? ProbeDxgi(adapter.Get(), output.Get(), stage) : E_NOTIMPL;
        if (SUCCEEDED(hr)) return gdi < 0 ? 1 : 0;
        printf("DXGI unavailable stage=%s hr=0x%08lx\n", stage, hr);
        return 1;
      }
    }
  }
  printf("Missing primary DXGI output hr=0x%08lx\n", hr);
  return 1;
}
